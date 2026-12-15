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
}
