package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.FnfLineDto;
import com.nforce.onehr.dto.exit.ExitDtos.FnfSheetDto;
import com.nforce.onehr.dto.exit.ExitDtos.ManualLineRequest;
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
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * US-E11: the Full and Final settlement. Earnings are pro-rata salary for the final month, leave encashment,
 * gratuity (when eligible), pending reimbursements and any bonus HR adds; deductions are the notice recovery,
 * clearance dues and asset recovery that earlier stories already wrote, outstanding advances, statutory deductions
 * (PF, PT ...) on the final salary and TDS. Net = earnings - deductions; a negative net is "recoverable from employee".
 * <p>
 * The rules (encashment basis and divisor, gratuity eligibility, round-up threshold, cap, payment timeline) all come
 * from {@link ExitSettings}. A finalized sheet cannot change until it is reopened with a reason.
 */
@Service
@RequiredArgsConstructor
public class ExitFnfService {

    /** Line types this service regenerates on every calculation. Notice, dues, asset and manual lines are left alone. */
    private static final Set<String> AUTO = Set.of(ExitSettlementLine.SALARY, ExitSettlementLine.LEAVE_ENCASHMENT,
            ExitSettlementLine.GRATUITY, ExitSettlementLine.REIMBURSEMENT, ExitSettlementLine.STATUTORY, ExitSettlementLine.LOAN,
            ExitSettlementLine.LEAVE_RECOVERY);
    private static final Set<String> MANUAL = Set.of(ExitSettlementLine.BONUS, ExitSettlementLine.TDS, ExitSettlementLine.MANUAL);
    private static final Set<String> OPEN_FOR_FNF = Set.of(ExitCase.CLEARANCE_COMPLETED, ExitCase.COMPLETED);

    private final ExitFnfRepository fnfRepository;
    private final ExitSettlementLineRepository lineRepository;
    private final ExitCaseRepository caseRepository;
    private final ExitEventRepository eventRepository;
    private final ExitSettingsRepository settingsRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final AdHocDeductionRepository adHocDeductionRepository;
    private final ExitNoticeService noticeService;
    private final LeaveExitService leaveExitService;
    private final LeaveDebtService leaveDebtService;
    private final LeaveEncashmentService encashmentService;
    private final StatutoryDeductionService statutoryService;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final PayrollRunRepository payrollRunRepository;

    // ================================================================== pure rules (unit-tested)

    /** Completed years of service plus the days into the next year; both counted to the end of the last working day. */
    public record ServiceSpan(int completedYears, long extraDays, int countedYears) {}

    /**
     * Service from date of joining to the end of the last working day. A fraction of a year counts as a full year
     * once it reaches {@code roundUpDays} (240 by default, so 4 years 240 days is treated as 5 and 4 years 239 days is 4).
     */
    public static ServiceSpan service(LocalDate joined, LocalDate lwd, int roundUpDays) {
        LocalDate endExclusive = lwd.plusDays(1);
        int years = java.time.Period.between(joined, endExclusive).getYears();
        long extra = ChronoUnit.DAYS.between(joined.plusYears(years), endExclusive);
        return new ServiceSpan(years, extra, years + (extra >= roundUpDays ? 1 : 0));
    }

    /** Salary = monthly pay / days in the month x days worked, to the paisa. */
    public static BigDecimal proRata(BigDecimal monthly, int daysInMonth, long daysWorked) {
        return monthly.multiply(BigDecimal.valueOf(daysWorked)).divide(BigDecimal.valueOf(daysInMonth), 2, RoundingMode.HALF_UP);
    }

    /** Gratuity = days/divisor (15/26) x last drawn Basic (+DA) x years of service, capped. */
    public static BigDecimal gratuity(BigDecimal basicPlusDa, int years, int days, int divisor, BigDecimal cap) {
        BigDecimal v = basicPlusDa.multiply(BigDecimal.valueOf(days)).multiply(BigDecimal.valueOf(years))
                .divide(BigDecimal.valueOf(divisor), 2, RoundingMode.HALF_UP);
        return cap != null && cap.signum() > 0 ? v.min(cap) : v;
    }

