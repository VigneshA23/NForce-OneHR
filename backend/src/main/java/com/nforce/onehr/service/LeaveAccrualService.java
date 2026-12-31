package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.LeaveConfigDtos.AccrualCreditResponse;
import com.nforce.onehr.dto.LeaveConfigDtos.AccrualPreview;
import com.nforce.onehr.dto.LeaveConfigDtos.AccrualPreviewLine;
import com.nforce.onehr.dto.LeaveConfigDtos.AccrualRunResult;
import com.nforce.onehr.dto.LeaveEmployeeProfile;
import com.nforce.onehr.entity.LeaveAccrualCredit;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveLedgerEntry;
import com.nforce.onehr.entity.LeaveEntitlementPolicy;
import com.nforce.onehr.entity.LeavePlan;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveAccrualCreditRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.IntFunction;

import static java.math.BigDecimal.ZERO;

/**
 * Leave crediting (V314; per leave plan since LV-01). Every regular paid (ANNUAL) type's yearly quota
 * reaches an employee's balance as monthly credits recorded in {@link LeaveAccrualCredit}. The quota and
 * frequency of each month come from the employee's leave plan in effect that month
 * ({@link LeavePlanCatalog}), so a mid-year plan switch or plan version is prorated by month:
 * <ul>
 *   <li><b>Share of month m</b> = round2(quota·m/12) − round2(quota·(m−1)/12), so the year always adds up
 *       to the quota exactly (15 → 1.25 each month; 10 → 0.83, 0.84, 0.83 …).</li>
 *   <li><b>Eligible months</b>: from the joining month to the leave year's last month, stopping after the month of the last
 *       working day. A month whose plan doesn't include the type (or whose "applies to" rules exclude the
 *       employee) is not credited.</li>
 *   <li><b>Joining and exit months</b> (LV-04, per plan): by MONTHS they count whole — or not at all when the
 *       plan's cut-off day says so (joined after it / left before it); by CALENDAR_DAYS they count the share of
 *       the month served.</li>
 *   <li><b>MONTHLY</b>: a month is credited once its 1st has arrived; a partly-served month is rounded per the
 *       plan (nearest / down / up to 0.5, or not at all).</li>
 *   <li><b>YEARLY</b> (all at once): a run of months under one plan and quota is credited once its first
 *       month has arrived. A part-year run (joiner, leaver, plan switch) is rounded per the plan (by default
 *       to the nearest 0.5), the difference on its last month.</li>
 * </ul>
 * LV-03 adds QUARTERLY and HALF_YEARLY crediting (a quarter's / half-year's months credited together), credit
 * timing (START: on the period's first day; END: once the period is over) and pausing: a period's credit is
 * withheld, as a 0-day PAUSED ledger row, when loss of pay or unpaid leave in the period it depends on is over
 * the plan's limit. {@link #preview} shows what a run would post without posting it.
 * Worked example: quota 15, joined 1 October, whole months → 3 × 1.25 = 3.75, nearest 0.5 → 4.
 * A credit is added to {@code leave_balances.total_days} only when its ledger row is inserted, so
 * running this again (nightly, on view, from "Run now", on two instances) never double-credits.
 * Employees no longer active, or no longer eligible for the type, get no new credits; what they already
 * have stays. Plan changes re-credit months already credited through {@link #reconcile}.
 *
 * <p>YE-06: a month {@code m} of {@code year} is the m-th month of that leave year ({@link LeaveYear}): month 1 is
 * April for an April–March leave year, January (the calendar's numbering) for the default. A year a leave-year change
 * stretched or shrank has {@link LeaveYear#monthsIn} months (1 to 23), each earning the same monthly share — months
 * past the 12th form periods of their own (a quarter, a half-year, or for YEARLY a part-year credited at once).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeaveAccrualService {

    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);
    private static final BigDecimal TWO = BigDecimal.valueOf(2);

    private final LeaveTypeRepository leaveTypeRepository;
    private final LeaveBalanceRepository leaveBalanceRepository;
    private final LeaveAccrualCreditRepository creditRepository;
    private final EmployeeRepository employeeRepository;
    private final LeavePlanRuleService planRuleService;
    private final AttendanceProperties attendanceProperties;
    private final PlatformTransactionManager transactionManager;
    private final LeaveJobMonitor jobMonitor;
    private final LeaveAccrualPauseFacts pauseFacts;
    private final LeaveLedger ledger;

    // ── The schedule (pure) ─────────────────────────────────────────────────────────────────────

    public static BigDecimal monthShare(BigDecimal quota, int month) {
        return cumulative(quota, month).subtract(cumulative(quota, month - 1));
    }

    private static BigDecimal cumulative(BigDecimal quota, int months) {
        return quota.multiply(BigDecimal.valueOf(months)).divide(TWELVE, 2, RoundingMode.HALF_UP);
    }

    /**
     * LV-04: how a plan prorates a part-year entitlement. {@code method} MONTHS or CALENDAR_DAYS; {@code cutoffDay}
     * (MONTHS) joining on/before it counts the joining month, leaving on/after it the exit month (null = always);
     * {@code rounding} NEAREST_HALF, DOWN_HALF, UP_HALF or NONE.
     */
    public record Proration(String method, Integer cutoffDay, String rounding) {
        /** How crediting worked before LV-04: whole joining and exit months, nearest 0.5. */
        public static final Proration DEFAULT = new Proration(LeavePlan.PRORATE_MONTHS, null, LeavePlan.ROUND_NEAREST_HALF);

        public static Proration of(LeavePlan p) {
            return new Proration(p.getProrationMethod() == null ? LeavePlan.PRORATE_MONTHS : p.getProrationMethod(),
                    p.getProrationCutoffDay(), p.getProrationRounding() == null ? LeavePlan.ROUND_NEAREST_HALF : p.getProrationRounding());
        }

        /**
         * The part of month {@code m} of {@code year} the employee counts for (0 to 1): 1 unless it is the joining
         * or the exit month.
         */
        BigDecimal fraction(int year, int m, LocalDate joining, LocalDate lastWorkingDay) {
            boolean joinMonth = LeaveYear.inMonth(joining, year, m);
            boolean exitMonth = LeaveYear.inMonth(lastWorkingDay, year, m);
            if (!joinMonth && !exitMonth) return BigDecimal.ONE;
            int length = LeaveYear.yearMonth(year, m).lengthOfMonth();
            int from = joinMonth ? joining.getDayOfMonth() : 1;
            int to = exitMonth ? lastWorkingDay.getDayOfMonth() : length;
            if (to < from) return ZERO;
            if (LeavePlan.PRORATE_CALENDAR_DAYS.equals(method)) {
                return BigDecimal.valueOf(to - from + 1).divide(BigDecimal.valueOf(length), 6, RoundingMode.HALF_UP);
            }
            if (cutoffDay == null) return BigDecimal.ONE;
            boolean counts = (!joinMonth || from <= cutoffDay) && (!exitMonth || to >= Math.min(cutoffDay, length));
            return counts ? BigDecimal.ONE : ZERO;
        }

        /** {@code days} rounded to a half day per {@link #rounding} (2 decimals for NONE). */
        BigDecimal round(BigDecimal days) {
            RoundingMode mode = switch (rounding == null ? LeavePlan.ROUND_NEAREST_HALF : rounding) {
                case LeavePlan.ROUND_DOWN_HALF -> RoundingMode.FLOOR;
                case LeavePlan.ROUND_UP_HALF -> RoundingMode.CEILING;
                case LeavePlan.ROUND_NONE -> null;
                default -> RoundingMode.HALF_UP;
            };
            if (mode == null) return days.setScale(2, RoundingMode.HALF_UP);
            return days.multiply(TWO).setScale(0, mode).divide(TWO, 2, RoundingMode.UNNECESSARY);
        }
    }

    /**
     * What governs one month's credit: the plan (null in single-rule calls), the yearly quota, the frequency, the
     * plan's proration and (LV-03) when the period is credited and whether it can be paused.
     */
    public record MonthRule(UUID planId, BigDecimal quota, String frequency, Proration proration, LeavePlanCatalog.Accrual accrual) {

        public MonthRule(UUID planId, BigDecimal quota, String frequency) {
            this(planId, quota, frequency, Proration.DEFAULT, LeavePlanCatalog.Accrual.DEFAULT);
        }

        public MonthRule(UUID planId, BigDecimal quota, String frequency, Proration proration) {
            this(planId, quota, frequency, proration, LeavePlanCatalog.Accrual.DEFAULT);
        }

        String freq() {
            return frequency == null ? LeaveEntitlementPolicy.YEARLY : frequency;
        }

        /** Months in one credit period: 1 (MONTHLY), 3 (QUARTERLY), 6 (HALF_YEARLY) or 12 (YEARLY). */
        int periodMonths() {
            return switch (freq()) {
                case LeaveEntitlementPolicy.MONTHLY -> 1;
                case LeaveEntitlementPolicy.QUARTERLY -> 3;
                case LeaveEntitlementPolicy.HALF_YEARLY -> 6;
                default -> 12;
            };
        }

        /** The first month of the credit period that month {@code m} belongs to. */
        int periodStart(int m) {
            int n = periodMonths();
            return (m - 1) / n * n + 1;
        }

        boolean atEnd() {
            return accrual != null && accrual.atEnd();
        }

        boolean sameRun(MonthRule o) {
            return o != null && Objects.equals(planId, o.planId) && freq().equals(o.freq())
                    && quota.compareTo(o.quota) == 0 && atEnd() == o.atEnd();
        }
    }

    /** month → days for every eligible month of {@code year} under one quota and frequency. */
    public static Map<Integer, BigDecimal> schedule(BigDecimal quota, String frequency, LocalDate joining,
                                                    LocalDate lastWorkingDay, int year) {
        MonthRule r = quota == null ? null : new MonthRule(null, quota, frequency);
        return schedule(m -> r, joining, lastWorkingDay, year);
    }

    /**
     * month → days for every eligible month of {@code year}: from the joining month to the month of the
     * last working day, each month's share from that month's rule; a month with no rule or a 0 quota is
     * not credited. The joining and exit months are prorated by their plan's {@link Proration} (a month that
     * doesn't count at all is left out). Months credited together (see {@link #periodGroups}) that don't make up a
     * whole period (a joiner, a leaver, a plan switch, a partly-served month) are rounded per the plan, the
     * difference on the last month.
     */
    public static Map<Integer, BigDecimal> schedule(IntFunction<MonthRule> ruleOfMonth, LocalDate joining,
                                                    LocalDate lastWorkingDay, int year) {
        TreeMap<Integer, BigDecimal> out = new TreeMap<>();
        // A year reshaped by a leave-year change has more or fewer than 12 months; each month still earns quota/12.
        int months = LeaveYear.monthsIn(year);
        int first = joining == null || LeaveYear.of(joining) < year ? 1 : LeaveYear.of(joining) == year ? LeaveYear.monthIndex(joining) : months + 1;
        int last = lastWorkingDay == null || LeaveYear.of(lastWorkingDay) > year ? months
                : LeaveYear.of(lastWorkingDay) == year ? LeaveYear.monthIndex(lastWorkingDay) : 0;
        Map<Integer, MonthRule> rules = new HashMap<>();
        Set<Integer> partial = new HashSet<>();
        for (int m = first; m <= last; m++) {
            MonthRule r = ruleOfMonth.apply(m);
            if (r == null || r.quota() == null || r.quota().signum() <= 0) continue;
            Proration p = r.proration() == null ? Proration.DEFAULT : r.proration();
            BigDecimal fraction = p.fraction(year, m, joining, lastWorkingDay);
            if (fraction.signum() == 0) continue;
            BigDecimal share = monthShare(r.quota(), m);
            if (fraction.compareTo(BigDecimal.ONE) < 0) {
                share = share.multiply(fraction).setScale(2, RoundingMode.HALF_UP);
                partial.add(m);
            }
            rules.put(m, r);
            out.put(m, share);
        }
        for (List<Integer> group : periodGroups(out.keySet(), rules)) {
            MonthRule r = rules.get(group.get(0));
            Proration p = r.proration() == null ? Proration.DEFAULT : r.proration();
            int gFirst = group.get(0), gLast = group.get(group.size() - 1);
            boolean wholePeriod = gFirst == r.periodStart(gFirst) && gLast == r.periodStart(gFirst) + r.periodMonths() - 1
                    && group.stream().noneMatch(partial::contains);
            if (wholePeriod) continue;
            BigDecimal total = group.stream().map(out::get).reduce(ZERO, BigDecimal::add);
            // The difference goes on the group's last month; a rounding-down larger than that month (a short
            // exit month) continues on the months before it, so no month goes negative.
            BigDecimal diff = p.round(total).subtract(total);
            for (int i = group.size() - 1; i >= 0 && diff.signum() != 0; i--) {
                int month = group.get(i);
                BigDecimal adjusted = out.get(month).add(diff);
                if (adjusted.signum() >= 0 || i == 0) {
                    out.put(month, adjusted.max(ZERO));
                    diff = ZERO;
                } else {
                    diff = adjusted;
                    out.put(month, ZERO);
                }
            }
        }
        return out;
    }

    /** Runs of consecutive months under the same plan, frequency and quota. */
    private static List<List<Integer>> runs(Collection<Integer> months, Map<Integer, MonthRule> rules) {
        List<List<Integer>> out = new ArrayList<>();
        List<Integer> current = null;
        Integer prev = null;
        for (int m : new java.util.TreeSet<>(months)) {
            if (current == null || m != prev + 1 || !rules.get(m).sameRun(rules.get(prev))) {
                current = new ArrayList<>();
                out.add(current);
            }
            current.add(m);
            prev = m;
        }
        return out;
    }

    /**
     * LV-03: months credited together, meaning consecutive months of one run (same plan, quota, frequency and
     * timing) in the same credit period: a single month (MONTHLY), a quarter, a half-year or the year (YEARLY).
     */
    static List<List<Integer>> periodGroups(Collection<Integer> months, Map<Integer, MonthRule> rules) {
        List<List<Integer>> out = new ArrayList<>();
        for (List<Integer> run : runs(months, rules)) {
            List<Integer> current = null;
            int start = -1;
            for (int m : run) {
                int periodStart = rules.get(m).periodStart(m);
                if (current == null || periodStart != start) {
                    current = new ArrayList<>();
                    out.add(current);
                    start = periodStart;
                }
                current.add(m);
            }
        }
        return out;
    }

    /**
     * LV-03: one credit: the months credited together, under {@code rule}, on {@code creditDate}. A pause looks at
     * [{@code pauseFrom}, {@code pauseTo}]: the period itself when credited at the END, the period before it when
     * credited at the START (its own period hasn't happened yet).
     */
    public record Credit(List<Integer> months, MonthRule rule, LocalDate creditDate, LocalDate pauseFrom, LocalDate pauseTo) {}

    /**
     * The credits of {@code schedule} in date order. START: on the 1st of the first month (a joiner's first months
     * at once). END: the day after the period's last day, or after the last working day for a leaver's last period.
     */
    public static List<Credit> credits(Map<Integer, BigDecimal> schedule, IntFunction<MonthRule> ruleOfMonth, int year,
                                       LocalDate lastWorkingDay) {
        Map<Integer, MonthRule> rules = new HashMap<>();
        for (int m : schedule.keySet()) rules.put(m, ruleOfMonth.apply(m));
        List<Credit> out = new ArrayList<>();
        for (List<Integer> group : periodGroups(schedule.keySet(), rules)) {
            int first = group.get(0), last = group.get(group.size() - 1);
            MonthRule r = rules.get(first);
            LocalDate periodStart = LeaveYear.monthStart(year, r.periodStart(first));
            if (r.atEnd()) {
                LocalDate end = LeaveYear.yearMonth(year, last).atEndOfMonth();
                if (lastWorkingDay != null && lastWorkingDay.isBefore(end)) end = lastWorkingDay;
                out.add(new Credit(List.copyOf(group), r, end.plusDays(1), LeaveYear.monthStart(year, first), end));
            } else {
                out.add(new Credit(List.copyOf(group), r, LeaveYear.monthStart(year, first),
                        periodStart.minusMonths(r.periodMonths()), periodStart.minusDays(1)));
            }
        }
        return out;
    }

    /** The months of {@code schedule} whose credit date has arrived by {@code today} (one quota and frequency). */
    public static Set<Integer> dueMonths(Map<Integer, BigDecimal> schedule, String frequency, int year, LocalDate today) {
        MonthRule r = new MonthRule(null, BigDecimal.ONE, frequency);
        return dueMonths(schedule, m -> r, year, today);
    }

    public static Set<Integer> dueMonths(Map<Integer, BigDecimal> schedule, IntFunction<MonthRule> ruleOfMonth, int year,
                                         LocalDate today) {
        return dueMonths(schedule, ruleOfMonth, year, today, null);
    }

    /** The months whose credit (see {@link #credits}) is dated on or before {@code today}. */
    public static Set<Integer> dueMonths(Map<Integer, BigDecimal> schedule, IntFunction<MonthRule> ruleOfMonth, int year,
                                         LocalDate today, LocalDate lastWorkingDay) {
        Set<Integer> due = new HashSet<>();
        for (Credit c : credits(schedule, ruleOfMonth, year, lastWorkingDay)) {
            if (!c.creditDate().isAfter(today)) due.addAll(c.months());
        }
        return due;
    }

    /**
     * LV-03: why {@code c} is withheld, or null when it isn't: more loss of pay, or more approved unpaid leave, in
     * the period it depends on than its rule allows.
     */
    static String pauseReason(Credit c, LeaveAccrualPauseFacts.Facts facts) {
        LeavePlanCatalog.Accrual a = c.rule().accrual();
        if (a == null || !a.pauses()) return null;
        String period = c.pauseFrom() + " to " + c.pauseTo();
        if (a.pauseLopOverDays() != null) {
            BigDecimal lop = facts.lopDays(c.pauseFrom(), c.pauseTo());
            if (lop.compareTo(a.pauseLopOverDays()) > 0) {
                return "Loss of pay " + plain(lop) + " day(s) from " + period + " (more than " + plain(a.pauseLopOverDays()) + ")";
            }
        }
        if (a.pauseUnpaidOverDays() != null) {
            BigDecimal unpaid = facts.unpaidDays(c.pauseFrom(), c.pauseTo());
            if (unpaid.compareTo(a.pauseUnpaidOverDays()) > 0) {
                return "Unpaid leave " + plain(unpaid) + " day(s) from " + period + " (more than " + plain(a.pauseUnpaidOverDays()) + ")";
            }
        }
        return null;
    }

    private static String plain(BigDecimal d) {
        return d.stripTrailingZeros().toPlainString();
    }

    /** LV-03: a credit that is due and not yet posted: its open months, their days, and why it is paused (null = credit it). */
    public record Due(Credit credit, List<Integer> months, BigDecimal days, String pauseReason) {
        public boolean paused() {
            return pauseReason != null;
        }
    }

    /**
     * The credits dated on or before {@code asOf} with months not yet in the ledger ({@code posted}), each either to
     * credit or, when its rule's pause applies, to withhold. Months of 0 days are left out.
     */
    static List<Due> dues(Map<Integer, BigDecimal> schedule, IntFunction<MonthRule> ruleOfMonth, int year, LocalDate lastWorkingDay,
                          Set<Integer> posted, LocalDate asOf, LeaveAccrualPauseFacts.Facts facts) {
        List<Due> out = new ArrayList<>();
        for (Credit c : credits(schedule, ruleOfMonth, year, lastWorkingDay)) {
            if (c.creditDate().isAfter(asOf)) continue;
            List<Integer> open = c.months().stream()
                    .filter(m -> !posted.contains(m) && schedule.get(m) != null && schedule.get(m).signum() != 0).toList();
            if (open.isEmpty()) continue;
            BigDecimal days = open.stream().map(schedule::get).reduce(ZERO, BigDecimal::add);
            out.add(new Due(c, open, days, pauseReason(c, facts)));
        }
        return out;
    }

    /**
     * The rule of {@code type} for month {@code m} of {@code year}: the employee's plan on the 1st (on the
     * joining date in the joining month). {@code requireEligible} also applies the type's "applies to" rules;
     * re-crediting after a plan change doesn't, so losing eligibility alone never takes credits back.
     */
    static MonthRule monthRule(LeavePlanCatalog catalog, UUID employeeUserId, LeaveEmployeeProfile profile, LeaveType type,
                               int year, int m, boolean requireEligible) {
        LocalDate date = LeaveYear.monthStart(year, m);
        LocalDate joining = profile != null ? profile.joiningDate() : null;
        if (LeaveYear.inMonth(joining, year, m) && joining.isAfter(date)) date = joining;
        final LocalDate on = date;
        Optional<LeavePlanCatalog.TypeRule> rule = requireEligible
                ? LeaveEligibilityService.applicableRule(catalog, employeeUserId, profile, type.getId(), date)
                        // LV-06: a month counts only once the type's minimum tenure is reached on its date
                        .filter(r -> r.eligibility().tenureMet(employeeUserId, profile, on))
                : catalog.ruleFor(employeeUserId, type.getId(), date);
        return rule.map(r -> new MonthRule(r.planId(), r.creditedQuota(), r.creditFrequency(),
                catalog.plan(r.planId()).map(Proration::of).orElse(Proration.DEFAULT),
                r.accrual() == null ? LeavePlanCatalog.Accrual.DEFAULT : r.accrual())).orElse(null);
    }

    /**
     * LV-06: the type isn't allowed during probation and the employee is on probation {@code today}: nothing is
     * credited yet. Once probation is over the due months — including those of the probation period — are
     * credited by the next run, so the entitlement is caught up on confirmation.
     */
    static boolean heldForProbation(LeavePlanCatalog catalog, UUID employeeUserId, LeaveEmployeeProfile profile,
                                    LeaveType type, LocalDate today) {
        return catalog.ruleFor(employeeUserId, type.getId(), today)
                .map(r -> r.eligibility().probationBlocks(employeeUserId, profile, today)).orElse(false);
    }

    // ── Per balance ─────────────────────────────────────────────────────────────────────────────

    public LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    /**
     * Credits every due, not-yet-credited month of (employee, type, year) and returns the days added; a due credit
     * whose pause applies (LV-03) is recorded as PAUSED instead. Creates the balance row (0 credited) if needed.
     * Nothing for an employee no longer employed, for inactive types, or for anything but regular paid leave.
     */
    @Transactional
    public BigDecimal accrue(UUID employeeUserId, LeaveType type, int year) {
        if (!type.isAnnualBalance() || !type.isActive()) return ZERO;
        LeaveEmployeeProfile profile = employeeRepository.findLeaveProfile(employeeUserId).orElse(null);
        if (profile == null || !profile.employed()) return ZERO;
        LeavePlanCatalog catalog = planRuleService.catalog(List.of(employeeUserId));
        Posting posting = plan(catalog, profile, type, year, postedMonths(employeeUserId, type, year), today());
        return posting == null ? ZERO : post(posting)[0];
    }

    private Set<Integer> postedMonths(UUID employeeUserId, LeaveType type, int year) {
        Set<Integer> out = new HashSet<>();
        creditRepository.findByEmployeeUserIdAndLeaveTypeIdAndYearOrderByMonthAsc(employeeUserId, type.getId(), year)
                .forEach(c -> out.add(c.getMonth()));
        return out;
    }

    /** LV-03: what a run would post for one (employee, type, year): the due credits, each credited or paused. */
    public record Posting(UUID employeeUserId, LeaveType type, int year, Map<Integer, BigDecimal> schedule, List<Due> dues) {}

    /**
     * What is due for (employee, type, year) by {@code asOf} and not yet {@code posted}; null when nothing is (or the
     * type is held while the employee is on probation, LV-06).
     */
    private Posting plan(LeavePlanCatalog catalog, LeaveEmployeeProfile p, LeaveType type, int year, Set<Integer> posted, LocalDate asOf) {
        if (heldForProbation(catalog, p.userId(), p, type, asOf)) return null;
        IntFunction<MonthRule> rules = m -> monthRule(catalog, p.userId(), p, type, year, m, true);
        Map<Integer, BigDecimal> schedule = schedule(rules, p.joiningDate(), p.lastWorkingDay(), year);
        if (schedule.isEmpty()) return null;
        List<Due> dues = dues(schedule, rules, year, p.lastWorkingDay(), posted, asOf, pauseFacts.of(p.userId()));
        return dues.isEmpty() ? null : new Posting(p.userId(), type, year, schedule, dues);
    }

    /** Posts {@code posting}: {days credited, months paused}. Only rows this call inserts count (re-runs add nothing). */
    private BigDecimal[] post(Posting posting) {
        Set<Integer> credit = new HashSet<>(), pause = new HashSet<>();
        for (Due d : posting.dues()) (d.paused() ? pause : credit).addAll(d.months());
        BigDecimal added = credit(posting.employeeUserId(), posting.type(), posting.year(), posting.schedule(), credit);
        int paused = 0;
        for (int m : sortedMonths(pause)) {
            paused += creditRepository.insertPausedIfAbsent(UUID.randomUUID(), posting.employeeUserId(), posting.type().getId(),
                    posting.year(), m);
        }
        return new BigDecimal[] {added, BigDecimal.valueOf(paused)};
    }

    private BigDecimal credit(UUID employeeUserId, LeaveType type, int year, Map<Integer, BigDecimal> schedule, Set<Integer> months) {
        if (months.isEmpty()) return ZERO;
        leaveBalanceRepository.insertIfAbsent(employeeUserId, type.getId(), year, ZERO);
        LeaveBalance b = leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(employeeUserId, type.getId(), year)
                .orElseThrow();
        BigDecimal added = ZERO;
        for (int m : sortedMonths(months)) {
            BigDecimal days = schedule.get(m);
            if (days == null || days.signum() == 0) continue;
            UUID creditId = UUID.randomUUID();
            if (creditRepository.insertIfAbsent(creditId, employeeUserId, type.getId(), year, m, days) == 1) {
                added = added.add(days);
                ledger.record(employeeUserId, type, year, LeaveYear.monthStart(year, m), LeaveLedgerEntry.ACCRUAL,
                        LeaveLedgerEntry.CURRENT, days, "ACCRUAL_CREDIT", creditId, "Credited for " + monthLabel(year, m), null);
            }
        }
        if (added.signum() != 0) {
            b.setTotalDays(b.getTotalDays().add(added));
            leaveBalanceRepository.save(b);
        }
        return added;
    }

    /** Credits still to come this year for a balance, and the next one. */
    public record Projection(String frequency, BigDecimal upcomingDays, LocalDate nextCreditDate, BigDecimal nextCreditDays) {
        public static final Projection NONE = new Projection(LeaveEntitlementPolicy.YEARLY, ZERO, null, null);
    }

    /**
     * What (employee, type, year) will still be credited under the plan rules in force, for an employee who
     * is employed and eligible — the advance an employee may take, and the "next credit" hint.
     */
    @Transactional(readOnly = true)
    public Projection project(UUID employeeUserId, LeaveType type, int year) {
        if (!type.isAnnualBalance()) return Projection.NONE;
        LeavePlanCatalog catalog = planRuleService.catalog(List.of(employeeUserId));
        String frequency = frequencyShownFor(catalog, employeeUserId, type, year);
        if (!type.isActive()) return new Projection(frequency, ZERO, null, null);
        LeaveEmployeeProfile profile = employeeRepository.findLeaveProfile(employeeUserId).orElse(null);
        if (profile == null || !profile.employed()) return new Projection(frequency, ZERO, null, null);
        IntFunction<MonthRule> rules = m -> monthRule(catalog, employeeUserId, profile, type, year, m, true);
        Map<Integer, BigDecimal> schedule = schedule(rules, profile.joiningDate(), profile.lastWorkingDay(), year);
        Set<Integer> posted = postedMonths(employeeUserId, type, year);
        BigDecimal upcoming = ZERO;
        Credit next = null;
        BigDecimal nextDays = ZERO;
        for (Credit c : credits(schedule, rules, year, profile.lastWorkingDay())) {
            BigDecimal open = c.months().stream().filter(m -> !posted.contains(m)).map(schedule::get).reduce(ZERO, BigDecimal::add);
            boolean anyOpen = c.months().stream().anyMatch(m -> !posted.contains(m));
            if (!anyOpen) continue;
            upcoming = upcoming.add(open);
            if (next == null) {
                next = c;
                nextDays = open;
            }
        }
        if (next == null) return new Projection(frequency, ZERO, null, null);
        // the credit arrives on its date: the 1st of its first month (START) or once its period is over (END)
        return new Projection(next.rule().freq(), upcoming, next.creditDate(), nextDays);
    }

    /** The frequency to show for a year: this month's rule for the current year, the first month's for a later year, the last month's for an earlier one. */
    private String frequencyShownFor(LeavePlanCatalog catalog, UUID employeeUserId, LeaveType type, int year) {
        LocalDate today = today();
        int current = LeaveYear.of(today);
        LocalDate date = year == current ? today : year > current ? LeaveYear.start(year) : LeaveYear.end(year);
        return catalog.ruleFor(employeeUserId, type.getId(), date)
                .map(LeavePlanCatalog.TypeRule::creditFrequency).orElse(LeaveEntitlementPolicy.YEARLY);
    }

    @Transactional(readOnly = true)
    public List<AccrualCreditResponse> history(UUID employeeUserId, UUID leaveTypeId, int year) {
        return creditRepository.findByEmployeeUserIdAndLeaveTypeIdAndYearOrderByMonthAsc(employeeUserId, leaveTypeId, year).stream()
                .map(c -> new AccrualCreditResponse(c.getYear(), c.getMonth(), c.getDays(), c.getSource(), c.getCreditedAt(),
                        monthLabel(c.getYear(), c.getMonth())))
                .toList();
    }

    /**
     * After a plan change (LV-01) — an employee switched plan, a plan version was added or edited — the
     * months already credited from {@code from}'s month on are re-credited at what the plans now say; the
     * difference is added to the balance, so manual adjustments survive. This is what prorates a mid-year
     * plan switch: months under the old plan keep its shares, the rest get the new plan's, and a month
     * whose plan no longer includes the type is taken back. Losing "applies to" eligibility alone never
     * takes credits back.
     *
     * <p>A balance from before crediting existed (V314 MIGRATION rows, no per-month figures) is re-credited
     * only when {@code includeMigrated} and the change covers its whole year; its credited total is then set
     * to the new shares outright (the "update existing balances" option).
     *
     * @param employeeUserIds the employees affected, or null for everyone
     * @return the number of balance rows changed
     */
    @Transactional
    public int reconcile(Collection<UUID> employeeUserIds, LocalDate from, boolean includeMigrated) {
        LeavePlanCatalog catalog = employeeUserIds == null ? planRuleService.catalogForAll() : planRuleService.catalog(employeeUserIds);
        int changed = 0;
        for (Recredit r : recredits(catalog, employeeUserIds, from, includeMigrated)) {
            if (apply(r)) changed++;
        }
        return changed;
    }

    /**
     * One balance's re-credit, worked out by {@link #recredits} before anything is written: the months whose share
     * changes ({@code months}, each with its new share), or for a migrated balance ({@code migratedReset}) every row
     * set to its share. {@link #reconcile} applies it; the assignment preview only shows it.
     */
    public record Recredit(LeaveBalance balance, int year, boolean migratedReset, List<MonthShare> months, BigDecimal delta) {
        public BigDecimal creditedBefore() {
            return balance.getTotalDays();
        }

        public BigDecimal creditedAfter() {
            return balance.getTotalDays().add(delta);
        }
    }

    /** A credited month's row and the share it gets ({@code before} = what it holds now). */
    public record MonthShare(LeaveAccrualCredit row, int month, BigDecimal before, BigDecimal after) {}

    /**
     * What {@link #reconcile} would change under {@code catalog} (which may hold an assignment not saved yet), without
     * changing anything: one entry per balance whose credited months differ (or, migrated, that would be re-credited).
     */
    @Transactional(readOnly = true)
    public List<Recredit> recredits(LeavePlanCatalog catalog, Collection<UUID> employeeUserIds, LocalDate from, boolean includeMigrated) {
        int fromYear = LeaveBalanceService.leaveYearOf(from);
        List<LeaveBalance> balances = employeeUserIds == null ? leaveBalanceRepository.findByYearGreaterThanEqual(fromYear)
                : employeeUserIds.isEmpty() ? List.of()
                : leaveBalanceRepository.findByEmployeeUserIdInAndYearGreaterThanEqual(employeeUserIds, fromYear);
        Map<UUID, LeaveEmployeeProfile> profiles = new HashMap<>();
        if (!balances.isEmpty() && employeeUserIds != null && employeeUserIds.size() <= 50) {
            for (UUID id : employeeUserIds) employeeRepository.findLeaveProfile(id).ifPresent(p -> profiles.put(p.userId(), p));
        } else if (!balances.isEmpty()) {
            employeeRepository.findLeaveProfiles().forEach(p -> profiles.put(p.userId(), p));
        }
        List<Recredit> out = new ArrayList<>();
        for (LeaveBalance b : balances) {
            LeaveType type = b.getLeaveType();
            if (!type.isAnnualBalance()) continue;
            LeaveEmployeeProfile profile = profiles.get(b.getEmployeeUserId());
            int year = b.getYear();
            Map<Integer, BigDecimal> schedule = schedule(m -> monthRule(catalog, b.getEmployeeUserId(), profile, type, year, m, false),
                    profile != null ? profile.joiningDate() : null, profile != null ? profile.lastWorkingDay() : null, year);
            List<LeaveAccrualCredit> rows = creditRepository.findByEmployeeUserIdAndLeaveTypeIdAndYearOrderByMonthAsc(
                    b.getEmployeeUserId(), type.getId(), year);
            if (rows.isEmpty()) continue;
            int fromMonth = year == fromYear ? LeaveYear.monthIndex(from) : 1;
            boolean migrated = rows.stream().anyMatch(r -> LeaveAccrualCredit.SOURCE_MIGRATION.equals(r.getSource()));
            List<MonthShare> months = new ArrayList<>();
            if (migrated) {
                if (!includeMigrated || fromMonth != 1) continue;
                BigDecimal newCredited = ZERO;
                for (LeaveAccrualCredit r : rows) {
                    BigDecimal share = schedule.getOrDefault(r.getMonth(), ZERO);
                    newCredited = newCredited.add(share);
                    months.add(new MonthShare(r, r.getMonth(), r.getDays(), share));
                }
                out.add(new Recredit(b, year, true, months, newCredited.subtract(b.getTotalDays())));
            } else {
                BigDecimal delta = ZERO;
                for (LeaveAccrualCredit r : rows) {
                    if (r.getMonth() < fromMonth) continue;
                    // LV-03: a withheld month stays withheld
                    if (LeaveAccrualCredit.SOURCE_PAUSED.equals(r.getSource())) continue;
                    BigDecimal share = schedule.getOrDefault(r.getMonth(), ZERO);
                    if (share.compareTo(r.getDays()) == 0) continue;
                    delta = delta.add(share.subtract(r.getDays()));
                    months.add(new MonthShare(r, r.getMonth(), r.getDays(), share));
                }
                if (months.isEmpty()) continue;
                out.add(new Recredit(b, year, false, months, delta));
            }
        }
        return out;
    }

    /** One employee's yearly entitlement of a leave type over one leave year, under two leave-year calendars. */
    public record EntitlementChange(UUID employeeUserId, LeaveType type, BigDecimal before, BigDecimal after) {}

    /**
     * Leave-year change preview: what every employed employee's regular paid types add up to over leave year {@code year}
     * under {@code before} and under {@code after} — the credits a stretched year gains (months 13+ at the monthly rate)
     * or a shrunk one loses. Only employees whose total differs are returned; nothing is written. One catalog and one
     * profile query for everyone, the rest in memory.
     */
    @Transactional(readOnly = true)
    public List<EntitlementChange> entitlementChanges(int year, LeaveYearCalendar before, LeaveYearCalendar after) {
        List<LeaveEmployeeProfile> employees = employeeRepository.findLeaveProfiles().stream()
                .filter(LeaveEmployeeProfile::employed).toList();
        LeavePlanCatalog catalog = planRuleService.catalogForAll();
        List<EntitlementChange> out = new ArrayList<>();
        for (LeaveType type : leaveTypeRepository.findByActiveTrueOrderByNameAsc()) {
            if (!type.isAnnualBalance()) continue;
            for (LeaveEmployeeProfile p : employees) {
                BigDecimal b = LeaveYear.using(before, () -> yearTotal(catalog, p, type, year));
                BigDecimal a = LeaveYear.using(after, () -> yearTotal(catalog, p, type, year));
                if (a.compareTo(b) != 0) out.add(new EntitlementChange(p.userId(), type, b, a));
            }
        }
        return out;
    }

    private static BigDecimal yearTotal(LeavePlanCatalog catalog, LeaveEmployeeProfile p, LeaveType type, int year) {
        return schedule(m -> monthRule(catalog, p.userId(), p, type, year, m, true), p.joiningDate(), p.lastWorkingDay(), year)
                .values().stream().reduce(ZERO, BigDecimal::add);
    }

    /** A (leave type, leave year) and the days the next crediting run would credit for it. */
    public record DueCredit(LeaveType type, int year, BigDecimal days) {}

    /**
     * What the next crediting run would credit for one employee under {@code catalog} (which may hold an assignment not
     * saved yet), without crediting anything: per active regular paid type, the due, not-yet-credited months of the
     * current leave year (and, in its first month, the previous one). Paused credits are left out.
     */
    @Transactional(readOnly = true)
    public List<DueCredit> dueCredits(LeavePlanCatalog catalog, UUID employeeUserId) {
        LeaveEmployeeProfile profile = employeeRepository.findLeaveProfile(employeeUserId).orElse(null);
        if (profile == null || !profile.employed()) return List.of();
        LocalDate today = today();
        int year = LeaveBalanceService.leaveYearOf(today);
        List<Integer> years = LeaveYear.monthIndex(today) == 1 ? List.of(year - 1, year) : List.of(year);
        List<DueCredit> out = new ArrayList<>();
        for (LeaveType type : leaveTypeRepository.findByActiveTrueOrderByNameAsc()) {
            if (!type.isAnnualBalance()) continue;
            for (int y : years) {
                Posting posting = plan(catalog, profile, type, y, postedMonths(employeeUserId, type, y), today);
                if (posting == null) continue;
                BigDecimal days = posting.dues().stream().filter(d -> !d.paused()).map(Due::days).reduce(ZERO, BigDecimal::add);
                if (days.signum() != 0) out.add(new DueCredit(type, y, days));
            }
        }
        return out;
    }

    /**
     * Writes re-credits worked out by {@link #recredits} (a leave-year change keeps only the months it re-works). Returns
     * the number of balance rows changed.
     */
    @Transactional
    public int applyRecredits(Collection<Recredit> recredits) {
        int changed = 0;
        for (Recredit r : recredits) {
            if (apply(r)) changed++;
        }
        return changed;
    }

    /** Writes one {@link Recredit}: the month rows, the ledger and the balance. True when the credited total changed. */
    private boolean apply(Recredit rc) {
        LeaveBalance b = rc.balance();
        LeaveType type = b.getLeaveType();
        int year = rc.year();
        BigDecimal before = b.getTotalDays();
        List<LeaveAccrualCredit> touched = new ArrayList<>();
        if (rc.migratedReset()) {
            BigDecimal newCredited = ZERO;
            for (MonthShare m : rc.months()) {
                newCredited = newCredited.add(m.after());
                m.row().setDays(m.after());
                m.row().setSource(LeaveAccrualCredit.SOURCE_ACCRUAL);
                touched.add(m.row());
            }
            creditRepository.saveAll(touched);
            b.setTotalDays(newCredited);
            ledger.record(b.getEmployeeUserId(), type, year, LeaveBalanceService.yearStart(year), LeaveLedgerEntry.ACCRUAL,
                    LeaveLedgerEntry.CURRENT, newCredited.subtract(before), "ACCRUAL_CREDIT", null,
                    "Re-credited month by month under the leave plan", null);
        } else {
            for (MonthShare m : rc.months()) {
                ledger.record(b.getEmployeeUserId(), type, year, LeaveYear.monthStart(year, m.month()), LeaveLedgerEntry.ACCRUAL,
                        LeaveLedgerEntry.CURRENT, m.after().subtract(m.before()), "ACCRUAL_CREDIT", m.row().getId(),
                        "Re-credited for " + monthLabel(year, m.month()) + " (plan or dates changed)", null);
                m.row().setDays(m.after());
                touched.add(m.row());
            }
            creditRepository.saveAll(touched);
            b.setTotalDays(b.getTotalDays().add(rc.delta()));
        }
        if (b.getTotalDays().compareTo(before) != 0) {
            leaveBalanceRepository.save(b);
            return true;
        }
        return false;
    }

    // ── Batch ───────────────────────────────────────────────────────────────────────────────────

    /** Nightly, so a missed run catches up the next night. In a leave year's first month it also finishes the previous year. */
    @Scheduled(cron = "${app.leave.accrual.cron:0 15 0 * * *}", zone = "${app.attendance.zone:Asia/Kolkata}")
    public void scheduledRun() {
        try {
            run(null);
        } catch (Exception e) {
            log.error("Leave crediting failed", e);
        }
    }

    /** What one run credited, for its history entry: the months, the leave types, the days and the employees. */
    static final class RunTally {
        java.time.YearMonth firstMonth, lastMonth;
        final Set<String> leaveTypes = new java.util.TreeSet<>();
        final Set<UUID> employees = new HashSet<>();
        BigDecimal days = ZERO;

        void credited(Posting posting, BigDecimal added) {
            if (added.signum() == 0) return;
            days = days.add(added);
            employees.add(posting.employeeUserId());
            leaveTypes.add(posting.type().getName());
            for (Due d : posting.dues()) {
                if (d.paused()) continue;
                for (int m : d.months()) {
                    java.time.YearMonth ym = LeaveYear.yearMonth(posting.year(), m);
                    if (firstMonth == null || ym.isBefore(firstMonth)) firstMonth = ym;
                    if (lastMonth == null || ym.isAfter(lastMonth)) lastMonth = ym;
                }
            }
        }

        String period() {
            return firstMonth == null ? "Nothing was due" : rangeLabel(firstMonth, lastMonth);
        }
    }

    /** Credits everything due for every active, eligible employee. {@code actorId} null = scheduler. */
    public AccrualRunResult run(UUID actorId) {
        LocalDate today = today();
        int year = LeaveBalanceService.leaveYearOf(today);
        Set<UUID> failed = new LinkedHashSet<>();
        RunTally tally = new RunTally();
        AccrualRunResult result = runYear(year, today, failed, tally);
        if (LeaveYear.monthIndex(today) == 1) {
            AccrualRunResult previous = runYear(year - 1, today, failed, tally);
            result = new AccrualRunResult(year, result.employeesChecked() + previous.employeesChecked(),
                    result.creditsAdded() + previous.creditsAdded(), result.failures() + previous.failures(), List.of(),
                    result.creditsPaused() + previous.creditsPaused());
        }
        // YE-07: every run leaves one audit entry (its "last run" status, and the run's line in the Audit History of
        // whoever ran it by hand) and alerts Super Admins on failures.
        List<String> failedCodes = jobMonitor.recordRun(LeaveJobMonitor.ACCRUAL, "Leave crediting", actorId,
                runDetails(actorId == null, result, tally), failed);
        return new AccrualRunResult(result.year(), result.employeesChecked(), result.creditsAdded(), result.failures(), failedCodes,
                result.creditsPaused());
    }

    /**
     * The run's history entry, in reading order: how it ran (manual or the nightly job), how it ended, the months and
     * leave types credited, and the counts. The last five keys are what the "last run" line under Run crediting now reads.
     */
    static Map<String, Object> runDetails(boolean scheduled, AccrualRunResult result, RunTally tally) {
        Map<String, Object> d = new java.util.LinkedHashMap<>();
        d.put("runType", scheduled ? "Nightly job" : "Manual");
        d.put("status", result.failures() == 0 ? "Completed"
                : result.creditsAdded() > 0 ? "Completed with failures" : "Failed");
        d.put("period", tally.period());
        d.put("leaveTypes", tally.leaveTypes.isEmpty() ? "None" : String.join(", ", tally.leaveTypes));
        d.put("employeesCredited", tally.employees.size());
        d.put("daysCredited", tally.days.stripTrailingZeros().toPlainString());
        d.put("year", result.year());
        d.put("employeesChecked", result.employeesChecked());
        d.put("creditsAdded", result.creditsAdded());
        d.put("creditsPaused", result.creditsPaused());
        d.put("failures", result.failures());
        return d;
    }

    /** Every (employee, type) of {@code year} with something due by {@code asOf}; nothing is written. */
    private List<Posting> plans(int year, LocalDate asOf) {
        List<LeaveEmployeeProfile> employees = employeeRepository.findLeaveProfiles().stream()
                .filter(LeaveEmployeeProfile::employed).toList();
        LeavePlanCatalog catalog = planRuleService.catalogForAll();
        List<Posting> out = new ArrayList<>();
        for (LeaveType type : leaveTypeRepository.findByActiveTrueOrderByNameAsc()) {
            if (!type.isAnnualBalance()) continue;
            Map<UUID, Set<Integer>> posted = new HashMap<>();
            for (Object[] row : creditRepository.findCreditedMonths(type.getId(), year)) {
                posted.computeIfAbsent((UUID) row[0], k -> new HashSet<>()).add((Integer) row[1]);
            }
            for (LeaveEmployeeProfile p : employees) {
                Posting posting = plan(catalog, p, type, year, posted.getOrDefault(p.userId(), Set.of()), asOf);
                if (posting != null) out.add(posting);
            }
        }
        return out;
    }

    private AccrualRunResult runYear(int year, LocalDate today, Set<UUID> failed, RunTally tally) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        int checked = 0, added = 0, paused = 0, failures = 0;
        for (Posting posting : plans(year, today)) {
            checked++;
            try {
                BigDecimal[] r = tx.execute(s -> post(posting));
                if (r != null && r[0].signum() != 0) added++;
                if (r != null) paused += r[1].intValue();
                if (r != null) tally.credited(posting, r[0]);
            } catch (Exception e) {
                failures++;
                failed.add(posting.employeeUserId());
                log.warn("Leave crediting failed for employee {} type {} year {}: {}", posting.employeeUserId(),
                        posting.type().getCode(), year, e.getMessage());
            }
        }
        return new AccrualRunResult(year, checked, added, failures, List.of(), paused);
    }

    /**
     * LV-03 dry run: what crediting up to {@code asOf} (default today) would post, without writing anything. One line per
     * employee, leave type and leave year, with every credit due in the period added up (paused credits listed in the
     * reason). It covers each leave year from the current one to that of {@code asOf}, and in a leave year's first month
     * what is still due for the previous one (as a run then does).
     */
    @Transactional(readOnly = true)
    public AccrualPreview preview(LocalDate asOf) {
        LocalDate on = asOf != null ? asOf : today();
        int year = LeaveBalanceService.leaveYearOf(on);
        java.util.TreeSet<Integer> years = new java.util.TreeSet<>(List.of(year));
        if (LeaveYear.monthIndex(on) == 1) years.add(year - 1);
        for (int y = LeaveBalanceService.leaveYearOf(today()); y < year; y++) years.add(y);
        List<Posting> postings = new ArrayList<>();
        for (int y : years) postings.addAll(plans(y, on));
        Set<UUID> ids = new HashSet<>();
        postings.forEach(p -> ids.add(p.employeeUserId()));
        Map<UUID, String> names = new HashMap<>(), codes = new HashMap<>();
        if (!ids.isEmpty()) {
            employeeRepository.findNamesByUserIds(ids).forEach(r -> names.put((UUID) r[0], (String) r[1]));
            employeeRepository.findCodesByUserIds(ids).forEach(r -> codes.put((UUID) r[0], (String) r[1]));
        }
        List<AccrualPreviewLine> lines = new ArrayList<>();
        BigDecimal credited = ZERO;
        int pausedCount = 0;
        java.time.YearMonth firstMonth = null;
        for (Posting p : postings) {
            if (p.dues().isEmpty()) continue;
            AccrualPreviewLine line = previewLine(p, names.get(p.employeeUserId()), codes.get(p.employeeUserId()));
            lines.add(line);
            credited = credited.add(line.days());
            pausedCount += (int) p.dues().stream().filter(Due::paused).count();
            java.time.YearMonth first = LeaveYear.yearMonth(p.year(), line.months().get(0));
            if (firstMonth == null || first.isBefore(firstMonth)) firstMonth = first;
        }
        lines.sort(java.util.Comparator.comparing((AccrualPreviewLine l) -> l.employeeName() == null ? "" : l.employeeName())
                .thenComparing(AccrualPreviewLine::leaveTypeName).thenComparing(AccrualPreviewLine::year));
        java.time.YearMonth lastMonth = java.time.YearMonth.from(on);
        String period = firstMonth == null ? null : rangeLabel(firstMonth, firstMonth.isAfter(lastMonth) ? firstMonth : lastMonth);
        return new AccrualPreview(on, (int) lines.stream().map(AccrualPreviewLine::employeeUserId).distinct().count(),
                credited, pausedCount, lines, period);
    }

    /** One employee's credits of one type and leave year in the period, added up (paused months not counted). */
    static AccrualPreviewLine previewLine(Posting p, String employeeName, String employeeCode) {
        List<Integer> months = new ArrayList<>();
        BigDecimal days = ZERO;
        List<String> pauses = new ArrayList<>();
        LocalDate firstDate = null, lastDate = null;
        int creditedDues = 0, pausedDues = 0;
        for (Due d : p.dues()) {
            months.addAll(d.months());
            LocalDate date = d.credit().creditDate();
            if (firstDate == null || date.isBefore(firstDate)) firstDate = date;
            if (lastDate == null || date.isAfter(lastDate)) lastDate = date;
            if (d.paused()) {
                pausedDues++;
                pauses.add(periodLabel(p.year(), d.months()) + ": " + d.pauseReason());
            } else {
                creditedDues++;
                days = days.add(d.days());
            }
        }
        months.sort(Integer::compare);
        String status = pausedDues == 0 ? AccrualPreviewLine.CREDIT
                : creditedDues == 0 ? AccrualPreviewLine.PAUSED : AccrualPreviewLine.PARTLY_PAUSED;
        String reason = pauses.isEmpty() ? null
                : pauses.size() == 1 && creditedDues == 0 ? p.dues().get(0).pauseReason() : String.join("; ", pauses);
        Due last = p.dues().get(p.dues().size() - 1);
        return new AccrualPreviewLine(p.employeeUserId(), employeeName, employeeCode, p.type().getId(), p.type().getName(),
                p.year(), months, days, lastDate, last.credit().rule().freq(), status, reason,
                rangeLabel(LeaveYear.yearMonth(p.year(), months.get(0)), LeaveYear.yearMonth(p.year(), months.get(months.size() - 1))),
                firstDate);
    }

    /** "Jan – Mar 2027", "Jan – Jan 2027" or, across calendar years, "Dec 2026 – Feb 2027". */
    static String rangeLabel(java.time.YearMonth from, java.time.YearMonth to) {
        java.time.format.DateTimeFormatter month = java.time.format.DateTimeFormatter.ofPattern("MMM", java.util.Locale.ENGLISH);
        java.time.format.DateTimeFormatter monthYear = java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.ENGLISH);
        return from.getYear() == to.getYear()
                ? from.format(month) + " – " + to.format(monthYear)
                : from.format(monthYear) + " – " + to.format(monthYear);
    }

    static List<Integer> sortedMonths(Set<Integer> months) {
        List<Integer> out = new ArrayList<>(months);
        out.sort(Integer::compare);
        return out;
    }

    /** "Nov 2026": month {@code month} (1 = first) of leave year {@code year}. */
    static String monthLabel(int year, int month) {
        return LeaveYear.yearMonth(year, month).format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.ENGLISH));
    }

    /** "Apr 2026" or "Jan 2027 – Mar 2027": the calendar months of a credit's leave-year months. */
    static String periodLabel(int year, List<Integer> months) {
        if (months.isEmpty()) return "";
        String first = monthLabel(year, months.get(0));
        return months.size() == 1 ? first : first + " – " + monthLabel(year, months.get(months.size() - 1));
    }
}
