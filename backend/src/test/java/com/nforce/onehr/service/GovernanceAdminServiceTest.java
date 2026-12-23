package com.nforce.onehr.service;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.ForceLogoutBroadcaster;
import com.nforce.onehr.security.GovernanceFenceService;
import com.nforce.onehr.security.PermissionCatalogue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The owner's fence / exemption / delegation commands (V346): validation, history and nothing written on refusal. */
@ExtendWith(MockitoExtension.class)
class GovernanceAdminServiceTest {

    private static final String REASON = "Payroll moves to the finance team";

    @Mock GovernanceFenceRepository fenceRepository;
    @Mock GovernanceFenceRuleRepository ruleRepository;
    @Mock GovernanceExemptionRepository exemptionRepository;
    @Mock GovernanceDelegationRepository delegationRepository;
    @Mock GovernanceEventRepository eventRepository;
    @Mock PermissionRepository permissionRepository;
    @Mock PermissionCatalogue permissionCatalogue;
    @Mock UserRepository userRepository;
    @Mock EmployeeRepository employeeRepository;
    @Mock AccountOwnerService accountOwnerService;
    @Mock GovernanceEventRecorder events;
    @Mock NotificationService notificationService;
    @Mock GovernanceFenceService fences;
    @Mock ForceLogoutBroadcaster broadcaster;

    GovernanceAdminService service;

    final User owner = User.builder().id(UUID.randomUUID()).email("owner@x.com").active(true).roles(new HashSet<>()).build();
    final Permission payrollView = permission("payroll", "VIEW");
    final Permission policiesEdit = permission("policies", "EDIT");
    final GovernanceFence payroll = GovernanceFence.builder().id(1).code("PAYROLL").name("Payroll").version(3)
            .updatedAt(Instant.now()).rules(new ArrayList<>()).build();
    final GovernanceFence policy = GovernanceFence.builder().id(2).code("POLICY_CONFIG").name("Policy configuration").version(0)
            .updatedAt(Instant.now()).rules(new ArrayList<>()).build();

    private static Permission permission(String module, String action) {
        return Permission.builder().id((module + action).hashCode()).action(action)
                .module(PermissionModule.builder().code(module).displayName(module).build()).build();
    }

    @BeforeEach
    void setUp() {
        service = new GovernanceAdminService(fenceRepository, ruleRepository, exemptionRepository, delegationRepository,
                eventRepository, permissionRepository, permissionCatalogue, userRepository, employeeRepository,
                accountOwnerService, events, notificationService, fences, broadcaster);
        lenient().when(accountOwnerService.requireOwner("owner@x.com")).thenReturn(owner);
        lenient().when(accountOwnerService.nameOf(any())).thenReturn("Someone");
        lenient().when(fenceRepository.findByCode("PAYROLL")).thenReturn(Optional.of(payroll));
        lenient().when(permissionRepository.findAllWithModule()).thenReturn(List.of(payrollView, policiesEdit));
        lenient().when(fenceRepository.findAllWithRules()).thenReturn(List.of(payroll, policy));
        payroll.getRules().add(GovernanceFenceRule.builder().id(10).fence(payroll).permission(payrollView).saMaxScope("ALL").build());
        policy.getRules().add(GovernanceFenceRule.builder().id(20).fence(policy).permission(policiesEdit).saMaxScope("ALL").build());
        lenient().when(ruleRepository.findAllWithPermission()).thenReturn(List.of(payroll.getRules().get(0), policy.getRules().get(0)));
    }

