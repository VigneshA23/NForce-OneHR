package com.nforce.onehr.service;

import com.nforce.onehr.dto.attendance.WfhRangeDtos;
import com.nforce.onehr.dto.attendance.WorkingDaySchedule;
import com.nforce.onehr.entity.AttendanceRequest;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Holiday;
import com.nforce.onehr.entity.WfhPolicy;
import com.nforce.onehr.repository.AttendanceRequestRepository;
import com.nforce.onehr.repository.HolidayRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * WFH-01: applies a {@link WfhPolicy} to one Work From Home request. Hard rules (notice, back-dating,
 * allowed durations, restricted days) throw {@link IllegalArgumentException}. The limits either throw
 * too (policy says BLOCK) or come back as an over-limit result for the caller to turn into a
 * mandatory justification flagged to HR. With the seeded default policy the outcome and the error
 * wording are the same as when these were Java constants in AttendanceRequestService.
 */
@Component
@RequiredArgsConstructor
public class WfhRequestRules {

    static final String TYPE_WFH = "WFH";
    private static final String STATUS_REJECTED = "REJECTED";

    /** WFH-04: a request counts against the quota and the duplicate check unless it was rejected, withdrawn or cancelled. */
    static boolean isLive(String status) {
        return !STATUS_REJECTED.equals(status) && !"WITHDRAWN".equals(status) && !"CANCELLED".equals(status);
    }

    private final AttendanceRequestRepository requestRepository;
    private final HolidayRepository holidayRepository;
    private final WorkingDayService workingDayService;

    /** Outcome of the limit check for an allowed request. */
    public record Result(boolean overLimit, List<String> overLimitReasons) {
        static Result within() { return new Result(false, List.of()); }
    }

    /** Days already used (pending and approved) around a date, for the balance lines. */
    public record Usage(BigDecimal week, BigDecimal month, BigDecimal year) {}

    public Result check(Employee employee, WfhPolicy policy, UUID employeeUserId, LocalDate requestDate,
                        String mode, BigDecimal fraction, LocalDate today) {
        checkDuration(policy, mode);
        checkDate(employee, policy, requestDate, today);
        checkRestrictedDay(employee, policy, requestDate);
        return checkLimits(policy, employeeUserId, requestDate, fraction);
    }

    // ── WFH-03: a date range ────────────────────────────────────────────────────────────────

    /** A range this long is a mistake, not a request. */
    static final int MAX_RANGE_DAYS = 92;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    /** One working day of a range, with the policy in effect on that day. */
    public record PlannedDay(LocalDate date, String mode, BigDecimal fraction, WfhPolicy policy) {}

