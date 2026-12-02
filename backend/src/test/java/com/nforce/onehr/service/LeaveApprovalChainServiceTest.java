package com.nforce.onehr.service;

import com.nforce.onehr.entity.ApprovalRule;
import com.nforce.onehr.entity.ApprovalRuleLevel;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveRequestApproval;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.ApprovalRuleLevelRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveRequestApprovalRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** LV-12: routing a leave request through a Workflow Studio LEAVE rule's levels, deciding, and SLA escalation. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LeaveApprovalChainServiceTest {

    @Mock ApprovalRuleEvaluationService evaluationService;
    @Mock ApprovalRuleLevelRepository levelRepository;
    @Mock LeaveRequestApprovalRepository stepRepository;
    @Mock LeaveRequestRepository leaveRequestRepository;
    @Mock EmployeeManagerHistoryRepository historyRepository;
    @Mock UserRepository userRepository;
    @Mock EmployeeRepository employeeRepository;
    @Mock EffectivePermissionService effectivePermissionService;
    @Mock ApprovalDelegationService delegationService;
    @Mock NotificationService notificationService;
    @Mock AuditService auditService;
    @Mock AuditSnapshotSerializer auditSnapshot;
    @InjectMocks LeaveApprovalChainService service;

    final UUID employee = UUID.randomUUID();
    final UUID manager = UUID.randomUUID();
    final UUID skipManager = UUID.randomUUID();
    final UUID named = UUID.randomUUID();
    final UUID hr = UUID.randomUUID();
    final UUID delegate = UUID.randomUUID();
    final UUID stranger = UUID.randomUUID();
    final ApprovalRule rule = ApprovalRule.builder().id(UUID.randomUUID()).requestType("LEAVE").build();
    final List<LeaveRequestApproval> store = new ArrayList<>();
    LeaveRequest request;

    @BeforeEach
    void setUp() {
        LeaveType paid = LeaveType.builder().id(UUID.randomUUID()).code("PAID").name("Paid Leave").build();
        request = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employee).leaveType(paid)
                .startDate(LocalDate.of(2026, 12, 14)).endDate(LocalDate.of(2026, 12, 21))
                .totalDays(new BigDecimal("6")).status("PENDING").employeeReason("Trip").build();
        when(leaveRequestRepository.findById(request.getId())).thenReturn(Optional.of(request));

        for (UUID id : List.of(employee, manager, skipManager, named, hr, delegate, stranger)) {
            User u = User.builder().id(id).email(id + "@x.com").active(true).build();
            when(userRepository.findById(id)).thenReturn(Optional.of(u));
            boolean approver = !id.equals(employee) && !id.equals(stranger);
            when(effectivePermissionService.hasAuthority(argThat(x -> x != null && id.equals(x.getId())), eq("leave:APPROVE:TEAM")))
                    .thenReturn(approver);
            when(effectivePermissionService.hasAuthority(argThat(x -> x != null && id.equals(x.getId())), eq("leave:APPROVE:ALL")))
                    .thenReturn(id.equals(hr));
        }
        when(userRepository.findActiveHrAdminUserIds()).thenReturn(Set.of(hr));
        managerOf(employee, manager);

        // An in-memory leave_request_approvals table.
        when(stepRepository.findByLeaveRequestIdOrderByLevelNoAsc(any())).thenAnswer(i -> store.stream()
                .filter(s -> s.getLeaveRequestId().equals(i.getArgument(0))).collect(java.util.stream.Collectors.toCollection(ArrayList::new)));
        when(stepRepository.saveAll(any())).thenAnswer(i -> {
            for (LeaveRequestApproval s : (Collection<LeaveRequestApproval>) i.getArgument(0)) {
                if (s.getId() == null) s.setId(UUID.randomUUID());
                if (!store.contains(s)) store.add(s);
            }
            return i.getArgument(0);
        });
        when(stepRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(stepRepository.findById(any())).thenAnswer(i -> store.stream().filter(s -> s.getId().equals(i.getArgument(0))).findFirst());
        when(stepRepository.existsByLeaveRequestId(any())).thenAnswer(i -> store.stream().anyMatch(s -> s.getLeaveRequestId().equals(i.getArgument(0))));
    }

    private void managerOf(UUID emp, UUID mgr) {
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(emp))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(emp).managerUserId(mgr).build()));
    }

    private ApprovalRuleLevel level(int no, String type, UUID user, Integer sla) {
        return ApprovalRuleLevel.builder().ruleId(rule.getId()).levelNo(no).approverType(type).approverUserId(user).slaHours(sla).build();
    }

    private void ruleWith(ApprovalRuleLevel... levels) {
        when(evaluationService.evaluateLeave(any(), any())).thenReturn(Optional.of(rule));
        when(levelRepository.findByRuleIdOrderByLevelNoAsc(rule.getId())).thenReturn(List.of(levels));
    }

    private User user(UUID id) {
        return userRepository.findById(id).orElseThrow();
    }

    private LeaveRequestApproval step(int level) {
        return store.stream().filter(s -> s.getLevelNo() == level).findFirst().orElseThrow();
    }

    private boolean approveAs(UUID actor, boolean override) {
        LeaveApprovalChainService.Decider d = service.requireDecider(user(actor), request, override);
        return service.approve(request, user(actor), d);
    }

    // ── Routing ──

    @Test
    void noMatchingRule_keepsTheSingleLevelRouting() {
        when(evaluationService.evaluateLeave(any(), any())).thenReturn(Optional.empty());

        assertFalse(service.route(request, user(employee), false));
        assertTrue(store.isEmpty());
        assertNull(request.getApprovalRuleId());
    }

    @Test
    void matchingRule_copiesItsLevels_level1IsDueAfterItsSla_andItsApproverIsTold() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, 48), level(2, ApprovalRuleLevel.HR, null, null));
        Instant before = Instant.now();

        assertTrue(service.route(request, user(employee), false));

        assertEquals(rule.getId(), request.getApprovalRuleId());
        assertEquals(LeaveRequestApproval.PENDING, step(1).getStatus());
        assertEquals(manager, step(1).getApproverUserId());
        Duration due = Duration.between(before, step(1).getDueAt());
        assertTrue(due.compareTo(Duration.ofHours(48)) >= 0 && due.compareTo(Duration.ofHours(48).plusMinutes(1)) < 0);
        assertEquals(LeaveRequestApproval.WAITING, step(2).getStatus());
        verify(notificationService).send(eq(manager), eq("LEAVE_REQUEST_SUBMITTED"), any(), contains("Level 1 of 2"), any());
    }

    @Test
    void aLevelNobodyCanTake_isSkippedWithTheReason() {
        // The manager has no manager of their own: no skip-level manager.
        ruleWith(level(1, ApprovalRuleLevel.SKIP_LEVEL_MANAGER, null, null), level(2, ApprovalRuleLevel.USER, named, null));

        service.route(request, user(employee), false);

        assertEquals(LeaveRequestApproval.SKIPPED, step(1).getStatus());
        assertEquals("Skipped: no skip-level manager", step(1).getNote());
        assertEquals(LeaveRequestApproval.PENDING, step(2).getStatus());
        verify(notificationService).send(eq(named), any(), any(), any(), any());
    }

    @Test
    void theSkipLevelManagerIsTheManagersManager() {
        managerOf(manager, skipManager);
        ruleWith(level(1, ApprovalRuleLevel.SKIP_LEVEL_MANAGER, null, null));

        service.route(request, user(employee), false);

        assertEquals(skipManager, step(1).getApproverUserId());
        assertEquals(LeaveRequestApproval.PENDING, step(1).getStatus());
    }

    @Test
    void everyLevelSkipped_sendsTheRequestToHr() {
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employee)).thenReturn(Optional.empty());
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, 24));

        service.route(request, user(employee), false);

        assertEquals(LeaveRequestApproval.SKIPPED, step(1).getStatus());
        assertEquals(ApprovalRuleLevel.HR, step(2).getApproverType());
        assertEquals(LeaveRequestApproval.PENDING, step(2).getStatus());
        verify(notificationService).send(eq(hr), any(), any(), any(), any());
    }

    // ── Deciding ──

    @Test
    void approvingLevel1_movesTheRequestToLevel2_andTellsTheEmployee() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, null), level(2, ApprovalRuleLevel.USER, named, 24));
        service.route(request, user(employee), false);

        assertFalse(approveAs(manager, false));

        assertEquals(LeaveRequestApproval.APPROVED, step(1).getStatus());
        assertEquals(manager, step(1).getActedBy());
        assertEquals(LeaveRequestApproval.PENDING, step(2).getStatus());
        assertNotNull(step(2).getDueAt());
        verify(notificationService).send(eq(employee), eq("LEAVE_LEVEL_APPROVED"), any(), contains("approved at level 1"), any());
        verify(notificationService).send(eq(named), eq("LEAVE_REQUEST_SUBMITTED"), any(), contains("now needs your approval"), any());
        verify(auditService).log(eq(manager), eq("LEAVE_APPROVAL_LEVEL_APPROVED"), eq(request.getId()), any(), any());
    }

    @Test
    void approvingTheLastLevel_completesTheChain() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, null), level(2, ApprovalRuleLevel.USER, named, null));
        service.route(request, user(employee), false);
        approveAs(manager, false);

        assertTrue(approveAs(named, false));
        assertEquals(LeaveRequestApproval.APPROVED, step(2).getStatus());
    }

    @Test
    void theSameApproverAtALaterLevel_isApprovedAutomatically() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, null), level(2, ApprovalRuleLevel.USER, manager, null));
        service.route(request, user(employee), false);

        assertTrue(approveAs(manager, false));
        assertEquals("Already approved at level 1", step(2).getNote());
    }

    @Test
    void anHrLevel_isApprovedAutomatically_whenHrAlreadyApprovedAnEarlierLevel() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, null), level(2, ApprovalRuleLevel.HR, null, null));
        service.route(request, user(employee), false);

        assertTrue(approveAs(hr, true));
        assertEquals(LeaveRequestApproval.APPROVED, step(2).getStatus());
    }

    @Test
    void theApproversDelegate_mayAct_andTheLevelRecordsWhoseApprovalItWas() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, null), level(2, ApprovalRuleLevel.HR, null, null));
        service.route(request, user(employee), false);
        when(delegationService.isDelegate(eq(manager), eq(delegate), any())).thenReturn(true);

        assertFalse(approveAs(delegate, false));
        assertEquals(delegate, step(1).getActedBy());
        assertEquals(manager, step(1).getOnBehalfOf());
    }

    @Test
    void someoneElse_cannotActAtTheLevel_andOnlyHrActsAtAnHrLevel() {
        ruleWith(level(1, ApprovalRuleLevel.HR, null, null));
        service.route(request, user(employee), false);

        assertThrows(AccessDeniedException.class, () -> service.requireDecider(user(manager), request, false));
        assertNotNull(service.requireDecider(user(hr), request, true));

        store.clear();
        ruleWith(level(1, ApprovalRuleLevel.USER, named, null));
        service.route(request, user(employee), true);
        AccessDeniedException e = assertThrows(AccessDeniedException.class, () -> service.requireDecider(user(stranger), request, false));
        assertTrue(e.getMessage().contains("level 1"));
    }

    @Test
    void rejecting_closesTheLevelsStillToCome() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, null), level(2, ApprovalRuleLevel.HR, null, null));
        service.route(request, user(employee), false);

        service.reject(request, user(manager), service.requireDecider(user(manager), request, false), "Busy month");

        assertEquals(LeaveRequestApproval.REJECTED, step(1).getStatus());
        assertEquals("Busy month", step(1).getNote());
        assertEquals(LeaveRequestApproval.CLOSED, step(2).getStatus());
    }

    // ── SLA escalation ──

    @Test
    void aLevelPastItsSla_movesToTheNextLevel() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, 48), level(2, ApprovalRuleLevel.USER, named, null));
        service.route(request, user(employee), false);
        Instant later = step(1).getDueAt().plusSeconds(60);

        assertTrue(service.escalate(step(1).getId(), later));

        assertEquals(LeaveRequestApproval.ESCALATED, step(1).getStatus());
        assertEquals("Not acted on within 48h", step(1).getNote());
        assertEquals(LeaveRequestApproval.PENDING, step(2).getStatus());
        verify(notificationService).send(eq(named), eq("LEAVE_APPROVAL_ESCALATED"), any(), contains("did not act on it within 48h"), any());
        verify(notificationService).send(eq(manager), eq("LEAVE_APPROVAL_ESCALATED"), any(), contains("has moved to"), any());
        verify(auditService).log(isNull(), eq("LEAVE_APPROVAL_ESCALATED"), eq(request.getId()), any(), any());
    }

    @Test
    void theLastLevelPastItsSla_escalatesToHr() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, 24));
        service.route(request, user(employee), false);

        service.escalate(step(1).getId(), step(1).getDueAt().plusSeconds(1));

        assertEquals(ApprovalRuleLevel.HR, step(2).getApproverType());
        assertEquals(LeaveRequestApproval.PENDING, step(2).getStatus());
        assertTrue(step(2).getNote().startsWith("Escalated to HR"));
    }

    @Test
    void escalation_neverApprovesTheLeaveByItself() {
        // Level 3 is the manager again: it would be approved automatically, so HR decides instead.
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, null), level(2, ApprovalRuleLevel.USER, named, 24),
                level(3, ApprovalRuleLevel.USER, manager, null));
        service.route(request, user(employee), false);
        approveAs(manager, false);

        service.escalate(step(2).getId(), step(2).getDueAt().plusSeconds(1));

        assertEquals(LeaveRequestApproval.APPROVED, step(3).getStatus());
        assertEquals(ApprovalRuleLevel.HR, step(4).getApproverType());
        assertEquals(LeaveRequestApproval.PENDING, step(4).getStatus());
    }

    @Test
    void anHrLevelPastItsSla_staysWithHr_andHrIsReminded() {
        ruleWith(level(1, ApprovalRuleLevel.HR, null, 24));
        service.route(request, user(employee), false);

        assertTrue(service.escalate(step(1).getId(), step(1).getDueAt().plusSeconds(1)));

        assertEquals(LeaveRequestApproval.PENDING, step(1).getStatus());
        assertNull(step(1).getDueAt());
        verify(notificationService).send(eq(hr), eq("LEAVE_APPROVAL_ESCALATED"), eq("Leave Approval Overdue"), any(), any());
    }

    @Test
    void aLevelNotYetDue_orAnAlreadyDecidedRequest_isLeftAlone() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, 24));
        service.route(request, user(employee), false);

        assertFalse(service.escalate(step(1).getId(), Instant.now()));
        request.setStatus("APPROVED");
        assertFalse(service.escalate(step(1).getId(), step(1).getDueAt().plusSeconds(1)));
        assertEquals(LeaveRequestApproval.PENDING, step(1).getStatus());
    }

    @Test
    void awaiting_listsTheUsersOwnLevels_andTheirDelegatorsLevels() {
        ruleWith(level(1, ApprovalRuleLevel.REPORTING_MANAGER, null, null));
        service.route(request, user(employee), false);
        when(delegationService.delegatorsFor(eq(delegate), any())).thenReturn(Set.of(manager));
        when(stepRepository.findByStatusAndApproverUserIdIn(eq(LeaveRequestApproval.PENDING), any()))
                .thenAnswer(i -> store.stream().filter(s -> LeaveRequestApproval.PENDING.equals(s.getStatus())
                        && ((Collection<?>) i.getArgument(1)).contains(s.getApproverUserId())).toList());

        Map<UUID, Optional<UUID>> forDelegate = service.awaiting(delegate, LocalDate.now());
        Map<UUID, Optional<UUID>> forManager = service.awaiting(manager, LocalDate.now());

        assertEquals(Optional.of(manager), forDelegate.get(request.getId()));
        assertEquals(Optional.empty(), forManager.get(request.getId()));
    }
}
