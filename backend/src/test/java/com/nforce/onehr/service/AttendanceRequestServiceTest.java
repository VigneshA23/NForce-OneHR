package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.attendance.AttendanceRequestResponse;
import com.nforce.onehr.dto.attendance.CreateAttendanceRequest;
import com.nforce.onehr.dto.attendance.WfhRangeDtos;
import com.nforce.onehr.dto.attendance.WorkingDaySchedule;
import com.nforce.onehr.entity.AttendanceRequest;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Holiday;
import com.nforce.onehr.entity.Location;
import com.nforce.onehr.entity.WfhPolicy;
import com.nforce.onehr.repository.HolidayRepository;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AttendanceRequestRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Pure Mockito unit tests for Partial Day's monthly-hours cap (2h/month, spendable on any day(s)
 * within the month) and WFH's 2-day prior-notice rule. Both are hard limits enforced in submit()
 * — Partial Day's cap used to be advisory-only (see git history) but is now rejected outright,
 * same as WFH's monthly cap; getPartialDayBalance still reports usage-vs-cap for the UI's
 * "View Available Balance" display. Mirrors RegularizationServiceTest's isolation approach.
 */
@ExtendWith(MockitoExtension.class)
class AttendanceRequestServiceTest {

    @Mock private AttendanceRequestRepository requestRepository;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private UserRepository userRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private AttendanceProperties attendanceProps;
    @Mock private AuditService auditService;
    @Mock private NotificationService notificationService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private ExceptionService exceptionService;
    @Mock private WfhPolicyService wfhPolicyService;
    @Mock private HolidayRepository holidayRepository;
    @Mock private WorkingDayService workingDayService;
    @Mock private WfhAnchorService wfhAnchorService;
    @Mock private WfhBlackoutService wfhBlackoutService;
    // The real seed, plus custom roles: one granted attendance_requests:APPROVE at TEAM, one at
    // ALL, and one granted only an unrelated module's APPROVE.
    @Spy private EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService(Map.of(
            "CUSTOM_TEAM", Map.of("attendance_requests:APPROVE", "TEAM"),
            "CUSTOM_ALL", Map.of("attendance_requests:APPROVE", "ALL"),
            "CUSTOM_OTHER", Map.of("overtime:APPROVE", "ALL")));

    private AttendanceRequestService service;
    // WFH-01: the real rules, over mocked repositories, so the old behaviour tests prove the seeded default changes nothing.
    private WfhPolicy wfhPolicy;

    private final UUID employeeId = UUID.randomUUID();
    private final String employeeEmail = "employee@test.com";

    @BeforeEach
    void setUp() {
        Role employeeRole = Role.builder().id(1).code("EMPLOYEE").displayName("Employee").build();
        User employeeUser = User.builder().id(employeeId).email(employeeEmail).roles(Set.of(employeeRole)).build();
        lenient().when(userRepository.findByEmail(employeeEmail)).thenReturn(java.util.Optional.of(employeeUser));
        lenient().when(requestRepository.save(any(AttendanceRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        // toResponse() looks these up defensively — absent is fine, it degrades to nulls/"Unknown".
        lenient().when(employeeRepository.findById(any())).thenReturn(java.util.Optional.empty());
        lenient().when(userRepository.findById(any())).thenReturn(java.util.Optional.empty());
        lenient().when(attendanceProps.getZone()).thenReturn("Asia/Kolkata");
        wfhPolicy = WfhPolicy.legacyDefault();
        lenient().when(wfhPolicyService.effectivePolicyFor(any(), any())).thenReturn(wfhPolicy);
        lenient().when(wfhPolicyService.resolutionFor(any(), any()))
                .thenAnswer(inv -> new WfhPolicyResolver.Resolution(wfhPolicy, WfhPolicyResolver.SOURCE_DEFAULT, null));
        service = new AttendanceRequestService(requestRepository, historyRepository, userRepository, employeeRepository,
                attendanceProps, auditService, auditSnapshot, notificationService, effectivePermissionService, exceptionService,
                wfhPolicyService, new WfhRequestRules(requestRepository, holidayRepository, workingDayService),
                mock(com.nforce.onehr.service.revert.RevertJournal.class), mock(com.nforce.onehr.service.revert.PenaltyReversalTracker.class), wfhAnchorService, wfhBlackoutService);
    }

    private CreateAttendanceRequest partialDayRequest(LocalDate date, double hours) {
        return CreateAttendanceRequest.builder()
                .requestType("PARTIAL_DAY")
                .requestDate(date)
                .partialDayHours(BigDecimal.valueOf(hours))
                .partialDayMode("LATE_ARRIVE")
                .reason("test")
                .build();
    }

    private AttendanceRequest existing(LocalDate date, double hours, String status) {
        return existing(date, hours, "LATE_ARRIVE", status);
    }

    private AttendanceRequest existing(LocalDate date, double hours, String mode, String status) {
        return AttendanceRequest.builder()
                .id(UUID.randomUUID())
                .employeeUserId(employeeId)
                .requestType("PARTIAL_DAY")
                .requestDate(date)
                .partialDayHours(BigDecimal.valueOf(hours))
                .partialDayMode(mode)
                .status(status)
                .build();
    }

    @Test
    void allowsPartialDayRequestWithinTheAdvisoryAllowance() {
        AttendanceRequestResponse response = service.submit(partialDayRequest(LocalDate.of(2026, 8, 3), 2), employeeEmail);

        assertEquals(BigDecimal.valueOf(2.0), response.getPartialDayHours());
    }

    @Test
    void rejectsPartialDayRequestThatExceedsTheMonthlyCap() {
        // The 2h/month cap is a hard limit (see ATTENDANCE_POLICY: "not allowed to raise a
        // request for more than 120 minutes") — a single request larger than the whole cap is
        // rejected outright, not left for the approver to judge.
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 3), employeeEmail));
        assertTrue(ex.getMessage().contains("not allowed to raise a request for more than 120 minutes"));
    }

