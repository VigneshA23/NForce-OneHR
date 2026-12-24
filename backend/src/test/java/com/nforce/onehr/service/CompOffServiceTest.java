package com.nforce.onehr.service;

import com.nforce.onehr.dto.compoff.CompOffDtos.AdjustRequest;
import com.nforce.onehr.dto.compoff.CompOffDtos.CreditDto;
import com.nforce.onehr.dto.compoff.CompOffDtos.DecisionRequest;
import com.nforce.onehr.dto.compoff.CompOffDtos.DetectResult;
import com.nforce.onehr.entity.Attendance;
import com.nforce.onehr.entity.CompOffClaim;
import com.nforce.onehr.entity.CompOffCredit;
import com.nforce.onehr.entity.CompOffSettings;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.OtCalculation;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.CompOffClaimRepository;
import com.nforce.onehr.repository.CompOffCreditRepository;
import com.nforce.onehr.repository.CompOffEventRepository;
import com.nforce.onehr.repository.CompOffUtilizationRepository;
import com.nforce.onehr.repository.AttendanceRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.OtCalculationRepository;
import com.nforce.onehr.repository.OvertimeRequestRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CompOffServiceTest {

    @Mock private CompOffPolicyService policyService;
    @Mock private CompOffClaimRepository claimRepository;
    @Mock private CompOffCreditRepository creditRepository;
    @Mock private CompOffUtilizationRepository utilizationRepository;
    @Mock private CompOffEventRepository eventRepository;
    @Mock private OtCalculationRepository otCalculationRepository;
    @Mock private OvertimeRequestRepository overtimeRequestRepository;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private LeaveTypeRepository leaveTypeRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private NotificationService notificationService;
    @Mock private EffectivePermissionService permissionService;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private AttendanceRepository attendanceRepository;
    @Mock private WorkingDayService workingDayService;
    @Mock private LeavePayrollLocks payrollLocks;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private ClockedTimeService clockedTimeService;
    @InjectMocks private CompOffService service;

    private final UUID employeeId = UUID.randomUUID();
    private final LocalDate today = LocalDate.now();
    private CompOffSettings settings;

    @BeforeEach
    void setUp() {
        settings = CompOffSettings.defaults();
        settings.setCompOffEnabled(true);
        lenient().when(policyService.settings()).thenReturn(settings);
        lenient().when(policyService.compOffEnabled()).thenReturn(true);
        lenient().when(leaveTypeRepository.findByCode("COMP_OFF")).thenReturn(Optional.empty());
        lenient().when(creditRepository.save(any(CompOffCredit.class))).thenAnswer(i -> i.getArgument(0));
    }

    private CompOffCredit credit(String days, String used, int expiresInDays) {
        return CompOffCredit.builder().id(UUID.randomUUID()).employeeUserId(employeeId).creditDays(new BigDecimal(days))
                .usedDays(new BigDecimal(used)).status(CompOffCredit.AVAILABLE).earnedOn(today.minusDays(10))
                .expiresOn(today.plusDays(expiresInDays)).build();
    }

    private void available(CompOffCredit... credits) {
        when(creditRepository.findByEmployeeUserIdAndStatusOrderByExpiresOnAscCreatedAtAsc(employeeId, CompOffCredit.AVAILABLE))
                .thenReturn(List.of(credits));
    }

    @Test
    void creditFor_appliesHalfAndFullDayThresholds() {
        assertEquals(0, CompOffService.creditFor(settings, 239).signum());
        assertEquals(new BigDecimal("0.5"), CompOffService.creditFor(settings, 240));
        assertEquals(new BigDecimal("0.5"), CompOffService.creditFor(settings, 479));
        assertEquals(BigDecimal.ONE, CompOffService.creditFor(settings, 480));
        // beyond a full day: whole days plus a half day for a remainder of at least the half-day minimum
        assertEquals(BigDecimal.ONE, CompOffService.creditFor(settings, 719));
        assertEquals(new BigDecimal("1.5"), CompOffService.creditFor(settings, 720)); // 12 h
        assertEquals(new BigDecimal("2"), CompOffService.creditFor(settings, 960));
    }

    @Test
    void validateLeaveRequest_rejectsMoreThanAvailable_ignoringExpiredCredits() {
        available(credit("1", "0", 5), credit("2", "0", -1)); // second one already lapsed
        assertThrows(IllegalArgumentException.class,
                () -> service.validateLeaveRequest(employeeId, today, new BigDecimal("1.5"), false, null));
        assertDoesNotThrow(() -> service.validateLeaveRequest(employeeId, today, BigDecimal.ONE, false, null));
    }

    @Test
    void validateLeaveRequest_blocksHalfDayWhenPolicyDisallowsIt_andWhenCompOffDisabled() {
        lenient().when(creditRepository.findByEmployeeUserIdAndStatusOrderByExpiresOnAscCreatedAtAsc(employeeId, CompOffCredit.AVAILABLE))
                .thenReturn(List.of(credit("2", "0", 5)));
        settings.setAllowPartialDay(false);
        assertThrows(IllegalArgumentException.class,
                () -> service.validateLeaveRequest(employeeId, today, new BigDecimal("0.5"), true, null));
        settings.setAllowPartialDay(true);
        settings.setCompOffEnabled(false);
        assertThrows(IllegalArgumentException.class,
                () -> service.validateLeaveRequest(employeeId, today, BigDecimal.ONE, false, null));
    }

    @Test
    void consumeForApprovedLeave_spendsSoonestExpiringCreditFirst() {
        CompOffCredit later = credit("1", "0", 30);
        CompOffCredit sooner = credit("1", "0", 3);
        available(sooner, later); // repository orders by expiry
        LeaveRequest request = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .startDate(today).endDate(today).totalDays(new BigDecimal("1.5")).build();

        service.consumeForApprovedLeave(request, UUID.randomUUID());

        assertEquals(0, new BigDecimal("1").compareTo(sooner.getUsedDays()));
        assertEquals(0, new BigDecimal("0.5").compareTo(later.getUsedDays()));
    }

    @Test
    void consumeForApprovedLeave_failsWithoutEnoughBalance_andSpendsNothing() {
        CompOffCredit only = credit("1", "0", 5);
        available(only);
        LeaveRequest request = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .startDate(today).endDate(today).totalDays(new BigDecimal("2")).build();
        assertThrows(IllegalStateException.class, () -> service.consumeForApprovedLeave(request, null));
        assertEquals(0, only.getUsedDays().signum());
        verify(utilizationRepository, never()).save(any());
    }

    @Test
    void expireAndNotify_expiresOnlyTheUnusedRemainder() {
        CompOffCredit partlyUsed = credit("1", "0.5", -1);
        CompOffCredit spent = credit("1", "1", -1);
        when(creditRepository.findByStatusAndExpiresOnBefore(CompOffCredit.AVAILABLE, today)).thenReturn(List.of(partlyUsed, spent));

        assertEquals(1, service.expireAndNotify(today));
        assertEquals(CompOffCredit.EXPIRED, partlyUsed.getStatus());
        assertEquals(0, new BigDecimal("0.5").compareTo(partlyUsed.getExpiredDays()));
        assertEquals(CompOffCredit.AVAILABLE, spent.getStatus());
    }

    @Test
    void choose_compOff_isBlockedWhenOvertimeAlreadyCalculatedForTheSameDay() {
        User employee = User.builder().id(employeeId).email("e@test.com").build();
        when(userRepository.findByEmail("e@test.com")).thenReturn(Optional.of(employee));
        CompOffClaim claim = CompOffClaim.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .workDate(today.minusDays(1)).creditDays(BigDecimal.ONE).dayType("WEEKLY_OFF").build();
        when(claimRepository.findLockedById(claim.getId())).thenReturn(Optional.of(claim));
        when(otCalculationRepository.findByEmployeeUserIdAndWorkDate(employeeId, claim.getWorkDate()))
                .thenReturn(Optional.of(OtCalculation.builder().status(OtCalculation.CALCULATED).build()));

        assertThrows(IllegalStateException.class, () -> service.choose(claim.getId(), "COMP_OFF", "e@test.com"));
        assertEquals(CompOffClaim.PENDING, claim.getChoice());
        verify(creditRepository, never()).save(any(CompOffCredit.class));
    }

    @Test
    void choose_isFinal_aSettledDayCannotBeSwitched() {
        User employee = User.builder().id(employeeId).email("e@test.com").build();
        when(userRepository.findByEmail("e@test.com")).thenReturn(Optional.of(employee));
        CompOffClaim claim = CompOffClaim.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .workDate(today.minusDays(1)).creditDays(BigDecimal.ONE).dayType("HOLIDAY").choice(CompOffClaim.OT).build();
        when(claimRepository.findLockedById(claim.getId())).thenReturn(Optional.of(claim));
        assertThrows(IllegalStateException.class, () -> service.choose(claim.getId(), "COMP_OFF", "e@test.com"));
    }

    @Test
    void adjust_deductBeyondBalance_isRejected() {
        User hr = User.builder().id(UUID.randomUUID()).email("hr@test.com").build();
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(hr));
        when(employeeRepository.existsById(employeeId)).thenReturn(true);
        available(credit("1", "0", 5));
        assertThrows(IllegalStateException.class,
                () -> service.adjust(new AdjustRequest(employeeId, new BigDecimal("-2"), "correction"), "hr@test.com"));
    }

    // ── the employee's choice ──

    private User actor(UUID id, String email) {
        User u = User.builder().id(id).email(email).build();
        lenient().when(userRepository.findByEmail(email)).thenReturn(Optional.of(u));
        lenient().when(userRepository.findById(id)).thenReturn(Optional.of(u));
        return u;
    }

    private CompOffClaim undecided(LocalDate day) {
        CompOffClaim claim = CompOffClaim.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .workDate(day).creditDays(BigDecimal.ONE).dayType("WEEKLY_OFF").build();
        lenient().when(claimRepository.findLockedById(claim.getId())).thenReturn(Optional.of(claim));
        return claim;
    }

    @Test
    void choose_overtime_isRefusedOnceThatPayrollIsLocked_butCompOffCanStillBeTaken() {
        settings.setOvertimeEnabled(true);
        settings.setRequireCreditApproval(false);
        actor(employeeId, "e@test.com");
        LocalDate day = today.minusDays(40);
        CompOffClaim claim = undecided(day);
        lenient().when(payrollLocks.lockedCycleByDate(eq(employeeId), any())).thenReturn(Map.of(day, "1 Oct 2026 to 31 Oct 2026"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.choose(claim.getId(), "OT", "e@test.com"));
        assertTrue(e.getMessage().contains("1 Oct 2026 to 31 Oct 2026"), e.getMessage());
        assertEquals(CompOffClaim.PENDING, claim.getChoice());

        service.choose(claim.getId(), "COMP_OFF", "e@test.com");
        assertEquals(CompOffClaim.COMP_OFF, claim.getChoice());
    }

    @Test
    void choose_overtime_isAcceptedWhilePayrollIsOpen_andEarnsNoCompOff() {
        settings.setOvertimeEnabled(true);
        actor(employeeId, "e@test.com");
        CompOffClaim claim = undecided(today.minusDays(2));

        assertEquals(CompOffClaim.OT, service.choose(claim.getId(), "OT", "e@test.com").choice());
        verify(creditRepository, never()).save(any(CompOffCredit.class));
    }

    @Test
    void mine_saysWhichOptionIsClosedForAnUndecidedDay() {
        actor(employeeId, "e@test.com");
        CompOffClaim lockedDay = undecided(today.minusDays(40));
        CompOffClaim overtimeDay = undecided(today.minusDays(3));
        when(claimRepository.findByEmployeeUserIdOrderByWorkDateDesc(employeeId)).thenReturn(List.of(overtimeDay, lockedDay));
        when(payrollLocks.lockedCycleByDate(eq(employeeId), any())).thenReturn(Map.of(lockedDay.getWorkDate(), "1 Oct 2026 to 31 Oct 2026"));
        when(otCalculationRepository.findByEmployeeUserIdInAndWorkDateBetween(any(), any(), any())).thenReturn(List.of(
                OtCalculation.builder().employeeUserId(employeeId).workDate(overtimeDay.getWorkDate()).status(OtCalculation.APPROVED).build()));

        var claims = service.mine("e@test.com").claims();

        assertNull(claims.get(0).overtimeBlocked());
        assertEquals("Overtime is already recorded for this day", claims.get(0).compOffBlocked());
        assertTrue(claims.get(1).overtimeBlocked().contains("can no longer be paid"));
        assertNull(claims.get(1).compOffBlocked());
    }

    @Test
    void detect_withCompOffOnly_neverCreditsADayAlreadyRecordedAsOvertime() {
        settings.setOvertimeEnabled(false);
        settings.setRequireCreditApproval(false);
        LocalDate day = today.minusDays(4);
        Attendance att = Attendance.builder().employeeUserId(employeeId).workDate(day)
                .checkInAt(day.atTime(9, 0)).checkOutAt(day.atTime(18, 0)).workedMinutes(540).build();
        when(attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(any(), any(), any())).thenReturn(List.of(att));
        when(employeeRepository.findAllByIdWithDepartment(any())).thenReturn(List.of(
                Employee.builder().userId(employeeId).fullName("Asha").build()));
        WorkingDayService.WeeklyOffBatchResolver off = mock(WorkingDayService.WeeklyOffBatchResolver.class);
        when(workingDayService.weeklyOffDaysResolver(any())).thenReturn(off);
        lenient().when(off.offDaysOn(any(), any())).thenReturn(Set.of(day.getDayOfWeek()));
        when(otCalculationRepository.findByEmployeeUserIdInAndWorkDateBetween(any(), any(), any())).thenReturn(List.of(
                OtCalculation.builder().employeeUserId(employeeId).workDate(day).status(OtCalculation.CALCULATED).build()));

        DetectResult r = service.detect(day, day, List.of(employeeId), null);

        assertEquals(0, r.created());
        assertEquals("Already recorded as overtime", r.skipped().get(0).reason());
        verify(creditRepository, never()).save(any(CompOffCredit.class));
    }

    // ── who decides, and from when a credit is valid ──

    private final UUID managerId = UUID.randomUUID();

    private CompOffCredit waiting(LocalDate expiresOn) {
        CompOffCredit c = CompOffCredit.builder().id(UUID.randomUUID()).employeeUserId(employeeId).creditDays(BigDecimal.ONE)
                .workDate(today.minusDays(60)).status(CompOffCredit.PENDING_APPROVAL).earnedOn(today.minusDays(60)).expiresOn(expiresOn).build();
        lenient().when(creditRepository.findById(c.getId())).thenReturn(Optional.of(c));
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)).thenReturn(Optional.of(
                EmployeeManagerHistory.builder().employeeUserId(employeeId).managerUserId(managerId).build()));
        return c;
    }

    @Test
    void aManagerDecidesTheirOwnReportsCredit_andItsValidityStartsAtTheApproval() {
        settings.setValidityDays(90);
        User manager = actor(managerId, "m@test.com");
        when(permissionService.hasAuthority(manager, "leave:APPROVE:ALL")).thenReturn(false);
        when(permissionService.hasAuthority(manager, "leave:APPROVE:TEAM")).thenReturn(true);
        CompOffCredit c = waiting(today.minusDays(1)); // would have been worthless on approval

        CreditDto dto = service.decide(c.getId(), new DecisionRequest("APPROVE", null), "m@test.com");

        assertEquals(CompOffCredit.AVAILABLE, c.getStatus());
        assertEquals(today.plusDays(90), dto.expiresOn());
    }

    @Test
    void approvingNeverShortensAnExpiryAlreadyGiven() {
        settings.setValidityDays(30);
        User manager = actor(managerId, "m@test.com");
        when(permissionService.hasAuthority(manager, "leave:APPROVE:ALL")).thenReturn(true);
        CompOffCredit c = waiting(today.plusDays(80));

        service.decide(c.getId(), new DecisionRequest("APPROVE", null), "m@test.com");

        assertEquals(today.plusDays(80), c.getExpiresOn());
    }

    @Test
    void nobodyDecidesTheirOwnCredit_orThatOfSomeoneElsesReport() {
        CompOffCredit c = waiting(today.plusDays(10));
        User self = actor(employeeId, "e@test.com");
        lenient().when(permissionService.hasAuthority(self, "leave:APPROVE:ALL")).thenReturn(true);
        User other = actor(UUID.randomUUID(), "o@test.com");
        lenient().when(permissionService.hasAuthority(other, "leave:APPROVE:TEAM")).thenReturn(true);

        assertThrows(AccessDeniedException.class, () -> service.decide(c.getId(), new DecisionRequest("APPROVE", null), "e@test.com"));
        assertThrows(AccessDeniedException.class, () -> service.decide(c.getId(), new DecisionRequest("APPROVE", null), "o@test.com"));
        assertEquals(CompOffCredit.PENDING_APPROVAL, c.getStatus());
    }

    @Test
    void theRequestToApprove_goesToSomeoneWhoCanDecideIt_once() {
        settings.setOvertimeEnabled(true);
        settings.setRequireCreditApproval(true);
        UUID hr = UUID.randomUUID();
        actor(employeeId, "e@test.com");
        User manager = actor(managerId, "m@test.com");
        waiting(today);
        when(permissionService.hasAuthority(manager, "leave:APPROVE:TEAM")).thenReturn(true, false);
        lenient().when(permissionService.activeUserIdsWithAuthority("leave", "APPROVE", "ALL")).thenReturn(Set.of(hr, employeeId));

        service.choose(undecided(today.minusDays(1)).getId(), "COMP_OFF", "e@test.com");
        verify(notificationService, times(1)).send(eq(managerId), any(), any(), any(), contains("/approvals"));
        verify(notificationService, never()).send(eq(hr), any(), any(), any(), any());

        // A manager whose leave approval was taken away can't decide it, so HR is told instead (never the employee).
        service.choose(undecided(today.minusDays(2)).getId(), "COMP_OFF", "e@test.com");
        verify(notificationService, times(1)).send(eq(hr), any(), any(), any(), contains("/approvals"));
        verify(notificationService, never()).send(eq(employeeId), any(), any(), any(), contains("/approvals"));
    }

    @Test
    void adjust_canAddSomeonesFirstCredit_withTheReasonAudited() {
        User hr = actor(UUID.randomUUID(), "hr@test.com");
        when(employeeRepository.existsById(employeeId)).thenReturn(true);
        when(auditSnapshot.toJson(any())).thenAnswer(i -> i.getArgument(0).toString());

        CreditDto dto = service.adjust(new AdjustRequest(employeeId, BigDecimal.ONE, " Worked the release weekend "), "hr@test.com");

        assertEquals(CompOffCredit.AVAILABLE, dto.status());
        verify(auditService).log(eq(hr.getId()), eq("COMP_OFF_ADJUSTED"), eq(employeeId), any(), contains("Worked the release weekend"));
    }

    @Test
    void theAdjustmentList_hasEveryActiveEmployee_alsoWithoutAnyCompOff() {
        when(employeeRepository.findActiveCodeRows()).thenReturn(List.<Object[]>of(
                new Object[]{UUID.randomUUID(), "E2", "Zoya"}, new Object[]{employeeId, "E1", "asha"}));
        assertEquals(List.of("asha", "Zoya"), service.adjustableEmployees().stream().map(e -> e.employeeName()).toList());
    }
}
