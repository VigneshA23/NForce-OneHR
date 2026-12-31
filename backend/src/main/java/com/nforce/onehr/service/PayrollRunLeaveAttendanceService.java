package com.nforce.onehr.service;

import com.nforce.onehr.dto.LeaveApprovalStepDto;
import com.nforce.onehr.dto.payroll.BulkDecideLeaveReviewRequest;
import com.nforce.onehr.dto.payroll.BulkDecideLeaveReviewResponse;
import com.nforce.onehr.dto.payroll.LeaveAttendanceDtos.*;
import com.nforce.onehr.dto.payroll.LopReversalDtos.HistoricalLopRecord;
import com.nforce.onehr.dto.payroll.RecomputeLopRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * PRK-03 — the data behind the Leave, Attendance &amp; Payable Units step: every leave in the cycle (with approve /
 * reject that goes through the normal Leave module rules), the per-employee LOP summary, and the LOP Reversal history
 * limited to the people the run covers.
 */
@Service
@RequiredArgsConstructor
public class PayrollRunLeaveAttendanceService {

    static final String PENALTY_POLICY_LABEL = "Attendance Penalisation Policy";
    private static final List<String> LEAVE_STATUSES = List.of("PENDING", "APPROVED", "REJECTED");

    private final PayrollRunRepository runRepository;
    private final PayrollRunEligibilityService eligibilityService;
    private final LeaveRequestRepository leaveRequestRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final LeaveService leaveService;
    private final LeaveApprovalChainService approvalChainService;
    private final PayrollRunReviewItemRepository reviewItemRepository;
    private final PayrollRunReviewService reviewService;
    private final PayrollLopCalculationRepository lopRepository;
    private final PayrollLopCalculationService lopCalculationService;
    private final LopReversalService lopReversalService;
    private final PayrollRunStepService stepService;

    // ───────────────────────────────────────────────────────────── Leave Applied

    @Transactional(readOnly = true)
    public List<LeaveAppliedRow> leaveApplied(UUID runId, String leaveType, String status, String q) {
        PayrollRun run = requireRun(runId);
        List<UUID> employeeIds = eligibilityService.eligibleEmployeeIds(run);
        if (employeeIds.isEmpty()) return List.of();
        Map<UUID, Employee> employees = employeesByUserId(employeeIds);
        boolean editable = PayrollRunStatus.isEditable(run.getStatus());

        List<LeaveRequest> requests = leaveRequestRepository.findInCycle(employeeIds, LEAVE_STATUSES, run.getCycleStart(), run.getCycleEnd());
        List<UUID> pendingIds = requests.stream().filter(r -> "PENDING".equals(r.getStatus())).map(LeaveRequest::getId).toList();
        Map<UUID, List<LeaveApprovalStepDto>> steps = approvalChainService.stepsFor(pendingIds);

        Set<UUID> nameIds = new HashSet<>();
        for (LeaveRequest r : requests) {
            if (r.getDecidedBy() != null) nameIds.add(r.getDecidedBy());
        }
        Map<UUID, List<UUID>> approversByRequest = new HashMap<>();
        for (LeaveRequest r : requests) {
            if (!"PENDING".equals(r.getStatus())) continue;
            List<UUID> recipients = leaveService.currentApproverRecipients(r);
            approversByRequest.put(r.getId(), recipients);
            nameIds.addAll(recipients);
        }
        Map<UUID, String> names = namesOf(nameIds);

        List<LeaveAppliedRow> rows = new ArrayList<>();
        for (LeaveRequest r : requests) {
            Employee e = employees.get(r.getEmployeeUserId());
            String rowStatus = r.getStatus();
            String approver;
            if ("PENDING".equals(r.getStatus())) {
                List<LeaveApprovalStepDto> chain = steps.getOrDefault(r.getId(), List.of());
                if (chain.stream().anyMatch(s -> "APPROVED".equals(s.status()))) rowStatus = "PARTIALLY_APPROVED";
                approver = approversByRequest.getOrDefault(r.getId(), List.of()).stream()
                        .map(id -> names.getOrDefault(id, "Unknown")).distinct().collect(Collectors.joining(", "));
                if (approver.isBlank()) approver = "—";
            } else {
                approver = r.getDecidedBy() == null ? "—" : names.getOrDefault(r.getDecidedBy(), "Unknown");
            }
            rows.add(LeaveAppliedRow.builder()
                    .kind("LEAVE").id(r.getId()).employeeId(r.getEmployeeUserId())
                    .employeeName(e == null ? "Unknown" : e.getFullName()).employeeCode(e == null ? null : e.getEmployeeCode())
                    .startDate(r.getStartDate()).endDate(r.getEndDate()).halfDay(r.isHalfDay()).totalDays(r.getTotalDays())
                    .leaveType(r.getLeaveType().getName()).classification(r.getLeaveType().isPaid() ? "PAID" : "UNPAID")
                    .status(rowStatus).approver(approver).actionable(editable && "PENDING".equals(r.getStatus()))
                    .decisionReason(r.getDecisionReason()).build());
        }

        for (PayrollRunReviewItem item : reviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.LEAVE_APPLIED)) {
            if (!PayrollReviewItemSourceType.PENALTY.equals(item.getSourceType())) continue;
            Employee e = employees.get(item.getEmployeeId());
            String decision = item.getDecision();
            rows.add(LeaveAppliedRow.builder()
                    .kind("PENALTY").id(item.getId()).employeeId(item.getEmployeeId())
                    .employeeName(e == null ? "Unknown" : e.getFullName()).employeeCode(e == null ? null : e.getEmployeeCode())
                    .startDate(item.getItemDate()).endDate(item.getItemDate()).halfDay(item.getDays() != null && item.getDays().compareTo(BigDecimal.ONE) < 0)
                    .totalDays(item.getDays()).leaveType("Attendance penalty")
                    .status(LeaveReviewDecision.PENDING.equals(decision) ? "PENDING" : decision)
                    .approver(PENALTY_POLICY_LABEL)
                    .actionable(editable && LeaveReviewDecision.PENDING.equals(decision))
                    .decisionReason(item.getComment()).build());
        }

