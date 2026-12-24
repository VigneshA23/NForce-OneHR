package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.CreateSalaryHoldRequest;
import com.nforce.onehr.dto.payroll.PreApprovalSummaryResponse.DraftSettlementItem;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * PRK-04 — what Process Payroll does with the New Joinees &amp; Exits step:
 * <ul>
 *   <li><b>Hold salary</b>: an ACTIVE payout hold is placed on the run (released again if the action changes);</li>
 *   <li><b>Pay as arrears next month</b>: the employee gets no payslip this month and a pending arrears row for what
 *       they would have been paid, which the next run picks up (kept in step on every re-process);</li>
 *   <li><b>Full &amp; Final</b>: a finalised settlement goes onto the leaver's payslip as its own lines.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class PayrollRunSettlementService {

    static final String EARNING_COMPONENT = "Full & Final Settlement";
    static final String DEDUCTION_COMPONENT = "Full & Final Recovery";
    static final String HOLD_REASON = "Pay action: hold salary (joiner / exit)";
    private static final String ARREARS_REASON = "Pay deferred from this cycle (joiner / exit pay action)";

    private static final Map<String, String> LINE_LABELS = Map.of(
            ExitSettlementLine.LEAVE_ENCASHMENT, "Leave Encashment", ExitSettlementLine.GRATUITY, "Gratuity",
            ExitSettlementLine.REIMBURSEMENT, "Reimbursement", ExitSettlementLine.BONUS, "Bonus", ExitSettlementLine.LOAN, "Loan Recovery",
            ExitSettlementLine.NOTICE_RECOVERY, "Notice Recovery", ExitSettlementLine.CLEARANCE_DUES, "Clearance Dues",
            ExitSettlementLine.ASSET_RECOVERY, "Asset Recovery", ExitSettlementLine.TDS, "TDS");

    private final PayrollRunPayActionRepository payActionRepository;
    private final SalaryHoldRepository salaryHoldRepository;
    private final SalaryHoldService salaryHoldService;
    private final ArrearsRepository arrearsRepository;
    private final ArrearsService arrearsService;
    private final ExitFnfService fnfService;
    private final SalaryComponentRepository salaryComponentRepository;
    private final PayrollRunEligibilityService eligibilityService;
    private final EmployeeRepository employeeRepository;
    private final PayrollRunRepository payrollRunRepository;

    /** A settlement line as it is posted on a payslip. */
    public record Posting(SalaryComponent component, String name, BigDecimal amount, boolean earning) {}

    /**
     * Applies the HOLD choices (places or releases payout holds) and returns the employees whose pay is deferred to
     * the next month, who must be left out of this run's payslips.
     */
    @Transactional
    public Set<UUID> applyPayActions(PayrollRun run, String actorEmail) {
        Set<UUID> deferred = new HashSet<>();
        List<PayrollRunPayAction> actions = payActionRepository.findByPayrollRunId(run.getId());
        // Older runs could hold actions for people of another pay group: this run no longer pays them.
        Set<UUID> covered = actions.isEmpty() ? Set.of() : new HashSet<>(eligibilityService.eligibleEmployeeIds(run));
        for (PayrollRunPayAction a : actions) {
            if (!covered.contains(a.getEmployeeId())) continue;
            boolean activeHold = a.getSalaryHoldId() != null && salaryHoldRepository.findById(a.getSalaryHoldId())
                    .map(h -> SalaryHoldStatus.ACTIVE.equals(h.getStatus())).orElse(false);
            if (PayrollRunPayAction.HOLD.equals(a.getPayAction())) {
                if (!activeHold && !salaryHoldRepository.existsByPayrollRunIdAndEmployeeIdAndStatus(run.getId(), a.getEmployeeId(), SalaryHoldStatus.ACTIVE)) {
                    CreateSalaryHoldRequest req = new CreateSalaryHoldRequest();
                    req.setEmployeeId(a.getEmployeeId());
                    req.setReason(a.getComment() == null ? HOLD_REASON : HOLD_REASON + ": " + a.getComment());
                    req.setType(SalaryHoldType.PAYOUT);
                    a.setSalaryHoldId(salaryHoldService.create(run.getId(), req, actorEmail).getId());
                    payActionRepository.save(a);
                }
            } else if (a.getSalaryHoldId() != null) {
                if (activeHold) salaryHoldService.release(run.getId(), a.getSalaryHoldId(), actorEmail);
                a.setSalaryHoldId(null);
                payActionRepository.save(a);
            }
            if (PayrollRunPayAction.ARREARS_NEXT.equals(a.getPayAction())) deferred.add(a.getEmployeeId());
        }
        return deferred;
    }

    /**
     * Creates (or updates) the pending arrears for each deferred employee, from what they would have been paid, and
     * drops pending arrears of people whose action is no longer "pay as arrears". Already-applied arrears are left alone.
     */
    @Transactional
    public void settleDeferred(PayrollRun run, Map<UUID, BigDecimal> netByEmployee, String actorEmail) {
        for (PayrollRunPayAction a : payActionRepository.findByPayrollRunId(run.getId())) {
            List<Arrears> existing = arrearsRepository.findByEmployeeIdAndSourceTypeAndSourceCycleStartAndSourceCycleEnd(
                    a.getEmployeeId(), ArrearsSourceType.PAY_DEFERRED, run.getCycleStart(), run.getCycleEnd());
            List<Arrears> pending = existing.stream().filter(r -> ArrearsStatus.PENDING.equals(r.getStatus())).toList();
            BigDecimal net = PayrollRunPayAction.ARREARS_NEXT.equals(a.getPayAction()) ? netByEmployee.get(a.getEmployeeId()) : null;
            if (net == null || net.signum() <= 0) {
                arrearsRepository.deleteAll(pending);
            } else if (!pending.isEmpty()) {
                pending.get(0).setAmount(net);
                arrearsRepository.save(pending.get(0));
            } else if (existing.isEmpty()) {
                arrearsService.createPending(a.getEmployeeId(), run.getPayGroupId(), net, ARREARS_REASON,
                        ArrearsSourceType.PAY_DEFERRED, run.getCycleStart(), run.getCycleEnd(), actorEmail);
            }
        }
    }

    /** Called at the start of a Process Payroll so only settlements that are finalised right now end up on the run. */
    @Transactional
    public void resetSettlements(UUID runId) {
        fnfService.releaseRun(runId);
    }

    /** The leaver's finalised settlement as payslip lines (empty when it is a draft or there is none). */
    @Transactional
    public List<Posting> settlementPostings(PayrollRun run, UUID employeeId) {
        List<Posting> out = new ArrayList<>();
        for (ExitFnfService.RunLine l : fnfService.claimForRun(employeeId, run.getCycleStart(), run.getCycleEnd(), run.getId())) {
            boolean earning = ExitSettlementLine.EARNING.equals(l.direction());
            SalaryComponent component = salaryComponentRepository.findByNameIgnoreCase(earning ? EARNING_COMPONENT : DEDUCTION_COMPONENT)
                    .filter(SalaryComponent::isActive)
                    .orElseThrow(() -> new IllegalStateException("The salary component \"" + (earning ? EARNING_COMPONENT : DEDUCTION_COMPONENT)
                            + "\" is missing or inactive, so the finalised settlement cannot be added to the payslip"));
            String name = "F&F - " + LINE_LABELS.getOrDefault(l.lineType(), l.description());
            out.add(new Posting(component, name.length() > 50 ? name.substring(0, 50) : name, l.amount(), earning));
        }
        return out;
    }

    /** Exit cases of this cycle whose settlement is still a draft: shown as a warning when locking. */
    @Transactional(readOnly = true)
    public List<DraftSettlementItem> draftSettlements(UUID runId) {
        PayrollRun run = payrollRunRepository.findById(runId).orElseThrow(() -> new NoSuchElementException("Payroll run not found"));
        List<ExitFnfService.CycleEntry> drafts = fnfService.cycleEntries(eligibilityService.eligibleEmployeeIds(run), run.getCycleStart(), run.getCycleEnd())
                .stream().filter(c -> !c.finalized()).toList();
        Map<UUID, Employee> people = employeeRepository.findAllById(drafts.stream().map(ExitFnfService.CycleEntry::employeeId).toList()).stream()
                .collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
        return drafts.stream().map(c -> new DraftSettlementItem(c.employeeId(),
                people.containsKey(c.employeeId()) ? people.get(c.employeeId()).getFullName() : "Unknown", c.lastWorkingDay())).toList();
    }
}
