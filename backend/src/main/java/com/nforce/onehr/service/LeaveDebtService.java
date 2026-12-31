package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.LeaveEmployeeProfile;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveDebtSettlement;
import com.nforce.onehr.entity.LeaveLedgerEntry;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.PayrollRun;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveDebtSettlementRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static java.math.BigDecimal.ZERO;

/**
 * Leave debts (V365): days of a regular paid leave type taken in advance whose credits will never arrive — a credit
 * paused for loss of pay or unpaid leave, a move to a smaller plan or plan version, a type removed from the plan or no
 * longer applying to the employee, an exit. Advance leave is only ever approved against credits still to come
 * ({@link LeaveBalanceService#advanceAllowance}), so a debt can only appear when those credits are later lost.
 *
 * <ul>
 *   <li><b>Uncovered</b> days of a balance: {@code used − credited − credits still to come}, never below 0.</li>
 *   <li>Uncovered days are first matched to approved leave dated after the cut-off date (it can still be cancelled or
 *       changed): the employee and their manager are told nightly ({@link #notifyUncoveredFutureLeave}).</li>
 *   <li>The rest is <b>settled in payroll</b>: a review item in the run whose cycle ends on/after the leave; HR marks
 *       it loss of pay or waives it ({@link LeaveDebtSettlement}). Locking the run gives the balance the days back;
 *       unlocking takes them away again.</li>
 *   <li>An employee with a last working day is settled in the Full &amp; Final instead ({@link #exitRecoveryDays}).</li>
 * </ul>
 * A debt is never moved into the next leave year: the year-end wizard leaves it to payroll.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeaveDebtService {

    static final String APPROVED = "APPROVED";
    static final String NOTIFICATION_TYPE = "LEAVE_UNCOVERED";
    private static final String SOURCE_PAYROLL_RUN = "PAYROLL_RUN";

    private final LeaveBalanceRepository balanceRepository;
    private final LeaveRequestRepository requestRepository;
    private final LeaveAccrualService accrualService;
    private final LeaveDebtSettlementRepository settlementRepository;
    private final LeaveLedger ledger;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository managerHistoryRepository;
    private final NotificationService notificationService;
    private final AttendanceProperties attendanceProperties;
    private final LeaveExitService leaveExitService;

    /** One balance's debt as of a date: uncovered days, how many approved leave after the date accounts for, the rest. */
    public record Debt(LeaveBalance balance, BigDecimal uncovered, BigDecimal future, BigDecimal settleable) {
        public LeaveType type() {
            return balance.getLeaveType();
        }

        public int year() {
            return balance.getYear();
        }
    }

    /** A debt to show in a payroll run, with HR's decision on it in that run when it still matches the days. */
    public record ReviewLine(Debt debt, Optional<LeaveDebtSettlement> settlement) {}

    // ── Debt ────────────────────────────────────────────────────────────────────────────────────

    /** Days used beyond everything the year has credited or will still credit (0 when the credits cover them). */
    public BigDecimal uncovered(LeaveBalance b) {
        if (!b.getLeaveType().isAnnualBalance() || b.getUsedDays().compareTo(b.getTotalDays()) <= 0) return ZERO;
        BigDecimal upcoming = accrualService.project(b.getEmployeeUserId(), b.getLeaveType(), b.getYear()).upcomingDays();
        return b.getUsedDays().subtract(b.getTotalDays()).subtract(upcoming).max(ZERO);
    }

    /** Days of approved leave of {@code type} in leave year {@code year} dated after {@code asOf}. */
    BigDecimal approvedAfter(UUID employeeUserId, LeaveType type, int year, LocalDate asOf) {
        LocalDate yearStart = LeaveBalanceService.yearStart(year);
        LocalDate yearEnd = LeaveBalanceService.yearEnd(year);
        LocalDate from = asOf.plusDays(1).isAfter(yearStart) ? asOf.plusDays(1) : yearStart;
        if (from.isAfter(yearEnd)) return ZERO;
        BigDecimal sum = ZERO;
        for (LeaveRequest r : requestRepository.findActiveInRange(employeeUserId, List.of(APPROVED), from, yearEnd)) {
            if (r.getLeaveType() == null || !r.getLeaveType().getId().equals(type.getId())) continue;
            LeaveDayCounts counts = LeaveDayCounts.parse(r.getDayCounts());
            BigDecimal inYear = LeaveBalanceService.daysByYear(r.getStartDate(), r.getEndDate(), r.getTotalDays(), counts)
                    .getOrDefault(year, ZERO);
            BigDecimal taken = LeaveBalanceService.daysOnOrBefore(r.getStartDate(), r.getEndDate(), r.getTotalDays(), year, asOf, counts);
            sum = sum.add(inYear.subtract(taken).max(ZERO));
        }
        return sum;
    }

    /** {@code b}'s debt as of {@code asOf}, less {@code spokenFor} days already decided elsewhere. Empty when nothing is uncovered. */
    Optional<Debt> debtOf(LeaveBalance b, LocalDate asOf, BigDecimal spokenFor) {
        BigDecimal uncovered = uncovered(b);
        if (uncovered.signum() == 0) return Optional.empty();
        BigDecimal future = approvedAfter(b.getEmployeeUserId(), b.getLeaveType(), b.getYear(), asOf);
        return Optional.of(new Debt(b, uncovered, future, uncovered.subtract(future).subtract(spokenFor).max(ZERO)));
    }

    // ── Payroll ─────────────────────────────────────────────────────────────────────────────────

    /**
     * The debts to settle in run {@code runId} (cycle ending {@code cycleEnd}) for one employee — the leave year of the
     * cycle end and the one before it — each with HR's decision in this run when it was made for the same days. Debts
     * decided in another run that isn't locked yet are left out. None for an employee with a last working day.
     */
    @Transactional(readOnly = true)
    public List<ReviewLine> reviewLines(UUID runId, UUID employeeUserId, LocalDate cycleEnd) {
        LeaveEmployeeProfile profile = employeeRepository.findLeaveProfile(employeeUserId).orElse(null);
        if (profile != null && profile.lastWorkingDay() != null) return List.of(); // settled in the Full & Final
        Map<String, LeaveDebtSettlement> decided = settlementRepository.findByPayrollRunIdAndEmployeeUserId(runId, employeeUserId)
                .stream().collect(Collectors.toMap(s -> key(s.getLeaveTypeId(), s.getYear()), Function.identity(), (a, b) -> a));
        int year = LeaveBalanceService.leaveYearOf(cycleEnd);
        List<ReviewLine> out = new ArrayList<>();
        for (int y = year - 1; y <= year; y++) {
            for (LeaveBalance b : balanceRepository.findByEmployeeUserIdAndYear(employeeUserId, y)) {
                if (!b.getLeaveType().isAnnualBalance()) continue;
                BigDecimal elsewhere = settlementRepository.sumUnappliedElsewhere(employeeUserId, b.getLeaveType().getId(), y, runId);
                debtOf(b, cycleEnd, elsewhere).filter(d -> d.settleable().signum() > 0).ifPresent(d -> {
                    LeaveDebtSettlement s = decided.get(key(d.type().getId(), d.year()));
                    boolean same = s != null && s.getDays().compareTo(d.settleable()) == 0;
                    out.add(new ReviewLine(d, same ? Optional.of(s) : Optional.empty()));
                });
            }
        }
        return out;
    }

    /** Removes this employee's decisions in the run that no longer match a debt (the days changed or it is gone). */
    @Transactional
    public void pruneDecisions(UUID runId, UUID employeeUserId, List<ReviewLine> lines) {
        List<UUID> kept = lines.stream().map(ReviewLine::settlement).flatMap(Optional::stream).map(LeaveDebtSettlement::getId).toList();
        List<LeaveDebtSettlement> stale = settlementRepository.findByPayrollRunIdAndEmployeeUserId(runId, employeeUserId).stream()
                .filter(s -> s.getAppliedAt() == null && !kept.contains(s.getId())).toList();
        settlementRepository.deleteAll(stale);
    }

    /** Loss-of-pay days HR marked on this employee's debts in the run (only decisions still matching a debt count). */
    @Transactional(readOnly = true)
    public BigDecimal lopDays(UUID runId, UUID employeeUserId, LocalDate cycleEnd) {
        return reviewLines(runId, employeeUserId, cycleEnd).stream()
                .map(ReviewLine::settlement).flatMap(Optional::stream)
                .filter(s -> LeaveDebtSettlement.MARK_LOP.equals(s.getDecision()))
                .map(LeaveDebtSettlement::getDays).reduce(ZERO, BigDecimal::add);
    }

    /** HR's decision on one debt in a run (replacing an earlier one). */
    @Transactional
    public LeaveDebtSettlement decide(UUID runId, LeaveBalance balance, BigDecimal days, String decision, String comment, UUID actorId) {
        if (!LeaveDebtSettlement.MARK_LOP.equals(decision) && !LeaveDebtSettlement.WAIVE.equals(decision)) {
            throw new IllegalArgumentException("decision must be MARK_LOP or WAIVE");
        }
        if (LeaveDebtSettlement.WAIVE.equals(decision) && (comment == null || comment.isBlank())) {
            throw new IllegalArgumentException("Give a reason for waiving the leave debt.");
        }
        LeaveDebtSettlement s = settlementRepository.findByPayrollRunIdAndEmployeeUserIdAndLeaveTypeIdAndYear(
                        runId, balance.getEmployeeUserId(), balance.getLeaveType().getId(), balance.getYear())
                .orElseGet(() -> LeaveDebtSettlement.builder().payrollRunId(runId).employeeUserId(balance.getEmployeeUserId())
                        .leaveTypeId(balance.getLeaveType().getId()).year(balance.getYear()).build());
        s.setDays(days);
        s.setDecision(decision);
        s.setComment(comment == null || comment.isBlank() ? null : comment.trim());
        s.setDecidedBy(actorId);
        s.setDecidedAt(LocalDateTime.now());
        return settlementRepository.save(s);
    }

    /**
     * Lock check: every decision in the run still matches its debt, and was made before the payroll was last processed
     * (a loss-of-pay decision made after it isn't in the payslips yet).
     */
    @Transactional(readOnly = true)
    public void requireSettlementsCurrent(PayrollRun run) {
        for (LeaveDebtSettlement s : settlementRepository.findByPayrollRunId(run.getId())) {
            if (s.getAppliedAt() != null) continue;
            if (run.getProcessedAt() == null || s.getDecidedAt().isAfter(run.getProcessedAt())) {
                throw new IllegalStateException("Leave debt decisions changed after the payroll was processed; process the payroll again before locking");
            }
            boolean current = reviewLines(run.getId(), s.getEmployeeUserId(), run.getCycleEnd()).stream()
                    .map(ReviewLine::settlement).flatMap(Optional::stream).anyMatch(x -> x.getId().equals(s.getId()));
            if (!current) {
                throw new IllegalStateException("A leave debt changed since the payroll was processed; process the payroll again before locking");
            }
        }
    }

    /** Run locked: each decided debt's days go back to the balance (loss of pay or waived), with a ledger entry. */
    @Transactional
    public void applySettlements(UUID runId, UUID actorId) {
        for (LeaveDebtSettlement s : settlementRepository.findByPayrollRunId(runId)) {
            if (s.getAppliedAt() != null) continue;
            move(s, s.getDays(), runId, actorId, LeaveDebtSettlement.MARK_LOP.equals(s.getDecision())
                    ? "Leave taken beyond credits: loss of pay in payroll" : "Leave taken beyond credits: waived in payroll");
            s.setAppliedAt(LocalDateTime.now());
            settlementRepository.save(s);
        }
    }

    /** Run unlocked: the days settled when it was locked are owed again. */
    @Transactional
    public void reverseSettlements(UUID runId, UUID actorId) {
        for (LeaveDebtSettlement s : settlementRepository.findByPayrollRunId(runId)) {
            if (s.getAppliedAt() == null) continue;
            move(s, s.getDays().negate(), runId, actorId, "Payroll unlocked: leave debt settlement undone");
            s.setAppliedAt(null);
            settlementRepository.save(s);
        }
    }

    private void move(LeaveDebtSettlement s, BigDecimal days, UUID runId, UUID actorId, String note) {
        balanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(s.getEmployeeUserId(), s.getLeaveTypeId(), s.getYear()).ifPresent(b -> {
            b.setUsedDays(b.getUsedDays().subtract(days).max(ZERO));
            balanceRepository.save(b);
            ledger.record(s.getEmployeeUserId(), b.getLeaveType(), s.getYear(), today(), LeaveLedgerEntry.DEBT_SETTLED,
                    LeaveLedgerEntry.CURRENT, days, SOURCE_PAYROLL_RUN, runId, note, actorId);
        });
    }

    // ── Exit ────────────────────────────────────────────────────────────────────────────────────

    /**
     * Days to recover in the Full &amp; Final: the negative balance in the leave year of the last working day
     * ({@link LeaveExitService#recoveryDays}) plus anything still uncovered in the year before it.
     */
    @Transactional
    public BigDecimal exitRecoveryDays(UUID employeeUserId) {
        BigDecimal days = leaveExitService.recoveryDays(employeeUserId);
        LeaveEmployeeProfile profile = employeeRepository.findLeaveProfile(employeeUserId).orElse(null);
        if (profile == null || profile.lastWorkingDay() == null) return days;
        int previous = LeaveBalanceService.leaveYearOf(profile.lastWorkingDay()) - 1;
        for (LeaveBalance b : balanceRepository.findByEmployeeUserIdAndYear(employeeUserId, previous)) {
            days = days.add(uncovered(b));
        }
        return days;
    }

    // ── Approved future leave that lost its cover ───────────────────────────────────────────────

    /** After the nightly crediting run (00:15), so the credits it posted or paused are already in. */
    @Scheduled(cron = "${app.leave.uncovered.cron:0 45 0 * * *}", zone = "${app.attendance.zone:Asia/Kolkata}")
    public void scheduledNotify() {
        try {
            int notified = notifyUncoveredFutureLeave();
            if (notified > 0) log.info("Uncovered future leave: notified {} balance(s)", notified);
        } catch (Exception e) {
            log.error("Uncovered future leave check failed", e);
        }
    }

    /**
     * Nightly: tells the employee and their manager when approved leave dated after today is no longer covered by the
     * year's credits (once per increase; the count resets when the leave is cancelled or the credits come back).
     * Returns how many balances were notified.
     */
    @Transactional
    public int notifyUncoveredFutureLeave() {
        LocalDate today = today();
        int year = LeaveBalanceService.leaveYearOf(today);
        int notified = 0;
        for (LeaveBalance b : balanceRepository.findUncoveredCandidates(List.of(year, year + 1))) {
            BigDecimal uncoveredFuture = debtOf(b, today, ZERO).map(d -> d.uncovered().min(d.future())).orElse(ZERO);
            BigDecimal told = b.getUncoveredNotifiedDays() == null ? ZERO : b.getUncoveredNotifiedDays();
            if (uncoveredFuture.compareTo(told) == 0) continue;
            if (uncoveredFuture.compareTo(told) > 0) {
                notify(b, uncoveredFuture);
                notified++;
            }
            b.setUncoveredNotifiedDays(uncoveredFuture);
            balanceRepository.save(b);
        }
        return notified;
    }

    private void notify(LeaveBalance b, BigDecimal days) {
        String leave = leaveName(b.getLeaveType().getName());
        String amount = LeaveBalanceService.formatDays(days) + (days.compareTo(BigDecimal.ONE) == 0 ? " day" : " days");
        String title = leave + " no longer fully covered";
        String why = "credits for " + LeaveBalanceService.yearLabel(b.getYear()) + " were reduced (a credit was paused, "
                + "the leave plan changed, or the leave type no longer applies)";
        notificationService.send(b.getEmployeeUserId(), NOTIFICATION_TYPE, title,
                "Your approved " + leave + " after today is no longer fully covered: " + amount + " won't be credited, because "
                        + why + ". Cancel or change that leave, or the days will be reviewed in payroll and may become loss of pay.",
                "/leave");
        String name = employeeRepository.findById(b.getEmployeeUserId()).map(e -> e.getFullName()).orElse("An employee");
        managerHistoryRepository.findByEmployeeUserIdAndEffectiveToIsNull(b.getEmployeeUserId())
                .map(EmployeeManagerHistory::getManagerUserId)
                .filter(Objects::nonNull)
                .filter(m -> !m.equals(b.getEmployeeUserId()))
                .ifPresent(m -> notificationService.send(m, NOTIFICATION_TYPE, title,
                        name + "'s approved " + leave + " is no longer fully covered: " + amount + " won't be credited, because "
                                + why + ". If it is still taken, the days will be reviewed in payroll.",
                        "/leave"));
    }

    /** "Paid Leave" stays as it is; "Study" becomes "Study leave" (no "Paid Leave leave"). */
    static String leaveName(String typeName) {
        return typeName.toLowerCase().endsWith("leave") ? typeName : typeName + " leave";
    }

    private LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    private static String key(UUID typeId, int year) {
        return typeId + "|" + year;
    }
}