    public static BigDecimal net(BigDecimal earnings, BigDecimal deductions) {
        return earnings.subtract(deductions).setScale(2, RoundingMode.HALF_UP);
    }

    // ================================================================== reading

    @Transactional(readOnly = true)
    public FnfSheetDto sheet(UUID caseId) {
        ExitCase c = load(caseId);
        return toSheet(c, fnfRepository.findByCaseId(caseId).orElse(null), List.of());
    }

    // ================================================================== payroll run (PRK-04)

    /** One exit case of a payroll cycle and where its settlement stands. {@code netAmount} is null until a sheet exists. */
    public record CycleEntry(UUID caseId, UUID employeeId, LocalDate lastWorkingDay, BigDecimal netAmount, boolean finalized, UUID payrollRunId) {}

    /** One line of a finalised settlement as it goes onto a payslip. */
    public record RunLine(String lineType, String description, String direction, BigDecimal amount) {}

    /** Settlement lines the payroll run already pays itself (the final month's salary and its statutory deductions). */
    private static final Set<String> PAID_BY_RUN = Set.of(ExitSettlementLine.SALARY, ExitSettlementLine.STATUTORY);

    /** Exits with a last working day in the cycle, for the given employees, with their settlement status. */
    @Transactional(readOnly = true)
    public List<CycleEntry> cycleEntries(Collection<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return List.of();
        List<CycleEntry> out = new ArrayList<>();
        for (ExitCase c : caseRepository.findInCycle(employeeIds, from, to, OPEN_FOR_FNF_OR_APPROVED)) {
            ExitFnf f = fnfRepository.findByCaseId(c.getId()).orElse(null);
            out.add(new CycleEntry(c.getId(), c.getEmployeeUserId(), c.getFinalLwd(), f == null || f.getCalculatedAt() == null ? null : f.getNetAmount(),
                    f != null && f.isFinalized(), f == null ? null : f.getPayrollRunId()));
        }
        return out;
    }

    /**
     * Claims the employee's finalised settlement for this run and returns the lines to post on the payslip. A settlement
     * already added to another run is skipped, so it is never paid twice; claiming it again for the same run is harmless.
     * The final month's salary and statutory deductions are left out: the run calculates those itself.
     */
    @Transactional
    public List<RunLine> claimForRun(UUID employeeId, LocalDate from, LocalDate to, UUID runId) {
        List<RunLine> out = new ArrayList<>();
        for (ExitCase c : caseRepository.findInCycle(List.of(employeeId), from, to, OPEN_FOR_FNF_OR_APPROVED)) {
            ExitFnf f = fnfRepository.findByCaseId(c.getId()).orElse(null);
            if (f == null || !f.isFinalized()) continue;
            if (f.getPayrollRunId() != null && !f.getPayrollRunId().equals(runId)) continue;
            f.setPayrollRunId(runId);
            fnfRepository.save(f);
            for (ExitSettlementLine l : lineRepository.findByCaseId(c.getId())) {
                if (PAID_BY_RUN.contains(l.getLineType()) || l.getAmount() == null || l.getAmount().signum() == 0) continue;
                out.add(new RunLine(l.getLineType(), l.getDescription(), l.getDirection(), l.getAmount()));
            }
        }
        return out;
    }

    /** Un-claims every settlement added to the run, so the next Process Payroll re-adds exactly the finalised ones. */
    @Transactional
    public void releaseRun(UUID runId) {
        for (ExitFnf f : fnfRepository.findByPayrollRunId(runId)) {
            f.setPayrollRunId(null);
            fnfRepository.save(f);
        }
    }

    private static final Set<String> OPEN_FOR_FNF_OR_APPROVED = Set.of(ExitCase.APPROVED, ExitCase.CLEARANCE_COMPLETED, ExitCase.COMPLETED);

    // ================================================================== calculating

    /** (Re)builds the system lines and the totals. Refused once the sheet is finalized. */
    @Transactional
    public FnfSheetDto calculate(UUID caseId, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertHandler(c, actor);
        List<String> warnings = new ArrayList<>();
        ExitFnf f = recalc(c, actor.getId(), true, warnings);
        return toSheet(c, f, warnings);
    }