        String needle = q == null ? "" : q.trim().toLowerCase();
        return rows.stream()
                .filter(r -> leaveType == null || leaveType.isBlank() || leaveType.equalsIgnoreCase(r.getLeaveType()))
                .filter(r -> status == null || status.isBlank() || status.equalsIgnoreCase(r.getStatus()))
                .filter(r -> needle.isEmpty()
                        || (r.getEmployeeName() != null && r.getEmployeeName().toLowerCase().contains(needle))
                        || (r.getEmployeeCode() != null && r.getEmployeeCode().toLowerCase().contains(needle)))
                .sorted(Comparator.comparing(LeaveAppliedRow::getStartDate, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(LeaveAppliedRow::getEmployeeName, Comparator.nullsLast(String::compareToIgnoreCase)))
                .collect(Collectors.toList());
    }

    /**
     * Approves or rejects leave requests exactly as the Leave module does (same rules, balances and notifications),
     * and penalty lines through the existing review decision. Not transactional on purpose: every request is its own
     * unit, so one that the Leave module refuses does not undo the others.
     */
    public DecideLeaveAppliedResponse decide(UUID runId, DecideLeaveAppliedRequest req, String actorEmail) {
        PayrollRun run = requireRun(runId);
        if (!PayrollRunStatus.isEditable(run.getStatus())) {
            throw new IllegalStateException("This run is LOCKED — unlock it to change leave decisions");
        }
        boolean reject = "REJECTED".equals(req.getDecision());
        if (reject && (req.getReason() == null || req.getReason().isBlank())) {
            throw new IllegalArgumentException("A reason is required to reject");
        }
        List<UUID> succeeded = new ArrayList<>();
        List<DecideLeaveAppliedResponse.Failure> failed = new ArrayList<>();
        Set<UUID> affectedEmployees = new HashSet<>();

        for (UUID id : req.getLeaveRequestIds() == null ? List.<UUID>of() : req.getLeaveRequestIds()) {
            try {
                var result = reject ? leaveService.reject(id, req.getReason(), actorEmail) : leaveService.approve(id, actorEmail);
                affectedEmployees.add(result.getEmployeeUserId());
                succeeded.add(id);
            } catch (RuntimeException ex) {
                failed.add(DecideLeaveAppliedResponse.Failure.builder().id(id).kind("LEAVE").reason(ex.getMessage()).build());
            }
        }

        if (req.getPenaltyItemIds() != null && !req.getPenaltyItemIds().isEmpty()) {
            BulkDecideLeaveReviewRequest penaltyReq = new BulkDecideLeaveReviewRequest();
            penaltyReq.setItemIds(req.getPenaltyItemIds());
            penaltyReq.setDecision(req.getDecision());
            penaltyReq.setReason(req.getReason());
            BulkDecideLeaveReviewResponse result = reviewService.bulkDecideLeaveApplied(runId, penaltyReq, actorEmail);
            succeeded.addAll(result.getSucceededIds());
            result.getFailed().forEach(f -> failed.add(DecideLeaveAppliedResponse.Failure.builder()
                    .id(f.getItemId()).kind("PENALTY").reason(f.getReason()).build()));
        }

        // The LOP figures depend on which leave is approved: refresh them for the people just decided.
        for (UUID employeeId : affectedEmployees) {
            try {
                RecomputeLopRequest lop = new RecomputeLopRequest();
                lop.setEmployeeId(employeeId);
                lop.setPayGroupId(run.getPayGroupId());
                lop.setReferenceDate(run.getCycleStart());
                lop.setRunId(runId);
                lopCalculationService.recompute(lop, actorEmail);
            } catch (RuntimeException ignored) {
                // the next Process Payroll recomputes anyway
            }
        }
        if (!succeeded.isEmpty()) stepService.touchAs(runId, PayrollRunStep.LEAVE_ATTENDANCE, actorEmail);
        return DecideLeaveAppliedResponse.builder().succeeded(succeeded).failed(failed).build();
    }

