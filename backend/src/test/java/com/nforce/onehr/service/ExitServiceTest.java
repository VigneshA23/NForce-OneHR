package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.*;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.entity.ExitClearanceTask;
import com.nforce.onehr.entity.ExitEvent;
import com.nforce.onehr.entity.ExitSettings;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ExitCaseRepository;
import com.nforce.onehr.repository.ExitClearanceTaskRepository;
import com.nforce.onehr.repository.ExitEventRepository;
import com.nforce.onehr.repository.ExitSettingsRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExitServiceTest {

    @Mock private ExitCaseRepository caseRepository;
    @Mock private ExitEventRepository eventRepository;
    @Mock private ExitClearanceTaskRepository clearanceRepository;
    @Mock private ExitSettingsRepository settingsRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private LeaveBalanceRepository leaveBalanceRepository;
    @Mock private UserRepository userRepository;
    @Mock private EffectivePermissionService permissionService;
    @Mock private AuditService auditService;
    @Mock private NotificationService notificationService;
    @Mock private ExitNoticeService noticeService;
    @Mock private ExitClearanceService clearanceService;
    @Mock private ExitAccessService exitAccessService;
    @Mock private AssetService assetService;
    @InjectMocks private ExitService service;

    private final LocalDate today = LocalDate.now();
    private final UUID empId = UUID.randomUUID();
    private final UUID mgrId = UUID.randomUUID();
    private final UUID skipId = UUID.randomUUID();
    private final UUID hrId = UUID.randomUUID();
    private User empUser, mgrUser, skipUser, hrUser;
    private Employee emp;

    @BeforeEach
    void setUp() {
        empUser = User.builder().id(empId).email("emp@x.com").active(true).build();
        mgrUser = User.builder().id(mgrId).email("mgr@x.com").active(true).build();
        skipUser = User.builder().id(skipId).email("skip@x.com").active(true).build();
        hrUser = User.builder().id(hrId).email("hr@x.com").active(true).build();
        emp = Employee.builder().userId(empId).user(empUser).employeeCode("E1").fullName("Asha Rao")
                .confirmationDate(today.minusYears(1)).build();

        lenient().when(settingsRepository.findById(ExitSettings.SINGLETON_ID)).thenReturn(Optional.of(ExitSettings.builder().build()));
        for (User u : List.of(empUser, mgrUser, skipUser, hrUser)) {
            lenient().when(userRepository.findByEmail(u.getEmail())).thenReturn(Optional.of(u));
            lenient().when(userRepository.findById(u.getId())).thenReturn(Optional.of(u));
        }
        lenient().when(employeeRepository.findByUser_Email("emp@x.com")).thenReturn(Optional.of(emp));
        lenient().when(employeeRepository.findById(empId)).thenReturn(Optional.of(emp));
        lenient().when(employeeRepository.findAllById(anyCollection())).thenReturn(List.of(emp));
        lenient().when(caseRepository.save(any(ExitCase.class))).thenAnswer(i -> {
            ExitCase c = i.getArgument(0);
            if (c.getId() == null) c.setId(UUID.randomUUID());
            if (c.getCreatedAt() == null) c.setCreatedAt(LocalDateTime.now());
            return c;
        });
        lenient().when(caseRepository.findFirstByEmployeeUserIdAndStatusIn(eq(empId), anyCollection())).thenReturn(Optional.empty());
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(empId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(empId).managerUserId(mgrId).build()));
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(mgrId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(mgrId).managerUserId(skipId).build()));
        lenient().when(historyRepository.findCurrentDirectReportIds(mgrId)).thenReturn(List.of(empId));
        lenient().when(historyRepository.findCurrentDirectReportIds(skipId)).thenReturn(List.of(mgrId));
        lenient().when(permissionService.hasAuthority(hrUser, ExitService.VIEW_ALL)).thenReturn(true);
        lenient().when(permissionService.hasAuthority(hrUser, ExitService.APPROVE_ALL)).thenReturn(true);
        lenient().when(permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")).thenReturn(Set.of(hrId));
        lenient().when(clearanceRepository.findByCaseIdOrderByCreatedAtAsc(any())).thenReturn(List.of());
    }

    private ResignRequest req(LocalDate requested) {
        return new ResignRequest("PERSONAL", "Moving cities", requested, "asha@home.com", "+91 98765 43210");
    }

    private ExitCase pendingCase(String status) {
        return ExitCase.builder().id(UUID.randomUUID()).employeeUserId(empId).approverUserId(mgrId).status(status)
                .reasonCategory("PERSONAL").resignationDate(today).noticeDays(60).calculatedLwd(today.plusDays(60))
                .createdAt(LocalDateTime.now()).build();
    }

    private ExitCase load(ExitCase c) {
        lenient().when(caseRepository.findById(c.getId())).thenReturn(Optional.of(c));
        return c;
    }

    // ---------------------------------------------------------------- resign

    @Test
    void resign_usesConfirmedNoticeAndStartsAtManager() {
        ExitCaseDetail d = service.resign(req(null), null, "emp@x.com");
        ExitCase saved = capturedCase();
        assertEquals(ExitCase.PENDING_MANAGER, saved.getStatus());
        assertEquals(60, saved.getNoticeDays());
        assertEquals(today.plusDays(60), saved.getCalculatedLwd());
        assertEquals(mgrId, saved.getApproverUserId());
        assertNotNull(d);
        verify(notificationService).send(eq(mgrId), eq("EXIT_SUBMITTED"), any(), any(), any());
        verify(notificationService).send(eq(hrId), eq("EXIT_SUBMITTED"), any(), any(), any());
    }

    @Test
    void resign_onProbationUsesProbationNotice() {
        emp.setConfirmationDate(null);
        emp.setProbationEndDate(today.plusMonths(2));
        service.resign(req(null), null, "emp@x.com");
        ExitCase saved = capturedCase();
        assertTrue(saved.isProbation());
        assertEquals(30, saved.getNoticeDays());
        assertEquals(today.plusDays(30), saved.getCalculatedLwd());
    }

    @Test
    void resign_isBlockedWhenAnExitIsAlreadyActive() {
        when(caseRepository.findFirstByEmployeeUserIdAndStatusIn(eq(empId), anyCollection())).thenReturn(Optional.of(pendingCase(ExitCase.PENDING_MANAGER)));
        assertThrows(IllegalStateException.class, () -> service.resign(req(null), null, "emp@x.com"));
        verify(caseRepository, never()).save(any());
    }

    @Test
    void resign_rejectsRequestedLwdAfterTheNoticeEnds() {
        assertThrows(IllegalArgumentException.class, () -> service.resign(req(today.plusDays(61)), null, "emp@x.com"));
    }

    @Test
    void resign_withNoManagerGoesStraightToHr() {
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(empId)).thenReturn(Optional.empty());
        service.resign(req(today.plusDays(10)), null, "emp@x.com");
        ExitCase saved = capturedCase();
        assertEquals(ExitCase.PENDING_HR, saved.getStatus());
        assertNull(saved.getApproverUserId());
    }

    private ExitCase capturedCase() {
        ArgumentCaptor<ExitCase> cap = ArgumentCaptor.forClass(ExitCase.class);
        verify(caseRepository, org.mockito.Mockito.atLeastOnce()).save(cap.capture());
        return cap.getAllValues().get(0);
    }

    // ---------------------------------------------------------------- manager review

    @Test
    void manager_approveMovesToHrAndSavesLwd() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_MANAGER));
        LocalDate lwd = today.plusDays(30);
        service.managerDecide(c.getId(), new ManagerDecisionRequest("APPROVE", "ok", lwd, true, "WAIVE"), "mgr@x.com");
        assertEquals(ExitCase.PENDING_HR, c.getStatus());
        assertEquals(lwd, c.getManagerLwd());
        assertEquals(Boolean.TRUE, c.getRehireEligible());
        assertEquals("WAIVE", c.getShortfallRecommendation());
    }

    @Test
    void manager_holdNeedsANoteAndShowsUnderDiscussion() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_MANAGER));
        assertThrows(IllegalArgumentException.class, () -> service.managerDecide(c.getId(), new ManagerDecisionRequest("HOLD", " ", null, null, null), "mgr@x.com"));
        service.managerDecide(c.getId(), new ManagerDecisionRequest("HOLD", "Let's talk", null, null, null), "mgr@x.com");
        assertEquals(ExitCase.UNDER_DISCUSSION, c.getStatus());
        assertEquals("Let's talk", c.getManagerComment());
    }

    @Test
    void manager_rejectWithoutCommentIsBlocked() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_MANAGER));
        assertThrows(IllegalArgumentException.class, () -> service.managerDecide(c.getId(), new ManagerDecisionRequest("REJECT", null, null, null, null), "mgr@x.com"));
        assertEquals(ExitCase.PENDING_MANAGER, c.getStatus());
        service.managerDecide(c.getId(), new ManagerDecisionRequest("REJECT", "Stay please", null, null, null), "mgr@x.com");
        assertEquals(ExitCase.REJECTED, c.getStatus());
    }

    @Test
    void manager_whoIsNotTheApproverIsDenied_untilEscalatedThenSkipLevelMayAct() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_MANAGER));
        ManagerDecisionRequest approve = new ManagerDecisionRequest("APPROVE", null, null, null, null);
        assertThrows(AccessDeniedException.class, () -> service.managerDecide(c.getId(), approve, "skip@x.com"));
        assertThrows(AccessDeniedException.class, () -> service.managerDecide(c.getId(), approve, "emp@x.com"));
        c.setEscalatedAt(LocalDateTime.now());
        service.managerDecide(c.getId(), approve, "skip@x.com");
        assertEquals(ExitCase.PENDING_HR, c.getStatus());
    }

    // ---------------------------------------------------------------- HR

    @Test
    void hr_approveLocksLwdCreatesClearanceAndMarksTheEmployee() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_HR));
        c.setManagerLwd(today.plusDays(30));
        service.hrApprove(c.getId(), new HrApproveRequest(null, "RESIGNATION", "R1", "RECOVER", null, false, null, null), "hr@x.com");
        assertEquals(ExitCase.APPROVED, c.getStatus());
        assertTrue(c.isLwdLocked());
        assertEquals(today.plusDays(30), c.getFinalLwd());
        verify(clearanceService).createTasks(c, today.plusDays(30), today);
        assertEquals(today.plusDays(30), emp.getLastWorkingDay());
        assertEquals(today, emp.getNoticePeriodStartDate());
    }

    @Test
    void hr_changingTheLwdNeedsACommentAndNotifiesTheManager() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_HR));
        c.setManagerLwd(today.plusDays(30));
        LocalDate changed = today.plusDays(20);
        assertThrows(IllegalArgumentException.class, () -> service.hrApprove(c.getId(), new HrApproveRequest(changed, null, null, null, null, false, null, null), "hr@x.com"));
        service.hrApprove(c.getId(), new HrApproveRequest(changed, null, null, null, "Project ends", false, null, null), "hr@x.com");
        assertEquals(changed, c.getFinalLwd());
        verify(notificationService).send(eq(mgrId), eq("EXIT_LWD_CHANGED"), any(), any(), any());
        verify(notificationService).send(eq(empId), eq("EXIT_APPROVED"), any(), any(), any());
    }

    @Test
    void hr_pastLwdNeedsConfirmation() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_HR));
        c.setResignationDate(today.minusDays(40));
        c.setManagerLwd(today.minusDays(5));
        HrApproveRequest unconfirmed = new HrApproveRequest(null, null, null, null, null, false, null, null);
        assertThrows(IllegalStateException.class, () -> service.hrApprove(c.getId(), unconfirmed, "hr@x.com"));
        assertEquals(ExitCase.PENDING_HR, c.getStatus());
        service.hrApprove(c.getId(), new HrApproveRequest(null, null, null, null, null, true, null, null), "hr@x.com");
        assertEquals(ExitCase.APPROVED, c.getStatus());
        verify(auditService).log(eq(hrId), eq("EXIT_HR_APPROVED_PAST_LWD"), eq(c.getId()));
    }

    @Test
    void hr_cannotApproveBeforeTheManagerUnlessEscalated_orTheirOwnExit() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_MANAGER));
        HrApproveRequest approve = new HrApproveRequest(null, null, null, null, null, false, null, null);
        assertThrows(IllegalStateException.class, () -> service.hrApprove(c.getId(), approve, "hr@x.com"));
        c.setEmployeeUserId(hrId);
        assertThrows(AccessDeniedException.class, () -> service.hrApprove(c.getId(), approve, "hr@x.com"));
    }

    // ---------------------------------------------------------------- withdrawal

    @Test
    void withdraw_beforeApprovalClosesImmediately() {
        ExitCase c = pendingCase(ExitCase.PENDING_MANAGER);
        when(caseRepository.findFirstByEmployeeUserIdAndStatusIn(eq(empId), anyCollection())).thenReturn(Optional.of(c));
        service.withdraw(new WithdrawRequest("Changed my mind"), "emp@x.com");
        assertEquals(ExitCase.WITHDRAWN, c.getStatus());
        assertNotNull(c.getClosedAt());
    }

    @Test
    void withdraw_afterApprovalRoutesToManagerThenHr() {
        ExitCase c = pendingCase(ExitCase.APPROVED);
        c.setFinalLwd(today.plusDays(10));
        c.setLwdLocked(true);
        load(c);
        when(caseRepository.findFirstByEmployeeUserIdAndStatusIn(eq(empId), anyCollection())).thenReturn(Optional.of(c));
        service.withdraw(new WithdrawRequest("Plans changed"), "emp@x.com");
        assertEquals(ExitCase.APPROVED, c.getStatus());
        assertEquals(ExitCase.WD_PENDING_MANAGER, c.getWithdrawalStatus());

        service.managerWithdrawalDecision(c.getId(), new WithdrawalDecisionRequest(true, null), "mgr@x.com");
        assertEquals(ExitCase.WD_PENDING_HR, c.getWithdrawalStatus());

        emp.setNoticePeriodStartDate(today);
        emp.setLastWorkingDay(c.getFinalLwd());
        service.hrWithdrawalDecision(c.getId(), new WithdrawalDecisionRequest(true, null), "hr@x.com");
        assertEquals(ExitCase.WITHDRAWN, c.getStatus());
        verify(clearanceService).cancel(c);
        assertNull(emp.getLastWorkingDay());
        assertNull(emp.getNoticePeriodStartDate());
    }

    @Test
    void withdraw_isRefusedOnceTheLwdHasPassed() {
        ExitCase c = pendingCase(ExitCase.APPROVED);
        c.setFinalLwd(today.minusDays(1));
        when(caseRepository.findFirstByEmployeeUserIdAndStatusIn(eq(empId), anyCollection())).thenReturn(Optional.of(c));
        assertThrows(IllegalStateException.class, () -> service.withdraw(new WithdrawRequest("late"), "emp@x.com"));
        assertEquals(ExitCase.WD_NONE, c.getWithdrawalStatus());
    }

    // ---------------------------------------------------------------- visibility and escalation

    @Test
    void team_includesIndirectReporteesAndNobodyElse() {
        assertEquals(Set.of(mgrId, empId), service.reporteeTree(skipId));
        assertEquals(Set.of(empId), service.reporteeTree(mgrId));
        assertTrue(service.reporteeTree(empId).isEmpty());
    }

    @Test
    void teamCase_forSomeoneOutsideTheReportingLineIs403() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_MANAGER));
        assertDoesNotThrow(() -> service.teamCase(c.getId(), "skip@x.com"));   // indirect manager
        assertThrows(AccessDeniedException.class, () -> service.teamCase(c.getId(), "hr@x.com"));  // not in the line
        assertThrows(AccessDeniedException.class, () -> service.teamCase(c.getId(), "emp@x.com")); // their own case via team view
    }

    @Test
    void letter_isOnlyForTheOwnerTheReportingLineOrHr() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_MANAGER));
        c.setLetterName("l.pdf");
        c.setLetterType("application/pdf");
        c.setLetterContent(new byte[]{1});
        User stranger = User.builder().id(UUID.randomUUID()).email("x@x.com").active(true).build();
        when(userRepository.findByEmail("x@x.com")).thenReturn(Optional.of(stranger));
        assertThrows(AccessDeniedException.class, () -> service.letter(c.getId(), "x@x.com"));
        assertNotNull(service.letter(c.getId(), "emp@x.com"));
        assertNotNull(service.letter(c.getId(), "mgr@x.com"));
        assertNotNull(service.letter(c.getId(), "hr@x.com"));
    }

    @Test
    void access_defaultsPerRole() {
        assertEquals("my-request", service.access("emp@x.com").defaultView());
        assertEquals("team", service.access("mgr@x.com").defaultView());
        ExitAccess hr = service.access("hr@x.com");
        assertEquals("org", hr.defaultView());
        assertTrue(hr.org());
        assertFalse(service.access("emp@x.com").org());
    }

    @Test
    void escalation_firesOnceAfterTheSlaToSkipLevelAndHr() {
        ExitCase overdue = pendingCase(ExitCase.PENDING_MANAGER);
        overdue.setCreatedAt(LocalDateTime.now().minusDays(4));
        ExitCase fresh = pendingCase(ExitCase.PENDING_MANAGER);
        when(caseRepository.findByStatus(ExitCase.PENDING_MANAGER)).thenReturn(List.of(overdue, fresh));
        assertEquals(1, service.escalateOverdue(LocalDateTime.now()));
        assertNotNull(overdue.getEscalatedAt());
        assertNull(fresh.getEscalatedAt());
        verify(notificationService).send(eq(skipId), eq("EXIT_ESCALATED"), any(), any(), any());
        verify(notificationService).send(eq(hrId), eq("EXIT_ESCALATED"), any(), any(), any());
        assertEquals(0, service.escalateOverdue(LocalDateTime.now()));
    }

    // ---------------------------------------------------------------- US-E07: HR-initiated exits

    private InitiateRequest initiate(String type, LocalDate lwd, boolean immediateEffect, LocalDate absentSince, List<LocalDate> notices) {
        return new InitiateRequest(empId, type, "Reason", null, lwd, null, immediateEffect, absentSince, notices, null, false);
    }

    @Test
    void initiate_skipsSubmissionAndIsApprovedServingNotice() {
        service.initiate(initiate("TERMINATION", today.plusDays(10), false, null, null), null, "hr@x.com");
        ExitCase saved = capturedCase();
        assertEquals(ExitCase.APPROVED, saved.getStatus());
        assertTrue(saved.isInitiatedByHr());
        assertFalse(saved.isImmediate());
        assertFalse(saved.isFnfHold());
        verify(clearanceService).createTasks(any(ExitCase.class), eq(today.plusDays(10)), eq(today));
        verify(notificationService).send(eq(empId), eq("EXIT_APPROVED"), any(), any(), any());
    }

    @Test
    void initiate_lwdTodayIsImmediate() {
        service.initiate(initiate("TERMINATION", today, false, null, null), null, "hr@x.com");
        assertTrue(capturedCase().isImmediate());
    }

    @Test
    void initiate_terminationWithImmediateEffectUsesTodayAndRevokesAccessOnTheLwd() {
        service.initiate(initiate("TERMINATION", null, true, null, null), null, "hr@x.com");
        ExitCase saved = capturedCase();
        assertTrue(saved.isImmediateEffect());
        assertEquals(today, saved.getFinalLwd());
        assertEquals(today, saved.getAccessRevokeOn());
    }

    @Test
    void initiate_abscondingHoldsFnfAndDoesNotNotifyTheEmployee() {
        LocalDate since = today.minusDays(5);
        service.initiate(initiate("ABSCONDING", today, false, since, List.of(today.minusDays(3), today.minusDays(1))), null, "hr@x.com");
        ExitCase saved = capturedCase();
        assertTrue(saved.isFnfHold());
        assertNull(saved.getFnfReleasedAt());
        assertEquals(since, saved.getAbsentSince());
        assertEquals(today.minusDays(3) + "," + today.minusDays(1), saved.getNoticesSentDates());
        verify(notificationService, never()).send(eq(empId), any(), any(), any(), any());
    }

    @Test
    void initiate_abscondingNeedsTheAbsentSinceDate() {
        assertThrows(IllegalArgumentException.class,
                () -> service.initiate(initiate("ABSCONDING", today, false, null, null), null, "hr@x.com"));
    }

    @Test
    void initiate_retirementDefaultsTheLwdFromDateOfBirthAndRetirementAge() {
        emp.setDateOfBirth(LocalDate.of(1970, 6, 15));
        service.initiate(initiate("RETIREMENT", null, false, null, null), null, "hr@x.com");
        assertEquals(LocalDate.of(2030, 6, 15), capturedCase().getFinalLwd());
        assertEquals(LocalDate.of(2030, 6, 15), service.retirementDate(empId).retirementDate());
    }

    @Test
    void initiate_retirementWithoutDateOfBirthIsRejected() {
        assertThrows(IllegalStateException.class,
                () -> service.initiate(initiate("RETIREMENT", null, false, null, null), null, "hr@x.com"));
    }

    @Test
    void releaseFnf_needsAHoldAndRecordsTheRelease() {
        ExitCase c = load(pendingCase(ExitCase.APPROVED));
        assertThrows(IllegalStateException.class, () -> service.releaseFnf(c.getId(), new FnfReleaseRequest("ok"), "hr@x.com"));
        c.setFnfHold(true);
        service.releaseFnf(c.getId(), new FnfReleaseRequest(" Cleared by legal "), "hr@x.com");
        assertNotNull(c.getFnfReleasedAt());
        assertEquals(hrId, c.getFnfReleasedBy());
        assertEquals("Cleared by legal", c.getFnfReleaseComment());
        assertThrows(IllegalStateException.class, () -> service.releaseFnf(c.getId(), new FnfReleaseRequest("again"), "hr@x.com"));
    }

    @Test
    void initiate_immediateEffectEndsAccessRightAway_afterTellingTheEmployee() {
        service.initiate(initiate("TERMINATION", null, true, null, null), null, "hr@x.com");
        ExitCase saved = capturedCase();
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(notificationService, exitAccessService);
        order.verify(notificationService).send(eq(empId), eq("EXIT_APPROVED"), any(), any(), any());
        order.verify(exitAccessService).exit(saved.getId());
    }

    @Test
    void initiate_withoutImmediateEffectLeavesAccessToTheNightlyJob() {
        service.initiate(initiate("TERMINATION", today, false, null, null), null, "hr@x.com");
        verify(exitAccessService, never()).exit(any());
    }

    @Test
    void initiate_immediateEffectWithAFutureLastDayIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> service.initiate(initiate("TERMINATION", today.plusDays(3), true, null, null), null, "hr@x.com"));
        verify(caseRepository, never()).save(any());
    }

    // ---------------------------------------------------------------- who reads what on a case

    private ExitCase sensitiveCase() {
        ExitCase c = load(pendingCase(ExitCase.APPROVED));
        c.setReasonDetail("Moving cities");
        c.setReasonCode("RELOCATION");
        c.setPersonalEmail("asha@home.com");
        c.setPersonalPhone("+91 98765 43210");
        c.setLetterName("l.pdf");
        c.setLetterContent(new byte[]{1});
        c.setManagerComment("Average performer");
        c.setRehireEligible(false);
        c.setShortfallRecommendation("RECOVER");
        c.setFinalLwd(today.plusDays(30));
        c.setNoticeCalculatedAt(LocalDateTime.now());
        c.setNoticeServedDays(31);
        c.setShortfallDays(29);
        c.setLeaveAdjustedDays(BigDecimal.ZERO);
        c.setNetShortfallDays(new BigDecimal("29"));
        c.setPerDayPay(new BigDecimal("1000"));
        c.setRecoveryAmount(new BigDecimal("29000"));
        lenient().when(eventRepository.findByCaseIdOrderByCreatedAtAsc(c.getId())).thenReturn(List.of(
                ExitEvent.builder().caseId(c.getId()).event("MANAGER_APPROVED").note("LWD x - Average performer").build(),
                ExitEvent.builder().caseId(c.getId()).event("NOTICE_CALCULATED").note("recovery 29000").build(),
                ExitEvent.builder().caseId(c.getId()).event("FNF_CALCULATED").note("Net 51000").build(),
                ExitEvent.builder().caseId(c.getId()).event("WITHDRAWAL_REQUESTED").note("Family reasons").build(),
                ExitEvent.builder().caseId(c.getId()).event("CLEARANCE_CLEARED").note("IT: Laptop").build()));
        lenient().when(historyRepository.findCurrentManagerInfoByEmployeeIds(any()))
                .thenReturn(java.util.Collections.singletonList(new Object[]{empId, mgrId, "mgr@x.com", "Manager"}));
        return c;
    }

    private static String notes(ExitCaseDetail d) {
        return d.timeline().stream().map(e -> e.event() + "=" + e.note()).toList().toString();
    }

    @Test
    void theEmployee_neverReceivesTheManagersCommentRehireAnswerOrAmounts() {
        ExitCase c = sensitiveCase();
        when(caseRepository.findByEmployeeUserIdOrderByCreatedAtDesc(empId)).thenReturn(List.of(c));
        ExitCaseDetail d = service.mine("emp@x.com").active();
        ExitCaseDto x = d.exitCase();
        assertNull(x.managerComment());
        assertNull(x.rehireEligible());
        assertNull(x.shortfallRecommendation());
        assertNull(x.notice().recoveryAmount());
        assertNull(x.notice().perDayPay());
        assertEquals(29, x.notice().shortfallDays(), "the day counts are still shown");
        assertEquals("asha@home.com", x.personalEmail(), "their own details stay");
        assertEquals("[MANAGER_APPROVED=null, NOTICE_CALCULATED=null, WITHDRAWAL_REQUESTED=Family reasons, CLEARANCE_CLEARED=IT: Laptop]", notes(d));
        verify(clearanceService).toDtos(any(), eq(true));
    }

    @Test
    void managersFurtherUp_followTheExitWithoutContactDetailsReasonOrMoney() {
        ExitCase c = sensitiveCase();
        ExitCaseDetail d = service.teamCase(c.getId(), "skip@x.com");
        ExitCaseDto x = d.exitCase();
        assertNull(x.personalEmail());
        assertNull(x.personalPhone());
        assertNull(x.reasonCategory());
        assertNull(x.reasonDetail());
        assertNull(x.reasonCode());
        assertNull(x.letterName());
        assertNull(x.notice().recoveryAmount());
        assertEquals(c.getFinalLwd(), x.finalLwd());
        assertFalse(notes(d).contains("Family reasons") || notes(d).contains("29000") || notes(d).contains("51000"), notes(d));
        assertThrows(AccessDeniedException.class, () -> service.letter(c.getId(), "skip@x.com"));

        when(caseRepository.findByEmployeeUserIdInOrderByCreatedAtDesc(any())).thenReturn(List.of(c));
        assertNull(service.team("skip@x.com").get(0).personalPhone(), "the list is filtered too");
    }

    @Test
    void theDirectManagerHrAndTheEscalatedReviewer_keepTheFullView() {
        ExitCase c = sensitiveCase();
        for (ExitCaseDetail d : List.of(service.teamCase(c.getId(), "mgr@x.com"), service.orgCase(c.getId(), "hr@x.com"))) {
            assertEquals("asha@home.com", d.exitCase().personalEmail());
            assertEquals("Moving cities", d.exitCase().reasonDetail());
            assertEquals("Average performer", d.exitCase().managerComment());
            assertEquals(new BigDecimal("29000"), d.exitCase().notice().recoveryAmount());
            assertTrue(notes(d).contains("Net 51000"));
        }
        c.setEscalatedAt(LocalDateTime.now());
        assertEquals("Moving cities", service.teamCase(c.getId(), "skip@x.com").exitCase().reasonDetail());
        assertNotNull(service.letter(c.getId(), "skip@x.com"));
    }

    // ---------------------------------------------------------------- shortfall and reason codes

    @Test
    void headerShortfall_matchesTheNoticeSettlement() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_HR));
        c.setManagerLwd(today.plusDays(30)); // 31 of 60 days served, counting both ends
        assertEquals(29, service.orgCase(c.getId(), "hr@x.com").exitCase().shortfallDays());
        c.setManagerLwd(today.plusDays(59)); // the full 60 days
        assertEquals(0, service.orgCase(c.getId(), "hr@x.com").exitCase().shortfallDays());
    }

    @Test
    void buyout_isStoredAndShownAsRecover() {
        ExitCase c = load(pendingCase(ExitCase.PENDING_MANAGER));
        service.managerDecide(c.getId(), new ManagerDecisionRequest("APPROVE", null, null, null, "BUYOUT"), "mgr@x.com");
        assertEquals("RECOVER", c.getShortfallRecommendation());
        c.setShortfallDecision("BUYOUT"); // an older case
        assertEquals("RECOVER", service.orgCase(c.getId(), "hr@x.com").exitCase().shortfallDecision());
    }

    @Test
    void reasonCode_mustBeOnTheConfiguredList() {
        ExitSettings s = ExitSettings.builder().reasonCodes("PAY,RELOCATION").build();
        assertEquals("PAY", ExitService.reasonCode(" pay ", null, s));
        assertNull(ExitService.reasonCode(" ", "PAY", s));
        assertEquals("OLD", ExitService.reasonCode("OLD", "OLD", s), "a code already on the case is kept");
        assertThrows(IllegalArgumentException.class, () -> ExitService.reasonCode("ANYTHING", null, s));
        assertEquals("ANYTHING", ExitService.reasonCode("ANYTHING", null, ExitSettings.builder().build()));
    }
}
