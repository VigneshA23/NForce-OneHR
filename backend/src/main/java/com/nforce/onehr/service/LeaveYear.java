package com.nforce.onehr.service;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * YE-06: the leave year, for the organisation's configured start month ({@code leave_settings}, loaded and kept current
 * by {@link LeaveYearSettingsService}). Every leave-year calculation goes through {@link FiscalYear#containing}, here.
 * A leave year is identified by its START year — the April 2026 – March 2027 leave year is 2026 — which is what
 * {@code leave_balances.year} stores. Months inside a leave year are numbered by position (1 = its first month), the
 * numbering {@code leave_accrual_credits.month} uses; with the default January start both are the calendar's.
 *
 * <p>Static (like the helpers on {@link LeaveBalanceService} that delegate here) because records, pure schedule
 * functions and tests all need it; the default, January, is the behaviour before YE-06.
 */
public final class LeaveYear {

    private static volatile int startMonth = 1;

    private LeaveYear() {
    }

    public static int startMonth() {
        return startMonth;
    }

    /** Set by {@link LeaveYearSettingsService} (and tests, which must set it back to 1). */
    public static void setStartMonth(int month) {
        if (month < 1 || month > 12) throw new IllegalArgumentException("The leave year start month must be between 1 and 12");
        startMonth = month;
    }

    public static FiscalYear containing(LocalDate date) {
        return FiscalYear.containing(date, startMonth);
    }

    /** The leave year (its start year) {@code date} falls in. */
    public static int of(LocalDate date) {
        return containing(date).start().getYear();
    }

    public static LocalDate start(int year) {
        return LocalDate.of(year, startMonth, 1);
    }

    public static LocalDate end(int year) {
        return start(year).plusYears(1).minusDays(1);
    }

    /**
     * "2026" while the leave year is the calendar year (unchanged from before YE-06); otherwise
     * {@link FiscalYear#label}'s "FY 2026-27".
     */
    public static String label(int year) {
        return startMonth == 1 ? String.valueOf(year) : FiscalYear.containing(start(year), startMonth).label();
    }

    /** The calendar month of month {@code m} (1 = first) of leave year {@code year}. */
    public static YearMonth yearMonth(int year, int m) {
        return YearMonth.from(start(year)).plusMonths(m - 1L);
    }

    /** The 1st of month {@code m} (1 = first) of leave year {@code year}. */
    public static LocalDate monthStart(int year, int m) {
        return yearMonth(year, m).atDay(1);
    }

    /** The position (1-12) of {@code date}'s month within its leave year. */
    public static int monthIndex(LocalDate date) {
        return Math.floorMod(date.getMonthValue() - startMonth, 12) + 1;
    }

    /** Whether {@code date} falls in month {@code m} of leave year {@code year}. */
    public static boolean inMonth(LocalDate date, int year, int m) {
        return date != null && of(date) == year && monthIndex(date) == m;
    }

    /**
     * The leave years whose balances can be looked at on {@code today}: the current one, and from the last two months of
     * it (1 November for a January start) also the next, so employees can plan leave across the year end (YE-04).
     */
    public static int[] viewable(LocalDate today) {
        int current = of(today);
        return today.isBefore(nextYearViewableFrom(current)) ? new int[] {current} : new int[] {current, current + 1};
    }

    /** The day from which leave year {@code year + 1}'s balances can be looked at: the start of {@code year}'s last two months. */
    public static LocalDate nextYearViewableFrom(int year) {
        return end(year).minusMonths(2).plusDays(1);
    }
}