    @Test
    void rejectsAnUnrealisticallyLargePartialDayValue() {
        // Regression for the "Will Come Late By" field accepting values like 999999999999
        // minutes with no upper bound — the monthly cap check must reject it outright, the same
        // way it rejects any other over-cap request, regardless of magnitude.
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 999999999999.0), employeeEmail));
        assertTrue(ex.getMessage().contains("not allowed to raise a request for more than 120 minutes"));
    }

    @Test
    void rejectsZeroOrNegativePartialDayHours() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 0), employeeEmail));
        assertTrue(ex.getMessage().contains("greater than zero"));
    }

    @Test
    void wfhRequestsAreUnaffectedByThePartialDayAllowance() {
        CreateAttendanceRequest wfh = CreateAttendanceRequest.builder()
                .requestType("WFH")
                .requestDate(LocalDate.now().plusDays(10))
                .reason("test")
                .build();

        AttendanceRequestResponse response = service.submit(wfh, employeeEmail);

        assertNull(response.getPartialDayHours());
        // The same repository method backs both WFH's and Partial Day's monthly-cap lookup
        // (see wfhDaysUsedInMonth/partialDayHoursUsedInMonth) — it's called here for WFH's own
        // cap, just never with PARTIAL_DAY as the type.
        verify(requestRepository, never()).findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(any(), eq("PARTIAL_DAY"), any(), any());
    }

    // ---------------------------------------------------------------- WFH-01: configurable policy

    private LocalDate today() { return LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")); }

    private AttendanceRequest wfhOn(LocalDate date, String mode, String fraction, String status) {
        return AttendanceRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).requestType("WFH")
                .requestDate(date).partialDayMode(mode).wfhDayFraction(new BigDecimal(fraction)).status(status).build();
    }

    private void givenWfhUsed(AttendanceRequest... used) {
        lenient().when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(
                eq(employeeId), eq("WFH"), any(), any())).thenReturn(List.of(used));
    }

    private CreateAttendanceRequest wfh(LocalDate date, String mode) {
        return CreateAttendanceRequest.builder().requestType("WFH").requestDate(date).partialDayMode(mode).reason("test").build();
    }

    /** A date at least 10 days out on the given weekday, so notice never gets in the way. */
    private LocalDate next(java.time.DayOfWeek dow) {
        LocalDate d = today().plusDays(10);
        while (d.getDayOfWeek() != dow) d = d.plusDays(1);
        return d;
    }

    @Test
    void seededDefault_keepsTheOldMonthlyCapOfTwoDays() {
        LocalDate day = today().plusDays(10);
        givenWfhUsed(wfhOn(day.withDayOfMonth(1), "FULL_DAY", "1.00", "APPROVED"), wfhOn(day.withDayOfMonth(2), "FULL_DAY", "1.00", "PENDING"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(day, "FULL_DAY"), employeeEmail));

        assertTrue(ex.getMessage().contains("balance of 0 day(s) for this month"), ex.getMessage());
    }

    @Test
    void blankLimitsMeanUnlimited() {
        wfhPolicy.setLimitPerMonth(null);
        LocalDate day = today().plusDays(10);
        givenWfhUsed(wfhOn(day.withDayOfMonth(1), "FULL_DAY", "1.00", "APPROVED"), wfhOn(day.withDayOfMonth(2), "FULL_DAY", "1.00", "APPROVED"),
                wfhOn(day.withDayOfMonth(3), "FULL_DAY", "1.00", "APPROVED"));

        assertEquals("WFH", service.submit(wfh(day, "FULL_DAY"), employeeEmail).getRequestType());
    }

    @Test
    void weeklyLimit_isCheckedOverMondayToSunday() {
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setLimitPerWeek(new BigDecimal("1"));
        LocalDate monday = next(java.time.DayOfWeek.MONDAY);
        givenWfhUsed(wfhOn(monday, "FULL_DAY", "1.00", "APPROVED"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(monday.plusDays(2), "FULL_DAY"), employeeEmail));
        assertTrue(ex.getMessage().endsWith("for this week"), ex.getMessage());
        // the following week is a fresh count
        givenWfhUsed(wfhOn(monday, "FULL_DAY", "1.00", "APPROVED"));
        assertEquals("WFH", service.submit(wfh(monday.plusDays(7), "FULL_DAY"), employeeEmail).getRequestType());
    }

    @Test
    void yearlyLimit_isEnforced() {
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setLimitPerYear(new BigDecimal("1"));
        LocalDate day = today().plusDays(10);
        givenWfhUsed(wfhOn(day.withDayOfYear(5), "FULL_DAY", "1.00", "APPROVED"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(day, "FULL_DAY"), employeeEmail));
        assertTrue(ex.getMessage().endsWith("for this year"), ex.getMessage());
    }

    @Test
    void aHalfDayCountsAsHalfADay() {
        wfhPolicy.setLimitPerMonth(new BigDecimal("2"));
        LocalDate day = today().plusDays(10);
        givenWfhUsed(wfhOn(day.withDayOfMonth(1), "FULL_DAY", "1.00", "APPROVED"), wfhOn(day.withDayOfMonth(2), "FIRST_HALF", "0.50", "APPROVED"));

        assertEquals("WFH", service.submit(wfh(day, "SECOND_HALF"), employeeEmail).getRequestType(), "1.5 + 0.5 = 2 is within the limit");
        assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(day.plusDays(1), "FULL_DAY"), employeeEmail), "1.5 + 1 is over");
    }

    @Test
    void aRejectedRequestDoesNotCountTowardTheLimit() {
        LocalDate day = today().plusDays(10);
        givenWfhUsed(wfhOn(day.withDayOfMonth(1), "FULL_DAY", "1.00", "REJECTED"), wfhOn(day.withDayOfMonth(2), "FULL_DAY", "1.00", "REJECTED"));

        assertEquals("WFH", service.submit(wfh(day, "FULL_DAY"), employeeEmail).getRequestType());
    }

    @Test
    void noticeOfZero_allowsToday_andLongerNoticeIsEnforced() {
        wfhPolicy.setNoticeDays(0);
        assertEquals("WFH", service.submit(wfh(today(), "FULL_DAY"), employeeEmail).getRequestType());

        wfhPolicy.setNoticeDays(5);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(today().plusDays(4), "FULL_DAY"), employeeEmail));
        assertEquals("WFH request requires 5 day(s) of prior notice.", ex.getMessage());
        assertEquals("WFH", service.submit(wfh(today().plusDays(5), "FULL_DAY"), employeeEmail).getRequestType());
    }

    @Test
    void workingDayNotice_countsOnlyWorkingDays() {
        wfhPolicy.setNoticeDays(2);
        wfhPolicy.setNoticeDayType("WORKING");
        Employee emp = Employee.builder().userId(employeeId).build();
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(emp));
        LocalDate day = today().plusDays(3);
        // only one of the three days ahead is a working day: two working days of notice is not met
        when(workingDayService.computeExpectedWorkingDays(eq(emp), any(), eq(day)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of(day)).build());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(day, "FULL_DAY"), employeeEmail));
        assertEquals("WFH request requires 2 working day(s) of prior notice.", ex.getMessage());

        when(workingDayService.computeExpectedWorkingDays(eq(emp), any(), eq(day)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of(day.minusDays(1), day)).build());
        assertEquals("WFH", service.submit(wfh(day, "FULL_DAY"), employeeEmail).getRequestType());
    }

    @Test
    void backDatedWindow_allowsRecentPastDatesOnly() {
        wfhPolicy.setBackDatedDays(3);
        assertEquals("WFH", service.submit(wfh(today().minusDays(3), "FULL_DAY"), employeeEmail).getRequestType());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(today().minusDays(4), "FULL_DAY"), employeeEmail));
        assertEquals("A Work From Home request can be dated at most 3 day(s) back.", ex.getMessage());
    }

    @Test
    void backDatedZero_meansNoPastDates() {
        wfhPolicy.setNoticeDays(0);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(today().minusDays(1), "FULL_DAY"), employeeEmail));
        assertEquals("A Work From Home request cannot be dated in the past.", ex.getMessage());
    }

    @Test
    void disallowedDurationsAreRejected() {
        wfhPolicy.setAllowFirstHalf(false);
        wfhPolicy.setAllowSecondHalf(false);
        LocalDate day = today().plusDays(10);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(day, "FIRST_HALF"), employeeEmail));
        assertEquals("Your Work From Home policy does not allow a first half request.", ex.getMessage());
        assertEquals("WFH", service.submit(wfh(day, "FULL_DAY"), employeeEmail).getRequestType());
    }

    @Test
    void restrictedWeekday_isBlocked_otherDaysAreNot() {
        wfhPolicy.setRestrictedWeekdaySet(java.util.EnumSet.of(java.time.DayOfWeek.MONDAY));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(next(java.time.DayOfWeek.MONDAY), "FULL_DAY"), employeeEmail));
        assertEquals("Work From Home is not allowed on Mondays.", ex.getMessage());
        assertEquals("WFH", service.submit(wfh(next(java.time.DayOfWeek.TUESDAY), "FULL_DAY"), employeeEmail).getRequestType());
    }

    private void givenHolidayOn(LocalDate holiday) {
        Location location = Location.builder().id(UUID.randomUUID()).name("Hyderabad").build();
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(Employee.builder().userId(employeeId).location(location).build()));
        when(holidayRepository.findByLocation_IdInAndActiveTrue(any())).thenReturn(List.of(Holiday.builder().holidayDate(holiday).location(location).build()));
    }

    @Test
    void antiSandwich_blocksTheDayBeforeAndAfterAHoliday() {
        LocalDate holiday = today().plusDays(20);
        givenHolidayOn(holiday);
        wfhPolicy.setRestrictDayBeforeHoliday(true);
        wfhPolicy.setRestrictDayAfterHoliday(true);

        assertEquals("Work From Home is not allowed on the day before a holiday.",
                assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(holiday.minusDays(1), "FULL_DAY"), employeeEmail)).getMessage());
        assertEquals("Work From Home is not allowed on the day after a holiday.",
                assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(holiday.plusDays(1), "FULL_DAY"), employeeEmail)).getMessage());
        assertEquals("WFH", service.submit(wfh(holiday.plusDays(3), "FULL_DAY"), employeeEmail).getRequestType());
    }

    @Test
    void antiSandwich_eachSideIsIndependent() {
        LocalDate holiday = today().plusDays(20);
        givenHolidayOn(holiday);
        wfhPolicy.setRestrictDayBeforeHoliday(true); // only the day before

        assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(holiday.minusDays(1), "FULL_DAY"), employeeEmail));
        assertEquals("WFH", service.submit(wfh(holiday.plusDays(1), "FULL_DAY"), employeeEmail).getRequestType());
    }

    @Test
    void overLimit_allowWithJustification_needsAReason_andIsFlaggedToHr() {
        wfhPolicy.setOverLimitBehaviour(WfhPolicy.OVER_LIMIT_ALLOW_WITH_JUSTIFICATION);
        LocalDate day = today().plusDays(10);
        givenWfhUsed(wfhOn(day.withDayOfMonth(1), "FULL_DAY", "1.00", "APPROVED"), wfhOn(day.withDayOfMonth(2), "FULL_DAY", "1.00", "APPROVED"));
        UUID hrId = UUID.randomUUID();
        when(userRepository.findActiveHrAdminUserIds()).thenReturn(Set.of(hrId));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(day, "FULL_DAY"), employeeEmail));
        assertTrue(ex.getMessage().contains("Add a justification"), ex.getMessage());

        CreateAttendanceRequest withReason = wfh(day, "FULL_DAY");
        withReason.setOverLimitJustification("  Client site visit moved  ");
        AttendanceRequestResponse response = service.submit(withReason, employeeEmail);

        assertTrue(response.isOverLimit());
        assertEquals("Client site visit moved", response.getOverLimitJustification());
        assertEquals("PENDING", response.getStatus());
        verify(notificationService).send(eq(hrId), eq("ATTENDANCE"), eq("Work From Home over limit"), contains("Client site visit moved"), any());
    }

    @Test
    void withinLimits_theJustificationIsIgnoredAndNothingIsFlagged() {
        wfhPolicy.setOverLimitBehaviour(WfhPolicy.OVER_LIMIT_ALLOW_WITH_JUSTIFICATION);
        CreateAttendanceRequest r = wfh(today().plusDays(10), "FULL_DAY");
        r.setOverLimitJustification("not needed");

        AttendanceRequestResponse response = service.submit(r, employeeEmail);

        assertFalse(response.isOverLimit());
        assertNull(response.getOverLimitJustification());
    }

    @Test
    void autoApprove_approvesImmediately_andTellsTheEmployee() {
        wfhPolicy.setApprovalMode(WfhPolicy.APPROVAL_AUTO);

        AttendanceRequestResponse response = service.submit(wfh(today().plusDays(10), "FULL_DAY"), employeeEmail);

        assertEquals("APPROVED", response.getStatus());
        assertTrue(response.isAutoApproved());
        verify(notificationService).send(eq(employeeId), eq("ATTENDANCE_REQUEST_APPROVED"), any(), contains("approved automatically"), any());
    }

    @Test
    void autoApproveWithinLimits_approvesInsideTheLimit_butSendsAnOverLimitRequestToAManager() {
        wfhPolicy.setApprovalMode(WfhPolicy.APPROVAL_AUTO_WITHIN_LIMITS);
        wfhPolicy.setOverLimitBehaviour(WfhPolicy.OVER_LIMIT_ALLOW_WITH_JUSTIFICATION);
        LocalDate day = today().plusDays(10);

        assertEquals("APPROVED", service.submit(wfh(day, "FULL_DAY"), employeeEmail).getStatus());

        givenWfhUsed(wfhOn(day.withDayOfMonth(1), "FULL_DAY", "1.00", "APPROVED"), wfhOn(day.withDayOfMonth(2), "FULL_DAY", "1.00", "APPROVED"));
        CreateAttendanceRequest over = wfh(day.plusDays(1), "FULL_DAY");
        over.setOverLimitJustification("Urgent");
        AttendanceRequestResponse response = service.submit(over, employeeEmail);
        assertEquals("PENDING", response.getStatus());
        assertFalse(response.isAutoApproved());
        assertTrue(response.isOverLimit());
    }

    // WFH-02: the request is checked against the policy in effect on the day it is for.
    @Test
    void theRequestIsCheckedAgainstThePolicyInEffectOnItsOwnDate() {
        LocalDate day = today().plusDays(20);
        service.submit(wfh(day, "FULL_DAY"), employeeEmail);

        verify(wfhPolicyService).effectivePolicyFor(employeeId, day);
    }

    @Test
    void aDifferentPolicyOnADifferentDate_changesTheOutcome() {
        WfhPolicy contractors = WfhPolicy.legacyDefault();
        contractors.setName("Contractors");
        contractors.setLimitPerMonth(null);   // unlimited
        contractors.setNoticeDays(0);
        LocalDate later = today().plusDays(40);
        when(wfhPolicyService.effectivePolicyFor(any(), eq(later))).thenReturn(contractors);
        givenWfhUsed(wfhOn(later.withDayOfMonth(1), "FULL_DAY", "1.00", "APPROVED"), wfhOn(later.withDayOfMonth(2), "FULL_DAY", "1.00", "APPROVED"),
                wfhOn(later.withDayOfMonth(3), "FULL_DAY", "1.00", "APPROVED"));

        // under the default policy (2 a month) this month is full; under the contractor policy it is not
        assertEquals("WFH", service.submit(wfh(later, "FULL_DAY"), employeeEmail).getRequestType());
        LocalDate soon = today().plusDays(10);
        givenWfhUsed(wfhOn(soon.withDayOfMonth(1), "FULL_DAY", "1.00", "APPROVED"), wfhOn(soon.withDayOfMonth(2), "FULL_DAY", "1.00", "APPROVED"));
        assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(soon, "FULL_DAY"), employeeEmail));
    }

    @Test
    void policyForEmployee_saysWhichPolicyAppliesAndWhy() {
        when(wfhPolicyService.resolutionFor(any(), any()))
                .thenReturn(new WfhPolicyResolver.Resolution(wfhPolicy, WfhPolicyResolver.SOURCE_RULE, "Contractors"));

        var view = service.getWfhPolicyForEmployee(employeeEmail, today().plusDays(10));

        assertEquals("RULE", view.getSource());
        assertEquals("Contractors", view.getRuleName());
    }

    // ---------------------------------------------------------------- WFH-03: a date range as one request

    private WfhRangeDtos.RangeRequest range(LocalDate from, LocalDate to) {
        return new WfhRangeDtos.RangeRequest(from, to, null, null, null, "Working from home", null, null, null);
    }

    private WfhRangeDtos.RangeRequest range(LocalDate from, LocalDate to, String justification) {
        return new WfhRangeDtos.RangeRequest(from, to, null, null, null, "Working from home", null, null, justification);
    }

    private List<AttendanceRequest> savedRows() {
        ArgumentCaptor<AttendanceRequest> c = ArgumentCaptor.forClass(AttendanceRequest.class);
        verify(requestRepository, atLeast(0)).save(c.capture());
        return c.getAllValues();
    }

    /** A Monday to Friday, far enough ahead that notice is never the issue. */
    /** A Monday whose week, and the week before it, stay inside one calendar month (the monthly limit is counted per month). */
    private LocalDate monday() {
        LocalDate mon = next(java.time.DayOfWeek.MONDAY).plusDays(7);
        while (mon.minusDays(7).getMonth() != mon.plusDays(6).getMonth()) mon = mon.plusDays(7);
        return mon;
    }

    @Test
    void aWeek_isOneRequest_withARowPerWorkingDaySharingAGroup() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);

        WfhRangeDtos.Result r = service.submitWfhRange(range(mon, mon.plusDays(4)), employeeEmail);

        assertEquals(5, r.requests().size());
        assertTrue(r.skipped().isEmpty());
        assertEquals(1, r.requests().stream().map(AttendanceRequestResponse::getRequestGroupId).distinct().count(), "one group");
        assertEquals(r.groupId(), r.requests().get(0).getRequestGroupId());
        assertEquals(List.of(mon, mon.plusDays(1), mon.plusDays(2), mon.plusDays(3), mon.plusDays(4)),
                r.requests().stream().map(AttendanceRequestResponse::getRequestDate).toList(), "each date is its own row, so the calendar shows each");
        assertTrue(r.requests().stream().allMatch(x -> "PENDING".equals(x.getStatus())));
    }

    @Test
    void weekendsAreSkippedAutomatically_andReported() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);

        WfhRangeDtos.Result r = service.submitWfhRange(range(mon, mon.plusDays(6)), employeeEmail); // Monday to Sunday

        assertEquals(5, r.requests().size());
        assertEquals(List.of(mon.plusDays(5), mon.plusDays(6)), r.skipped().stream().map(WfhRangeDtos.Skipped::date).toList());
        assertTrue(r.skipped().stream().allMatch(x -> "NON_WORKING".equals(x.reason())));
    }

    @Test
    void aHolidayAndAWeekOffAreSkipped_usingTheEmployeesOwnSchedule() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);
        Location location = Location.builder().id(UUID.randomUUID()).name("Hyderabad").build();
        Employee emp = Employee.builder().userId(employeeId).location(location).build();
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(emp));
        when(holidayRepository.findByLocation_IdInAndActiveTrue(any())).thenReturn(List.of(Holiday.builder().holidayDate(mon.plusDays(2)).location(location).build()));
        // the schedule leaves out the Wednesday holiday and the Friday (a week-off for this employee)
        when(workingDayService.computeExpectedWorkingDays(eq(emp), any(), any())).thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId)
                .workingDates(Set.of(mon, mon.plusDays(1), mon.plusDays(3))).build());

        WfhRangeDtos.Result r = service.submitWfhRange(range(mon, mon.plusDays(4)), employeeEmail);

        assertEquals(3, r.requests().size());
        assertEquals("HOLIDAY", r.skipped().stream().filter(x -> x.date().equals(mon.plusDays(2))).findFirst().orElseThrow().reason());
        assertEquals("NON_WORKING", r.skipped().stream().filter(x -> x.date().equals(mon.plusDays(4))).findFirst().orElseThrow().reason());
    }

    @Test
    void aRangeWithNoWorkingDay_isRefused() {
        LocalDate sat = next(java.time.DayOfWeek.SATURDAY);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(sat, sat.plusDays(1)), employeeEmail));

        assertTrue(ex.getMessage().contains("no working day"), ex.getMessage());
    }

    @Test
    void theLimitIsCheckedAcrossTheWholeRange_andNothingIsSavedWhenItWouldBeExceeded() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(new BigDecimal("2"));
        givenWfhUsed();

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon, mon.plusDays(4)), employeeEmail));

        assertTrue(ex.getMessage().startsWith("This request is for 5 day(s), but only 2 day(s) are left for "), ex.getMessage());
        assertTrue(ex.getMessage().contains("(limit 2)"), ex.getMessage());
        assertTrue(savedRows().isEmpty(), "all or nothing: no day is left behind");
    }

    @Test
    void theMessageCountsWhatIsAlreadyUsed() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(new BigDecimal("4"));
        givenWfhUsed(wfhOn(mon.minusDays(7), "FULL_DAY", "1.00", "APPROVED"), wfhOn(mon.minusDays(6), "FULL_DAY", "1.00", "PENDING"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon, mon.plusDays(2)), employeeEmail));

        // 3 days asked, 4 - 2 used (in the same month, if the earlier days share it)
        assertTrue(ex.getMessage().contains("3 day(s)"), ex.getMessage());
    }

    @Test
    void aWeeklyLimitIsCheckedPerWeek_soTwoWeeksEachGetTheirOwnAllowance() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setLimitPerWeek(new BigDecimal("3"));

        // Monday to Wednesday of two consecutive weeks: three days in each week is fine
        WfhRangeDtos.Preview two = service.previewWfhRange(range(mon, mon.plusDays(9)), employeeEmail);
        assertNotNull(two.error(), "the days between (Thursday and Friday of week one) push week one to five");

        WfhRangeDtos.Preview one = service.previewWfhRange(range(mon, mon.plusDays(2)), employeeEmail);
        assertNull(one.error());
        assertEquals(3, one.days().size());
    }

    @Test
    void unlimitedMeansTheWholeRangeIsAllowed() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerWeek(null); wfhPolicy.setLimitPerMonth(null); wfhPolicy.setLimitPerYear(null);

        assertEquals(10, service.submitWfhRange(range(mon, mon.plusDays(13)), employeeEmail).requests().size());
    }

    @Test
    void aRangeAcrossTwoMonths_isCheckedPerMonth() {
        wfhPolicy.setLimitPerMonth(new BigDecimal("3"));
        LocalDate start = today().plusDays(40).withDayOfMonth(1).plusMonths(1);   // the 1st of a later month
        while (start.getDayOfWeek() == java.time.DayOfWeek.SATURDAY || start.getDayOfWeek() == java.time.DayOfWeek.SUNDAY) start = start.plusDays(1);
        LocalDate lastOfPrevious = start.minusDays(1);
        // pick the last two working days of the previous month and the first two of this month: two in each, inside 3
        LocalDate from = lastOfPrevious;
        while (from.getDayOfWeek() == java.time.DayOfWeek.SATURDAY || from.getDayOfWeek() == java.time.DayOfWeek.SUNDAY) from = from.minusDays(1);
        WfhRangeDtos.Preview p = service.previewWfhRange(range(from, from.plusDays(2)), employeeEmail);
        assertNull(p.error(), "a few days, split across the two months, is within each month's limit");
    }

    @Test
    void aSingleDayStillReadsTheMessageItAlwaysDid() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(new BigDecimal("1"));
        givenWfhUsed(wfhOn(mon.withDayOfMonth(1), "FULL_DAY", "1.00", "APPROVED"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon, mon), employeeEmail));

        assertTrue(ex.getMessage().contains("balance of 0 day(s) for this month"), ex.getMessage());
    }

    @Test
    void overTheLimit_withJustificationAllowed_isFlaggedAsAWholeAndHrIsToldOnce() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(new BigDecimal("2"));
        wfhPolicy.setOverLimitBehaviour(WfhPolicy.OVER_LIMIT_ALLOW_WITH_JUSTIFICATION);
        UUID hrId = UUID.randomUUID();
        when(userRepository.findActiveHrAdminUserIds()).thenReturn(Set.of(hrId));

        IllegalArgumentException needs = assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon, mon.plusDays(4)), employeeEmail));
        assertTrue(needs.getMessage().contains("Add a justification"), needs.getMessage());
        assertTrue(savedRows().isEmpty());

        WfhRangeDtos.Result r = service.submitWfhRange(range(mon, mon.plusDays(4), "  Offsite week  "), employeeEmail);

        assertEquals(5, r.requests().size());
        assertTrue(r.requests().stream().allMatch(x -> x.isOverLimit() && "Offsite week".equals(x.getOverLimitJustification())));
        verify(notificationService, times(1)).send(eq(hrId), eq("ATTENDANCE"), eq("Work From Home over limit"), contains("Offsite week"), any());
    }

    @Test
    void oneNotificationForTheWholeRange_notOnePerDay() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);
        UUID hrId = UUID.randomUUID();
        when(userRepository.findActiveHrAdminUserIds()).thenReturn(Set.of(hrId));

        service.submitWfhRange(range(mon, mon.plusDays(4)), employeeEmail);

        verify(notificationService, times(1)).send(eq(hrId), eq("ATTENDANCE"), eq("Attendance Request Submitted"), contains("5 days"), any());
    }

    @Test
    void anExistingRequestOnAnyDay_refusesTheWholeRange_namingTheDate() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);
        givenWfhUsed(wfhOn(mon.plusDays(2), "FULL_DAY", "1.00", "APPROVED"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon, mon.plusDays(4)), employeeEmail));

        assertTrue(ex.getMessage().startsWith("You already have a Work From Home request"), ex.getMessage());
        assertTrue(savedRows().isEmpty());
    }

    @Test
    void aRejectedEarlierRequestDoesNotBlockTheDate() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);
        givenWfhUsed(wfhOn(mon, "FULL_DAY", "1.00", "REJECTED"));

        assertEquals(3, service.submitWfhRange(range(mon, mon.plusDays(2)), employeeEmail).requests().size());
    }

    @Test
    void halfDaysAtEitherEnd_countAsHalf() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);

        WfhRangeDtos.Result r = service.submitWfhRange(new WfhRangeDtos.RangeRequest(mon, mon.plusDays(4), "FULL_DAY", "SECOND_HALF", "FIRST_HALF",
                "Travelling", null, null, null), employeeEmail);

        assertEquals(List.of("SECOND_HALF", "FULL_DAY", "FULL_DAY", "FULL_DAY", "FIRST_HALF"), r.requests().stream().map(AttendanceRequestResponse::getPartialDayMode).toList());
        assertEquals(0, new BigDecimal("4").compareTo(r.requests().stream().map(AttendanceRequestResponse::getWfhDayFraction).reduce(BigDecimal.ZERO, BigDecimal::add)));
    }

    @Test
    void aRuleBrokenOnOneDay_namesThatDate_andSavesNothing() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setRestrictedWeekdaySet(java.util.EnumSet.of(java.time.DayOfWeek.WEDNESDAY));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon, mon.plusDays(4)), employeeEmail));

        assertTrue(ex.getMessage().endsWith(": Work From Home is not allowed on Wednesdays."), ex.getMessage());
        assertTrue(ex.getMessage().startsWith(mon.plusDays(2).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH))), ex.getMessage());
        assertTrue(savedRows().isEmpty());
    }

    @Test
    void eachDayIsCheckedAgainstThePolicyInEffectOnThatDay() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(new BigDecimal("2"));      // the default allows 2 a month
        WfhPolicy contractors = WfhPolicy.legacyDefault();
        contractors.setId(UUID.randomUUID());
        contractors.setName("Contractors");
        contractors.setLimitPerMonth(null);
        // the first two days fall under the default policy, the last three under the contractor policy
        for (int i = 2; i < 5; i++) when(wfhPolicyService.effectivePolicyFor(any(), eq(mon.plusDays(i)))).thenReturn(contractors);
        wfhPolicy.setId(UUID.randomUUID());

        WfhRangeDtos.Preview p = service.previewWfhRange(range(mon, mon.plusDays(4)), employeeEmail);

        assertNull(p.error(), "two days under a limit of 2, three under unlimited: each policy is checked for its own days");
        assertEquals(5, p.days().size());
    }

    @Test
    void autoApprovePolicy_approvesEveryDayAtOnce() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setApprovalMode(WfhPolicy.APPROVAL_AUTO);

        WfhRangeDtos.Result r = service.submitWfhRange(range(mon, mon.plusDays(2)), employeeEmail);

        assertTrue(r.autoApproved());
        assertTrue(r.requests().stream().allMatch(x -> "APPROVED".equals(x.getStatus()) && x.isAutoApproved()));
    }

    @Test
    void invalidRanges_areRefused() {
        LocalDate mon = monday();
        assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon.plusDays(3), mon), employeeEmail));
        assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon, mon.plusDays(120)), employeeEmail));
        assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(new WfhRangeDtos.RangeRequest(mon, mon, "QUARTER", null, null, "x", null, null, null), employeeEmail));
    }

    @Test
    void preview_reportsInsteadOfThrowing_andSavesNothing() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(new BigDecimal("2"));

        WfhRangeDtos.Preview bad = service.previewWfhRange(range(mon, mon.plusDays(4)), employeeEmail);
        assertNotNull(bad.error());
        assertTrue(bad.days().isEmpty());

        wfhPolicy.setLimitPerMonth(null);
        WfhRangeDtos.Preview good = service.previewWfhRange(range(mon, mon.plusDays(6)), employeeEmail);
        assertNull(good.error());
        assertEquals(5, good.days().size());
        assertEquals(2, good.skipped().size());
        assertEquals(0, new BigDecimal("5").compareTo(good.totalDays()));
        assertTrue(savedRows().isEmpty(), "a preview never saves");
    }

    // ---- partial approval ----

    private List<AttendanceRequest> pendingWeek(UUID groupId, LocalDate mon) {
        List<AttendanceRequest> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            AttendanceRequest r = wfhOn(mon.plusDays(i), "FULL_DAY", "1.00", "PENDING");
            r.setRequestGroupId(groupId);
            rows.add(r);
        }
        when(requestRepository.findByRequestGroupId(groupId)).thenReturn(rows);
        return rows;
    }

    @Test
    void theManagerCanApproveAllTheDays() {
        stubHrAdmin();
        UUID group = UUID.randomUUID();
        List<AttendanceRequest> rows = pendingWeek(group, monday());

        WfhRangeDtos.DecisionResult r = service.decideWfhRange(group,
                new WfhRangeDtos.Decision(rows.stream().map(AttendanceRequest::getId).toList(), null), hrAdminEmail);

        assertEquals(5, r.approved());
        assertEquals(0, r.rejected());
        assertTrue(rows.stream().allMatch(x -> "APPROVED".equals(x.getStatus())));
        verify(notificationService, times(1)).send(eq(employeeId), eq("ATTENDANCE_REQUEST_APPROVED"), eq("Attendance Request Approved"), contains("approved"), any());
    }

    @Test
    void theManagerCanApproveOnlySomeDays_theRestAreRejectedWithAReason() {
        stubHrAdmin();
        UUID group = UUID.randomUUID();
        List<AttendanceRequest> rows = pendingWeek(group, monday());
        List<UUID> approve = List.of(rows.get(0).getId(), rows.get(1).getId(), rows.get(4).getId());

        WfhRangeDtos.DecisionResult r = service.decideWfhRange(group, new WfhRangeDtos.Decision(approve, "Team event on Wednesday and Thursday"), hrAdminEmail);

        assertEquals(3, r.approved());
        assertEquals(2, r.rejected());
        assertEquals(List.of("APPROVED", "APPROVED", "REJECTED", "REJECTED", "APPROVED"), rows.stream().map(AttendanceRequest::getStatus).toList());
        assertEquals("Team event on Wednesday and Thursday", rows.get(2).getReviewComment());
        verify(notificationService, times(1)).send(eq(employeeId), eq("ATTENDANCE_REQUEST_APPROVED"), eq("Attendance Request Partly Approved"),
                contains("approved 3 of 5 days"), any());
    }

    @Test
    void notApprovingAnyDay_rejectsTheWholeRequest() {
        stubHrAdmin();
        UUID group = UUID.randomUUID();
        List<AttendanceRequest> rows = pendingWeek(group, monday());

        WfhRangeDtos.DecisionResult r = service.decideWfhRange(group, new WfhRangeDtos.Decision(List.of(), "Not this week"), hrAdminEmail);

        assertEquals(0, r.approved());
        assertEquals(5, r.rejected());
        assertTrue(rows.stream().allMatch(x -> "REJECTED".equals(x.getStatus())));
    }

    @Test
    void rejectingAnyDayNeedsAReason() {
        stubHrAdmin();
        UUID group = UUID.randomUUID();
        List<AttendanceRequest> rows = pendingWeek(group, monday());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.decideWfhRange(group, new WfhRangeDtos.Decision(List.of(rows.get(0).getId()), "  "), hrAdminEmail));

        assertTrue(ex.getMessage().contains("reason"), ex.getMessage());
        assertTrue(rows.stream().allMatch(x -> "PENDING".equals(x.getStatus())), "nothing changed");
    }

    @Test
    void aDayThatIsNotPartOfTheRequestCannotBeApproved() {
        stubHrAdmin();
        UUID group = UUID.randomUUID();
        pendingWeek(group, monday());

        assertThrows(IllegalArgumentException.class,
                () -> service.decideWfhRange(group, new WfhRangeDtos.Decision(List.of(UUID.randomUUID()), "x"), hrAdminEmail));
    }

    @Test
    void daysAlreadyDecidedAreLeftAlone() {
        stubHrAdmin();
        UUID group = UUID.randomUUID();
        List<AttendanceRequest> rows = pendingWeek(group, monday());
        rows.get(0).setStatus("APPROVED");   // already decided earlier

        WfhRangeDtos.DecisionResult r = service.decideWfhRange(group,
                new WfhRangeDtos.Decision(rows.stream().skip(1).map(AttendanceRequest::getId).toList(), null), hrAdminEmail);

        assertEquals(4, r.approved());
        assertEquals("APPROVED", rows.get(0).getStatus());
    }

    @Test
    void aGroupWithNothingPendingCannotBeDecided() {
        stubHrAdmin();
        UUID group = UUID.randomUUID();
        when(requestRepository.findByRequestGroupId(group)).thenReturn(List.of());

        assertThrows(IllegalArgumentException.class, () -> service.decideWfhRange(group, new WfhRangeDtos.Decision(List.of(), "x"), hrAdminEmail));
    }

    @Test
    void managerApproval_staysPendingAsBefore() {
        AttendanceRequestResponse response = service.submit(wfh(today().plusDays(10), "FULL_DAY"), employeeEmail);

        assertEquals("PENDING", response.getStatus());
        assertFalse(response.isAutoApproved());
    }

    @Test
    void balance_reportsTheMonthlyLimit_andNullWhenUnlimited() {
        assertEquals(0, new BigDecimal("2").compareTo(service.getWfhBalance(employeeEmail, today()).limitDays()));

        wfhPolicy.setLimitPerMonth(null);
        AttendanceRequestService.WfhBalance unlimited = service.getWfhBalance(employeeEmail, today());
        assertNull(unlimited.limitDays());
        assertNull(unlimited.remainingDays());
    }

    @Test
    void policyForEmployee_reportsUsageRemainingAndTheEarliestDates() {
        wfhPolicy.setLimitPerWeek(new BigDecimal("1"));
        wfhPolicy.setLimitPerYear(null);
        wfhPolicy.setBackDatedDays(2);
        LocalDate day = today().plusDays(10);
        givenWfhUsed(wfhOn(day, "FULL_DAY", "1.00", "APPROVED"));

        var view = service.getWfhPolicyForEmployee(employeeEmail, day);

        assertEquals(today().plusDays(2), view.getEarliestDate());
        assertEquals(today().minusDays(2), view.getEarliestBackDate());
        assertEquals(0, BigDecimal.ONE.compareTo(view.getUsedThisWeek()));
        assertEquals(0, BigDecimal.ZERO.compareTo(view.getRemainingThisWeek()));
        assertNull(view.getRemainingThisYear());
    }

    // ---------------------------------------------------------------- Partial Day duplicate-slot blocking

    @Test
    void blocksPartialDayRequestWhenSameSlotIsPending() {
        when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDate(
                eq(employeeId), eq("PARTIAL_DAY"), eq(LocalDate.of(2026, 8, 9))))
                .thenReturn(List.of(existing(LocalDate.of(2026, 8, 9), 1.0, "LATE_ARRIVE", "PENDING")));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 1.0), employeeEmail));
        assertTrue(ex.getMessage().contains("pending or approved"));
    }

    @Test
    void blocksPartialDayRequestWhenSameSlotIsApproved() {
        when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDate(
                eq(employeeId), eq("PARTIAL_DAY"), eq(LocalDate.of(2026, 8, 9))))
                .thenReturn(List.of(existing(LocalDate.of(2026, 8, 9), 1.0, "LATE_ARRIVE", "APPROVED")));

        assertThrows(IllegalArgumentException.class,
                () -> service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 1.0), employeeEmail));
    }

    @Test
    void allowsPartialDayRequestWhenSameSlotWasRejected() {
        when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDate(
                eq(employeeId), eq("PARTIAL_DAY"), eq(LocalDate.of(2026, 8, 9))))
                .thenReturn(List.of(existing(LocalDate.of(2026, 8, 9), 1.0, "LATE_ARRIVE", "REJECTED")));

        AttendanceRequestResponse response = service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 1.0), employeeEmail);

        assertEquals(BigDecimal.valueOf(1.0), response.getPartialDayHours());
    }

    @Test
    void allowsPartialDayRequestWhenSameDateButDifferentMode() {
        when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDate(
                eq(employeeId), eq("PARTIAL_DAY"), eq(LocalDate.of(2026, 8, 9))))
                .thenReturn(List.of(existing(LocalDate.of(2026, 8, 9), 1.0, "LEAVING_EARLY", "PENDING")));

        AttendanceRequestResponse response = service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 1.0), employeeEmail);

        assertEquals(BigDecimal.valueOf(1.0), response.getPartialDayHours());
    }

    @Test
    void allowsPartialDayRequestWhenSameDateAndModeButDifferentDuration() {
        when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDate(
                eq(employeeId), eq("PARTIAL_DAY"), eq(LocalDate.of(2026, 8, 9))))
                .thenReturn(List.of(existing(LocalDate.of(2026, 8, 9), 2.0, "LATE_ARRIVE", "PENDING")));

        AttendanceRequestResponse response = service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 1.0), employeeEmail);

        assertEquals(BigDecimal.valueOf(1.0), response.getPartialDayHours());
    }

    // ---------------------------------------------------------------- WFH prior notice

    private CreateAttendanceRequest wfhRequest(LocalDate date) {
        return CreateAttendanceRequest.builder().requestType("WFH").requestDate(date).reason("test").build();
    }

    @Test
    void rejectsWfhRequestForToday() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.submit(wfhRequest(LocalDate.now()), employeeEmail));
        assertEquals("WFH request requires 2 day(s) of prior notice.", ex.getMessage());
    }

    @Test
    void rejectsWfhRequestForTomorrow_oneDayIsNotEnoughNotice() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.submit(wfhRequest(LocalDate.now().plusDays(1)), employeeEmail));
        assertEquals("WFH request requires 2 day(s) of prior notice.", ex.getMessage());
    }

    @Test
    void allowsWfhRequestExactlyTwoDaysOut() {
        AttendanceRequestResponse response = service.submit(wfhRequest(LocalDate.now().plusDays(2)), employeeEmail);
        assertEquals("WFH", response.getRequestType());
    }

    // ---------------------------------------------------------------- WFH-07 configurable Partial Day policy

    private WfhPolicy partialDayPolicy(Integer minutes) {
        WfhPolicy p = WfhPolicy.legacyDefault();
        p.setPartialDayMonthlyMinutes(minutes);
        return p;
    }

    @Test
    void partialDay_seededDefaultKeepsThe120MinuteBehaviour() {
        assertEquals(120, WfhPolicy.legacyDefault().getPartialDayMonthlyMinutes());
        assertEquals(0, WfhPolicy.legacyDefault().getPartialDayNoticeDays());
        assertEquals(3, WfhPolicy.legacyDefault().partialDayModes().size());
    }

    @Test
    void partialDay_aHigherLimitAllowsWhatTheOldConstantRefused() {
        when(wfhPolicyService.effectivePolicyFor(any(), any())).thenReturn(partialDayPolicy(240));

        AttendanceRequestResponse response = service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 3), employeeEmail);

        assertEquals(BigDecimal.valueOf(3.0), response.getPartialDayHours());
    }

    @Test
    void partialDay_aLowerLimitRefusesAndNamesItsOwnMinutes() {
        when(wfhPolicyService.effectivePolicyFor(any(), any())).thenReturn(partialDayPolicy(60));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 1.5), employeeEmail));

        assertTrue(ex.getMessage().contains("more than 60 minutes"));
    }

    @Test
    void partialDay_aBlankLimitIsUnlimited() {
        when(wfhPolicyService.effectivePolicyFor(any(), any())).thenReturn(partialDayPolicy(null));

        assertEquals(BigDecimal.valueOf(9.0), service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 9), employeeEmail).getPartialDayHours());
        AttendanceRequestService.PartialDayBalance balance = service.getPartialDayBalance(employeeEmail, LocalDate.of(2026, 8, 20));
        assertNull(balance.limitHours());
        assertNull(balance.remainingHours());
    }

    @Test
    void partialDay_aModeThePolicyDoesNotAllowIsRefused() {
        WfhPolicy p = partialDayPolicy(120);
        p.setAllowLateArrive(false);
        when(wfhPolicyService.effectivePolicyFor(any(), any())).thenReturn(p);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 1), employeeEmail));

        assertTrue(ex.getMessage().contains("does not allow a Late Arrival"));
        assertTrue(ex.getMessage().contains("Leaving Early"));
        // the other modes still go through
        CreateAttendanceRequest early = partialDayRequest(LocalDate.of(2026, 8, 9), 1);
        early.setPartialDayMode("LEAVING_EARLY");
        assertEquals("LEAVING_EARLY", service.submit(early, employeeEmail).getPartialDayMode());
    }

    @Test
    void partialDay_minimumNoticeIsEnforcedOnlyWhenSet() {
        WfhPolicy p = partialDayPolicy(120);
        p.setPartialDayNoticeDays(2);
        when(wfhPolicyService.effectivePolicyFor(any(), any())).thenReturn(p);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.submit(partialDayRequest(today().plusDays(1), 1), employeeEmail));
        assertTrue(ex.getMessage().contains("needs 2 days notice"));

        assertEquals(BigDecimal.valueOf(1.0), service.submit(partialDayRequest(today().plusDays(2), 1), employeeEmail).getPartialDayHours());
    }

    @Test
    void partialDay_theLimitFollowsTheEmployeesOwnPolicy() {
        LocalDate generous = LocalDate.of(2026, 9, 9);
        when(wfhPolicyService.effectivePolicyFor(any(), eq(generous))).thenReturn(partialDayPolicy(300));

        // the default policy (120) refuses 3 hours, the one resolved for this employee and date allows it
        assertThrows(IllegalArgumentException.class, () -> service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 3), employeeEmail));
        assertEquals(BigDecimal.valueOf(3.0), service.submit(partialDayRequest(generous, 3), employeeEmail).getPartialDayHours());
    }

    @Test
    void partialDay_aWithdrawnOrCancelledRequestFreesItsMinutes() {
        when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(
                eq(employeeId), eq("PARTIAL_DAY"), any(), any()))
                .thenReturn(List.of(existing(LocalDate.of(2026, 8, 3), 1.0, "WITHDRAWN"), existing(LocalDate.of(2026, 8, 4), 1.0, "CANCELLED")));

        AttendanceRequestService.PartialDayBalance balance = service.getPartialDayBalance(employeeEmail, LocalDate.of(2026, 8, 20));

        assertEquals(0, balance.usedHours().compareTo(BigDecimal.ZERO));
        assertEquals(0, balance.remainingHours().compareTo(BigDecimal.valueOf(2)));
        assertEquals(BigDecimal.valueOf(2.0), service.submit(partialDayRequest(LocalDate.of(2026, 8, 9), 2), employeeEmail).getPartialDayHours());
    }

    // ---------------------------------------------------------------- getPartialDayBalance

    @Test
    void balanceCountsPendingRequestsTowardUsage() {
        when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(
                eq(employeeId), eq("PARTIAL_DAY"), any(), any()))
                .thenReturn(List.of(existing(LocalDate.of(2026, 8, 3), 1.0, "PENDING")));

        AttendanceRequestService.PartialDayBalance balance =
                service.getPartialDayBalance(employeeEmail, LocalDate.of(2026, 8, 20));

        assertEquals(BigDecimal.valueOf(1.0), balance.usedHours());
        assertEquals(0, balance.remainingHours().compareTo(BigDecimal.ONE));
        assertEquals(0, balance.limitHours().compareTo(BigDecimal.valueOf(2)));
        assertEquals(List.of("LATE_ARRIVE", "INTERVENING_TIMEOFF", "LEAVING_EARLY"), balance.allowedModes());
        assertEquals(0, balance.noticeDays());
    }

    @Test
    void balanceExcludesRejectedRequests() {
        when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(
                eq(employeeId), eq("PARTIAL_DAY"), any(), any()))
                .thenReturn(List.of(existing(LocalDate.of(2026, 8, 3), 2.0, "REJECTED")));

        AttendanceRequestService.PartialDayBalance balance =
                service.getPartialDayBalance(employeeEmail, LocalDate.of(2026, 8, 20));

        assertEquals(0, balance.usedHours().compareTo(BigDecimal.ZERO));
        assertEquals(0, balance.remainingHours().compareTo(BigDecimal.valueOf(2.0)));
    }

    @Test
    void balanceReflectsApprovedUsageEvenPastTheAllowance() {
        when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(
                eq(employeeId), eq("PARTIAL_DAY"), any(), any()))
                .thenReturn(List.of(existing(LocalDate.of(2026, 8, 3), 2.5, "APPROVED")));

        AttendanceRequestService.PartialDayBalance balance =
                service.getPartialDayBalance(employeeEmail, LocalDate.of(2026, 8, 20));

        assertEquals(BigDecimal.valueOf(2.5), balance.usedHours());
        assertEquals(0, balance.remainingHours().compareTo(BigDecimal.ZERO));
    }

    // ---------------------------------------------------------------- approve/reject notifications (ONEHR-140)

    private final UUID hrAdminId = UUID.randomUUID();
    private final String hrAdminEmail = "hr@test.com";

    private void stubHrAdmin() {
        Role hrRole = Role.builder().id(2).code("HR_ADMIN").displayName("HR Admin").build();
        User hrUser = User.builder().id(hrAdminId).email(hrAdminEmail).roles(Set.of(hrRole)).build();
        lenient().when(userRepository.findByEmail(hrAdminEmail)).thenReturn(java.util.Optional.of(hrUser));
    }

    @Test
    void approve_notifiesOriginalRequester() {
        stubHrAdmin();
        AttendanceRequest pending = existing(LocalDate.of(2026, 8, 3), 2.0, "PENDING");
        when(requestRepository.findById(pending.getId())).thenReturn(java.util.Optional.of(pending));

        AttendanceRequestResponse resp = service.approve(pending.getId(), "Looks good", hrAdminEmail);

        assertEquals("APPROVED", resp.getStatus());
        verify(notificationService, times(1))
                .send(eq(employeeId), eq("ATTENDANCE_REQUEST_APPROVED"), any(), any(), any());
    }

    // PN-05 AC4: approving a Partial Day (leaving early) request re-decides that day's early-going
    // penalty, so a penalty raised before the approval is reversed.
    @Test
    void approve_partialDayLeavingEarly_reevaluatesEarlyGoingForThatDay() {
        stubHrAdmin();
        LocalDate day = LocalDate.of(2026, 8, 3);
        AttendanceRequest pending = existing(day, 2.0, "LEAVING_EARLY", "PENDING");
        when(requestRepository.findById(pending.getId())).thenReturn(java.util.Optional.of(pending));

        service.approve(pending.getId(), null, hrAdminEmail);

        verify(exceptionService).reevaluateAndReverseIfInvalid(eq(employeeId), eq(day),
                eq(ExceptionService.PARTIAL_DAY_REEVALUATION_TYPES), eq(hrAdminId), any(), any());
    }

    @Test
    void approve_otherPartialDayModesAndRejection_neverTouchEarlyGoing() {
        stubHrAdmin();
        AttendanceRequest lateArrive = existing(LocalDate.of(2026, 8, 3), 2.0, "LATE_ARRIVE", "PENDING");
        when(requestRepository.findById(lateArrive.getId())).thenReturn(java.util.Optional.of(lateArrive));
        service.approve(lateArrive.getId(), null, hrAdminEmail);

        AttendanceRequest leavingEarly = existing(LocalDate.of(2026, 8, 4), 2.0, "LEAVING_EARLY", "PENDING");
        when(requestRepository.findById(leavingEarly.getId())).thenReturn(java.util.Optional.of(leavingEarly));
        service.reject(leavingEarly.getId(), "no", hrAdminEmail);

        verifyNoInteractions(exceptionService);
    }

    @Test
    void reject_notifiesOriginalRequesterWithReason() {
        stubHrAdmin();
        AttendanceRequest pending = existing(LocalDate.of(2026, 8, 3), 2.0, "PENDING");
        when(requestRepository.findById(pending.getId())).thenReturn(java.util.Optional.of(pending));

        AttendanceRequestResponse resp = service.reject(pending.getId(), "Team short-staffed", hrAdminEmail);

        assertEquals("REJECTED", resp.getStatus());
        verify(notificationService, times(1)).send(eq(employeeId), eq("ATTENDANCE_REQUEST_REJECTED"), any(),
                contains("Team short-staffed"), any());
    }

    @Test
    void approve_andReject_ownRequestIsRefused_evenForTheOrgWideHolder() {
        stubHrAdmin();
        AttendanceRequest own = existing(LocalDate.of(2026, 8, 3), 2.0, "PENDING");
        own.setEmployeeUserId(hrAdminId);
        when(requestRepository.findById(own.getId())).thenReturn(java.util.Optional.of(own));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.approve(own.getId(), "ok", hrAdminEmail));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.reject(own.getId(), "no", hrAdminEmail));
        assertEquals("PENDING", own.getStatus());
    }

    @Test
    void selectingYourselfAsApprover_isRefusedAtSubmit() {
        CreateAttendanceRequest req = CreateAttendanceRequest.builder()
                .requestType("WFH").requestDate(LocalDate.now().plusDays(10)).reason("test")
                .managerUserId(employeeId).build();

        assertThrows(IllegalArgumentException.class, () -> service.submit(req, employeeEmail));
    }

    @Test
    void approve_calledTwice_sendsNotificationOnlyOnce() {
        stubHrAdmin();
        AttendanceRequest pending = existing(LocalDate.of(2026, 8, 3), 2.0, "PENDING");
        when(requestRepository.findById(pending.getId())).thenReturn(java.util.Optional.of(pending));

        service.approve(pending.getId(), null, hrAdminEmail);
        assertThrows(IllegalArgumentException.class, () -> service.approve(pending.getId(), null, hrAdminEmail));

        verify(notificationService, times(1))
                .send(eq(employeeId), eq("ATTENDANCE_REQUEST_APPROVED"), any(), any(), any());
    }

    @Test
    void listTeamApprovedWfh_queriesOnlyApprovedWfhForTheManagersDirectReports() {
        LocalDate day = LocalDate.of(2026, 9, 24);
        UUID reportId = UUID.randomUUID();
        when(historyRepository.findCurrentDirectReportIds(employeeId)).thenReturn(List.of(reportId));
        when(requestRepository.findByEmployeeUserIdInAndRequestTypeAndStatusAndRequestDateBetween(
                List.of(reportId), "WFH", "APPROVED", day, day)).thenReturn(List.of());

        assertTrue(service.listTeamApprovedWfh(employeeEmail, day, day).isEmpty());
        verify(requestRepository).findByEmployeeUserIdInAndRequestTypeAndStatusAndRequestDateBetween(
                List.of(reportId), "WFH", "APPROVED", day, day);
    }

    @Test
    void listTeamApprovedWfh_noDirectReports_returnsEmptyWithoutQuerying() {
        LocalDate day = LocalDate.of(2026, 9, 24);
        when(historyRepository.findCurrentDirectReportIds(employeeId)).thenReturn(List.of());

        assertTrue(service.listTeamApprovedWfh(employeeEmail, day, day).isEmpty());
        verify(requestRepository, never()).findByEmployeeUserIdInAndRequestTypeAndStatusAndRequestDateBetween(
                any(), any(), any(), any(), any());
    }

    @Test
    void listPeerApprovedWfh_callerWithoutManager_returnsEmpty() {
        LocalDate day = LocalDate.of(2026, 9, 24);
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)).thenReturn(java.util.Optional.empty());

        assertTrue(service.listPeerApprovedWfh(employeeEmail, day, day).isEmpty());
        verify(historyRepository, never()).findCurrentPeerIds(any());
    }

    // ---------------------------------------------------------------- WFH-04: withdraw / cancel

    private final UUID managerId = UUID.randomUUID();

    private AttendanceRequest requestFor(String type, LocalDate date, String status) {
        return AttendanceRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).assignedApproverId(managerId)
                .requestType(type).requestDate(date).partialDayMode("WFH".equals(type) ? "FULL_DAY" : "LATE_ARRIVE")
                .wfhDayFraction("WFH".equals(type) ? BigDecimal.ONE : null).reason("r").status(status).build();
    }

    private AttendanceRequest given(AttendanceRequest r) {
        when(requestRepository.findById(r.getId())).thenReturn(Optional.of(r));
        return r;
    }

    @Test
    void cancel_pendingRequest_isWithdrawnAtOnce_andTheApproverIsTold() {
        AttendanceRequest r = given(requestFor("WFH", today().plusDays(5), "PENDING"));

        AttendanceRequestResponse out = service.cancel(r.getId(), null, employeeEmail);

        assertEquals("WITHDRAWN", out.getStatus());
        assertEquals("PENDING", out.getStatusBeforeCancel());
        assertEquals(employeeId, r.getCancelledBy());
        assertNotNull(r.getCancelledAt());
        verify(notificationService).send(eq(managerId), eq("ATTENDANCE_REQUEST_WITHDRAWN"), any(), any(), any());
        verify(auditService).log(eq(employeeId), eq("ATTENDANCE_REQUEST_WITHDRAWN"), eq(employeeId), any(), any());
    }

    @Test
    void cancel_approvedFutureRequest_isCancelled_andTheManagerIsTold() {
        AttendanceRequest r = given(requestFor("WFH", today().plusDays(5), "APPROVED"));

        AttendanceRequestResponse out = service.cancel(r.getId(), "Plans changed", employeeEmail);

        assertEquals("CANCELLED", out.getStatus());
        assertEquals("APPROVED", out.getStatusBeforeCancel());
        assertEquals("Plans changed", out.getCancelReason());
        verify(notificationService).send(eq(managerId), eq("ATTENDANCE_REQUEST_CANCELLED"), any(), any(), any());
        verify(auditService).log(eq(employeeId), eq("ATTENDANCE_REQUEST_CANCELLED"), eq(employeeId), any(), any());
    }

    @Test
    void cancel_approvedRequestForToday_theEmployeeCanStillCancel() {
        AttendanceRequest r = given(requestFor("WFH", today(), "APPROVED"));
        assertEquals("CANCELLED", service.cancel(r.getId(), null, employeeEmail).getStatus());
    }

    @Test
    void cancel_partialDayRequest_followsTheSameFlow() {
        AttendanceRequest pending = given(requestFor("PARTIAL_DAY", today().plusDays(3), "PENDING"));
        AttendanceRequest approved = given(requestFor("PARTIAL_DAY", today().plusDays(4), "APPROVED"));

        assertEquals("WITHDRAWN", service.cancel(pending.getId(), null, employeeEmail).getStatus());
        assertEquals("CANCELLED", service.cancel(approved.getId(), null, employeeEmail).getStatus());
    }

    @Test
    void cancel_pastDate_theEmployeeCannot_evenWhenPending() {
        AttendanceRequest approved = given(requestFor("WFH", today().minusDays(1), "APPROVED"));
        AttendanceRequest pending = given(requestFor("WFH", today().minusDays(2), "PENDING"));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.cancel(approved.getId(), "reason", employeeEmail));
        assertTrue(e.getMessage().contains("Only HR can cancel"));
        assertThrows(IllegalArgumentException.class, () -> service.cancel(pending.getId(), "reason", employeeEmail));
        assertEquals("APPROVED", approved.getStatus());
        verify(auditService, never()).log(any(), eq("ATTENDANCE_REQUEST_CANCELLED"), any(), any(), any());
    }

    @Test
    void cancel_pastDate_hrNeedsAReason() {
        stubHrAdmin();
        AttendanceRequest r = given(requestFor("WFH", today().minusDays(3), "APPROVED"));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.cancel(r.getId(), "  ", hrAdminEmail));
        assertTrue(e.getMessage().contains("reason"));

        AttendanceRequestResponse out = service.cancel(r.getId(), "Entered by mistake", hrAdminEmail);
        assertEquals("CANCELLED", out.getStatus());
        assertEquals(hrAdminId, r.getCancelledBy());
        // the employee is told HR cancelled it, and so is the manager
        verify(notificationService).send(eq(employeeId), eq("ATTENDANCE_REQUEST_CANCELLED"), any(), any(), any());
        verify(notificationService).send(eq(managerId), eq("ATTENDANCE_REQUEST_CANCELLED"), any(), any(), any());
    }

    @Test
    void cancel_someoneElsesFutureRequest_isHrOnly_andNeedsAReason() {
        AttendanceRequest r = given(requestFor("WFH", today().plusDays(6), "APPROVED"));
        User other = actorWith("MANAGER");
        assertThrows(IllegalArgumentException.class, () -> service.cancel(r.getId(), "reason", "actor@test.com"));
        assertEquals("APPROVED", r.getStatus());

        stubHrAdmin();
        assertThrows(IllegalArgumentException.class, () -> service.cancel(r.getId(), "", hrAdminEmail));
        assertEquals("CANCELLED", service.cancel(r.getId(), "Policy change", hrAdminEmail).getStatus());
        assertNotNull(other);
    }

    @Test
    void cancel_aRequestThatIsAlreadyRejectedWithdrawnOrCancelled_isRefused() {
        for (String status : List.of("REJECTED", "WITHDRAWN", "CANCELLED")) {
            AttendanceRequest r = given(requestFor("WFH", today().plusDays(5), status));
            assertThrows(IllegalArgumentException.class, () -> service.cancel(r.getId(), null, employeeEmail));
        }
    }

    @Test
    void cancel_unknownRequest_isRefused() {
        UUID id = UUID.randomUUID();
        when(requestRepository.findById(id)).thenReturn(Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> service.cancel(id, null, employeeEmail));
    }

    @Test
    void cancel_restoresTheQuota_aWithdrawnOrCancelledRequestIsNotCounted() {
        assertTrue(WfhRequestRules.isLive("PENDING"));
        assertTrue(WfhRequestRules.isLive("APPROVED"));
        assertFalse(WfhRequestRules.isLive("REJECTED"));
        assertFalse(WfhRequestRules.isLive("WITHDRAWN"));
        assertFalse(WfhRequestRules.isLive("CANCELLED"));
    }

    @Test
    void cancel_freesTheDate_aNewWfhRequestForItIsAccepted() {
        LocalDate day = next(java.time.DayOfWeek.WEDNESDAY);
        lenient().when(requestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDate(employeeId, "WFH", day))
                .thenReturn(List.of(wfhOn(day, "FULL_DAY", "1", "WITHDRAWN"), wfhOn(day, "FULL_DAY", "1", "CANCELLED")));
        givenWfhUsed(wfhOn(day, "FULL_DAY", "1", "WITHDRAWN"), wfhOn(day, "FULL_DAY", "1", "CANCELLED"));

        AttendanceRequestResponse out = service.submit(wfh(day, "FULL_DAY"), employeeEmail);

        assertEquals("PENDING", out.getStatus());
    }

    @Test
    void cancelActivity_anApproverSeesTheirOwn_hrSeesAllAndTheCancellableOnes() {
        AttendanceRequest mine = requestFor("WFH", today().plusDays(2), "CANCELLED");
        mine.setCancelledAt(java.time.LocalDateTime.now().minusDays(1));
        AttendanceRequest elsewhere = requestFor("WFH", today().plusDays(3), "WITHDRAWN");
        elsewhere.setAssignedApproverId(UUID.randomUUID());
        elsewhere.setCancelledAt(java.time.LocalDateTime.now().minusDays(2));
        when(requestRepository.findByStatusAndCancelledAtAfter(eq("CANCELLED"), any())).thenReturn(List.of(mine));
        when(requestRepository.findByStatusAndCancelledAtAfter(eq("WITHDRAWN"), any())).thenReturn(List.of(elsewhere));
        AttendanceRequest approved = requestFor("WFH", today().minusDays(4), "APPROVED");
        when(requestRepository.findByRequestDateGreaterThanEqualAndStatus(any(), eq("APPROVED"))).thenReturn(List.of(approved));

        User manager = User.builder().id(managerId).email("mgr@test.com").roles(roles("MANAGER")).build();
        when(userRepository.findByEmail("mgr@test.com")).thenReturn(Optional.of(manager));
        AttendanceRequestService.WfhCancelActivity forManager = service.cancelActivity("mgr@test.com");
        assertEquals(1, forManager.cancelled().size());
        assertTrue(forManager.cancellable().isEmpty());
        assertFalse(forManager.canCancelPast());

        stubHrAdmin();
        AttendanceRequestService.WfhCancelActivity forHr = service.cancelActivity(hrAdminEmail);
        assertEquals(2, forHr.cancelled().size());
        assertEquals(1, forHr.cancellable().size());
        assertTrue(forHr.canCancelPast());
    }

    // ---------------------------------------------------------------- permission-based access (custom roles)

    private static final List<String> CUSTOM = List.of("CUSTOM_TEAM", "CUSTOM_ALL", "CUSTOM_OTHER");

    /** "SUPER_ADMIN+MANAGER" -> those roles: system roles as seeded, custom roles with their own ids. */
    private static Set<Role> roles(String codes) {
        return Arrays.stream(codes.split("\\+"))
                .map(c -> CUSTOM.contains(c)
                        ? Role.builder().id(100 + CUSTOM.indexOf(c)).code(c).displayName(c).build()
                        : SeedMatrix.role(c))
                .collect(Collectors.toSet());
    }

    private User actorWith(String codes) {
        User actor = User.builder().id(UUID.randomUUID()).email("actor@test.com").roles(roles(codes)).build();
        when(userRepository.findByEmail("actor@test.com")).thenReturn(Optional.of(actor));
        return actor;
    }

    /** Pending, assigned to someone other than the actor. */
    private AttendanceRequest pendingAssignedElsewhere() {
        AttendanceRequest req = existing(LocalDate.of(2026, 8, 3), 1.0, "PENDING");
        req.setAssignedApproverId(UUID.randomUUID());
        return req;
    }

    private void assertReview(boolean allowed, AttendanceRequest req) {
        if (allowed) {
            assertEquals("APPROVED", service.approve(req.getId(), null, "actor@test.com").getStatus());
        } else {
            assertThrows(AccessDeniedException.class, () -> service.approve(req.getId(), null, "actor@test.com"));
        }
    }

    @ParameterizedTest
    @CsvSource({"HR_ADMIN,2", "SUPER_ADMIN,2", "CUSTOM_ALL,2", "MANAGER,1", "CUSTOM_TEAM,1", "CUSTOM_OTHER,1", "EMPLOYEE,1"})
    void listPendingForApprover_everyPendingRequestOnlyForApproveAllHolders(String codes, int expected) {
        User actor = actorWith(codes);
        AttendanceRequest assignedToActor = pendingAssignedElsewhere();
        assignedToActor.setAssignedApproverId(actor.getId());
        when(requestRepository.findByStatus("PENDING")).thenReturn(List.of(assignedToActor, pendingAssignedElsewhere()));

        assertEquals(expected, service.listPendingForApprover("actor@test.com").size());
    }

    @ParameterizedTest
    @CsvSource({"HR_ADMIN,true", "SUPER_ADMIN,true", "CUSTOM_ALL,true", "MANAGER,false", "CUSTOM_TEAM,false", "EMPLOYEE,false"})
    void approve_unrelatedRequest_onlyApproveAllHoldersMayReview(String codes, boolean allowed) {
        actorWith(codes);
        AttendanceRequest req = pendingAssignedElsewhere(); // and the actor isn't the requester's manager
        when(requestRepository.findById(req.getId())).thenReturn(Optional.of(req));
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)).thenReturn(Optional.empty());

        assertReview(allowed, req);
    }

    @ParameterizedTest
    @CsvSource({"MANAGER,true", "CUSTOM_TEAM,true", "CUSTOM_OTHER,false", "EMPLOYEE,false"})
    void approve_asRequestersCurrentManager_needsApproveTeam(String codes, boolean allowed) {
        User actor = actorWith(codes);
        AttendanceRequest req = pendingAssignedElsewhere();
        when(requestRepository.findById(req.getId())).thenReturn(Optional.of(req));
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)).thenReturn(Optional.of(
                EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(actor.getId()).build()));

        assertReview(allowed, req);
    }

    @ParameterizedTest
    @CsvSource({"MANAGER,true", "HR_ADMIN,true", "SUPER_ADMIN,false", "EMPLOYEE,false", "SUPER_ADMIN+MANAGER,true",
            "CUSTOM_TEAM,true", "CUSTOM_ALL,true", "CUSTOM_OTHER,false", "SUPER_ADMIN+CUSTOM_TEAM,true"})
    void submit_explicitApprover_mustHoldApproveTeamOutsideSuperAdmin(String codes, boolean eligible) {
        User candidate = User.builder().id(UUID.randomUUID()).email("approver@test.com").roles(roles(codes)).build();
        when(userRepository.findById(candidate.getId())).thenReturn(Optional.of(candidate));
        CreateAttendanceRequest req = partialDayRequest(LocalDate.of(2026, 8, 3), 1.0);
        req.setManagerUserId(candidate.getId());

        if (eligible) {
            assertEquals(candidate.getId(), service.submit(req, employeeEmail).getAssignedApproverId());
        } else {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(req, employeeEmail));
            assertEquals("Selected user is not an eligible approver", ex.getMessage());
        }
    }

    // ---------------------------------------------------------------- WFH-05: office (anchor) days

    private Employee requesterWithAnchor(LocalDate anchorDate) {
        Employee me = Employee.builder().userId(employeeId).fullName("Asha").employeeCode("E1").workMode("HYBRID").build();
        lenient().when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(me));
        lenient().when(wfhAnchorService.isAnchorDay(eq(me), any())).thenAnswer(inv -> inv.getArgument(1).equals(anchorDate));
        lenient().when(wfhAnchorService.anchorDatesOf(eq(me), any())).thenAnswer(inv ->
                ((java.util.Collection<LocalDate>) inv.getArgument(1)).stream().filter(d -> d.equals(anchorDate)).toList());
        lenient().when(wfhAnchorService.anchorDayNames(me)).thenReturn("Tuesday, Thursday");
        // Monday to Friday are working days for this employee
        lenient().when(workingDayService.computeExpectedWorkingDays(eq(me), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(1);
            LocalDate to = inv.getArgument(2);
            Set<LocalDate> days = new java.util.HashSet<>();
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                if (d.getDayOfWeek().getValue() <= 5) days.add(d);
            }
            return WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(days).build();
        });
        return me;
    }

    @Test
    void anchorDay_wfhNeedsAnExceptionReason() {
        LocalDate tue = next(java.time.DayOfWeek.TUESDAY);
        requesterWithAnchor(tue);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(tue, "FULL_DAY"), employeeEmail));

        assertTrue(ex.getMessage().contains("Tuesday, Thursday"), ex.getMessage());
        assertTrue(ex.getMessage().contains("Add a reason"), ex.getMessage());
        verify(requestRepository, never()).save(any());
    }

    @Test
    void anchorDay_withAReason_isSavedFlagged_andTheApproverIsToldItIsAnOfficeDay() {
        LocalDate tue = next(java.time.DayOfWeek.TUESDAY);
        requesterWithAnchor(tue);
        CreateAttendanceRequest req = wfh(tue, "FULL_DAY");
        req.setAnchorExceptionReason("  Plumber visiting  ");
        UUID approver = UUID.randomUUID();
        req.setManagerUserId(null);
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)).thenReturn(Optional.of(
                EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(approver).build()));

        AttendanceRequestResponse out = service.submit(req, employeeEmail);

        assertTrue(out.isAnchorDay());
        assertEquals("Plumber visiting", out.getAnchorExceptionReason());
        verify(notificationService).send(eq(approver), eq("ATTENDANCE"), eq("Work From Home on an office day"), contains("Plumber visiting"), any());
    }

    @Test
    void anchorDay_neverAutoApproves_evenWhenThePolicyDoes() {
        LocalDate tue = next(java.time.DayOfWeek.TUESDAY);
        requesterWithAnchor(tue);
        wfhPolicy.setApprovalMode(WfhPolicy.APPROVAL_AUTO);
        CreateAttendanceRequest req = wfh(tue, "FULL_DAY");
        req.setAnchorExceptionReason("Client visit");

        assertEquals("PENDING", service.submit(req, employeeEmail).getStatus());
    }

    @Test
    void notAnAnchorDay_isUnchanged_andAutoApprovalStillWorks() {
        LocalDate tue = next(java.time.DayOfWeek.TUESDAY);
        LocalDate wed = tue.plusDays(1);
        requesterWithAnchor(tue);
        wfhPolicy.setApprovalMode(WfhPolicy.APPROVAL_AUTO);

        AttendanceRequestResponse out = service.submit(wfh(wed, "FULL_DAY"), employeeEmail);

        assertFalse(out.isAnchorDay());
        assertEquals("APPROVED", out.getStatus());
    }

    @Test
    void anchorRange_needsOneReason_andFlagsOnlyTheOfficeDays() {
        LocalDate mon = monday();
        LocalDate tue = mon.plusDays(1);
        requesterWithAnchor(tue);
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setLimitPerWeek(null);

        assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon, mon.plusDays(2)), employeeEmail));
        assertTrue(savedRows().isEmpty());

        WfhRangeDtos.Result r = service.submitWfhRange(new WfhRangeDtos.RangeRequest(mon, mon.plusDays(2), null, null, null,
                "Moving house", null, null, null, "Movers booked"), employeeEmail);

        assertEquals(List.of(false, true, false), r.requests().stream().map(AttendanceRequestResponse::isAnchorDay).toList());
        assertEquals("Movers booked", r.requests().get(1).getAnchorExceptionReason());
        assertNull(r.requests().get(0).getAnchorExceptionReason());
    }

    @Test
    void anchorRange_underAutoApproval_approvesTheOrdinaryDays_andKeepsTheOfficeDayForTheManager() {
        LocalDate mon = monday();
        LocalDate tue = mon.plusDays(1);
        requesterWithAnchor(tue);
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setLimitPerWeek(null);
        wfhPolicy.setApprovalMode(WfhPolicy.APPROVAL_AUTO);

        WfhRangeDtos.Result r = service.submitWfhRange(new WfhRangeDtos.RangeRequest(mon, mon.plusDays(2), null, null, null,
                "Moving house", null, null, null, "Movers booked"), employeeEmail);

        assertEquals(List.of("APPROVED", "PENDING", "APPROVED"), r.requests().stream().map(AttendanceRequestResponse::getStatus).toList());
        assertFalse(r.autoApproved());
    }

    @Test
    void anchorRange_previewListsTheOfficeDays_soTheFormCanAskForAReason() {
        LocalDate mon = monday();
        LocalDate tue = mon.plusDays(1);
        requesterWithAnchor(tue);
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setLimitPerWeek(null);

        WfhRangeDtos.Preview p = service.previewWfhRange(range(mon, mon.plusDays(2)), employeeEmail);

        assertNull(p.error());
        assertEquals(List.of(tue), p.anchorDates());
        assertTrue(p.requiresAnchorReason());
        assertEquals("Tuesday, Thursday", p.anchorDayNames());
    }

    // ---------------------------------------------------------------- WFH-06: blackout dates

    @Test
    void blackoutDate_refusesASingleRequest_withTheDateAndTheReason() {
        LocalDate wed = next(java.time.DayOfWeek.WEDNESDAY);
        lenient().when(wfhBlackoutService.blockedDates(any(), any())).thenAnswer(inv ->
                java.util.Map.of(wed, "Audit week"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submit(wfh(wed, "FULL_DAY"), employeeEmail));

        assertTrue(ex.getMessage().contains("Work From Home is not allowed on"), ex.getMessage());
        assertTrue(ex.getMessage().contains(wed.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH))), ex.getMessage());
        assertTrue(ex.getMessage().contains("(Audit week)"), ex.getMessage());
        verify(requestRepository, never()).save(any());
    }

    @Test
    void aDateThatIsNotBlackedOut_isUnaffected() {
        LocalDate wed = next(java.time.DayOfWeek.WEDNESDAY);
        lenient().when(wfhBlackoutService.blockedDates(any(), any())).thenReturn(java.util.Map.of());

        assertEquals("WFH", service.submit(wfh(wed, "FULL_DAY"), employeeEmail).getRequestType());
    }

    @Test
    void aRangeTouchingABlackout_isRefusedAsAWhole_andSavesNothing() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setLimitPerWeek(null);
        lenient().when(wfhBlackoutService.blockedDates(any(), any())).thenReturn(java.util.Map.of(mon.plusDays(2), "Client visit"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.submitWfhRange(range(mon, mon.plusDays(4)), employeeEmail));

        assertTrue(ex.getMessage().contains("(Client visit)"), ex.getMessage());
        assertTrue(savedRows().isEmpty());
    }

    @Test
    void aRangeBlackout_showsUpInThePreviewAsTheError_soTheFormCanSayWhy() {
        LocalDate mon = monday();
        wfhPolicy.setLimitPerMonth(null);
        wfhPolicy.setLimitPerWeek(null);
        lenient().when(wfhBlackoutService.blockedDates(any(), any())).thenReturn(java.util.Map.of(mon, "Audit week"));

        WfhRangeDtos.Preview p = service.previewWfhRange(range(mon, mon.plusDays(2)), employeeEmail);

        assertNotNull(p.error());
        assertTrue(p.error().contains("Audit week"), p.error());
        assertTrue(p.days().isEmpty());
    }
}