    private ExitFnf recalc(ExitCase c, UUID actorId, boolean regenerate, List<String> warnings) {
        if (c.getFinalLwd() == null || !(c.isApprovedPhase() || OPEN_FOR_FNF.contains(c.getStatus()))) {
            throw new IllegalStateException("F&F can be calculated only for an approved exit with a last working day");
        }
        ExitFnf f = fnfRepository.findByCaseId(c.getId()).orElseGet(() -> ExitFnf.builder().caseId(c.getId()).build());
        if (f.isFinalized()) throw new IllegalStateException("The F&F is finalized. Reopen it with a reason to change it.");
        if (regenerate) {
            List<ExitSettlementLine> existing = lineRepository.findByCaseId(c.getId());
            existing.stream().filter(l -> AUTO.contains(l.getLineType())).forEach(lineRepository::delete);
            lineRepository.flush();
            generate(c, settings(), warnings);
        }
        applyTotals(c, f);
        f.setCalculatedAt(LocalDateTime.now());
        f = fnfRepository.save(f);
        event(c, "FNF_CALCULATED", "Net " + f.getNetAmount().toPlainString(), actorId);
        return f;
    }

    private void generate(ExitCase c, ExitSettings s, List<String> warnings) {
        UUID userId = c.getEmployeeUserId();
        LocalDate lwd = c.getFinalLwd();
        Employee emp = employeeRepository.findById(userId).orElseThrow(() -> new NoSuchElementException("Employee not found"));

        // ---- salary for the days worked in the final month
        BigDecimal gross = noticeService.monthlyPay(userId, lwd, ExitNoticeService.GROSS);
        BigDecimal basic = noticeService.monthlyPay(userId, lwd, ExitNoticeService.BASIC);
        LocalDate monthStart = YearMonth.from(lwd).atDay(1);
        LocalDate from = emp.getJoiningDate() != null && emp.getJoiningDate().isAfter(monthStart) ? emp.getJoiningDate() : monthStart;
        long worked = ChronoUnit.DAYS.between(from, lwd) + 1;
        int dim = YearMonth.from(lwd).lengthOfMonth();
        BigDecimal salary = null;
        if (gross == null) {
            warnings.add("No salary structure is on record, so salary and statutory deductions could not be calculated.");
        } else {
            salary = proRata(gross, dim, worked);
            line(c, ExitSettlementLine.SALARY, null, ExitSettlementLine.EARNING,
                    "Salary for " + worked + " of " + dim + " days (" + YearMonth.from(lwd) + ")", salary);
            BigDecimal basicPart = basic == null ? BigDecimal.ZERO : proRata(basic, dim, worked);
            for (StatutoryDeductionService.ComputedDeduction d : statutoryService.computeDeductions(emp, basicPart, salary, from, lwd)) {
                if (d.amount() != null && d.amount().signum() > 0) {
                    line(c, ExitSettlementLine.STATUTORY, d.component().getName(), ExitSettlementLine.DEDUCTION,
                            d.component().getName() + " on final salary", d.amount().setScale(2, RoundingMode.HALF_UP));
                }
            }
        }

        // ---- leave encashment
        BigDecimal days = leaveExitService.encashableDays(userId);
        if (s.getEncashMaxDays() != null) days = days.min(s.getEncashMaxDays());
        if (days.signum() > 0) {
            BigDecimal base = encashmentService.monthlyBase(userId, lwd, s.getEncashBasis());
            if (base == null) warnings.add("Leave encashment could not be calculated: no salary structure on the last working day.");
            else line(c, ExitSettlementLine.LEAVE_ENCASHMENT, null, ExitSettlementLine.EARNING,
                    days.stripTrailingZeros().toPlainString() + " day(s) x " + s.getEncashBasis() + " / " + s.getEncashDivisor(),
                    LeaveEncashmentService.amount(days, base, s.getEncashDivisor()));
        }

        // ---- leave taken beyond the entitlement (V365): advance leave whose credits stop at the last working day, and
        // any earlier leave debt not yet settled in payroll — at the same daily rate as encashment
        BigDecimal owed = leaveDebtService.exitRecoveryDays(userId);
        if (owed.signum() > 0) {
            BigDecimal base = encashmentService.monthlyBase(userId, lwd, s.getEncashBasis());
            if (base == null) warnings.add("Leave taken beyond the entitlement could not be recovered: no salary structure on the last working day.");
            else line(c, ExitSettlementLine.LEAVE_RECOVERY, null, ExitSettlementLine.DEDUCTION,
                    "Leave taken beyond the entitlement: " + owed.stripTrailingZeros().toPlainString() + " day(s) x "
                            + s.getEncashBasis() + " / " + s.getEncashDivisor(),
                    LeaveEncashmentService.amount(owed, base, s.getEncashDivisor()));
        }

        // ---- gratuity
        if (s.isGratuityEnabled() && emp.getJoiningDate() != null) {
            ServiceSpan sv = service(emp.getJoiningDate(), lwd, s.getGratuityRoundUpDays());
            boolean death = "DEATH".equals(c.getExitType());
            if (death || sv.countedYears() >= s.getGratuityMinYears()) {
                BigDecimal base = encashmentService.monthlyBase(userId, lwd, LeavePlanTypeRule.ENCASH_BASIC_DA);
                if (base == null) warnings.add("Gratuity could not be calculated: no salary structure on the last working day.");
                else line(c, ExitSettlementLine.GRATUITY, null, ExitSettlementLine.EARNING,
                        s.getGratuityDays() + "/" + s.getGratuityDivisor() + " x last drawn Basic+DA x " + Math.max(1, sv.countedYears()) + " year(s)",
                        gratuity(base, Math.max(1, sv.countedYears()), s.getGratuityDays(), s.getGratuityDivisor(), s.getGratuityCap()));
            } else {
                warnings.add("Not eligible for gratuity: " + sv.completedYears() + " years " + sv.extraDays() + " days of service (needs "
                        + s.getGratuityMinYears() + " years).");
            }
        }

        // ---- approved reimbursements waiting for payroll
        for (ExpenseClaim claim : expenseClaimRepository.findByEmployeeUserIdOrderByCreatedAtDesc(userId)) {
            if ("CLEARED_FOR_PAYROLL".equals(claim.getStatus()) && claim.getAmount() != null && claim.getAmount().signum() > 0) {
                line(c, ExitSettlementLine.REIMBURSEMENT, claim.getId().toString(), ExitSettlementLine.EARNING,
                        "Reimbursement - " + (claim.getBusinessPurpose() == null ? "expense claim" : claim.getBusinessPurpose()), claim.getAmount());
            }
        }

        // ---- outstanding advances / loans
        for (AdHocDeduction d : adHocDeductionRepository.findByEmployeeIdAndStatus(userId, AdHocDeductionStatus.ACTIVE)) {
            if (d.getRemainingBalance() != null && d.getRemainingBalance().signum() > 0) {
                line(c, ExitSettlementLine.LOAN, d.getId().toString(), ExitSettlementLine.DEDUCTION,
                        "Outstanding " + (d.getComponentName() == null ? "advance" : d.getComponentName()), d.getRemainingBalance());
            }
        }
        warnings.add("TDS on the settlement is not calculated automatically. Add it as a TDS line after the tax review.");
    }

