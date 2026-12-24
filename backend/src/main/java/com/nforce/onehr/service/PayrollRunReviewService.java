package com.nforce.onehr.service;

import com.nforce.onehr.dto.attendance.PenaltyCancelResultResponse;
import com.nforce.onehr.dto.payroll.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * US-C22/US-C23 (ONEHR-579) — the two "run step" reviews gating a DRAFT run's submission: "Leave
 * Applied" (bulk approve/reject of unpaid-leave requests and penalization-policy deductions in the
 * cycle) and "No Attendance" (per-date resolution of employee-days with no attendance and no leave
 * record). See {@link PayrollRunReviewItem}'s own Javadoc for the full item-shape and decision
 * semantics, including the deliberate asymmetry between a rejected PENALTY item (durable — calls
 * {@link AttendancePenaltyService#cancelBulk}) and a rejected LEAVE_UNPAID item (review-item-only,
 * reset on the next regenerate).
 *
 * <p>{@link #generateItemsForEmployee} is called by {@code PayrollRunService#buildPayslip}, once
 * per employee, right after that employee's {@link
 * PayrollLopCalculationService#recomputeWithDetails} — reusing its already-fetched unpaid-leave
 * requests, PENDING_REVIEW penalties and {@code needsManualReviewDates} rather than re-querying
 * any of them a second time (a real, measured cost on this app's Neon pooled endpoint, not just a
 * style preference — see that method's own Javadoc). It deletes this employee's OLD items itself,
 * but only AFTER {@code recomputeWithDetails} has already read them — never before: a regenerate
 * resets review decisions, same as it resets payslips, but only once they've had their one chance
 * to affect this regenerate's numbers (a rejected leave request excluded from the sum, a
 * NO_ATTENDANCE item marked LOP added to it). Decisions are carried over
 * to the new items, so HR decides each day or penalty once per run however often it is processed. An
 * employee excluded from the regenerate entirely (a new "Hold processing" hold) never reaches {@link
 * #generateItemsForEmployee} at all: see {@link #deleteUndecidedExcept}.
 */
@Service
@RequiredArgsConstructor
public class PayrollRunReviewService {

    private final PayrollRunReviewItemRepository payrollRunReviewItemRepository;
    private final PayrollRunRepository payrollRunRepository;
    private final AttendancePenaltyService attendancePenaltyService;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final AttendancePenaltyDisputeRepository penaltyDisputeRepository;
    private final PayrollRunEventService eventService;
    private final PayrollRunStepService stepService;
    private final PayrollRunEligibilityService eligibilityService;
    private final PayrollLopCalculationService lopCalculationService;
    private final LeaveDebtService leaveDebtService;
    private final LeaveBalanceRepository leaveBalanceRepository;
    private final PayrollAbsenceLeaveService absenceLeaveService;

    @Transactional
    public void generateItemsForEmployee(PayrollRun run, UUID employeeId, PayCycleWindow window,
            PayrollLopCalculationResponse lop, List<LeaveRequest> unpaidLeaveRequests, List<AttendancePenalty> pendingPenalties) {
        // Rebuilt here — AFTER the caller's PayrollLopCalculationService#recomputeWithDetails has already read this
        // employee's OLD items (a rejected leave request, a MARK_LOP decision) to compute THIS regenerate's numbers.
        Map<String, PayrollRunReviewItem> decided = new HashMap<>();
        for (PayrollRunReviewItem old : payrollRunReviewItemRepository.findByPayrollRunIdAndEmployeeId(run.getId(), employeeId)) {
            if (!LeaveReviewDecision.PENDING.equals(old.getDecision())) decided.put(itemKey(old), old);
        }
        payrollRunReviewItemRepository.deleteByPayrollRunIdAndEmployeeId(run.getId(), employeeId);

        List<PayrollRunReviewItem> items = new ArrayList<>();

        // PRK-03: unpaid leave is no longer a review item — the Leave Applied step lists the leave requests
        // themselves and approving/rejecting there updates the real request (which the LOP calculation reads).
        for (AttendancePenalty penalty : pendingPenalties) {
            items.add(PayrollRunReviewItem.builder()
                    .payrollRun(run)
                    .employeeId(employeeId)
                    .stepType(PayrollRunReviewStepType.LEAVE_APPLIED)
                    .sourceType(PayrollReviewItemSourceType.PENALTY)
                    .sourceId(penalty.getId())
                    .itemDate(penalty.getIncidentDate())
                    .days(penalty.getLopDays() != null ? penalty.getLopDays() : BigDecimal.ZERO)
                    .decision(LeaveReviewDecision.PENDING)
                    .build());
        }

        List<LocalDate> needsManualReviewDates = lop.getNeedsManualReviewDates();
        for (LocalDate date : needsManualReviewDates != null ? needsManualReviewDates : List.<LocalDate>of()) {
            items.add(PayrollRunReviewItem.builder()
                    .payrollRun(run)
                    .employeeId(employeeId)
                    .stepType(PayrollRunReviewStepType.NO_ATTENDANCE)
                    .sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE)
                    .itemDate(date)
                    .days(BigDecimal.ONE)
                    .decision(NoAttendanceReviewDecision.PENDING)
                    .build());
        }

        // A decision already made stays made: these are the same day / the same penalty, and the calculation above has
        // just used it, so it is also the decision the payslip carries.
        for (PayrollRunReviewItem item : items) {
            PayrollRunReviewItem old = decided.get(itemKey(item));
            if (old != null && !LeaveReviewDecision.REJECTED.equals(old.getDecision())) {
                item.setDecision(old.getDecision());
                item.setSelectedLeaveTypeId(old.getSelectedLeaveTypeId());
                item.setComment(old.getComment());
                item.setDecidedBy(old.getDecidedBy());
                item.setDecidedAt(old.getDecidedAt());
            }
            item.setAppliedDecision(item.getDecision());
        }

        // V365: leave taken beyond credits that will never arrive. HR's decision is kept apart (LeaveDebtSettlement),
        // so it survives this rebuild as long as the debt is still the same number of days.
        List<LeaveDebtService.ReviewLine> debts = leaveDebtService.reviewLines(run.getId(), employeeId, window.end());
        leaveDebtService.pruneDecisions(run.getId(), employeeId, debts);
        for (LeaveDebtService.ReviewLine line : debts) {
            LeaveDebtService.Debt d = line.debt();
            PayrollRunReviewItem item = PayrollRunReviewItem.builder()
                    .payrollRun(run)
                    .employeeId(employeeId)
                    .stepType(PayrollRunReviewStepType.LEAVE_DEBT)
                    .sourceType(PayrollReviewItemSourceType.LEAVE_DEBT)
                    .sourceId(d.balance().getId())
                    .itemDate(window.end())
                    .days(d.settleable())
                    .leaveTypeName(d.type().getName() + " (" + LeaveBalanceService.yearLabel(d.year()) + ")")
                    .decision(LeaveReviewDecision.PENDING)
                    .build();
            line.settlement().ifPresent(st -> {
                item.setDecision(st.getDecision());
                item.setComment(st.getComment());
                item.setDecidedBy(st.getDecidedBy());
                item.setDecidedAt(st.getDecidedAt());
            });
            items.add(item);
        }

        payrollRunReviewItemRepository.saveAll(items);
    }

    /** The same day without attendance, or the same penalty for the same number of days. */
    private static String itemKey(PayrollRunReviewItem i) {
        if (PayrollReviewItemSourceType.PENALTY.equals(i.getSourceType())) {
            return i.getSourceId() + "|" + (i.getDays() == null ? "0" : i.getDays().stripTrailingZeros().toPlainString());
        }
        return i.getStepType() + "|" + i.getItemDate();
    }

    /**
     * Decisions made after Process Payroll that change loss of pay but are not in the payslip yet: a day marked (or no
     * longer marked) as loss of pay, and a penalty that was rejected while its deduction is still in the payslip.
     */
    private static boolean notInPayslip(PayrollRunReviewItem i) {
        if (PayrollRunReviewStepType.NO_ATTENDANCE.equals(i.getStepType())) {
            return NoAttendanceReviewDecision.MARK_LOP.equals(i.getDecision())
                    != NoAttendanceReviewDecision.MARK_LOP.equals(i.getAppliedDecision());
        }
        return PayrollReviewItemSourceType.PENALTY.equals(i.getSourceType()) && LeaveReviewDecision.REJECTED.equals(i.getDecision())
                && i.getDays() != null && i.getDays().signum() > 0;
    }

    /**
     * Employees whose payslip does not show the loss of pay it should: a decision above that came after the
     * calculation, or an LOP figure (override, recompute, leave decided in this step) that changed since.
     */
    @Transactional(readOnly = true)
    public Set<UUID> employeesToProcessAgain(PayrollRun run, List<Payslip> payslips) {
        Map<UUID, BigDecimal> paidLop = new HashMap<>();
        payslips.forEach(p -> paidLop.put(p.getEmployeeId(), p.getLopDays()));
        Set<UUID> out = new LinkedHashSet<>();
        for (String step : List.of(PayrollRunReviewStepType.NO_ATTENDANCE, PayrollRunReviewStepType.LEAVE_APPLIED)) {
            payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(run.getId(), step).stream()
                    .filter(i -> paidLop.containsKey(i.getEmployeeId()) && notInPayslip(i))
                    .forEach(i -> out.add(i.getEmployeeId()));
        }
        lopCalculationService.effectiveLopDays(paidLop.keySet(), run.getCycleStart(), run.getCycleEnd()).forEach((employeeId, days) -> {
            if (days.compareTo(paidLop.get(employeeId)) != 0) out.add(employeeId);
        });
        return out;
    }

    /**
     * PRK-03: builds the Leave Applied (penalty) and No Attendance review items for every employee the run covers,
     * right when the run is opened — so the step can be worked before Process Payroll. Also stores each employee's
     * LOP calculation, which the LOP Summary reads.
     */
    @Transactional(timeout = 600)
    public void generateItemsForRun(PayrollRun run, String actorEmail) {
        PayCycleWindow window = new PayCycleWindow(run.getCycleStart(), run.getCycleEnd());
        for (UUID employeeId : eligibilityService.eligibleEmployeeIds(run)) {
            RecomputeLopRequest req = new RecomputeLopRequest();
            req.setEmployeeId(employeeId);
            req.setPayGroupId(run.getPayGroupId());
            req.setReferenceDate(run.getCycleStart());
            req.setRunId(run.getId());
            PayrollLopCalculationService.RecomputeResult result = lopCalculationService.recomputeWithDetails(req, actorEmail);
            generateItemsForEmployee(run, employeeId, window, result.response(), result.unpaidLeaveRequests(), result.pendingPenalties());
        }
    }

    /**
     * Drops the undecided items of everyone this run does not calculate (a processing hold, not employed in the cycle,
     * another pay group): they never go through {@link #generateItemsForEmployee}, so the items would block the lock
     * forever. Decisions already made are kept for when the employee is back in the run.
     */
    public void deleteUndecidedExcept(UUID runId, Collection<UUID> keepEmployeeIds) {
        payrollRunReviewItemRepository.deletePendingExcept(runId, keepEmployeeIds.isEmpty() ? List.of(new UUID(0, 0)) : keepEmployeeIds);
    }

    public boolean isStepComplete(UUID runId, String stepType) {
        return !payrollRunReviewItemRepository.existsByPayrollRunIdAndStepTypeAndDecision(
                runId, stepType, PENDING_FOR(stepType));
    }

    // Both steps' "not yet decided" value happens to be the literal string "PENDING" — see
    // LeaveReviewDecision/NoAttendanceReviewDecision — but this reads the right constant for
    // either step rather than relying on that coincidence.
    private static String PENDING_FOR(String stepType) {
        return PayrollRunReviewStepType.NO_ATTENDANCE.equals(stepType)
                ? NoAttendanceReviewDecision.PENDING
                : LeaveReviewDecision.PENDING;
    }

    @Transactional(readOnly = true)
    public List<PayrollRunReviewItemResponse> listLeaveApplied(UUID runId) {
        requireRun(runId);
        return toResponses(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.LEAVE_APPLIED));
    }

    @Transactional(readOnly = true)
    public List<PayrollRunReviewItemResponse> listNoAttendance(UUID runId) {
        requireRun(runId);
        return toResponses(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.NO_ATTENDANCE));
    }

    /** V365: the run's leave debts (leave taken beyond credits that will never arrive). */
    @Transactional(readOnly = true)
    public List<PayrollRunReviewItemResponse> listLeaveDebt(UUID runId) {
        requireRun(runId);
        return toResponses(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.LEAVE_DEBT));
    }

    /**
     * V365: HR's decision on one leave debt — MARK_LOP (loss of pay in this run; shows in the payslips once the payroll
     * is processed again) or WAIVE (a reason is required). The balance gets the days back when the run is locked.
     */
    @Transactional
    public PayrollRunReviewItemResponse decideLeaveDebt(UUID runId, UUID itemId, DecideLeaveDebtRequest req, String actorEmail) {
        requireEditableRun(runId);
        PayrollRunReviewItem item = payrollRunReviewItemRepository.findById(itemId)
                .orElseThrow(() -> new NoSuchElementException("Review item not found: " + itemId));
        if (!item.getPayrollRun().getId().equals(runId)) {
            throw new IllegalArgumentException("Review item " + itemId + " does not belong to run " + runId);
        }
        if (!PayrollRunReviewStepType.LEAVE_DEBT.equals(item.getStepType())) {
            throw new IllegalArgumentException("Review item " + itemId + " is not a leave debt");
        }
        LeaveBalance balance = leaveBalanceRepository.findById(item.getSourceId())
                .orElseThrow(() -> new NoSuchElementException("Leave balance not found for review item " + itemId));

        User actor = requireActor(actorEmail);
        String before = auditSnapshot.toJson(itemSnapshot(item));
        LeaveDebtSettlement settlement = leaveDebtService.decide(runId, balance, item.getDays(), req.getDecision(), req.getComment(), actor.getId());
        item.setDecision(settlement.getDecision());
        item.setComment(settlement.getComment());
        item.setDecidedBy(actor.getId());
        item.setDecidedAt(settlement.getDecidedAt());
        item = payrollRunReviewItemRepository.save(item);

        auditService.log(actor.getId(), "PAYROLL_RUN_REVIEW_LEAVE_DEBT_DECIDED", item.getId(), before,
                auditSnapshot.toJson(itemSnapshot(item)));
        stepService.touch(runId, PayrollRunStep.LEAVE_ATTENDANCE, actor.getId());
        recordStepIfComplete(runId, PayrollRunReviewStepType.LEAVE_DEBT, actor.getId());
        return toResponse(item);
    }

    @Transactional
    public BulkDecideLeaveReviewResponse bulkDecideLeaveApplied(UUID runId, BulkDecideLeaveReviewRequest req, String actorEmail) {
        requireEditableRun(runId);
        List<PayrollRunReviewItem> items = payrollRunReviewItemRepository.findByIdIn(req.getItemIds()).stream()
                .filter(i -> i.getPayrollRun().getId().equals(runId))
                .collect(Collectors.toList());
        if (items.size() != req.getItemIds().size()) {
            throw new NoSuchElementException("One or more review items not found on this run");
        }

        User actor = requireActor(actorEmail);
        List<UUID> succeeded = new ArrayList<>();
        List<BulkDecideLeaveReviewResponse.Failure> failed = new ArrayList<>();

        if (LeaveReviewDecision.APPROVED.equals(req.getDecision())) {
            // Pure acknowledgement — the entry already counts toward LOP today; nothing else changes.
            for (PayrollRunReviewItem item : items) {
                decide(item, LeaveReviewDecision.APPROVED, actor.getId());
                succeeded.add(item.getId());
            }
        } else {
            List<PayrollRunReviewItem> penaltyItems = items.stream()
                    .filter(i -> PayrollReviewItemSourceType.PENALTY.equals(i.getSourceType())).collect(Collectors.toList());
            List<PayrollRunReviewItem> leaveItems = items.stream()
                    .filter(i -> PayrollReviewItemSourceType.LEAVE_UNPAID.equals(i.getSourceType())).collect(Collectors.toList());

            for (PayrollRunReviewItem item : leaveItems) {
                decide(item, LeaveReviewDecision.REJECTED, actor.getId());
                succeeded.add(item.getId());
            }

            if (!penaltyItems.isEmpty()) {
                Map<UUID, PayrollRunReviewItem> bySourceId = penaltyItems.stream()
                        .collect(Collectors.toMap(PayrollRunReviewItem::getSourceId, i -> i));
                PenaltyCancelResultResponse result = attendancePenaltyService.cancelBulk(
                        actorEmail, new ArrayList<>(bySourceId.keySet()), req.getReason());
                for (UUID penaltyId : result.getSucceededIds()) {
                    PayrollRunReviewItem item = bySourceId.get(penaltyId);
                    decide(item, LeaveReviewDecision.REJECTED, actor.getId());
                    succeeded.add(item.getId());
                }
                for (PenaltyCancelResultResponse.BulkFailureDto failure : result.getFailed()) {
                    PayrollRunReviewItem item = bySourceId.get(failure.getId());
                    failed.add(BulkDecideLeaveReviewResponse.Failure.builder()
                            .itemId(item.getId()).reason(failure.getReason()).build());
                }
            }
        }

        payrollRunReviewItemRepository.saveAll(items);
        auditService.log(actor.getId(), "PAYROLL_RUN_REVIEW_LEAVE_DECIDED", runId, null,
                auditSnapshot.toJson(Map.of("decision", req.getDecision(), "itemIds", succeeded)));

        stepService.touch(runId, PayrollRunStep.LEAVE_ATTENDANCE, actor.getId());
        recordStepIfComplete(runId, PayrollRunReviewStepType.LEAVE_APPLIED, actor.getId());
        return BulkDecideLeaveReviewResponse.builder().succeededIds(succeeded).failed(failed).build();
    }

    @Transactional
    public PayrollRunReviewItemResponse decideNoAttendance(UUID runId, UUID itemId, DecideNoAttendanceReviewRequest req, String actorEmail) {
        requireEditableRun(runId);
        PayrollRunReviewItem item = payrollRunReviewItemRepository.findById(itemId)
                .orElseThrow(() -> new NoSuchElementException("Review item not found: " + itemId));
        if (!item.getPayrollRun().getId().equals(runId)) {
            throw new IllegalArgumentException("Review item " + itemId + " does not belong to run " + runId);
        }
        if (!PayrollRunReviewStepType.NO_ATTENDANCE.equals(item.getStepType())) {
            throw new IllegalArgumentException("Review item " + itemId + " is not a NO_ATTENDANCE item");
        }
        if (NoAttendanceReviewDecision.DEDUCT_FROM_LEAVE.equals(req.getAction()) && req.getSelectedLeaveTypeId() == null) {
            throw new IllegalArgumentException("selectedLeaveTypeId is required for DEDUCT_FROM_LEAVE");
        }
        if (NoAttendanceReviewDecision.NO_ACTION.equals(req.getAction()) && (req.getComment() == null || req.getComment().isBlank())) {
            throw new IllegalArgumentException("comment is required for NO_ACTION");
        }
        if (NoAttendanceReviewDecision.DEDUCT_FROM_LEAVE.equals(req.getAction())) requireLeaveFor(runId, List.of(item), req.getSelectedLeaveTypeId());

        User actor = requireActor(actorEmail);
        String before = auditSnapshot.toJson(itemSnapshot(item));
        item.setDecision(req.getAction());
        item.setSelectedLeaveTypeId(req.getSelectedLeaveTypeId());
        item.setComment(req.getComment());
        item.setDecidedBy(actor.getId());
        item.setDecidedAt(LocalDateTime.now());
        item = payrollRunReviewItemRepository.save(item);

        auditService.log(actor.getId(), "PAYROLL_RUN_REVIEW_NO_ATTENDANCE_DECIDED", item.getId(), before,
                auditSnapshot.toJson(itemSnapshot(item)));
        stepService.touch(runId, PayrollRunStep.LEAVE_ATTENDANCE, actor.getId());
        recordStepIfComplete(runId, PayrollRunReviewStepType.NO_ATTENDANCE, actor.getId());
        return toResponse(item);
    }

    /** Bulk version of {@link #decideNoAttendance} — same action applied to every listed item.
     *  All-or-nothing: unlike bulkDecideLeaveApplied, there's no external per-item dependency that
     *  can fail independently, so a missing/foreign/wrong-step-type item fails the whole call
     *  before anything is saved, same upfront-validation shape as the single-item decide.
     *
     *  <p>The actual write is one {@code UPDATE ... WHERE id IN (...)} (see {@link
     *  PayrollRunReviewItemRepository#bulkDecide}) plus one summary audit row for the whole batch
     *  — never a per-item {@code save}/{@code auditService.log} loop. Two bugs compound there: (1)
     *  {@code auditService.log} is {@code REQUIRES_NEW}, so a per-item call opens a brand-new
     *  transaction (a fresh round trip to Neon) for every item while this method's own transaction
     *  stays open throughout; (2) even with that fixed, a plain entity-by-entity {@code save()}
     *  loop is still one UPDATE statement, and therefore one network round trip to Neon, per item.
     *  At real-world batch sizes (seen: 169 items for one employee's absence run) either one alone
     *  reliably blew past the 30s transaction timeout. A single bulk UPDATE is one round trip
     *  regardless of how many ids it covers. */
    @Transactional
    public List<PayrollRunReviewItemResponse> bulkDecideNoAttendance(UUID runId, BulkDecideNoAttendanceRequest req, String actorEmail) {
        requireEditableRun(runId);
        if (NoAttendanceReviewDecision.DEDUCT_FROM_LEAVE.equals(req.getAction()) && req.getSelectedLeaveTypeId() == null) {
            throw new IllegalArgumentException("selectedLeaveTypeId is required for DEDUCT_FROM_LEAVE");
        }
        if (NoAttendanceReviewDecision.NO_ACTION.equals(req.getAction()) && (req.getComment() == null || req.getComment().isBlank())) {
            throw new IllegalArgumentException("comment is required for NO_ACTION");
        }

        List<PayrollRunReviewItem> items = payrollRunReviewItemRepository.findByIdIn(req.getItemIds());
        if (items.size() != req.getItemIds().size()
                || items.stream().anyMatch(i -> !i.getPayrollRun().getId().equals(runId))) {
            throw new NoSuchElementException("One or more review items not found on this run");
        }
        if (items.stream().anyMatch(i -> !PayrollRunReviewStepType.NO_ATTENDANCE.equals(i.getStepType()))) {
            throw new IllegalArgumentException("One or more items are not NO_ATTENDANCE items");
        }
        if (NoAttendanceReviewDecision.DEDUCT_FROM_LEAVE.equals(req.getAction())) requireLeaveFor(runId, items, req.getSelectedLeaveTypeId());

        User actor = requireActor(actorEmail);
        LocalDateTime decidedAt = LocalDateTime.now();
        payrollRunReviewItemRepository.bulkDecide(req.getItemIds(), req.getAction(), req.getSelectedLeaveTypeId(),
                req.getComment(), actor.getId(), decidedAt);

        auditService.log(actor.getId(), "PAYROLL_RUN_REVIEW_NO_ATTENDANCE_DECIDED", runId, null,
                auditSnapshot.toJson(Map.of("action", req.getAction(), "itemIds", req.getItemIds())));

        stepService.touch(runId, PayrollRunStep.LEAVE_ATTENDANCE, actor.getId());
        recordStepIfComplete(runId, PayrollRunReviewStepType.NO_ATTENDANCE, actor.getId());
        return toResponses(payrollRunReviewItemRepository.findByIdIn(req.getItemIds()));
    }

    /** "Deduct from leave" is only accepted for days the balance covers, counting the days already decided that way in this run. */
    private void requireLeaveFor(UUID runId, List<PayrollRunReviewItem> deciding, UUID leaveTypeId) {
        LeaveType type = absenceLeaveService.requireDeductible(leaveTypeId);
        Set<UUID> decidingIds = deciding.stream().map(PayrollRunReviewItem::getId).collect(Collectors.toSet());
        Map<UUID, List<LocalDate>> dates = new LinkedHashMap<>();
        deciding.forEach(i -> dates.computeIfAbsent(i.getEmployeeId(), k -> new ArrayList<>()).add(i.getItemDate()));
        for (PayrollRunReviewItem i : payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.NO_ATTENDANCE)) {
            if (!decidingIds.contains(i.getId()) && dates.containsKey(i.getEmployeeId()) && leaveTypeId.equals(i.getSelectedLeaveTypeId())
                    && NoAttendanceReviewDecision.DEDUCT_FROM_LEAVE.equals(i.getDecision())) dates.get(i.getEmployeeId()).add(i.getItemDate());
        }
        Set<UUID> shortOf = absenceLeaveService.shortOf(type, dates);
        if (!shortOf.isEmpty()) {
            throw new IllegalArgumentException("Not enough " + type.getName() + " for these days: " + namesOf(shortOf)
                    + ". Choose another leave type or mark the days as LOP.");
        }
    }

    /** Run locked: the days decided as "Deduct from leave" leave the balances. Stops the lock when a balance no longer covers them. */
    @Transactional
    public void applyLeaveDeductions(UUID runId, UUID actorId) {
        record Key(UUID employee, UUID type) {}
        Map<Key, List<LocalDate>> days = new LinkedHashMap<>();
        for (PayrollRunReviewItem i : payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.NO_ATTENDANCE)) {
            if (!NoAttendanceReviewDecision.DEDUCT_FROM_LEAVE.equals(i.getDecision()) || i.getSelectedLeaveTypeId() == null) continue;
            days.computeIfAbsent(new Key(i.getEmployeeId(), i.getSelectedLeaveTypeId()), k -> new ArrayList<>()).add(i.getItemDate());
        }
        Set<UUID> shortOf = new LinkedHashSet<>();
        days.forEach((k, dates) -> {
            if (!absenceLeaveService.debit(k.employee(), k.type(), dates, runId, actorId)) shortOf.add(k.employee());
        });
        if (!shortOf.isEmpty()) {
            throw new IllegalStateException("Cannot lock — there is no longer enough leave for the days deducted on the \"No Attendance\" step: "
                    + namesOf(shortOf) + ". Decide those days again.");
        }
    }

    /** Run unlocked: the balances get those days back until the run is locked again. */
    @Transactional
    public void giveBackLeaveDeductions(UUID runId, UUID actorId) {
        absenceLeaveService.giveBack(runId, actorId);
    }

    private String namesOf(Set<UUID> employeeIds) {
        return employeeRepository.findAllById(employeeIds).stream().map(Employee::getFullName).sorted().collect(Collectors.joining(", "));
    }

    /** PRK-01 Activity panel: log once when a review step has no pending items left. */
    private void recordStepIfComplete(UUID runId, String stepType, UUID actorId) {
        if (isStepComplete(runId, stepType)) {
            eventService.recordStepCompleted(runId, actorId,
                    PayrollRunReviewStepType.LEAVE_APPLIED.equals(stepType) ? "Leave Applied"
                            : PayrollRunReviewStepType.LEAVE_DEBT.equals(stepType) ? "Leave Debts" : "No Attendance");
        }
    }

    /** Review decisions are inputs: read-only once the run is LOCKED. */
    private PayrollRun requireEditableRun(UUID runId) {
        PayrollRun run = requireRun(runId);
        if (!PayrollRunStatus.isEditable(run.getStatus())) {
            throw new IllegalStateException("This run is LOCKED — unlock it to change review decisions");
        }
        return run;
    }

    private void decide(PayrollRunReviewItem item, String decision, UUID actorId) {
        item.setDecision(decision);
        item.setDecidedBy(actorId);
        item.setDecidedAt(LocalDateTime.now());
    }

    private PayrollRun requireRun(UUID runId) {
        return payrollRunRepository.findById(runId)
                .orElseThrow(() -> new NoSuchElementException("Payroll run not found: " + runId));
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private Map<String, Object> itemSnapshot(PayrollRunReviewItem i) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("employeeId", i.getEmployeeId());
        snapshot.put("itemDate", i.getItemDate());
        snapshot.put("decision", i.getDecision());
        return snapshot;
    }

    /** Single-item callers only — see {@link #toResponses} for the batch-resolving equivalent
     *  every list/bulk endpoint uses instead (one {@code findAllById} per distinct id across the
     *  whole batch, not one {@code findById} per item — the same per-item-round-trip mistake
     *  {@link #bulkDecideNoAttendance} itself was just fixed for, just one call deeper). */
    private String displayName(UUID userId) {
        if (userId == null) return null;
        return employeeRepository.findById(userId).map(Employee::getFullName)
                .orElseGet(() -> userRepository.findById(userId).map(User::getEmail).orElse("Unknown"));
    }

    /** Batch display-name resolution for a list of items: one {@code findAllById} across every
     *  distinct employeeId/decidedBy in the whole list (falling back to {@code userRepository} only
     *  for whichever ids aren't employees), instead of {@link #displayName} being called per item
     *  per field — the latter is a real N+1 (seen: ~340 individual lookups for one 169-item bulk
     *  decide, the dominant cost once the write itself stopped round-tripping per row). */
    private List<PayrollRunReviewItemResponse> toResponses(List<PayrollRunReviewItem> items) {
        Set<UUID> ids = new HashSet<>();
        for (PayrollRunReviewItem i : items) {
            if (i.getEmployeeId() != null) ids.add(i.getEmployeeId());
            if (i.getDecidedBy() != null) ids.add(i.getDecidedBy());
        }
        Map<UUID, String> namesById = new HashMap<>();
        if (!ids.isEmpty()) {
            for (Employee e : employeeRepository.findAllById(ids)) {
                namesById.put(e.getUserId(), e.getFullName());
            }
            Set<UUID> remaining = new HashSet<>(ids);
            remaining.removeAll(namesById.keySet());
            if (!remaining.isEmpty()) {
                for (User u : userRepository.findAllById(remaining)) {
                    namesById.put(u.getId(), u.getEmail());
                }
            }
        }
        // PN-02: flag penalty items whose underlying penalty is disputed, so the reviewer sees it before deciding.
        Map<UUID, String> disputeStatusByPenalty = new HashMap<>();
        List<UUID> penaltyIds = items.stream().filter(i -> PayrollReviewItemSourceType.PENALTY.equals(i.getSourceType()) && i.getSourceId() != null)
                .map(PayrollRunReviewItem::getSourceId).distinct().toList();
        if (!penaltyIds.isEmpty()) {
            penaltyDisputeRepository.findByPenaltyIdIn(penaltyIds).forEach(d -> disputeStatusByPenalty.put(d.getPenaltyId(), d.getStatus()));
        }
        return items.stream().map(i -> toResponse(i, namesById, disputeStatusByPenalty)).collect(Collectors.toList());
    }

    private PayrollRunReviewItemResponse toResponse(PayrollRunReviewItem i) {
        Map<UUID, String> disputes = new HashMap<>();
        if (PayrollReviewItemSourceType.PENALTY.equals(i.getSourceType()) && i.getSourceId() != null) {
            penaltyDisputeRepository.findByPenaltyId(i.getSourceId()).ifPresent(d -> disputes.put(d.getPenaltyId(), d.getStatus()));
        }
        return toResponse(i, null, disputes);
    }

    private PayrollRunReviewItemResponse toResponse(PayrollRunReviewItem i, Map<UUID, String> namesById, Map<UUID, String> disputeStatusByPenalty) {
        return PayrollRunReviewItemResponse.builder()
                .id(i.getId())
                .payrollRunId(i.getPayrollRun().getId())
                .employeeId(i.getEmployeeId())
                .employeeName(namesById != null ? resolveName(namesById, i.getEmployeeId()) : displayName(i.getEmployeeId()))
                .stepType(i.getStepType())
                .sourceType(i.getSourceType())
                .sourceId(i.getSourceId())
                .itemDate(i.getItemDate())
                .days(i.getDays())
                .leaveTypeName(i.getLeaveTypeName())
                .decision(i.getDecision())
                .selectedLeaveTypeId(i.getSelectedLeaveTypeId())
                .comment(i.getComment())
                .decidedByName(namesById != null ? resolveName(namesById, i.getDecidedBy()) : displayName(i.getDecidedBy()))
                .decidedAt(i.getDecidedAt())
                .notInPayslip(PayrollRunStatus.PROCESSED.equals(i.getPayrollRun().getStatus()) && notInPayslip(i))
                .disputeStatus(i.getSourceId() != null ? disputeStatusByPenalty.get(i.getSourceId()) : null)
                .build();
    }

    private String resolveName(Map<UUID, String> namesById, UUID id) {
        if (id == null) return null;
        return namesById.getOrDefault(id, "Unknown");
    }
}
