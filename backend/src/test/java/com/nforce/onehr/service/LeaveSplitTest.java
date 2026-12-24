package com.nforce.onehr.service;

import com.nforce.onehr.dto.CreateLeaveRequestRequest;
import com.nforce.onehr.entity.LeaveHalfDaySession;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a request can be cut into the part the balance covers and the rest. */
class LeaveSplitTest {

    // 11 Dec 2026 is a Friday; 12-13 a weekend.
    private static final LocalDate FRI = LocalDate.of(2026, 12, 11);
    private static final LocalDate MON = LocalDate.of(2026, 12, 14);
    private static final LocalDate TUE = LocalDate.of(2026, 12, 15);
    private static final List<LocalDate> WORKING = List.of(FRI, MON, TUE);

    private static CreateLeaveRequestRequest req(LocalDate start, LocalDate end) {
        CreateLeaveRequestRequest r = new CreateLeaveRequestRequest();
        r.setLeaveTypeCode("PAID");
        r.setStartDate(start);
        r.setEndDate(end);
        r.setReason("Family function");
        return r;
    }

    private static String describe(CreateLeaveRequestRequest p) {
        String s = p.getStartDate() + (p.getEndDate().equals(p.getStartDate()) ? "" : ".." + p.getEndDate());
        if (p.isHalfDay()) s += " " + p.getHalfDaySession();
        if (p.getStartSession() != null) s += " from " + p.getStartSession();
        if (p.getEndSession() != null) s += " to " + p.getEndSession();
        return s;
    }

    @Test
    void cutsGoDateByDate_halfThenWhole_theRestFromMiddayOrTheNextWorkingDate() {
        List<LeaveSplit.Cut> cuts = LeaveSplit.cuts(req(FRI, TUE), WORKING, true);
        List<String> seen = cuts.stream().map(c -> describe(c.first()) + " | " + describe(c.second())).toList();
        assertEquals(List.of(
                "2026-12-11 FIRST_HALF | 2026-12-11..2026-12-15 from SECOND_HALF",
                "2026-12-11 | 2026-12-14..2026-12-15",            // not from Saturday: the next working date
                "2026-12-11..2026-12-14 to FIRST_HALF | 2026-12-14..2026-12-15 from SECOND_HALF",
                "2026-12-11..2026-12-14 | 2026-12-15",
                "2026-12-11..2026-12-15 to FIRST_HALF | 2026-12-15 SECOND_HALF"), seen);
        cuts.forEach(c -> assertEquals("Family function", c.second().getReason()));
    }

    @Test
    void withoutHalfDays_onlyWholeDates() {
        List<LeaveSplit.Cut> cuts = LeaveSplit.cuts(req(FRI, TUE), WORKING, false);
        assertEquals(2, cuts.size());
        cuts.forEach(c -> {
            assertFalse(c.first().isHalfDay());
            assertNull(c.first().getEndSession());
            assertNull(c.second().getStartSession());
        });
    }

    @Test
    void aRangeThatAlreadyStartsOrEndsAtMidday_isNeverCutInsideThatHalf() {
        CreateLeaveRequestRequest r = req(FRI, TUE);
        r.setStartSession(LeaveHalfDaySession.SECOND_HALF);
        r.setEndSession(LeaveHalfDaySession.FIRST_HALF);
        List<LeaveSplit.Cut> cuts = LeaveSplit.cuts(r, WORKING, true);
        // Friday afternoon alone, then from Monday (keeping the Tuesday morning end).
        LeaveSplit.Cut firstCut = cuts.get(0);
        assertTrue(firstCut.first().isHalfDay());
        assertEquals(LeaveHalfDaySession.SECOND_HALF, firstCut.first().getHalfDaySession());
        assertEquals(MON, firstCut.second().getStartDate());
        assertEquals(LeaveHalfDaySession.FIRST_HALF, firstCut.second().getEndSession());
        // No cut at midday on Friday or Tuesday (those dates are already half).
        assertTrue(cuts.stream().noneMatch(c -> c.second().getStartDate().equals(FRI)));
        assertTrue(cuts.stream().noneMatch(c -> TUE.equals(c.first().getEndDate()) && c.first().getEndSession() != null
                && c.second().getStartDate().equals(TUE)));
    }

    @Test
    void oneWholeDate_cutsIntoItsTwoHalves() {
        List<LeaveSplit.Cut> cuts = LeaveSplit.cuts(req(FRI, FRI), List.of(FRI), true);
        assertEquals(1, cuts.size());
        assertEquals("2026-12-11 FIRST_HALF", describe(cuts.get(0).first()));
        assertEquals("2026-12-11 SECOND_HALF", describe(cuts.get(0).second()));
    }

    @Test
    void halfDays_quarterDays_andHours_areNotCut() {
        CreateLeaveRequestRequest half = req(FRI, FRI);
        half.setHalfDay(true);
        half.setHalfDaySession(LeaveHalfDaySession.FIRST_HALF);
        assertTrue(LeaveSplit.cuts(half, List.of(FRI), true).isEmpty());
        CreateLeaveRequestRequest quarter = req(FRI, FRI);
        quarter.setQuarterDay(true);
        assertTrue(LeaveSplit.cuts(quarter, List.of(FRI), true).isEmpty());
        CreateLeaveRequestRequest hours = req(FRI, FRI);
        hours.setHours(new BigDecimal("2"));
        assertTrue(LeaveSplit.cuts(hours, List.of(FRI), true).isEmpty());
    }
}
