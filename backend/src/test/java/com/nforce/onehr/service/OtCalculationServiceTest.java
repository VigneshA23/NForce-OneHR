package com.nforce.onehr.service;

import com.nforce.onehr.dto.overtime.OtDtos.RunRequest;
import com.nforce.onehr.dto.overtime.OtDtos.RunResult;
import com.nforce.onehr.entity.Attendance;
import com.nforce.onehr.entity.CompOffSettings;
import com.nforce.onehr.entity.Department;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeCompensation;
import com.nforce.onehr.entity.EmployeeShiftAssignment;
import com.nforce.onehr.entity.OtCalculation;
import com.nforce.onehr.entity.OtRateRule;
import com.nforce.onehr.entity.OtSettings;
import com.nforce.onehr.entity.Shift;
import com.nforce.onehr.entity.ShiftVersion;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.service.ClockedTimeService.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The overtime run on a working day: time after the shift end counts, everything else stays as it was. */
@ExtendWith(MockitoExtension.class)
class OtCalculationServiceTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 9); // a Monday

    @Mock private AttendanceRepository attendanceRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeShiftAssignmentResolver shiftAssignmentResolver;
    @Mock private ShiftVersionResolver shiftVersionResolver;
    @Mock private WorkingDayService workingDayService;
    @Mock private WorkingDayService.WeeklyOffBatchResolver weeklyOff;
    @Mock private HolidayRepository holidayRepository;
    @Mock private EmployeeCompensationRepository compensationRepository;
    @Mock private OvertimeRequestRepository requestRepository;
    @Mock private OtCalculationRepository calculationRepository;
    @Mock private OtCalculationHistoryRepository historyRepository;
    @Mock private OtAdjustmentRepository adjustmentRepository;
    @Mock private OtConfigService configService;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private NotificationService notificationService;
    @Mock private CompOffPolicyService compOffPolicy;
    @Mock private CompOffService compOffService;
    @Mock private CompOffClaimRepository compOffClaimRepository;
    @Mock private ClockedTimeService clockedTimeService;
    @InjectMocks private OtCalculationService service;

    private final UUID employeeId = UUID.randomUUID();
    private Attendance day;

    @BeforeEach
    void setUp() {
        CompOffSettings policy = CompOffSettings.defaults();
        policy.setOvertimeEnabled(true);
        policy.setCompOffEnabled(false);
        when(compOffPolicy.settings()).thenReturn(policy);
        when(userRepository.findByEmail("hr@x.com")).thenReturn(Optional.of(User.builder().id(UUID.randomUUID()).build()));
        lenient().when(configService.settings()).thenReturn(OtSettings.builder().minOtMinutes(30).roundingMinutes(15)
                .workingDaysPerMonth(new BigDecimal("26")).maxRequestMinutes(720).build());
        lenient().when(configService.resolveRule(any(), any(), any(), any(), any())).thenReturn(Optional.of(
                OtRateRule.builder().id(UUID.randomUUID()).multiplier(new BigDecimal("1.5")).build()));
        lenient().when(employeeRepository.findAllByIdWithDepartment(any())).thenReturn(List.of(Employee.builder().userId(employeeId)
                .fullName("Emp").department(Department.builder().id(UUID.randomUUID()).build()).build()));
        lenient().when(workingDayService.weeklyOffDaysResolver(any())).thenReturn(weeklyOff);
        lenient().when(weeklyOff.offDaysOn(any(), any())).thenReturn(Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY));
        Shift shift = Shift.builder().id(UUID.randomUUID()).name("General").build();
        lenient().when(shiftAssignmentResolver.resolveIfPresent(any(), any()))
                .thenReturn(Optional.of(EmployeeShiftAssignment.builder().shift(shift).build()));
        lenient().when(shiftVersionResolver.resolveIfPresent(any(), any())).thenReturn(Optional.of(ShiftVersion.builder()
                .startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(18, 0)).breakMinutes(60).build()));
        lenient().when(compensationRepository.findByEmployeeIdAndEffectiveAt(any(), any()))
                .thenReturn(Optional.of(EmployeeCompensation.builder().ctc(new BigDecimal("2496000")).build())); // 1000 an hour
        lenient().when(calculationRepository.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    /** 09:00-13:00 and 14:00 to {@code out}; the stored worked time stops at the shift end, as attendance does. */
    private void worked(LocalDate date, LocalTime out) {
        day = Attendance.builder().id(UUID.randomUUID()).employeeUserId(employeeId).workDate(date)
                .checkInAt(date.atTime(9, 0)).checkOutAt(date.atTime(out)).workedMinutes(480).build();
        lenient().when(clockedTimeService.closedSessions(any(), any(), any())).thenReturn(Map.of(day.getId(), List.of(
                new Session(date.atTime(9, 0), date.atTime(13, 0)), new Session(date.atTime(14, 0), date.atTime(out)))));
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(any(), any(), any())).thenReturn(List.of(day));
    }

    private RunResult run(LocalDate date) {
        return service.run(new RunRequest(date, date, List.of(employeeId)), "hr@x.com");
    }

    private OtCalculation saved() {
        ArgumentCaptor<OtCalculation> c = ArgumentCaptor.forClass(OtCalculation.class);
        verify(calculationRepository).save(c.capture());
        return c.getValue();
    }

    @Test
    void clockingOutTwoHoursAfterTheShiftGivesTwoHoursOfOvertime() {
        worked(DAY, LocalTime.of(20, 0));

        assertEquals(1, run(DAY).created());

        OtCalculation calc = saved();
        assertEquals(120, calc.getOtMinutes());
        assertEquals(600, calc.getWorkedMinutes());
        assertEquals(480, calc.getScheduledMinutes());
        assertEquals(new BigDecimal("3000.00"), calc.getOtAmount()); // 2 h x 1000 x 1.5
        assertEquals(OtCalculation.CALCULATED, calc.getStatus()); // still needs HR approval
        assertEquals(480, day.getWorkedMinutes()); // attendance itself is not changed
    }

    @Test
    void theMinimumStillApplies() {
        worked(DAY, LocalTime.of(18, 29));
        assertEquals(0, run(DAY).created());
        verify(calculationRepository, never()).save(any());
    }

    @Test
    void aDayWithNoClockOutIsReportedAndNeverPaid() {
        worked(DAY, LocalTime.of(20, 0));
        day.setCheckOutAt(null);
        RunResult result = run(DAY);
        assertEquals(0, result.created());
        assertEquals("Missing check-out (incomplete attendance)", result.skipped().get(0).reason());
    }

    @Test
    void aWeeklyOffStillCountsTheStoredWorkedTime() {
        LocalDate saturday = DAY.plusDays(5);
        worked(saturday, LocalTime.of(20, 0));
        run(saturday);
        assertEquals(480, saved().getOtMinutes());
    }

    @Test
    void aDayAlreadyDecidedIsLeftAlone() {
        worked(DAY, LocalTime.of(20, 0));
        when(calculationRepository.findByEmployeeUserIdInAndWorkDateBetween(any(), any(), any())).thenReturn(List.of(
                OtCalculation.builder().employeeUserId(employeeId).workDate(DAY).otMinutes(30).status(OtCalculation.APPROVED).build()));
        assertEquals(1, run(DAY).unchanged());
        verify(calculationRepository, never()).save(any());
    }
}
