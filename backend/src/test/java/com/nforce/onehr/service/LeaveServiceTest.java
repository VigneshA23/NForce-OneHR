package com.nforce.onehr.service;

import com.nforce.onehr.security.SeedMatrix;
import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.CreateLeaveRequestRequest;
import com.nforce.onehr.dto.LeaveBalanceResponse;
import com.nforce.onehr.dto.LeaveRequestResponse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.EmployeeWeeklyOffPolicyAssignment;
import com.nforce.onehr.entity.Holiday;
import com.nforce.onehr.entity.Location;
import com.nforce.onehr.entity.WeeklyOffPolicy;
import com.nforce.onehr.entity.WeeklyOffPolicyVersion;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveDurationType;
import com.nforce.onehr.entity.LeaveHalfDaySession;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.LeaveTypeClassification;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.HolidayRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import com.nforce.onehr.security.EffectivePermissionService;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Pure Mockito unit tests — deliberately avoid @SpringBootTest/H2 here. The
 * repo's H2 test profile predates this change and can't create schema for the
 * citext-typed entities (User/Department/Designation/Location), so any test
 * that boots the real ApplicationContext against it fails on unrelated tables.
 * Fixing that is a separate, app-wide concern; this suite tests LeaveService
 * in isolation with mocked repositories instead.
 */
@ExtendWith(MockitoExtension.class)
class LeaveServiceTest {

    // Mirrors LeaveService.OVERLAP_BLOCKING_STATUSES — kept as a separate constant here since
    // that one is private to the service.
    private static final Set<String> OVERLAP_BLOCKING_STATUSES_FOR_TEST = Set.of("PENDING", "APPROVED");

    @Mock private UserRepository userRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private LeaveTypeRepository leaveTypeRepository;
    @Mock private LeaveBalanceRepository leaveBalanceRepository;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private NotificationService notificationService;
    @Mock private AttendanceProperties attendanceProperties;
    @Mock private ExceptionService exceptionService;
    @Mock private org.springframework.beans.factory.ObjectProvider<ExceptionService> exceptionServiceProvider;
    // Phase 4: weekly-off (not Shift.workingDays) is the sole source of truth here. workingDayService
    // is wired in setUp() to delegate to a real WorkingDayService backed by these two resolvers, so
    // leaving them unstubbed (no assignment history) falls back to Saturday/Sunday off, exactly
    // mirroring WorkingDayService's own no-assignment behavior — never "every date counts".
    @Mock private EmployeeWeeklyOffPolicyAssignmentResolver employeeWeeklyOffPolicyAssignmentResolver;
    @Mock private WeeklyOffPolicyVersionResolver weeklyOffPolicyVersionResolver;
    @Mock private WorkingDayService workingDayService;
    @Mock private HolidayRepository holidayRepository;
    // The REAL permission engine over the seeded matrix, plus custom roles for the V234 tests.
    @Spy private EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService(Map.of(
            "CUSTOM_LEAVE_ADMIN", Map.of("leave:APPROVE", "ALL"),
            "CUSTOM_LEAVE_TEAM", Map.of("leave:APPROVE", "TEAM", "leave:VIEW", "ALL")));
    @Mock private com.nforce.onehr.repository.AttendancePenaltyRepository attendancePenaltyRepository;
    @Mock private com.nforce.onehr.repository.LeaveEntitlementPolicyRepository policyRepository;
    @Mock private com.nforce.onehr.repository.LeaveOccurrenceRepository occurrenceRepository;
    @Mock private LeaveBalanceService leaveBalanceService; // replaced with the real one in setUp()
    @Mock private LeaveYearEndService leaveYearEndService;

    @Mock private CompOffService compOffService;
    // LV-02: plan rule checks (their own test: LeaveRuleValidatorTest) and attachments.
    @Mock private LeaveRuleValidator ruleValidator;
    @Mock private LeavePlanRuleService planRuleService;
    @Mock private com.nforce.onehr.repository.LeaveRequestAttachmentRepository attachmentRepository;
    @Mock private com.nforce.onehr.repository.LeaveCancellationRepository cancellationRepository;
    @Mock private LeavePayrollLocks payrollLocks;
    @Mock private LeaveApprovalChainService approvalChain;
    @Mock private LeaveShiftHours shiftHours;
    @Mock private ApprovalDelegationService delegationService;
    @Mock private OptionalHolidayService optionalHolidays;
    @InjectMocks private LeaveService leaveService;

    @Mock private com.nforce.onehr.service.revert.RevertJournal revertJournal;


    private final UUID employeeId = UUID.randomUUID();
    private final UUID managerId = UUID.randomUUID();
    private final UUID strangerId = UUID.randomUUID();
    private final String employeeEmail = "employee@test.com";
    private final String managerEmail = "manager@test.com";
    private final String strangerEmail = "stranger@test.com";

    private User employeeUser;
    private User managerUser;
    private User strangerUser;
    private LeaveType annual;
    private LeaveType sick;
    private LeaveType casual;
    private LeaveType lossOfPay;
    private LeaveType sabbatical;

