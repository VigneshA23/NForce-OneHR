package com.nforce.onehr.service;

import com.nforce.onehr.dto.CreateLeaveRequestRequest;
import com.nforce.onehr.entity.LeaveDurationType;
import com.nforce.onehr.entity.LeaveHalfDaySession;
import com.nforce.onehr.entity.LeaveRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two requests clash unless, on every shared date, one takes the first half and the other the second. */
class LeaveOverlapTest {

    private static final LocalDate D11 = LocalDate.of(2026, 12, 11);
    private static final LocalDate D15 = LocalDate.of(2026, 12, 15);

    private static LeaveRequest saved(LocalDate start, LocalDate end) {
        return LeaveRequest.builder().id(UUID.randomUUID()).startDate(start).endDate(end).status("PENDING").build();
    }

    private static LeaveRequest halfDay(LocalDate d, String session) {
        LeaveRequest r = saved(d, d);
        r.setHalfDay(true);
        r.setHalfDaySession(session);
        r.setDurationType(LeaveDurationType.HALF_DAY);
        return r;
    }

    private static CreateLeaveRequestRequest req(LocalDate start, LocalDate end) {
        CreateLeaveRequestRequest r = new CreateLeaveRequestRequest();
        r.setStartDate(start);
        r.setEndDate(end);
        return r;
    }

    private static boolean clash(LeaveRequest existing, CreateLeaveRequestRequest candidate) {
        return LeaveOverlap.conflictsWithAny(LeaveOverlap.Span.of(candidate), List.of(existing));
    }

    @Test
    void firstHalfThenARangeFromTheSecondHalfOfThatDate_doNotClash() {
        CreateLeaveRequestRequest rest = req(D11, D15);
        rest.setStartSession(LeaveHalfDaySession.SECOND_HALF);
        assertFalse(clash(halfDay(D11, LeaveHalfDaySession.FIRST_HALF), rest));
    }

    @Test
    void aRangeEndingAtMiddayThenTheSecondHalfOfThatDate_doNotClash() {
        LeaveRequest first = saved(D11.minusDays(2), D11);
        first.setEndSession(LeaveHalfDaySession.FIRST_HALF);
        CreateLeaveRequestRequest second = req(D11, D11);
        second.setHalfDay(true);
        second.setHalfDaySession(LeaveHalfDaySession.SECOND_HALF);
        assertFalse(clash(first, second));
    }

    @Test
    void theSameHalf_orAFullDay_orAnotherSharedDate_clash() {
        CreateLeaveRequestRequest sameHalf = req(D11, D11);
        sameHalf.setHalfDay(true);
        sameHalf.setHalfDaySession(LeaveHalfDaySession.FIRST_HALF);
        assertTrue(clash(halfDay(D11, LeaveHalfDaySession.FIRST_HALF), sameHalf));
        assertTrue(clash(halfDay(D11, LeaveHalfDaySession.FIRST_HALF), req(D11, D11)), "a full day takes both halves");
        // Opposite halves on the 11th, but both take the whole 12th.
        LeaveRequest first = saved(D11.minusDays(1), D11.plusDays(1));
        CreateLeaveRequestRequest rest = req(D11, D15);
        rest.setStartSession(LeaveHalfDaySession.SECOND_HALF);
        assertTrue(clash(first, rest));
        assertFalse(clash(saved(D11.minusDays(3), D11.minusDays(1)), req(D11, D15)), "no shared date");
    }

    @Test
    void hourlyOrQuarterDayLeave_takesTheWholeDate() {
        LeaveRequest hourly = saved(D11, D11);
        hourly.setDurationType(LeaveDurationType.HOURLY);
        CreateLeaveRequestRequest secondHalf = req(D11, D11);
        secondHalf.setHalfDay(true);
        secondHalf.setHalfDaySession(LeaveHalfDaySession.SECOND_HALF);
        assertTrue(clash(hourly, secondHalf));
        CreateLeaveRequestRequest quarter = req(D11, D11);
        quarter.setQuarterDay(true);
        assertTrue(clash(halfDay(D11, LeaveHalfDaySession.FIRST_HALF), quarter));
    }

    @Test
    void aSessionOnASingleDateRequestIsNotAHalfEdge() {
        // startSession only means "from midday" on a range; on one date without halfDay it is a full day.
        CreateLeaveRequestRequest single = req(D11, D11);
        single.setStartSession(LeaveHalfDaySession.SECOND_HALF);
        assertTrue(clash(halfDay(D11, LeaveHalfDaySession.FIRST_HALF), single));
    }

    @Test
    void cancelledDaysOfARequest_keepItsHalfOnlyOnItsOwnEdge() {
        LeaveRequest r = saved(D11, D15);
        r.setStartSession(LeaveHalfDaySession.SECOND_HALF);
        assertFalse(LeaveOverlap.conflicts(LeaveOverlap.Span.of(halfDay(D11, LeaveHalfDaySession.FIRST_HALF)),
                LeaveOverlap.Span.of(r, D11, D15)));
        assertTrue(LeaveOverlap.conflicts(LeaveOverlap.Span.of(halfDay(D11.plusDays(3), LeaveHalfDaySession.FIRST_HALF)),
                LeaveOverlap.Span.of(r, D11.plusDays(3), D15)), "the 14th was a full day of r");
    }

    @Test
    void onlyHalfOn_twoOppositeHalvesMakeAFullDay() {
        LeaveRequest morning = halfDay(D11, LeaveHalfDaySession.FIRST_HALF);
        LeaveRequest rest = saved(D11, D15);
        rest.setStartSession(LeaveHalfDaySession.SECOND_HALF);
        assertTrue(LeaveOverlap.onlyHalfOn(List.of(morning), D11));
        assertTrue(LeaveOverlap.onlyHalfOn(List.of(rest), D11));
        assertFalse(LeaveOverlap.onlyHalfOn(List.of(morning, rest), D11));
        assertFalse(LeaveOverlap.onlyHalfOn(List.of(rest), D11.plusDays(1)), "a full day of the range");
        LeaveRequest hourly = saved(D11, D11);
        hourly.setDurationType(LeaveDurationType.HOURLY);
        assertFalse(LeaveOverlap.onlyHalfOn(List.of(hourly), D11), "attendance treats hourly leave as not a half day");
    }
}
