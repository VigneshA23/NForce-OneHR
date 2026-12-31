package com.nforce.onehr.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveSettings;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.LeaveYearChange;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveSettingsRepository;
import com.nforce.onehr.repository.LeaveYearChangeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static java.math.BigDecimal.ZERO;

/**
 * Changing the leave-year start month after balances exist. One leave year — the current one, or the next when it is
 * too late to reshape the current — is stretched or shrunk to end the day before the new start month in the following
 * calendar year; from then on leave years start in the new month. Leave years keep their numbers (their start year).
 *
 * <p>The reshaped year's start never moves and its new end is on or after today, so only dates from the day after the
 * earlier of its old and new ends change leave year — never a past date. What moves with them:
 * <ul>
 *   <li><b>Approved leave</b> of a regular paid type dated there: the days its balances had deducted move from the old
 *       leave year's balance to the new one's (ledger {@code YEAR_CHANGE}), so a later cancellation gives them back to
 *       the right year. Out of a year carried-forward first; into a year as current-year days, never refused — beyond
 *       the year's credits it is advance leave, beyond its credits still to come a leave debt settled in payroll.</li>
 *   <li><b>Credits</b>: a stretched year keeps crediting the monthly share for its extra months (the nightly run posts them
 *       when due); a shrunk year's credits for the months it loses are taken back ({@link LeaveAccrualService#applyRecredits}).</li>
 * </ul>
 * Pending requests are re-checked at approval. Everyone active is told. A change can be undone (the same steps back)
 * until the first moved date arrives, and only one change may wait at a time. Previews and the conversion work out the
 * new years with {@link LeaveYear#using}; the rest of the application sees them once the change commits.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeaveYearChangeService {

    static final String AUDIT_APPLIED = "LEAVE_YEAR_CHANGED";
    static final String AUDIT_UNDONE = "LEAVE_YEAR_CHANGE_UNDONE";
    static final String NOTIFICATION_TYPE = "LEAVE_YEAR_CHANGED";
    private static final List<String> APPROVED = List.of("APPROVED");
    private static final List<String> PENDING = List.of("PENDING");
    private static final List<String> ACTIVE = List.of("PENDING", "APPROVED");
    private static final LocalDate FAR_FUTURE = LocalDate.of(9999, 12, 31);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final LeaveYearSettingsService settingsService;
    private final LeaveSettingsRepository settingsRepository;
    private final LeaveYearChangeRepository changeRepository;
    private final LeaveRequestRepository requestRepository;
    private final LeaveBalanceRepository balanceRepository;
    private final LeaveBalanceService balanceService;
    private final LeaveAccrualService accrualService;
    private final LeavePlanRuleService planRuleService;
    private final OptionalHolidayService optionalHolidayService;
    private final EmployeeRepository employeeRepository;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    // ── Views ───────────────────────────────────────────────────────────────────────────────────

    /**
     * One way to reach the new start month: leave year {@code reshapedYear} ({@code reshapedStart} – {@code oldEnd},
     * {@code monthsBefore} months) then ends on {@code newEnd} ({@code monthsAfter} months), and leave years start in the
     * new month from {@code firstNewYearStart}. {@code currentYear}: the reshaped year is the one running today.
     */
    public record Option(LocalDate firstNewYearStart, String firstNewYearLabel, LocalDate firstNewYearEnd, int reshapedYear,
                         String reshapedLabelBefore, String reshapedLabelAfter, LocalDate reshapedStart, LocalDate oldEnd,
                         LocalDate newEnd, int monthsBefore, int monthsAfter, boolean currentYear) {}

    /**
     * The ways to make leave years start in {@code startMonth}. {@code direct}: no balance or change exists yet, so the
     * month is simply saved (YE-06). {@code blockedReason}: why no change can be made now (then no options).
     */
    public record Options(int startMonth, String startMonthName, int currentStartMonth, boolean direct, String blockedReason,
                          List<Option> options) {}

    /** Days of a request in one leave year. */
    public record YearDays(int year, String label, BigDecimal days) {}

    /** A request whose days fall in other leave years after the change: per year before and after. */
    public record MovedLeave(UUID requestId, UUID employeeUserId, String employeeName, String employeeCode, String leaveTypeName,
                             LocalDate startDate, LocalDate endDate, List<YearDays> before, List<YearDays> after) {}

    /**
     * One employee's leave type in the reshaped year: the year's entitlement before and after, and what is credited now
     * and after the change (credits for months a shrunk year loses are taken back; a stretched year's extra months are
     * credited when they arrive).
     */
    public record CreditChange(UUID employeeUserId, String employeeName, String employeeCode, String leaveTypeName,
                               BigDecimal entitlementBefore, BigDecimal entitlementAfter, BigDecimal creditedNow,
                               BigDecimal creditedAfter) {}

    /** Per leave type: employees whose reshaped-year entitlement changes, the days it gains or loses, and credits taken back. */
    public record TypeSummary(String leaveTypeName, int employees, BigDecimal entitlementChange, BigDecimal creditsTakenBack) {}

    /**
     * A balance that would be in leave debt after the change: below zero ({@code after}) by more than its credits still to
     * come ({@code upcoming}) — {@code debt} days a payroll run will review (loss of pay or waived), as for any V365 debt.
     */
    public record LeaveDebt(UUID employeeUserId, String employeeName, String employeeCode, String leaveTypeName, String yearLabel,
                            BigDecimal before, BigDecimal after, BigDecimal upcoming, BigDecimal debt) {}

    /** An employee with more optional holidays in one leave year after the change than their location allows (warning only). */
    public record OptionalHolidayWarning(UUID employeeUserId, String employeeName, String employeeCode, String yearLabel,
                                         int picks, int allowance) {}

    /** What applying {@code option} would do; nothing is written. */
    public record Preview(int startMonth, String startMonthName, Option option, List<MovedLeave> approvedMoves,
                          List<MovedLeave> pendingMoves, List<TypeSummary> credits, List<CreditChange> creditChanges,
                          List<LeaveDebt> leaveDebts, List<OptionalHolidayWarning> optionalHolidays, int employeesNotified) {}

    /** A change in the history, newest first; {@code canUndo} while none of its moved dates has arrived. */
    public record ChangeView(UUID id, int fromYear, int startMonth, String startMonthName, int previousStartMonth,
                             String previousStartMonthName, int reshapedYear, LocalDate oldEnd, LocalDate newEnd, String status,
                             String reason, String createdByName, LocalDateTime createdAt, LocalDateTime undoneAt,
                             boolean canUndo, Map<String, Object> summary) {}

    // ── Options ─────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Options options(int startMonth) {
        requireMonth(startMonth);
        return options(settingsService.loadCalendar(), balanceService.today(), startMonth, settingsService.lockReason() == null);
    }

    static void requireMonth(int month) {
        if (month < 1 || month > 12) throw new IllegalArgumentException("Choose a month from January to December.");
    }

    /** The options for {@code startMonth} under {@code cal} on {@code today}. */
    Options options(LeaveYearCalendar cal, LocalDate today, int startMonth, boolean direct) {
        String name = LeaveYearSettingsService.monthName(startMonth);
        int currentMonth = cal.latestMonth();
        if (startMonth == currentMonth) {
            return new Options(startMonth, name, currentMonth, false, "Leave years already start in " + name + ".", List.of());
        }
        if (direct) return new Options(startMonth, name, currentMonth, true, null, List.of());
        LeaveYearChange waiting = waiting(cal, today);
        if (waiting != null) {
            return new Options(startMonth, name, currentMonth, false, "A change to " + LeaveYearSettingsService.monthName(waiting.getStartMonth())
                    + " is waiting: " + cal.label(waiting.getFromYear()) + " starts on " + DATE.format(cal.start(waiting.getFromYear()))
                    + ". Undo it first to choose another start month.", List.of());
        }
        int current = cal.of(today);
        List<Option> out = new ArrayList<>();
        for (int reshaped = current; reshaped <= current + 1; reshaped++) {
            LeaveYearCalendar target;
            try {
                target = cal.with(reshaped + 1, startMonth);
            } catch (IllegalArgumentException e) {
                continue; // a change from that year already exists
            }
            if (target.end(reshaped).isBefore(today)) continue; // too late: that year would have ended already
            out.add(option(cal, target, reshaped, reshaped == current));
        }
        return new Options(startMonth, name, currentMonth, false, out.isEmpty() ? "No leave year can be reshaped now." : null, out);
    }

    static Option option(LeaveYearCalendar cal, LeaveYearCalendar target, int reshaped, boolean currentYear) {
        return new Option(target.start(reshaped + 1), target.label(reshaped + 1), target.end(reshaped + 1), reshaped,
                cal.label(reshaped), target.label(reshaped), cal.start(reshaped), cal.end(reshaped), target.end(reshaped),
                cal.monthsIn(reshaped), target.monthsIn(reshaped), currentYear);
    }

    /** The applied change whose first new leave year hasn't started yet, if any. */
    private LeaveYearChange waiting(LeaveYearCalendar cal, LocalDate today) {
        List<LeaveYearChange> applied = changeRepository.findByStatusOrderByFromYearAsc(LeaveYearChange.APPLIED);
        if (applied.isEmpty()) return null;
        LeaveYearChange latest = applied.get(applied.size() - 1);
        return today.isBefore(cal.start(latest.getFromYear())) ? latest : null;
    }

    private Option requireOption(LeaveYearCalendar cal, LocalDate today, int startMonth, LocalDate firstNewYearStart) {
        Options options = options(cal, today, startMonth, false);
        if (options.blockedReason() != null) throw new IllegalStateException(options.blockedReason());
        return options.options().stream().filter(o -> o.firstNewYearStart().equals(firstNewYearStart)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Leave years can't start in " + options.startMonthName() + " from "
                        + (firstNewYearStart == null ? "that date" : DATE.format(firstNewYearStart)) + "; choose one of the dates offered."));
    }

    // ── Preview ─────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Preview preview(int startMonth, LocalDate firstNewYearStart) {
        requireMonth(startMonth);
        LeaveYearCalendar cal = settingsService.loadCalendar();
        LocalDate today = balanceService.today();
        Option option = requireOption(cal, today, startMonth, firstNewYearStart);
        LeaveYearCalendar target = cal.with(option.reshapedYear() + 1, startMonth);
        Conversion c = conversion(cal, target, option.reshapedYear(), false);
        return preview(c, startMonth, option);
    }

    /** What a change (or an undo) does, worked out before anything is written. */
    record Conversion(LeaveYearCalendar from, LeaveYearCalendar to, int reshapedYear, LocalDate firstAffected,
                      List<Move> approved, List<Move> pending, List<LeaveAccrualService.EntitlementChange> entitlements,
                      List<LeaveAccrualService.Recredit> recredits) {
        /** Whether credits already given have to be re-worked: the reshaped year gets shorter, or an undo restores months. */
        boolean recredit() {
            return !recredits.isEmpty();
        }
    }

    /** One request: its days per leave year before and after (only requests where they differ). */
    record Move(LeaveRequest request, Map<Integer, BigDecimal> before, Map<Integer, BigDecimal> after) {
        /** after − before per leave year, zeros left out. */
        Map<Integer, BigDecimal> deltas() {
            Map<Integer, BigDecimal> out = new TreeMap<>();
            Set<Integer> years = new TreeSet<>(before.keySet());
            years.addAll(after.keySet());
            for (int y : years) {
                BigDecimal d = after.getOrDefault(y, ZERO).subtract(before.getOrDefault(y, ZERO));
                if (d.signum() != 0) out.put(y, d);
            }
            return out;
        }
    }

    /**
     * The conversion from {@code from} to {@code to} (leave year {@code reshapedYear} stretched or shrunk). Credits are
     * re-worked when the year gets shorter, or on an undo (which may give back months a shrink had taken).
     */
    Conversion conversion(LeaveYearCalendar from, LeaveYearCalendar to, int reshapedYear, boolean undo) {
        LocalDate fromEnd = from.end(reshapedYear), toEnd = to.end(reshapedYear);
        LocalDate firstAffected = (fromEnd.isBefore(toEnd) ? fromEnd : toEnd).plusDays(1);
        List<Move> approved = moves(requestRepository.findAllInRange(APPROVED, firstAffected, FAR_FUTURE), from, to);
        List<Move> pending = moves(requestRepository.findAllInRange(PENDING, firstAffected, FAR_FUTURE), from, to);
        List<LeaveAccrualService.EntitlementChange> entitlements = accrualService.entitlementChanges(reshapedYear, from, to);
        List<LeaveAccrualService.Recredit> recredits = undo || toEnd.isBefore(fromEnd)
                ? affectedMonths(LeaveYear.using(to, () -> accrualService.recredits(planRuleService.catalogForAll(), null,
                        to.start(reshapedYear), false)), reshapedYear, Math.min(from.monthsIn(reshapedYear), to.monthsIn(reshapedYear)))
                : List.of();
        return new Conversion(from, to, reshapedYear, firstAffected, approved, pending, entitlements, recredits);
    }

    /**
     * Only what the change itself re-works: months of the reshaped year from the shorter year's last month on (the months a
     * shrink removes, the one a part-year credit's rounding lands on, the months an undo gives back). Any other difference
     * between credits and plans is left alone — a leave-year change is not a plan reconcile.
     */
    static List<LeaveAccrualService.Recredit> affectedMonths(List<LeaveAccrualService.Recredit> all, int year, int fromMonth) {
        List<LeaveAccrualService.Recredit> out = new ArrayList<>();
        for (LeaveAccrualService.Recredit r : all) {
            if (r.year() != year || r.migratedReset()) continue;
            List<LeaveAccrualService.MonthShare> months = r.months().stream().filter(m -> m.month() >= fromMonth).toList();
            if (months.isEmpty()) continue;
            BigDecimal delta = months.stream().map(m -> m.after().subtract(m.before())).reduce(ZERO, BigDecimal::add);
            out.add(new LeaveAccrualService.Recredit(r.balance(), r.year(), false, months, delta));
        }
        return out;
    }

    /** The requests of regular paid types (with a limit in the plan) whose days fall in other leave years under {@code to}. */
    private List<Move> moves(List<LeaveRequest> requests, LeaveYearCalendar from, LeaveYearCalendar to) {
        List<Move> out = new ArrayList<>();
        for (LeaveRequest r : requests) {
            LeaveType type = r.getLeaveType();
            if (type == null || !type.isAnnualBalance()) continue;
            if (balanceService.unlimitedOn(r.getEmployeeUserId(), type, r.getStartDate())) continue; // nothing was deducted
            LeaveDayCounts counts = LeaveDayCounts.parse(r.getDayCounts());
            Map<Integer, BigDecimal> before = LeaveYear.using(from, () -> split(r, counts));
            Map<Integer, BigDecimal> after = LeaveYear.using(to, () -> split(r, counts));
            Move m = new Move(r, before, after);
            if (!m.deltas().isEmpty()) out.add(m);
        }
        return out;
    }

    private static Map<Integer, BigDecimal> split(LeaveRequest r, LeaveDayCounts counts) {
        return new TreeMap<>(LeaveBalanceService.daysByYear(r.getStartDate(), r.getEndDate(), r.getTotalDays(), counts));
    }

    private Preview preview(Conversion c, int startMonth, Option option) {
        Set<UUID> ids = new HashSet<>();
        c.approved().forEach(m -> ids.add(m.request().getEmployeeUserId()));
        c.pending().forEach(m -> ids.add(m.request().getEmployeeUserId()));
        c.entitlements().forEach(e -> ids.add(e.employeeUserId()));
        c.recredits().forEach(r -> ids.add(r.balance().getEmployeeUserId()));
        Names names = names(ids);

        List<MovedLeave> approved = c.approved().stream().map(m -> movedLeave(m, c, names)).toList();
        List<MovedLeave> pending = c.pending().stream().map(m -> movedLeave(m, c, names)).toList();

        // Credits of the reshaped year, per employee and type: entitlement before/after, credited now/after.
        Map<String, BigDecimal> recreditDelta = new HashMap<>();
        Map<String, LeaveBalance> recreditBalance = new HashMap<>();
        for (LeaveAccrualService.Recredit r : c.recredits()) {
            String key = key(r.balance().getEmployeeUserId(), r.balance().getLeaveType().getId(), r.year());
            recreditDelta.merge(key, r.delta(), BigDecimal::add);
            recreditBalance.put(key, r.balance());
        }
        Map<String, BigDecimal> credited = new HashMap<>();
        Set<UUID> entitled = new HashSet<>();
        c.entitlements().forEach(e -> entitled.add(e.employeeUserId()));
        if (!entitled.isEmpty()) {
            for (LeaveBalance b : balanceRepository.findByEmployeeUserIdInAndYearGreaterThanEqual(entitled, c.reshapedYear())) {
                if (b.getYear() == c.reshapedYear()) credited.put(key(b.getEmployeeUserId(), b.getLeaveType().getId(), b.getYear()), b.getTotalDays());
            }
        }
        List<CreditChange> creditChanges = new ArrayList<>();
        Map<String, TypeSummary> byType = new LinkedHashMap<>();
        for (LeaveAccrualService.EntitlementChange e : c.entitlements()) {
            String key = key(e.employeeUserId(), e.type().getId(), c.reshapedYear());
            BigDecimal now = credited.getOrDefault(key, ZERO);
            BigDecimal taken = recreditDelta.getOrDefault(key, ZERO);
            creditChanges.add(new CreditChange(e.employeeUserId(), names.name(e.employeeUserId()), names.code(e.employeeUserId()),
                    e.type().getName(), e.before(), e.after(), now, now.add(taken)));
            byType.merge(e.type().getName(), new TypeSummary(e.type().getName(), 1, e.after().subtract(e.before()), taken.min(ZERO).negate()),
                    (a, b) -> new TypeSummary(a.leaveTypeName(), a.employees() + 1, a.entitlementChange().add(b.entitlementChange()),
                            a.creditsTakenBack().add(b.creditsTakenBack())));
        }
        creditChanges.sort(Comparator.comparing((CreditChange x) -> Objects.toString(x.employeeName(), "")).thenComparing(CreditChange::leaveTypeName));

        // Balances in leave debt afterwards: the reshaped year's credits re-worked and the days that move in or out leave
        // them below zero by more than the credits still to come under the new leave years.
        Map<String, BigDecimal> change = new HashMap<>(recreditDelta);
        Map<String, LeaveBalance> touched = new HashMap<>(recreditBalance);
        Map<String, LeaveType> types = new HashMap<>();
        for (Move m : c.approved()) {
            LeaveRequest r = m.request();
            m.deltas().forEach((y, d) -> {
                String key = key(r.getEmployeeUserId(), r.getLeaveType().getId(), y);
                change.merge(key, d.negate(), BigDecimal::add);
                types.put(key, r.getLeaveType());
            });
        }
        List<LeaveDebt> leaveDebts = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> e : change.entrySet()) {
            if (e.getValue().signum() >= 0) continue;
            String[] k = e.getKey().split("\\|");
            UUID employee = UUID.fromString(k[0]);
            UUID typeId = UUID.fromString(k[1]);
            int year = Integer.parseInt(k[2]);
            LeaveBalance b = touched.getOrDefault(e.getKey(),
                    balanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(employee, typeId, year).orElse(null));
            BigDecimal before = b == null ? ZERO
                    : b.getTotalDays().subtract(b.getUsedDays()).add(LeaveBalanceService.carriedForwardAvailable(b));
            BigDecimal after = before.add(e.getValue());
            if (after.signum() >= 0) continue;
            LeaveType type = b != null ? b.getLeaveType() : types.get(e.getKey());
            if (type == null) continue;
            LeaveAccrualService.Projection projection = LeaveYear.using(c.to(), () -> accrualService.project(employee, type, year));
            BigDecimal upcoming = projection == null ? ZERO : projection.upcomingDays();
            BigDecimal debt = after.add(upcoming).negate();
            if (debt.signum() <= 0) continue; // credits still to come cover it (advance leave, as today)
            leaveDebts.add(new LeaveDebt(employee, names.name(employee), names.code(employee), type.getName(),
                    c.to().label(year), before, after, upcoming, debt));
        }
        leaveDebts.sort(Comparator.comparing((LeaveDebt x) -> Objects.toString(x.employeeName(), "")));

        return new Preview(startMonth, LeaveYearSettingsService.monthName(startMonth), option, approved, pending,
                new ArrayList<>(byType.values()), creditChanges, leaveDebts, optionalHolidayWarnings(c, names),
                employeeRepository.findActiveNoticeRecipients().size());
    }

    private MovedLeave movedLeave(Move m, Conversion c, Names names) {
        LeaveRequest r = m.request();
        return new MovedLeave(r.getId(), r.getEmployeeUserId(), names.name(r.getEmployeeUserId()), names.code(r.getEmployeeUserId()),
                r.getLeaveType().getName(), r.getStartDate(), r.getEndDate(), yearDays(m.before(), c.from()), yearDays(m.after(), c.to()));
    }

    private static List<YearDays> yearDays(Map<Integer, BigDecimal> byYear, LeaveYearCalendar cal) {
        return byYear.entrySet().stream().map(e -> new YearDays(e.getKey(), cal.label(e.getKey()), e.getValue())).toList();
    }

    /** Employees whose optional holidays (pending or approved) would be more than their allowance in a leave year after the change. */
    private List<OptionalHolidayWarning> optionalHolidayWarnings(Conversion c, Names known) {
        Map<UUID, Set<Integer>> yearsByEmployee = new LinkedHashMap<>();
        for (LeaveRequest r : requestRepository.findAllInRange(ACTIVE, c.firstAffected(), FAR_FUTURE)) {
            if (r.getLeaveType() == null || !r.getLeaveType().isOptionalHoliday()) continue;
            int before = c.from().of(r.getStartDate()), after = c.to().of(r.getStartDate());
            if (before != after) yearsByEmployee.computeIfAbsent(r.getEmployeeUserId(), k -> new TreeSet<>()).add(after);
        }
        if (yearsByEmployee.isEmpty()) return List.of();
        Names names = known.with(names(yearsByEmployee.keySet()));
        List<OptionalHolidayWarning> out = new ArrayList<>();
        yearsByEmployee.forEach((employee, years) -> {
            int allowance = optionalHolidayService.allowancePerYear(employee);
            for (int y : years) {
                long picks = requestRepository.findActiveInRange(employee, ACTIVE, c.to().start(y), c.to().end(y)).stream()
                        .filter(r -> r.getLeaveType() != null && r.getLeaveType().isOptionalHoliday())
                        .filter(r -> c.to().of(r.getStartDate()) == y).count();
                if (picks > allowance) {
                    out.add(new OptionalHolidayWarning(employee, names.name(employee), names.code(employee), c.to().label(y), (int) picks, allowance));
                }
            }
        });
        return out;
    }

    // ── Apply / undo ────────────────────────────────────────────────────────────────────────────

    /**
     * Makes leave years start in {@code startMonth} from {@code firstNewYearStart} (one of {@link #options}' dates):
     * moves approved leave, re-works credits, records the change, tells everyone and audits it, all in one transaction.
     */
    @Transactional
    public ChangeView apply(int startMonth, LocalDate firstNewYearStart, String reason, UUID actorId) {
        requireMonth(startMonth);
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Give a reason for changing the leave year.");
        lockSettings();
        LeaveYearCalendar cal = settingsService.loadCalendar();
        LocalDate today = balanceService.today();
        if (settingsService.lockReason() == null) {
            throw new IllegalStateException("No leave balances exist yet, so save the start month directly instead.");
        }
        Option option = requireOption(cal, today, startMonth, firstNewYearStart);
        int reshaped = option.reshapedYear();
        LeaveYearCalendar target = cal.with(reshaped + 1, startMonth);
        Conversion c = conversion(cal, target, reshaped, false);
        UUID id = UUID.randomUUID();

        int movedRequests = applyMoves(c, id, actorId);
        int creditRows = c.recredit() ? LeaveYear.using(target, () -> accrualService.applyRecredits(c.recredits())) : 0;

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("reshapedLabelBefore", option.reshapedLabelBefore());
        summary.put("reshapedLabelAfter", option.reshapedLabelAfter());
        summary.put("reshapedStart", option.reshapedStart().toString());
        summary.put("monthsBefore", option.monthsBefore());
        summary.put("monthsAfter", option.monthsAfter());
        summary.put("firstNewYearLabel", option.firstNewYearLabel());
        summary.put("firstNewYearStart", option.firstNewYearStart().toString());
        summary.put("approvedRequestsMoved", movedRequests);
        summary.put("pendingRequestsAffected", c.pending().size());
        summary.put("balancesRecredited", creditRows);
        summary.put("employeesWithCreditChange", (int) c.entitlements().stream().map(LeaveAccrualService.EntitlementChange::employeeUserId).distinct().count());
        LeaveYearChange change = LeaveYearChange.builder()
                .id(id).fromYear(reshaped + 1).startMonth(startMonth).previousStartMonth(cal.latestMonth()).reshapedYear(reshaped)
                .oldEnd(option.oldEnd()).newEnd(option.newEnd()).status(LeaveYearChange.APPLIED).reason(reason.trim())
                .createdBy(actorId).createdAt(LocalDateTime.now()).build();
        int notified = notifyApplied(c, option, startMonth);
        summary.put("employeesNotified", notified);
        change.setSummary(json(summary));
        changeRepository.save(change);

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("leaveYearStartMonth", cal.latestMonth());
        before.put("reshapedYear", reshaped);
        before.put("reshapedYearEnd", option.oldEnd().toString());
        Map<String, Object> after = new LinkedHashMap<>(summary);
        after.put("leaveYearStartMonth", startMonth);
        after.put("reshapedYearEnd", option.newEnd().toString());
        after.put("reason", reason.trim());
        auditService.log(actorId, AUDIT_APPLIED, null, json(before), json(after));

        switchAfterCommit(target);
        return view(change, target, today, List.of(change));
    }

    /** Undoes the latest change while none of its moved dates has arrived: the same steps back. */
    @Transactional
    public ChangeView undo(UUID changeId, UUID actorId) {
        lockSettings();
        LeaveYearChange change = changeRepository.findById(changeId)
                .orElseThrow(() -> new IllegalArgumentException("Leave-year change not found"));
        if (!LeaveYearChange.APPLIED.equals(change.getStatus())) throw new IllegalStateException("This leave-year change was already undone.");
        List<LeaveYearChange> applied = changeRepository.findByStatusOrderByFromYearAsc(LeaveYearChange.APPLIED);
        if (!applied.get(applied.size() - 1).getId().equals(change.getId())) {
            throw new IllegalStateException("Only the latest leave-year change can be undone.");
        }
        LocalDate today = balanceService.today();
        LocalDate firstAffected = firstAffected(change);
        if (!today.isBefore(firstAffected)) {
            throw new IllegalStateException("Dates from " + DATE.format(firstAffected) + " already count in the new leave years, "
                    + "so this change can no longer be undone.");
        }
        LeaveYearCalendar cal = settingsService.loadCalendar();
        LeaveYearCalendar target = cal.without(change.getFromYear());
        int reshaped = change.getReshapedYear();
        Conversion c = conversion(cal, target, reshaped, true);
        int moved = applyMoves(c, change.getId(), actorId);
        int creditRows = c.recredit() ? LeaveYear.using(target, () -> accrualService.applyRecredits(c.recredits())) : 0;
        change.setStatus(LeaveYearChange.UNDONE);
        change.setUndoneBy(actorId);
        change.setUndoneAt(LocalDateTime.now());
        changeRepository.save(change);
        int notified = notifyUndone(c, change);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("changeId", change.getId().toString());
        details.put("leaveYearStartMonth", target.latestMonth());
        details.put("reshapedYear", reshaped);
        details.put("reshapedYearEnd", target.end(reshaped).toString());
        details.put("approvedRequestsMoved", moved);
        details.put("balancesRecredited", creditRows);
        details.put("employeesNotified", notified);
        auditService.log(actorId, AUDIT_UNDONE, null, json(Map.of("leaveYearStartMonth", change.getStartMonth(),
                "reshapedYearEnd", change.getNewEnd().toString())), json(details));
        switchAfterCommit(target);
        return view(change, target, today, applied);
    }

    private void lockSettings() {
        if (settingsRepository.lockById(LeaveYearSettingsService.ROW_ID).isEmpty()) {
            settingsRepository.saveAndFlush(LeaveSettings.builder().id(LeaveYearSettingsService.ROW_ID).leaveYearStartMonth(1)
                    .updatedAt(LocalDateTime.now()).build());
            settingsRepository.lockById(LeaveYearSettingsService.ROW_ID);
        }
    }

    /** The first date whose leave year the change moved: the day after the earlier of the reshaped year's two ends. */
    static LocalDate firstAffected(LeaveYearChange change) {
        return (change.getOldEnd().isBefore(change.getNewEnd()) ? change.getOldEnd() : change.getNewEnd()).plusDays(1);
    }

    /** Moves each request's days between leave years' balances: out of a year first, then into the other. Returns the requests moved. */
    private int applyMoves(Conversion c, UUID changeId, UUID actorId) {
        for (Move m : c.approved()) {
            LeaveRequest r = m.request();
            String dates = DATE.format(r.getStartDate()) + (r.getEndDate().equals(r.getStartDate()) ? "" : " – " + DATE.format(r.getEndDate()));
            String afterYears = String.join(" and ", m.after().keySet().stream().map(y -> c.to().label(y)).toList());
            Map<Integer, BigDecimal> deltas = m.deltas();
            deltas.forEach((y, d) -> {
                if (d.signum() < 0) {
                    balanceService.moveOut(r.getEmployeeUserId(), r.getLeaveType(), y, d.negate(), changeId,
                            "Leave " + dates + ": now counts in " + afterYears + " (leave year changed)", actorId);
                }
            });
            deltas.forEach((y, d) -> {
                if (d.signum() > 0) {
                    balanceService.moveIn(r.getEmployeeUserId(), r.getLeaveType(), y, d, changeId,
                            "Leave " + dates + ": counts in " + c.to().label(y) + " now (leave year changed)", actorId);
                }
            });
        }
        return c.approved().size();
    }

    private static void switchAfterCommit(LeaveYearCalendar target) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    LeaveYear.setCalendar(target);
                }
            });
        } else {
            LeaveYear.setCalendar(target);
        }
    }

    // ── Notifications ───────────────────────────────────────────────────────────────────────────

    /** "April–March" for leave years starting in April. */
    static String cycle(int startMonth) {
        return LeaveYearSettingsService.monthName(startMonth) + "–" + LeaveYearSettingsService.monthName(startMonth == 1 ? 12 : startMonth - 1);
    }

    private int notifyApplied(Conversion c, Option option, int startMonth) {
        String title = "The leave year now runs " + cycle(startMonth);
        String general = option.reshapedLabelBefore() + " now runs " + DATE.format(option.reshapedStart()) + " – "
                + DATE.format(option.newEnd()) + " (" + option.monthsAfter() + " months instead of " + option.monthsBefore()
                + "), and leave years run " + cycle(startMonth) + " from " + option.firstNewYearLabel() + " ("
                + DATE.format(option.firstNewYearStart()) + "). Credits for the months added or removed follow the monthly rate, "
                + "and your balances follow the new leave years automatically.";
        return notifyEveryone(c, title, general, "now counts in");
    }

    private int notifyUndone(Conversion c, LeaveYearChange change) {
        String title = "The leave-year change was undone";
        String general = "The change to " + cycle(change.getStartMonth()) + " leave years was undone: "
                + c.to().label(change.getReshapedYear()) + " runs " + DATE.format(c.to().start(change.getReshapedYear())) + " – "
                + DATE.format(c.to().end(change.getReshapedYear())) + " again, and leave years keep running "
                + cycle(c.to().latestMonth()) + ".";
        return notifyEveryone(c, title, general, "counts in");
    }

    /** One notification per active employee; those whose approved leave moved get its new leave year(s) appended. */
    private int notifyEveryone(Conversion c, String title, String general, String verb) {
        Map<UUID, List<String>> moved = new HashMap<>();
        for (Move m : c.approved()) {
            LeaveRequest r = m.request();
            String dates = DATE.format(r.getStartDate()) + (r.getEndDate().equals(r.getStartDate()) ? "" : " – " + DATE.format(r.getEndDate()));
            String years = String.join(" and ", m.after().keySet().stream().map(y -> c.to().label(y)).toList());
            moved.computeIfAbsent(r.getEmployeeUserId(), k -> new ArrayList<>())
                    .add("your approved " + r.getLeaveType().getName() + " on " + dates + " " + verb + " " + years);
        }
        int count = 0;
        for (Object[] row : employeeRepository.findActiveNoticeRecipients()) {
            UUID userId = (UUID) row[0];
            List<String> mine = moved.get(userId);
            String message = mine == null ? general : general + " Also, " + String.join("; ", mine) + ".";
            notificationService.send(userId, NOTIFICATION_TYPE, title, message, "/leave");
            count++;
        }
        return count;
    }

    // ── History ─────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ChangeView> history() {
        List<LeaveYearChange> all = changeRepository.findAllByOrderByCreatedAtDesc();
        List<LeaveYearChange> applied = changeRepository.findByStatusOrderByFromYearAsc(LeaveYearChange.APPLIED);
        LeaveYearCalendar cal = LeaveYear.calendar();
        LocalDate today = balanceService.today();
        Set<UUID> ids = new HashSet<>();
        all.forEach(c -> { if (c.getCreatedBy() != null) ids.add(c.getCreatedBy()); });
        Names names = names(ids);
        return all.stream().map(c -> view(c, cal, today, applied, names)).toList();
    }

    private ChangeView view(LeaveYearChange c, LeaveYearCalendar cal, LocalDate today, List<LeaveYearChange> applied) {
        Set<UUID> ids = new HashSet<>();
        if (c.getCreatedBy() != null) ids.add(c.getCreatedBy());
        return view(c, cal, today, applied, names(ids));
    }

    private ChangeView view(LeaveYearChange c, LeaveYearCalendar cal, LocalDate today, List<LeaveYearChange> applied, Names names) {
        boolean latest = !applied.isEmpty() && applied.get(applied.size() - 1).getId().equals(c.getId());
        boolean canUndo = LeaveYearChange.APPLIED.equals(c.getStatus()) && latest && today.isBefore(firstAffected(c));
        return new ChangeView(c.getId(), c.getFromYear(), c.getStartMonth(), LeaveYearSettingsService.monthName(c.getStartMonth()),
                c.getPreviousStartMonth(), LeaveYearSettingsService.monthName(c.getPreviousStartMonth()), c.getReshapedYear(),
                c.getOldEnd(), c.getNewEnd(), c.getStatus(), c.getReason(), c.getCreatedBy() == null ? null : names.name(c.getCreatedBy()),
                c.getCreatedAt(), c.getUndoneAt(), canUndo, parse(c.getSummary()));
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────────────────────

    private static String key(UUID employee, UUID type, int year) {
        return employee + "|" + type + "|" + year;
    }

    /** Employee names and codes by user id. */
    record Names(Map<UUID, String> names, Map<UUID, String> codes) {
        String name(UUID id) {
            return names.get(id);
        }

        String code(UUID id) {
            return codes.get(id);
        }

        Names with(Names other) {
            Map<UUID, String> n = new HashMap<>(names), c = new HashMap<>(codes);
            n.putAll(other.names);
            c.putAll(other.codes);
            return new Names(n, c);
        }
    }

    private Names names(Set<UUID> ids) {
        Map<UUID, String> names = new HashMap<>(), codes = new HashMap<>();
        if (!ids.isEmpty()) {
            employeeRepository.findNamesByUserIds(ids).forEach(r -> names.put((UUID) r[0], (String) r[1]));
            employeeRepository.findCodesByUserIds(ids).forEach(r -> codes.put((UUID) r[0], (String) r[1]));
        }
        return new Names(names, codes);
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> parse(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }
}