    @BeforeEach
    void setUp() {
        lenient().when(exceptionServiceProvider.getObject()).thenReturn(exceptionService);
        // LV-13: an 8-hour day unless a test gives the employee another shift length.
        lenient().when(shiftHours.hoursPerDay(any(), any())).thenReturn(new BigDecimal("8.00"));
        employeeUser = User.builder().id(employeeId).email(employeeEmail).build();
        // A real Manager: holds the seeded MANAGER role, hence leave:APPROVE:TEAM. A reporting line alone
        // grants nothing - see the approve_* denial tests below for managers WITHOUT the permission.
        managerUser = userWithRole(managerId, managerEmail, "MANAGER");
        strangerUser = User.builder().id(strangerId).email(strangerEmail).build();
        annual = LeaveType.builder().id(UUID.randomUUID()).code("ANNUAL").name("Annual Leave").build();
        sick = LeaveType.builder().id(UUID.randomUUID()).code("SICK").name("Sick Leave").build();
        casual = LeaveType.builder().id(UUID.randomUUID()).code("CASUAL").name("Casual Leave").build();
        lossOfPay = LeaveType.builder().id(UUID.randomUUID()).code("LOP").name("Loss of Pay")
                .classification(LeaveTypeClassification.UNPAID).build();
        // A second, independently-named Unpaid type — used to prove the new balance-vs-unpaid
        // rule (see below) is driven by classification, not by "LOP"/"Loss of Pay" specifically.
        sabbatical = LeaveType.builder().id(UUID.randomUUID()).code("SABBATICAL").name("Sabbatical")
                .classification(LeaveTypeClassification.UNPAID).build();

        // employeeName() falls back to userRepository when there's no Employee row —
        // stub loosely (lenient) so tests that don't inspect names don't need it repeated.
        lenient().when(employeeRepository.findById(any())).thenReturn(Optional.empty());
        lenient().when(userRepository.findById(employeeId)).thenReturn(Optional.of(employeeUser));
        lenient().when(userRepository.findById(managerId)).thenReturn(Optional.of(managerUser));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
        // V310: every paid type keeps its OWN balance. Active regular paid types (the "use paid leave
        // first" rule scans these) and, by default, a zero balance for any (employee, type, year) a test
        // doesn't stub explicitly — the more specific eq(...) stubs in individual tests win.
        lenient().when(leaveTypeRepository.findByActiveTrueOrderByNameAsc()).thenReturn(List.of(annual, casual, sick));
        lenient().when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        lenient().when(leaveTypeRepository.findAllByOrderByNameAsc()).thenReturn(List.of(annual, casual, sick));
        lenient().when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(any(), any(), any()))
                .thenAnswer(inv -> Optional.of(LeaveBalance.builder().employeeUserId(inv.getArgument(0))
                        .leaveType(typeById(inv.getArgument(1))).year(inv.getArgument(2))
                        .totalDays(BigDecimal.ZERO).usedDays(BigDecimal.ZERO).build()));
        // update()'s exclude-self overlap guard — false by default, overridden by tests that care.
        lenient().when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqualAndIdNot(
                        any(), any(), any(), any(), any()))
                .thenReturn(false);
        // Pinned to the JVM's own default zone (not a hardcoded business zone like
        // "Asia/Kolkata") so LeaveService's zone-aware "today" always matches this test's own
        // LocalDate.now() calls, regardless of which machine/CI runner executes the suite.
        lenient().when(attendanceProperties.getZone()).thenReturn(ZoneId.systemDefault().getId());
        // workingDayService.weeklyOffDaysResolver delegates to a real WorkingDayService backed by
        // this test's own mocked resolvers (same pattern as ExceptionServiceDetectionTest's
        // stubWeeklyOffPolicy) — thenAnswer rather than a one-time thenReturn so each call picks up
        // whatever resolver stubs an individual test has set by the time it submits/updates a request.
        WorkingDayService delegate = new WorkingDayService(holidayRepository, leaveRequestRepository,
                employeeWeeklyOffPolicyAssignmentResolver, weeklyOffPolicyVersionResolver);
        lenient().when(workingDayService.weeklyOffDaysResolver(any()))
                .thenAnswer(inv -> delegate.weeklyOffDaysResolver(inv.getArgument(0)));
        // The REAL balance engine over this test's mocks — @InjectMocks builds LeaveService before
        // these mocks are stubbed, so it is set here rather than injected.
        org.springframework.test.util.ReflectionTestUtils.setField(leaveService, "leaveBalanceService",
                TestLeaveBalances.over(leaveTypeRepository, leaveBalanceRepository, leaveRequestRepository,
                        policyRepository, occurrenceRepository, attendanceProperties));
        org.springframework.test.util.ReflectionTestUtils.setField(leaveService, "leaveEligibilityService",
                TestLeaveBalances.everyoneEligible());
        lenient().when(planRuleService.catalog(any())).thenReturn(
                new LeavePlanCatalog(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), null));
        // LV-07: the real day count over this test's calendar mocks (holidays, weekly-off policy).
        org.springframework.test.util.ReflectionTestUtils.setField(leaveService, "dayCalculator",
                new LeaveDayCalculator(new LeaveCalendar(employeeRepository, holidayRepository, workingDayService),
                        planRuleService, leaveRequestRepository));
    }

    /** Puts the fixture employee's Annual Leave under a sandwich rule (LV-07). */
    private void stubSandwich(String appliesTo, BigDecimal minDays, boolean acrossRequests) {
        LeavePlanCatalog.Limits l = new LeavePlanCatalog.Limits("QUOTA", null, null, null, null, null, null, null, true, false,
                null, null, null, null, Set.of(), new LeavePlanCatalog.Sandwich(true, appliesTo, minDays, acrossRequests));
        when(planRuleService.ruleFor(eq(employeeId), eq(annual.getId()), any())).thenReturn(Optional.of(new LeavePlanCatalog.TypeRule(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), annual.getId(), new BigDecimal("20"), "YEARLY",
                false, null, null, null, null, l)));
    }

    private LeaveType typeById(UUID id) {
        return List.of(annual, sick, casual, lossOfPay, sabbatical).stream()
                .filter(t -> t.getId().equals(id)).findFirst().orElse(annual);
    }

    /** Stubs one balance row for its (employee, type, any year). */
    private void stubBalance(LeaveBalance b) {
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(b.getEmployeeUserId()), eq(b.getLeaveType().getId()), any()))
                .thenReturn(Optional.of(b));
    }

    /** Stubs other PENDING requests reserving {@code days} of the fixture employee's Annual balance this year. */
    private void stubPendingReserved(BigDecimal days) {
        List<LeaveRequest> pending = days.signum() == 0 ? List.of() : List.of(LeaveRequest.builder()
                .id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(annual)
                .startDate(LocalDate.now()).endDate(LocalDate.now()).totalDays(days).status("PENDING").build());
        when(leaveRequestRepository.findPendingOverlapping(eq(employeeId), any(), any(), any())).thenReturn(pending);
    }

    private CreateLeaveRequestRequest request(LocalDate start, LocalDate end, boolean halfDay, String reason) {
        return request("ANNUAL", start, end, halfDay, reason);
    }

    private CreateLeaveRequestRequest request(String leaveTypeCode, LocalDate start, LocalDate end, boolean halfDay, String reason) {
        CreateLeaveRequestRequest req = new CreateLeaveRequestRequest();
        req.setLeaveTypeCode(leaveTypeCode);
        req.setStartDate(start);
        req.setEndDate(end);
        req.setHalfDay(halfDay);
        if (halfDay) req.setHalfDaySession(LeaveHalfDaySession.FIRST_HALF);
        req.setReason(reason);
        return req;
    }

    private LeaveBalance balanceOf(BigDecimal total, BigDecimal used) {
        return balanceOf(annual, total, used);
    }

    private LeaveBalance balanceOf(LeaveType type, BigDecimal total, BigDecimal used) {
        return LeaveBalance.builder().employeeUserId(employeeId).leaveType(type)
                .year(LocalDate.now().getYear()).totalDays(total).usedDays(used).build();
    }

    @Test
    void submitRequest_createsPendingRequest_withoutTouchingBalance() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            r.setId(UUID.randomUUID());
            return r;
        });

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(request(start, start.plusDays(2), false, "Vacation"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        assertEquals(new BigDecimal("3"), resp.getTotalDays()); // inclusive day count
        verify(leaveBalanceRepository, never()).save(any());
        verify(auditService).log(employeeId, "LEAVE_REQUEST_SUBMITTED", resp.getId());
    }

    /**
     * For tests that must use a particular date (e.g. "today") but aren't about weekly offs: the only
     * weekly off is three days after {@code from}, so {@code from} to {@code from + 2} are working days
     * whatever day of the week the suite runs on.
     */
    private void stubWorkingDays(LocalDate from) {
        stubWeeklyOffPolicy(from.plusDays(3).getDayOfWeek().name());
    }

    /** The Monday on/after {@code date}: a weekday under the default Saturday/Sunday weekly off, with Tue-Fri after it. */
    /** A Monday whose Monday-to-Friday stays in one calendar year, so a five-day request draws on one balance. */
    private static LocalDate weekInOneYear(java.time.temporal.TemporalAdjuster adjuster) {
        LocalDate monday = LocalDate.now().with(adjuster);
        return monday.plusDays(4).getYear() == monday.getYear() ? monday : monday.plusWeeks(1);
    }

    private static LocalDate weekdayFrom(LocalDate date) {
        return date.with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    }

    /** Stubs a Weekly Off Policy (comma-separated DayOfWeek names, e.g. "SATURDAY,SUNDAY") as effective for this test's employee from a year ago, mirroring ExceptionServiceDetectionTest's identical helper. */
    private void stubWeeklyOffPolicy(String offDays) {
        WeeklyOffPolicy policy = WeeklyOffPolicy.builder().id(UUID.randomUUID()).name("Test Policy").offDays(offDays).build();
        LocalDate longAgo = LocalDate.now().minusYears(1);
        when(employeeWeeklyOffPolicyAssignmentResolver.resolveHistoryBatch(any()))
                .thenReturn(Map.of(employeeId, List.of(EmployeeWeeklyOffPolicyAssignment.builder()
                        .employeeUserId(employeeId).weeklyOffPolicy(policy).effectiveFrom(longAgo).build())));
        when(weeklyOffPolicyVersionResolver.resolveHistoryBatch(any()))
                .thenReturn(Map.of(policy.getId(), List.of(WeeklyOffPolicyVersion.builder()
                        .weeklyOffPolicy(policy).offDays(offDays).effectiveFrom(longAgo).build())));
    }

    private LeaveRequestResponse submitAnnual(LocalDate start, LocalDate end) {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        lenient().when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        lenient().when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        return leaveService.submitRequest(request(start, end, false, "Trip"), employeeEmail);
    }

    private void assertRejected(LocalDate start, LocalDate end, String expectedMessagePart) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> submitAnnual(start, end));
        assertTrue(ex.getMessage().contains(expectedMessagePart), ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    // LV-07: a range may cross weekly offs; only working days count (sandwich off by default).
    @Test
    void submitRequest_rangeAcrossTheWeekend_countsOnlyTheWorkingDays() {
        stubWeeklyOffPolicy("SATURDAY,SUNDAY");
        LocalDate friday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.FRIDAY));

        LeaveRequestResponse r = submitAnnual(friday, friday.plusDays(3));
        assertEquals(0, new BigDecimal("2").compareTo(r.getTotalDays()));
        assertEquals(0, r.getSandwichedDays().signum());
        ArgumentCaptor<LeaveRequest> saved = ArgumentCaptor.forClass(LeaveRequest.class);
        verify(leaveRequestRepository).save(saved.capture());
        LeaveDayCounts counts = LeaveDayCounts.parse(saved.getValue().getDayCounts());
        assertEquals(Set.of(friday, friday.plusDays(3)), counts.working().keySet());
    }

    @Test
    void submitRequest_heldBackByTenureOrProbation_isRefusedWithTheReason_checkedOnTheStartDate() {
        LeaveEligibilityService eligibility = mock(LeaveEligibilityService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(leaveService, "leaveEligibilityService", eligibility);
        LocalDate monday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        when(eligibility.availability(employeeId, annual, monday)).thenReturn(new LeaveEligibilityService.Availability(false, true,
                "Annual Leave isn't available during probation: you can take it from 1 Mar 2027.", LocalDate.of(2027, 3, 1)));

        assertRejected(monday, monday, "isn't available during probation: you can take it from 1 Mar 2027");
    }

    @Test
    void submitRequest_onlyWeeklyOffs_isRejected() {
        stubWeeklyOffPolicy("SATURDAY,SUNDAY");
        LocalDate saturday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.SATURDAY));

        assertRejected(saturday, saturday.plusDays(1), "covers only weekly offs and holidays");
        assertRejected(saturday, saturday, "Saturday, " + saturday.getDayOfMonth() + " ");
    }

    @Test
    void submitRequest_sandwichOn_countsTheWeekendBetweenLeaveDays() {
        stubWeeklyOffPolicy("SATURDAY,SUNDAY");
        stubSandwich("BOTH", null, false);
        LocalDate friday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.FRIDAY));

        LeaveRequestResponse r = submitAnnual(friday, friday.plusDays(3));
        assertEquals(0, new BigDecimal("4").compareTo(r.getTotalDays()));
        assertEquals(0, new BigDecimal("2").compareTo(r.getSandwichedDays()));
    }

    @Test
    void submitRequest_sandwichAcrossRequests_chargesTheWeekendToTheLaterRequest() {
        stubWeeklyOffPolicy("SATURDAY,SUNDAY");
        stubSandwich("WEEK_OFFS", null, true);
        LocalDate friday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.FRIDAY));
        LeaveRequest fridayLeave = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(annual)
                .startDate(friday).endDate(friday).totalDays(BigDecimal.ONE).status("APPROVED")
                .durationType(LeaveDurationType.FULL_DAY).createdAt(java.time.LocalDateTime.now().minusDays(1)).build();
        lenient().when(leaveRequestRepository.findActiveInRange(eq(employeeId), any(), any(), any())).thenReturn(List.of(fridayLeave));

        LeaveRequestResponse monday = submitAnnual(friday.plusDays(3), friday.plusDays(3));
        assertEquals(0, new BigDecimal("3").compareTo(monday.getTotalDays()), "Monday + the Saturday/Sunday after Friday's leave");
        assertEquals(0, new BigDecimal("2").compareTo(monday.getSandwichedDays()));
    }

    @Test
    void preview_breaksTheCountDown_andReportsAProblemWithoutSaving() {
        stubWeeklyOffPolicy("SATURDAY,SUNDAY");
        stubSandwich("BOTH", null, false);
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate friday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.FRIDAY));

        com.nforce.onehr.dto.LeavePreviewResponse p = leaveService.preview(request(friday, friday.plusDays(3), false, null), null, employeeEmail);
        assertEquals("4 days: 2 working + 2 sandwiched", p.summary());
        assertEquals(List.of("WORKING", "SANDWICHED", "SANDWICHED", "WORKING"),
                p.days().stream().map(com.nforce.onehr.dto.LeavePreviewResponse.Day::kind).toList());
        assertNotNull(p.problem(), "the zero balance stubbed by default can't cover 4 days");
        assertTrue(p.problem().startsWith("Not enough"), p.problem());

        com.nforce.onehr.dto.LeavePreviewResponse weekend = leaveService.preview(
                request(friday.plusDays(1), friday.plusDays(2), false, null), null, employeeEmail);
        assertNull(weekend.totalDays());
        assertTrue(weekend.problem().contains("covers only weekly offs and holidays"), weekend.problem());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void reject_recountsAPendingRequestThatWasSandwichedWithIt() {
        stubWeeklyOffPolicy("SATURDAY,SUNDAY");
        stubSandwich("BOTH", null, true);
        LocalDate friday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.FRIDAY));
        LeaveRequest fridayLeave = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(annual)
                .startDate(friday).endDate(friday).totalDays(BigDecimal.ONE).status("PENDING").employeeReason("x")
                .durationType(LeaveDurationType.FULL_DAY).createdAt(java.time.LocalDateTime.now().minusDays(2)).build();
        java.util.TreeMap<LocalDate, BigDecimal> w = new java.util.TreeMap<>(Map.of(friday.plusDays(3), BigDecimal.ONE));
        java.util.TreeMap<LocalDate, BigDecimal> sw = new java.util.TreeMap<>(Map.of(friday.plusDays(1), BigDecimal.ONE, friday.plusDays(2), BigDecimal.ONE));
        LeaveRequest mondayLeave = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(annual)
                .startDate(friday.plusDays(3)).endDate(friday.plusDays(3)).totalDays(new BigDecimal("3")).status("PENDING")
                .employeeReason("y").durationType(LeaveDurationType.FULL_DAY).createdAt(java.time.LocalDateTime.now().minusDays(1))
                .dayCounts(new LeaveDayCounts(w, sw).toJson()).build();
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(fridayLeave.getId())).thenReturn(Optional.of(fridayLeave));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        // After the rejection only Monday's request is active.
        when(leaveRequestRepository.findActiveInRange(eq(employeeId), any(), any(), any())).thenReturn(List.of(mondayLeave));

        leaveService.reject(fridayLeave.getId(), "No", managerEmail);

        assertEquals(0, BigDecimal.ONE.compareTo(mondayLeave.getTotalDays()));
        assertEquals(0, LeaveDayCounts.parse(mondayLeave.getDayCounts()).sandwichedTotal().signum());
        verify(auditService).log(eq(managerId), eq("LEAVE_REQUEST_RECALCULATED"), eq(mondayLeave.getId()), any(), any());
    }

    @Test
    void submitRequest_weekendAllowedWhenPolicyDoesNotMarkItOff() {
        stubWeeklyOffPolicy("MONDAY");
        LocalDate friday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.FRIDAY));

        assertEquals(0, new BigDecimal("3").compareTo(submitAnnual(friday, friday.plusDays(2)).getTotalDays()));
        // ...but Monday is this policy's off day: still allowed (LV-07), just not counted.
        clearInvocations(leaveRequestRepository);
        assertEquals(0, new BigDecimal("3").compareTo(submitAnnual(friday, friday.plusDays(3)).getTotalDays()));
        clearInvocations(leaveRequestRepository);
        assertRejected(friday.plusDays(3), friday.plusDays(3), "weekly-off day under your Weekly Off Policy");
    }

    /**
     * {@code employeeWeeklyOffPolicyAssignmentResolver}/{@code weeklyOffPolicyVersionResolver} are
     * left completely unstubbed (empty history, the Mockito default for a collection-returning
     * method) — the D1 no-silently-assigned-policy fallback to Saturday/Sunday, the same one
     * WorkingDayService itself falls back to, must still gate this leave request.
     */
    @Test
    void submitRequest_employeeWithNoWeeklyOffPolicyAssignment_fallsBackToSaturdaySunday() {
        LocalDate saturday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.SATURDAY));

        assertEquals(0, BigDecimal.ONE.compareTo(submitAnnual(saturday.minusDays(1), saturday).getTotalDays()));
        clearInvocations(leaveRequestRepository);
        assertRejected(saturday, saturday, "Saturday");
    }

    /**
     * A policy REASSIGNMENT landing inside the requested range must only affect dates from its own
     * effective date onward — resolved per date, never once for the whole range. If this
     * incorrectly used only the latest/"current" assignment for every date, the Monday at the start
     * of this range would be wrongly rejected (it's the NEW policy's off day), even though on that
     * actual date the OLD policy (which doesn't mark Monday off) was still the one in effect.
     */
    @Test
    void submitRequest_policyReassignmentWithinRange_eachDateUsesItsOwnGoverningPolicy() {
        LocalDate monday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LocalDate wednesday = monday.plusDays(2);
        WeeklyOffPolicy oldPolicy = WeeklyOffPolicy.builder().id(UUID.randomUUID()).name("Old Policy").offDays("FRIDAY").build();
        WeeklyOffPolicy newPolicy = WeeklyOffPolicy.builder().id(UUID.randomUUID()).name("New Policy").offDays("MONDAY").build();
        when(employeeWeeklyOffPolicyAssignmentResolver.resolveHistoryBatch(any())).thenReturn(Map.of(employeeId, List.of(
                EmployeeWeeklyOffPolicyAssignment.builder().employeeUserId(employeeId).weeklyOffPolicy(oldPolicy).effectiveFrom(monday.minusYears(1)).build(),
                EmployeeWeeklyOffPolicyAssignment.builder().employeeUserId(employeeId).weeklyOffPolicy(newPolicy).effectiveFrom(wednesday).build())));
        when(weeklyOffPolicyVersionResolver.resolveHistoryBatch(any())).thenReturn(Map.of(
                oldPolicy.getId(), List.of(WeeklyOffPolicyVersion.builder().weeklyOffPolicy(oldPolicy).offDays("FRIDAY").effectiveFrom(monday.minusYears(1)).build()),
                newPolicy.getId(), List.of(WeeklyOffPolicyVersion.builder().weeklyOffPolicy(newPolicy).offDays("MONDAY").effectiveFrom(monday.minusYears(1)).build())));

        // Monday-Thursday: Monday/Tuesday are still governed by oldPolicy (Friday off, irrelevant
        // here); the reassignment to newPolicy (Monday off) only takes effect Wednesday — so every
        // date in this range is a working day.
        assertEquals(0, new BigDecimal("4").compareTo(submitAnnual(monday, monday.plusDays(3)).getTotalDays()));

        // The following Monday, however, is fully governed by newPolicy and is rejected.
        clearInvocations(leaveRequestRepository);
        LocalDate nextMonday = monday.plusWeeks(1);
        assertRejected(nextMonday, nextMonday, "it is a weekly-off day");
    }

    /**
     * A policy-DEFINITION edit (same policy identity, new WeeklyOffPolicyVersion) landing inside
     * the requested range — the same per-date resolution guarantee one level deeper than the
     * reassignment test above.
     */
    @Test
    void submitRequest_policyVersionChangeWithinRange_eachDateUsesItsOwnGoverningVersion() {
        LocalDate monday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LocalDate wednesday = monday.plusDays(2);
        WeeklyOffPolicy policy = WeeklyOffPolicy.builder().id(UUID.randomUUID()).name("Policy").offDays("MONDAY").build();
        when(employeeWeeklyOffPolicyAssignmentResolver.resolveHistoryBatch(any())).thenReturn(Map.of(employeeId, List.of(
                EmployeeWeeklyOffPolicyAssignment.builder().employeeUserId(employeeId).weeklyOffPolicy(policy).effectiveFrom(monday.minusYears(1)).build())));
        when(weeklyOffPolicyVersionResolver.resolveHistoryBatch(any())).thenReturn(Map.of(policy.getId(), List.of(
                WeeklyOffPolicyVersion.builder().weeklyOffPolicy(policy).offDays("FRIDAY").effectiveFrom(monday.minusYears(1)).build(),
                WeeklyOffPolicyVersion.builder().weeklyOffPolicy(policy).offDays("MONDAY").effectiveFrom(wednesday).build())));

        // Monday is still governed by the OLD version (Friday off) — the edit to "Monday off"
        // doesn't take effect until Wednesday.
        assertEquals(0, new BigDecimal("4").compareTo(submitAnnual(monday, monday.plusDays(3)).getTotalDays()));

        clearInvocations(leaveRequestRepository);
        LocalDate nextMonday = monday.plusWeeks(1);
        assertRejected(nextMonday, nextMonday, "it is a weekly-off day");
    }

    /** Boundary: a date exactly ON the new version's effectiveFrom already uses the NEW version, not the old one — mirrors WeeklyOffPolicyVersionResolver's own inclusive "<=" boundary test. */
    @Test
    void submitRequest_dateExactlyOnPolicyVersionChange_usesTheNewVersionOnThatBoundaryDate() {
        LocalDate changeDate = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.WEDNESDAY));
        WeeklyOffPolicy policy = WeeklyOffPolicy.builder().id(UUID.randomUUID()).name("Policy").offDays("WEDNESDAY").build();
        when(employeeWeeklyOffPolicyAssignmentResolver.resolveHistoryBatch(any())).thenReturn(Map.of(employeeId, List.of(
                EmployeeWeeklyOffPolicyAssignment.builder().employeeUserId(employeeId).weeklyOffPolicy(policy).effectiveFrom(changeDate.minusYears(1)).build())));
        when(weeklyOffPolicyVersionResolver.resolveHistoryBatch(any())).thenReturn(Map.of(policy.getId(), List.of(
                WeeklyOffPolicyVersion.builder().weeklyOffPolicy(policy).offDays("FRIDAY").effectiveFrom(changeDate.minusYears(1)).build(),
                WeeklyOffPolicyVersion.builder().weeklyOffPolicy(policy).offDays("WEDNESDAY").effectiveFrom(changeDate).build())));

        assertRejected(changeDate, changeDate, "it is a weekly-off day");
    }

    private void stubLocationHoliday(LocalDate date) {
        Location location = Location.builder().id(UUID.randomUUID()).build();
        when(employeeRepository.findById(employeeId))
                .thenReturn(Optional.of(Employee.builder().userId(employeeId).location(location).build()));
        when(holidayRepository.findByLocation_IdAndActiveTrueOrderByHolidayDateAsc(location.getId()))
                .thenReturn(List.of(Holiday.builder().holidayName("Diwali").holidayDate(date).location(location).build()));
    }

    @Test
    void submitRequest_rangeIncludingHoliday_skipsIt_andAHolidayAloneIsRejected() {
        LocalDate monday = LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        stubLocationHoliday(monday.plusDays(2));

        assertEquals(0, new BigDecimal("4").compareTo(submitAnnual(monday, monday.plusDays(4)).getTotalDays()));
        clearInvocations(leaveRequestRepository);
        assertRejected(monday.plusDays(2), monday.plusDays(2), "it is a holiday (Diwali)");
    }

    @Test
    void submitRequest_halfDay_countsAsHalfDay() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate day = LocalDate.now().plusDays(1);
        stubWorkingDays(day);
        LeaveRequestResponse resp = leaveService.submitRequest(request(day, day, true, "Doctor"), employeeEmail);

        assertEquals(new BigDecimal("0.5"), resp.getTotalDays());
    }

    // Regression test for the "Request Leave: Unexpected error" bug: LeaveRequest.durationType is
    // NOT NULL at the DB level (see V140__add_leave_duration_type.sql). A save() call that leaves
    // it unset (e.g. relying only on the entity's @Builder.Default without submitRequest also
    // setting it explicitly) compiles and passes every mock-based assertion above, but fails with
    // a NOT NULL constraint violation the moment it hits a real database — exactly what reproduced
    // against the running app. Asserting the field on the object actually passed to save() is what
    // catches that class of bug in a pure-mock unit test.
    @Test
    void submitRequest_persistsDurationType_mirroringIsHalfDay() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        ArgumentCaptor<LeaveRequest> captor = ArgumentCaptor.forClass(LeaveRequest.class);

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        leaveService.submitRequest(request(start, start.plusDays(1), false, "Full day"), employeeEmail);
        LocalDate day = LocalDate.now().plusDays(10).with(TemporalAdjusters.nextOrSame(DayOfWeek.WEDNESDAY)); // a weekday
        leaveService.submitRequest(request(day, day, true, "Half day"), employeeEmail);

        verify(leaveRequestRepository, times(2)).save(captor.capture());
        List<LeaveRequest> saved = captor.getAllValues();
        assertEquals(LeaveDurationType.FULL_DAY, saved.get(0).getDurationType());
        assertNull(saved.get(0).getLeaveHours());
        assertEquals(LeaveDurationType.HALF_DAY, saved.get(1).getDurationType());
        assertNull(saved.get(1).getLeaveHours());
    }

    @Test
    void submitRequest_hourly_convertsHoursToDays_andChecksThePlanRules() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        LocalDate day = LocalDate.now().plusDays(10).with(TemporalAdjusters.nextOrSame(DayOfWeek.WEDNESDAY));
        CreateLeaveRequestRequest req = request(day, day, false, "Appointment");
        req.setHours(new BigDecimal("2"));

        LeaveRequestResponse resp = leaveService.submitRequest(req, employeeEmail);

        assertEquals(new BigDecimal("0.25"), resp.getTotalDays());
        assertEquals(LeaveDurationType.HOURLY, resp.getDurationType());
        assertEquals(new BigDecimal("2"), resp.getHours());
        ArgumentCaptor<LeaveRuleValidator.Candidate> c = ArgumentCaptor.forClass(LeaveRuleValidator.Candidate.class);
        verify(ruleValidator).validate(c.capture(), any(), eq(false));
        assertEquals(new BigDecimal("2"), c.getValue().hours());
        assertFalse(c.getValue().hasAttachment());
    }

    @Test
    void submitRequest_hourly_mustBeOneDayAndLessThanAFullDay() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        LocalDate day = LocalDate.now().plusDays(10).with(TemporalAdjusters.nextOrSame(DayOfWeek.WEDNESDAY));
        CreateLeaveRequestRequest twoDays = request(day, day.plusDays(1), false, "x");
        twoDays.setHours(new BigDecimal("2"));
        assertEquals("Leave by the hour must use the same start and end date",
                assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(twoDays, employeeEmail)).getMessage());
        CreateLeaveRequestRequest fullDay = request(day, day, false, "x");
        fullDay.setHours(new BigDecimal("8"));
        assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(fullDay, employeeEmail));
        CreateLeaveRequestRequest offStep = request(day, day, false, "x");
        offStep.setHours(new BigDecimal("1.25"));
        assertEquals("Leave by the hour is in steps of 0.5 hour (e.g. 1, 1.5, 2).",
                assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(offStep, employeeEmail)).getMessage());
    }

    @Test
    void submitRequest_withAttachment_storesItAndTellsTheRulesThereIsOne() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            r.setId(UUID.randomUUID());
            return r;
        });
        when(planRuleService.ruleFor(any(), any(), any())).thenReturn(Optional.empty());
        LocalDate day = LocalDate.now().plusDays(10).with(TemporalAdjusters.nextOrSame(DayOfWeek.WEDNESDAY));
        var file = new org.springframework.mock.web.MockMultipartFile("attachment", "note.pdf", "application/pdf", new byte[]{1, 2, 3});

        leaveService.submitRequest(request(day, day, false, "Sick"), file, employeeEmail);

        ArgumentCaptor<LeaveRuleValidator.Candidate> c = ArgumentCaptor.forClass(LeaveRuleValidator.Candidate.class);
        verify(ruleValidator).validate(c.capture(), any(), eq(false));
        assertTrue(c.getValue().hasAttachment());
        ArgumentCaptor<com.nforce.onehr.entity.LeaveRequestAttachment> saved =
                ArgumentCaptor.forClass(com.nforce.onehr.entity.LeaveRequestAttachment.class);
        verify(attachmentRepository).save(saved.capture());
        assertEquals("note.pdf", saved.getValue().getFileName());
        assertEquals(3, saved.getValue().getSizeBytes());
    }

    @Test
    void submitRequest_aRuleViolation_isNotSaved() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        doThrow(new IllegalArgumentException("Annual Leave requests can be at most 1 day (this one is 2 days)."))
                .when(ruleValidator).validate(any(), any(), anyBoolean());
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));

        assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(start, start.plusDays(1), false, "x"), employeeEmail));
        verify(leaveRequestRepository, never()).save(any());
    }

    /** Fixes the balance engine's "today" so the YE-04 viewing window doesn't depend on when the test runs. */
    private void todayIs(LocalDate today) {
        LeaveBalanceService real = (LeaveBalanceService) org.springframework.test.util.ReflectionTestUtils
                .getField(leaveService, "leaveBalanceService");
        LeaveBalanceService fixed = spy(real);
        lenient().doReturn(today).when(fixed).today();
        org.springframework.test.util.ReflectionTestUtils.setField(leaveService, "leaveBalanceService", fixed);
    }

    @Test
    void listMyBalances_nextYear_isTheReadOnlyExpectedView_andOtherYearsAreRefused() {
        todayIs(LocalDate.of(2026, 11, 15));
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByActiveTrueOrderByNameAsc()).thenReturn(List.of(annual));

        List<LeaveBalanceResponse> next = leaveService.listMyBalances(employeeEmail, 2027);
        assertEquals(1, next.size());
        assertTrue(next.get(0).isExpected());
        verify(leaveBalanceRepository, never()).insertIfAbsent(any(), any(), anyInt(), any());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.listMyBalances(employeeEmail, 2028));
        assertEquals("Leave balances can be viewed for 2026 or 2027 only.", ex.getMessage());
    }

    /** YE-04 gap: next year's expected balance is not served before 1 November, even when the API is called directly. */
    @Test
    void nextYearsBalances_areRefusedBefore1November_forTheEmployeeAndForMyTeam() {
        todayIs(LocalDate.of(2026, 6, 15));
        lenient().when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        lenient().when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));

        IllegalArgumentException mine = assertThrows(IllegalArgumentException.class,
                () -> leaveService.listMyBalances(employeeEmail, 2027));
        assertEquals("Leave balances for 2027 can be viewed from 1 November 2026.", mine.getMessage());
        IllegalArgumentException team = assertThrows(IllegalArgumentException.class,
                () -> leaveService.listTeamBalances(managerEmail, 2027));
        assertEquals("Leave balances for 2027 can be viewed from 1 November 2026.", team.getMessage());
        verify(historyRepository, never()).findCurrentDirectReportIds(any());

        IllegalArgumentException other = assertThrows(IllegalArgumentException.class,
                () -> leaveService.listMyBalances(employeeEmail, 2025));
        assertEquals("Leave balances can be viewed for 2026 only.", other.getMessage());
    }

    @Test
    void requireViewableYear_opensNextYearOn1November_andFollowsTheConfiguredLeaveYear() {
        assertThrows(IllegalArgumentException.class, () -> LeaveService.requireViewableYear(2027, LocalDate.of(2026, 10, 31)));
        assertEquals(2027, LeaveService.requireViewableYear(2027, LocalDate.of(2026, 11, 1)));
        assertEquals(2026, LeaveService.requireViewableYear(null, LocalDate.of(2026, 6, 15)));
        assertEquals(2026, LeaveService.requireViewableYear(2026, LocalDate.of(2026, 6, 15)));

        LeaveYear.setStartMonth(4); // April-March: FY 2026-27 ends 31 March 2027, so FY 2027-28 opens on 1 February 2027
        try {
            IllegalArgumentException early = assertThrows(IllegalArgumentException.class,
                    () -> LeaveService.requireViewableYear(2027, LocalDate.of(2027, 1, 31)));
            assertEquals("Leave balances for FY 2027-28 can be viewed from 1 February 2027.", early.getMessage());
            assertEquals(2027, LeaveService.requireViewableYear(2027, LocalDate.of(2027, 2, 1)));
        } finally {
            LeaveYear.setStartMonth(1);
        }
    }

    @Test
    void requestResponse_showsAPerYearBreakdown_onlyForACrossYearRequest() {
        LeaveRequest crossYear = LeaveRequest.builder().startDate(LocalDate.of(2026, 12, 29)).endDate(LocalDate.of(2027, 1, 1))
                .totalDays(new BigDecimal("4")).build();
        Map<Integer, BigDecimal> split = LeaveService.yearBreakdown(crossYear);
        assertEquals(0, new BigDecimal("3").compareTo(split.get(2026)));
        assertEquals(0, BigDecimal.ONE.compareTo(split.get(2027)));
        assertNull(LeaveService.yearBreakdown(LeaveRequest.builder().startDate(LocalDate.of(2026, 12, 1))
                .endDate(LocalDate.of(2026, 12, 3)).totalDays(new BigDecimal("3")).build()));
    }

    /**
     * 24-Dec-2026 .. 02-Jan-2027 with weekly offs on 26/27 Dec and 2 Jan: 8 + 2 calendar days in the range, but only
     * 6 + 1 = 7 are charged. The per-year split must follow the charged days so it adds up to the request's total.
     */
    @Test
    void requestResponse_perYearBreakdown_isTheDaysActuallyCharged_notTheCalendarDaysOfTheRange() {
        java.util.NavigableMap<LocalDate, BigDecimal> working = new java.util.TreeMap<>();
        for (LocalDate d : List.of(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 28),
                LocalDate.of(2026, 12, 29), LocalDate.of(2026, 12, 30), LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 1))) {
            working.put(d, BigDecimal.ONE);
        }
        LeaveRequest crossYear = LeaveRequest.builder().startDate(LocalDate.of(2026, 12, 24)).endDate(LocalDate.of(2027, 1, 2))
                .totalDays(new BigDecimal("7"))
                .dayCounts(new LeaveDayCounts(working, new java.util.TreeMap<>()).toJson()).build();

        Map<Integer, BigDecimal> split = LeaveService.yearBreakdown(crossYear);

        assertEquals(0, new BigDecimal("6").compareTo(split.get(2026)));
        assertEquals(0, BigDecimal.ONE.compareTo(split.get(2027)));
        assertEquals(0, crossYear.getTotalDays().compareTo(split.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)));
    }

    // ── YE-03 enhancement: multi-day requests that start / end with a half day ──────────────────

    private CreateLeaveRequestRequest edgeRequest(LocalDate start, LocalDate end, String startSession, String endSession) {
        CreateLeaveRequestRequest req = request(start, end, false, "Travel");
        req.setStartSession(startSession);
        req.setEndSession(endSession);
        return req;
    }

    @Test
    void submitRequest_twoDaysStartingSecondHalfEndingFirstHalf_takesOneDay_andStoresTheSessions() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        ArgumentCaptor<LeaveRequest> captor = ArgumentCaptor.forClass(LeaveRequest.class);

        LocalDate mon = weekdayFrom(LocalDate.now().plusDays(1));
        stubWorkingDays(mon);
        LeaveRequestResponse resp = leaveService.submitRequest(edgeRequest(mon, mon.plusDays(1), "SECOND_HALF", "FIRST_HALF"), employeeEmail);

        assertEquals(0, new BigDecimal("1").compareTo(resp.getTotalDays()));
        assertEquals("SECOND_HALF", resp.getStartSession());
        assertEquals("FIRST_HALF", resp.getEndSession());
        verify(leaveRequestRepository).save(captor.capture());
        LeaveRequest saved = captor.getValue();
        assertFalse(saved.isHalfDay());
        assertEquals(LeaveDurationType.FULL_DAY, saved.getDurationType());
        assertEquals("SECOND_HALF", saved.getStartSession());
        assertEquals("FIRST_HALF", saved.getEndSession());
        LeaveDayCounts counts = LeaveDayCounts.parse(saved.getDayCounts());
        assertEquals(0, new BigDecimal("0.5").compareTo(counts.working().get(mon)));
        assertEquals(0, new BigDecimal("0.5").compareTo(counts.working().get(mon.plusDays(1))));
        // The plan's "half day allowed" rule applies to half-day edges too.
        ArgumentCaptor<LeaveRuleValidator.Candidate> c = ArgumentCaptor.forClass(LeaveRuleValidator.Candidate.class);
        verify(ruleValidator).validate(c.capture(), any(), eq(false));
        assertTrue(c.getValue().halfDay());
    }

    @Test
    void submitRequest_fullDaySessions_areStoredAsFullDays() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate mon = weekdayFrom(LocalDate.now().plusDays(1));
        stubWorkingDays(mon);
        // Starting in the first half and ending in the second half is the whole of both days.
        LeaveRequestResponse resp = leaveService.submitRequest(edgeRequest(mon, mon.plusDays(2), "FIRST_HALF", "SECOND_HALF"), employeeEmail);
        assertEquals(0, new BigDecimal("3").compareTo(resp.getTotalDays()));
        assertNull(resp.getStartSession());
        assertNull(resp.getEndSession());
    }

    @Test
    void submitRequest_halfDayEdges_areRefusedOnOneDate_withHalfDay_orWhenThePlanDisallowsHalfDays() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate mon = weekdayFrom(LocalDate.now().plusDays(1));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(edgeRequest(mon, mon, "SECOND_HALF", null), employeeEmail));
        assertTrue(e.getMessage().contains("more than one date"), e.getMessage());

        CreateLeaveRequestRequest both = edgeRequest(mon, mon.plusDays(1), "SECOND_HALF", null);
        both.setHalfDay(true);
        both.setHalfDaySession(LeaveHalfDaySession.FIRST_HALF);
        assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(both, employeeEmail));

        e = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(edgeRequest(mon, mon.plusDays(1), "MORNING", null), employeeEmail));
        assertTrue(e.getMessage().contains("First Half or Second Half"), e.getMessage());
    }

    @Test
    void edgesOf_mapsTheSessionsToHalfDayEdges() {
        LocalDate mon = weekdayFrom(LocalDate.now().plusDays(1));
        assertEquals(new LeaveDayCalculator.Edges(true, true), LeaveService.edgesOf(edgeRequest(mon, mon.plusDays(1), "SECOND_HALF", "FIRST_HALF")));
        assertEquals(new LeaveDayCalculator.Edges(true, false), LeaveService.edgesOf(edgeRequest(mon, mon.plusDays(1), "SECOND_HALF", "SECOND_HALF")));
        assertEquals(new LeaveDayCalculator.Edges(false, true), LeaveService.edgesOf(edgeRequest(mon, mon.plusDays(1), "FIRST_HALF", "FIRST_HALF")));
        assertEquals(LeaveDayCalculator.Edges.NONE, LeaveService.edgesOf(edgeRequest(mon, mon.plusDays(1), null, "")));
        // The full-day sessions on a single date are fine (nothing is halved).
        assertEquals(LeaveDayCalculator.Edges.NONE, LeaveService.edgesOf(edgeRequest(mon, mon, "FIRST_HALF", "SECOND_HALF")));
    }

    @Test
    void submitRequest_halfDayAcrossMultipleDates_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));

        LocalDate start = LocalDate.now();
        assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(start, start.plusDays(1), true, "x"), employeeEmail));
    }

    @Test
    void submitRequest_exceedingBalance_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("2"), BigDecimal.ZERO)));

        // A 5-day span used to be fine here since only the day count mattered; a 4-day Mon-Fri
        // span (anchored to the next Monday-or-today, never a raw "today") still exceeds the
        // 2-day balance just as well, without risking the Saturday/Sunday the Weekly Off Policy
        // default fallback now gates (Phase 4).
        LocalDate start = weekInOneYear(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(start, start.plusDays(4), false, "Too long"), employeeEmail));
        assertEquals("Not enough " + start.getYear() + " Annual Leave: 2 days available, 5 requested.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    // ── Leave Type Paid/Unpaid classification ───────────────────────────────────────────────

    @Test
    void submitRequest_unpaidLeaveType_isRejected_whenPaidBalanceIsAvailable() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("LOP")).thenReturn(Optional.of(lossOfPay));
        // 10 days still available on the (paid) Annual balance.
        stubBalance(balanceOf(new BigDecimal("15"), new BigDecimal("5")));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request("LOP", start, start.plusDays(2), false, "Unpaid trip"), employeeEmail));
        assertEquals("You cannot apply for unpaid leave because you still have paid leave available: 10 days of Annual Leave. Use your paid leave first.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_unpaidLeaveType_isAllowed_whenNoPaidBalanceRemains() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("LOP")).thenReturn(Optional.of(lossOfPay));
        // Fully exhausted — nothing left to use before going unpaid.
        stubBalance(balanceOf(new BigDecimal("15"), new BigDecimal("15")));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(
                request("LOP", start, start.plusDays(2), false, "Unpaid trip"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        assertEquals(new BigDecimal("3"), resp.getTotalDays());
        assertEquals(LeaveTypeClassification.UNPAID, resp.getLeaveTypeClassification());
        // Confirms an Unpaid submission itself still never deducts from or writes to any balance
        // row — it only reads the paid balances to confirm none remain available.
        verify(leaveBalanceRepository, never()).save(any());
    }

    @Test
    void submitRequest_unpaidLeaveType_isAllowed_whenEmployeeHasNoBalanceRowsAtAll() {
        // No LeaveBalance rows at all (e.g. opening balances not yet seeded) must not be read as
        // "balance available" — Unpaid still has to be reachable, not blocked by treating an empty
        // list as a positive balance.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("LOP")).thenReturn(Optional.of(lossOfPay));
                when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(
                request("LOP", start, start.plusDays(2), false, "Unpaid trip"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void submitRequest_unpaidLeaveType_rejected_whileAnyPaidTypeHasDaysLeft_evenIfAnotherIsBelowZero() {
        // Annual taken 3 days in advance, Casual still 1.25 (-1.75 in total): Casual must be used first.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("LOP")).thenReturn(Optional.of(lossOfPay));
        stubBalance(balanceOf(annual, new BigDecimal("12"), new BigDecimal("15")));
        stubBalance(balanceOf(casual, new BigDecimal("1.25"), BigDecimal.ZERO));

        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request("LOP", start, start.plusDays(2), false, "Unpaid trip"), employeeEmail));
        assertEquals("You cannot apply for unpaid leave because you still have paid leave available: 1.25 days of Casual Leave. Use your paid leave first.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_unpaidLeaveType_isAllowed_whenEveryPaidTypeIsAtOrBelowZero() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("LOP")).thenReturn(Optional.of(lossOfPay));
        stubBalance(balanceOf(annual, new BigDecimal("12"), new BigDecimal("15")));
        stubBalance(balanceOf(casual, new BigDecimal("3"), new BigDecimal("3")));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(
                request("LOP", start, start.plusDays(2), false, "Unpaid trip"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void approve_unpaidLeaveType_doesNotDeductAnyBalance() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(lossOfPay).startDate(LocalDate.now()).endDate(LocalDate.now().plusDays(2))
                .totalDays(new BigDecimal("3")).status("PENDING").employeeReason("Unpaid trip").build();

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // Example from the spec: an employee's 10-day Paid balance must read exactly 10 after
        // approving a 3-day Unpaid (Loss of Pay) request — proven here by never touching the
        // balance repository at all, rather than a balance object whose usedDays we'd otherwise
        // have to assert stayed at zero.
        LeaveRequestResponse approved = leaveService.approve(pending.getId(), managerEmail);

        assertEquals("APPROVED", approved.getStatus());
        assertEquals(LeaveTypeClassification.UNPAID, approved.getLeaveTypeClassification());
        verify(leaveBalanceRepository, never()).findByEmployeeUserIdAndLeaveTypeIdAndYear(any(), any(), any());
        verify(leaveBalanceRepository, never()).save(any());
    }

    // ── Unpaid leave blocked while an applicable paid balance is available ──────────────────
    //
    // Driven purely by LeaveType#classification (see LeaveService#hasAnyPositivePaidBalance) —
    // no leave-type name/code is hardcoded, so this must hold for every Unpaid-classified type.

    @Test
    void submitRequest_unpaidLeaveType_rejectedWhenPaidBalanceAvailable() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("LOP")).thenReturn(Optional.of(lossOfPay));
        stubBalance(balanceOf(annual, new BigDecimal("15"), BigDecimal.ZERO));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request("LOP", start, start.plusDays(2), false, "Unpaid trip"), employeeEmail));
        assertEquals("You cannot apply for unpaid leave because you still have paid leave available: 15 days of Annual Leave. Use your paid leave first.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_anotherUnpaidLeaveType_alsoRejectedWhenPaidBalanceAvailable() {
        // Same rule, a different Unpaid-classified type — proves the check isn't tied to "LOP".
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("SABBATICAL")).thenReturn(Optional.of(sabbatical));
        stubBalance(balanceOf(annual, new BigDecimal("15"), BigDecimal.ZERO));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request("SABBATICAL", start, start.plusDays(1), false, "Career break"), employeeEmail));
        assertEquals("You cannot apply for unpaid leave because you still have paid leave available: 15 days of Annual Leave. Use your paid leave first.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_paidLeaveType_unaffectedByTheUnpaidBlockingRule() {
        // Existing Paid-type behavior preserved: the new rule only ever evaluates for Unpaid
        // types, so a Paid submission never even calls the new balance-scan repository method.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(request(start, start.plusDays(2), false, "Vacation"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        verify(leaveBalanceRepository, never()).findByEmployeeUserIdAndYear(any(), any());
    }

    @Test
    void submitRequest_unpaidLeaveType_allowedWhenPaidBalanceIsZero() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("LOP")).thenReturn(Optional.of(lossOfPay));
        stubBalance(balanceOf(annual, new BigDecimal("15"), new BigDecimal("15"))); // fully consumed
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(
                request("LOP", start, start.plusDays(2), false, "Unpaid trip"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void submitRequest_unpaidLeaveType_allowedWhenNoPaidBalanceRowExists() {
        // No LeaveBalance rows configured at all for this employee/year — "no applicable paid
        // balance" must be treated as zero (existing Unpaid behavior), not as an error.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("LOP")).thenReturn(Optional.of(lossOfPay));
                when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(
                request("LOP", start, start.plusDays(2), false, "Unpaid trip"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    // ── Status-aware annual-leave-limit enforcement ─────────────────────────────────────────
    //
    // No CANCELLED status and no update/edit endpoint exist anywhere in this codebase for leave
    // (confirmed by repo-wide search) — only PENDING, APPROVED, REJECTED. Per the existing status
    // model, only these three are covered below; nothing was invented for the other two.

    @Test
    void submitRequest_exactlyEqualToAvailableBalance_isAccepted() {
        // Boundary: requested == available must ACCEPT, not reject (item 2/15 — quota fully used
        // but not exceeded).
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), new BigDecimal("11"))));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)); // Mon-Thu, never a weekly off
        // 15 - 11 = 4 available; request exactly 4 days (inclusive 4-day range).
        LeaveRequestResponse resp = leaveService.submitRequest(request(start, start.plusDays(3), false, "Exact fit"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void submitRequest_oneDayAboveAvailableBalance_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), new BigDecimal("11"))));

        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        // 4 available; requesting 5 (one day over) must be rejected.
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(start, start.plusDays(4), false, "One day too many"), employeeEmail));
        assertEquals("Not enough " + start.getYear() + " Annual Leave: 4 days available, 5 requested.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_halfDayRequest_exactlyEqualToHalfDayAvailableBalance_isAccepted() {
        // Fractional boundary using the actual half-day duration path (0.5), not a whole-day
        // range standing in for a fraction.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), new BigDecimal("14.5"))));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate day = LocalDate.now();
        stubWorkingDays(day);
        // 15 - 14.5 = 0.5 available; a half-day request exactly matches it.
        LeaveRequestResponse resp = leaveService.submitRequest(request(day, day, true, "Last half day"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        assertEquals(new BigDecimal("0.5"), resp.getTotalDays());
    }

    @Test
    void submitRequest_halfDayRequest_exceedingZeroBalance_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), new BigDecimal("15"))));

        LocalDate day = LocalDate.now();
        stubWorkingDays(day);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day, day, true, "No balance left"), employeeEmail));
        assertEquals("Not enough " + day.getYear() + " Annual Leave: 0 days available, 0.5 requested.", ex.getMessage());
    }

    @Test
    void submitRequest_existingPendingRequestsReserveBalance_blockingASecondRequestThatWouldExceedQuota() {
        // Core requirement: PENDING is reserved, so two requests that individually fit can still
        // collectively exceed quota and must be blocked on the second submission.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), BigDecimal.ZERO)));
        stubPendingReserved(new BigDecimal("13")); // an earlier PENDING request already reserved 13 of 15

        // Three days that stay inside one year, even when the test runs at the end of December.
        LocalDate today = LocalDate.now();
        LocalDate start = today.getMonthValue() == 12 && today.getDayOfMonth() > 29 ? LocalDate.of(today.getYear() + 1, 1, 4) : today; // past dates are refused
        stubWorkingDays(start);
        // Only 2 days available (15 - 0 - 13); requesting 3 must be rejected.
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(start, start.plusDays(2), false, "Third request"), employeeEmail));
        assertEquals("Not enough " + start.getYear() + " Annual Leave: 2 days available, 3 requested.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_pendingPlusApproved_cannotCollectivelyExceedQuota() {
        // Approved (via usedDays) and Pending (via the reserved-sum) are both subtracted from the
        // same quota — neither alone tells the whole story.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), new BigDecimal("5")))); // 5 approved
        stubPendingReserved(new BigDecimal("6")); // 6 pending
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)); // Mon-Thu, never a weekly off
        // Available = 15 - 5 - 6 = 4. Requesting 4 succeeds, 4.5 fails (matches section 5 example).
        LeaveRequestResponse ok = leaveService.submitRequest(request(start, start.plusDays(3), false, "Fits exactly"), employeeEmail);
        assertEquals("PENDING", ok.getStatus());
    }

    @Test
    void submitRequest_pendingPlusApproved_overLimit_isRejected() {
        // Exact numbers from the spec's section-5 example: approved=5, pending=6 -> available=4.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), new BigDecimal("5"))));
        stubPendingReserved(new BigDecimal("6"));

        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        // Available = 4; requesting 5 days (one over) must be rejected — the real-request
        // equivalent of the spec's "4.5 days -> REJECT" (a single request's duration is always a
        // whole-day range or exactly 0.5, per the existing duration calculation; any amount over
        // the available 4 is rejected the same way).
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(start, start.plusDays(4), false, "Over by one"), employeeEmail));
        assertEquals("Not enough " + start.getYear() + " Annual Leave: 4 days available, 5 requested.", ex.getMessage());
    }

    @Test
    void submitRequest_rejectedRequestsDoNotReserveBalance() {
        // A REJECTED request's days were never added to the PENDING-reserved sum in the first
        // place (the repository query filters status = 'PENDING'), so a full-quota request must
        // still succeed even though a same-size request was previously rejected. The quota is
        // scaled down to 5 (Mon-Fri) rather than the original 15: a 15-day CONSECUTIVE calendar
        // span is no longer something any Weekly Off Policy allows (Phase 4) — it would always
        // include multiple real weekly-off days — so this proves the same "no prior reservation"
        // code path with a span that's actually achievable.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("5"), BigDecimal.ZERO)));
        stubPendingReserved(BigDecimal.ZERO); // the earlier REJECTED request contributes nothing here
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(
                request(start, start.plusDays(4), false, "Full quota, previous request was rejected"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        assertEquals(new BigDecimal("5"), resp.getTotalDays());
    }

    @Test
    void submitRequest_zeroAvailableBalance_blocksAnyNewRequest() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), new BigDecimal("15")))); // fully consumed

        LocalDate day = LocalDate.now();
        stubWorkingDays(day);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day, day, true, "Half day"), employeeEmail));
        assertEquals("Not enough " + day.getYear() + " Annual Leave: 0 days available, 0.5 requested.", ex.getMessage());
    }

    // ── Previous-date and overlapping-request restrictions ─────────────────────────────────

    @Test
    void submitRequest_startDateInThePast_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));

        LocalDate yesterday = LocalDate.now().minusDays(1);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(yesterday, yesterday, false, "Too late"), employeeEmail));
        assertEquals("Leave cannot be requested for a date before today", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_today_withNoExistingRequestForToday_isAllowed() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        // existsBy...(PENDING, APPROVED) is unstubbed here -> defaults to false, i.e. no
        // existing overlapping request.

        LocalDate today = LocalDate.now();
        stubWorkingDays(today);
        LeaveRequestResponse resp = leaveService.submitRequest(request(today, today, false, "Same day"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void submitRequest_today_withExistingPendingRequestForToday_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate today = LocalDate.now();
        stubWorkingDays(today);
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(today), eq(today)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(today, today, false, "Second request today"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_today_withExistingApprovedRequestForToday_isRejected() {
        // Same repository call as the PENDING case above (the query checks status IN
        // (PENDING, APPROVED) in one shot) — covered separately since both statuses are an
        // explicit, independent requirement.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate today = LocalDate.now();
        stubWorkingDays(today);
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(today), eq(today)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(today, today, false, "Second request today"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_today_withOnlyRejectedRequestForToday_isAllowed() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        // A REJECTED-only day never matches the (PENDING, APPROVED) status filter, so the
        // repository call correctly returns false (default, left unstubbed) here.

        LocalDate today = LocalDate.now();
        stubWorkingDays(today);
        LeaveRequestResponse resp = leaveService.submitRequest(
                request(today, today, false, "Retry after earlier rejection"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void submitRequest_futureDate_existingBalanceAndDayCountBehaviorIsUnaffected() {
        // The overlap check now runs unconditionally (no more "only if start == today" gate) —
        // this confirms a future, non-overlapping request is still allowed and that the overlap
        // query IS invoked (with the new request's own range), not skipped.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(2);
        LocalDate end = start.plusDays(1);
        LeaveRequestResponse resp = leaveService.submitRequest(request(start, end, false, "Future trip"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        assertEquals(new BigDecimal("2"), resp.getTotalDays());
        verify(leaveRequestRepository).existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(end), eq(start));
    }

    // ── Overlap guard: regression coverage for arbitrary (not just same-day) date ranges ────

    @Test
    void submitRequest_singleDay_overlapsExistingPendingSingleDay_isRejected() {
        // Existing: day0 -> day0 | PENDING. New: day0 -> day0. Neither date is "today" — the
        // guard must fire purely on overlap, not on any relation to today.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate day0 = weekdayFrom(LocalDate.now().plusDays(30));
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day0), eq(day0)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day0, day0, false, "Same day, future"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_singleDay_overlapsExistingApprovedSingleDay_isRejected() {
        // Existing: day0 -> day0 | APPROVED. New: day0 -> day0.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate day0 = weekdayFrom(LocalDate.now().plusDays(30));
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day0), eq(day0)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day0, day0, false, "Same day, future"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_singleDay_overlapsOnlyExistingRejectedSingleDay_isAllowed() {
        // Existing: day0 -> day0 | REJECTED. New: day0 -> day0. REJECTED never blocks — the
        // repository call only ever matches PENDING/APPROVED, so it correctly returns false
        // (default, left unstubbed) here.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate day0 = weekdayFrom(LocalDate.now().plusDays(30));
        LeaveRequestResponse resp = leaveService.submitRequest(request(day0, day0, false, "Retry after rejection"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void submitRequest_futureOverlappingPendingRequest_isRejected() {
        // Existing: day0 -> day2 | PENDING. New: day1 -> day3 (partial overlap, both future).
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        // Anchored to a Monday (plusWeeks) so this 3-day range never lands on the Saturday/Sunday
        // the Weekly Off Policy default fallback now gates (Phase 4).
        LocalDate day1 = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(4);
        LocalDate day3 = day1.plusDays(2);
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day3), eq(day1)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day1, day3, false, "Overlaps an existing pending range"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_futureOverlappingRejectedRequest_isAllowed() {
        // Existing: day0 -> day2 | REJECTED. New: day1 -> day3 (same range as the PENDING case
        // above, but the existing request is REJECTED) — must be allowed.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // Anchored to a Monday (plusWeeks) so this 3-day range never lands on the Saturday/Sunday
        // the Weekly Off Policy default fallback now gates (Phase 4).
        LocalDate day1 = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(4);
        LocalDate day3 = day1.plusDays(2);
        LeaveRequestResponse resp = leaveService.submitRequest(
                request(day1, day3, false, "Prior overlapping request was rejected"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void submitRequest_nonOverlappingFutureRequest_isAllowed() {
        // Existing: day0 -> day2 | PENDING. New: day3 -> day5 — back-to-back but not overlapping
        // (existing ends day2, new starts day3), so it must be allowed. existsBy... is unstubbed
        // for this exact (day5, day3) argument pair -> defaults to false.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // Anchored to a Monday (plusWeeks) so this 3-day range never lands on the Saturday/Sunday
        // the Weekly Off Policy default fallback now gates (Phase 4).
        LocalDate day3 = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(5);
        LocalDate day5 = day3.plusDays(2);
        LeaveRequestResponse resp = leaveService.submitRequest(
                request(day3, day5, false, "Starts right after the existing request ends"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void submitRequest_overlappingRequestBelongsToAnotherEmployee_isAllowed() {
        // The overlap check is always scoped by actor.getId() (see LeaveService#submitRequest) —
        // a different employee ("Employee A", represented here by managerId) having an
        // overlapping PENDING/APPROVED request for the exact same dates can never affect this
        // employee's own submission, because the query is only ever run against actor.getId()
        // (employeeId here), never against any other employee's id.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate day0 = weekdayFrom(LocalDate.now().plusDays(30));
        // Explicitly false for THIS employee's id — "Employee A" having a same-dates overlap is
        // irrelevant since production code never queries by any id other than actor.getId().
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day0), eq(day0)))
                .thenReturn(false);

        LeaveRequestResponse resp = leaveService.submitRequest(request(day0, day0, false, "My own request"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        verify(leaveRequestRepository).existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day0), eq(day0));
        verify(leaveRequestRepository, never()).existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                eq(managerId), any(), any(), any());
    }

    @Test
    void submitRequest_multiDayRequest_overlapsExistingOnlyOnALaterDay_isRejected() {
        // Existing: day2 -> day2 | PENDING (a single day that falls in the MIDDLE of the new
        // request's range, not on its start date). New: day0 -> day4. The new request's start
        // date (day0) doesn't itself collide with anything, so this only passes if the guard
        // checks the new request's FULL range rather than just its start date. day0 is anchored to
        // a Monday (plusWeeks, not an arbitrary plusDays) so this 5-day Mon-Fri range never lands
        // on the Saturday/Sunday the Weekly Off Policy default fallback now gates (Phase 4).
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate day0 = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(11);
        LocalDate day4 = day0.plusDays(4);
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day4), eq(day0)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day0, day4, false, "Long trip"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_overlapQuery_isCalledWithTheNewRequestsOwnDateRange() {
        // Explicitly pins down the exact arguments passed to the repository: startDateAtOrBefore
        // must be the NEW request's end date and endDateAtOrAfter must be the NEW request's start
        // date — never "today" and never the existing request's own range.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // Anchored to a Monday (plusWeeks) so this 5-day Mon-Fri range never lands on the Saturday/
        // Sunday the Weekly Off Policy default fallback now gates (Phase 4).
        LocalDate newStart = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(7);
        LocalDate newEnd = newStart.plusDays(4);
        leaveService.submitRequest(request(newStart, newEnd, false, "Check exact overlap params"), employeeEmail);

        ArgumentCaptor<LocalDate> startDateAtOrBefore = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> endDateAtOrAfter = ArgumentCaptor.forClass(LocalDate.class);
        verify(leaveRequestRepository).existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), startDateAtOrBefore.capture(), endDateAtOrAfter.capture());
        assertEquals(newEnd, startDateAtOrBefore.getValue());
        assertEquals(newStart, endDateAtOrAfter.getValue());
    }

    @Test
    void submitRequest_multiDayApprovedOverlap_isRejected() {
        // Existing: day0 -> day2 | APPROVED. New: day1 -> day3 (partial overlap) — same shape as
        // the multi-day PENDING case above, explicitly proving APPROVED blocks too (not just
        // PENDING), for a multi-day (not single-day) range.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate day1 = LocalDate.now().plusDays(50).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)); // Mon-Wed
        LocalDate day3 = day1.plusDays(2);
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day3), eq(day1)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day1, day3, false, "Overlaps an existing approved range"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_newRequestStartsBeforeExistingRange_isRejected() {
        // Existing: day2 -> day4 | PENDING. New: day0 -> day3 — starts BEFORE the existing range
        // and overlaps into it (new.end falls inside [existing.start, existing.end]).
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        // Anchored to a Monday (plusWeeks) so this 4-day range never lands on the Saturday/Sunday
        // the Weekly Off Policy default fallback now gates (Phase 4).
        LocalDate day0 = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(8);
        LocalDate day3 = day0.plusDays(3);
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day3), eq(day0)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day0, day3, false, "Starts before an existing pending range"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_newRequestCompletelyContainsExistingRange_isRejected() {
        // Existing: day1 -> day3 | PENDING (smaller). New: day0 -> day4 — larger, fully
        // containing the existing range on both ends. day0 is anchored to a Monday (plusWeeks) so
        // this 5-day Mon-Fri range never lands on the Saturday/Sunday the Weekly Off Policy default
        // fallback now gates (Phase 4) — shrunk from the original day0->day6 span accordingly.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate day0 = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(9);
        LocalDate day4 = day0.plusDays(4);
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day4), eq(day0)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day0, day4, false, "Fully contains an existing pending range"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_newRequestCompletelyInsideExistingRange_isRejected() {
        // Existing: day0 -> day6 | PENDING (larger). New: day2 -> day4 — smaller, fully inside
        // the existing range on both ends (the reverse of the "contains" case above).
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        // Anchored to a Monday (plusWeeks) so this 3-day range never lands on the Saturday/Sunday
        // the Weekly Off Policy default fallback now gates (Phase 4).
        LocalDate day2 = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(10);
        LocalDate day4 = day2.plusDays(2);
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day4), eq(day2)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day2, day4, false, "Fully inside an existing pending range"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    // ── Overlap guard × half-day/full-day combinations ──────────────────────────────────────
    //
    // LeaveRequest has only a single is_half_day boolean column — no first-half/second-half (AM/
    // PM) distinction exists anywhere in the entity, migrations, or DTOs (confirmed by inspection).
    // The overlap query itself never references is_half_day at all: it only filters by
    // employee_user_id/status/start_date/end_date. So the guard blocks ANY existing PENDING/
    // APPROVED request on an overlapping date regardless of whether either side is half-day or
    // full-day — there is no data model support for allowing, say, a morning-half and an
    // afternoon-half request to coexist on the same date. The tests below prove the guard's
    // behavior is unaffected by req.isHalfDay() in either direction.

    @Test
    void submitRequest_existingHalfDayPending_newFullDaySameDate_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        // Snapped to the next Monday (not a raw plusDays offset) so this single-day request is
        // always a weekday, regardless of which day the suite runs on (Phase 4 weekly-off gating).
        LocalDate day = LocalDate.now().plusDays(60).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day), eq(day)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day, day, false, "Full day, existing half-day pending"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_existingHalfDayApproved_newFullDaySameDate_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        // Snapped to the next Monday (not a raw plusDays offset) so this single-day request is
        // always a weekday, regardless of which day the suite runs on (Phase 4 weekly-off gating).
        LocalDate day = LocalDate.now().plusDays(61).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day), eq(day)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day, day, false, "Full day, existing half-day approved"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_existingFullDayPending_newHalfDaySameDate_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        // Snapped to the next Monday (not a raw plusDays offset) so this single-day request is
        // always a weekday, regardless of which day the suite runs on (Phase 4 weekly-off gating).
        LocalDate day = LocalDate.now().plusDays(62).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day), eq(day)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day, day, true, "Half day, existing full-day pending"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_existingFullDayApproved_newHalfDaySameDate_isRejected() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate day = weekdayFrom(LocalDate.now().plusDays(63));
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day), eq(day)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day, day, true, "Half day, existing full-day approved"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_existingHalfDayPending_newHalfDaySameDate_isRejected() {
        // No first-half/second-half distinction exists, so two half-day requests on the same
        // date are indistinguishable from two full-day requests as far as this guard is
        // concerned — both must be blocked.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate day = weekdayFrom(LocalDate.now().plusDays(64));
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(day), eq(day)))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day, day, true, "Half day, existing half-day pending"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_existingHalfDayRejected_newHalfDaySameDate_isAllowed() {
        // REJECTED never blocks, regardless of half/full-day on either side.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        // existsBy...(PENDING, APPROVED) is unstubbed here -> defaults to false, i.e. the
        // REJECTED existing request never matches the blocking status filter.

        LocalDate day = weekdayFrom(LocalDate.now().plusDays(65));
        LeaveRequestResponse resp = leaveService.submitRequest(
                request(day, day, true, "Half day, existing half-day rejected"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        assertEquals(new BigDecimal("0.5"), resp.getTotalDays());
    }

    @Test
    void approve_pendingToApproved_doesNotDoubleCountReservedBalance() {
        // Once a request is APPROVED, the PENDING-reserved query no longer counts it (its status
        // changed), and usedDays picks it up exactly once instead — no double consumption.
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now().plusDays(3))
                .totalDays(new BigDecimal("4")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("15"), BigDecimal.ZERO);

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.approve(pending.getId(), managerEmail);

        // usedDays incremented exactly once by the 4-day request — not doubled with any
        // still-pending reservation for the same request.
        assertEquals(new BigDecimal("4"), balance.getUsedDays());
    }

    @Test
    void submitRequest_afterRejection_releasesReservedBalanceForNextSubmission() {
        // PENDING -> REJECTED must release the reservation: a request that would have been
        // blocked while the earlier one was still PENDING must succeed once it's REJECTED.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("5"), BigDecimal.ZERO)));
        // The earlier request is now REJECTED, so the reserved-sum query (which only ever sums
        // status='PENDING') correctly reports zero — simulating the post-rejection state. Quota
        // scaled down to 5 (Mon-Fri) — see submitRequest_rejectedRequestsDoNotReserveBalance's
        // identical reasoning (Phase 4: a long consecutive span can no longer be all working days).
        stubPendingReserved(BigDecimal.ZERO);
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(
                request(start, start.plusDays(4), false, "Now fits, prior request was rejected"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void submitRequest_multipleApprovedRequests_cannotExceedQuota() {
        // One prior APPROVED request already accumulated in usedDays (11) leaves only 4 — a
        // second request for 5 (Mon-Fri) must be rejected. Scaled down from the original
        // 10-used/5-available/6-requested numbers so the requested span (5 days) fits within a
        // single working week — see submitRequest_rejectedRequestsDoNotReserveBalance's identical
        // Phase 4 reasoning.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("15"), new BigDecimal("11"))));

        LocalDate start = weekInOneYear(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(start, start.plusDays(4), false, "Fifth day over"), employeeEmail));
        assertEquals("Not enough " + start.getYear() + " Annual Leave: 4 days available, 5 requested.", ex.getMessage());
    }

    @Test
    void submitRequest_noExistingLeaveRequests_usesFullQuotaAsAvailable() {
        // Employee with no APPROVED/PENDING history — available balance is the full quota. Quota
        // scaled down to 5 (Mon-Fri), not the original 24: a 24-day CONSECUTIVE calendar span is
        // no longer achievable under any Weekly Off Policy (Phase 4) — it would always include
        // several real weekly-off days — so this proves the same "full quota available" code path
        // with a span that's actually submittable.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("5"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(
                request(start, start.plusDays(4), false, "Full 5-day quota"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        assertEquals(new BigDecimal("5"), resp.getTotalDays());
    }

    // ── update() — edit a still-pending request ──────────────────────────────────────────────

    private LeaveRequest pendingRequest(LocalDate start, LocalDate end, BigDecimal totalDays) {
        return LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(start).endDate(end).totalDays(totalDays)
                .status("PENDING").employeeReason("Original reason").build();
    }

    @Test
    void update_pendingRequest_byOwner_appliesChangesAndLogsAudit() {
        LeaveRequest existing = pendingRequest(LocalDate.now().plusDays(5), LocalDate.now().plusDays(5), BigDecimal.ONE);
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveRequestRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)).thenReturn(Optional.of(
                EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));

        // Anchored to the next Monday (not raw plusDays offsets) so this 3-day range never lands
        // on the Saturday/Sunday the Weekly Off Policy default fallback now gates (Phase 4).
        LocalDate newStart = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(1);
        LocalDate newEnd = newStart.plusDays(2);
        LeaveRequestResponse resp = leaveService.update(existing.getId(), request(newStart, newEnd, false, "Updated reason"), employeeEmail);

        assertEquals(newStart, resp.getStartDate());
        assertEquals(newEnd, resp.getEndDate());
        assertEquals("Updated reason", resp.getEmployeeReason());
        assertEquals(new BigDecimal("3"), resp.getTotalDays());
        assertEquals("PENDING", resp.getStatus());
        assertNotNull(resp.getEditedAt(), "the lists show the edit date with an \"Updated\" tag");
        verify(notificationService, times(1)).send(eq(managerId), eq("LEAVE_REQUEST_UPDATED"), any(), contains("has updated their"), any());
        verify(auditService).log(eq(employeeId), eq("LEAVE_REQUEST_UPDATED"), eq(existing.getId()), any(), any());
    }

    @Test
    void update_savedWithoutChanges_isNotMarkedAsEdited() {
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequest existing = pendingRequest(start, start.plusDays(1), new BigDecimal("2"));
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveRequestRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LeaveRequestResponse resp = leaveService.update(existing.getId(),
                request(start, start.plusDays(1), false, "  Original reason "), employeeEmail);

        assertNull(resp.getEditedAt(), "nothing changed, so the list keeps showing the submission date only");
        verifyNoInteractions(notificationService);
    }

    @Test
    void update_ofAMultiLevelRequest_leavesTellingTheApproverToTheChain_soTheyHearOnce() {
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequest existing = pendingRequest(start, start.plusDays(1), new BigDecimal("2"));
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveRequestRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        when(approvalChain.route(any(), any(), eq(true))).thenReturn(true);

        leaveService.update(existing.getId(), request(start, start.plusDays(1), false, "New reason"), employeeEmail);

        verifyNoInteractions(notificationService);
    }

    @Test
    void update_byNonOwner_isDenied() {
        LeaveRequest existing = pendingRequest(LocalDate.now().plusDays(5), LocalDate.now().plusDays(5), BigDecimal.ONE);
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(strangerUser));
        when(leaveRequestRepository.findById(existing.getId())).thenReturn(Optional.of(existing));

        assertThrows(AccessDeniedException.class,
                () -> leaveService.update(existing.getId(), request(LocalDate.now().plusDays(5), LocalDate.now().plusDays(5), false, "x"), strangerEmail));
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void update_nonPendingRequest_isRejected() {
        LeaveRequest decided = pendingRequest(LocalDate.now().plusDays(5), LocalDate.now().plusDays(5), BigDecimal.ONE);
        decided.setStatus("APPROVED");
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveRequestRepository.findById(decided.getId())).thenReturn(Optional.of(decided));

        assertThrows(IllegalStateException.class,
                () -> leaveService.update(decided.getId(), request(LocalDate.now().plusDays(5), LocalDate.now().plusDays(5), false, "x"), employeeEmail));
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void update_doesNotCountOwnPriorReservationAgainstItself() {
        // Existing request already reserves 5 days of a 5-day Annual quota; editing it (even to
        // the exact same 5 days) must not be rejected as "exceeds balance" by double-counting its
        // own pre-edit reservation — the AndIdNot sum (stubbed to ZERO as if only this request's
        // own days were pending) reflects that exclusion.
        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LocalDate end = start.plusDays(4);
        LeaveRequest existing = pendingRequest(start, end, new BigDecimal("5"));
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveRequestRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("5"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LeaveRequestResponse resp = leaveService.update(existing.getId(), request(start, end, false, "Same dates, edited reason"), employeeEmail);

        assertEquals(new BigDecimal("5"), resp.getTotalDays());
        assertNotNull(resp.getEditedAt(), "a changed reason is an edit too");
        verify(leaveRequestRepository).save(any(LeaveRequest.class));
    }

    @Test
    void update_overlapsAnotherRequest_isRejected() {
        LeaveRequest existing = pendingRequest(LocalDate.now().plusDays(5), LocalDate.now().plusDays(5), BigDecimal.ONE);
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveRequestRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        // Anchored to the next Monday (not raw plusDays offsets) so this 2-day range never lands
        // on the Saturday/Sunday the Weekly Off Policy default fallback now gates (Phase 4).
        LocalDate newStart = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(2);
        LocalDate newEnd = newStart.plusDays(1);
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqualAndIdNot(
                        eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), eq(newEnd), eq(newStart), eq(existing.getId())))
                .thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.update(existing.getId(), request(newStart, newEnd, false, "Moved dates"), employeeEmail));
        assertTrue(ex.getMessage().contains("overlap"));
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void approve_byCurrentManager_decrementsBalanceAndRecordsDecision() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("4")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        java.time.LocalDateTime before = java.time.LocalDateTime.now(ZoneId.systemDefault());
        LeaveRequestResponse approved = leaveService.approve(pending.getId(), managerEmail);
        java.time.LocalDateTime after = java.time.LocalDateTime.now(ZoneId.systemDefault());

        assertEquals("APPROVED", approved.getStatus());
        assertEquals(managerId, pending.getDecidedBy());
        assertNotNull(approved.getDecidedAt());
        // decidedAt must be the backend/application system time captured at the moment of the
        // approval action — bounded between timestamps taken immediately before and after the
        // call, in the same (test-configured) zone as AttendanceProperties#getZone.
        assertFalse(approved.getDecidedAt().isBefore(before));
        assertFalse(approved.getDecidedAt().isAfter(after));
        assertEquals(new BigDecimal("4"), balance.getUsedDays());
        verify(leaveBalanceRepository).save(balance);
        verify(auditService).log(eq(managerId), eq("LEAVE_REQUEST_APPROVED"), eq(pending.getId()), any(), any());
        verify(notificationService, times(1)).send(eq(employeeId), eq("LEAVE_APPROVED"), any(), any(), any());
        // LV-02: the plan rules are checked again at approval (notice excluded), the request itself left out.
        ArgumentCaptor<LeaveRuleValidator.Candidate> c = ArgumentCaptor.forClass(LeaveRuleValidator.Candidate.class);
        verify(ruleValidator).validate(c.capture(), any(), eq(true));
        assertEquals(pending.getId(), c.getValue().excludeRequestId());
    }

    @Test
    void approve_aRuleNowBroken_isRefusedAndNothingIsDeducted() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        doThrow(new IllegalArgumentException("You can make at most 1 Annual Leave request(s) a month; March 2027 already has 1."))
                .when(ruleValidator).validate(any(), any(), eq(true));

        assertThrows(IllegalArgumentException.class, () -> leaveService.approve(pending.getId(), managerEmail));
        assertEquals("PENDING", pending.getStatus());
        verify(leaveBalanceRepository, never()).save(any());
    }

    // ── Gap-034: leave approval re-evaluates penalties the leave may have invalidated ────────

    @Test
    void approve_singleDayLeave_triggersPenaltyReevaluationForThatDate() {
        LocalDate leaveDate = LocalDate.now();
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(leaveDate).endDate(leaveDate)
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.approve(pending.getId(), managerEmail);

        verify(exceptionService).reevaluateForLeaveChange(eq(employeeId), eq(leaveDate), eq(managerId), any());
    }

    @Test
    void approve_multiDayLeave_triggersPenaltyReevaluationOncePerCoveredDate() {
        LocalDate start = LocalDate.now();
        LocalDate end = start.plusDays(2);
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(start).endDate(end)
                .totalDays(new BigDecimal("3")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.approve(pending.getId(), managerEmail);

        verify(exceptionService, times(3)).reevaluateForLeaveChange(eq(employeeId), any(), eq(managerId), any());
        verify(exceptionService).reevaluateForLeaveChange(eq(employeeId), eq(start), any(), any());
        verify(exceptionService).reevaluateForLeaveChange(eq(employeeId), eq(start.plusDays(1)), any(), any());
        verify(exceptionService).reevaluateForLeaveChange(eq(employeeId), eq(end), any(), any());
    }

    @Test
    void reject_byCurrentManager_requiresReasonAndLeavesBalanceUntouched() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        java.time.LocalDateTime before = java.time.LocalDateTime.now(ZoneId.systemDefault());
        LeaveRequestResponse rejected = leaveService.reject(pending.getId(), "Team coverage conflict", managerEmail);
        java.time.LocalDateTime after = java.time.LocalDateTime.now(ZoneId.systemDefault());

        assertEquals("REJECTED", rejected.getStatus());
        assertEquals("Team coverage conflict", rejected.getDecisionReason());
        assertEquals(managerId, pending.getDecidedBy());
        assertNotNull(rejected.getDecidedAt());
        assertFalse(rejected.getDecidedAt().isBefore(before));
        assertFalse(rejected.getDecidedAt().isAfter(after));
        verify(leaveBalanceRepository, never()).save(any());
        verify(auditService).log(eq(managerId), eq("LEAVE_REQUEST_REJECTED"), eq(pending.getId()), any(), any());
        verify(notificationService, times(1)).send(eq(employeeId), eq("LEAVE_REJECTED"), any(),
                contains("Team coverage conflict"), any());
    }

    @Test
    void approve_decidedAt_isGeneratedFromTheConfiguredApplicationTimezone_notClientOrJvmDefault() {
        // Prove decidedAt is derived from AttendanceProperties#getZone() (the existing
        // OneHR application timezone config used elsewhere, e.g. #submitRequest's "today"
        // resolution) rather than the JVM default zone or any client-supplied value.
        ZoneId configuredZone = ZoneId.of("UTC").equals(ZoneId.systemDefault())
                ? ZoneId.of("Asia/Kolkata") : ZoneId.of("UTC");
        when(attendanceProperties.getZone()).thenReturn(configuredZone.getId());

        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        java.time.LocalDateTime before = java.time.LocalDateTime.now(configuredZone);
        LeaveRequestResponse approved = leaveService.approve(pending.getId(), managerEmail);
        java.time.LocalDateTime after = java.time.LocalDateTime.now(configuredZone);

        assertFalse(approved.getDecidedAt().isBefore(before));
        assertFalse(approved.getDecidedAt().isAfter(after));
    }

    // ── Leave notification flow ─────────────────────────────────────────────────────────────

    @Test
    void submitRequest_notifiesCurrentManager_andNeverNotifiesTheSubmitterThemselves() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        leaveService.submitRequest(request(start, start.plusDays(2), false, "Vacation"), employeeEmail);

        // employeeRepository has no Employee row for this fixture (see setUp's lenient stub), so
        // employeeName() falls back to the actor's own email — asserted here instead of duplicating
        // that fallback logic.
        verify(notificationService).send(eq(managerId), eq("LEAVE_REQUEST_SUBMITTED"), any(),
                contains(employeeEmail), eq("/approvals?type=LEAVE"));
        verify(notificationService, never()).send(eq(employeeId), any(), any(), any(), any());
    }

    @Test
    void submitRequest_withNoManagerOnFile_sendsNoNotification() {
        // Mirrors AssetService/RegularizationService: submission notifies only the resolved
        // manager. With no manager on file (unstubbed historyRepository -> Optional.empty()),
        // there is nobody to notify — this must not throw, and must not fall back to notifying
        // HR/Super Admin instead (that broadcast was deliberately not built; see #notifySubmission).
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // The next Monday, not a raw plusDays(5): guarantees a weekday regardless of which day the
        // suite runs on, so this 2-3 day range never lands on the Saturday/Sunday the Weekly Off
        // Policy default fallback now gates (Phase 4) — this test isn't about weekly-off at all,
        // it just needs "a few days in the future".
        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        LeaveRequestResponse resp = leaveService.submitRequest(request(start, start.plusDays(2), false, "Vacation"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        verify(notificationService, never()).send(any(), any(), any(), any(), any());
    }

    @Test
    void submitRequest_failedValidation_neverSendsAnyNotification() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("2"), BigDecimal.ZERO)));

        // Anchored to the next Monday-or-today (not a raw "today") so this 4-day span stays within
        // a Mon-Fri working week rather than risking the Saturday/Sunday the Weekly Off Policy
        // default fallback now gates (Phase 4) — the balance check this test actually exercises
        // only needs "exceeds a 2-day balance", not any specific day count.
        LocalDate start = weekInOneYear(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(start, start.plusDays(4), false, "Too long"), employeeEmail));

        verify(notificationService, never()).send(any(), any(), any(), any(), any());
    }

    @Test
    void approve_employeeNotification_includesLeaveTypeDatesAndTotalDays() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.of(2026, 8, 20)).endDate(LocalDate.of(2026, 8, 22))
                .totalDays(new BigDecimal("3")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.approve(pending.getId(), managerEmail);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(notificationService).send(eq(employeeId), eq("LEAVE_APPROVED"), eq("Leave Request Approved"),
                messageCaptor.capture(), eq("/my-requests?type=LEAVE"));
        String message = messageCaptor.getValue();
        assertTrue(message.contains("Annual Leave"));
        assertTrue(message.contains("20 Aug 2026"));
        assertTrue(message.contains("22 Aug 2026"));
        assertTrue(message.contains("3 days"));
    }

    @Test
    void reject_notifiesEmployee_withRejectionReasonIncluded() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.reject(pending.getId(), "Team coverage conflict", managerEmail);

        verify(notificationService).send(eq(employeeId), eq("LEAVE_REJECTED"), eq("Leave Request Rejected"),
                contains("Team coverage conflict"), eq("/my-requests?type=LEAVE"));
    }

    @Test
    void approve_alreadyDecided_neverSendsASecondApprovalNotification() {
        // Reprocessing an already-decided request must not create duplicate notifications — the
        // PENDING guard blocks it before any notification code (employee or admin) is reached.
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.approve(pending.getId(), managerEmail);
        assertThrows(IllegalStateException.class, () -> leaveService.approve(pending.getId(), managerEmail));

        verify(notificationService, times(1)).send(any(), eq("LEAVE_APPROVED"), any(), any(), any());
    }

    @Test
    void approve_byNonManager_isDenied() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(strangerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));

        // strangerUser holds no leave permission at all - denied before the reporting line is even looked at.
        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), strangerEmail));
        verify(leaveBalanceRepository, never()).save(any());
        verify(leaveRequestRepository, never()).save(any());
        verify(notificationService, never()).send(any(), any(), any(), any(), any());
    }

    @Test
    void approve_byReportingManagerWithoutTheApprovalPermission_isDenied() {
        // The reported bug: a user who IS the employee's current reporting manager but whose roles
        // grant no leave:APPROVE (e.g. the Manager role was removed and a custom Roles-only role
        // assigned) must be refused - the reporting line is eligibility, never permission.
        User rolesOnlyManager = userWithRole(strangerId, strangerEmail, "CUSTOM_ROLES_ONLY");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(rolesOnlyManager));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));

        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), strangerEmail));
        assertThrows(AccessDeniedException.class, () -> leaveService.reject(pending.getId(), "No", strangerEmail));
        assertEquals("PENDING", pending.getStatus());
        verify(leaveBalanceRepository, never()).save(any());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void approve_byManagerWithPermission_butNotThisEmployeesManager_isDenied() {
        // Permission AND eligibility: holding MANAGER is not enough for someone else's report.
        User otherManager = userWithRole(strangerId, strangerEmail, "MANAGER");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(otherManager));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));

        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), strangerEmail));
        verify(leaveBalanceRepository, never()).save(any());
    }

    @Test
    void approve_byCustomRoleWithTeamPermission_whoIsTheReportingManager_isAllowed_withoutTheManagerRole() {
        // Permission-driven for custom roles: no built-in MANAGER role anywhere on this user.
        User teamLead = userWithRole(strangerId, strangerEmail, "CUSTOM_LEAVE_TEAM");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("2")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(teamLead));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(strangerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        assertEquals("APPROVED", leaveService.approve(pending.getId(), strangerEmail).getStatus());
        assertEquals(strangerId, pending.getDecidedBy());
    }

    @Test
    void approve_ownRequest_isDenied_evenForAnOverrideHolder() {
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        LeaveRequest own = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(strangerId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));
        when(leaveRequestRepository.findById(own.getId())).thenReturn(Optional.of(own));

        assertThrows(AccessDeniedException.class, () -> leaveService.approve(own.getId(), strangerEmail));
        assertThrows(AccessDeniedException.class, () -> leaveService.reject(own.getId(), "No", strangerEmail));
        assertEquals("PENDING", own.getStatus());
    }

    @Test
    void listPendingApprovals_withoutAnyApprovalPermission_isDenied_evenForAReportingManager() {
        User rolesOnlyManager = userWithRole(strangerId, strangerEmail, "CUSTOM_ROLES_ONLY");
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(rolesOnlyManager));

        assertThrows(AccessDeniedException.class, () -> leaveService.listPendingApprovals(strangerEmail));
        verify(historyRepository, never()).findByManagerUserIdAndEffectiveToIsNull(any());
    }

    @Test
    void approve_withNoManagerRelationship_isDenied() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)).thenReturn(Optional.empty());

        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), managerEmail));
    }

    @Test
    void approve_alreadyDecided_isRejected() {
        LeaveRequest decided = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("APPROVED").employeeReason("Trip").build();

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(decided.getId())).thenReturn(Optional.of(decided));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));

        assertThrows(IllegalStateException.class, () -> leaveService.approve(decided.getId(), managerEmail));
        verify(leaveBalanceRepository, never()).save(any());
    }

    /**
     * A second approve() call on an already-decided request must not fire a second
     * notification (ONEHR-140) — the PENDING guard in approve() blocks it before the
     * notification call is ever reached.
     */
    @Test
    void approve_calledTwice_sendsNotificationOnlyOnce() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.approve(pending.getId(), managerEmail);
        assertThrows(IllegalStateException.class, () -> leaveService.approve(pending.getId(), managerEmail));

        verify(notificationService, times(1)).send(eq(employeeId), eq("LEAVE_APPROVED"), any(), any(), any());
    }

    @Test
    void listPendingApprovals_isScopedToCurrentDirectReportsOnly() {
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(managerId))
                .thenReturn(List.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusOrderByCreatedAtAsc(List.of(employeeId), "PENDING"))
                .thenReturn(List.of(pending));

        List<LeaveRequestResponse> queue = leaveService.listPendingApprovals(managerEmail);

        assertEquals(1, queue.size());
        assertEquals(pending.getId(), queue.get(0).getId());
    }

    @Test
    void listPendingApprovals_withNoDirectReports_returnsEmptyWithoutQueryingRequests() {
        // A Manager (holds leave:APPROVE:TEAM) who currently has no direct reports.
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(managerId)).thenReturn(List.of());

        List<LeaveRequestResponse> queue = leaveService.listPendingApprovals(managerEmail);

        assertTrue(queue.isEmpty());
        verify(leaveRequestRepository, never()).findByEmployeeUserIdInAndStatusOrderByCreatedAtAsc(any(), any());
    }

    // ── HR Admin / Super Admin override (not the employee's reporting manager) ──

    private User userWithRole(UUID id, String email, String roleCode) {
        Role role = Role.builder().id(1).code(roleCode).displayName(roleCode).build();
        return User.builder().id(id).email(email).roles(Set.of(role)).build();
    }

    @Test
    void listPendingApprovals_forHrAdmin_returnsAllPendingRegardlessOfReportingLine() {
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        when(leaveRequestRepository.findByStatusOrderByCreatedAtAsc("PENDING")).thenReturn(List.of(pending));

        List<LeaveRequestResponse> queue = leaveService.listPendingApprovals(strangerEmail);

        assertEquals(1, queue.size());
        assertEquals(pending.getId(), queue.get(0).getId());
        verify(historyRepository, never()).findByManagerUserIdAndEffectiveToIsNull(any());
    }

    @Test
    void listPendingApprovals_forSuperAdmin_returnsAllPendingRegardlessOfReportingLine() {
        User superAdmin = userWithRole(strangerId, strangerEmail, "SUPER_ADMIN");
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(superAdmin));
        when(leaveRequestRepository.findByStatusOrderByCreatedAtAsc("PENDING")).thenReturn(List.of());

        List<LeaveRequestResponse> queue = leaveService.listPendingApprovals(strangerEmail);

        assertTrue(queue.isEmpty());
        verify(historyRepository, never()).findByManagerUserIdAndEffectiveToIsNull(any());
    }

    @Test
    void approve_byHrAdmin_whoIsNotTheReportingManager_isAllowed() {
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("2")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);

        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LeaveRequestResponse approved = leaveService.approve(pending.getId(), strangerEmail);

        assertEquals("APPROVED", approved.getStatus());
        assertEquals(strangerId, pending.getDecidedBy());
        assertEquals(new BigDecimal("2"), balance.getUsedDays());
        // Admin override must not even need to resolve the reporting-manager relationship.
        verify(historyRepository, never()).findByEmployeeUserIdAndEffectiveToIsNull(any());
        verify(auditService).log(eq(strangerId), eq("LEAVE_REQUEST_APPROVED"), eq(pending.getId()), any(), any());
    }

    @Test
    void reject_bySuperAdmin_whoIsNotTheReportingManager_isAllowed() {
        User superAdmin = userWithRole(strangerId, strangerEmail, "SUPER_ADMIN");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(superAdmin));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LeaveRequestResponse rejected = leaveService.reject(pending.getId(), "Policy conflict", strangerEmail);

        assertEquals("REJECTED", rejected.getStatus());
        verify(leaveBalanceRepository, never()).save(any());
        verify(historyRepository, never()).findByEmployeeUserIdAndEffectiveToIsNull(any());
    }

    // ── SUPER_ADMIN leave request routing (SUPER_ADMIN's OWN leave is exempt from the blanket
    // HR_ADMIN/SUPER_ADMIN override above — routes to their reporting manager, or to themselves
    // if they have none; HR_ADMIN/other SUPER_ADMIN never receive it merely by role) ───────────

    @Test
    void submitRequest_bySuperAdminWithReportingManager_notifiesOnlyTheManager() {
        UUID superAdminId = UUID.randomUUID();
        String superAdminEmail = "superadmin@test.com";
        User superAdminUser = userWithRole(superAdminId, superAdminEmail, "SUPER_ADMIN");

        when(userRepository.findByEmail(superAdminEmail)).thenReturn(Optional.of(superAdminUser));
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(superAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(superAdminId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(superAdminId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(LeaveBalance.builder().employeeUserId(superAdminId).leaveType(annual)
                        .year(LocalDate.now().getYear()).totalDays(new BigDecimal("15")).usedDays(BigDecimal.ZERO).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        leaveService.submitRequest(request(start, start.plusDays(1), false, "Vacation"), superAdminEmail);

        verify(notificationService).send(eq(managerId), eq("LEAVE_REQUEST_SUBMITTED"), any(), any(), eq("/approvals?type=LEAVE"));
        // Not the requester (even though they're the fallback approver in the OTHER case) and
        // not any HR_ADMIN — this codebase never broadcasts leave submissions to admins at all
        // (see #notifySubmission), so this simply confirms that holds for a SUPER_ADMIN submitter too.
        verify(notificationService, never()).send(eq(superAdminId), any(), any(), any(), any());
    }

    @Test
    void submitRequest_bySuperAdminWithoutReportingManager_notifiesTheSuperAdminThemselvesAsFallbackApprover() {
        UUID superAdminId = UUID.randomUUID();
        String superAdminEmail = "superadmin@test.com";
        User superAdminUser = userWithRole(superAdminId, superAdminEmail, "SUPER_ADMIN");

        when(userRepository.findByEmail(superAdminEmail)).thenReturn(Optional.of(superAdminUser));
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        // No manager on file (historyRepository unstubbed for superAdminId -> Optional.empty()).
        UUID otherSuperAdminId = UUID.randomUUID();
        when(userRepository.findActiveSuperAdmins()).thenReturn(List.of(superAdminUser,
                userWithRole(otherSuperAdminId, "othersuperadmin@test.com", "SUPER_ADMIN")));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(superAdminId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(LeaveBalance.builder().employeeUserId(superAdminId).leaveType(annual)
                        .year(LocalDate.now().getYear()).totalDays(new BigDecimal("15")).usedDays(BigDecimal.ZERO).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        leaveService.submitRequest(request(start, start.plusDays(1), false, "Vacation"), superAdminEmail);

        verify(notificationService, times(1)).send(eq(otherSuperAdminId), eq("LEAVE_REQUEST_SUBMITTED"), any(), any(), eq("/approvals?type=LEAVE"));
        verify(notificationService, never()).send(eq(superAdminId), any(), any(), any(), any());
    }

    @Test
    void submitRequest_bySoleSuperAdminWithoutEligibleManager_isRefused_neverSelfRouted() {
        UUID superAdminId = UUID.randomUUID();
        String superAdminEmail = "superadmin@test.com";
        User superAdminUser = userWithRole(superAdminId, superAdminEmail, "SUPER_ADMIN");

        when(userRepository.findByEmail(superAdminEmail)).thenReturn(Optional.of(superAdminUser));
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(userRepository.findActiveSuperAdmins()).thenReturn(List.of(superAdminUser));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(superAdminId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(LeaveBalance.builder().employeeUserId(superAdminId).leaveType(annual)
                        .year(LocalDate.now().getYear()).totalDays(new BigDecimal("15")).usedDays(BigDecimal.ZERO).build()));

        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(start, start.plusDays(1), false, "Vacation"), superAdminEmail));
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void submitRequest_bySuperAdminWhoseManagerLacksTheApprovalPermission_routesToOtherSuperAdmins() {
        UUID superAdminId = UUID.randomUUID();
        UUID otherSuperAdminId = UUID.randomUUID();
        String superAdminEmail = "superadmin@test.com";
        User superAdminUser = userWithRole(superAdminId, superAdminEmail, "SUPER_ADMIN");
        User rolesOnlyManager = userWithRole(managerId, managerEmail, "CUSTOM_ROLES_ONLY");

        when(userRepository.findByEmail(superAdminEmail)).thenReturn(Optional.of(superAdminUser));
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(userRepository.findById(managerId)).thenReturn(Optional.of(rolesOnlyManager));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(superAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(superAdminId).managerUserId(managerId).build()));
        when(userRepository.findActiveSuperAdmins()).thenReturn(List.of(superAdminUser,
                userWithRole(otherSuperAdminId, "othersuperadmin@test.com", "SUPER_ADMIN")));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(superAdminId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(LeaveBalance.builder().employeeUserId(superAdminId).leaveType(annual)
                        .year(LocalDate.now().getYear()).totalDays(new BigDecimal("15")).usedDays(BigDecimal.ZERO).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LocalDate start = weekInOneYear(TemporalAdjusters.next(DayOfWeek.MONDAY));
        leaveService.submitRequest(request(start, start.plusDays(1), false, "Vacation"), superAdminEmail);

        verify(notificationService).send(eq(otherSuperAdminId), eq("LEAVE_REQUEST_SUBMITTED"), any(), any(), any());
        verify(notificationService, never()).send(eq(managerId), any(), any(), any(), any());
    }

    @Test
    void listPendingApprovals_superAdminRequestWithReportingManager_visibleToManagerOnly() {
        UUID superAdminId = UUID.randomUUID();
        UUID otherSuperAdminId = UUID.randomUUID();
        String otherSuperAdminEmail = "othersuperadmin@test.com";
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        User otherSuperAdmin = userWithRole(otherSuperAdminId, otherSuperAdminEmail, "SUPER_ADMIN");

        LeaveRequest saRequest = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(superAdminId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        User superAdminRequester = userWithRole(superAdminId, "sa@test.com", "SUPER_ADMIN");
        // The override-queue branch (see listPendingApprovals) resolves this via the batched
        // superAdminApproverByEmployeeId, which calls findAllById, not findById — stubbing only
        // findById (as this test previously did) leaves it resolving to an empty map, so the
        // exclusion below silently never applies.
        when(userRepository.findAllById(Set.of(superAdminId))).thenReturn(List.of(superAdminRequester));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(superAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(superAdminId).managerUserId(managerId).build()));

        // Reporting manager (non-override branch, unaffected by this rule): sees it via the
        // existing direct-reports query, exactly as any other direct report would be seen.
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(managerId))
                .thenReturn(List.of(EmployeeManagerHistory.builder().employeeUserId(superAdminId).managerUserId(managerId).build()));
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusOrderByCreatedAtAsc(List.of(superAdminId), "PENDING"))
                .thenReturn(List.of(saRequest));
        List<LeaveRequestResponse> managerQueue = leaveService.listPendingApprovals(managerEmail);
        assertEquals(1, managerQueue.size());
        assertEquals(saRequest.getId(), managerQueue.get(0).getId());

        // HR_ADMIN's blanket override queue: the request is globally PENDING, but must be
        // filtered out since this HR_ADMIN is not the routed approver.
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));
        when(leaveRequestRepository.findByStatusOrderByCreatedAtAsc("PENDING")).thenReturn(List.of(saRequest));
        assertTrue(leaveService.listPendingApprovals(strangerEmail).isEmpty());

        // A different SUPER_ADMIN's blanket override queue: same exclusion.
        when(userRepository.findByEmail(otherSuperAdminEmail)).thenReturn(Optional.of(otherSuperAdmin));
        assertTrue(leaveService.listPendingApprovals(otherSuperAdminEmail).isEmpty());
    }

    @Test
    void listPendingApprovals_superAdminRequestWithoutReportingManager_visibleOnlyToRequesterThemselves() {
        UUID superAdminId = UUID.randomUUID();
        String superAdminEmail = "superadmin@test.com";
        User superAdminUser = userWithRole(superAdminId, superAdminEmail, "SUPER_ADMIN");
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");

        LeaveRequest saRequest = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(superAdminId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        // See the sibling test's identical comment: the override-queue branch resolves this via
        // findAllById, not findById.
        when(userRepository.findAllById(Set.of(superAdminId))).thenReturn(List.of(superAdminUser));
        // No manager on file -> routed to any OTHER active Super Admin, never the requester.
        when(leaveRequestRepository.findByStatusOrderByCreatedAtAsc("PENDING")).thenReturn(List.of(saRequest));

        // The requester never sees their own request in their queue.
        when(userRepository.findByEmail(superAdminEmail)).thenReturn(Optional.of(superAdminUser));
        assertTrue(leaveService.listPendingApprovals(superAdminEmail).isEmpty());

        // Another Super Admin does.
        User otherSuperAdmin = userWithRole(UUID.randomUUID(), "othersuperadmin@test.com", "SUPER_ADMIN");
        when(userRepository.findByEmail("othersuperadmin@test.com")).thenReturn(Optional.of(otherSuperAdmin));
        assertEquals(1, leaveService.listPendingApprovals("othersuperadmin@test.com").size());

        // HR_ADMIN must still not see it.
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));
        assertTrue(leaveService.listPendingApprovals(strangerEmail).isEmpty());
    }

    @Test
    void approve_bySuperAdminsReportingManager_isAllowed() {
        UUID superAdminId = UUID.randomUUID();
        User superAdminUser = userWithRole(superAdminId, "superadmin@test.com", "SUPER_ADMIN");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(superAdminId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("2")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = LeaveBalance.builder().employeeUserId(superAdminId).leaveType(annual)
                .year(LocalDate.now().getYear()).totalDays(new BigDecimal("15")).usedDays(BigDecimal.ZERO).build();

        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(superAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(superAdminId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(superAdminId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        LeaveRequestResponse approved = leaveService.approve(pending.getId(), managerEmail);

        assertEquals("APPROVED", approved.getStatus());
        assertEquals(managerId, pending.getDecidedBy());
        assertEquals(new BigDecimal("2"), balance.getUsedDays());
    }

    @Test
    void approve_bySuperAdminsReportingManager_deniedForUnrelatedHrAdmin() {
        // An HR_ADMIN who is NOT the routed approver must be denied — normally HR_ADMIN's
        // override role would bypass this check entirely (see #requireCurrentManagerOf), but a
        // SUPER_ADMIN's own leave is exempt from that blanket override.
        UUID superAdminId = UUID.randomUUID();
        User superAdminUser = userWithRole(superAdminId, "superadmin@test.com", "SUPER_ADMIN");
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(superAdminId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(superAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(superAdminId).managerUserId(managerId).build()));

        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), strangerEmail));
        verify(leaveBalanceRepository, never()).save(any());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void approve_bySuperAdminsReportingManager_deniedForAnotherSuperAdmin() {
        UUID superAdminId = UUID.randomUUID();
        UUID otherSuperAdminId = UUID.randomUUID();
        String otherSuperAdminEmail = "othersuperadmin@test.com";
        User superAdminUser = userWithRole(superAdminId, "superadmin@test.com", "SUPER_ADMIN");
        User otherSuperAdmin = userWithRole(otherSuperAdminId, otherSuperAdminEmail, "SUPER_ADMIN");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(superAdminId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(otherSuperAdminEmail)).thenReturn(Optional.of(otherSuperAdmin));
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(superAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(superAdminId).managerUserId(managerId).build()));

        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), otherSuperAdminEmail));
    }

    @Test
    void approve_superAdminWithNoReportingManager_cannotApproveTheirOwnRequest() {
        UUID superAdminId = UUID.randomUUID();
        String superAdminEmail = "superadmin@test.com";
        User superAdminUser = userWithRole(superAdminId, superAdminEmail, "SUPER_ADMIN");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(superAdminId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(superAdminEmail)).thenReturn(Optional.of(superAdminUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        // Refused outright by the own-request guard, before routing is even resolved.
        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), superAdminEmail));
        assertEquals("PENDING", pending.getStatus());
        verify(leaveBalanceRepository, never()).save(any());
    }

    @Test
    void approve_superAdminWithNoReportingManager_isDecidedByAnotherSuperAdmin() {
        UUID superAdminId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        User superAdminUser = userWithRole(superAdminId, "superadmin@test.com", "SUPER_ADMIN");
        User otherSuperAdmin = userWithRole(otherId, "othersuperadmin@test.com", "SUPER_ADMIN");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(superAdminId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        LeaveBalance balance = LeaveBalance.builder().employeeUserId(superAdminId).leaveType(annual)
                .year(LocalDate.now().getYear()).totalDays(new BigDecimal("15")).usedDays(BigDecimal.ZERO).build();

        when(userRepository.findByEmail("othersuperadmin@test.com")).thenReturn(Optional.of(otherSuperAdmin));
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(superAdminId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        assertEquals("APPROVED", leaveService.approve(pending.getId(), "othersuperadmin@test.com").getStatus());
        assertEquals(otherId, pending.getDecidedBy());
    }

    @Test
    void approve_superAdminWithNoReportingManager_deniedForHrAdmin() {
        UUID superAdminId = UUID.randomUUID();
        User superAdminUser = userWithRole(superAdminId, "superadmin@test.com", "SUPER_ADMIN");
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(superAdminId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        // No manager on file -> fallback approver is the requester themselves, never HR_ADMIN.

        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), strangerEmail));
        verify(leaveBalanceRepository, never()).save(any());
    }

    @Test
    void reject_bySuperAdminsReportingManager_isAllowed_deniedForUnrelatedAdmins() {
        UUID superAdminId = UUID.randomUUID();
        User superAdminUser = userWithRole(superAdminId, "superadmin@test.com", "SUPER_ADMIN");
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(superAdminId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(superAdminUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(superAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(superAdminId).managerUserId(managerId).build()));

        // Unrelated HR_ADMIN denied first (reject() guards authorization before mutating anything).
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));
        assertThrows(AccessDeniedException.class, () -> leaveService.reject(pending.getId(), "Policy conflict", strangerEmail));
        assertEquals("PENDING", pending.getStatus());

        // The actual routed approver (the reporting manager) can reject it.
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        LeaveRequestResponse rejected = leaveService.reject(pending.getId(), "Policy conflict", managerEmail);

        assertEquals("REJECTED", rejected.getStatus());
        assertEquals(managerId, pending.getDecidedBy());
    }

    @Test
    void approve_byEmployeeLevelUser_withNoOverrideRoleAndNotTheManager_isDenied() {
        // strangerUser deliberately carries no roles (see setUp) — same shape as a plain
        // EMPLOYEE-level account: no HR_ADMIN/SUPER_ADMIN override and not the current manager.
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();

        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(strangerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));

        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), strangerEmail));
        verify(leaveBalanceRepository, never()).save(any());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void listTeamBalances_returnsEachPaidTypesOwnBalance_taggedByEmployee_hidingUnpaidRows() {
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(historyRepository.findCurrentDirectReportIds(managerId)).thenReturn(List.of(employeeId));
        int year = LocalDate.now().getYear();
        LeaveBalance annualRow = balanceOf(new BigDecimal("15"), new BigDecimal("3"));
        LeaveBalance sickRow = LeaveBalance.builder().employeeUserId(employeeId).leaveType(sick)
                .year(year).totalDays(new BigDecimal("20")).usedDays(BigDecimal.ZERO).build();
        LeaveBalance lopRow = LeaveBalance.builder().employeeUserId(employeeId).leaveType(lossOfPay)
                .year(year).totalDays(BigDecimal.ZERO).usedDays(BigDecimal.ZERO).build();
        when(leaveBalanceRepository.findByEmployeeUserIdInAndYear(List.of(employeeId), year))
                .thenReturn(List.of(annualRow, sickRow, lopRow));

        var result = leaveService.listTeamBalances(managerEmail);

        // V310: no consolidation — Sick is its own balance, not a vestigial row; unpaid never has one.
        assertEquals(2, result.size());
        assertTrue(result.stream().allMatch(r -> employeeId.equals(r.getEmployeeUserId())));
        var byCode = result.stream().collect(java.util.stream.Collectors.toMap(r -> r.getLeaveTypeCode(), r -> r));
        assertEquals(0, new BigDecimal("12").compareTo(byCode.get("ANNUAL").getRemainingDays()));
        assertEquals(0, new BigDecimal("20").compareTo(byCode.get("SICK").getRemainingDays()));
    }

    @Test
    void listTeamBalances_managerWithNoDirectReports_returnsEmptyWithoutQueryingBalances() {
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(historyRepository.findCurrentDirectReportIds(managerId)).thenReturn(List.of());

        assertTrue(leaveService.listTeamBalances(managerEmail).isEmpty());
        verify(leaveBalanceRepository, never()).findByEmployeeUserIdInAndYear(any(), any());
    }

    // ── Permission migration (V234): the HR/SA override is leave:APPROVE:ALL. System roles keep
    //    their behavior (tests above, against the real seed); a custom role with it gets the
    //    override, one without it (even with TEAM + VIEW:ALL) does not. ──

    private LeaveRequest pendingAnnual(UUID ownerId) {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(ownerId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("1")).status("PENDING").employeeReason("Trip").build();
        lenient().when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        lenient().when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        return pending;
    }

    @Test
    void overrideHolders_amongSystemRoles_areExactlyHrAdminAndSuperAdmin() {
        assertTrue(effectivePermissionService.hasAuthority(userWithRole(strangerId, strangerEmail, "HR_ADMIN"), "leave:APPROVE:ALL"));
        assertTrue(effectivePermissionService.hasAuthority(userWithRole(strangerId, strangerEmail, "SUPER_ADMIN"), "leave:APPROVE:ALL"));
        assertFalse(effectivePermissionService.hasAuthority(userWithRole(strangerId, strangerEmail, "MANAGER"), "leave:APPROVE:ALL"));
        assertFalse(effectivePermissionService.hasAuthority(userWithRole(strangerId, strangerEmail, "EMPLOYEE"), "leave:APPROVE:ALL"));
    }

    @Test
    void approveAndQueue_customRoleWithApproveAll_overridesLikeHrAdmin() {
        User custom = userWithRole(strangerId, strangerEmail, "CUSTOM_LEAVE_ADMIN");
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(custom));
        LeaveRequest pending = pendingAnnual(employeeId);
        when(leaveRequestRepository.findByStatusOrderByCreatedAtAsc("PENDING")).thenReturn(List.of(pending));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));

        assertEquals(1, leaveService.listPendingApprovals(strangerEmail).size());
        assertEquals("APPROVED", leaveService.approve(pending.getId(), strangerEmail).getStatus());
        verify(historyRepository, never()).findByEmployeeUserIdAndEffectiveToIsNull(employeeId);
    }

    @Test
    void approveAndQueue_customRoleWithoutApproveAll_isConfinedToTheReportingLine() {
        User custom = userWithRole(strangerId, strangerEmail, "CUSTOM_LEAVE_TEAM");
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(custom));
        LeaveRequest pending = pendingAnnual(employeeId);
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));

        assertTrue(leaveService.listPendingApprovals(strangerEmail).isEmpty());
        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), strangerEmail));
        assertThrows(AccessDeniedException.class, () -> leaveService.reject(pending.getId(), "No", strangerEmail));
        verify(leaveRequestRepository, never()).findByStatusOrderByCreatedAtAsc(any());
    }

    @Test
    void superAdminsOwnLeave_stillRoutesToTheirManager_evenForACustomOverrideHolder() {
        UUID superAdminId = UUID.randomUUID();
        when(userRepository.findById(superAdminId)).thenReturn(Optional.of(userWithRole(superAdminId, "sa@test.com", "SUPER_ADMIN")));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(superAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(superAdminId).managerUserId(managerId).build()));
        User custom = userWithRole(strangerId, strangerEmail, "CUSTOM_LEAVE_ADMIN");
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(custom));
        LeaveRequest pending = pendingAnnual(superAdminId);

        assertThrows(AccessDeniedException.class, () -> leaveService.approve(pending.getId(), strangerEmail));
    }

    @Test
    void listMyRequests_includesActivePenaltyLeaveDeduction_ONEHR645() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveRequestRepository.findByEmployeeUserIdOrderByCreatedAtDesc(employeeId)).thenReturn(List.of());
        LocalDate incident = LocalDate.of(2026, 10, 2);
        com.nforce.onehr.entity.AttendancePenalty penalty = com.nforce.onehr.entity.AttendancePenalty.builder()
                .id(UUID.randomUUID()).employeeUserId(employeeId).incidentDate(incident)
                .discrepancyType("NO_ATTENDANCE").leaveDeductionDays(BigDecimal.ONE)
                .leaveBreakdown("{\"ANNUAL\":1.00}").build();
        when(attendancePenaltyRepository.findByEmployeeUserIdAndStatusAndLeaveDeductionDaysGreaterThan(
                employeeId, "PENDING_REVIEW", BigDecimal.ZERO)).thenReturn(List.of(penalty));

        List<LeaveRequestResponse> rows = leaveService.listMyRequests(employeeEmail);

        assertEquals(1, rows.size());
        LeaveRequestResponse row = rows.get(0);
        assertEquals("PENALIZED", row.getStatus());
        assertEquals("Annual Leave", row.getLeaveTypeName());
        assertEquals(incident, row.getStartDate());
        assertEquals(0, new BigDecimal("1.00").compareTo(row.getTotalDays()));
        assertEquals("Attendance penalty: No attendance", row.getEmployeeReason());
    }

    // ── LV-09: back-dated leave ──

    /** Puts the fixture employee's Annual Leave under a back-dated window of {@code days}. */
    private void stubBackdateWindow(int days) {
        when(planRuleService.ruleFor(eq(employeeId), eq(annual.getId()), any())).thenReturn(Optional.of(backdateRule(days)));
    }

    /** As above, but only in the plan version covering {@code date}. */
    private void stubBackdateWindow(int days, LocalDate date) {
        // Lenient: which dates the service asks about is what these tests check (today's version first).
        lenient().when(planRuleService.ruleFor(eq(employeeId), eq(annual.getId()), eq(date))).thenReturn(Optional.of(backdateRule(days)));
    }

    private LeavePlanCatalog.TypeRule backdateRule(int days) {
        LeavePlanCatalog.Limits l = new LeavePlanCatalog.Limits("QUOTA", null, null, null, null, null, null, null, true, false,
                null, null, null, null, Set.of(), LeavePlanCatalog.Sandwich.OFF, days);
        return new LeavePlanCatalog.TypeRule(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), annual.getId(),
                new BigDecimal("20"), "YEARLY", false, null, null, null, null, l);
    }

    @Test
    void lv09_theWindowInForceTodayDecides_notTheOlderVersionCoveringTheLeaveDate() {
        // The reported case: the version covering the leave date allows 10 days back, the version in force today 20.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate today = LocalDate.now();
        LocalDate past = today.minusDays(15);
        stubBackdateWindow(20, today);
        stubBackdateWindow(10, past);

        // Whatever else the request runs into, it is no longer the 10-day back-date limit.
        try {
            leaveService.submitRequest(request(past, past, false, "Was sick"), employeeEmail);
        } catch (RuntimeException e) {
            assertFalse(String.valueOf(e.getMessage()).contains("days back"), e.getMessage());
        }
    }

    @Test
    void lv09_aWindowLoweredToday_appliesToOlderDatesToo() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate today = LocalDate.now();
        LocalDate past = today.minusDays(8);
        stubBackdateWindow(7, today);
        stubBackdateWindow(20, past);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(past, past, false, "Was sick"), employeeEmail));
        assertTrue(ex.getMessage().contains("up to 7 days back"), ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void lv09_typeNotInTodaysPlan_fallsBackToTheLeaveDatesWindow() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate past = LocalDate.now().minusDays(8);
        stubBackdateWindow(7, past);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(past, past, false, "Was sick"), employeeEmail));
        assertTrue(ex.getMessage().contains("up to 7 days back"), ex.getMessage());
    }

    @Test
    void lv09_backdatedWithinTheWindow_isAccepted() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            r.setCreatedAt(java.time.LocalDateTime.now());
            return r;
        });
        stubBackdateWindow(7);
        LocalDate start = weekdayFrom(LocalDate.now().minusDays(13));
        stubWorkingDays(start);
        LocalDate past = LocalDate.now().minusDays(3);
        stubWorkingDays(past);

        LeaveRequestResponse resp = leaveService.submitRequest(request(past, past, false, "Was sick"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        assertTrue(resp.isBackdated());
    }

    @Test
    void lv09_backdatedBeyondTheWindow_isRefusedWithTheEarliestDate() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        stubBackdateWindow(7);
        LocalDate past = LocalDate.now().minusDays(8);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(past, past, false, "Was sick"), employeeEmail));
        assertTrue(ex.getMessage().contains("up to 7 days back"), ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    private void stubJoiningDate(LocalDate joining) {
        when(employeeRepository.findById(employeeId))
                .thenReturn(Optional.of(Employee.builder().userId(employeeId).joiningDate(joining).build()));
    }

    @Test
    void backdatedLeaveBeforeTheJoiningDate_isRefused_evenInsideTheWindow() {
        // The reported case: joined today, a 20-day window, leave 15 days back.
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        lenient().when(planRuleService.ruleFor(eq(employeeId), eq(annual.getId()), any())).thenReturn(Optional.of(backdateRule(20)));
        LocalDate today = LocalDate.now();
        stubJoiningDate(today);
        LocalDate past = today.minusDays(15);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(past, past.plusDays(1), false, "Was sick"), employeeEmail));
        assertTrue(ex.getMessage().contains("before your joining date"), ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void leaveBeforeAFutureJoiningDate_isRefused() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        LocalDate joining = LocalDate.now().plusDays(10);
        stubJoiningDate(joining);
        LocalDate day = joining.minusDays(3);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(day, day, false, "Trip"), employeeEmail));
        assertTrue(ex.getMessage().contains("before your joining date"), ex.getMessage());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void backdatedLeaveOnOrAfterTheJoiningDate_isStillAccepted() {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode("ANNUAL")).thenReturn(Optional.of(annual));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            r.setCreatedAt(java.time.LocalDateTime.now());
            return r;
        });
        stubBackdateWindow(7);
        LocalDate past = LocalDate.now().minusDays(3);
        stubWorkingDays(past);
        stubJoiningDate(past);

        LeaveRequestResponse resp = leaveService.submitRequest(request(past, past, false, "Was sick"), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
    }

    @Test
    void pendingLeaveBeforeTheJoiningDate_cannotBeApproved() {
        // Raised before submission checked the joining date (or the joining date was moved later since).
        LocalDate day = LocalDate.now().minusDays(5);
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(day).endDate(day.plusDays(1))
                .totalDays(new BigDecimal("2")).status("PENDING").employeeReason("Was sick")
                .createdAt(java.time.LocalDateTime.now()).build();
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        stubJoiningDate(LocalDate.now());
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> leaveService.approve(pending.getId(), strangerEmail));
        assertTrue(ex.getMessage().contains("before the employee's joining date"), ex.getMessage());
        assertEquals("PENDING", pending.getStatus());
        verify(leaveRequestRepository, never()).save(any());
    }

    private LeaveRequest backdatedPending() {
        LocalDate day = LocalDate.now().minusDays(5);
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(lossOfPay).startDate(day).endDate(day.plusDays(1))
                .totalDays(new BigDecimal("2")).status("PENDING").employeeReason("Was sick")
                .createdAt(java.time.LocalDateTime.now()).build();
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        lenient().when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        when(payrollLocks.lockedCycles(eq(employeeId), any(), any())).thenReturn(List.of("1 Nov 2026 to 30 Nov 2026"));
        return pending;
    }

    @Test
    void lv09_managerCannotApproveBackdatedLeaveInALockedPayroll() {
        LeaveRequest pending = backdatedPending();
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> leaveService.approve(pending.getId(), managerEmail));
        assertTrue(ex.getMessage().contains("HR must approve"), ex.getMessage());
        assertEquals("PENDING", pending.getStatus());
    }

    @Test
    void lv09_hrApprovesBackdatedLeaveInALockedPayroll_andPenaltiesAreRechecked() {
        LeaveRequest pending = backdatedPending();
        User hrAdmin = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hrAdmin));

        LeaveRequestResponse approved = leaveService.approve(pending.getId(), strangerEmail);

        assertEquals("APPROVED", approved.getStatus());
        verify(exceptionService).reevaluateForLeaveChange(eq(employeeId), eq(pending.getStartDate()), eq(strangerId), any());
        verify(exceptionService).reevaluateForLeaveChange(eq(employeeId), eq(pending.getEndDate()), eq(strangerId), any());
    }

    // ── LV-12: multi-level approval and delegation ──

    private LeaveRequest lv12Pending() {
        return LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now().plusDays(7)).endDate(LocalDate.now().plusDays(8))
                .totalDays(new BigDecimal("2")).status("PENDING").employeeReason("Trip").build();
    }

    @Test
    void lv12_approvingAnIntermediateLevel_keepsTheRequestPendingAndDeductsNothing() {
        User manager = userWithRole(managerId, "mgr@x.com", "MANAGER");
        LeaveRequest pending = lv12Pending();
        when(userRepository.findByEmail("mgr@x.com")).thenReturn(Optional.of(manager));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(approvalChain.isChained(pending.getId())).thenReturn(true);
        LeaveApprovalChainService.Decider decider = new LeaveApprovalChainService.Decider(
                com.nforce.onehr.entity.LeaveRequestApproval.builder().id(UUID.randomUUID()).levelNo(1).build(), null);
        when(approvalChain.requireDecider(manager, pending, false)).thenReturn(decider);
        when(approvalChain.approve(pending, manager, decider)).thenReturn(false);

        LeaveRequestResponse out = leaveService.approve(pending.getId(), "mgr@x.com");

        assertEquals("PENDING", out.getStatus());
        verify(leaveBalanceRepository, never()).save(any());
        verify(auditService, never()).log(any(), eq("LEAVE_REQUEST_APPROVED"), any(), any(), any());
    }

    @Test
    void lv12_approvingTheLastLevel_approvesTheLeaveAndUsesTheBalance() {
        User hr = userWithRole(strangerId, strangerEmail, "HR_ADMIN");
        LeaveRequest pending = lv12Pending();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(hr));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        when(approvalChain.isChained(pending.getId())).thenReturn(true);
        LeaveApprovalChainService.Decider decider = new LeaveApprovalChainService.Decider(
                com.nforce.onehr.entity.LeaveRequestApproval.builder().id(UUID.randomUUID()).levelNo(2).build(), null);
        when(approvalChain.requireDecider(hr, pending, true)).thenReturn(decider);
        when(approvalChain.approve(pending, hr, decider)).thenReturn(true);

        assertEquals("APPROVED", leaveService.approve(pending.getId(), strangerEmail).getStatus());
        assertEquals(new BigDecimal("2"), balance.getUsedDays());
        verify(auditService).log(eq(strangerId), eq("LEAVE_REQUEST_APPROVED"), eq(pending.getId()), any(), any());
    }

    @Test
    void lv12_theManagersDelegate_mayDecideASingleLevelRequest() {
        User delegate = userWithRole(strangerId, strangerEmail, "MANAGER");
        LeaveRequest pending = lv12Pending();
        LeaveBalance balance = balanceOf(new BigDecimal("20"), BigDecimal.ZERO);
        when(userRepository.findByEmail(strangerEmail)).thenReturn(Optional.of(delegate));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(delegationService.isDelegate(eq(managerId), eq(strangerId), any())).thenReturn(true);
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balance));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        assertEquals("APPROVED", leaveService.approve(pending.getId(), strangerEmail).getStatus());
        assertEquals(strangerId, pending.getDecidedBy());
    }

    @Test
    void lv12_queue_showsTheDelegatorsChainLevelAndHidesAReportsRequestWaitingElsewhere() {
        User manager = userWithRole(managerId, "mgr@x.com", "MANAGER");
        LeaveRequest atHr = lv12Pending();                     // the manager's report, now at the HR level
        LeaveRequest forDelegator = lv12Pending();             // someone else's, waiting for the delegator
        forDelegator.setEmployeeUserId(UUID.randomUUID());
        when(userRepository.findByEmail("mgr@x.com")).thenReturn(Optional.of(manager));
        when(delegationService.delegatorsFor(eq(managerId), any())).thenReturn(Set.of(strangerId));
        when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(managerId))
                .thenReturn(List.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusOrderByCreatedAtAsc(any(), eq("PENDING"))).thenReturn(List.of(atHr));
        when(approvalChain.chainedIds(any())).thenReturn(Set.of(atHr.getId()));
        when(approvalChain.awaiting(eq(managerId), any())).thenReturn(Map.of(forDelegator.getId(), Optional.of(strangerId)));
        when(leaveRequestRepository.findAllById(any())).thenReturn(List.of(forDelegator));
        List<Object[]> names = new java.util.ArrayList<>();
        names.add(new Object[]{strangerId, "Ravi Kumar"});
        when(employeeRepository.findNamesByUserIds(any())).thenReturn(names);

        List<LeaveRequestResponse> queue = leaveService.listPendingApprovals("mgr@x.com");

        assertEquals(1, queue.size());
        assertEquals(forDelegator.getId(), queue.get(0).getId());
        assertEquals("Ravi Kumar", queue.get(0).getApprovingForName());
    }

    // ── LV-13: hours at the employee's shift length, and quarter days ──

    private CreateLeaveRequestRequest lv13Request(BigDecimal hours, boolean quarter) {
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        lenient().when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        lenient().when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        LocalDate day = LocalDate.now().plusDays(10).with(TemporalAdjusters.nextOrSame(DayOfWeek.WEDNESDAY));
        lenient().when(shiftHours.hoursPerDay(employeeId, day)).thenReturn(new BigDecimal("9.00"));
        CreateLeaveRequestRequest req = request(day, day, false, "Appointment");
        req.setHours(hours);
        req.setQuarterDay(quarter);
        return req;
    }

    @Test
    void lv13_hours_convertAtTheEmployeesShiftLengthThatDay() {
        LeaveRequestResponse resp = leaveService.submitRequest(lv13Request(new BigDecimal("3"), false), employeeEmail);

        assertEquals(new BigDecimal("0.33"), resp.getTotalDays());   // 3 of a 9-hour shift
        assertEquals(new BigDecimal("3"), resp.getHours());
    }

    @Test
    void lv13_hours_mustBeLessThanTheShift() {
        CreateLeaveRequestRequest req = lv13Request(new BigDecimal("9"), false);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(req, employeeEmail));
        assertTrue(e.getMessage().contains("less than 9 hours"), e.getMessage());
    }

    @Test
    void lv13_aQuarterDay_isAQuarterOfADay_andAQuarterOfTheShiftInHours() {
        CreateLeaveRequestRequest req = lv13Request(null, true);

        LeaveRequestResponse resp = leaveService.submitRequest(req, employeeEmail);

        assertEquals(new BigDecimal("0.25"), resp.getTotalDays());
        assertEquals(LeaveDurationType.QUARTER_DAY, resp.getDurationType());
        assertEquals(new BigDecimal("2.25"), resp.getHours());
        ArgumentCaptor<LeaveRuleValidator.Candidate> c = ArgumentCaptor.forClass(LeaveRuleValidator.Candidate.class);
        verify(ruleValidator).validate(c.capture(), any(), eq(false));
        assertEquals(new BigDecimal("2.25"), c.getValue().hours(), "checked against the type's hourly switch and minimum hours");
    }

    // ── LV-14: optional holidays through the leave flow ──

    private final LeaveType optionalHoliday = LeaveType.builder().id(UUID.randomUUID())
            .code(LeaveType.OPTIONAL_HOLIDAY_CODE).name("Optional Holiday").systemKey("OPT_HOL").build();
    private final Holiday diwali = Holiday.builder().id(UUID.randomUUID()).holidayName("Diwali").optional(true).build();

    private CreateLeaveRequestRequest lv14Request(boolean needsApproval) {
        LocalDate day = LocalDate.now().plusDays(10).with(TemporalAdjusters.nextOrSame(DayOfWeek.WEDNESDAY));
        diwali.setHolidayDate(day);
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(leaveTypeRepository.findByCode(LeaveType.OPTIONAL_HOLIDAY_CODE)).thenReturn(Optional.of(optionalHoliday));
        lenient().when(optionalHolidays.requireTakeable(eq(employeeId), eq(day), any(), any())).thenReturn(diwali);
        lenient().when(optionalHolidays.needsApproval(employeeId)).thenReturn(needsApproval);
        lenient().when(optionalHolidays.names(any())).thenReturn(Map.of(diwali.getId(), "Diwali"));
        lenient().when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        return request(LeaveType.OPTIONAL_HOLIDAY_CODE, day, day, false, "Festival");
    }

    @Test
    void lv14_anOptionalHoliday_needingApproval_waitsForTheManager_withoutTouchingABalance() {
        LeaveRequestResponse resp = leaveService.submitRequest(lv14Request(true), employeeEmail);

        assertEquals("PENDING", resp.getStatus());
        assertEquals("Diwali", resp.getHolidayName());
        assertEquals(0, BigDecimal.ONE.compareTo(resp.getTotalDays()));
        ArgumentCaptor<LeaveRequest> saved = ArgumentCaptor.forClass(LeaveRequest.class);
        verify(leaveRequestRepository, atLeastOnce()).save(saved.capture());
        assertEquals(diwali.getId(), saved.getValue().getHolidayId());
        verify(leaveBalanceRepository, never()).save(any());
        verify(notificationService).send(eq(managerId), eq("LEAVE_REQUEST_SUBMITTED"), any(), any(), any());
    }

    @Test
    void lv14_whereNoApprovalIsNeeded_itIsApprovedOnSubmit_andTheManagerIsTold() {
        LeaveRequestResponse resp = leaveService.submitRequest(lv14Request(false), employeeEmail);

        assertEquals("APPROVED", resp.getStatus());
        assertNull(resp.getDecidedByName(), "nobody decided it");
        verify(auditService).log(isNull(), eq("LEAVE_REQUEST_APPROVED"), any(), any(), any());
        verify(notificationService).send(eq(managerId), eq("LEAVE_OPTIONAL_HOLIDAY_TAKEN"), any(), contains("Diwali"), any());
        verify(notificationService, never()).send(any(), eq("LEAVE_REQUEST_SUBMITTED"), any(), any(), any());
        verify(approvalChain, never()).route(any(), any(), anyBoolean());
    }

    @Test
    void lv14_anOptionalHoliday_isOneWholeDay_andAnUntakeableOneIsRefused() {
        CreateLeaveRequestRequest half = lv14Request(true);
        half.setHalfDay(true);
        half.setHalfDaySession(LeaveHalfDaySession.FIRST_HALF);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(half, employeeEmail))
                .getMessage().contains("one whole day"));

        CreateLeaveRequestRequest full = lv14Request(true);
        when(optionalHolidays.requireTakeable(eq(employeeId), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("You've already used your 2 optional holidays for 2027"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(full, employeeEmail))
                .getMessage().contains("already used"));
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void lv14_anOptionalHolidayRequest_cantBeEdited() {
        CreateLeaveRequestRequest req = lv14Request(true);
        LeaveRequest existing = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(optionalHoliday)
                .startDate(req.getStartDate()).endDate(req.getStartDate()).totalDays(BigDecimal.ONE).status("PENDING").build();
        when(leaveRequestRepository.findById(existing.getId())).thenReturn(Optional.of(existing));

        assertTrue(assertThrows(IllegalArgumentException.class, () -> leaveService.update(existing.getId(), req, employeeEmail))
                .getMessage().contains("can't be edited"));
    }

    @Test
    void lv14_approval_rechecksTheHolidayAndAllowance_notPlanRules_andDeductsNothing() {
        LocalDate day = LocalDate.now().plusDays(10);
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(optionalHoliday)
                .startDate(day).endDate(day).totalDays(BigDecimal.ONE).status("PENDING").employeeReason("Festival")
                .holidayId(diwali.getId()).durationType(LeaveDurationType.FULL_DAY).build();
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        assertEquals("APPROVED", leaveService.approve(pending.getId(), managerEmail).getStatus());

        verify(optionalHolidays).requireTakeable(employeeId, day, diwali.getId(), pending.getId());
        verify(ruleValidator, never()).validate(any(), any(), anyBoolean());
        verify(leaveBalanceRepository, never()).save(any());
    }

    @Test
    void lv13_aQuarterDay_isOneDate_andNotAlsoAHalfDayOrHours() {
        CreateLeaveRequestRequest withHours = lv13Request(new BigDecimal("2"), true);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(withHours, employeeEmail))
                .getMessage().contains("quarter day or by the hour"));
        CreateLeaveRequestRequest half = lv13Request(null, true);
        half.setHalfDay(true);
        half.setHalfDaySession(LeaveHalfDaySession.FIRST_HALF);
        assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(half, employeeEmail));
        CreateLeaveRequestRequest twoDays = lv13Request(null, true);
        twoDays.setEndDate(twoDays.getStartDate().plusDays(1));
        assertEquals("A quarter day must use the same start and end date",
                assertThrows(IllegalArgumentException.class, () -> leaveService.submitRequest(twoDays, employeeEmail)).getMessage());
    }
    // ── HR Revert / Undo ─────────────────────────────────────────────────────────────────────────

    @Test
    void approve_journalsTheDecision_forLeaveRevertAndForApprovalRecall() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now()).endDate(LocalDate.now())
                .totalDays(new BigDecimal("4")).status("PENDING").employeeReason("Trip").build();
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(eq(employeeId), eq(annual.getId()), any()))
                .thenReturn(Optional.of(balanceOf(new BigDecimal("20"), BigDecimal.ZERO)));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.approve(pending.getId(), managerEmail);

        ArgumentCaptor<com.nforce.onehr.service.revert.RevertJournal.Entry> e =
                ArgumentCaptor.forClass(com.nforce.onehr.service.revert.RevertJournal.Entry.class);
        verify(revertJournal, times(2)).record(e.capture());
        assertEquals(List.of("leave/LEAVE_APPROVED", "approvals/LEAVE_DECISION"),
                e.getAllValues().stream().map(x -> x.module() + "/" + x.operationType()).toList());
        for (var x : e.getAllValues()) {
            assertEquals(pending.getId().toString(), x.targetId());
            assertEquals(employeeId, x.subjectUserId());
            assertEquals("PENDING", x.before().get("status"));
            assertEquals("APPROVED", x.after().get("status"));
            assertEquals(managerId, x.after().get("decidedBy"));
            assertFalse(x.redoable());
        }
    }

    @Test
    void reject_journalsARecallableDecision_only() {
        LeaveRequest pending = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now().plusDays(3)).endDate(LocalDate.now().plusDays(3))
                .totalDays(BigDecimal.ONE).status("PENDING").employeeReason("Trip").build();
        when(userRepository.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(leaveRequestRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.reject(pending.getId(), "Team is short that week", managerEmail);

        ArgumentCaptor<com.nforce.onehr.service.revert.RevertJournal.Entry> e =
                ArgumentCaptor.forClass(com.nforce.onehr.service.revert.RevertJournal.Entry.class);
        verify(revertJournal).record(e.capture());
        assertEquals("approvals/LEAVE_DECISION", e.getValue().module() + "/" + e.getValue().operationType());
        assertEquals("REJECTED", e.getValue().after().get("status"));
        assertEquals("Team is short that week", e.getValue().after().get("decisionReason"));
    }

    @Test
    void recallDecision_givesTheDaysBack_clearsTheDecision_andRoutesTheRequestAgain() {
        LeaveBalanceService balances = mock(LeaveBalanceService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(leaveService, "leaveBalanceService", balances);
        java.util.TreeMap<LocalDate, BigDecimal> days = new java.util.TreeMap<>();
        days.put(LocalDate.of(2026, 12, 30), BigDecimal.ONE);
        days.put(LocalDate.of(2026, 12, 31), BigDecimal.ONE);
        LeaveRequest approved = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.of(2026, 12, 30)).endDate(LocalDate.of(2026, 12, 31))
                .totalDays(new BigDecimal("2")).dayCounts(new LeaveDayCounts(days, new java.util.TreeMap<>()).toJson())
                .status("APPROVED").decidedBy(managerId).decisionReason(null).build();
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.recallDecision(approved, managerUser, "Approved against the wrong team calendar");

        verify(balances).release(eq(employeeId), eq(annual), eq(LocalDate.of(2026, 12, 30)), any(), eq(approved.getId()), eq(managerId));
        assertEquals("PENDING", approved.getStatus());
        assertNull(approved.getDecidedBy());
        assertNull(approved.getDecidedAt());
        verify(approvalChain).route(approved, managerUser, true);
        verify(leaveYearEndService).refreshTransfers(employeeId, annual, approved.getStartDate(), approved.getEndDate());
        verify(auditService).log(eq(managerId), eq("LEAVE_REQUEST_RECALLED"), eq(approved.getId()), any(), any());
    }

    @Test
    void recallDecision_ofARejection_givesNothingBack() {
        LeaveBalanceService balances = mock(LeaveBalanceService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(leaveService, "leaveBalanceService", balances);
        LeaveRequest rejected = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(annual).startDate(LocalDate.now().plusDays(5)).endDate(LocalDate.now().plusDays(5))
                .totalDays(BigDecimal.ONE).status("REJECTED").decidedBy(managerId).decisionReason("No cover").build();
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        leaveService.recallDecision(rejected, managerUser, "Cover has been arranged since");

        verifyNoInteractions(balances);
        assertEquals("PENDING", rejected.getStatus());
        assertNull(rejected.getDecisionReason());
    }

    // ── Not enough balance: two separate requests ───────────────────────────────────────────

    /** 0.5 day of Annual Leave left; Friday..Tuesday (weekend in between) asked for; Loss of Pay applicable. */
    private LocalDate stubHalfDayLeftForFridayToTuesday() {
        stubWeeklyOffPolicy("SATURDAY,SUNDAY");
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        lenient().when(leaveTypeRepository.findByCode("LOP")).thenReturn(Optional.of(lossOfPay));
        lenient().when(leaveTypeRepository.findByCode("CASUAL")).thenReturn(Optional.of(casual));
        lenient().when(leaveTypeRepository.findByActiveTrueOrderByNameAsc()).thenReturn(List.of(annual, casual, lossOfPay, sick));
        stubBalance(balanceOf(annual, new BigDecimal("0.5"), BigDecimal.ZERO));
        return LocalDate.now().plusDays(7).with(TemporalAdjusters.next(DayOfWeek.FRIDAY));
    }

    @Test
    void preview_notEnoughBalance_offersTwoRequests_theBalancePartThenTheRestAsUnpaid() {
        LocalDate friday = stubHalfDayLeftForFridayToTuesday();

        com.nforce.onehr.dto.LeavePreviewResponse p = leaveService.preview(request(friday, friday.plusDays(4), false, "Trip"), null, employeeEmail);

        assertTrue(p.problem().startsWith("Not enough"), p.problem());
        com.nforce.onehr.dto.LeavePreviewResponse.Split split = p.split();
        assertNotNull(split);
        assertEquals("ANNUAL", split.leaveTypeCode());
        assertEquals(friday, split.first().startDate());
        assertTrue(split.first().halfDay());
        assertEquals(LeaveHalfDaySession.FIRST_HALF, split.first().halfDaySession());
        assertEquals(0, new BigDecimal("0.5").compareTo(split.first().days()));
        assertNull(split.first().problem());
        assertEquals(friday, split.second().startDate());
        assertEquals(LeaveHalfDaySession.SECOND_HALF, split.second().startSession());
        assertEquals(friday.plusDays(4), split.second().endDate());
        // Unpaid first; the other paid types have nothing left for 2.5 days.
        assertEquals(List.of("LOP", "CASUAL", "SICK"), split.options().stream().map(com.nforce.onehr.dto.LeavePreviewResponse.Option::leaveTypeCode).toList());
        com.nforce.onehr.dto.LeavePreviewResponse.Option unpaid = split.options().get(0);
        assertNull(unpaid.problem(), unpaid.problem());
        assertEquals(0, new BigDecimal("2.5").compareTo(unpaid.days()));
        assertTrue(split.options().get(1).problem().startsWith("Not enough"), split.options().get(1).problem());
        verify(leaveRequestRepository, never()).save(any());
    }

    @Test
    void preview_noSplit_whenTheBalanceCoversIt_orNothingIsLeft_orWhenEditing() {
        LocalDate friday = stubHalfDayLeftForFridayToTuesday();
        assertNull(leaveService.preview(request(friday, friday, true, "x"), null, employeeEmail).split(), "a half day is covered");
        stubBalance(balanceOf(annual, new BigDecimal("0.25"), BigDecimal.ZERO));
        com.nforce.onehr.dto.LeavePreviewResponse none = leaveService.preview(request(friday, friday.plusDays(4), false, "x"), null, employeeEmail);
        assertNotNull(none.problem());
        assertNull(none.split(), "not even half a day left");
    }

    @Test
    void preview_unpaidOptionRefused_whileAnotherPaidTypeHasBalance() {
        LocalDate friday = stubHalfDayLeftForFridayToTuesday();
        stubBalance(balanceOf(casual, new BigDecimal("3"), BigDecimal.ZERO));

        com.nforce.onehr.dto.LeavePreviewResponse.Split split =
                leaveService.preview(request(friday, friday.plusDays(4), false, "x"), null, employeeEmail).split();

        Map<String, String> problems = new java.util.HashMap<>();
        split.options().forEach(o -> problems.put(o.leaveTypeCode(), String.valueOf(o.problem())));
        assertEquals("Use your remaining paid leave first: 3 days of Casual Leave.", problems.get("LOP"));
        assertEquals("null", problems.get("CASUAL"), "Casual Leave can take the remaining 2.5 days");
    }

    @Test
    void preview_unpaidOptionRefused_whileAnotherPaidTypeHasBalance_evenIfOneIsBelowZero() {
        LocalDate friday = stubHalfDayLeftForFridayToTuesday();
        stubBalance(balanceOf(casual, new BigDecimal("3"), BigDecimal.ZERO));
        stubBalance(balanceOf(sick, new BigDecimal("2"), new BigDecimal("6"))); // 4 below zero

        com.nforce.onehr.dto.LeavePreviewResponse.Split split =
                leaveService.preview(request(friday, friday.plusDays(4), false, "x"), null, employeeEmail).split();

        Map<String, String> problems = new java.util.HashMap<>();
        split.options().forEach(o -> problems.put(o.leaveTypeCode(), String.valueOf(o.problem())));
        assertEquals("Use your remaining paid leave first: 3 days of Casual Leave.", problems.get("LOP"));
    }

    @Test
    void submitSplit_raisesTwoPendingRequests_onOppositeHalvesOfTheFirstDate() {
        LocalDate friday = stubHalfDayLeftForFridayToTuesday();
        List<LeaveRequest> saved = new java.util.ArrayList<>();
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            saved.add(r);
            return r;
        });
        CreateLeaveRequestRequest req = request(friday, friday.plusDays(4), false, "Trip");
        req.setSplitLeaveTypeCode("LOP");

        List<LeaveRequestResponse> out = leaveService.submitSplit(req, null, employeeEmail);

        assertEquals(2, out.size());
        assertEquals("ANNUAL", out.get(0).getLeaveTypeCode());
        assertEquals(0, new BigDecimal("0.5").compareTo(out.get(0).getTotalDays()));
        assertEquals("LOP", out.get(1).getLeaveTypeCode());
        assertEquals(0, new BigDecimal("2.5").compareTo(out.get(1).getTotalDays()));
        assertTrue(out.stream().allMatch(r -> "PENDING".equals(r.getStatus())));
        LeaveRequest unpaid = saved.stream().filter(r -> r.getLeaveType() == lossOfPay).findFirst().orElseThrow();
        assertEquals(friday, unpaid.getStartDate());
        assertEquals(LeaveHalfDaySession.SECOND_HALF, unpaid.getStartSession());
        assertEquals("Trip", unpaid.getEmployeeReason());
    }

    @Test
    void submitSplit_refused_whenTheSecondTypeCantTakeTheRest_orTheBalanceCoversIt_orTheSameType() {
        LocalDate friday = stubHalfDayLeftForFridayToTuesday();
        lenient().when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        CreateLeaveRequestRequest req = request(friday, friday.plusDays(4), false, "Trip");
        req.setSplitLeaveTypeCode("CASUAL");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> leaveService.submitSplit(req, null, employeeEmail));
        assertTrue(ex.getMessage().startsWith("Not enough"), ex.getMessage());

        req.setSplitLeaveTypeCode("ANNUAL");
        assertThrows(IllegalArgumentException.class, () -> leaveService.submitSplit(req, null, employeeEmail));

        CreateLeaveRequestRequest covered = request(friday, friday, true, "x");
        covered.setSplitLeaveTypeCode("LOP");
        assertThrows(IllegalArgumentException.class, () -> leaveService.submitSplit(covered, null, employeeEmail));
    }

    @Test
    void submitRequest_theOtherHalfOfADateAlreadyOnLeave_isAllowed_theSameHalfIsNot() {
        LocalDate monday = weekdayFrom(LocalDate.now().plusDays(7));
        stubWorkingDays(monday);
        when(userRepository.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        stubBalance(balanceOf(new BigDecimal("10"), BigDecimal.ZERO));
        LeaveRequest morning = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(annual)
                .startDate(monday).endDate(monday).halfDay(true).halfDaySession(LeaveHalfDaySession.FIRST_HALF)
                .durationType(LeaveDurationType.HALF_DAY).totalDays(new BigDecimal("0.5")).status("PENDING").build();
        when(leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                eq(employeeId), eq(OVERLAP_BLOCKING_STATUSES_FOR_TEST), any(), any())).thenReturn(true);
        when(leaveRequestRepository.findActiveInRange(eq(employeeId), any(), any(), any())).thenReturn(List.of(morning));
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        CreateLeaveRequestRequest afternoon = request(monday, monday, true, "x");
        afternoon.setHalfDaySession(LeaveHalfDaySession.SECOND_HALF);
        assertEquals("PENDING", leaveService.submitRequest(afternoon, employeeEmail).getStatus());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> leaveService.submitRequest(request(monday, monday, true, "x"), employeeEmail));
        assertEquals("You already have a pending or approved leave request that overlaps these dates.", ex.getMessage());
    }
}
