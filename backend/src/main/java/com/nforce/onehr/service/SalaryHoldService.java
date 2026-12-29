package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.CreateSalaryHoldRequest;
import com.nforce.onehr.dto.payroll.SalaryHoldResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.springframework.beans.factory.ObjectProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * US-C26 (ONEHR-579) — both "Hold processing" and "Hold payout", see {@link SalaryHold}'s own
 * Javadoc for the full split. A {@link SalaryHoldType#PROCESSING} hold only ever affects a future
 * {@code PayrollRunService#generateDraft} regenerate, so it's gated to the run's DRAFT status —
 * same guard {@code AdHocPaymentService}/{@code AdHocDeductionService} already use. Released after the run is LOCKED, the
 * employee has no payslip in it, so what they would have been paid becomes arrears in their next payroll. A {@link
 * SalaryHoldType#PAYOUT} hold is designed to outlive DRAFT: it can be created any time before the
 * run is DISBURSED (too late — the one moment it's meant to intercept has already happened), and
 * released any time after — releasing one against an already-DISBURSED run pays that employee now
 * by flipping their already-built {@link com.nforce.onehr.entity.Payslip#isPaymentWithheld()} back
 * off, rather than waiting on some later run that may never come.
 */
@Service
@RequiredArgsConstructor
public class SalaryHoldService {

    private final SalaryHoldRepository salaryHoldRepository;
    private final PayrollRunRepository payrollRunRepository;
    private final PayslipRepository payslipRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final PayrollRunStepService stepService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final PayrollRunEligibilityService eligibilityService;
    private final ArrearsService arrearsService;
    // PayrollRunService uses this service through PayrollRunSettlementService, so it is looked up when used.
    private final ObjectProvider<PayrollRunService> payrollRunService;

    @Transactional
    public SalaryHoldResponse create(UUID runId, CreateSalaryHoldRequest req, String actorEmail) {
        PayrollRun run = requireRun(runId);
        if (SalaryHoldType.PROCESSING.equals(req.getType())) {
            if (!PayrollRunStatus.isEditable(run.getStatus())) {
                throw new IllegalStateException("A PROCESSING hold can only be created while the run is not LOCKED (currently " + run.getStatus() + ")");
            }
        } else if (PayrollRunStatus.LOCKED.equals(run.getStatus())) {
            throw new IllegalStateException("A PAYOUT hold must be created before the run is locked (currently LOCKED)");
        }

        if (!employeeRepository.existsById(req.getEmployeeId())) {
            throw new NoSuchElementException("Employee not found: " + req.getEmployeeId());
        }
        if (!eligibilityService.eligibleEmployeeIds(run).contains(req.getEmployeeId())) {
            throw new IllegalArgumentException("This payroll does not pay this employee: they are not in its pay group or were not employed in the cycle");
        }
        if (salaryHoldRepository.existsByPayrollRunIdAndEmployeeIdAndStatus(runId, req.getEmployeeId(), SalaryHoldStatus.ACTIVE)) {
            throw new IllegalArgumentException("Employee " + req.getEmployeeId() + " already has an active hold on this run");
        }

        User actor = requireActor(actorEmail);
        SalaryHold hold = salaryHoldRepository.save(SalaryHold.builder()
                .payrollRun(run)
                .employeeId(req.getEmployeeId())
                .reason(req.getReason().trim())
                .holdType(req.getType())
                .createdBy(actor.getId())
                .build());

        stepService.touch(runId, PayrollRunStep.HOLDS_ARREARS, actor.getId());
        auditService.log(actor.getId(), "PAYROLL_SALARY_HOLD_CREATED", hold.getId(), null, auditSnapshot.toJson(holdSnapshot(hold)));
        return toResponse(hold);
    }

    @Transactional
    public SalaryHoldResponse release(UUID runId, UUID holdId, String actorEmail) {
        PayrollRun run = requireRun(runId);
        SalaryHold hold = salaryHoldRepository.findById(holdId)
                .orElseThrow(() -> new NoSuchElementException("Salary hold not found: " + holdId));
        if (!hold.getPayrollRun().getId().equals(runId)) {
            throw new IllegalArgumentException("Salary hold " + holdId + " does not belong to run " + runId);
        }
        if (!SalaryHoldStatus.ACTIVE.equals(hold.getStatus())) {
            throw new IllegalStateException("Only an ACTIVE hold can be released (currently " + hold.getStatus() + ")");
        }
        // Until the run is locked, releasing a PROCESSING hold just brings the employee back at the next Process Payroll.
        // After that the run has no payslip for them, so the pay it left out is owed as arrears.
        boolean owedAsArrears = SalaryHoldType.PROCESSING.equals(hold.getHoldType()) && !PayrollRunStatus.isEditable(run.getStatus());

        User actor = requireActor(actorEmail);
        if (owedAsArrears) raiseArrears(run, hold, actorEmail);
        String before = auditSnapshot.toJson(holdSnapshot(hold));
        hold.setStatus(SalaryHoldStatus.RELEASED);
        hold.setReleasedBy(actor.getId());
        hold.setReleasedAt(java.time.LocalDateTime.now());
        hold = salaryHoldRepository.save(hold);

        // US-C26 "Hold payout": if the run was already disbursed with this employee's payment
        // withheld, releasing the hold pays them now — flip the already-built payslip's flag
        // rather than waiting on some later run that may never come.
        if (SalaryHoldType.PAYOUT.equals(hold.getHoldType()) && PayrollRunStatus.LOCKED.equals(run.getStatus())) {
            payslipRepository.findByPayrollRunIdAndEmployeeId(runId, hold.getEmployeeId())
                    .ifPresent(p -> { p.setPaymentWithheld(false); payslipRepository.save(p); });
        }

        stepService.touch(runId, PayrollRunStep.HOLDS_ARREARS, actor.getId());
        auditService.log(actor.getId(), "PAYROLL_SALARY_HOLD_RELEASED", hold.getId(), before, auditSnapshot.toJson(holdSnapshot(hold)));
        return toResponse(hold);
    }

    private void raiseArrears(PayrollRun run, SalaryHold hold, String actorEmail) {
        UUID employeeId = hold.getEmployeeId();
        LocalDate lastDay = employeeRepository.findById(employeeId).map(Employee::getLastWorkingDay).orElse(null);
        if (lastDay != null && !lastDay.isAfter(run.getCycleEnd())) {
            throw new IllegalStateException("This employee left in this cycle, so no later payroll can pay the arrears. "
                    + "Unlock the run, release the hold and process the payroll again");
        }
        if (!eligibilityService.eligibleEmployeeIds(run).contains(employeeId)) {
            throw new IllegalStateException("This payroll does not pay this employee: they are not in its pay group or were not employed in the cycle");
        }
        BigDecimal net = payrollRunService.getObject().heldNetPay(run, employeeId, actorEmail);
        arrearsService.createPending(employeeId, run.getPayGroupId(), net,
                "Salary hold released: pay for the cycle " + run.getCycleStart() + "-" + run.getCycleEnd(),
                ArrearsSourceType.HOLD_RELEASE, run.getCycleStart(), run.getCycleEnd(), actorEmail);
    }

    @Transactional(readOnly = true)
    public List<SalaryHoldResponse> list(UUID runId) {
        requireRun(runId);
        return salaryHoldRepository.findByPayrollRunId(runId).stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    private PayrollRun requireRun(UUID runId) {
        return payrollRunRepository.findById(runId)
                .orElseThrow(() -> new NoSuchElementException("Payroll run not found: " + runId));
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private Map<String, Object> holdSnapshot(SalaryHold h) {
        return Map.of(
                "payrollRunId", h.getPayrollRun().getId(),
                "employeeId", h.getEmployeeId(),
                "reason", h.getReason(),
                "holdType", h.getHoldType(),
                "status", h.getStatus());
    }

    private SalaryHoldResponse toResponse(SalaryHold h) {
        return SalaryHoldResponse.builder()
                .id(h.getId())
                .payrollRunId(h.getPayrollRun().getId())
                .employeeId(h.getEmployeeId())
                .reason(h.getReason())
                .holdType(h.getHoldType())
                .status(h.getStatus())
                .createdByName(employeeRepository.findById(h.getCreatedBy()).map(Employee::getFullName)
                        .orElseGet(() -> userRepository.findById(h.getCreatedBy()).map(User::getEmail).orElse("Unknown")))
                .createdAt(h.getCreatedAt())
                .releasedByName(h.getReleasedBy() != null
                        ? employeeRepository.findById(h.getReleasedBy()).map(Employee::getFullName)
                                .orElseGet(() -> userRepository.findById(h.getReleasedBy()).map(User::getEmail).orElse("Unknown"))
                        : null)
                .releasedAt(h.getReleasedAt())
                .build();
    }
}
