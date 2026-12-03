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

    @Test
    void accrual_anEmployeeLeavingInFebruary_isNotCreditedForMarch() {
        LeaveYear.setStartMonth(4);
        Map<Integer, BigDecimal> schedule = LeaveAccrualService.schedule(new BigDecimal("12"), "MONTHLY", null,
                LocalDate.of(2027, 2, 28), 2026);
        assertEquals(11, schedule.size());
        assertFalse(schedule.containsKey(12));
    }
}