    /** What a range comes to: the days to request, the dates left out, and how the limits and approval fall. */
    public record RangePlan(List<PlannedDay> days, List<WfhRangeDtos.Skipped> skipped, boolean overLimit,
                            List<String> overLimitReasons, boolean autoApproved) {
        public BigDecimal totalDays() {
            return days.stream().map(PlannedDay::fraction).reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    /**
     * Works out one request for {@code from} to {@code to}: week-offs and holidays are skipped, every remaining day
     * is checked against the policy in effect on that day (duration, notice, back-dating, restricted days), and the
     * limits are checked across the whole range together, so a request that would break a limit is refused or
     * flagged as a whole, never half made. Throws {@link IllegalArgumentException} with the reason when it cannot be made.
     */
    public RangePlan planRange(Employee employee, UUID employeeUserId, LocalDate from, LocalDate to, String mode,
                               String firstDayMode, String lastDayMode, LocalDate today, Function<LocalDate, WfhPolicy> policyFor) {
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("The end date cannot be before the start date.");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_RANGE_DAYS) {
            throw new IllegalArgumentException("A Work From Home request can cover at most " + MAX_RANGE_DAYS + " days.");
        }
        String base = dayMode(mode, WfhPolicy.MODE_FULL_DAY);
        String first = dayMode(firstDayMode, base);
        String last = dayMode(lastDayMode, base);

        // 1. which dates are working days for this employee
        Set<LocalDate> working = workingDates(employee, from, to);
        Set<LocalDate> holidays = holidaysAround(employee, from, to);
        List<WfhRangeDtos.Skipped> skipped = new ArrayList<>();
        List<LocalDate> workingList = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (working.contains(d)) workingList.add(d);
            else skipped.add(new WfhRangeDtos.Skipped(d, holidays.contains(d) ? "HOLIDAY" : "NON_WORKING"));
        }
        if (workingList.isEmpty()) {
            throw new IllegalArgumentException("There is no working day in this range: every date is a week-off or a holiday.");
        }

        // 2. none of them may already be requested
        Set<LocalDate> already = new TreeSet<>();
        requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(employeeUserId, TYPE_WFH, from, to).stream()
                .filter(r -> isLive(r.getStatus()) && working.contains(r.getRequestDate()))
                .forEach(r -> already.add(r.getRequestDate()));
        if (!already.isEmpty()) {
            throw new IllegalArgumentException(already.size() == 1
                    ? "You already have a Work From Home request for this date."
                    : "You already have a Work From Home request for " + already.stream().map(d -> d.format(DAY)).collect(Collectors.joining(", ")) + ".");
        }

        // 3. each day against the policy in effect on that day
        boolean several = workingList.size() > 1;
        List<PlannedDay> days = new ArrayList<>();
        for (LocalDate d : workingList) {
            String m = from.equals(to) ? base : d.equals(from) ? first : d.equals(to) ? last : base;
            BigDecimal fraction = WfhPolicy.MODE_FULL_DAY.equals(m) ? new BigDecimal("1.00") : new BigDecimal("0.50");
            WfhPolicy policy = policyFor.apply(d);
            try {
                checkDuration(policy, m);
                checkDate(employee, policy, d, today);
                checkRestrictedDay(employee, policy, d);
            } catch (IllegalArgumentException e) {
                // One day: the plain message. Several: say which date, so the employee knows what to change.
                throw new IllegalArgumentException(several ? d.format(DAY) + ": " + e.getMessage() : e.getMessage());
            }
            days.add(new PlannedDay(d, m, fraction, policy));
        }

        // 4. the limits, across the whole range
        List<String> blocking = new ArrayList<>();
        List<String> flagged = new ArrayList<>();
        Map<UUID, List<PlannedDay>> byPolicy = new LinkedHashMap<>();
        for (PlannedDay pd : days) byPolicy.computeIfAbsent(pd.policy().getId(), k -> new ArrayList<>()).add(pd);
        List<AttendanceRequest> existing = existingAroundRange(employeeUserId, days);
        for (List<PlannedDay> group : byPolicy.values()) {
            WfhPolicy policy = group.get(0).policy();
            List<String> over = limitProblems(policy, group, existing, days.size() == 1);
            if (over.isEmpty()) continue;
            (WfhPolicy.OVER_LIMIT_ALLOW_WITH_JUSTIFICATION.equals(policy.getOverLimitBehaviour()) ? flagged : blocking).addAll(over);
        }
        if (!blocking.isEmpty()) {
            throw new IllegalArgumentException(blocking.get(0));
        }

        boolean overLimit = !flagged.isEmpty();
        boolean auto = days.stream().map(PlannedDay::policy).distinct().allMatch(p -> WfhPolicy.APPROVAL_AUTO.equals(p.getApprovalMode())
                || (WfhPolicy.APPROVAL_AUTO_WITHIN_LIMITS.equals(p.getApprovalMode()) && !overLimit));
        return new RangePlan(days, skipped, overLimit, flagged, auto);
    }

    private static String dayMode(String mode, String fallback) {
        if (mode == null || mode.isBlank()) return fallback;
        String m = mode.trim().toUpperCase();
        if (!List.of(WfhPolicy.MODE_FULL_DAY, WfhPolicy.MODE_FIRST_HALF, WfhPolicy.MODE_SECOND_HALF).contains(m)) {
            throw new IllegalArgumentException("A day must be FULL_DAY, FIRST_HALF or SECOND_HALF.");
        }
        return m;
    }

