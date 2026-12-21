package com.nforce.onehr.service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The organisation's leave years: a start month ({@code baseMonth}, YE-06's {@code leave_settings}) and the leave-year
 * changes applied since ({@code leave_year_changes}). A change {@code (fromYear, startMonth)} makes leave year
 * {@code fromYear} and later start in {@code startMonth}; the year before it — the reshaped year — runs from its usual
 * start to the day before, so it is longer or shorter than 12 months (1 to 23).
 *
 * <p>A leave year is identified by its START calendar year (what {@code leave_balances.year} stores) and every leave
 * year starts in a different calendar year, so a date belongs to the leave year of its own calendar year or the one
 * before. Months inside a leave year are numbered by position: 1 is its first month, up to {@link #monthsIn}.
 */
public record LeaveYearCalendar(int baseMonth, List<Change> changes) {

    private static final DateTimeFormatter MONTH_YEAR = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

    /** From leave year {@code fromYear} on, leave years start in {@code startMonth}. */
    public record Change(int fromYear, int startMonth) {}

    public LeaveYearCalendar {
        requireMonth(baseMonth);
        List<Change> sorted = new ArrayList<>(changes == null ? List.of() : changes);
        sorted.sort(Comparator.comparingInt(Change::fromYear));
        for (int i = 0; i < sorted.size(); i++) {
            requireMonth(sorted.get(i).startMonth());
            if (i > 0 && sorted.get(i).fromYear() == sorted.get(i - 1).fromYear()) {
                throw new IllegalArgumentException("Two leave-year changes from " + sorted.get(i).fromYear());
            }
        }
        changes = List.copyOf(sorted);
    }

    /** Every leave year starts in {@code month}. */
    public static LeaveYearCalendar of(int month) {
        return new LeaveYearCalendar(month, List.of());
    }

    private static void requireMonth(int month) {
        if (month < 1 || month > 12) throw new IllegalArgumentException("The leave year start month must be between 1 and 12");
    }

    /** This calendar with leave years from {@code fromYear} on starting in {@code startMonth}. */
    public LeaveYearCalendar with(int fromYear, int startMonth) {
        List<Change> out = new ArrayList<>(changes);
        out.add(new Change(fromYear, startMonth));
        return new LeaveYearCalendar(baseMonth, out);
    }

    /** This calendar without the change from {@code fromYear}. */
    public LeaveYearCalendar without(int fromYear) {
        return new LeaveYearCalendar(baseMonth, changes.stream().filter(c -> c.fromYear() != fromYear).toList());
    }

    /** The month leave year {@code year} starts in. */
    public int monthFor(int year) {
        int m = baseMonth;
        for (Change c : changes) {
            if (year >= c.fromYear()) m = c.startMonth();
        }
        return m;
    }

    /** The month leave years start in from now on: the latest change's, or the base month. */
    public int latestMonth() {
        return changes.isEmpty() ? baseMonth : changes.get(changes.size() - 1).startMonth();
    }

    public LocalDate start(int year) {
        return LocalDate.of(year, monthFor(year), 1);
    }

    /** The last day of leave year {@code year}: the day before the next one starts. */
    public LocalDate end(int year) {
        return start(year + 1).minusDays(1);
    }

    /** How many months leave year {@code year} has: 12, or 1 to 23 for a year reshaped by a change. */
    public int monthsIn(int year) {
        return (int) ChronoUnit.MONTHS.between(YearMonth.from(start(year)), YearMonth.from(start(year + 1)));
    }

    /** The leave year (its start year) {@code date} falls in. */
    public int of(LocalDate date) {
        int y = date.getYear();
        return date.isBefore(start(y)) ? y - 1 : y;
    }

    /** The position (1 = first) of {@code date}'s month within its leave year. */
    public int monthIndex(LocalDate date) {
        return (int) ChronoUnit.MONTHS.between(YearMonth.from(start(of(date))), YearMonth.from(date)) + 1;
    }

    /** The calendar month of month {@code m} (1 = first) of leave year {@code year}. */
    public YearMonth yearMonth(int year, int m) {
        return YearMonth.from(start(year)).plusMonths(m - 1L);
    }

    /**
     * "2026" for a January–December year (as before YE-06), "FY 2026-27" for another 12-month year, and the months
     * ("Jan 2026 – Mar 2027") for a year a change made longer or shorter.
     */
    public String label(int year) {
        if (monthsIn(year) != 12) {
            return YearMonth.from(start(year)).format(MONTH_YEAR) + " – " + YearMonth.from(end(year)).format(MONTH_YEAR);
        }
        if (monthFor(year) == 1) return String.valueOf(year);
        return "FY " + year + "-" + String.format("%02d", (year + 1) % 100);
    }
}
