package com.nforce.onehr.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** YE-06: the leave year follows the configured start month; January keeps the behaviour from before. */
class LeaveYearTest {

    @AfterEach
    void resetToJanuary() {
        LeaveYear.setStartMonth(1);
    }

    @Test
    void january_isTheCalendarYear_andItsLabelIsUnchanged() {
        assertEquals(1, LeaveYear.startMonth());
        assertEquals(2026, LeaveYear.of(LocalDate.of(2026, 12, 31)));
        assertEquals(2027, LeaveYear.of(LocalDate.of(2027, 1, 1)));
        assertEquals(LocalDate.of(2026, 1, 1), LeaveYear.start(2026));
        assertEquals(LocalDate.of(2026, 12, 31), LeaveYear.end(2026));
        assertEquals("2026", LeaveYear.label(2026));
        assertEquals(12, LeaveYear.monthIndex(LocalDate.of(2026, 12, 5)));
        assertEquals(YearMonth.of(2026, 3), LeaveYear.yearMonth(2026, 3));
    }

    @Test
    void april_runsAprilToMarch_isNamedByItsStartYear_andLabelledLikeTheFiscalYear() {
        LeaveYear.setStartMonth(4);
        assertEquals(2025, LeaveYear.of(LocalDate.of(2026, 3, 31)));
        assertEquals(2026, LeaveYear.of(LocalDate.of(2026, 4, 1)));
        assertEquals(2026, LeaveYear.of(LocalDate.of(2027, 3, 31)));
        assertEquals(LocalDate.of(2026, 4, 1), LeaveYear.start(2026));
        assertEquals(LocalDate.of(2027, 3, 31), LeaveYear.end(2026));
        assertEquals("FY 2026-27", LeaveYear.label(2026));
        assertEquals(FiscalYear.containing(LocalDate.of(2026, 6, 1), 4).label(), LeaveYear.label(2026));
        // months by position: April = 1, March = 12
        assertEquals(1, LeaveYear.monthIndex(LocalDate.of(2026, 4, 30)));
        assertEquals(10, LeaveYear.monthIndex(LocalDate.of(2027, 1, 15)));
        assertEquals(12, LeaveYear.monthIndex(LocalDate.of(2027, 3, 1)));
        assertEquals(YearMonth.of(2027, 1), LeaveYear.yearMonth(2026, 10));
        assertEquals(LocalDate.of(2027, 3, 1), LeaveYear.monthStart(2026, 12));
        assertTrue(LeaveYear.inMonth(LocalDate.of(2027, 2, 14), 2026, 11));
        assertFalse(LeaveYear.inMonth(LocalDate.of(2026, 2, 14), 2026, 11));
    }

    @Test
    void nextYear_isViewableFromTheLastTwoMonthsOfTheLeaveYear() {
        assertArrayEquals(new int[] {2026}, LeaveYear.viewable(LocalDate.of(2026, 10, 31)));
        assertArrayEquals(new int[] {2026, 2027}, LeaveYear.viewable(LocalDate.of(2026, 11, 1)));
        LeaveYear.setStartMonth(4);
        assertArrayEquals(new int[] {2026}, LeaveYear.viewable(LocalDate.of(2026, 12, 3)));
        assertArrayEquals(new int[] {2026}, LeaveYear.viewable(LocalDate.of(2027, 1, 31)));
        assertArrayEquals(new int[] {2026, 2027}, LeaveYear.viewable(LocalDate.of(2027, 2, 1)));
    }

    @Test
    void anInvalidStartMonth_isRefused() {
        assertThrows(IllegalArgumentException.class, () -> LeaveYear.setStartMonth(0));
        assertThrows(IllegalArgumentException.class, () -> LeaveYear.setStartMonth(13));
    }

    @Test
    void balanceHelpers_andTheCrossYearSplit_followTheLeaveYear() {
        LeaveYear.setStartMonth(4);
        assertEquals(2025, LeaveBalanceService.leaveYearOf(LocalDate.of(2026, 1, 10)));
        assertEquals(LocalDate.of(2026, 4, 1), LeaveBalanceService.yearStart(2026));
        assertEquals(LocalDate.of(2027, 3, 31), LeaveBalanceService.yearEnd(2026));
        assertEquals("FY 2025-26", LeaveBalanceService.yearLabel(2025));
        // 30 Mar - 2 Apr: 2 days in FY 2025-26, 2 in FY 2026-27. A December-January request stays in one leave year.
        assertEquals(Map.of(2025, new BigDecimal("2"), 2026, new BigDecimal("2")),
                LeaveBalanceService.daysByYear(LocalDate.of(2026, 3, 30), LocalDate.of(2026, 4, 2), new BigDecimal("4")));
        assertEquals(Map.of(2026, new BigDecimal("5")),
                LeaveBalanceService.daysByYear(LocalDate.of(2026, 12, 30), LocalDate.of(2027, 1, 3), new BigDecimal("5")));
    }