    private void line(ExitCase c, String type, String ref, String direction, String description, BigDecimal amount) {
        lineRepository.save(ExitSettlementLine.builder().caseId(c.getId()).lineType(type).refId(ref).direction(direction)
                .description(description.length() > 300 ? description.substring(0, 300) : description)
                .amount(amount.setScale(2, RoundingMode.HALF_UP)).build());
    }

    private void applyTotals(ExitCase c, ExitFnf f) {
        BigDecimal earn = BigDecimal.ZERO, ded = BigDecimal.ZERO;
        for (ExitSettlementLine l : lineRepository.findByCaseId(c.getId())) {
            if (ExitSettlementLine.EARNING.equals(l.getDirection())) earn = earn.add(l.getAmount());
            else ded = ded.add(l.getAmount());
        }
        f.setTotalEarnings(earn.setScale(2, RoundingMode.HALF_UP));
        f.setTotalDeductions(ded.setScale(2, RoundingMode.HALF_UP));
        f.setNetAmount(net(earn, ded));
        f.setPaymentDate(c.getFinalLwd().plusDays(settings().getFnfPaymentDays()));
    }

    // ================================================================== HR adjustments

    @Transactional
    public FnfSheetDto addLine(UUID caseId, ManualLineRequest req, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertHandler(c, actor);
        ExitFnf f = fnfRepository.findByCaseId(caseId).orElse(null);
        if (f != null && f.isFinalized()) throw new IllegalStateException("The F&F is finalized. Reopen it with a reason to change it.");
        if (req.amount() == null || req.amount().signum() <= 0) throw new IllegalArgumentException("The amount must be greater than zero");
        boolean earning = "BONUS".equals(req.kind()) || "MANUAL_EARNING".equals(req.kind());
        String type = "BONUS".equals(req.kind()) ? ExitSettlementLine.BONUS : "TDS".equals(req.kind()) ? ExitSettlementLine.TDS : ExitSettlementLine.MANUAL;
        line(c, type, UUID.randomUUID().toString(), earning ? ExitSettlementLine.EARNING : ExitSettlementLine.DEDUCTION, req.description().trim(), req.amount());
        auditService.log(actor.getId(), "EXIT_FNF_LINE_ADDED", c.getId());
        event(c, "FNF_LINE_ADDED", req.kind() + " " + req.amount().toPlainString() + " - " + req.description().trim(), actor.getId());
        return toSheet(c, recalc(c, actor.getId(), false, new ArrayList<>()), List.of());
    }

