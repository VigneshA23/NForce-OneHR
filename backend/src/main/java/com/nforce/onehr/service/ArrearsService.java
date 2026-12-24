package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.ArrearsResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Keka's "Arrears" step — see {@link Arrears}'s own doc comment for the three triggers and the
 * PENDING -> APPLIED lifecycle. This service owns creation (one shared entry point every trigger
 * calls) and read access; applying a PENDING row into a real {@link
 * com.nforce.onehr.entity.PayslipLineItem} happens inside {@code PayrollRunService#buildPayslip}
 * itself, alongside where statutory deductions already get turned into line items the same way.
 */
@Service
@RequiredArgsConstructor
public class ArrearsService {

    private final ArrearsRepository arrearsRepository;
    private final EmployeeRepository employeeRepository;
    private final PayslipRepository payslipRepository;
    private final PayrollRunRepository payrollRunRepository;
    private final LopReversalRequestRepository lopReversalRequestRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    /** No-op (returns null) for a zero delta — nothing to correct, so nothing worth a row. */
    @Transactional
    public Arrears createPending(UUID employeeId, UUID payGroupId, BigDecimal amount, String reason,
                                  String sourceType, LocalDate sourceCycleStart, LocalDate sourceCycleEnd, String actorEmail) {
        return createPending(employeeId, payGroupId, amount, reason, sourceType, sourceCycleStart, sourceCycleEnd, null, null, actorEmail);
    }

    /**
     * @param sourceId the LOP reversal request this pays back, or null
     * @param days     the loss of pay days it gives back (negative = more loss of pay), or null when it isn't about days
     */
    @Transactional
    public Arrears createPending(UUID employeeId, UUID payGroupId, BigDecimal amount, String reason, String sourceType,
                                  LocalDate sourceCycleStart, LocalDate sourceCycleEnd, UUID sourceId, BigDecimal days, String actorEmail) {
        if (amount.signum() == 0) {
            return null;
        }
        User actor = requireActor(actorEmail);
        Arrears row = Arrears.builder()
                .employeeId(employeeId).payGroupId(payGroupId).amount(amount).reason(reason)
                .sourceType(sourceType).sourceCycleStart(sourceCycleStart).sourceCycleEnd(sourceCycleEnd)
                .sourceId(sourceId).days(days)
                .createdBy(actor.getId())
                .build();
        row = arrearsRepository.save(row);
        auditService.log(actor.getId(), "ARREARS_CREATED", row.getId(), null, auditSnapshot.toJson(snapshot(row)));
        return row;
    }

    /**
     * What this run should pay or recover: pending rows from cycles that started before the run's own. A row is never
     * paid in the cycle it corrects - that cycle's own payslip carries the corrected figures once it is calculated again.
     */
    @Transactional(readOnly = true)
    public List<Arrears> findPendingFor(UUID employeeId, LocalDate runCycleStart) {
        return arrearsRepository.findByEmployeeIdAndStatus(employeeId, ArrearsStatus.PENDING).stream()
                .filter(a -> a.getSourceCycleStart().isBefore(runCycleStart)).toList();
    }

    /** Puts the row on this run. False when another run took it in the meantime: it must not be paid here as well. */
    @Transactional
    public boolean markApplied(Arrears row, UUID runId) {
        return arrearsRepository.claim(row.getId(), runId) == 1;
    }

    /**
     * Before a run's payslips are calculated again: every row on the run is pending once more, so the calculation picks
     * it up again and it is paid exactly once however often the payroll is processed.
     */
    @Transactional
    public void releaseRun(UUID runId) {
        arrearsRepository.releaseRun(runId);
    }

    /** {@link #releaseRun} for a single recalculated payslip. */
    @Transactional
    public void releaseRun(UUID runId, UUID employeeId) {
        arrearsRepository.releaseRunForEmployee(runId, employeeId);
    }

    /**
     * An unlocked cycle is being calculated again for {@code employeeIds}: the new payslips already use today's salary,
     * leave, loss of pay and holds, so the corrections raised while the cycle was locked would pay the same thing twice.
     * They are removed (the audit trail keeps them). A LOP reversal request stays owed: it corrects the payslip from
     * outside and is not part of the calculation. A row sitting on another run that is not locked is taken off it; that
     * run cannot be locked until it is processed again ({@link #requireRunCurrent}).
     */
    @Transactional
    public void absorbCycle(PayrollRun run, Collection<UUID> employeeIds, UUID actorId) {
        Set<UUID> people = new HashSet<>(employeeIds);
        List<Arrears> rows = arrearsRepository.findBySourceCycleStartAndSourceCycleEnd(run.getCycleStart(), run.getCycleEnd())
                .stream().filter(a -> people.contains(a.getEmployeeId())).toList();
        if (rows.isEmpty()) return;
        Set<UUID> lockedRuns = lockedRunIds(rows);
        for (Arrears a : rows) {
            if (a.getAppliedToRunId() != null && lockedRuns.contains(a.getAppliedToRunId())) continue;
            boolean absorbed = a.getSourceId() == null && !ArrearsSourceType.PAY_DEFERRED.equals(a.getSourceType());
            if (absorbed) {
                auditService.log(actorId, "ARREARS_ABSORBED", a.getId(), auditSnapshot.toJson(snapshot(a)), null);
                arrearsRepository.delete(a);
            } else if (a.getAppliedToRunId() != null) {
                a.setStatus(ArrearsStatus.PENDING);
                a.setAppliedToRunId(null);
                arrearsRepository.save(a);
            }
        }
    }

    /** Unlocking a cycle whose corrections were already paid in another locked payroll would pay them twice. */
    @Transactional(readOnly = true)
    public void requireCorrectionsUnpaid(PayrollRun run) {
        Set<UUID> people = payslipRepository.findByPayrollRunId(run.getId()).stream().map(Payslip::getEmployeeId).collect(Collectors.toSet());
        List<Arrears> rows = arrearsRepository.findBySourceCycleStartAndSourceCycleEnd(run.getCycleStart(), run.getCycleEnd()).stream()
                .filter(a -> people.contains(a.getEmployeeId()) && a.getAppliedToRunId() != null && !a.getAppliedToRunId().equals(run.getId()))
                .toList();
        if (!rows.isEmpty() && !lockedRunIds(rows).isEmpty()) {
            throw new IllegalStateException("Cannot unlock: arrears for this month were already paid in a later LOCKED payroll");
        }
    }

    /**
     * The arrears on the run must be exactly the ones its payslips show; they stop matching when an earlier month was
     * unlocked and calculated again after this run was processed. {@code paidByEmployee} is each payslip's arrears
     * lines less its recoveries.
     */
    @Transactional(readOnly = true)
    public void requireRunCurrent(UUID runId, Map<UUID, BigDecimal> paidByEmployee) {
        Map<UUID, BigDecimal> difference = new HashMap<>(paidByEmployee);
        arrearsRepository.findByAppliedToRunId(runId).forEach(a -> difference.merge(a.getEmployeeId(), a.getAmount().negate(), BigDecimal::add));
        if (difference.values().stream().anyMatch(v -> v.signum() != 0)) {
            throw new IllegalStateException("Arrears changed after the payroll was processed; process the payroll again before locking");
        }
    }

    private Set<UUID> lockedRunIds(List<Arrears> rows) {
        Set<UUID> ids = rows.stream().map(Arrears::getAppliedToRunId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (ids.isEmpty()) return Set.of();
        return payrollRunRepository.findAllById(ids).stream().filter(r -> PayrollRunStatus.LOCKED.equals(r.getStatus()))
                .map(PayrollRun::getId).collect(Collectors.toSet());
    }

    /**
     * Loss of pay days of each (locked) payslip that were already given back, whichever way: LOP reversal requests that
     * are not rejected, an override of the cycle's loss of pay, or cancelled unpaid leave. Keyed by payslip id. Every
     * one of those routes checks this first, so the same day is never paid back twice.
     */
    @Transactional(readOnly = true)
    public Map<UUID, BigDecimal> lopDaysGivenBack(List<Payslip> payslips) {
        if (payslips.isEmpty()) return Map.of();
        Map<UUID, BigDecimal> out = new HashMap<>();
        for (LopReversalRequest r : lopReversalRequestRepository.findByPayslipIdIn(payslips.stream().map(Payslip::getId).toList())) {
            if (!LopReversalRequest.REJECTED.equals(r.getStatus())) out.merge(r.getPayslipId(), r.getReversalDays(), BigDecimal::add);
        }
        Map<UUID, List<Arrears>> byEmployee = arrearsRepository.findByEmployeeIdIn(payslips.stream().map(Payslip::getEmployeeId).distinct().toList())
                .stream().filter(a -> a.getSourceId() == null)
                .filter(a -> ArrearsSourceType.LOP_REVERSAL.equals(a.getSourceType()) || ArrearsSourceType.LEAVE_CANCEL.equals(a.getSourceType()))
                .collect(Collectors.groupingBy(Arrears::getEmployeeId));
        for (Payslip p : payslips) {
            for (Arrears a : byEmployee.getOrDefault(p.getEmployeeId(), List.of())) {
                if (a.getSourceCycleStart().equals(p.getPayrollRun().getCycleStart()) && a.getSourceCycleEnd().equals(p.getPayrollRun().getCycleEnd())) {
                    out.merge(p.getId(), daysOf(a, p), BigDecimal::add);
                }
            }
        }
        return out;
    }

    /** Rows from before V375 have no days: they were priced at gross / cycle days, which gives the days back. */
    private static BigDecimal daysOf(Arrears a, Payslip p) {
        if (a.getDays() != null) return a.getDays();
        if (p.getGrossPay().signum() == 0) return BigDecimal.ZERO;
        return a.getAmount().multiply(BigDecimal.valueOf(p.getCycleDays())).divide(p.getGrossPay(), 2, RoundingMode.HALF_UP);
    }

    /** Status of the arrears raised for each LOP reversal request; a request without any is absent. */
    @Transactional(readOnly = true)
    public Optional<Arrears> findBySource(UUID sourceId) {
        return arrearsRepository.findBySourceId(sourceId);
    }

    @Transactional(readOnly = true)
    public List<ArrearsResponse> listForRun(UUID runId) {
        List<UUID> employeeIds = payslipRepository.findByPayrollRunId(runId).stream().map(Payslip::getEmployeeId).toList();
        if (employeeIds.isEmpty()) {
            return List.of();
        }
        Map<UUID, String> nameByEmployeeId = employeeRepository.findAllByIdWithDepartment(employeeIds).stream()
                .collect(Collectors.toMap(Employee::getUserId, Employee::getFullName));

        return arrearsRepository.findByEmployeeIdIn(employeeIds).stream()
                .sorted(Comparator.comparing(Arrears::getCreatedAt).reversed())
                .map(r -> ArrearsResponse.builder()
                        .id(r.getId()).employeeId(r.getEmployeeId()).employeeName(nameByEmployeeId.getOrDefault(r.getEmployeeId(), "Unknown"))
                        .amount(r.getAmount()).reason(r.getReason()).sourceType(r.getSourceType())
                        .sourceCycleStart(r.getSourceCycleStart()).sourceCycleEnd(r.getSourceCycleEnd())
                        .status(r.getStatus()).appliedToRunId(r.getAppliedToRunId()).createdAt(r.getCreatedAt())
                        .build())
                .toList();
    }

    private Map<String, Object> snapshot(Arrears r) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("amount", r.getAmount());
        snapshot.put("reason", r.getReason());
        snapshot.put("sourceType", r.getSourceType());
        snapshot.put("sourceCycleStart", r.getSourceCycleStart());
        snapshot.put("sourceCycleEnd", r.getSourceCycleEnd());
        if (r.getDays() != null) snapshot.put("days", r.getDays());
        return snapshot;
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }
}