    @Test
    void updateFence_denyingSuperAdmins_isRecordedWithBeforeAndAfter_andNotifiesSuperAdmins() {
        UUID sa = UUID.randomUUID();
        when(fences.activeSuperAdminIds()).thenReturn(Set.of(sa));

        service.updateFence("PAYROLL", List.of(new GovernanceAdminService.RuleInput("payroll", "VIEW", null)), 3, REASON, true, "owner@x.com");

        assertNull(payroll.getRules().get(0).getSaMaxScope());
        verify(fenceRepository).saveAndFlush(payroll);
        verify(events).applied(argThat(c -> c.eventType().equals("GOVERNANCE_FENCE_CHANGED")
                && "ALL".equals(c.before().get("payroll:VIEW")) && "NOT_ALLOWED".equals(c.after().get("payroll:VIEW"))
                && REASON.equals(c.reason())));
        verify(notificationService).send(eq(sa), eq("GOVERNANCE"), anyString(), anyString(), anyString());
        verify(fences, atLeastOnce()).invalidate();
    }

    @Test
    void updateFence_withAStaleVersion_isAConflict_andChangesNothing() {
        assertThrows(IllegalStateException.class, () -> service.updateFence("PAYROLL",
                List.of(new GovernanceAdminService.RuleInput("payroll", "VIEW", null)), 2, REASON, true, "owner@x.com"));
        assertEquals("ALL", payroll.getRules().get(0).getSaMaxScope());
        verifyNoInteractions(events);
    }