    /** The dates in the range this employee is expected to work (week-offs, holidays and full-day leave are not). */
    private Set<LocalDate> workingDates(Employee employee, LocalDate from, LocalDate to) {
        Set<LocalDate> out = new TreeSet<>();
        if (employee != null) {
            WorkingDaySchedule schedule = workingDayService.computeExpectedWorkingDays(employee, from, to);
            if (schedule != null) out.addAll(schedule.getWorkingDates());
            return out;
        }
        // No employee record to read a schedule from: Monday to Friday.
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) out.add(d);
        }
        return out;
    }

    private Set<LocalDate> holidaysAround(Employee employee, LocalDate from, LocalDate to) {
        if (employee == null || employee.getLocation() == null) return Set.of();
        return holidayRepository.findByLocation_IdInAndActiveTrue(List.of(employee.getLocation().getId())).stream()
                .map(Holiday::getHolidayDate)
                .filter(d -> !d.isBefore(from) && !d.isAfter(to))
                .collect(Collectors.toSet());
    }

    /** Every pending or approved WFH day in the weeks, months and years the new days fall in. */
    private List<AttendanceRequest> existingAroundRange(UUID employeeUserId, List<PlannedDay> days) {
        LocalDate lo = days.stream().map(d -> earlier(weekStart(d.date()), d.date().withDayOfYear(1))).min(LocalDate::compareTo).orElseThrow();
        LocalDate hi = days.stream().map(d -> later(weekStart(d.date()).plusDays(6), d.date().withDayOfYear(d.date().lengthOfYear()))).max(LocalDate::compareTo).orElseThrow();
        return requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(employeeUserId, TYPE_WFH, lo, hi).stream()
                .filter(r -> isLive(r.getStatus()) && r.getWfhDayFraction() != null)
                .toList();
    }

    private static LocalDate weekStart(LocalDate d) { return d.minusDays(d.getDayOfWeek().getValue() - 1L); }
    private static LocalDate earlier(LocalDate a, LocalDate b) { return a.isBefore(b) ? a : b; }
    private static LocalDate later(LocalDate a, LocalDate b) { return a.isAfter(b) ? a : b; }

    /** Each week, month and year the group's days fall in, checked against the policy's limit for it. */
    private List<String> limitProblems(WfhPolicy policy, List<PlannedDay> group, List<AttendanceRequest> existing, boolean singleDay) {
        List<String> problems = new ArrayList<>();
        Map<LocalDate, List<PlannedDay>> weeks = new LinkedHashMap<>();
        Map<YearMonth, List<PlannedDay>> months = new LinkedHashMap<>();
        Map<Integer, List<PlannedDay>> years = new LinkedHashMap<>();
        for (PlannedDay d : group) {
            weeks.computeIfAbsent(weekStart(d.date()), k -> new ArrayList<>()).add(d);
            months.computeIfAbsent(YearMonth.from(d.date()), k -> new ArrayList<>()).add(d);
            years.computeIfAbsent(d.date().getYear(), k -> new ArrayList<>()).add(d);
        }
        if (policy.getLimitPerWeek() != null) {
            weeks.forEach((start, ds) -> bucket(problems, policy.getLimitPerWeek(), sum(existing, start, start.plusDays(6)), total(ds), "week",
                    "the week of " + start.format(DAY), singleDay));
        }
        if (policy.getLimitPerMonth() != null) {
            months.forEach((ym, ds) -> bucket(problems, policy.getLimitPerMonth(), sum(existing, ym.atDay(1), ym.atEndOfMonth()), total(ds), "month",
                    ym.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + ym.getYear(), singleDay));
        }
        if (policy.getLimitPerYear() != null) {
            years.forEach((y, ds) -> bucket(problems, policy.getLimitPerYear(), sum(existing, LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31)), total(ds), "year",
                    String.valueOf(y), singleDay));
        }
        return problems;
    }

    private static void bucket(List<String> problems, BigDecimal limit, BigDecimal used, BigDecimal adding, String word, String label, boolean singleDay) {
        if (used.add(adding).compareTo(limit) <= 0) return;
        BigDecimal left = limit.subtract(used).max(BigDecimal.ZERO);
        problems.add(singleDay
                ? overMessage(limit, used, word)   // the message a one day request has always had
                : "This request is for " + trimDays(adding) + " day(s), but only " + trimDays(left) + " day(s) are left for "
                        + label + " (limit " + trimDays(limit) + ").");
    }

    private static BigDecimal total(List<PlannedDay> days) {
        return days.stream().map(PlannedDay::fraction).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String trimDays(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    // ── durations, notice, back-dating ──────────────────────────────────────────────────────

    private void checkDuration(WfhPolicy policy, String mode) {
        if (!policy.allowedModes().contains(mode)) {
            throw new IllegalArgumentException("Your Work From Home policy does not allow a " + modeLabel(mode) + " request.");
        }
    }

    private static String modeLabel(String mode) {
        return switch (mode) {
            case WfhPolicy.MODE_FIRST_HALF -> "first half";
            case WfhPolicy.MODE_SECOND_HALF -> "second half";
            default -> "full day";
        };
    }

    private void checkDate(Employee employee, WfhPolicy policy, LocalDate requestDate, LocalDate today) {
        if (requestDate.isBefore(today)) {
            if (policy.getBackDatedDays() > 0) {
                if (requestDate.isBefore(today.minusDays(policy.getBackDatedDays()))) {
                    throw new IllegalArgumentException("A Work From Home request can be dated at most "
                            + policy.getBackDatedDays() + " day(s) back.");
                }
                return; // an accepted back-dated request is not subject to the advance-notice rule
            }
            // Back-dating is off. Say what the old rule said, so the default policy keeps its wording.
            throw new IllegalArgumentException(policy.getNoticeDays() > 0
                    ? noticeMessage(policy) : "A Work From Home request cannot be dated in the past.");
        }
        if (policy.getNoticeDays() <= 0) return;

        boolean enough;
        if (WfhPolicy.NOTICE_WORKING.equals(policy.getNoticeDayType()) && employee != null) {
            enough = workingDaysAfter(employee, today, requestDate) >= policy.getNoticeDays();
        } else {
            enough = !requestDate.isBefore(today.plusDays(policy.getNoticeDays()));
        }
        if (!enough) {
            throw new IllegalArgumentException(noticeMessage(policy));
        }
    }

    private static String noticeMessage(WfhPolicy policy) {
        return "WFH request requires " + policy.getNoticeDays() + " "
                + (WfhPolicy.NOTICE_WORKING.equals(policy.getNoticeDayType()) ? "working day(s)" : "day(s)") + " of prior notice.";
    }

    /** The earliest date a request can be for, given the notice rule (today when there is no notice). */
    public LocalDate earliestDate(Employee employee, WfhPolicy policy, LocalDate today) {
        int notice = policy.getNoticeDays();
        if (notice <= 0) return today;
        if (WfhPolicy.NOTICE_WORKING.equals(policy.getNoticeDayType()) && employee != null) {
            WorkingDaySchedule schedule = workingDayService.computeExpectedWorkingDays(
                    employee, today.plusDays(1), today.plusDays(notice * 3L + 21));
            if (schedule != null) {
                List<LocalDate> days = schedule.getWorkingDates().stream().sorted().toList();
                if (days.size() >= notice) return days.get(notice - 1);
            }
        }
        return today.plusDays(notice);
    }

    /** Working days in (from, to], i.e. how many working days of notice there are. */
    private long workingDaysAfter(Employee employee, LocalDate from, LocalDate to) {
        if (!to.isAfter(from)) return 0;
        WorkingDaySchedule schedule = workingDayService.computeExpectedWorkingDays(employee, from.plusDays(1), to);
        return schedule == null ? 0 : schedule.getWorkingDates().size();
    }

    // ── restricted days ─────────────────────────────────────────────────────────────────────

    private void checkRestrictedDay(Employee employee, WfhPolicy policy, LocalDate date) {
        Set<DayOfWeek> restricted = policy.restrictedWeekdaySet();
        if (restricted.contains(date.getDayOfWeek())) {
            throw new IllegalArgumentException("Work From Home is not allowed on "
                    + date.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + "s.");
        }
        if (!policy.isRestrictDayBeforeHoliday() && !policy.isRestrictDayAfterHoliday()) return;
        Set<LocalDate> holidays = holidaysAround(employee, date);
        if (policy.isRestrictDayBeforeHoliday() && holidays.contains(date.plusDays(1))) {
            throw new IllegalArgumentException("Work From Home is not allowed on the day before a holiday.");
        }
        if (policy.isRestrictDayAfterHoliday() && holidays.contains(date.minusDays(1))) {
            throw new IllegalArgumentException("Work From Home is not allowed on the day after a holiday.");
        }
    }

    private Set<LocalDate> holidaysAround(Employee employee, LocalDate date) {
        if (employee == null || employee.getLocation() == null) return Set.of();
        return holidayRepository.findByLocation_IdInAndActiveTrue(List.of(employee.getLocation().getId())).stream()
                .map(Holiday::getHolidayDate)
                .filter(d -> Math.abs(d.toEpochDay() - date.toEpochDay()) <= 1)
                .collect(Collectors.toSet());
    }

    // ── limits ──────────────────────────────────────────────────────────────────────────────

    private Result checkLimits(WfhPolicy policy, UUID employeeUserId, LocalDate date, BigDecimal fraction) {
        Usage used = usage(employeeUserId, date);
        List<String> over = new ArrayList<>();
        if (policy.getLimitPerWeek() != null && used.week().add(fraction).compareTo(policy.getLimitPerWeek()) > 0) {
            over.add(overMessage(policy.getLimitPerWeek(), used.week(), "week"));
        }
        if (policy.getLimitPerMonth() != null && used.month().add(fraction).compareTo(policy.getLimitPerMonth()) > 0) {
            over.add(overMessage(policy.getLimitPerMonth(), used.month(), "month"));
        }
        if (policy.getLimitPerYear() != null && used.year().add(fraction).compareTo(policy.getLimitPerYear()) > 0) {
            over.add(overMessage(policy.getLimitPerYear(), used.year(), "year"));
        }
        if (over.isEmpty()) return Result.within();
        if (WfhPolicy.OVER_LIMIT_ALLOW_WITH_JUSTIFICATION.equals(policy.getOverLimitBehaviour())) {
            return new Result(true, over);
        }
        throw new IllegalArgumentException(over.get(0));
    }

    /** "...exceeds your remaining Work From Home balance of 1 day(s) for this month", as it always read. */
    private static String overMessage(BigDecimal limit, BigDecimal used, String period) {
        return "This request exceeds your remaining Work From Home balance of "
                + limit.subtract(used).max(BigDecimal.ZERO).stripTrailingZeros().toPlainString() + " day(s) for this " + period;
    }

    /** Pending and approved days in the week (Monday to Sunday), month and year the date falls in. */
    public Usage usage(UUID employeeUserId, LocalDate date) {
        LocalDate weekStart = date.minusDays(date.getDayOfWeek().getValue() - 1L);
        LocalDate monthStart = date.withDayOfMonth(1);
        LocalDate yearStart = date.withDayOfYear(1);
        // One query for the widest window, then split: the year always contains the week and month,
        // except for a week that straddles New Year, so take the earliest start.
        LocalDate from = weekStart.isBefore(yearStart) ? weekStart : yearStart;
        LocalDate yearEnd = date.withDayOfYear(date.lengthOfYear());
        LocalDate weekEnd = weekStart.plusDays(6);
        LocalDate to = weekEnd.isAfter(yearEnd) ? weekEnd : yearEnd;
        List<AttendanceRequest> all = requestRepository
                .findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(employeeUserId, TYPE_WFH, from, to).stream()
                .filter(r -> isLive(r.getStatus()))
                .filter(r -> r.getWfhDayFraction() != null)
                .toList();
        return new Usage(
                sum(all, weekStart, weekEnd),
                sum(all, monthStart, date.withDayOfMonth(date.lengthOfMonth())),
                sum(all, yearStart, yearEnd));
    }

    private static BigDecimal sum(List<AttendanceRequest> requests, LocalDate from, LocalDate to) {
        return requests.stream()
                .filter(r -> !r.getRequestDate().isBefore(from) && !r.getRequestDate().isAfter(to))
                .map(AttendanceRequest::getWfhDayFraction)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