    @Transactional
    public FnfSheetDto removeLine(UUID caseId, UUID lineId, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertHandler(c, actor);
        ExitSettlementLine l = lineRepository.findById(lineId).filter(x -> x.getCaseId().equals(caseId))
                .orElseThrow(() -> new NoSuchElementException("Line not found"));
        if (!MANUAL.contains(l.getLineType())) throw new IllegalStateException("Only lines added by HR can be removed. Recalculate to refresh the others.");
        ExitFnf f = fnfRepository.findByCaseId(caseId).orElse(null);
        if (f != null && f.isFinalized()) throw new IllegalStateException("The F&F is finalized. Reopen it with a reason to change it.");
        lineRepository.delete(l);
        lineRepository.flush();
        auditService.log(actor.getId(), "EXIT_FNF_LINE_REMOVED", c.getId());
        event(c, "FNF_LINE_REMOVED", l.getDescription(), actor.getId());
        return toSheet(c, recalc(c, actor.getId(), false, new ArrayList<>()), List.of());
    }

    // ================================================================== finalize / reopen

    @Transactional
    public FnfSheetDto finalizeSheet(UUID caseId, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertHandler(c, actor);
        if (!OPEN_FOR_FNF.contains(c.getStatus())) throw new IllegalStateException("Clearance must be completed before the F&F can be finalized");
        if (c.isFnfHold() && c.getFnfReleasedAt() == null) throw new IllegalStateException("F&F is on hold. Release the hold before finalizing.");
        ExitFnf f = recalc(c, actor.getId(), true, new ArrayList<>());
        f.setStatus(ExitFnf.FINALIZED);
        f.setFinalizedBy(actor.getId());
        f.setFinalizedAt(LocalDateTime.now());
        fnfRepository.save(f);
        auditService.log(actor.getId(), "EXIT_FNF_FINALIZED", c.getId());
        event(c, "FNF_FINALIZED", (f.getNetAmount().signum() < 0 ? "Recoverable " : "Payable ") + f.getNetAmount().abs().toPlainString()
                + ", payment due " + f.getPaymentDate(), actor.getId());
        if (!"ABSCONDING".equals(c.getExitType())) {
            notificationService.send(c.getEmployeeUserId(), "EXIT_FNF_FINALIZED", "Full and final settlement finalized",
                    "Your F&F settlement has been finalized. Payment is due on " + f.getPaymentDate() + ".", "/exit/my-request");
        }
        return toSheet(c, f, List.of());
    }