    @Test
    void updateFence_cannotTakeAPermissionAnotherFenceGoverns() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.updateFence("PAYROLL",
                List.of(new GovernanceAdminService.RuleInput("policies", "EDIT", null)), 3, REASON, true, "owner@x.com"));
        assertTrue(e.getMessage().contains("Policy configuration"));
    }

    @Test
    void updateFence_withoutConfirmation_returnsTheConfirmationRequirement() {
        assertThrows(HighRiskConfirmationRequiredException.class, () -> service.updateFence("PAYROLL",
                List.of(), 3, REASON, null, "owner@x.com"));
        verify(fenceRepository, never()).saveAndFlush(any());
    }

    @Test
    void exemption_isForSuperAdminsOnly_andOnlyForFencedPermissions() {
        User hr = User.builder().id(UUID.randomUUID()).email("hr@x.com").active(true)
                .roles(new HashSet<>(Set.of(Role.builder().code("HR_ADMIN").build()))).build();
        when(userRepository.findById(hr.getId())).thenReturn(Optional.of(hr));
        when(permissionRepository.findByModule_CodeAndAction("payroll", "VIEW")).thenReturn(Optional.of(payrollView));
        when(fences.isFenced("payroll:VIEW")).thenReturn(true);

        assertThrows(IllegalArgumentException.class,
                () -> service.grantExemption(hr.getId(), "payroll", "VIEW", "ALL", REASON, true, "owner@x.com"));

        when(permissionRepository.findByModule_CodeAndAction("employees", "VIEW")).thenReturn(Optional.of(permission("employees", "VIEW")));
        assertThrows(IllegalArgumentException.class,
                () -> service.grantExemption(hr.getId(), "employees", "VIEW", "ALL", REASON, true, "owner@x.com"));
        verify(exemptionRepository, never()).save(any());
    }

    @Test
    void delegation_isRecorded_andTellsTheHolderItDoesNotLetThemUseIt() {
        User sa = User.builder().id(UUID.randomUUID()).email("sa@x.com").active(true)
                .roles(new HashSet<>(Set.of(Role.builder().code("SUPER_ADMIN").build()))).build();
        when(userRepository.findById(sa.getId())).thenReturn(Optional.of(sa));
        when(permissionRepository.findByModule_CodeAndAction("payroll", "VIEW")).thenReturn(Optional.of(payrollView));
        when(fences.isFenced("payroll:VIEW")).thenReturn(true);
        when(delegationRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.grantDelegation(sa.getId(), "payroll", "VIEW", "ALL", REASON, true, "owner@x.com");

        verify(delegationRepository).save(argThat(d -> d.getUserId().equals(sa.getId()) && "ALL".equals(d.getMaxScope())
                && d.getGrantedBy().equals(owner.getId())));
        verify(events).applied(argThat(c -> c.eventType().equals("GOVERNANCE_DELEGATION_GRANTED")
                && "payroll:VIEW:ALL".equals(c.permission())));
        verify(notificationService).send(eq(sa.getId()), eq("GOVERNANCE"), anyString(),
                argThat(m -> m.contains("does not let you use it")), anyString());
    }

    @Test
    void delegation_ofAnUnfencedPermission_isRefused() {
        when(userRepository.findById(owner.getId())).thenReturn(Optional.of(owner));
        when(permissionRepository.findByModule_CodeAndAction("employees", "VIEW")).thenReturn(Optional.of(permission("employees", "VIEW")));
        assertThrows(IllegalArgumentException.class,
                () -> service.grantDelegation(owner.getId(), "employees", "VIEW", "ALL", REASON, true, "owner@x.com"));
    }

    // ─── Owner-defined fences (V366) ────────────────────────────────────────────

    private static final GovernanceAdminService.FenceDetails EXITS =
            new GovernanceAdminService.FenceDetails("Exit governance", "Who decides exits", List.of("mod.exit"), List.of("APPROVE"));

    private GovernanceFence[] capturingSaves() {
        GovernanceFence[] created = new GovernanceFence[1];
        lenient().when(fenceRepository.saveAndFlush(any())).thenAnswer(i -> { created[0] = i.getArgument(0); return created[0]; });
        lenient().when(fenceRepository.findAllWithRules()).thenAnswer(i ->
                created[0] == null || created[0] == payroll ? List.of(payroll, policy) : List.of(payroll, policy, created[0]));
        lenient().when(fenceRepository.findAll()).thenReturn(List.of(payroll, policy));
        lenient().when(permissionCatalogue.node(anyString())).thenAnswer(i -> Optional.of(new PermissionCatalogue.Node(
                i.getArgument(0), i.getArgument(0), "", "MODULE", false, Map.of(), List.of())));
        lenient().when(permissionCatalogue.ancestry("exit_management")).thenReturn(List.of("mod.exit", "exit_management"));
        lenient().when(permissionCatalogue.ancestry("payroll")).thenReturn(List.of("mod.payroll", "payroll"));
        lenient().when(permissionCatalogue.ancestry("kudos")).thenReturn(List.of("mod.talent", "kudos"));
        return created;
    }

    private GovernanceExemption exemption(UUID user, Permission p) {
        GovernanceExemption g = new GovernanceExemption();
        g.setId(UUID.randomUUID()); g.setUserId(user); g.setPermission(p); g.setMaxScope("ALL"); g.setReason(REASON);
        g.setGrantedBy(owner.getId()); g.setGrantedAt(Instant.now());
        return g;
    }

    private GovernanceDelegation delegation(UUID user, Permission p) {
        GovernanceDelegation g = new GovernanceDelegation();
        g.setId(UUID.randomUUID()); g.setUserId(user); g.setPermission(p); g.setMaxScope("ALL"); g.setReason(REASON);
        g.setGrantedBy(owner.getId()); g.setGrantedAt(Instant.now());
        return g;
    }

    @Test
    void createFence_derivesItsCodeFromTheName_holdsItsCoverage_andIsRecorded() {
        GovernanceFence[] created = capturingSaves();
        Permission exitApprove = permission("exit_management", "APPROVE");
        when(permissionRepository.findAllWithModule()).thenReturn(List.of(payrollView, policiesEdit, exitApprove));

        GovernanceAdminService.FenceView view = service.createFence(EXITS,
                List.of(new GovernanceAdminService.RuleInput("exit_management", "APPROVE", null)), REASON, true, "owner@x.com");

        assertEquals("EXIT_GOVERNANCE", created[0].getCode());
        assertEquals(Set.of("mod.exit"), created[0].getAreas());
        assertEquals(Set.of("APPROVE"), created[0].getActions());
        assertEquals("EXIT_GOVERNANCE", view.code());
        assertEquals(1, view.rules().size());
        assertTrue(view.rules().get(0).withinCoverage());
        verify(events).applied(argThat(c -> c.eventType().equals("GOVERNANCE_FENCE_CREATED")
                && "EXIT_GOVERNANCE".equals(c.fenceCode()) && "Exit governance".equals(c.after().get("name"))));
    }

    @Test
    void createFence_aTakenCode_getsASuffix() {
        GovernanceFence[] created = capturingSaves();
        GovernanceFence other = GovernanceFence.builder().id(3).code("EXIT_GOVERNANCE").name("Exits (old)").build();
        when(fenceRepository.findAll()).thenReturn(List.of(payroll, policy, other));

        service.createFence(EXITS, null, REASON, true, "owner@x.com");
        assertEquals("EXIT_GOVERNANCE_2", created[0].getCode());
    }

    @Test
    void createFence_neverReusesTheCodeOfADeletedFence_soHistoryKeepsThemApart() {
        GovernanceFence[] created = capturingSaves();
        when(eventRepository.existsByFenceCode("EXIT_GOVERNANCE")).thenReturn(true);

        service.createFence(EXITS, null, REASON, true, "owner@x.com");
        assertEquals("EXIT_GOVERNANCE_2", created[0].getCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void history_namesADeletedFenceByItsLastName() {
        when(fenceRepository.findAll()).thenReturn(List.of(payroll, policy));
        GovernanceEvent deleted = GovernanceEvent.builder().id(UUID.randomUUID()).eventType("GOVERNANCE_FENCE_DELETED")
                .outcome(GovernanceEvent.APPLIED).actorId(owner.getId()).fenceCode("EXIT_GOVERNANCE")
                .beforeState("{\"name\":\"Exit governance\",\"areas\":[\"mod.exit\"]}").createdAt(Instant.now()).build();
        GovernanceEvent payrollChange = GovernanceEvent.builder().id(UUID.randomUUID()).eventType("GOVERNANCE_FENCE_CHANGED")
                .outcome(GovernanceEvent.APPLIED).actorId(owner.getId()).fenceCode("PAYROLL").createdAt(Instant.now()).build();
        GovernanceEvent gone = GovernanceEvent.builder().id(UUID.randomUUID()).eventType("GOVERNANCE_FENCE_CHANGED")
                .outcome(GovernanceEvent.APPLIED).actorId(owner.getId()).fenceCode("OLD_CODE").createdAt(Instant.now()).build();
        when(eventRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(deleted, payrollChange, gone)));
        when(eventRepository.findByEventTypeAndFenceCodeInOrderByCreatedAtAsc(eq("GOVERNANCE_FENCE_DELETED"), eq(Set.of("EXIT_GOVERNANCE", "OLD_CODE"))))
                .thenReturn(List.of(deleted));

        List<GovernanceAdminService.EventView> rows =
                service.events(null, null, null, null, null, null, 0, 50, "owner@x.com").getContent();

        assertEquals("Exit governance", rows.get(0).fenceName());
        assertEquals("Payroll", rows.get(1).fenceName());
        assertEquals("OLD_CODE", rows.get(2).fenceName(), "no deletion record: the code is shown");
    }

    @Test
    void createFence_isRefused_forADuplicateName_everythingCoverage_orAPermissionOutsideItsAreas() {
        capturingSaves();
        when(permissionRepository.findAllWithModule()).thenReturn(List.of(payrollView, policiesEdit, permission("kudos", "CREATE")));

        assertThrows(IllegalArgumentException.class, () -> service.createFence(
                new GovernanceAdminService.FenceDetails("payroll", null, List.of("mod.payroll"), List.of()), null, REASON, true, "owner@x.com"));
        assertThrows(IllegalArgumentException.class, () -> service.createFence(
                new GovernanceAdminService.FenceDetails("Everything", null, List.of(), List.of()), null, REASON, true, "owner@x.com"));
        IllegalArgumentException outside = assertThrows(IllegalArgumentException.class, () -> service.createFence(EXITS,
                List.of(new GovernanceAdminService.RuleInput("kudos", "CREATE", null)), REASON, true, "owner@x.com"));
        assertTrue(outside.getMessage().contains("Outside this fence"));
        verify(fenceRepository, never()).saveAndFlush(any());
        verifyNoInteractions(events);
    }

    @Test
    void createFence_refusesSelfServicePermissions() {
        capturingSaves();
        Permission auditView = permission("audit", "VIEW");
        when(permissionRepository.findAllWithModule()).thenReturn(List.of(payrollView, auditView));
        when(permissionCatalogue.range("audit", "VIEW")).thenReturn(Optional.of(new PermissionCatalogue.ScopeRange("OWN", "OWN")));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.createFence(
                new GovernanceAdminService.FenceDetails("Audit", null, List.of("mod.reports_audit"), List.of()),
                List.of(new GovernanceAdminService.RuleInput("audit", "VIEW", null)), REASON, true, "owner@x.com"));
        assertTrue(e.getMessage().contains("own records"));
    }

    @Test
    void updateFence_canRenameAndNarrowItsAreas_andHistoryShowsWhatChanged() {
        capturingSaves();
        payroll.getAreas().addAll(Set.of("mod.payroll", "mod.finance"));

        service.updateFence("PAYROLL", new GovernanceAdminService.FenceDetails("Payroll & pay data", null, List.of("mod.payroll"), null),
                null, 3, REASON, true, "owner@x.com");

        assertEquals("Payroll & pay data", payroll.getName());
        assertEquals(Set.of("mod.payroll"), payroll.getAreas());
        assertEquals(1, payroll.getRules().size(), "rules are kept when none are sent");
        verify(events).applied(argThat(c -> c.eventType().equals("GOVERNANCE_FENCE_CHANGED")
                && "Payroll".equals(c.before().get("name")) && "Payroll & pay data".equals(c.after().get("name"))
                && c.before().containsKey("areas")));
        // Renaming only: Super Admins are not told their access changed.
        verify(notificationService, never()).send(any(), eq("GOVERNANCE"), startsWith("Your access"), anyString(), anyString());
    }

    @Test
    void updateFence_narrowingAreasPastAnExistingRule_isRefused() {
        capturingSaves();
        payroll.getAreas().addAll(Set.of("mod.payroll"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.updateFence("PAYROLL",
                new GovernanceAdminService.FenceDetails(null, null, List.of("mod.exit"), null), null, 3, REASON, true, "owner@x.com"));
        assertTrue(e.getMessage().contains("Outside this fence"));
        assertEquals(Set.of("mod.payroll"), payroll.getAreas());
    }

    @Test
    void updateFence_takingAPermissionOut_revokesItsExemptionsAndDelegations() {
        capturingSaves();
        UUID sa = UUID.randomUUID(), hr = UUID.randomUUID();
        GovernanceExemption ex = exemption(sa, payrollView);
        GovernanceDelegation del = delegation(hr, payrollView);
        when(exemptionRepository.findAllActive()).thenReturn(List.of(ex));
        when(delegationRepository.findAllActive()).thenReturn(List.of(del));

        service.updateFence("PAYROLL", List.of(), 3, REASON, true, "owner@x.com");

        assertTrue(payroll.getRules().isEmpty());
        assertNotNull(ex.getRevokedAt());
        assertNotNull(del.getRevokedAt());
        assertTrue(ex.getRevokeReason().startsWith("Payroll fence"));
        verify(events).applied(argThat(c -> c.eventType().equals("GOVERNANCE_EXEMPTION_REVOKED") && sa.equals(c.targetUserId())));
        verify(events).applied(argThat(c -> c.eventType().equals("GOVERNANCE_DELEGATION_REVOKED") && hr.equals(c.targetUserId())));
        verify(notificationService).send(eq(sa), eq("GOVERNANCE"), startsWith("Exemption ended"), anyString(), anyString());
    }

    @Test
    void deleteFence_unfencesEverything_revokesGrants_andKeepsItsDefinitionInHistory() {
        capturingSaves();
        UUID sa = UUID.randomUUID(), ownerSa = UUID.randomUUID();
        GovernanceExemption ex = exemption(sa, payrollView);
        when(exemptionRepository.findAllActive()).thenReturn(List.of(ex));
        when(fences.activeSuperAdminIds()).thenReturn(Set.of(sa, ownerSa));
        when(fences.activeOwnerIds()).thenReturn(Set.of(ownerSa));

        service.deleteFence("PAYROLL", 3, REASON, true, "owner@x.com");

        verify(fenceRepository).delete(payroll);
        assertNotNull(ex.getRevokedAt());
        verify(events).applied(argThat(c -> c.eventType().equals("GOVERNANCE_FENCE_DELETED")
                && "Payroll".equals(c.before().get("name")) && c.before().get("rules") instanceof Map<?, ?> m && m.containsKey("payroll:VIEW")));
        verify(notificationService).send(eq(sa), eq("GOVERNANCE"), startsWith("Your access"), anyString(), anyString());
        // The owner who holds Super Admin isn't restricted, so isn't told their access changed.
        verify(notificationService, never()).send(eq(ownerSa), any(), startsWith("Your access"), anyString(), anyString());
    }

    @Test
    void deleteFence_withAStaleVersion_changesNothing() {
        assertThrows(IllegalStateException.class, () -> service.deleteFence("PAYROLL", 1, REASON, true, "owner@x.com"));
        verify(fenceRepository, never()).delete(any());
        verifyNoInteractions(events);
    }

    @Test
    void exemptionsAndDelegations_areRefusedForAccountOwners() {
        User ownerSa = User.builder().id(UUID.randomUUID()).email("osa@x.com").active(true)
                .roles(new HashSet<>(Set.of(Role.builder().code("SUPER_ADMIN").build()))).build();
        when(userRepository.findById(ownerSa.getId())).thenReturn(Optional.of(ownerSa));
        when(permissionRepository.findByModule_CodeAndAction("payroll", "VIEW")).thenReturn(Optional.of(payrollView));
        when(fences.isFenced("payroll:VIEW")).thenReturn(true);
        when(fences.isOwner(ownerSa.getId())).thenReturn(true);

        assertThrows(IllegalArgumentException.class,
                () -> service.grantExemption(ownerSa.getId(), "payroll", "VIEW", "ALL", REASON, true, "owner@x.com"));
        assertThrows(IllegalArgumentException.class,
                () -> service.grantDelegation(ownerSa.getId(), "payroll", "VIEW", "ALL", REASON, true, "owner@x.com"));
        verify(exemptionRepository, never()).save(any());
        verify(delegationRepository, never()).save(any());
    }

    @Test
    void anExemptionNoWiderThanTheFenceDefault_isRefused() {
        User sa = User.builder().id(UUID.randomUUID()).email("sa@x.com").active(true)
                .roles(new HashSet<>(Set.of(Role.builder().code("SUPER_ADMIN").build()))).build();
        when(userRepository.findById(sa.getId())).thenReturn(Optional.of(sa));
        when(permissionRepository.findByModule_CodeAndAction("payroll", "VIEW")).thenReturn(Optional.of(payrollView));
        when(fences.isFenced("payroll:VIEW")).thenReturn(true);
        when(fences.rules()).thenReturn(Map.of("payroll:VIEW", new GovernanceFenceService.FenceRule("PAYROLL", "ALL")));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.grantExemption(sa.getId(), "payroll", "VIEW", "ALL", REASON, true, "owner@x.com"));
        assertTrue(e.getMessage().contains("wider"));
    }
}
