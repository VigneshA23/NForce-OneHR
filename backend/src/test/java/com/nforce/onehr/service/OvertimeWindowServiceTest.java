package com.nforce.onehr.service;

import com.nforce.onehr.dto.attendance.OvertimeWindowResponse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeShiftAssignment;
import com.nforce.onehr.entity.Shift;
import com.nforce.onehr.entity.ShiftVersion;
import com.nforce.onehr.repository.EmployeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

/** Overtime for a day can be requested once that day's shift has ended, never for a day still to come. */
@ExtendWith(MockitoExtension.class)
class OvertimeWindowServiceTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);
    private static final LocalDate YESTERDAY = TODAY.minusDays(1);

    @Mock private EmployeeRepository employeeRepository;
    @Mock private AttendanceRulesService attendanceRulesService;
    @Mock private EmployeeShiftAssignmentResolver assignments;
    @Mock private ShiftVersionResolver versions;
    @Mock private WorkingDayService workingDays;

    private final UUID employeeId = UUID.randomUUID();
    private final Shift shift = Shift.builder().id(UUID.randomUUID()).name("General").build();

    @BeforeEach
    void setUp() {
        lenient().when(employeeRepository.findById(employeeId))
                .thenReturn(Optional.of(Employee.builder().userId(employeeId).build()));
        lenient().when(attendanceRulesService.resolveEmployeeZoneId(any())).thenReturn(IST);
        lenient().when(workingDays.isWorkingDay(any(), any())).thenReturn(true);
        lenient().when(assignments.resolveIfPresent(eq(employeeId), any()))
                .thenReturn(Optional.of(EmployeeShiftAssignment.builder().employeeUserId(employeeId).shift(shift).build()));
        shiftHours("09:30", "18:30");
    }

    private void shiftHours(String start, String end) {
        lenient().when(versions.resolveIfPresent(eq(shift), any())).thenReturn(Optional.of(ShiftVersion.builder()
                .startTime(LocalTime.parse(start)).endTime(LocalTime.parse(end)).build()));
    }

    private OvertimeWindowService at(String time) {
        Clock clock = Clock.fixed(TODAY.atTime(LocalTime.parse(time)).atZone(IST).toInstant(), ZoneId.of("UTC"));
        return new OvertimeWindowService(employeeRepository, attendanceRulesService, assignments, versions, workingDays, clock);
    }

    private String refusal(String time, LocalDate day) {
        return assertThrows(IllegalArgumentException.class, () -> at(time).assertOpen(employeeId, day)).getMessage();
    }

    @Test
    void today_isRefusedUntilTheShiftEnds() {
        assertEquals("You can request overtime for today after your shift ends at 6:30 PM.", refusal("18:29", TODAY));
        assertDoesNotThrow(() -> at("18:30").assertOpen(employeeId, TODAY));
    }

    @Test
    void theEmployeesOwnTimeZoneDecides_notTheServers() {
        // 02:00 on the 24th in India is still the 23rd in UTC: today is the 24th, and yesterday's shift is over.
        assertEquals(TODAY, at("02:00").window(employeeId).today());
        assertDoesNotThrow(() -> at("02:00").assertOpen(employeeId, YESTERDAY));
    }

    @Test
    void futureDatesAreRefused_evenWithoutAShift() {
        lenient().when(assignments.resolveIfPresent(eq(employeeId), any())).thenReturn(Optional.empty());
        assertEquals("Overtime cannot be requested for a future date", refusal("23:00", TODAY.plusDays(1)));
    }

    @Test
    void nightShift_endsTheNextMorning() {
        shiftHours("21:00", "06:00");
        assertEquals("You can request overtime for today after your shift ends at 6:00 AM on 25 Dec 2026.", refusal("23:00", TODAY));
        assertEquals("You can request overtime for 23 Dec 2026 after your shift ends at 6:00 AM.", refusal("05:00", YESTERDAY));
        assertDoesNotThrow(() -> at("06:00").assertOpen(employeeId, YESTERDAY));
    }

    @Test
    void offDaysAndDaysWithoutAShift_areOpenAllDay() {
        lenient().when(workingDays.isWorkingDay(any(), eq(TODAY))).thenReturn(false);
        assertDoesNotThrow(() -> at("10:00").assertOpen(employeeId, TODAY));

        lenient().when(workingDays.isWorkingDay(any(), eq(TODAY))).thenReturn(true);
        lenient().when(assignments.resolveIfPresent(eq(employeeId), any())).thenReturn(Optional.empty());
        assertDoesNotThrow(() -> at("10:00").assertOpen(employeeId, TODAY));
    }

    @Test
    void window_listsTheDaysStillWaiting() {
        assertEquals(new OvertimeWindowResponse(TODAY, List.of(
                new OvertimeWindowResponse.Waiting(TODAY, LocalDateTime.of(2026, 12, 24, 18, 30)))), at("10:00").window(employeeId));
        assertEquals(List.of(), at("19:00").window(employeeId).waiting());
    }
}