    @Transactional
    public FnfSheetDto reopen(UUID caseId, String reason, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertHandler(c, actor);
        ExitFnf f = fnfRepository.findByCaseId(caseId).orElseThrow(() -> new IllegalStateException("There is no F&F to reopen"));
        if (!f.isFinalized()) throw new IllegalStateException("The F&F is not finalized");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("A reason is required to reopen the F&F");
        if (f.getPayrollRunId() != null) {
            // PRK-04: already on a payslip. Once that run is locked the payslip is final, so unlock the run first.
            boolean locked = payrollRunRepository.findById(f.getPayrollRunId()).map(r -> PayrollRunStatus.LOCKED.equals(r.getStatus())).orElse(false);
            if (locked) throw new IllegalStateException("This settlement is already in a locked payroll run. Unlock that run before reopening the F&F.");
            f.setPayrollRunId(null);
        }
        f.setStatus(ExitFnf.DRAFT);
        f.setReopenCount(f.getReopenCount() + 1);
        f.setReopenReason(reason.trim());
        f.setReopenedBy(actor.getId());
        f.setReopenedAt(LocalDateTime.now());
        f.setFinalizedAt(null);
        f.setFinalizedBy(null);
        fnfRepository.save(f);
        auditService.log(actor.getId(), "EXIT_FNF_REOPENED", c.getId(), "FINALIZED", "DRAFT: " + reason.trim());
        event(c, "FNF_REOPENED", reason.trim(), actor.getId());
        return toSheet(c, f, List.of());
    }

    // ================================================================== mapping

    private FnfSheetDto toSheet(ExitCase c, ExitFnf f, List<String> warnings) {
        List<ExitSettlementLine> lines = lineRepository.findByCaseId(c.getId());
        Employee e = employeeRepository.findById(c.getEmployeeUserId()).orElse(null);
        List<FnfLineDto> earnings = new ArrayList<>(), deductions = new ArrayList<>();
        for (ExitSettlementLine l : lines.stream().sorted(Comparator.comparing(ExitSettlementLine::getLineType).thenComparing(ExitSettlementLine::getDescription)).toList()) {
            FnfLineDto d = new FnfLineDto(l.getId(), l.getLineType(), l.getDirection(), l.getDescription(), l.getAmount(), MANUAL.contains(l.getLineType()));
            (ExitSettlementLine.EARNING.equals(l.getDirection()) ? earnings : deductions).add(d);
        }
        boolean calculated = f != null && f.getCalculatedAt() != null;
        BigDecimal earn = f == null ? BigDecimal.ZERO : f.getTotalEarnings();
        BigDecimal ded = f == null ? BigDecimal.ZERO : f.getTotalDeductions();
        BigDecimal net = f == null ? BigDecimal.ZERO : f.getNetAmount();
        boolean hold = c.isFnfHold() && c.getFnfReleasedAt() == null;
        boolean finalized = f != null && f.isFinalized();
        return new FnfSheetDto(c.getId(), e == null ? null : e.getFullName(), e == null ? null : e.getEmployeeCode(), c.getFinalLwd(),
                f == null ? "NOT_STARTED" : f.getStatus(), calculated, earnings, deductions, earn, ded, net, net.signum() < 0,
                net.signum() < 0 ? "Amount Recoverable from Employee" : "Net Payable to Employee",
                f == null ? null : f.getPaymentDate(), f == null ? null : f.getCalculatedAt(), f == null ? null : f.getFinalizedAt(),
                f == null ? 0 : f.getReopenCount(), f == null ? null : f.getReopenReason(), hold,
                !finalized && !hold && OPEN_FOR_FNF.contains(c.getStatus()) && calculated, warnings);
    }

    // ================================================================== helpers

    private void assertHandler(ExitCase c, User actor) {
        if (actor.getId().equals(c.getEmployeeUserId())) throw new AccessDeniedException("Access denied");
    }

    private ExitCase load(UUID id) {
        return caseRepository.findById(id).orElseThrow(() -> new NoSuchElementException("Exit case not found"));
    }

    private ExitSettings settings() {
        return settingsRepository.findById(ExitSettings.SINGLETON_ID).orElseGet(() -> ExitSettings.builder().build());
    }

    private void event(ExitCase c, String event, String note, UUID actor) {
        eventRepository.save(ExitEvent.builder().caseId(c.getId()).event(event).note(note).actorId(actor).build());
    }

    private User user(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new NoSuchElementException("User not found"));
    }
}
