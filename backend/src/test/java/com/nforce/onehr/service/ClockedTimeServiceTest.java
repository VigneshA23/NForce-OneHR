package com.nforce.onehr.service;

import com.nforce.onehr.entity.Attendance;
import com.nforce.onehr.entity.AttendancePunch;
import com.nforce.onehr.entity.ShiftVersion;
import com.nforce.onehr.entity.WebClockInRequest;
import com.nforce.onehr.repository.AttendancePunchRepository;
import com.nforce.onehr.repository.WebClockInRequestRepository;
import com.nforce.onehr.service.ClockedTimeService.ClockedTime;
import com.nforce.onehr.service.ClockedTimeService.Session;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Time clocked before and after the shift end, which working-day overtime is worked out from. */
class ClockedTimeServiceTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 7);
    /** 09:00-18:00 with a 60-minute break: 480 scheduled minutes. */
    private static final ShiftVersion DAY_SHIFT = shift("09:00", "18:00");
    private static final int SCHEDULED = 480;

    private static ShiftVersion shift(String start, String end) {
        return ShiftVersion.builder().startTime(LocalTime.parse(start)).endTime(LocalTime.parse(end)).breakMinutes(60).build();
    }

    private static LocalDateTime at(String time) {
        return DAY.atTime(LocalTime.parse(time));
    }

    private static LocalDateTime nextDay(String time) {
        return DAY.plusDays(1).atTime(LocalTime.parse(time));
    }

    private static Attendance day(LocalDateTime in, LocalDateTime out, Integer storedWorked) {
        return Attendance.builder().id(UUID.randomUUID()).employeeUserId(UUID.randomUUID()).workDate(DAY)
                .checkInAt(in).checkOutAt(out).workedMinutes(storedWorked).build();
    }

    private static ClockedTime split(ShiftVersion shift, Session... sessions) {
        return ClockedTimeService.split(day(sessions[0].start(), sessions[sessions.length - 1].end(), 1), List.of(sessions), shift);
    }

    @Test
    void timeAfterTheShiftEndsIsExtra() {
        ClockedTime t = split(DAY_SHIFT, new Session(at("09:00"), at("13:00")), new Session(at("14:00"), at("20:15")));
        assertEquals(480, t.beforeShiftEnd());
        assertEquals(135, t.afterShiftEnd());
        assertEquals(135, t.extraMinutes(SCHEDULED));
        assertEquals(615, t.total());
    }

    @Test
    void leavingAtOrBeforeShiftEndGivesNothing() {
        assertEquals(0, split(DAY_SHIFT, new Session(at("09:00"), at("13:00")), new Session(at("14:00"), at("18:00"))).extraMinutes(SCHEDULED));
        assertEquals(0, split(DAY_SHIFT, new Session(at("10:00"), at("16:00"))).extraMinutes(SCHEDULED));
    }

    @Test
    void breaksTakenAfterTheShiftEndsAreNotCounted() {
        ClockedTime t = split(DAY_SHIFT, new Session(at("09:00"), at("13:00")), new Session(at("14:00"), at("18:30")),
                new Session(at("19:30"), at("21:00")));
        assertEquals(30 + 90, t.extraMinutes(SCHEDULED));
    }

    @Test
    void overnightShiftEndsOnTheNextDay() {
        ShiftVersion night = shift("22:00", "06:00");
        ClockedTime t = split(night, new Session(at("22:00"), nextDay("02:00")), new Session(nextDay("03:00"), nextDay("08:00")));
        assertEquals(120, t.afterShiftEnd());
        assertEquals(120, t.extraMinutes(420));
        // Clocking out after midnight but before the shift end is not extra time.
        assertEquals(0, split(night, new Session(at("22:00"), nextDay("04:00"))).afterShiftEnd());
    }

    @Test
    void timeBeforeTheShiftStillCountsOnlyBeyondTheScheduledHours() {
        ClockedTime t = split(DAY_SHIFT, new Session(at("08:00"), at("13:00")), new Session(at("14:00"), at("18:00")));
        assertEquals(60, t.extraMinutes(SCHEDULED));
    }

    @Test
    void overlappingNormalAndWebSessionsCountOnce() {
        ClockedTime t = split(DAY_SHIFT, new Session(at("09:00"), at("19:00")), new Session(at("18:30"), at("20:00")));
        assertEquals(120, t.afterShiftEnd());
    }

    @Test
    void aRegularizedDayUsesItsCorrectedTimesNotTheOldSessions() {
        Attendance day = day(at("09:00"), at("20:00"), 660);
        day.setSource("REGULARIZATION");
        ClockedTime t = ClockedTimeService.split(day, List.of(new Session(at("09:00"), at("23:00"))), DAY_SHIFT);
        assertEquals(120, t.afterShiftEnd());
        assertEquals(600, t.total()); // 11 hours less the standard break
    }

    @Test
    void aRowWithoutSessionsKeepsItsStoredTimeBeforeShiftEnd() {
        ClockedTime t = ClockedTimeService.split(day(at("09:00"), at("19:00"), 480), null, DAY_SHIFT);
        assertEquals(480, t.beforeShiftEnd());
        assertEquals(60, t.extraMinutes(SCHEDULED));
    }

    @Test
    void openAndSystemClosedSessionsNeverCount() {
        AttendancePunchRepository punches = mock(AttendancePunchRepository.class);
        WebClockInRequestRepository web = mock(WebClockInRequestRepository.class);
        Attendance day = day(at("09:00"), at("18:00"), 480);
        when(punches.findForEmployeesBetween(any(), any(), any())).thenReturn(List.of(
                AttendancePunch.builder().attendanceRecordId(day.getId()).checkInAt(at("09:00")).checkOutAt(at("18:00")).build(),
                // left open, then closed by the system when the next one opened
                AttendancePunch.builder().attendanceRecordId(day.getId()).checkInAt(at("18:10")).checkOutAt(at("21:00")).build(),
                AttendancePunch.builder().attendanceRecordId(day.getId()).checkInAt(at("21:00")).build()));
        when(web.findByEmployeeUserIdInAndWorkDateBetween(any(), any(), any())).thenReturn(List.of(
                // started after the shift, forgotten, auto-closed at the shift end: ends before it began
                WebClockInRequest.builder().employeeUserId(day.getEmployeeUserId()).workDate(DAY)
                        .requestedCheckIn(at("20:00")).checkedOutAt(at("18:00")).build(),
                WebClockInRequest.builder().employeeUserId(day.getEmployeeUserId()).workDate(DAY)
                        .requestedCheckIn(at("20:30")).build()));

        List<Session> kept = new ClockedTimeService(punches, web).closedSessions(List.of(day), DAY, DAY).get(day.getId());

        assertEquals(List.of(new Session(at("09:00"), at("18:00"))), kept);
        assertEquals(0, ClockedTimeService.split(day, kept, DAY_SHIFT).afterShiftEnd());
    }

    @Test
    void theStandardBreakIsTakenOffWhenNobodyClockedOutForIt() {
        ShiftVersion evening = shift("15:30", "00:30");
        ClockedTime t = split(evening, new Session(at("15:30"), nextDay("00:30")));
        assertEquals(480, t.total());
        assertEquals(0, t.extraMinutes(SCHEDULED));
        assertEquals(60, split(evening, new Session(at("15:30"), nextDay("01:30"))).extraMinutes(SCHEDULED));
    }

    @Test
    void onlyTheUntakenPartOfTheBreakIsDeductedAndAHalfDayLosesNothing() {
        assertEquals(480, split(DAY_SHIFT, new Session(at("09:00"), at("13:00")), new Session(at("13:20"), at("18:00"))).total());
        assertEquals(240, split(DAY_SHIFT, new Session(at("09:00"), at("13:00"))).total());
    }
}
