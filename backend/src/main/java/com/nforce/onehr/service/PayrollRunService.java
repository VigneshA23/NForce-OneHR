package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * US-C08 (ONEHR-614), Phase 3 — the payroll run: generates a DRAFT batch of payslips for a pay
 * cycle, carries it through DRAFT → SUBMITTED → APPROVED → DISBURSED (US-C11 audits every
 * transition), reconciles before submission (US-C10), supports whole-run rollback (US-C27), and
 * routes {@link #approve} through the same {@code ApprovalRule} chain EXPENSE uses (US-C09).
 *
 * <h2>US-C09 — the approval chain</h2>
 * <p>{@link #submit} snapshots the routing decision from whichever {@code ApprovalRule} is active
 * for {@code PAYROLL_RUN} (see {@link ApprovalRuleEvaluationService#evaluatePayrollRun}) onto the
 * run's {@code approvalStages}/{@code pendingApprovalStage}, exactly like {@code ExpenseService}
 * snapshots its own routing at submission rather than re-evaluating later. {@link #approve}
 * advances {@code pendingApprovalStage} one stage at a time; status stays SUBMITTED across every
 * intermediate stage (no new status value — Decision #2's vocabulary stays settled) and only
 * flips to APPROVED once the last stage clears. A single actor who holds every remaining stage's
 * role (e.g. a Super Admin on a HR_ADMIN→SUPER_ADMIN chain) clears the whole chain in one call —
 * same multi-layer collapse as {@code ExpenseService#finalApprove}. No active rule for
 * {@code PAYROLL_RUN} means a single HR_ADMIN-only stage: the exact single-step behavior this app
 * shipped with before this story, so an un-configured deployment is unaffected.
 *
 * <h2>US-C25 — ad-hoc deduction installments</h2>
 * <p>{@link #buildPayslip} applies one {@link AdHocDeductionInstallment} per ACTIVE {@link
 * AdHocDeduction} the employee has, for whatever's left of {@link
 * AdHocDeduction#getRemainingBalance()} (capped at {@code installmentAmount}). Idempotent under
 * regeneration: an installment already recorded for this exact {@code (deduction, run)} pair is
 * reused verbatim rather than decrementing the balance a second time (see that entity's own
 * Javadoc) — only a run that has never seen this deduction before creates a new one and advances
 * the balance. {@link #rollbackWholeRun} reverses every installment tied to the rolled-back run
 * (restores the balance, deletes the row, reopens a COMPLETED plan if it was this installment that
 * completed it) so a discarded run never permanently shortchanges or overcharges the recovery.
 *
 * <h2>US-C26 — salary hold (both "Hold processing" and "Hold payout")</h2>
 * <p>{@link #generateDraft} excludes any employee with an ACTIVE {@link SalaryHoldType#PROCESSING}
 * {@link SalaryHold} on this exact run entirely from the next build — no payslip, no line items,
 * not counted in {@code employeeCount} — matching Keka's own "Hold processing" (confirmed against
 * its help docs 2026-11-05): zero statutory deductions, as if they had no effective compensation
 * this cycle. Keka's distinct "Hold payout" ({@link SalaryHoldType#PAYOUT}) is processed normally
 * — statutory deductions apply, nothing about {@link #buildPayslip} changes — and is only
 * intercepted at {@link #disburse} time, which flags that one employee's {@link
 * Payslip#isPaymentWithheld()} instead of paying them (still whole-run otherwise). See {@link
 * SalaryHold}'s own Javadoc for the full split and {@code SalaryHoldService} for both types'
 * create/release rules.
 *
 * <h2>US-C22/US-C23 — "Leave Applied" and "No Attendance" review steps</h2>
 * <p>{@link #buildPayslip} calls {@link PayrollRunReviewService#generateItemsForEmployee} right
 * after each employee's {@link PayrollLopCalculationService#recomputeWithDetails}, and {@link
 * #submit} won't let a run leave DRAFT while either step still has a PENDING item ({@link
 * PayrollRunReviewService#isStepComplete}). See {@code PayrollRunReviewService} and {@link
 * PayrollRunReviewItem} for the full design — what's genuinely new versus reused, and the
 * deliberate asymmetry between a rejected PENALTY item (durable) and a rejected LEAVE_UNPAID item
 * (review-item-only, reset on the next regenerate).
 *
 * <h2>Which employees are included</h2>
 * <p>The run's own pay group only: the pay group on the {@link EmployeeCompensation} in force on the cycle's
 * last day. See {@link PayrollRunEligibilityService}, which also lists who is not covered so nobody is missed.
 *
 * <h2>Processing again</h2>
 * <p>A run can be processed any number of times. Each pass updates the payslips in place, so released, paid and
 * payment mode state survive; gives back the arrears the run had taken and takes them again, so each is paid
 * exactly once ({@link ArrearsService}); and keeps the review decisions.
 *
 * <h2>Payslip computation — every formula assumption, explicit</h2>
 * <p>Confirmed against a real Keka "Update Annual salary structure" screenshot (2026-11-05, the
 * org's actual 2026-27 structure) where it could be checked; still a defensible reading where it
 * couldn't (PF/ESI/TDS are deliberately out of scope — see below).
 * <ol>
 *   <li><b>Structure component values are ANNUAL, like Keka's own screen says</b> ("Update Annual
 *       salary structure") — confirmed directly: that screen shows Conveyance Allowance as a fixed
 *       {@code 19200}, which is exactly {@code 1,600/month × 12}, not 1,600 itself. So a FIXED
 *       value and every resolved PERCENT_OF_* value here is an annual figure; only the very last
 *       step (after every component is resolved) divides by 12 to get the
 *       per-cycle base, before proration. Getting this backwards (treating a FIXED value as
 *       already monthly) would silently overpay a FIXED component 12×.</li>
 *   <li><b>Resolution order, confirmed against the real structure</b> (Basic {@code =[GROSS]*0.5},
 *       HRA {@code =[BASIC]*0.4}, LTA {@code =[BASIC]*0.2}, Conveyance fixed, Other Allowances the
 *       balancing remainder — "5 components," matching US-C01's own calc types exactly): FIXED
 *       components take their literal (annual) value. PERCENT_OF_COMPONENT components resolve in
 *       dependency order (iterative, handles an arbitrary non-cyclic chain; throws on a cycle,
 *       which US-C01's own validation doesn't by itself rule out across more than two components).
 *       PERCENT_OF_GROSS components compute as {@code value% × annual CTC} — "Gross" is simplified
 *       to equal annual CTC here, since no employer-only-contribution component type exists in the
 *       catalog yet (the real structure's Employer PF/Gratuity, which actually do separate Gross
 *       from CTC, live outside the structure's own component list — US-C29's gratuity provision is
 *       a separate ledger, not a payslip line item). BALANCING_REMAINDER = {@code annual CTC −
 *       sum(every other EARNING-type component computed so far)}.</li>
 *   <li><b>PF, ESI and Professional Tax ARE computed, as of US-C13 Phase 3</b> — by
 *       {@link StatutoryDeductionService}, called right after the ad-hoc deduction installment loop
 *       below, reading whichever {@link StatutoryRule} version was effective for this cycle's own
 *       end date. PF Employee = {@code 12% × Basic} (this payslip's own, already-prorated Basic —
 *       read back from the structure component literally named "Basic", not re-derived from annual
 *       CTC), flat-capped at 12% of a wage ceiling that itself changed mid-2026 (₹15,000 before 17
 *       Sep 2026 per the Code on Social Security 2020 notification, ₹25,000 from the employee's
 *       October 2026 payslip onward — confirmed to the rupee against a real payslip: ₹19,058 Basic
 *       × 12% = ₹2,286.96 → ₹2,287). This supersedes an earlier, wrong {@code (CTC−HRA)×12%}
 *       reading (from a Keka screenshot, under the OLD ceiling) that real post-revision payslips
 *       disproved. The one-cycle-lag question this note used to flag as "observed but not yet
 *       HR-confirmed" IS resolved — Rohit confirmed directly it was a one-off manual override
 *       ("we did the override thats why this had happened, going forward it will consider the
 *       actual basic"), not a standing rule, so PF reads the CURRENT cycle's Basic. ESI uses an
 *       industry-standard default (0.75% employee, ₹21,000 monthly eligibility ceiling — up to it,
 *       {@code grossPay × rate}; above it, not deducted at all) flagged as a best-effort default,
 *       not yet HR-confirmed. Professional Tax is country-level only, not per-state, because
 *       {@code Location.state} is null on every real location today — a real data gap, not a design
 *       choice. <b>Gratuity and TDS remain deliberately NOT computed</b>: Gratuity is an
 *       employer-side accrual that's never a payslip line item (needs its own provision ledger,
 *       US-C29, unbuilt); TDS needs full annual income-tax slab computation across other income and
 *       exemptions (Phase 5/US-C14, unbuilt) — {@code cap}/{@code useLowerOfCap} below were reserved
 *       for it and still aren't applied to anything.
 *       <p><b>None of PF/ESI/PT's numbers — rates, ceilings, the flat PT amount — are hardcoded as
 *       Java constants.</b> They live in {@link StatutoryRule} (US-C13): HR edits them (rate,
 *       ceiling, whatever else a slab needs) through that story's admin UI as effective-dated,
 *       versioned {@code slabConfig} JSON, and the computation reads the row effective for the
 *       payslip's own period — the same way a {@link com.nforce.onehr.entity.SalaryStructureComponent}'s
 *       percentage is an HR-entered value, never a constant in this class. A rate change must be a
 *       data change HR makes through the UI, never a deploy.</li>
 *   <li><b>cap/useLowerOfCap are NOT applied to the paid amount in this story.</b> They read as
 *       exemption-calculation fields for TDS (a Phase 5/US-C14 concern, unbuilt), not as a ceiling
 *       on take-home pay — applying them here risked silently underpaying someone on a guessed
 *       interpretation. Revisit once TDS computation exists and the real intent is confirmed.</li>
 *   <li><b>Proration</b> combines LOP (US-C04) and joiner/exit (US-C07) into one factor:
 *       {@code (employedDays − lopDays) / cycleDays}, clamped at 0 — not two separately multiplied
 *       fractions, which would double-penalize the overlap between "not yet employed" and
 *       "unpaid." Applied only to components with {@code SalaryComponent.prorateOnLop = true}
 *       (one flag governs both kinds of proration — there's no separate joiner/exit-proration flag
 *       in the catalog); confirmed Conveyance is the one recurring component that opts out
 *       ("all components except conveyance are reduced proportionally").</li>
 *   <li><b>A salary change inside the cycle is split by days</b>: the old salary for the days before the
 *       effective date and the new one from it, each with the loss of pay that falls on its days. PF, ESI and the
 *       other statutory rules then read the combined Basic and gross. See {@link SalaryMonthCalculator}.</li>
 *   <li><b>Rounding:</b> every stored amount is HALF_UP to 2 decimals (Decision #10, rounding
 *       rule, is still unconfirmed).</li>
 *   <li><b>US-C24 ad-hoc payments and US-C25 ad-hoc deduction installments are never prorated</b>,
 *       regardless of the catalog component's own {@code prorateOnLop} flag — a one-off
 *       bonus/OT/referral amount or a fixed recovery installment an HR Admin explicitly set for
 *       this exact cycle isn't a recurring entitlement to scale down for a partial month; both are
 *       added/deducted at face value, same as Conveyance's own prorateOnLop=false treatment but
 *       for a different reason (deliberate exception, not a catalog property).</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
public class PayrollRunService {

    private static final Set<String> EARNING_TYPES = SalaryMonthCalculator.EARNING_TYPES;
    private static final Set<String> DEDUCTION_TYPES = SalaryMonthCalculator.DEDUCTION_TYPES;
    private static final String ARREARS_LINE = "Arrears";
    private static final String ARREARS_RECOVERY_LINE = "Arrears Recovery";

    private final PayrollRunRepository payrollRunRepository;
    private final PayslipRepository payslipRepository;
    private final PayslipLineItemRepository payslipLineItemRepository;
    private final PayGroupRepository payGroupRepository;
    private final EmployeeCompensationRepository employeeCompensationRepository;
    private final SalaryStructureComponentRepository salaryStructureComponentRepository;
    private final PayrollLopCalculationService payrollLopCalculationService;
    private final PayrollProrationService payrollProrationService;
    private final AdHocPaymentRepository adHocPaymentRepository;
    private final RecurringAdHocPaymentRuleRepository recurringAdHocPaymentRuleRepository;
    private final AdHocDeductionRepository adHocDeductionRepository;
    private final AdHocDeductionInstallmentRepository adHocDeductionInstallmentRepository;
    private final SalaryHoldRepository salaryHoldRepository;
    private final PayrollRunReviewService payrollRunReviewService;
    private final LeaveDebtService leaveDebtService;
    private final SalaryStructureResolutionService salaryStructureResolutionService;
    private final StatutoryDeductionService statutoryDeductionService;
    private final ArrearsService arrearsService;
    private final SalaryComponentRepository salaryComponentRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final PayslipService payslipService;
    private final PayRegisterExcelService payRegisterExcelService;
    private final PayrollRunEventService eventService;
    private final ArrearsRepository arrearsRepository;
    private final PayrollRunReviewItemRepository payrollRunReviewItemRepository;
    private final BankTransferExcelService bankTransferExcelService;
    private final OtCalculationRepository otCalculationRepository;
    /** LV-05: confirmed year-end leave encashments are added to the next draft as ad-hoc payments. */
    private final LeaveEncashmentService leaveEncashmentService;
    /** PRK-04: pay actions of joiners / leavers and finalised Full & Final settlements. */
    private final PayrollRunSettlementService settlementService;
    private final PayrollRunEligibilityService eligibilityService;
    private final LopReversalService lopReversalService;

    /** Catalog component (V251) that automated overtime is posted under. */
    static final String OT_COMPONENT_NAME = "Over Time (OT)";

    // Default-timeout (30s, see application.yml) is sized for this app's normal transactions,
    // which are short and single-method. This one isn't: it loops once per included employee,
    // and each iteration makes ~10-15 sequential round trips (LOP recompute, review-item
    // generation, proration, structure/line-item writes) against the same shared Neon pooled
    // endpoint — so its real cost scales with employee count, not with "one request." Even two
    // employees were enough to trip the 30s ceiling on an ordinary (not even unusually slow)
    // round-trip pace. Overridden here rather than raising the global default, which would blunt
    // real-stall protection for every other, genuinely short, transaction in the app.
    // Bumped 180->600 (2026-11-19): even 180s was observed timing out mid-regenerate for just 11
    // employees against this endpoint on a slow day — this is a stopgap to unblock testing, not a
    // real fix. The real fix is batching this loop's per-employee round trips (bulk-fetch LOP/
    // proration/structure data for every included employee up front, outside the loop) so the
    // round-trip count stops scaling with employee count at all; worth doing if this recurs.
    /**
     * PRK-01 — opens the run for the cycle containing {@code referenceDate}: creates it in OPEN status and
     * calculates nothing (no payslips). Idempotent — opening a month that already has a run returns it.
     */
    @Transactional(timeout = 600)
    public PayrollRunResponse open(GenerateDraftRequest req, String actorEmail) {
        PayGroup payGroup = payGroupRepository.findById(req.getPayGroupId())
                .orElseThrow(() -> new NoSuchElementException("Pay group not found: " + req.getPayGroupId()));
        PayCycleWindow window = payGroup.resolveCycle(req.getReferenceDate() != null ? req.getReferenceDate() : LocalDate.now());

        Optional<PayrollRun> existing = payrollRunRepository
                .findByPayGroupIdAndCycleStartAndCycleEnd(payGroup.getId(), window.start(), window.end());
        if (existing.isPresent()) return toRunResponse(existing.get());

        User actor = requireActor(actorEmail);
        PayrollRun run = payrollRunRepository.save(PayrollRun.builder()
                .payGroupId(payGroup.getId())
                .cycleStart(window.start())
                .cycleEnd(window.end())
                .status(PayrollRunStatus.OPEN)
                .totalGross(BigDecimal.ZERO)
                .totalDeductions(BigDecimal.ZERO)
                .totalNet(BigDecimal.ZERO)
                .build());
        eventService.record(run.getId(), PayrollRunEvent.OPENED, actor.getId(), null);
        // PRK-03: the Leave & Attendance review items exist from the moment the run is opened.
        payrollRunReviewService.generateItemsForRun(run, actorEmail);
        auditService.log(actor.getId(), "PAYROLL_RUN_OPENED", run.getId(), null, auditSnapshot.toJson(runSnapshot(run)));
        return toRunResponse(run);
    }

    /**
     * PRK-01 Process Payroll — calculates every payslip (everyone except employees on a processing hold) and moves
     * the run to PROCESSED. Can be run again any number of times until the run is locked: each pass rebuilds the
     * payslips from current data.
     */
    // Default-timeout (30s, see application.yml) is sized for this app's normal transactions,
    // which are short and single-method. This one isn't: it loops once per included employee,
    // and each iteration makes ~10-15 sequential round trips (LOP recompute, review-item
    // generation, proration, structure/line-item writes) against the same shared Neon pooled
    // endpoint — so its real cost scales with employee count, not with "one request."
    // Bumped 180->600 (2026-11-19) after even 180s timed out for 11 employees on a slow day; the real fix is
    // batching the per-employee round trips so the count stops scaling with employee count.
    @Transactional(timeout = 600)
    public PayrollRunResponse process(UUID runId, String actorEmail) {
        PayrollRun run = requireRun(runId);
        if (PayrollRunStatus.LOCKED.equals(run.getStatus())) {
            throw new IllegalStateException("Run is LOCKED — unlock it before processing again");
        }
        UUID payGroupId = run.getPayGroupId();
        PayGroup payGroup = payGroupRepository.findById(payGroupId)
                .orElseThrow(() -> new NoSuchElementException("Pay group not found: " + payGroupId));
        PayCycleWindow window = new PayCycleWindow(run.getCycleStart(), run.getCycleEnd());

        if (PayrollRunStatus.PROCESSED.equals(run.getStatus())) {
            run.setRegenerateCount(run.getRegenerateCount() + 1);
        }
        run = payrollRunRepository.save(run);

        UUID actorId = requireActor(actorEmail).getId();
        // PRK-04: settlements are claimed again below, so only the ones finalised right now end up on this run.
        settlementService.resetSettlements(run.getId());
        // The same for arrears: whatever this run had taken is owed again, and is taken again by the payslips below.
        arrearsService.releaseRun(run.getId());

        // Only this run's pay group, and only those employed in the cycle (a salary row can start before the joining
        // date or stay open after the exit). See PayrollRunEligibilityService, which the review steps use as well.
        PayrollRunEligibilityService.Coverage coverage = eligibilityService.coverage(run);
        if (coverage.covered().isEmpty() && coverage.notEmployed().isEmpty() && coverage.paidInAnotherRun().isEmpty()) {
            throw new IllegalArgumentException("No employee in the pay group \"" + payGroup.getName() + "\" has a salary on " + window.end()
                    + ". Assign salaries under Payroll Setup > Employee Compensation first");
        }

        // US-C26 "Hold processing": an employee with an ACTIVE PROCESSING-type SalaryHold on THIS
        // run is excluded entirely — no payslip, no line items, not counted — same as if they had
        // no effective compensation this cycle. Checked against run.getId(), so a hold created
        // before this regenerate takes effect now; one created after still needs the next
        // regenerate to apply. PAYOUT-type holds do NOT exclude — they're processed normally and
        // only intercepted later, at disburse() time.
        Set<UUID> heldEmployeeIds = salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(run.getId(), SalaryHoldType.PROCESSING);

        // PRK-04: "Hold salary" places a payout hold; "Pay as arrears next month" leaves the employee out of this run.
        Set<UUID> deferredEmployeeIds = settlementService.applyPayActions(run, actorEmail);
        List<EmployeeCompensation> deferredCompensations = new ArrayList<>();
        List<EmployeeCompensation> included = new ArrayList<>();
        for (EmployeeCompensation comp : coverage.covered()) {
            if (heldEmployeeIds.contains(comp.getEmployeeId())) continue;
            if (deferredEmployeeIds.contains(comp.getEmployeeId())) deferredCompensations.add(comp);
            else included.add(comp);
        }
        Set<UUID> calculatedIds = Stream.concat(included.stream(), deferredCompensations.stream())
                .map(EmployeeCompensation::getEmployeeId).collect(Collectors.toSet());

        // US-C22/US-C23: people this pass does not calculate keep no undecided review items (they would block the lock).
        payrollRunReviewService.deleteUndecidedExcept(run.getId(), calculatedIds);

        // Payslips are updated in place so that their released / paid state survives; only the ones of people who are
        // no longer in the run are removed.
        Map<UUID, Payslip> existingPayslips = removePayslipsOfOthers(run.getId(),
                included.stream().map(EmployeeCompensation::getEmployeeId).collect(Collectors.toSet()));

        // The new payslips already use today's salary, leave and holds, so corrections raised while this cycle was
        // locked must not be paid on top.
        arrearsService.absorbCycle(run, Stream.concat(calculatedIds.stream(), heldEmployeeIds.stream()).collect(Collectors.toSet()), actorId);

        // Every salary in force on any day of the cycle, for the split when one changes inside it.
        Map<UUID, List<EmployeeCompensation>> salariesByEmployee = employeeCompensationRepository
                .findAllEffectiveBetween(window.start(), window.end()).stream()
                .filter(c -> calculatedIds.contains(c.getEmployeeId()))
                .collect(Collectors.groupingBy(EmployeeCompensation::getEmployeeId));

        // Recurring ad-hoc payment rules (e.g. a standing monthly Food Allowance) — applied BEFORE
        // the buildPayslip loop below, which is what actually turns an AdHocPayment row into a
        // payslip line item by reading adHocPaymentRepository.findByPayrollRunIdAndEmployeeId per
        // employee. Safe on a regenerate: skips employees who already have this exact component in
        // this run (AdHocPayment rows aren't wiped on regenerate — see that class's own Javadoc),
        // so it can never double an employee up across repeated regenerates of the same run.
        applyActiveRecurringAdHocPaymentRules(run, payGroup.getId(),
                included.stream().map(EmployeeCompensation::getEmployeeId).collect(Collectors.toList()));
        // LV-05: year-end leave encashments waiting for payroll join this run as "Leave Encashment" ad-hoc payments
        // (once added they belong to this run, so a regenerate never adds them twice).
        leaveEncashmentService.attachPending(run,
                included.stream().map(EmployeeCompensation::getEmployeeId).collect(Collectors.toList()), actorId);

        BigDecimal totalGross = BigDecimal.ZERO;
        BigDecimal totalDeductions = BigDecimal.ZERO;
        for (EmployeeCompensation comp : included) {
            PayslipBuild build = buildPayslip(comp, salariesByEmployee.getOrDefault(comp.getEmployeeId(), List.of()),
                    existingPayslips.get(comp.getEmployeeId()), window, payGroup.getId(), run, actorEmail);
            totalGross = totalGross.add(build.grossPay);
            totalDeductions = totalDeductions.add(build.totalDeductions);
        }

        Map<UUID, BigDecimal> deferredNet = new HashMap<>();
        for (EmployeeCompensation comp : deferredCompensations) {
            deferredNet.put(comp.getEmployeeId(), deferredNetPay(comp, salariesByEmployee.getOrDefault(comp.getEmployeeId(), List.of()), window, payGroup.getId(), run, actorEmail));
        }
        settlementService.settleDeferred(run, deferredNet, actorEmail);

        String before = auditSnapshot.toJson(runSnapshot(run));
        run.setEmployeeCount(included.size());
        run.setTotalGross(totalGross);
        run.setTotalDeductions(totalDeductions);
        run.setTotalNet(totalGross.subtract(totalDeductions));
        run.setStatus(PayrollRunStatus.PROCESSED);
        run.setProcessedAt(LocalDateTime.now());
        run.setProcessedBy(actorId);
        run = payrollRunRepository.save(run);

        eventService.record(run.getId(), PayrollRunEvent.PROCESSED, actorId, included.size() + " employees");
        auditService.log(actorId, "PAYROLL_RUN_PROCESSED", run.getId(), before, auditSnapshot.toJson(runSnapshot(run)));

        return toRunResponse(run);
    }

    /**
     * Clears the run's payslip lines, removes the payslips of people outside {@code keep} and returns the others by
     * employee. Refuses when a payslip to remove was already paid or has a LOP reversal request on it.
     */
    private Map<UUID, Payslip> removePayslipsOfOthers(UUID runId, Set<UUID> keep) {
        List<Payslip> current = payslipRepository.findByPayrollRunId(runId);
        List<Payslip> dropped = current.stream().filter(p -> !keep.contains(p.getEmployeeId())).toList();
        if (!dropped.isEmpty()) {
            List<UUID> paid = dropped.stream().filter(p -> p.getPaidAt() != null).map(Payslip::getEmployeeId).toList();
            if (!paid.isEmpty()) {
                throw new IllegalStateException("Already marked as paid for this month, so they cannot be left out of it: "
                        + names(paid) + ". Remove their processing hold or \"pay as arrears\" choice, then process again");
            }
            Set<UUID> withRequests = lopReversalService.payslipsWithRequests(dropped.stream().map(Payslip::getId).toList());
            if (!withRequests.isEmpty()) {
                throw new IllegalStateException("There is a LOP reversal request on this month's payslip, so it cannot be removed: "
                        + names(dropped.stream().filter(p -> withRequests.contains(p.getId())).map(Payslip::getEmployeeId).toList()));
            }
        }
        payslipLineItemRepository.deleteByPayrollRunId(runId);
        if (!dropped.isEmpty()) payslipRepository.deleteByIds(dropped.stream().map(Payslip::getId).toList());
        return current.stream().filter(p -> keep.contains(p.getEmployeeId())).collect(Collectors.toMap(Payslip::getEmployeeId, p -> p));
    }

    /** "Asha Rao, Ravi Kumar and 3 more" */
    private String names(Collection<UUID> employeeIds) {
        List<String> names = employeeRepository.findAllById(employeeIds).stream().map(Employee::getFullName).filter(Objects::nonNull).sorted().toList();
        if (names.isEmpty()) return employeeIds.size() + " employee(s)";
        return names.size() <= 3 ? String.join(", ", names)
                : String.join(", ", names.subList(0, 3)) + " and " + (names.size() - 3) + " more";
    }

    /** One {@code findEmployeeIdsByPayrollRunIdAndComponentName} and one {@code saveAll} per
     *  active rule — not a per-employee round trip — same batching discipline as {@code
     *  AdHocPaymentService#bulkAdd}, which this mirrors (that one is actor-triggered from the Run
     *  console; this one is system-triggered from every generateDraft call). */
    private void applyActiveRecurringAdHocPaymentRules(PayrollRun run, UUID payGroupId, List<UUID> employeeIds) {
        List<RecurringAdHocPaymentRule> rules = recurringAdHocPaymentRuleRepository.findActiveForPayGroup(payGroupId);
        if (rules.isEmpty() || employeeIds.isEmpty()) return;

        LocalDateTime addedAt = LocalDateTime.now();
        List<AdHocPayment> toCreate = new ArrayList<>();
        for (RecurringAdHocPaymentRule rule : rules) {
            Set<UUID> alreadyCovered = new HashSet<>(
                    adHocPaymentRepository.findEmployeeIdsByPayrollRunIdAndComponentName(run.getId(), rule.getComponentName()));
            for (UUID employeeId : employeeIds) {
                if (alreadyCovered.contains(employeeId)) continue;
                toCreate.add(AdHocPayment.builder()
                        .payrollRun(run)
                        .employeeId(employeeId)
                        .componentId(rule.getComponentId())
                        .componentName(rule.getComponentName())
                        .componentType(rule.getComponentType())
                        .amount(rule.getAmount())
                        .reason(rule.getReason())
                        .addedBy(rule.getCreatedBy())
                        .addedAt(addedAt)
                        .build());
            }
        }
        if (!toCreate.isEmpty()) {
            adHocPaymentRepository.saveAll(toCreate);
        }
    }

    /**
     * PRK-01 Lock Payroll — only a PROCESSED run can be locked; the "Leave Applied" and "No Attendance" review steps
     * must be fully decided and the stored totals must still match the line items. Employees with an active payout hold
     * have their payment flagged as withheld at this point. LOCKED is final: every input step becomes read-only and only
     * {@link #unlock} reopens it.
     */
    @Transactional(timeout = 600)
    public PayrollRunResponse lock(UUID runId, String actorEmail) {
        PayrollRun run = requireRun(runId);
        if (!PayrollRunStatus.PROCESSED.equals(run.getStatus())) {
            throw new IllegalStateException("Only a PROCESSED run can be locked (currently " + run.getStatus() + ")");
        }

        // US-C22/US-C23: both run steps must be fully decided before the run can be locked.
        if (!payrollRunReviewService.isStepComplete(runId, PayrollRunReviewStepType.LEAVE_APPLIED)) {
            throw new IllegalStateException("Cannot lock — the \"Leave Applied\" review step still has pending items");
        }
        if (!payrollRunReviewService.isStepComplete(runId, PayrollRunReviewStepType.NO_ATTENDANCE)) {
            throw new IllegalStateException("Cannot lock — the \"No Attendance\" review step still has pending items");
        }
        // V365: every leave debt decided, and each decision already in the payslips and still matching its debt.
        if (!payrollRunReviewService.isStepComplete(runId, PayrollRunReviewStepType.LEAVE_DEBT)) {
            throw new IllegalStateException("Cannot lock — the \"Leave Debts\" review step still has pending items");
        }
        leaveDebtService.requireSettlementsCurrent(run);
        // Decisions and loss of pay figures changed after Process Payroll are not in the payslips yet.
        Set<UUID> outdated = payrollRunReviewService.employeesToProcessAgain(run, payslipRepository.findByPayrollRunId(runId));
        if (!outdated.isEmpty()) {
            throw new IllegalStateException("Cannot lock — loss of pay changed after the payroll was processed for "
                    + names(outdated) + "; process the payroll again before locking");
        }
        arrearsService.requireRunCurrent(runId, arrearsPaid(runId));

        Map<String, BigDecimal> sums = payslipLineItemRepository.sumAmountByComponentType(runId).stream()
                .collect(Collectors.toMap(row -> (String) row[0], row -> (BigDecimal) row[1]));
        BigDecimal recomputedGross = sumByTypes(sums, EARNING_TYPES);
        BigDecimal recomputedDeductions = sumByTypes(sums, DEDUCTION_TYPES);
        if (recomputedGross.compareTo(run.getTotalGross()) != 0 || recomputedDeductions.compareTo(run.getTotalDeductions()) != 0) {
            throw new IllegalStateException("Reconciliation mismatch — line items no longer match the run's stored totals; process the payroll again before locking");
        }

        // US-C26 "Hold payout": built normally (statutory deductions applied); the payment is withheld rather than paid.
        Set<UUID> payoutHeldEmployeeIds = salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(runId, SalaryHoldType.PAYOUT);
        for (Payslip p : payslipRepository.findByPayrollRunId(runId)) {
            boolean withheld = payoutHeldEmployeeIds.contains(p.getEmployeeId());
            if (p.isPaymentWithheld() != withheld) {
                p.setPaymentWithheld(withheld);
                payslipRepository.save(p);
            }
        }

        User actor = requireActor(actorEmail);
        String before = auditSnapshot.toJson(runSnapshot(run));
        run.setStatus(PayrollRunStatus.LOCKED);
        run.setLockedAt(LocalDateTime.now());
        run.setLockedBy(actor.getId());
        run = payrollRunRepository.save(run);
        // V365: settled leave debts (loss of pay or waived) give the balances their days back.
        leaveDebtService.applySettlements(run.getId(), actor.getId());
        // No Attendance days decided as "Deduct from leave" now leave the employees' balances.
        payrollRunReviewService.applyLeaveDeductions(run.getId(), actor.getId());
        lopReversalService.markPaidByRun(reversalsPaidBy(runId), actor.getId());

        eventService.record(run.getId(), PayrollRunEvent.LOCKED, actor.getId(), null);
        auditService.log(actor.getId(), "PAYROLL_RUN_LOCKED", run.getId(), before, auditSnapshot.toJson(runSnapshot(run)));
        return toRunResponse(run);
    }

    /** What each payslip pays as arrears, less what it recovers. Lines HR added by hand under the same name are not counted. */
    private Map<UUID, BigDecimal> arrearsPaid(UUID runId) {
        Map<UUID, BigDecimal> out = new HashMap<>();
        for (Object[] row : payslipLineItemRepository.findRowsByPayrollRunId(runId)) {
            addArrears(out, (UUID) row[0], (String) row[2], (BigDecimal) row[4]);
        }
        adHocPaymentRepository.findByPayrollRunId(runId).forEach(a -> addArrears(out, a.getEmployeeId(), a.getComponentName(), a.getAmount().negate()));
        adHocDeductionInstallmentRepository.findByPayrollRunId(runId).forEach(i -> addArrears(out, i.getAdHocDeduction().getEmployeeId(),
                i.getAdHocDeduction().getComponentName(), i.getAmount().negate()));
        return out;
    }

    private static void addArrears(Map<UUID, BigDecimal> totals, UUID employeeId, String line, BigDecimal amount) {
        if (ARREARS_LINE.equalsIgnoreCase(line)) totals.merge(employeeId, amount, BigDecimal::add);
        else if (ARREARS_RECOVERY_LINE.equalsIgnoreCase(line)) totals.merge(employeeId, amount.negate(), BigDecimal::add);
    }

    /** The LOP reversal requests whose arrears are on this run. */
    private Set<UUID> reversalsPaidBy(UUID runId) {
        return arrearsRepository.findByAppliedToRunId(runId).stream().map(Arrears::getSourceId).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    /**
     * PRK-01 Unlock — moves a LOCKED run back to PROCESSED. Requires a reason and is blocked while a later month
     * of the same pay group is already locked. Payslips and their ad-hoc deduction installments are left untouched;
     * Process Payroll (idempotent on installments) rebuilds them if the inputs change.
     */
    @Transactional(timeout = 600)
    public PayrollRunResponse unlock(UUID runId, UnlockRunRequest req, String actorEmail) {
        PayrollRun run = requireRun(runId);
        if (!PayrollRunStatus.LOCKED.equals(run.getStatus())) {
            throw new IllegalStateException("Only a LOCKED run can be unlocked (currently " + run.getStatus() + ")");
        }
        if (!payrollRunRepository.findLaterLockedRuns(run.getPayGroupId(), run.getCycleStart()).isEmpty()) {
            throw new IllegalStateException("Cannot unlock: a later month for this pay group is already LOCKED");
        }
        arrearsService.requireCorrectionsUnpaid(run);
        User actor = requireActor(actorEmail);
        String before = auditSnapshot.toJson(runSnapshot(run));
        run.setStatus(PayrollRunStatus.PROCESSED);
        run.setLockedAt(null);
        run.setLockedBy(null);
        // V365: the leave debts this run settled are owed again until it is locked once more.
        leaveDebtService.reverseSettlements(run.getId(), actor.getId());
        payrollRunReviewService.giveBackLeaveDeductions(run.getId(), actor.getId());
        lopReversalService.reopenPaidByRun(reversalsPaidBy(runId));
        run.setLastRolledBackAt(LocalDateTime.now());
        run.setLastRollbackReason(req.getReason().trim());
        run.setLastRolledBackBy(actor.getId());
        run = payrollRunRepository.save(run);

        eventService.record(run.getId(), PayrollRunEvent.UNLOCKED, actor.getId(), req.getReason().trim());
        auditService.log(actor.getId(), "PAYROLL_RUN_UNLOCKED", run.getId(), before, auditSnapshot.toJson(runSnapshot(run)));
        return toRunResponse(run);
    }

    @Transactional(readOnly = true)
    public List<PayrollRunEventResponse> listActivity(UUID runId) {
        requireRun(runId);
        return eventService.list(runId);
    }

    @Transactional(readOnly = true)
    public List<PayrollRunEventResponse> listUnlockHistory(UUID runId) {
        requireRun(runId);
        return eventService.listUnlocks(runId);
    }

    /**
     * US-C10 (Keka-walkthrough amendments, 4 Nov 2026) — the human-readable pre-approval summary:
     * this cycle vs the previous finalized one, status counts, and the per-employee variance list.
     * Read-only and side-effect-free — the hard reconciliation block that actually stops a bad
     * submission already lives in {@link #submit}; this is the reviewer-facing summary layered on
     * top of it, callable at any run status (so it's just as useful to Finance reviewing a
     * SUBMITTED run as to the Payroll Admin preparing a DRAFT one).
     */
    @Transactional(readOnly = true)
    public PreApprovalSummaryResponse getPreApprovalSummary(UUID runId) {
        PayrollRun run = requireRun(runId);
        Optional<PayrollRun> previousRun = payrollRunRepository.findPreviousFinalizedRun(run.getPayGroupId(), run.getCycleStart());

        PeriodTotalsResponse current = periodTotals(run);
        PeriodTotalsResponse previous = previousRun.map(this::periodTotals).orElse(null);

        int onHoldCount = salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(runId, SalaryHoldType.PROCESSING).size();

        // "Needs attention" — every reason an employee isn't cleanly ready for approval, each
        // employee carrying the SPECIFIC reason(s) flagged, not just a bare count a reviewer can't
        // act on. (People this run does not pay at all are on the run summary: see getSummary.)
        Map<UUID, List<String>> needsAttentionReasons = new LinkedHashMap<>();
        // The same three reviews that lock() insists on.
        for (String stepType : List.of(PayrollRunReviewStepType.LEAVE_APPLIED, PayrollRunReviewStepType.NO_ATTENDANCE,
                PayrollRunReviewStepType.LEAVE_DEBT)) {
            String reason = switch (stepType) {
                case PayrollRunReviewStepType.LEAVE_APPLIED -> "Pending Leave Applied review";
                case PayrollRunReviewStepType.NO_ATTENDANCE -> "Pending No Attendance review";
                default -> "Pending Leave Debts review";
            };
            payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(runId, stepType).stream()
                    .filter(i -> LeaveReviewDecision.PENDING.equals(i.getDecision()))
                    .forEach(i -> needsAttentionReasons.computeIfAbsent(i.getEmployeeId(), k -> new ArrayList<>()).add(reason));
        }

        // US-C15: "missing bank details/PAN = processing error" — checked live against CURRENT
        // Employee data (not a snapshot from generation time), so adding the missing detail after
        // the fact correctly clears it here without a regenerate.
        // (Removed 2026-11-20: a "PF enabled but missing UAN" check — pfEnabled defaults off and
        // has no effect on whether PF is actually deducted, which still happens automatically via
        // Location/Country matching a Statutory Rule, same as always; the check only added
        // confusion about needing to toggle a flag nobody actually has to touch.)
        List<Payslip> runPayslips = payslipRepository.findByPayrollRunId(runId);
        addCalculationReasons(run, runPayslips, needsAttentionReasons);
        List<UUID> runEmployeeIds = runPayslips.stream().map(Payslip::getEmployeeId).toList();
        Map<UUID, Employee> runEmployeesById = new LinkedHashMap<>();
        for (Employee e : employeeRepository.findAllById(runEmployeeIds)) {
            runEmployeesById.put(e.getUserId(), e);
            List<String> reasons = needsAttentionReasons.computeIfAbsent(e.getUserId(), k -> new ArrayList<>());
            if (isBlank(e.getBankAccountNumber())) reasons.add("Missing bank account number");
            if (isBlank(e.getBankIfsc())) reasons.add("Missing IFSC code");
            if (isBlank(e.getPanNumber())) reasons.add("Missing PAN");
            if (reasons.isEmpty()) needsAttentionReasons.remove(e.getUserId());
        }

        List<NeedsAttentionItemResponse> needsAttentionDetails = needsAttentionReasons.entrySet().stream()
                .map(entry -> NeedsAttentionItemResponse.builder()
                        .employeeId(entry.getKey())
                        .employeeName(runEmployeesById.containsKey(entry.getKey())
                                ? runEmployeesById.get(entry.getKey()).getFullName() : "Unknown")
                        .reasons(entry.getValue())
                        .build())
                .toList();

        List<EmployeeVarianceResponse> variances = previousRun.map(prev -> buildVariances(run, prev)).orElseGet(List::of);

        return PreApprovalSummaryResponse.builder()
                .current(current)
                .previous(previous)
                .processedCount(run.getEmployeeCount())
                .onHoldCount(onHoldCount)
                .needsAttentionCount(needsAttentionDetails.size())
                .needsAttentionDetails(needsAttentionDetails)
                .variances(variances)
                .draftSettlements(settlementService.draftSettlements(runId))
                .build();
    }

    /** Needs Attention reasons about the figures themselves, as opposed to missing employee details. */
    private void addCalculationReasons(PayrollRun run, List<Payslip> payslips, Map<UUID, List<String>> reasons) {
        if (payslips.isEmpty()) return;
        if (PayrollRunStatus.PROCESSED.equals(run.getStatus())) {
            payrollRunReviewService.employeesToProcessAgain(run, payslips).forEach(id ->
                    addReason(reasons, id, "Loss of pay changed after processing: process the payroll again"));
        }
        for (Payslip p : payslips) {
            if (p.getPaidAt() != null && p.getPaidAmount() != null && p.getPaidAmount().compareTo(p.getNetPay()) != 0) {
                addReason(reasons, p.getEmployeeId(), "Already paid " + p.getPaidAmount().toPlainString() + ", but the payslip is now "
                        + p.getNetPay().toPlainString());
            }
        }
        for (Object[] row : payslipLineItemRepository.findRowsByPayrollRunId(run.getId())) {
            if (((BigDecimal) row[4]).signum() < 0) {
                addReason(reasons, (UUID) row[0], row[2] + " is negative: the salary is too low for its structure");
            }
        }
        Set<UUID> here = payslips.stream().map(Payslip::getEmployeeId).collect(Collectors.toSet());
        for (Payslip other : payslipRepository.findInOtherLockedRuns(run.getId(), run.getCycleStart(), run.getCycleEnd())) {
            if (here.contains(other.getEmployeeId())) {
                addReason(reasons, other.getEmployeeId(), "Also paid in the locked payroll of " + other.getPayrollRun().getCycleStart()
                        + " to " + other.getPayrollRun().getCycleEnd() + ", which shares days with this cycle");
            }
        }
    }

    private static void addReason(Map<UUID, List<String>> reasons, UUID employeeId, String reason) {
        reasons.computeIfAbsent(employeeId, k -> new ArrayList<>()).add(reason);
    }

    /**
     * PRK-01 run header — headcount (with joinees and exits in this cycle), calendar days, processed X/N, and the cost
     * equation with last month's figures. Headcount is live (everyone with compensation who is employed in the cycle), so
     * it is meaningful on an OPEN run that has no payslips yet. Also lists who works in the cycle but is not paid by this run.
     */
    @Transactional(readOnly = true)
    public PayrollRunSummaryResponse getSummary(UUID runId) {
        PayrollRun run = requireRun(runId);
        int total = 0, joinees = 0, exits = 0;
        for (Employee e : employeeRepository.findAllById(eligibilityService.eligibleEmployeeIds(run))) {
            if (e.getJoiningDate() == null) continue;
            LocalDate exitDate = e.getLastWorkingDay();
            total++;
            if (!e.getJoiningDate().isBefore(run.getCycleStart())) joinees++;
            if (exitDate != null && !exitDate.isBefore(run.getCycleStart()) && !exitDate.isAfter(run.getCycleEnd())) exits++;
        }

        PeriodTotalsResponse cur = periodTotals(run);
        PeriodTotalsResponse prev = payrollRunRepository.findPreviousFinalizedRun(run.getPayGroupId(), run.getCycleStart())
                .map(this::periodTotals).orElse(null);
        BigDecimal curCost = cur.getNetPay().add(cur.getTotalDeductions()).add(cur.getEmployerContributions());

        return PayrollRunSummaryResponse.builder()
                .totalEmployees(total).joinees(joinees).exits(exits)
                .calendarDays((int) java.time.temporal.ChronoUnit.DAYS.between(run.getCycleStart(), run.getCycleEnd()) + 1)
                .processedCount(payslipRepository.findByPayrollRunId(runId).size())
                .employeeDeposit(cur.getNetPay()).totalDeductions(cur.getTotalDeductions())
                .totalContributions(cur.getEmployerContributions()).totalPayrollCost(curCost)
                .notCovered(eligibilityService.notCovered(run))
                .otherPayGroups(eligibilityService.otherPayGroups(run))
                .previousEmployeeDeposit(prev == null ? null : prev.getNetPay())
                .previousTotalDeductions(prev == null ? null : prev.getTotalDeductions())
                .previousTotalContributions(prev == null ? null : prev.getEmployerContributions())
                .previousTotalPayrollCost(prev == null ? null : prev.getNetPay().add(prev.getTotalDeductions()).add(prev.getEmployerContributions()))
                .build();
    }

    private PeriodTotalsResponse periodTotals(PayrollRun run) {
        Map<String, BigDecimal> sums = payslipLineItemRepository.sumAmountByComponentType(run.getId()).stream()
                .collect(Collectors.toMap(row -> (String) row[0], row -> (BigDecimal) row[1]));
        return PeriodTotalsResponse.builder()
                .grossPay(run.getTotalGross())
                .totalDeductions(run.getTotalDeductions())
                .netPay(run.getTotalNet())
                .employerContributions(sums.getOrDefault(SalaryComponentType.CONTRIBUTION, BigDecimal.ZERO))
                .employeeCount(run.getEmployeeCount())
                .build();
    }

    // Everyone present in both this run and the previous one whose net pay actually differs, with
    // a best-effort list of likely drivers. Deliberately inclusive rather than exclusive about
    // drivers (an employee can have more than one real cause in the same cycle) — "Other" only
    // appears when nothing concrete was found, so the list is never silently empty for a real
    // change. Not a substitute for actually opening the two payslips; it's a triage aid for the
    // "why did my net change by 15 rupees" queries the team said they get routinely.
    private List<EmployeeVarianceResponse> buildVariances(PayrollRun run, PayrollRun previousRun) {
        Map<UUID, Payslip> current = payslipRepository.findByPayrollRunId(run.getId()).stream()
                .collect(Collectors.toMap(Payslip::getEmployeeId, p -> p));
        Map<UUID, Payslip> previous = payslipRepository.findByPayrollRunId(previousRun.getId()).stream()
                .collect(Collectors.toMap(Payslip::getEmployeeId, p -> p));

        Set<UUID> adHocPaymentEmployeeIds = adHocPaymentRepository.findByPayrollRunId(run.getId()).stream()
                .map(AdHocPayment::getEmployeeId).collect(Collectors.toSet());
        Set<UUID> adHocDeductionEmployeeIds = adHocDeductionInstallmentRepository.findByPayrollRunId(run.getId()).stream()
                .map(i -> i.getAdHocDeduction().getEmployeeId()).collect(Collectors.toSet());
        Set<UUID> arrearsEmployeeIds = arrearsRepository.findByAppliedToRunId(run.getId()).stream()
                .map(Arrears::getEmployeeId).collect(Collectors.toSet());

        List<UUID> commonEmployeeIds = current.keySet().stream().filter(previous::containsKey).toList();
        Map<UUID, Employee> employeesById = employeeRepository.findAllById(commonEmployeeIds).stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e));

        List<EmployeeVarianceResponse> variances = new ArrayList<>();
        for (UUID employeeId : commonEmployeeIds) {
            Payslip cur = current.get(employeeId);
            Payslip prev = previous.get(employeeId);
            BigDecimal delta = cur.getNetPay().subtract(prev.getNetPay());
            if (delta.abs().compareTo(new BigDecimal("0.01")) < 0) continue;

            List<String> drivers = new ArrayList<>();
            if (cur.getLopDays().compareTo(prev.getLopDays()) != 0) drivers.add("LOP change");
            if (cur.getCtc().compareTo(prev.getCtc()) != 0 || salaryChangedInside(cur) || salaryChangedInside(prev)) drivers.add("Salary revision");
            if (arrearsEmployeeIds.contains(employeeId)) drivers.add("Arrears");
            if (adHocPaymentEmployeeIds.contains(employeeId)) drivers.add("Ad-hoc payment");
            if (adHocDeductionEmployeeIds.contains(employeeId)) drivers.add("Ad-hoc deduction");
            BigDecimal curStatutory = sumLineItemsNamed(cur.getId(), "PF", "ESI", "Professional Tax");
            BigDecimal prevStatutory = sumLineItemsNamed(prev.getId(), "PF", "ESI", "Professional Tax");
            if (curStatutory.compareTo(prevStatutory) != 0) drivers.add("Statutory deduction change");
            if (drivers.isEmpty()) drivers.add("Other");

            Employee employee = employeesById.get(employeeId);
            variances.add(EmployeeVarianceResponse.builder()
                    .employeeId(employeeId)
                    .employeeName(employee != null ? employee.getFullName() : "Unknown")
                    .previousNetPay(prev.getNetPay())
                    .currentNetPay(cur.getNetPay())
                    .delta(delta)
                    .drivers(drivers)
                    .build());
        }
        variances.sort(Comparator.comparing((EmployeeVarianceResponse v) -> v.getDelta().abs()).reversed());
        return variances;
    }

    private static boolean salaryChangedInside(Payslip p) {
        PayslipCalculationDetails details = PayslipCalculationDetails.parse(p.getCalculationDetails());
        return details != null && details.salaryParts().size() > 1;
    }

    private BigDecimal sumLineItemsNamed(UUID payslipId, String... componentNames) {
        Set<String> names = Set.of(componentNames);
        return payslipLineItemRepository.findByPayslipId(payslipId).stream()
                .filter(li -> names.contains(li.getComponentName()))
                .map(PayslipLineItem::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Transactional(readOnly = true)
    public PayrollRunResponse get(UUID runId) {
        return toRunResponse(requireRun(runId));
    }

    @Transactional(readOnly = true)
    public List<PayrollRunResponse> list(UUID payGroupId) {
        return payrollRunRepository.findByPayGroupIdOrderByCycleStartDesc(payGroupId).stream()
                .map(this::toRunResponse)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<PayslipResponse> listPayslips(UUID runId) {
        requireRun(runId);
        return payslipRepository.findByPayrollRunId(runId).stream()
                .map(p -> toPayslipResponse(p, payslipLineItemRepository.findByPayslipId(p.getId())))
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public PayslipResponse getPayslip(UUID runId, UUID employeeId) {
        requireRun(runId);
        Payslip payslip = payslipRepository.findByPayrollRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new NoSuchElementException("No payslip for employee " + employeeId + " in run " + runId));
        return toPayslipResponse(payslip, payslipLineItemRepository.findByPayslipId(payslip.getId()));
    }

    /** A period is the {@code yyyy-MM} of the cycle's END date — same convention {@link
     * PayslipService} itself uses, so this run's own cycleEnd is all that's needed to find the
     * matching self-service payslip for this run's own employee. */
    @Transactional(readOnly = true)
    public PayslipService.PayslipFile getPayslipPdf(UUID runId, UUID employeeId, String actorEmail) {
        PayrollRun run = requireRun(runId);
        return payslipService.getPayslipPdf(actorEmail, employeeId, YearMonth.from(run.getCycleEnd()).toString());
    }

    /**
     * Centralized "Distribute Payslips" action on the Payslips tab — one call covers every
     * payslip in the run (or an explicit subset), never a per-employee send button. Only valid
     * once the run is APPROVED or DISBURSED — the same visibility floor {@link PayslipService}
     * itself enforces, so distribution can never run ahead of what's actually renderable.
     *
     * <p>PORTAL sets {@link Payslip#isReleased()} true in bulk — the real gate {@link
     * com.nforce.onehr.repository.PayslipRepository#findVisibleForEmployee} reads, so this is what
     * actually makes a payslip appear under My Finance (nothing does that automatically anymore).
     * EMAIL loops the same {@link PayslipService#sendPayslipEmail} a single-employee send always
     * used, one employee at a time inside its own try/catch, so one bad email address can't abort
     * the rest of the batch.
     */
    @Transactional
    public DistributePayslipsResponse distributePayslips(UUID runId, DistributePayslipsRequest req, String actorEmail) {
        PayrollRun run = requireRun(runId);
        if (!PayrollRunStatus.LOCKED.equals(run.getStatus())) {
            throw new IllegalStateException("Payslips can only be distributed for a LOCKED run (currently " + run.getStatus() + ")");
        }

        List<UUID> targetIds = (req.getEmployeeIds() != null && !req.getEmployeeIds().isEmpty())
                ? req.getEmployeeIds()
                : payslipRepository.findByPayrollRunId(runId).stream().map(Payslip::getEmployeeId).toList();

        int releasedCount = 0;
        if (req.getChannels().contains("PORTAL") && !targetIds.isEmpty()) {
            payslipRepository.releaseByPayrollRunIdAndEmployeeIdIn(runId, targetIds);
            releasedCount = targetIds.size();
        }

        int emailedCount = 0;
        int emailFailedCount = 0;
        if (req.getChannels().contains("EMAIL")) {
            String period = YearMonth.from(run.getCycleEnd()).toString();
            for (UUID employeeId : targetIds) {
                try {
                    if (payslipService.sendPayslipEmail(actorEmail, employeeId, period)) {
                        emailedCount++;
                    } else {
                        emailFailedCount++;
                    }
                } catch (Exception e) {
                    emailFailedCount++;
                }
            }
        }

        User actor = requireActor(actorEmail);
        auditService.log(actor.getId(), "PAYROLL_PAYSLIPS_DISTRIBUTED", run.getId(), null,
                auditSnapshot.toJson(Map.of("channels", req.getChannels(), "released", releasedCount, "emailed", emailedCount, "emailFailed", emailFailedCount)));

        return DistributePayslipsResponse.builder()
                .releasedCount(releasedCount).emailedCount(emailedCount).emailFailedCount(emailFailedCount)
                .build();
    }

    /** "Download All" on the Payslips tab — every payslip in the run, zipped, regardless of
     * distribution state (HR can always pull its own copies). Reuses {@link
     * PayslipService#getPayslipPdf} per employee, same rendering every other admin/self-service
     * download already uses, just packed into one archive instead of N separate downloads. */
    @Transactional(readOnly = true)
    public PayslipService.PayslipFile bulkPayslipPdf(UUID runId, String actorEmail) {
        PayrollRun run = requireRun(runId);
        String period = YearMonth.from(run.getCycleEnd()).toString();
        List<UUID> employeeIds = payslipRepository.findByPayrollRunId(runId).stream().map(Payslip::getEmployeeId).toList();

        return new PayslipService.PayslipFile(payslipService.archive(employeeIds, period, actorEmail).data(), "application/zip",
                "payslips-" + period + ".zip");
    }

    /** "Export to Excel" on the Payslips tab — one Pay Register workbook, one row per employee in
     * the run, every distinct earning/deduction/contribution component across the whole run as its
     * own column (blank for an employee with no line item for it). Column sets are resolved here
     * (ordered by the catalog's own {@code displayOrder}, same convention {@link PayslipService
     * #lines} uses) and handed to {@link PayRegisterExcelService}, which only knows how to lay out
     * a workbook, not how to query payroll data. */
    @Transactional(readOnly = true)
    public PayslipService.PayslipFile payRegisterExcel(UUID runId) {
        PayrollRun run = requireRun(runId);
        List<Payslip> payslips = payslipRepository.findByPayrollRunId(runId);
        List<Object[]> rows = payslipLineItemRepository.findRowsByPayrollRunId(runId);

        List<UUID> employeeIds = payslips.stream().map(Payslip::getEmployeeId).toList();
        Map<UUID, Employee> employees = employeeRepository.findAllById(employeeIds).stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e));

        Map<String, UUID> nameToComponentId = new LinkedHashMap<>();
        Map<String, String> nameToType = new LinkedHashMap<>();
        Map<UUID, Map<String, BigDecimal>> amountsByEmployee = new HashMap<>();
        for (Object[] row : rows) {
            UUID employeeId = (UUID) row[0];
            UUID componentId = (UUID) row[1];
            String name = (String) row[2];
            String type = (String) row[3];
            BigDecimal amount = (BigDecimal) row[4];
            nameToComponentId.putIfAbsent(name, componentId);
            nameToType.putIfAbsent(name, type);
            amountsByEmployee.computeIfAbsent(employeeId, k -> new HashMap<>()).merge(name, amount, BigDecimal::add);
        }

        Map<UUID, SalaryComponent> catalog = salaryComponentRepository.findAllById(nameToComponentId.values()).stream()
                .collect(Collectors.toMap(SalaryComponent::getId, c -> c));
        Comparator<String> byDisplayOrder = Comparator.<String>comparingInt(name -> {
            SalaryComponent c = catalog.get(nameToComponentId.get(name));
            return c == null ? 0 : c.getDisplayOrder();
        }).thenComparing(Comparator.naturalOrder());

        List<String> earningColumns = nameToType.entrySet().stream()
                .filter(e -> EARNING_TYPES.contains(e.getValue())).map(Map.Entry::getKey).sorted(byDisplayOrder).toList();
        List<String> deductionColumns = nameToType.entrySet().stream()
                .filter(e -> DEDUCTION_TYPES.contains(e.getValue())).map(Map.Entry::getKey).sorted(byDisplayOrder).toList();
        List<String> contributionColumns = nameToType.entrySet().stream()
                .filter(e -> SalaryComponentType.CONTRIBUTION.equals(e.getValue())).map(Map.Entry::getKey).sorted(byDisplayOrder).toList();

        int draftNumber = run.getRegenerateCount() + 1;
        byte[] xlsx = payRegisterExcelService.render(new PayRegisterExcelService.Model(
                payslips, employees, amountsByEmployee, earningColumns, deductionColumns, contributionColumns, draftNumber));
        String fileName = "pay-register-" + YearMonth.from(run.getCycleEnd()) + "-draft" + draftNumber + ".xlsx";
        return new PayslipService.PayslipFile(xlsx, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", fileName);
    }

    /**
     * Bank-details ticket (Keka-walkthrough amendments) — the "Bank bulk-upload sheet": bank
     * details + net pay only, for whoever is actually being paid by bank transfer this cycle. Everyone else is on
     * the workbook's second sheet with the reason, and in {@link #bankTransferLeftOut}, so nobody is
     * missed without HR seeing it.
     * "Account Holder Name" uses the employee's own full name — there's no separate
     * account-holder-name field on {@link Employee} today (bank fields were unified with
     * PAN/UAN/ESI storage, not split into their own entity); revisit if a real mismatch case
     * (e.g. a joint account) ever needs one.
     */
    @Transactional(readOnly = true)
    public PayslipService.PayslipFile bankTransferExcel(UUID runId) {
        PayrollRun run = requireRun(runId);
        byte[] xlsx = bankTransferExcelService.render(bankTransfer(runId));
        String fileName = "bank-transfer-" + YearMonth.from(run.getCycleEnd()) + ".xlsx";
        return new PayslipService.PayslipFile(xlsx, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", fileName);
    }

    /** Employees of the run who are not in the bank file, with the reason. */
    @Transactional(readOnly = true)
    public List<BankTransferExcelService.LeftOutRow> bankTransferLeftOut(UUID runId) {
        requireRun(runId);
        return bankTransfer(runId).leftOut();
    }

    private BankTransferExcelService.Model bankTransfer(UUID runId) {
        List<Payslip> payslips = payslipRepository.findByPayrollRunId(runId);
        Set<UUID> payoutHoldEmployeeIds = salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(runId, SalaryHoldType.PAYOUT);
        List<UUID> employeeIds = payslips.stream().map(Payslip::getEmployeeId).toList();
        Map<UUID, Employee> employees = employeeRepository.findAllById(employeeIds).stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e));

        List<BankTransferExcelService.BankTransferRow> rows = new ArrayList<>();
        List<BankTransferExcelService.LeftOutRow> leftOut = new ArrayList<>();
        for (Payslip p : payslips) {
            Employee e = employees.get(p.getEmployeeId());
            String reason = notByBankTransfer(p, e, payoutHoldEmployeeIds.contains(p.getEmployeeId()));
            if (reason == null) {
                rows.add(new BankTransferExcelService.BankTransferRow(e.getFullName(), e.getBankAccountNumber(), e.getBankIfsc(), p.getNetPay()));
            } else {
                leftOut.add(new BankTransferExcelService.LeftOutRow(p.getEmployeeId(), e == null ? "Unknown" : e.getFullName(),
                        e == null ? null : e.getEmployeeCode(), p.getNetPay(), reason));
            }
        }
        leftOut.sort(Comparator.comparing(BankTransferExcelService.LeftOutRow::employeeName, Comparator.nullsLast(String::compareToIgnoreCase)));
        return new BankTransferExcelService.Model(rows, leftOut);
    }

    /** Null when the employee belongs in the bank file. */
    private String notByBankTransfer(Payslip p, Employee e, boolean payoutHold) {
        if (payoutHold || p.isPaymentWithheld()) return "Payout hold";
        if (p.getNetPay().signum() <= 0) return "Nothing to pay";
        if (PayrollOutcomeService.CHEQUE.equals(p.getPaymentMode())) return "Paid by cheque";
        if (PayrollOutcomeService.CASH.equals(p.getPaymentMode())) return "Paid in cash";
        boolean noAccount = e == null || isBlank(e.getBankAccountNumber());
        boolean noIfsc = e == null || isBlank(e.getBankIfsc());
        if (noAccount && noIfsc) return "No bank account number or IFSC code";
        if (noAccount) return "No bank account number";
        return noIfsc ? "No IFSC code" : null;
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * US-C27 "Recalculate payslip": recomputes ONE employee's payslip from current inputs (compensation, ad-hoc
     * payments / deductions, loss of pay, arrears) with the same engine as Process Payroll, without touching anyone
     * else's. Only while the run is PROCESSED. The reason HR gives is kept in the run's activity and the audit log.
     */
    @Transactional
    public PayslipResponse rollbackEmployeePayslip(UUID runId, UUID employeeId, RollbackEmployeePayslipRequest req, String actorEmail) {
        PayrollRun run = requireRun(runId);
        if (!PayrollRunStatus.PROCESSED.equals(run.getStatus())) {
            throw new IllegalStateException("A single payslip can only be recomputed while the run is PROCESSED (currently " + run.getStatus() + ")");
        }
        Payslip existing = payslipRepository.findByPayrollRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new NoSuchElementException("No payslip for employee " + employeeId + " in run " + runId));
        User actor = requireActor(actorEmail);
        EmployeeCompensation comp = employeeCompensationRepository.findByEmployeeIdAndEffectiveAt(employeeId, run.getCycleEnd())
                .orElseThrow(() -> new IllegalStateException("Employee " + employeeId + " has no compensation effective for this cycle — can't recompute"));
        if (!eligibilityService.eligibleEmployeeIds(run).contains(employeeId)) {
            throw new IllegalStateException("This employee is no longer paid by this payroll (another pay group, or not employed in the cycle); process the payroll again");
        }

        String before = auditSnapshot.toJson(payslipSnapshot(existing));

        payslipLineItemRepository.deleteByPayrollRunIdAndEmployeeId(runId, employeeId);
        arrearsService.releaseRun(runId, employeeId);
        arrearsService.absorbCycle(run, List.of(employeeId), actor.getId());

        PayCycleWindow window = new PayCycleWindow(run.getCycleStart(), run.getCycleEnd());
        buildPayslip(comp, employeeCompensationRepository.findByEmployeeIdOrderByEffectiveFromDesc(employeeId), existing,
                window, run.getPayGroupId(), run, actorEmail);

        // Recomputed fresh from every current line item in the run (everyone else's included,
        // unchanged) rather than adjusted by delta — the same reconciliation aggregation #submit
        // uses, so the run's stored totals can never silently drift from SUM(PayslipLineItem).
        Map<String, BigDecimal> sums = payslipLineItemRepository.sumAmountByComponentType(runId).stream()
                .collect(Collectors.toMap(row -> (String) row[0], row -> (BigDecimal) row[1]));
        BigDecimal totalGross = sumByTypes(sums, EARNING_TYPES);
        BigDecimal totalDeductions = sumByTypes(sums, DEDUCTION_TYPES);
        run.setTotalGross(totalGross);
        run.setTotalDeductions(totalDeductions);
        run.setTotalNet(totalGross.subtract(totalDeductions));
        payrollRunRepository.save(run);

        Payslip recomputed = payslipRepository.findByPayrollRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new IllegalStateException("Recompute did not produce a payslip for employee " + employeeId));
        String reason = req.getReason().trim();
        Map<String, Object> after = payslipSnapshot(recomputed);
        after.put("reason", reason);
        auditService.log(actor.getId(), "PAYROLL_PAYSLIP_RECOMPUTED", recomputed.getId(), before, auditSnapshot.toJson(after));
        eventService.record(runId, PayrollRunEvent.PAYSLIP_RECALCULATED, actor.getId(), names(List.of(employeeId)) + ": " + reason);

        return toPayslipResponse(recomputed, payslipLineItemRepository.findByPayslipId(recomputed.getId()));
    }

    // ============================================================
    // Payslip computation
    // ============================================================

    private static class PayslipBuild {
        BigDecimal grossPay;
        BigDecimal totalDeductions;
    }

    /**
     * @param comp     the salary in force on the cycle's last day
     * @param salaries every salary of the employee that may touch the cycle (including {@code comp}); empty = only {@code comp}
     * @param existing the employee's payslip in this run, updated in place, or null for a new one
     */
    private PayslipBuild buildPayslip(EmployeeCompensation comp, List<EmployeeCompensation> salaries, Payslip existing,
            PayCycleWindow window, UUID payGroupId, PayrollRun run, String actorEmail) {
        RecomputeLopRequest lopReq = new RecomputeLopRequest();
        lopReq.setEmployeeId(comp.getEmployeeId());
        lopReq.setPayGroupId(payGroupId);
        lopReq.setReferenceDate(window.start());
        lopReq.setRunId(run.getId());
        PayrollLopCalculationService.RecomputeResult lopResult = payrollLopCalculationService.recomputeWithDetails(lopReq, actorEmail);
        PayrollLopCalculationResponse lop = lopResult.response();

        // US-C22/US-C23: (re)generate this employee's review items from the same unpaid-leave
        // requests, pending penalties and needsManualReviewDates just fetched — see
        // PayrollRunReviewService's own Javadoc for why these are passed through rather than
        // re-queried.
        payrollRunReviewService.generateItemsForEmployee(run, comp.getEmployeeId(), window, lop,
                lopResult.unpaidLeaveRequests(), lopResult.pendingPenalties());

        RecomputeProrationRequest proReq = new RecomputeProrationRequest();
        proReq.setEmployeeId(comp.getEmployeeId());
        proReq.setPayGroupId(payGroupId);
        proReq.setReferenceDate(window.start());
        PayrollProrationResponse pro = payrollProrationService.recompute(proReq, actorEmail);

        BigDecimal lopDays = lop.getEffectiveLopDays();
        int employedDays = pro.getEmployedDays();
        int cycleDays = pro.getCycleDays();
        BigDecimal prorationFactor = prorationFactor(employedDays, lopDays, cycleDays);
        Employee employee = employeeRepository.findById(comp.getEmployeeId())
                .orElseThrow(() -> new NoSuchElementException("Employee not found: " + comp.getEmployeeId()));
        SalaryMonth salary = salaryMonth(employee, salaries.isEmpty() ? List.of(comp) : salaries, window,
                employedDays, cycleDays, lopDays, lopResult.lopByDate());

        Payslip payslip = existing != null ? existing : Payslip.builder().payrollRun(run).employeeId(comp.getEmployeeId())
                .grossPay(BigDecimal.ZERO).totalDeductions(BigDecimal.ZERO).netPay(BigDecimal.ZERO).build();
        BigDecimal previousNet = payslip.getNetPay();
        payslip.setCtc(comp.getCtc());
        payslip.setCycleDays(cycleDays);
        payslip.setLopDays(lopDays);
        payslip.setEmployedDays(employedDays);
        payslip.setProrationFactor(prorationFactor);
        payslip.setCalculationDetails(calculationDetails(salary, lopResult).toJson());
        payslip = payslipRepository.save(payslip);

        // US-C13 Phase 3: PF is 12% of this payslip's own, already-prorated Basic — read back from
        // whichever structure component is literally named "Basic" (same name-matching convention
        // this class already uses throughout), not re-derived from annual CTC, so proration is
        // reflected exactly once, by construction.
        BigDecimal basicAmount = salary.month().basic();
        BigDecimal grossPay = salary.month().gross();
        BigDecimal totalDeductions = salary.month().deductions();
        for (SalaryMonthCalculator.Line line : salary.month().lines()) {
            payslipLineItemRepository.save(PayslipLineItem.builder()
                    .payslip(payslip)
                    .componentId(line.component().getId())
                    .componentName(line.component().getName())
                    .componentType(line.component().getType())
                    .amount(line.amount())
                    .prorated(line.prorated())
                    .build());
        }

        // US-C24: one-off ad-hoc payments added to this run for this employee — picked up on
        // every generateDraft call (including a regenerate), since they're tied to the run's own
        // id, which is stable across regeneration. Never prorated — see the class javadoc.
        for (AdHocPayment adHoc : adHocPaymentRepository.findByPayrollRunIdAndEmployeeId(run.getId(), comp.getEmployeeId())) {
            payslipLineItemRepository.save(PayslipLineItem.builder()
                    .payslip(payslip)
                    .componentId(adHoc.getComponentId())
                    .componentName(adHoc.getComponentName())
                    .componentType(adHoc.getComponentType())
                    .amount(adHoc.getAmount())
                    .prorated(false)
                    .build());
            grossPay = grossPay.add(adHoc.getAmount());
        }

        // Automated overtime: approved OT calculations inside this cycle become one separate earning
        // line. Idempotent under regeneration (payable = unclaimed or already claimed by this run).
        // Skipped when a manual "Over Time (OT)" ad-hoc payment already exists for the employee, so
        // the same overtime is never paid twice - the mismatch shows in the OT payroll summary.
        boolean manualOtPresent = adHocPaymentRepository.findByPayrollRunIdAndEmployeeId(run.getId(), comp.getEmployeeId())
                .stream().anyMatch(a -> OT_COMPONENT_NAME.equalsIgnoreCase(a.getComponentName()));
        if (!manualOtPresent) {
            List<OtCalculation> payableOt = otCalculationRepository.findPayable(
                    comp.getEmployeeId(), run.getCycleStart(), run.getCycleEnd(), run.getId());
            BigDecimal otTotal = payableOt.stream().map(OtCalculation::getOtAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
            Optional<SalaryComponent> otComponent = otTotal.signum() > 0
                    ? salaryComponentRepository.findByNameIgnoreCase(OT_COMPONENT_NAME).filter(SalaryComponent::isActive)
                    : Optional.empty();
            if (otComponent.isPresent()) {
                payslipLineItemRepository.save(PayslipLineItem.builder()
                        .payslip(payslip)
                        .componentId(otComponent.get().getId())
                        .componentName(otComponent.get().getName())
                        .componentType(otComponent.get().getType())
                        .amount(otTotal)
                        .prorated(false)
                        .build());
                grossPay = grossPay.add(otTotal);
                payableOt.forEach(c -> c.setPayrollRunId(run.getId()));
                otCalculationRepository.saveAll(payableOt);
            }
        }

        // US-C25: one installment per ACTIVE ad-hoc deduction plan, idempotent under regeneration
        // — see the class javadoc and AdHocDeductionInstallment's own.
        for (AdHocDeduction deduction : adHocDeductionRepository.findByEmployeeIdAndStatus(comp.getEmployeeId(), AdHocDeductionStatus.ACTIVE)) {
            AdHocDeductionInstallment installment = adHocDeductionInstallmentRepository
                    .findByAdHocDeductionIdAndPayrollRunId(deduction.getId(), run.getId())
                    .orElseGet(() -> applyNewInstallment(deduction, run));

            payslipLineItemRepository.save(PayslipLineItem.builder()
                    .payslip(payslip)
                    .componentId(deduction.getComponentId())
                    .componentName(deduction.getComponentName())
                    .componentType(deduction.getComponentType())
                    .amount(installment.getAmount())
                    .prorated(false)
                    .build());
            totalDeductions = totalDeductions.add(installment.getAmount());
        }

        // US-C13 Phase 3 — PF/ESI/Professional Tax, read from whichever StatutoryRule version was
        // effective for this cycle. Silently computes nothing for a rule type that isn't configured
        // yet (no catalog component, no effective rule, or no Location on the employee) — see
        // StatutoryDeductionService's own Javadoc for why that's deliberate, not a bug.
        for (StatutoryDeductionService.ComputedDeduction deduction : statutoryDeductionService.computeDeductions(employee, basicAmount, grossPay, window.start(), window.end())) {
            SalaryComponent catalog = deduction.component();
            payslipLineItemRepository.save(PayslipLineItem.builder()
                    .payslip(payslip)
                    .componentId(catalog.getId())
                    .componentName(catalog.getName())
                    .componentType(catalog.getType())
                    .amount(deduction.amount())
                    .prorated(false)
                    .build());
            totalDeductions = totalDeductions.add(deduction.amount());
        }

        // Employer-side contributions (e.g. Employer PF) — informational only, never subtracted
        // from gross/net pay; see StatutoryDeductionService#computeEmployerContributions for the
        // "nothing configured yet" silent-skip this shares with the employee-side loop above.
        for (StatutoryDeductionService.ComputedDeduction contribution : statutoryDeductionService.computeEmployerContributions(employee, basicAmount, grossPay, window.start(), window.end())) {
            SalaryComponent catalog = contribution.component();
            payslipLineItemRepository.save(PayslipLineItem.builder()
                    .payslip(payslip)
                    .componentId(catalog.getId())
                    .componentName(catalog.getName())
                    .componentType(catalog.getType())
                    .amount(contribution.amount())
                    .prorated(false)
                    .build());
        }

        // PRK-04: a leaver's finalised Full & Final settlement, as its own lines (final-month salary and statutory
        // deductions are already in this payslip, so those two are not repeated).
        for (PayrollRunSettlementService.Posting posting : settlementService.settlementPostings(run, comp.getEmployeeId())) {
            payslipLineItemRepository.save(PayslipLineItem.builder()
                    .payslip(payslip)
                    .componentId(posting.component().getId())
                    .componentName(posting.name())
                    .componentType(posting.component().getType())
                    .amount(posting.amount())
                    .prorated(false)
                    .build());
            if (posting.earning()) grossPay = grossPay.add(posting.amount()); else totalDeductions = totalDeductions.add(posting.amount());
        }

        // Arrears — pick up anything PENDING from earlier cycles for this employee (see Arrears' own doc comment for
        // the triggers that create these) and turn each into its own line item, flipping it
        // APPLIED. Left PENDING (not silently dropped) if "Arrears"/"Arrears Recovery" isn't set up
        // in the catalog yet — unlike a statutory deduction's "nothing configured" steady state,
        // this represents real money already owed from a real triggering event, so it waits for
        // the next regenerate once HR adds the component rather than vanishing.
        for (Arrears pending : arrearsService.findPendingFor(comp.getEmployeeId(), run.getCycleStart())) {
            boolean isRecovery = pending.getAmount().signum() < 0;
            String componentName = isRecovery ? ARREARS_RECOVERY_LINE : ARREARS_LINE;
            Optional<SalaryComponent> catalogOpt = salaryComponentRepository.findByNameIgnoreCase(componentName).filter(SalaryComponent::isActive);
            if (catalogOpt.isEmpty()) {
                continue;
            }
            if (!arrearsService.markApplied(pending, run.getId())) continue;
            SalaryComponent catalog = catalogOpt.get();
            BigDecimal amount = pending.getAmount().abs();
            payslipLineItemRepository.save(PayslipLineItem.builder()
                    .payslip(payslip)
                    .componentId(catalog.getId())
                    .componentName(catalog.getName())
                    .componentType(catalog.getType())
                    .amount(amount)
                    .prorated(false)
                    .build());
            if (isRecovery) {
                totalDeductions = totalDeductions.add(amount);
            } else {
                grossPay = grossPay.add(amount);
            }
        }

        payslip.setGrossPay(grossPay);
        payslip.setTotalDeductions(totalDeductions);
        payslip.setNetPay(grossPay.subtract(totalDeductions));
        // Paid before the amount was recorded (V375): it was the net pay this calculation replaces.
        if (payslip.getPaidAt() != null && payslip.getPaidAmount() == null) payslip.setPaidAmount(previousNet);
        // The email the employee got shows other figures: not sent any more.
        if (payslip.getNetPay().compareTo(previousNet) != 0) payslip.setEmailSentAt(null);
        payslipRepository.save(payslip);

        PayslipBuild result = new PayslipBuild();
        result.grossPay = grossPay;
        result.totalDeductions = totalDeductions;
        return result;
    }

    private static BigDecimal prorationFactor(int employedDays, BigDecimal lopDays, int cycleDays) {
        return BigDecimal.valueOf(employedDays).subtract(lopDays)
                .divide(BigDecimal.valueOf(cycleDays), 4, RoundingMode.HALF_UP)
                .max(BigDecimal.ZERO);
    }

    private record SalaryMonth(SalaryMonthCalculator.Month month, List<PayslipCalculationDetails.SalaryPart> parts) {}

    /**
     * The salary structure's share of the cycle. One salary: every prorated component x (employed - LOP) / cycle days.
     * A change inside the cycle: each salary for its own days, with the loss of pay that falls on them; a component that
     * is not prorated is shared by days between the two.
     */
    private SalaryMonth salaryMonth(Employee employee, List<EmployeeCompensation> salaries, PayCycleWindow window,
            int employedDays, int cycleDays, BigDecimal lopDays, Map<LocalDate, BigDecimal> lopByDate) {
        LocalDate from = employee.getJoiningDate() != null && employee.getJoiningDate().isAfter(window.start())
                ? employee.getJoiningDate() : window.start();
        LocalDate to = employee.getLastWorkingDay() != null && employee.getLastWorkingDay().isBefore(window.end())
                ? employee.getLastWorkingDay() : window.end();
        List<SalaryMonthCalculator.Span> spans = SalaryMonthCalculator.spans(salaries, from, to);
        List<BigDecimal> lopBySpan = SalaryMonthCalculator.splitLop(spans, lopDays, lopByDate);
        boolean single = spans.size() == 1;

        List<SalaryMonthCalculator.Part> parts = new ArrayList<>();
        List<PayslipCalculationDetails.SalaryPart> details = new ArrayList<>();
        for (int i = 0; i < spans.size(); i++) {
            SalaryMonthCalculator.Span span = spans.get(i);
            EmployeeCompensation comp = span.compensation();
            BigDecimal lop = lopBySpan.get(i);
            BigDecimal factor = single ? prorationFactor(employedDays, lopDays, cycleDays)
                    : BigDecimal.valueOf(span.days()).subtract(lop).max(BigDecimal.ZERO)
                            .divide(BigDecimal.valueOf(cycleDays), 10, RoundingMode.HALF_UP);
            BigDecimal share = single ? BigDecimal.ONE
                    : BigDecimal.valueOf(span.days()).divide(BigDecimal.valueOf(employedDays), 10, RoundingMode.HALF_UP);
            // Resolved in annual terms first (matching Keka's own "Update Annual salary structure"
            // convention), divided down to a monthly base only afterward — see the class javadoc.
            List<SalaryStructureComponent> components = salaryStructureComponentRepository.findByStructureId(comp.getStructure().getId());
            parts.add(new SalaryMonthCalculator.Part(components,
                    salaryStructureResolutionService.resolveAnnualValues(components, comp.getCtc()), factor, share));
            details.add(new PayslipCalculationDetails.SalaryPart(span.from().toString(), span.to().toString(), comp.getCtc(),
                    comp.getStructure().getName(), span.days(), lop.setScale(2, RoundingMode.HALF_UP)));
        }
        return new SalaryMonth(SalaryMonthCalculator.month(parts), details);
    }

    private static PayslipCalculationDetails calculationDetails(SalaryMonth salary, PayrollLopCalculationService.RecomputeResult lop) {
        Map<String, BigDecimal> byDate = new LinkedHashMap<>();
        lop.lopByDate().forEach((d, days) -> byDate.put(d.toString(), days.setScale(2, RoundingMode.HALF_UP)));
        Map<String, BigDecimal> unpaidLeave = new LinkedHashMap<>();
        lop.unpaidDaysByRequest().forEach((id, days) -> unpaidLeave.put(id.toString(), days));
        return new PayslipCalculationDetails(salary.parts(), byDate, unpaidLeave);
    }

    /** PRK-04: what a deferred ("pay as arrears next month") employee would have been paid this cycle. */
    private BigDecimal deferredNetPay(EmployeeCompensation comp, List<EmployeeCompensation> salaries, PayCycleWindow window,
            UUID payGroupId, PayrollRun run, String actorEmail) {
        return netPayWithoutPayslip(comp, salaries, window, payGroupId, run, BigDecimal.ZERO, actorEmail);
    }

    /**
     * What an employee on a processing hold would have been paid in {@code run}, for the arrears when the hold is
     * released after the run was locked: salary less loss of pay, this run's ad-hoc payments and approved overtime, less
     * statutory deductions. Recovery installments are not included: their plan simply continues in the next payroll.
     */
    @Transactional
    public BigDecimal heldNetPay(PayrollRun run, UUID employeeId, String actorEmail) {
        EmployeeCompensation comp = employeeCompensationRepository.findByEmployeeIdAndEffectiveAt(employeeId, run.getCycleEnd())
                .orElseThrow(() -> new IllegalStateException("Employee " + employeeId + " has no compensation effective for this cycle"));
        BigDecimal extra = adHocPaymentRepository.findByPayrollRunIdAndEmployeeId(run.getId(), employeeId).stream()
                .map(AdHocPayment::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<OtCalculation> overtime = otCalculationRepository.findPayable(employeeId, run.getCycleStart(), run.getCycleEnd(), run.getId());
        for (OtCalculation c : overtime) {
            extra = extra.add(c.getOtAmount());
            c.setPayrollRunId(run.getId());
        }
        otCalculationRepository.saveAll(overtime);
        return netPayWithoutPayslip(comp, employeeCompensationRepository.findByEmployeeIdOrderByEffectiveFromDesc(employeeId),
                new PayCycleWindow(run.getCycleStart(), run.getCycleEnd()), run.getPayGroupId(), run,
                extra.setScale(2, RoundingMode.HALF_UP), actorEmail);
    }

    private BigDecimal netPayWithoutPayslip(EmployeeCompensation comp, List<EmployeeCompensation> salaries, PayCycleWindow window,
            UUID payGroupId, PayrollRun run, BigDecimal extraEarnings, String actorEmail) {
        RecomputeLopRequest lopReq = new RecomputeLopRequest();
        lopReq.setEmployeeId(comp.getEmployeeId());
        lopReq.setPayGroupId(payGroupId);
        lopReq.setReferenceDate(window.start());
        lopReq.setRunId(run.getId());
        PayrollLopCalculationService.RecomputeResult lop = payrollLopCalculationService.recomputeWithDetails(lopReq, actorEmail);
        RecomputeProrationRequest proReq = new RecomputeProrationRequest();
        proReq.setEmployeeId(comp.getEmployeeId());
        proReq.setPayGroupId(payGroupId);
        proReq.setReferenceDate(window.start());
        PayrollProrationResponse pro = payrollProrationService.recompute(proReq, actorEmail);
        return netPay(comp.getEmployeeId(), salaries.isEmpty() ? List.of(comp) : salaries, window, pro.getEmployedDays(), pro.getCycleDays(),
                lop.response().getEffectiveLopDays(), lop.lopByDate(), extraEarnings);
    }

    /**
     * Salary-only net pay of an already paid cycle if {@code salaries} had been in force, with that payslip's own days
     * and loss of pay (frozen facts: nothing is recomputed or saved). A backdated revision compares this before and
     * after the new salary, so bonuses, recoveries and earlier corrections on the payslip never enter the difference.
     */
    public BigDecimal previewNetPay(List<EmployeeCompensation> salaries, Payslip historical) {
        PayrollRun run = historical.getPayrollRun();
        PayslipCalculationDetails details = PayslipCalculationDetails.parse(historical.getCalculationDetails());
        Map<LocalDate, BigDecimal> lopByDate = new HashMap<>();
        if (details != null) details.lossOfPayByDate().forEach((d, days) -> lopByDate.put(LocalDate.parse(d), days));
        return netPay(historical.getEmployeeId(), salaries, new PayCycleWindow(run.getCycleStart(), run.getCycleEnd()),
                historical.getEmployedDays(), historical.getCycleDays(), historical.getLopDays(), lopByDate, BigDecimal.ZERO);
    }

    private BigDecimal netPay(UUID employeeId, List<EmployeeCompensation> salaries, PayCycleWindow window, int employedDays, int cycleDays,
            BigDecimal lopDays, Map<LocalDate, BigDecimal> lopByDate, BigDecimal extraEarnings) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new NoSuchElementException("Employee not found: " + employeeId));
        SalaryMonthCalculator.Month month = salaryMonth(employee, salaries, window, employedDays, cycleDays, lopDays, lopByDate).month();
        BigDecimal gross = month.gross().add(extraEarnings);
        BigDecimal deductions = month.deductions();
        for (StatutoryDeductionService.ComputedDeduction d : statutoryDeductionService.computeDeductions(employee, month.basic(), gross, window.start(), window.end())) {
            deductions = deductions.add(d.amount());
        }
        return gross.subtract(deductions);
    }

    /**
     * The FIRST time a run sees this deduction plan: applies min(remainingBalance,
     * installmentAmount), decrements the plan's balance, and marks it COMPLETED once the balance
     * hits zero. Never called again for the same (deduction, run) pair — see buildPayslip's own
     * findByAdHocDeductionIdAndPayrollRunId check above, which is what makes regeneration safe.
     */
    private AdHocDeductionInstallment applyNewInstallment(AdHocDeduction deduction, PayrollRun run) {
        BigDecimal amount = deduction.getInstallmentAmount().min(deduction.getRemainingBalance());
        AdHocDeductionInstallment installment = adHocDeductionInstallmentRepository.save(AdHocDeductionInstallment.builder()
                .adHocDeduction(deduction)
                .payrollRun(run)
                .amount(amount)
                .build());

        deduction.setRemainingBalance(deduction.getRemainingBalance().subtract(amount));
        if (deduction.getRemainingBalance().signum() == 0) {
            deduction.setStatus(AdHocDeductionStatus.COMPLETED);
        }
        adHocDeductionRepository.save(deduction);

        return installment;
    }

    // ============================================================
    // Helpers
    // ============================================================

    private PayrollRunResponse transition(PayrollRun run, String newStatus, String actorEmail, java.util.function.Consumer<PayrollRun> stampTimestamp) {
        String before = auditSnapshot.toJson(runSnapshot(run));
        run.setStatus(newStatus);
        stampTimestamp.accept(run);
        run = payrollRunRepository.save(run);

        User actor = requireActor(actorEmail);
        auditService.log(actor.getId(), "PAYROLL_RUN_TRANSITION", run.getId(), before, auditSnapshot.toJson(runSnapshot(run)));

        return toRunResponse(run);
    }

    private BigDecimal sumByTypes(Map<String, BigDecimal> sums, Set<String> types) {
        return types.stream().map(t -> sums.getOrDefault(t, BigDecimal.ZERO)).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private PayrollRun requireRun(UUID runId) {
        return payrollRunRepository.findById(runId)
                .orElseThrow(() -> new NoSuchElementException("Payroll run not found: " + runId));
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private Map<String, Object> runSnapshot(PayrollRun r) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("status", r.getStatus());
        snapshot.put("employeeCount", r.getEmployeeCount());
        snapshot.put("totalGross", r.getTotalGross());
        snapshot.put("totalDeductions", r.getTotalDeductions());
        snapshot.put("totalNet", r.getTotalNet());
        if (r.getPendingApprovalStage() != null) snapshot.put("pendingApprovalStage", r.getPendingApprovalStage());
        if (r.getLastRollbackReason() != null) snapshot.put("lastRollbackReason", r.getLastRollbackReason());
        return snapshot;
    }

    private Map<String, Object> payslipSnapshot(Payslip p) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("employeeId", p.getEmployeeId());
        snapshot.put("grossPay", p.getGrossPay());
        snapshot.put("totalDeductions", p.getTotalDeductions());
        snapshot.put("netPay", p.getNetPay());
        return snapshot;
    }

    private PayrollRunResponse toRunResponse(PayrollRun r) {
        return PayrollRunResponse.builder()
                .id(r.getId())
                .payGroupId(r.getPayGroupId())
                .cycleStart(r.getCycleStart())
                .cycleEnd(r.getCycleEnd())
                .status(r.getStatus())
                .employeeCount(r.getEmployeeCount())
                .totalGross(r.getTotalGross())
                .totalDeductions(r.getTotalDeductions())
                .totalNet(r.getTotalNet())
                .processedAt(r.getProcessedAt())
                .processedBy(r.getProcessedBy())
                .lockedAt(r.getLockedAt())
                .lockedBy(r.getLockedBy())
                .submittedAt(r.getSubmittedAt())
                .approvedAt(r.getApprovedAt())
                .disbursedAt(r.getDisbursedAt())
                .lastRolledBackAt(r.getLastRolledBackAt())
                .lastRollbackReason(r.getLastRollbackReason())
                .lastRolledBackBy(r.getLastRolledBackBy())
                .approvalStages(r.getApprovalStages() != null ? ApprovalRuleEvaluationService.parseStages(r.getApprovalStages()) : null)
                .pendingApprovalStage(r.getPendingApprovalStage())
                .createdAt(r.getCreatedAt())
                .build();
    }

    private PayslipResponse toPayslipResponse(Payslip p, List<PayslipLineItem> lineItems) {
        return PayslipResponse.builder()
                .id(p.getId())
                .payrollRunId(p.getPayrollRun().getId())
                .employeeId(p.getEmployeeId())
                .ctc(p.getCtc())
                .cycleDays(p.getCycleDays())
                .lopDays(p.getLopDays())
                .employedDays(p.getEmployedDays())
                .prorationFactor(p.getProrationFactor())
                .grossPay(p.getGrossPay())
                .totalDeductions(p.getTotalDeductions())
                .netPay(p.getNetPay())
                .released(p.isReleased())
                .paymentWithheld(p.isPaymentWithheld())
                .lineItems(lineItems.stream().map(li -> PayslipLineItemResponse.builder()
                        .componentId(li.getComponentId())
                        .componentName(li.getComponentName())
                        .componentType(li.getComponentType())
                        .amount(li.getAmount())
                        .prorated(li.isProrated())
                        .build()).collect(Collectors.toList()))
                .build();
    }
}
