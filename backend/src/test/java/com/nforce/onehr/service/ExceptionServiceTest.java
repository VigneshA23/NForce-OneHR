package com.nforce.onehr.service;

import com.nforce.onehr.security.SeedMatrix;
import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Pure Mockito unit tests, following the same isolation pattern as
 * LeaveServiceTest — no @SpringBootTest/H2 (the H2 test profile can't create
 * schema for citext-typed entities).
 */
@ExtendWith(MockitoExtension.class)
class ExceptionServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private AttendanceExceptionRepository attendanceExceptionRepository;
    @Mock private AttendanceRepository attendanceRepository;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private RegularizationRequestRepository regularizationRequestRepository;
    @Mock private AttendanceProperties attendanceProperties;
    @Mock private AttendancePenaltyEvaluationService attendancePenaltyEvaluationService;
    @Mock private EmailService emailService;
    @Mock private WorkingDayService workingDayService;
    @Mock private HolidayRepository holidayRepository;
    @Mock private PenalizationPolicyResolutionService penalizationPolicyResolutionService;
    @Mock private ExpectedWorkHoursService expectedWorkHoursService;
    @Mock private WorkHoursShortageCalculationService workHoursShortageCalculationService;
    @Mock private AttendancePolicyEngine attendancePolicyEngine;
    @Mock private AttendancePenaltyRepository attendancePenaltyRepository;
    @Mock private AttendancePenaltyService attendancePenaltyService;
    @Mock private ShiftVersionResolver shiftVersionResolver;
    @Mock private ShiftRepository shiftRepository;

    private ExceptionService exceptionService;

    private final UUID employeeId = UUID.randomUUID();
    private final UUID managerId = UUID.randomUUID();
    private final String employeeEmail = "employee@test.com";
    private final String managerEmail = "manager@test.com";
    private final String hrEmail = "hr@test.com";

    // Zone-matched to AttendanceProperties.getZone() ("Asia/Kolkata", stubbed below) — the service
    // computes "today" against that zone, not the JVM's default zone; using a plain LocalDate.now()
    // here made this test's "today" and the service's "today" disagree (and openToday/missingPunch
    // assertions flip) whenever the machine's local date and Kolkata's calendar date differ, e.g.
    // late evening in an zone west of Kolkata.
    private final LocalDate to = LocalDateTime.now(java.time.ZoneId.of("Asia/Kolkata")).toLocalDate();
    private final LocalDate from = to.minusDays(6);

    @BeforeEach
    void setUp() {
        lenient().when(attendanceProperties.getZone()).thenReturn("Asia/Kolkata");
        lenient().when(attendancePenaltyEvaluationService.evaluateWithDecision(any())).thenReturn(
                new AttendancePenaltyEvaluationService.Outcome(
                        com.nforce.onehr.dto.attendance.PolicyDecision.builder()
                                .type(com.nforce.onehr.dto.attendance.PolicyDecisionType.NO_MATCH).build(),
                        Optional.empty()));
        exceptionService = new ExceptionService(userRepository, employeeRepository, historyRepository,
                attendanceExceptionRepository, attendanceRepository, leaveRequestRepository,
                regularizationRequestRepository, attendanceProperties, emailService, attendancePenaltyEvaluationService,
                workingDayService, holidayRepository, penalizationPolicyResolutionService, expectedWorkHoursService,
                workHoursShortageCalculationService, attendancePolicyEngine, attendancePenaltyRepository,
                attendancePenaltyService, shiftVersionResolver, shiftRepository, SeedMatrix.permissionService(java.util.Map.of(
                        "CUSTOM_EXC_ADMIN", java.util.Map.of("exceptions:VIEW", "ALL", "attendance:VIEW", "ALL"),
                        "CUSTOM_ATT_TEAM", java.util.Map.of("attendance:VIEW", "TEAM"))), org.mockito.Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class),
                org.mockito.Mockito.mock(com.nforce.onehr.repository.AttendanceRequestRepository.class), org.mockito.Mockito.mock(AttendanceBreakCalculator.class), org.mockito.Mockito.mock(EarlyWarningService.class));
        // Default: employeeId is the only account holding the EMPLOYEE role — matches
        // EmployeeService.listEmployees()'s own definition of who counts as an employee.
        lenient().when(userRepository.findAttendancePolicySubjectIds()).thenReturn(Set.of(employeeId));
        // Default: the LATE_ARRIVAL/WORK_HOURS_SHORTAGE display paths resolve the record's own
        // snapshotted shiftId (resolveSnapshotShift) — stubWorkingDays() below gives that
        // employee a real Shift with the same id, so this just needs to resolve to *some*
        // ShiftVersion rather than throw. The exact start/end values don't matter to any
        // assertion here.
        lenient().when(shiftRepository.findById(any())).thenAnswer(inv -> Optional.of(Shift.builder().id(inv.getArgument(0)).build()));
        lenient().when(shiftVersionResolver.resolve(any(), any()))
                .thenReturn(ShiftVersion.builder().startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(18, 0)).build());
        lenient().when(leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                any(), anyString(), any(), any())).thenReturn(List.of());
        lenient().when(attendanceExceptionRepository.findByEmployeeUserIdInAndExceptionDateBetweenOrderByExceptionDateDescCreatedAtDesc(
                any(), any(), any())).thenReturn(List.of());
    }

    /**
     * Section 09/Gap-007: LATE_ARRIVAL and MISSING_PUNCH are now gated by
     * {@code WorkingDayService}'s working-day set, same as NO_ATTENDANCE/WORK_HOURS_SHORTAGE
     * already were. Call this from a test that needs {@code employeeId} to count as scheduled to
     * work on {@code workDates} — scoped per-test (not a class-wide default) since
     * {@code findAllByIdWithScheduleDetails} returning a non-empty list also feeds
     * {@code detectNoAttendanceAndShortage}'s own, unrelated NO_ATTENDANCE detection.
     */
    private void stubWorkingDays(LocalDate... workDates) {
        Shift shift = Shift.builder().id(UUID.randomUUID()).name(Shift.DEFAULT_SHIFT_NAME).active(true).build();
        when(employeeRepository.findAllByIdWithScheduleDetails(any()))
                .thenReturn(List.of(Employee.builder().userId(employeeId).shift(shift).build()));
        when(workingDayService.computeExpectedWorkingDaysBulk(anyList(), any(), any()))
                .thenReturn(java.util.Map.of(employeeId, com.nforce.onehr.dto.attendance.WorkingDaySchedule.builder()
                        .employeeUserId(employeeId).workingDates(Set.of(workDates)).build()));
    }

    private User userWithRole(String email, String roleCode, UUID id) {
        Role role = Role.builder().code(roleCode).build();
        return User.builder().id(id).email(email).roles(Set.of(role)).build();
    }

    @Test
    void hrAdmin_scopeIsExactlyEmployeeRoleAccounts() {
        UUID otherEmployeeId = UUID.randomUUID();
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));
        when(userRepository.findAttendancePolicySubjectIds()).thenReturn(Set.of(employeeId, otherEmployeeId));
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(anyList(), eq(from), eq(to)))
                .thenReturn(List.of());

        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verify(attendanceRepository).findByEmployeeUserIdInAndWorkDateBetween(
                argThat(ids -> ids.containsAll(List.of(employeeId, otherEmployeeId)) && ids.size() == 2),
                eq(from), eq(to));
    }

    @Test
    void manager_isScopedToDirectReports() {
        User manager = userWithRole(managerEmail, "MANAGER", managerId);
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(manager));
        when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(managerId))
                .thenReturn(List.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of());

        exceptionService.getExceptionsForCaller(managerEmail, from, to);

        verify(attendanceRepository).findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to);
    }

    @Test
    void manager_excludesDirectReportWhoIsNotAnEmployeeRoleAccount() {
        UUID managerDirectReportId = UUID.randomUUID(); // e.g. a matrixed sub-manager
        User manager = userWithRole(managerEmail, "MANAGER", managerId);
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(manager));
        // employeeRoleIds (from setUp) contains only employeeId, not managerDirectReportId
        when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(managerId)).thenReturn(List.of(
                EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build(),
                EmployeeManagerHistory.builder().employeeUserId(managerDirectReportId).managerUserId(managerId).build()));
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of());

        exceptionService.getExceptionsForCaller(managerEmail, from, to);

        verify(attendanceRepository).findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to);
        verify(attendanceRepository, never()).findByEmployeeUserIdInAndWorkDateBetween(
                argThat(ids -> ids.contains(managerDirectReportId)), any(), any());
    }

    // ── Permission migration (V234): scope comes from <module>:VIEW:ALL / :TEAM, not role codes.
    //    The dashboard checks exceptions:VIEW, the Penalties detection pass attendance:VIEW. ──

    @Test
    void superAdmin_scopeIsOrgWide_onBothPaths() {
        User sa = userWithRole(hrEmail, "SUPER_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(sa));
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(anyList(), eq(from), eq(to))).thenReturn(List.of());

        exceptionService.getExceptionsForCaller(hrEmail, from, to);
        exceptionService.detectForCaller(hrEmail, from, to);

        verify(attendanceRepository, times(2)).findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to);
        verify(historyRepository, never()).findByManagerUserIdAndEffectiveToIsNull(any());
    }

    @Test
    void customRoleWithViewAll_scopeIsOrgWide_likeHrAdmin() {
        User custom = userWithRole(hrEmail, "CUSTOM_EXC_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(custom));
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(anyList(), eq(from), eq(to))).thenReturn(List.of());

        exceptionService.getExceptionsForCaller(hrEmail, from, to);
        exceptionService.detectForCaller(hrEmail, from, to);

        verify(attendanceRepository, times(2)).findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to);
        verify(historyRepository, never()).findByManagerUserIdAndEffectiveToIsNull(any());
    }

    @Test
    void customRoleWithOnlyAttendanceViewTeam_detectsForItsTeam_butIsDeniedTheExceptionsDashboard() {
        User custom = userWithRole(managerEmail, "CUSTOM_ATT_TEAM", managerId);
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(custom));
        when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(managerId))
                .thenReturn(List.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to)).thenReturn(List.of());

        exceptionService.detectForCaller(managerEmail, from, to);
        verify(attendanceRepository).findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to);

        assertThrows(AccessDeniedException.class, () -> exceptionService.getExceptionsForCaller(managerEmail, from, to));
    }

    @Test
    void employee_isDeniedOnBothPaths() {
        User plain = userWithRole(employeeEmail, "EMPLOYEE", employeeId);
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(plain));

        assertThrows(AccessDeniedException.class, () -> exceptionService.detectForCaller(employeeEmail, from, to));
        assertThrows(AccessDeniedException.class, () -> exceptionService.getExceptionsForCaller(employeeEmail, from, to));
    }

    @Test
    void employeeWithNoRole_isDenied() {
        User plain = userWithRole(employeeEmail, "EMPLOYEE", employeeId);
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(plain));

        assertThrows(AccessDeniedException.class,
                () -> exceptionService.getExceptionsForCaller(employeeEmail, from, to));
    }

    @Test
    void lateArrival_isDetectedFromRealAttendanceData() {
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));

        Attendance lateRecord = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(LocalDate.now().minusDays(1))
                .checkInAt(LocalDateTime.now().minusDays(1).withHour(10).withMinute(0))
                .checkOutAt(LocalDateTime.now().minusDays(1).withHour(18).withMinute(0))
                .status("LATE").lateByMinutes(15)
                .build();
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of(lateRecord));
        when(attendanceExceptionRepository.findByEmployeeUserIdAndExceptionDateAndExceptionType(
                employeeId, lateRecord.getWorkDate(), ExceptionType.LATE_ARRIVAL)).thenReturn(Optional.empty());
        when(attendanceExceptionRepository.save(any(AttendanceException.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        stubWorkingDays(lateRecord.getWorkDate());

        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verify(attendanceExceptionRepository).save(argThat(exc ->
                exc.getExceptionType().equals(ExceptionType.LATE_ARRIVAL)
                        && exc.getMinutesLate().equals(15)));
    }

    @Test
    void lateArrival_suppressedOnAHolidayOrWeekOff_gap007() {
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));

        Attendance lateRecordOnWeekOff = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(LocalDate.now().minusDays(1))
                .checkInAt(LocalDateTime.now().minusDays(1).withHour(10).withMinute(0))
                .checkOutAt(LocalDateTime.now().minusDays(1).withHour(18).withMinute(0))
                .lateByMinutes(15)
                .build();
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of(lateRecordOnWeekOff));
        // Deliberately NOT included in the stubbed working-day set — this employee wasn't
        // scheduled to work this date at all (weekly off/holiday), so a punch that happens to
        // read as "late" against normal shift-start must not become a penalty candidate.
        stubWorkingDays();

        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verify(attendanceExceptionRepository, never()).save(argThat(exc -> exc.getExceptionType().equals(ExceptionType.LATE_ARRIVAL)));
    }

    /** Section 3: MISSING_PUNCH shares the exact same isWorkingDay gate LATE_ARRIVAL does — a
     * forgotten checkout on a day nobody was expected to work (holiday or weekly off) must never
     * become a penalty candidate either. */
    @Test
    void missingPunch_suppressedOnAHolidayOrWeekOff() {
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));

        Attendance missingPunchOnWeekOff = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(to.minusDays(1))
                .checkInAt(to.minusDays(1).atTime(9, 30))
                .checkOutAt(null)
                .lateByMinutes(0)
                .build();
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of(missingPunchOnWeekOff));
        // Deliberately NOT included in the stubbed working-day set — same gap007 reasoning as
        // lateArrival_suppressedOnAHolidayOrWeekOff_gap007 above.
        stubWorkingDays();

        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verify(attendanceExceptionRepository, never()).save(argThat(exc -> exc.getExceptionType().equals(ExceptionType.MISSING_PUNCH)));
    }

    @Test
    void missingPunch_isDetectedForPastDayWithNoCheckout_butNotForToday() {
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));

        Attendance missingPunchYesterday = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(to.minusDays(1))
                .checkInAt(to.minusDays(1).atTime(9, 30))
                .checkOutAt(null)
                .lateByMinutes(0)
                .build();
        Attendance openToday = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(to)
                .checkInAt(to.atTime(9, 30))
                .checkOutAt(null)
                .lateByMinutes(0)
                .build();
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of(missingPunchYesterday, openToday));
        when(attendanceExceptionRepository.findByEmployeeUserIdAndExceptionDateAndExceptionType(
                employeeId, missingPunchYesterday.getWorkDate(), ExceptionType.MISSING_PUNCH)).thenReturn(Optional.empty());
        when(attendanceExceptionRepository.save(any(AttendanceException.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        stubWorkingDays(missingPunchYesterday.getWorkDate());

        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verify(attendanceExceptionRepository, times(1)).save(any(AttendanceException.class));
        verify(attendanceExceptionRepository).save(argThat(exc ->
                exc.getExceptionType().equals(ExceptionType.MISSING_PUNCH)
                        && exc.getExceptionDate().equals(missingPunchYesterday.getWorkDate())));
    }

    /** The nightly run covers every role (so a Manager/HR/Super Admin is emailed about a missing
     * check-out too), but the Penalization Policy must still never be evaluated for them. */
    @Test
    void scheduledRun_detectsMissingPunchForNonEmployeeRole_butNeverEvaluatesAPenalty() {
        LocalDate day = to.minusDays(1);
        // managerId is not in findAttendancePolicySubjectIds() (only employeeId is) — i.e. a non-EMPLOYEE-only account.
        when(userRepository.findAllNonDeletedUserIds()).thenReturn(Set.of(managerId));
        Attendance missing = Attendance.builder().employeeUserId(managerId).workDate(day)
                .checkInAt(day.atTime(9, 30)).checkOutAt(null).lateByMinutes(0).build();
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(anyList(), any(), any()))
                .thenReturn(List.of(missing));
        Shift shift = Shift.builder().id(UUID.randomUUID()).name(Shift.DEFAULT_SHIFT_NAME).active(true).build();
        when(employeeRepository.findAllByIdWithScheduleDetails(any()))
                .thenReturn(List.of(Employee.builder().userId(managerId).shift(shift).build()));
        when(workingDayService.computeExpectedWorkingDaysBulk(anyList(), any(), any()))
                .thenReturn(java.util.Map.of(managerId, com.nforce.onehr.dto.attendance.WorkingDaySchedule.builder()
                        .employeeUserId(managerId).workingDates(Set.of(day)).build()));
        when(attendanceExceptionRepository.findByEmployeeUserIdAndExceptionDateAndExceptionType(
                managerId, day, ExceptionType.MISSING_PUNCH)).thenReturn(Optional.empty());
        when(attendanceExceptionRepository.save(any(AttendanceException.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        exceptionService.runScheduledPenaltyEvaluation(7);

        verify(attendanceExceptionRepository).save(argThat(exc ->
                exc.getExceptionType().equals(ExceptionType.MISSING_PUNCH) && exc.getEmployeeUserId().equals(managerId)));
        verifyNoInteractions(attendancePenaltyEvaluationService);
    }

    @Test
    void detection_upsertsExistingExceptionInstead_ofDuplicating() {
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));

        Attendance lateRecord = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(LocalDate.now().minusDays(1))
                .checkInAt(LocalDateTime.now().minusDays(1).withHour(10).withMinute(0))
                .checkOutAt(LocalDateTime.now().minusDays(1).withHour(18).withMinute(0))
                .status("LATE").lateByMinutes(30)
                .build();
        AttendanceException existing = AttendanceException.builder()
                .id(UUID.randomUUID())
                .employeeUserId(employeeId)
                .exceptionDate(lateRecord.getWorkDate())
                .exceptionType(ExceptionType.LATE_ARRIVAL)
                .minutesLate(10)
                .build();
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of(lateRecord));
        when(attendanceExceptionRepository.findByEmployeeUserIdAndExceptionDateAndExceptionType(
                employeeId, lateRecord.getWorkDate(), ExceptionType.LATE_ARRIVAL)).thenReturn(Optional.of(existing));
        when(attendanceExceptionRepository.save(any(AttendanceException.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        stubWorkingDays(lateRecord.getWorkDate());

        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verify(attendanceExceptionRepository, times(1)).save(argThat(exc ->
                exc.getId().equals(existing.getId()) && exc.getMinutesLate().equals(30)));
    }

    @Test
    void leaveAttendanceConflict_isDetectedWhenApprovedLeaveOverlapsAnAttendanceRecord() {
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));

        LocalDate conflictDate = LocalDate.now().minusDays(1);
        Attendance recordOnLeaveDay = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(conflictDate)
                .checkInAt(LocalDateTime.now().minusDays(1).withHour(9).withMinute(30))
                .checkOutAt(LocalDateTime.now().minusDays(1).withHour(18).withMinute(0))
                .lateByMinutes(0)
                .build();
        LeaveRequest approvedLeave = LeaveRequest.builder()
                .employeeUserId(employeeId)
                .startDate(conflictDate)
                .endDate(conflictDate)
                .status("APPROVED")
                .build();

        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of(recordOnLeaveDay));
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                List.of(employeeId), "APPROVED", to, from)).thenReturn(List.of(approvedLeave));
        when(attendanceExceptionRepository.findByEmployeeUserIdAndExceptionDateAndExceptionType(
                employeeId, conflictDate, ExceptionType.LEAVE_ATTENDANCE_CONFLICT)).thenReturn(Optional.empty());
        when(attendanceExceptionRepository.save(any(AttendanceException.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verify(attendanceExceptionRepository).save(argThat(exc ->
                exc.getExceptionType().equals(ExceptionType.LEAVE_ATTENDANCE_CONFLICT)
                        && exc.getExceptionDate().equals(conflictDate)));
    }

    @Test
    void leaveAttendanceConflict_notRaised_whenLeaveDoesNotCoverTheCheckInDay() {
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));

        LocalDate checkInDate = LocalDate.now().minusDays(1);
        LocalDate leaveDate = LocalDate.now().minusDays(3); // does not overlap checkInDate
        Attendance recordOutsideLeave = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(checkInDate)
                .checkInAt(LocalDateTime.now().minusDays(1).withHour(9).withMinute(30))
                .checkOutAt(LocalDateTime.now().minusDays(1).withHour(18).withMinute(0))
                .lateByMinutes(0)
                .build();
        LeaveRequest approvedLeave = LeaveRequest.builder()
                .employeeUserId(employeeId)
                .startDate(leaveDate)
                .endDate(leaveDate)
                .status("APPROVED")
                .build();

        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of(recordOutsideLeave));
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                List.of(employeeId), "APPROVED", to, from)).thenReturn(List.of(approvedLeave));

        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verify(attendanceExceptionRepository, never()).save(argThat(exc ->
                exc.getExceptionType().equals(ExceptionType.LEAVE_ATTENDANCE_CONFLICT)));
    }

    @Test
    void leaveAttendanceConflict_reDetection_emailsOnlyOnce() {
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));

        LocalDate conflictDate = LocalDate.now().minusDays(1);
        Attendance recordOnLeaveDay = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(conflictDate)
                .checkInAt(LocalDateTime.now().minusDays(1).withHour(9).withMinute(30))
                .checkOutAt(LocalDateTime.now().minusDays(1).withHour(18).withMinute(0))
                .lateByMinutes(0)
                .build();
        LeaveRequest approvedLeave = LeaveRequest.builder()
                .employeeUserId(employeeId)
                .startDate(conflictDate)
                .endDate(conflictDate)
                .status("APPROVED")
                .build();
        AttendanceException existing = AttendanceException.builder()
                .id(UUID.randomUUID())
                .employeeUserId(employeeId)
                .exceptionDate(conflictDate)
                .exceptionType(ExceptionType.LEAVE_ATTENDANCE_CONFLICT)
                .build();

        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of(recordOnLeaveDay));
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                List.of(employeeId), "APPROVED", to, from)).thenReturn(List.of(approvedLeave));
        when(attendanceExceptionRepository.findByEmployeeUserIdAndExceptionDateAndExceptionType(
                employeeId, conflictDate, ExceptionType.LEAVE_ATTENDANCE_CONFLICT)).thenReturn(Optional.of(existing));
        when(attendanceExceptionRepository.save(any(AttendanceException.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        exceptionService.getExceptionsForCaller(hrEmail, from, to);
        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verify(attendanceExceptionRepository, times(2)).save(argThat(exc ->
                exc.getExceptionType().equals(ExceptionType.LEAVE_ATTENDANCE_CONFLICT)));
    }

    @Test
    void leaveAttendanceConflict_detection_neverEmailsImmediately() {
        // The bug: this used to email the employee synchronously the instant an HR Admin/Manager's
        // dashboard load first detected the conflict — same-day, and once per admin who happened to
        // view the dashboard before the row existed yet. It must now only ever be detected here;
        // notifyUnnotifiedExceptions (the nightly job) is the sole place that emails it.
        User hr = userWithRole(hrEmail, "HR_ADMIN", UUID.randomUUID());
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(hr));

        LocalDate conflictDate = LocalDate.now().minusDays(1);
        Attendance recordOnLeaveDay = Attendance.builder()
                .employeeUserId(employeeId)
                .workDate(conflictDate)
                .checkInAt(LocalDateTime.now().minusDays(1).withHour(9).withMinute(30))
                .checkOutAt(LocalDateTime.now().minusDays(1).withHour(18).withMinute(0))
                .lateByMinutes(0)
                .build();
        LeaveRequest approvedLeave = LeaveRequest.builder()
                .employeeUserId(employeeId)
                .startDate(conflictDate)
                .endDate(conflictDate)
                .status("APPROVED")
                .build();

        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(List.of(employeeId), from, to))
                .thenReturn(List.of(recordOnLeaveDay));
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                List.of(employeeId), "APPROVED", to, from)).thenReturn(List.of(approvedLeave));
        when(attendanceExceptionRepository.findByEmployeeUserIdAndExceptionDateAndExceptionType(
                employeeId, conflictDate, ExceptionType.LEAVE_ATTENDANCE_CONFLICT)).thenReturn(Optional.empty());
        when(attendanceExceptionRepository.save(any(AttendanceException.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        exceptionService.getExceptionsForCaller(hrEmail, from, to);

        verifyNoInteractions(emailService);
    }

    private AttendanceException pendingMissingPunch(UUID forEmployee) {
        return AttendanceException.builder()
                .id(UUID.randomUUID())
                .employeeUserId(forEmployee)
                .exceptionDate(to)
                .exceptionType(ExceptionType.MISSING_PUNCH)
                .actualTime(LocalTime.of(9, 30))
                .build();
    }

    private void stubPending(AttendanceException... rows) {
        when(attendanceExceptionRepository.findByExceptionTypeInAndNotifiedAtIsNullAndExceptionDateGreaterThanEqual(
                argThat(types -> types.contains(ExceptionType.MISSING_PUNCH)), any()))
                .thenReturn(List.of(rows));
    }

    private Employee employeeWithEmail(UUID id, String email) {
        return Employee.builder().userId(id).user(User.builder().email(email).build()).fullName("Test Employee").build();
    }

    @Test
    void notifyUnnotifiedExceptions_emailsAPendingLeaveAttendanceConflict_exactlyOnce() {
        AttendanceException pending = AttendanceException.builder()
                .id(UUID.randomUUID())
                .employeeUserId(employeeId)
                .exceptionDate(to)
                .exceptionType(ExceptionType.LEAVE_ATTENDANCE_CONFLICT)
                .actualTime(LocalTime.of(9, 30))
                .build();
        when(attendanceExceptionRepository.findByExceptionTypeInAndNotifiedAtIsNullAndExceptionDateGreaterThanEqual(
                argThat(types -> types.contains(ExceptionType.LEAVE_ATTENDANCE_CONFLICT)), any()))
                .thenReturn(List.of(pending));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employeeWithEmail(employeeId, employeeEmail)));
        when(emailService.sendLeaveAttendanceConflictEmail(any(), any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(true));

        exceptionService.notifyUnnotifiedExceptions();

        verify(emailService, times(1)).sendLeaveAttendanceConflictEmail(
                eq(employeeEmail), any(), eq("Test Employee"), eq(to), eq(LocalTime.of(9, 30)));
        assertNotNull(pending.getNotifiedAt());
    }

    @Test
    void notifyUnnotifiedExceptions_failedSend_isNotStamped_soNextRunRetries() {
        AttendanceException pending = pendingMissingPunch(employeeId);
        stubPending(pending);
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employeeWithEmail(employeeId, employeeEmail)));
        when(emailService.sendMissingPunchEmail(any(), any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(false));

        exceptionService.notifyUnnotifiedExceptions();

        assertNull(pending.getNotifiedAt(), "a send the provider refused must stay pending so it is retried");
        verify(attendanceExceptionRepository, never()).save(any(AttendanceException.class));
    }

    @Test
    void notifyUnnotifiedExceptions_oneFailingRow_doesNotBlockTheOthers() {
        UUID brokenId = UUID.randomUUID();
        AttendanceException broken = pendingMissingPunch(brokenId);
        AttendanceException good = pendingMissingPunch(employeeId);
        stubPending(broken, good);
        when(employeeRepository.findById(brokenId)).thenThrow(new IllegalStateException("boom"));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employeeWithEmail(employeeId, employeeEmail)));
        when(emailService.sendMissingPunchEmail(any(), any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(true));

        exceptionService.notifyUnnotifiedExceptions();

        assertNull(broken.getNotifiedAt());
        assertNotNull(good.getNotifiedAt(), "the healthy row must still be emailed and stamped");
    }

    @Test
    void notifyUnnotifiedExceptions_nothingToEmail_isStampedSoItDoesNotRetryForever() {
        AttendanceException pending = pendingMissingPunch(employeeId);
        stubPending(pending);
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.empty());

        exceptionService.notifyUnnotifiedExceptions();

        assertNotNull(pending.getNotifiedAt());
        verifyNoInteractions(emailService);
    }

    // ── Gap-033: reevaluateAndReverseIfInvalid must reverse ONLY the invalidated type ──────────

    @Test
    void reevaluateAndReverseIfInvalid_correctionFixesLateness_shortagePenaltyOfDifferentTypePreserved() {
        LocalDate date = to;
        UUID actorId = UUID.randomUUID();
        AttendancePenalty latePenalty = AttendancePenalty.builder().id(UUID.randomUUID())
                .employeeUserId(employeeId).incidentDate(date).discrepancyType(ExceptionType.LATE_ARRIVAL)
                .status(AttendancePenaltyStatus.PENDING_REVIEW).build();
        AttendancePenalty shortagePenalty = AttendancePenalty.builder().id(UUID.randomUUID())
                .employeeUserId(employeeId).incidentDate(date).discrepancyType(ExceptionType.WORK_HOURS_SHORTAGE)
                .status(AttendancePenaltyStatus.PENDING_REVIEW).build();
        when(attendancePenaltyRepository.findByEmployeeUserIdAndIncidentDate(employeeId, date))
                .thenReturn(List.of(latePenalty, shortagePenalty));
        Employee employee = Employee.builder().userId(employeeId).build();
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee));
        when(workingDayService.computeExpectedWorkingDays(employee, date, date))
                .thenReturn(com.nforce.onehr.dto.attendance.WorkingDaySchedule.builder()
                        .employeeUserId(employeeId).workingDates(Set.of(date)).build());
        // Corrected by the regularization: no longer late, but still short on total hours.
        Attendance corrected = Attendance.builder().employeeUserId(employeeId).workDate(date)
                .checkInAt(date.atTime(9, 30)).checkOutAt(date.atTime(14, 0))
                .workedMinutes(270).lateByMinutes(0).build();
        when(attendanceRepository.findByEmployeeUserIdAndWorkDate(employeeId, date)).thenReturn(Optional.of(corrected));
        PenalizationPolicyVersion version = PenalizationPolicyVersion.builder().id(UUID.randomUUID()).build();
        when(penalizationPolicyResolutionService.resolveEffectiveVersionForEmployee(employee, date)).thenReturn(version);
        when(expectedWorkHoursService.adjustedExpectedMinutes(employee, date)).thenReturn(480L); // 270 < 480 — still short
        when(attendancePolicyEngine.evaluate(any())).thenReturn(
                com.nforce.onehr.dto.attendance.PolicyDecision.builder()
                        .type(com.nforce.onehr.dto.attendance.PolicyDecisionType.APPLY_PENALTY).build());

        exceptionService.reevaluateAndReverseIfInvalid(employeeId, date, ExceptionService.REGULARIZATION_REEVALUATION_TYPES,
                actorId, "Attendance corrected", "ATTENDANCE_PENALTY_REVERSED");

        verify(attendancePenaltyService).reverseIfActive(latePenalty.getId(), actorId, "Attendance corrected", "ATTENDANCE_PENALTY_REVERSED");
        verify(attendancePenaltyService, never()).reverseIfActive(eq(shortagePenalty.getId()), any(), any(), any());
    }

    @Test
    void reevaluateAndReverseIfInvalid_dateNoLongerAWorkingDay_reversesEveryCandidateType() {
        // Simulates a full/half-day leave approved AFTER a penalty already exists: the date drops
        // out of the working-day schedule entirely, so every candidate type must be reversed
        // regardless of its own per-type fact check.
        LocalDate date = to;
        UUID actorId = UUID.randomUUID();
        AttendancePenalty shortagePenalty = AttendancePenalty.builder().id(UUID.randomUUID())
                .employeeUserId(employeeId).incidentDate(date).discrepancyType(ExceptionType.WORK_HOURS_SHORTAGE)
                .status(AttendancePenaltyStatus.PENDING_REVIEW).build();
        when(attendancePenaltyRepository.findByEmployeeUserIdAndIncidentDate(employeeId, date))
                .thenReturn(List.of(shortagePenalty));
        Employee employee = Employee.builder().userId(employeeId).build();
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee));
        // Empty working-dates set — the newly-approved leave removed this date entirely.
        when(workingDayService.computeExpectedWorkingDays(employee, date, date))
                .thenReturn(com.nforce.onehr.dto.attendance.WorkingDaySchedule.builder()
                        .employeeUserId(employeeId).workingDates(Set.of()).build());

        exceptionService.reevaluateAndReverseIfInvalid(employeeId, date, ExceptionService.LEAVE_REEVALUATION_TYPES,
                actorId, "Leave approved", "ATTENDANCE_PENALTY_REVERSED");

        verify(attendancePenaltyService).reverseIfActive(shortagePenalty.getId(), actorId, "Leave approved", "ATTENDANCE_PENALTY_REVERSED");
        // The day being non-working is decisive on its own — the engine/per-type fact check must
        // never even need to run.
        verifyNoInteractions(attendancePolicyEngine);
    }

    // ── reevaluateForLeaveChange: leave added reduces/reverses, leave removed puts back ──────────

    private AttendancePenalty noAttendancePenalty(LocalDate date, String status, String days, String beforeLeave) {
        return AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(employeeId).incidentDate(date)
                .discrepancyType(ExceptionType.NO_ATTENDANCE).status(status)
                .deductionDays(new java.math.BigDecimal(days))
                .deductionDaysBeforeLeave(beforeLeave == null ? null : new java.math.BigDecimal(beforeLeave)).build();
    }

    /** Stubs the day: working day / only partly on leave / fully on leave, no punches, and what the engine charges. */
    private Employee stubLeaveDay(LocalDate date, AttendancePenalty penalty, String dayKind, String engineDays) {
        when(attendancePenaltyRepository.findByEmployeeUserIdAndIncidentDate(employeeId, date)).thenReturn(List.of(penalty));
        Employee employee = Employee.builder().userId(employeeId).build();
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee));
        var schedule = com.nforce.onehr.dto.attendance.WorkingDaySchedule.builder().employeeUserId(employeeId);
        if ("working".equals(dayKind)) schedule.workingDates(Set.of(date));
        if ("partial".equals(dayKind)) schedule.partialLeaveDates(Set.of(date));
        when(workingDayService.computeExpectedWorkingDays(employee, date, date)).thenReturn(schedule.build());
        lenient().when(attendanceRepository.findByEmployeeUserIdAndWorkDate(employeeId, date)).thenReturn(Optional.empty());
        if (engineDays != null) {
            lenient().when(attendancePolicyEngine.evaluate(any())).thenReturn(com.nforce.onehr.dto.attendance.PolicyDecision.builder()
                    .type(com.nforce.onehr.dto.attendance.PolicyDecisionType.APPLY_PENALTY)
                    .deductionDays(new java.math.BigDecimal(engineDays)).build());
        }
        return employee;
    }

    @Test
    void reevaluateForLeaveChange_fullDayLeaveApproved_reversesRememberingTheAmount() {
        LocalDate date = to;
        UUID actorId = UUID.randomUUID();
        AttendancePenalty p = noAttendancePenalty(date, AttendancePenaltyStatus.PENDING_REVIEW, "1.00", null);
        stubLeaveDay(date, p, "leave", null);

        exceptionService.reevaluateForLeaveChange(employeeId, date, actorId, "Leave approved for x");

        verify(attendancePenaltyService).reverseForLeave(p.getId(), actorId, "Leave approved for x");
        verify(attendancePenaltyService, never()).reverseIfActive(any(), any(), any(), any());
    }

    @Test
    void reevaluateForLeaveChange_halfDayLeaveApproved_reducesToTheUncoveredHalf() {
        LocalDate date = to;
        UUID actorId = UUID.randomUUID();
        AttendancePenalty p = noAttendancePenalty(date, AttendancePenaltyStatus.PENDING_REVIEW, "1.00", null);
        stubLeaveDay(date, p, "partial", "0.50");

        exceptionService.reevaluateForLeaveChange(employeeId, date, actorId, "Leave approved for x");

        verify(attendancePenaltyService).reduceIfActive(p.getId(), new java.math.BigDecimal("0.50"), actorId, "Leave approved for x");
        verify(attendancePenaltyService, never()).restoreAfterLeave(any(), any(), any(), any());
    }

    @Test
    void reevaluateForLeaveChange_halfDayLeaveCancelled_putsTheReducedPenaltyBackUp() {
        LocalDate date = to;
        UUID actorId = UUID.randomUUID();
        AttendancePenalty p = noAttendancePenalty(date, AttendancePenaltyStatus.PENDING_REVIEW, "0.50", "1.00");
        stubLeaveDay(date, p, "working", "1.00");

        exceptionService.reevaluateForLeaveChange(employeeId, date, actorId, "Leave cancelled for x");

        verify(attendancePenaltyService).restoreAfterLeave(p.getId(), new java.math.BigDecimal("1.00"), actorId, "Leave cancelled for x");
        verify(attendancePenaltyService, never()).reduceIfActive(any(), any(), any(), any());
    }

    @Test
    void reevaluateForLeaveChange_fullDayLeaveCancelled_putsTheReversedPenaltyBack() {
        LocalDate date = to;
        UUID actorId = UUID.randomUUID();
        AttendancePenalty p = noAttendancePenalty(date, AttendancePenaltyStatus.REVERSED, "1.00", "1.00");
        stubLeaveDay(date, p, "working", "1.00");

        exceptionService.reevaluateForLeaveChange(employeeId, date, actorId, "Leave cancelled for x");

        verify(attendancePenaltyService).restoreAfterLeave(p.getId(), new java.math.BigDecimal("1.00"), actorId, "Leave cancelled for x");
    }

    @Test
    void reevaluateForLeaveChange_leaveCancelledButDayRegularizedMeanwhile_staysReversed() {
        LocalDate date = to;
        UUID actorId = UUID.randomUUID();
        AttendancePenalty p = noAttendancePenalty(date, AttendancePenaltyStatus.REVERSED, "1.00", "1.00");
        stubLeaveDay(date, p, "working", "1.00");
        // The regularization recorded attendance for the day: No Attendance no longer holds.
        when(attendanceRepository.findByEmployeeUserIdAndWorkDate(employeeId, date)).thenReturn(Optional.of(
                Attendance.builder().employeeUserId(employeeId).workDate(date).checkInAt(date.atTime(9, 0)).build()));

        exceptionService.reevaluateForLeaveChange(employeeId, date, actorId, "Leave cancelled for x");

        verify(attendancePenaltyService, never()).restoreAfterLeave(any(), any(), any(), any());
        verify(attendancePenaltyService, never()).reverseForLeave(any(), any(), any());
    }
}