    @Test
    void accrual_aprilYearJoinerInJune_isCreditedJuneToMarch_onTheFirstOfEachCalendarMonth() {
        LeaveYear.setStartMonth(4);
        LocalDate joining = LocalDate.of(2026, 6, 1);
        Map<Integer, BigDecimal> schedule = LeaveAccrualService.schedule(new BigDecimal("12"), "MONTHLY", joining, null, 2026);
        assertEquals(Set.of(3, 4, 5, 6, 7, 8, 9, 10, 11, 12), schedule.keySet()); // June (3rd month) .. March
        assertEquals(0, new BigDecimal("10").compareTo(schedule.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)));

        LeaveAccrualService.MonthRule rule = new LeaveAccrualService.MonthRule(null, new BigDecimal("12"), "MONTHLY");
        List<LeaveAccrualService.Credit> credits = LeaveAccrualService.credits(schedule, m -> rule, 2026, null);
        assertEquals(LocalDate.of(2026, 6, 1), credits.get(0).creditDate());
        assertEquals(LocalDate.of(2027, 3, 1), credits.get(credits.size() - 1).creditDate());
        // On 15 Jan 2027 June..January (months 3..10) are due, not February or March.
        assertEquals(Set.of(3, 4, 5, 6, 7, 8, 9, 10),
                LeaveAccrualService.dueMonths(schedule, "MONTHLY", 2026, LocalDate.of(2027, 1, 15)));
        assertEquals("Jan 2027", LeaveAccrualService.monthLabel(2026, 10));
        assertEquals("Jun 2026 – Mar 2027", LeaveAccrualService.periodLabel(2026, List.of(3, 12)));
    }

    // ── Leave-year changes: one year stretched or shrunk ──

    @Test
    void januaryToApril_from2027_stretches2026ToMarch2027_andLaterYearsRunAprilToMarch() {
        LeaveYearCalendar cal = LeaveYearCalendar.of(1).with(2027, 4);
        assertEquals(LocalDate.of(2026, 1, 1), cal.start(2026));
        assertEquals(LocalDate.of(2027, 3, 31), cal.end(2026));
        assertEquals(15, cal.monthsIn(2026));
        assertEquals("Jan 2026 – Mar 2027", cal.label(2026));
        assertEquals(LocalDate.of(2027, 4, 1), cal.start(2027));
        assertEquals(12, cal.monthsIn(2027));
        assertEquals("FY 2027-28", cal.label(2027));
        assertEquals("2025", cal.label(2025)); // years before the change are untouched
        assertEquals(2026, cal.of(LocalDate.of(2027, 2, 10)));
        assertEquals(2027, cal.of(LocalDate.of(2027, 4, 1)));
        assertEquals(2027, cal.of(LocalDate.of(2028, 3, 31)));
        assertEquals(14, cal.monthIndex(LocalDate.of(2027, 2, 10)));
        assertEquals(YearMonth.of(2027, 3), cal.yearMonth(2026, 15));
        assertEquals(4, cal.latestMonth());
        assertEquals(1, cal.monthFor(2026));
    }

    @Test
    void aprilToJanuary_from2027_shrinksFy2026ToDecember() {
        LeaveYearCalendar cal = LeaveYearCalendar.of(4).with(2027, 1);
        assertEquals(LocalDate.of(2026, 4, 1), cal.start(2026));
        assertEquals(LocalDate.of(2026, 12, 31), cal.end(2026));
        assertEquals(9, cal.monthsIn(2026));
        assertEquals("Apr 2026 – Dec 2026", cal.label(2026));
        assertEquals("2027", cal.label(2027));
        assertEquals("FY 2025-26", cal.label(2025));
        assertEquals(2027, cal.of(LocalDate.of(2027, 2, 1))); // was FY 2026-27 before the change
    }

    @Test
    void theShortestAndLongestReshapedYears_are1And23Months() {
        assertEquals(1, LeaveYearCalendar.of(12).with(2027, 1).monthsIn(2026)); // December 2026 only
        LeaveYearCalendar longest = LeaveYearCalendar.of(1).with(2027, 12);
        assertEquals(23, longest.monthsIn(2026));
        assertEquals(LocalDate.of(2027, 11, 30), longest.end(2026));
        assertEquals(2026, longest.of(LocalDate.of(2027, 11, 30)));
        assertEquals(23, longest.monthIndex(LocalDate.of(2027, 11, 30)));
        assertEquals(2027, longest.of(LocalDate.of(2027, 12, 1)));
    }

    @Test
    void withoutAChange_theCalendarIsTheSimpleOne_andTwoChangesFromOneYearAreRefused() {
        LeaveYearCalendar cal = LeaveYearCalendar.of(1).with(2027, 4);
        assertEquals(LeaveYearCalendar.of(1), cal.without(2027));
        assertThrows(IllegalArgumentException.class, () -> cal.with(2027, 7));
    }

    @Test
    void using_appliesACalendarOnThisThreadOnly_andRestoresTheOrganisationsAfterwards() {
        LeaveYearCalendar stretched = LeaveYearCalendar.of(1).with(2027, 4);
        assertEquals(15, (int) LeaveYear.using(stretched, () -> LeaveYear.monthsIn(2026)));
        assertEquals(12, LeaveYear.monthsIn(2026));
        assertEquals("2026", LeaveYear.label(2026));
        assertThrows(IllegalStateException.class, () -> LeaveYear.using(stretched, () -> { throw new IllegalStateException(); }));
        assertEquals(LocalDate.of(2026, 12, 31), LeaveYear.end(2026)); // restored after an exception too
    }

    @Test
    void accrual_aStretchedYear_creditsTheMonthlyShareForItsExtraMonths() {
        LeaveYear.setCalendar(LeaveYearCalendar.of(1).with(2027, 4));
        // 18 a year = 1.5 a month: 15 months = 22.5
        Map<Integer, BigDecimal> monthly = LeaveAccrualService.schedule(new BigDecimal("18"), "MONTHLY", null, null, 2026);
        assertEquals(15, monthly.size());
        assertEquals(0, new BigDecimal("1.5").compareTo(monthly.get(15)));
        assertEquals(0, new BigDecimal("22.5").compareTo(sum(monthly)));
        assertEquals(LocalDate.of(2027, 3, 1),
                LeaveAccrualService.credits(monthly, m -> new LeaveAccrualService.MonthRule(null, new BigDecimal("18"), "MONTHLY"), 2026, null)
                        .get(14).creditDate());

        // All at once: the 12 months on 1 Jan 2026, the 3 extra months (4.5) together on 1 Jan 2027
        Map<Integer, BigDecimal> yearly = LeaveAccrualService.schedule(new BigDecimal("18"), "YEARLY", null, null, 2026);
        assertEquals(0, new BigDecimal("22.5").compareTo(sum(yearly)));
        LeaveAccrualService.MonthRule rule = new LeaveAccrualService.MonthRule(null, new BigDecimal("18"), "YEARLY");
        List<LeaveAccrualService.Credit> credits = LeaveAccrualService.credits(yearly, m -> rule, 2026, null);
        assertEquals(2, credits.size());
        assertEquals(LocalDate.of(2026, 1, 1), credits.get(0).creditDate());
        assertEquals(List.of(13, 14, 15), credits.get(1).months());
        assertEquals(LocalDate.of(2027, 1, 1), credits.get(1).creditDate());

        // Quarterly: the 5th quarter is January–March 2027
        Map<Integer, BigDecimal> quarterly = LeaveAccrualService.schedule(new BigDecimal("12"), "QUARTERLY", null, null, 2026);
        assertEquals(0, new BigDecimal("15").compareTo(sum(quarterly)));
        LeaveAccrualService.MonthRule q = new LeaveAccrualService.MonthRule(null, new BigDecimal("12"), "QUARTERLY");
        assertEquals(List.of(13, 14, 15), LeaveAccrualService.credits(quarterly, m -> q, 2026, null).get(4).months());
    }

    @Test
    void accrual_aStretchedYear_joinerInMonth14_andLeaverInMonth13() {
        LeaveYear.setCalendar(LeaveYearCalendar.of(1).with(2027, 4));
        Map<Integer, BigDecimal> joiner = LeaveAccrualService.schedule(new BigDecimal("12"), "MONTHLY", LocalDate.of(2027, 2, 1), null, 2026);
        assertEquals(Set.of(14, 15), joiner.keySet());
        assertEquals(0, new BigDecimal("2").compareTo(sum(joiner)));
        Map<Integer, BigDecimal> leaver = LeaveAccrualService.schedule(new BigDecimal("12"), "MONTHLY", null, LocalDate.of(2027, 1, 31), 2026);
        assertEquals(13, leaver.size());
        assertFalse(leaver.containsKey(14));
    }

    @Test
    void accrual_aShrunkYear_creditsOnlyItsMonths_andAPartYearAllAtOnceIsRounded() {
        LeaveYear.setCalendar(LeaveYearCalendar.of(4).with(2027, 1)); // FY 2026 = Apr–Dec 2026
        Map<Integer, BigDecimal> monthly = LeaveAccrualService.schedule(new BigDecimal("18"), "MONTHLY", null, null, 2026);
        assertEquals(9, monthly.size());
        assertEquals(0, new BigDecimal("13.5").compareTo(sum(monthly)));
        Map<Integer, BigDecimal> yearly = LeaveAccrualService.schedule(new BigDecimal("15"), "YEARLY", null, null, 2026);
        assertEquals(0, new BigDecimal("11.5").compareTo(sum(yearly))); // 9 × 1.25 = 11.25, nearest half day
    }

    private static BigDecimal sum(Map<Integer, BigDecimal> m) {
        return m.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void accrual_anEmployeeLeavingInFebruary_isNotCreditedForMarch() {
        LeaveYear.setStartMonth(4);
        Map<Integer, BigDecimal> schedule = LeaveAccrualService.schedule(new BigDecimal("12"), "MONTHLY", null,
                LocalDate.of(2027, 2, 28), 2026);
        assertEquals(11, schedule.size());
        assertFalse(schedule.containsKey(12));
    }
}