    // ───────────────────────────────────────────────────────────── LOP Summary

    @Transactional(readOnly = true)
    public List<LopSummaryRow> lopSummary(UUID runId, String q) {
        PayrollRun run = requireRun(runId);
        List<UUID> employeeIds = eligibilityService.eligibleEmployeeIds(run);
        Map<UUID, Employee> employees = employeesByUserId(employeeIds);
        String needle = q == null ? "" : q.trim().toLowerCase();

        List<PayrollLopCalculation> calcs = new ArrayList<>();
        for (UUID id : employeeIds) {
            Employee e = employees.get(id);
            if (!needle.isEmpty() && (e == null
                    || !((e.getFullName() != null && e.getFullName().toLowerCase().contains(needle))
                        || (e.getEmployeeCode() != null && e.getEmployeeCode().toLowerCase().contains(needle))))) continue;
            lopRepository.findByEmployeeIdAndCycleStartAndCycleEnd(id, run.getCycleStart(), run.getCycleEnd()).ifPresent(calcs::add);
        }
        Map<UUID, String> names = namesOf(calcs.stream().map(PayrollLopCalculation::getOverriddenBy).filter(Objects::nonNull).collect(Collectors.toSet()));

        List<LopSummaryRow> rows = new ArrayList<>();
        for (PayrollLopCalculation c : calcs) {
            Employee e = employees.get(c.getEmployeeId());
            BigDecimal noAttendance = c.getComputedLopDays().subtract(c.getUnpaidLeaveDays()).subtract(c.getPenaltyLopDays()).max(BigDecimal.ZERO);
            rows.add(LopSummaryRow.builder()
                    .employeeId(c.getEmployeeId()).employeeName(e == null ? "Unknown" : e.getFullName())
                    .employeeCode(e == null ? null : e.getEmployeeCode())
                    .unpaidLeaveDays(c.getUnpaidLeaveDays()).penaltyLopDays(c.getPenaltyLopDays()).noAttendanceLopDays(noAttendance)
                    .computedLopDays(c.getComputedLopDays()).overrideLopDays(c.getOverrideLopDays())
                    .overrideReason(c.getOverrideReason())
                    .overriddenByName(c.getOverriddenBy() == null ? null : names.getOrDefault(c.getOverriddenBy(), "Unknown"))
                    .overriddenAt(c.getOverriddenAt())
                    .finalLopDays(c.getOverrideLopDays() != null ? c.getOverrideLopDays() : c.getComputedLopDays()).build());
        }
        rows.sort(Comparator.comparing(LopSummaryRow::getEmployeeName, Comparator.nullsLast(String::compareToIgnoreCase)));
        return rows;
    }

    // ───────────────────────────────────────────────────────────── LOP Reversal

    @Transactional(readOnly = true)
    public List<HistoricalLopRecord> lopReversalHistory(UUID runId, String q, LocalDate month) {
        PayrollRun run = requireRun(runId);
        return lopReversalService.history(eligibilityService.eligibleEmployeeIds(run), q, null, month);
    }

    // ───────────────────────────────────────────────────────────── helpers

    private PayrollRun requireRun(UUID runId) {
        return runRepository.findById(runId).orElseThrow(() -> new NoSuchElementException("Payroll run not found: " + runId));
    }

    private Map<UUID, Employee> employeesByUserId(Collection<UUID> userIds) {
        if (userIds.isEmpty()) return Map.of();
        return employeeRepository.findAllById(userIds).stream().collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
    }

    /** Display names for user ids: the employee's full name, else the account's email. */
    private Map<UUID, String> namesOf(Collection<UUID> ids) {
        Map<UUID, String> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        for (Employee e : employeeRepository.findAllById(ids)) out.put(e.getUserId(), e.getFullName());
        Set<UUID> rest = new HashSet<>(ids);
        rest.removeAll(out.keySet());
        if (!rest.isEmpty()) for (User u : userRepository.findAllById(rest)) out.put(u.getId(), u.getEmail());
        return out;
    }
}
