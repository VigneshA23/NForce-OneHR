package com.nforce.onehr.service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.function.Supplier;

/**
 * YE-06: the leave year, for the organisation's configured start month ({@code leave_settings}) and, since the guided
 * leave-year change, the changes applied since ({@code leave_year_changes}); both are loaded and kept current by
 * {@link LeaveYearSettingsService} into a {@link LeaveYearCalendar}. Every leave-year calculation goes through here.
 * A leave year is identified by its START year — the April 2026 – March 2027 leave year is 2026 — which is what
 * {@code leave_balances.year} stores. Months inside a leave year are numbered by position (1 = its first month), the
 * numbering {@code leave_accrual_credits.month} uses; with the default January start both are the calendar's. A year
 * reshaped by a change has more or fewer than 12 months ({@link #monthsIn}).
 *
 * <p>Static (like the helpers on {@link LeaveBalanceService} that delegate here) because records, pure schedule
 * functions and tests all need it; the default, January, is the behaviour before YE-06. {@link #using} runs code under
 * another calendar on the current thread only — how a leave-year change is previewed and applied without the rest of
 * the application seeing the new years before it commits.
 */
public final class LeaveYear {

    private static volatile LeaveYearCalendar global = LeaveYearCalendar.of(1);
    private static final ThreadLocal<LeaveYearCalendar> OVERRIDE = new ThreadLocal<>();

    private LeaveYear() {
    }

    /** The calendar in force on this thread: {@link #using}'s, else the organisation's. */
    public static LeaveYearCalendar calendar() {
        LeaveYearCalendar o = OVERRIDE.get();
        return o != null ? o : global;
    }

    /** Set by {@link LeaveYearSettingsService} (and tests, which must set it back to January). */
    public static void setCalendar(LeaveYearCalendar calendar) {
        global = calendar;
    }

    /** Every leave year starts in {@code month}, no changes (tests, and the start month saved before any balance exists). */
    public static void setStartMonth(int month) {
        global = LeaveYearCalendar.of(month);
    }

    /** Runs {@code work} on this thread with {@code calendar} as the leave years. */
    public static <T> T using(LeaveYearCalendar calendar, Supplier<T> work) {
        LeaveYearCalendar previous = OVERRIDE.get();
        OVERRIDE.set(calendar);
        try {
            return work.get();
        } finally {
            if (previous == null) OVERRIDE.remove();
            else OVERRIDE.set(previous);
        }
    }

    /** The month leave years start in from now on (the latest change's, or the configured one). */
    public static int startMonth() {
        return calendar().latestMonth();
    }

    /** The leave year (its start year) {@code date} falls in. */
    public static int of(LocalDate date) {
        return calendar().of(date);
    }

    public static LocalDate start(int year) {
        return calendar().start(year);
    }

    public static LocalDate end(int year) {
        return calendar().end(year);
    }

    /** 12, or 1 to 23 for a year a leave-year change stretched or shrank. */
    public static int monthsIn(int year) {
        return calendar().monthsIn(year);
    }

    /** See {@link LeaveYearCalendar#label}: "2026", "FY 2026-27", or "Jan 2026 – Mar 2027" for a reshaped year. */
    public static String label(int year) {
        return calendar().label(year);
    }

    /** The calendar month of month {@code m} (1 = first) of leave year {@code year}. */
    public static YearMonth yearMonth(int year, int m) {
        return calendar().yearMonth(year, m);
    }

    /** The 1st of month {@code m} (1 = first) of leave year {@code year}. */
    public static LocalDate monthStart(int year, int m) {
        return yearMonth(year, m).atDay(1);
    }

    /** The position (1 = first) of {@code date}'s month within its leave year. */
    public static int monthIndex(LocalDate date) {
        return calendar().monthIndex(date);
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
