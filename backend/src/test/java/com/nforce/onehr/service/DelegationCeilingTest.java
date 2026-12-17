package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.roles.RoleDtos.Grant;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.exception.GovernanceBoundaryException;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Phase G2 of Account Owner governance (V346), through the REAL permission engine over {@link PermissionFixture}:
 * delegating a fenced permission is a separate right from exercising it (D6), accounts with governance standing
 * can only be managed by an Account Owner, and high-risk access changes need a confirmed reason (428).
 */
@ExtendWith(MockitoExtension.class)
class DelegationCeilingTest {

    private static final String REASON = "Finance team now runs payroll";
    private static final GovernanceFenceService.FenceRule PAYROLL_ALLOWED = new GovernanceFenceService.FenceRule("PAYROLL", "ALL");
    private static final GovernanceFenceService.FenceRule PAYROLL_DENIED = new GovernanceFenceService.FenceRule("PAYROLL", null);

    // RoleAdminService collaborators
    @Mock RoleRepository roleRepository;
    @Mock RoleVersionRepository roleVersionRepository;
    @Mock PermissionRepository permissionRepository;
    @Mock RolePermissionRepository rolePermissionRepository;
    @Mock UserRepository userRepository;
    @Mock EmployeeRepository employeeRepository;
    @Mock UserManagementService userManagementServiceMock;
    @Mock AuditService auditService;
    @Mock AuditSnapshotSerializer auditSnapshot;
    @Mock ForceLogoutBroadcaster forceLogoutBroadcaster;
    @Mock AuditLogRepository auditLogRepository;
    @Spy com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();
    @Spy PermissionCatalogue permissionCatalogue = PermissionCatalogue.loaded();
    // UserManagementService-only collaborators
    @Mock EmployeeManagerHistoryRepository historyRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock NotificationService notificationService;
    @Mock EmployeeShiftAssignmentResolver employeeShiftAssignmentResolver;
    @Mock AttendanceProperties attendanceProperties;
    @Mock org.springframework.context.ApplicationEventPublisher applicationEventPublisher;
    // Governance collaborators (the guard itself is real)
    @Mock GovernanceEventRecorder events;
    @Mock AccountOwnerRepository ownerRepository;
    @Mock AccountOwnerService accountOwnerService;

    @Mock com.nforce.onehr.service.revert.RevertJournal revertJournal;

    @Mock ProbationService probationService;

    @InjectMocks RoleAdminService roles;
    @InjectMocks UserManagementService users;

    private final PermissionFixture f = new PermissionFixture();
    private final Map<String, GovernanceFenceService.FenceRule> rules = new HashMap<>();
    private final Map<UUID, Map<String, String>> delegations = new HashMap<>();
    private final Set<UUID> owners = new HashSet<>();
    private final Set<UUID> standing = new HashSet<>();
    private EffectivePermissionService eps;

    private User sa;
    private User otherSa;
    private User employee;
    private final Role custom = Role.builder().id(20).code("CUSTOM_REPORTS").displayName("Reports").build();

    @BeforeEach
    void setUp() {
        f.bind(rolePermissionRepository);
        GovernanceFenceService fences = new GovernanceFenceService(null, null, null, null, null) {
            @Override public Map<String, FenceRule> rules() { return rules; }
            @Override public Map<String, String> exemptionScopes(UUID userId) { return Map.of(); }
            @Override public Map<String, String> delegationScopes(UUID userId) { return delegations.getOrDefault(userId, Map.of()); }
            @Override public boolean isOwner(UUID userId) { return owners.contains(userId); }
            @Override public Set<UUID> activeOwnerIds() { return owners; }
            @Override public boolean holdsGovernanceStanding(UUID userId) { return owners.contains(userId) || standing.contains(userId); }
            @Override public Set<UUID> activeSuperAdminIds() { return Set.of(); }
            @Override public void invalidate() { }
        };
        eps = new EffectivePermissionService(rolePermissionRepository, fences);
        GovernanceGuard guard = new GovernanceGuard(fences, new HighRiskChangePolicy(permissionCatalogue, fences), events,
                ownerRepository, accountOwnerService, notificationService, auditService, auditSnapshot);
        for (Object service : List.of(roles, users)) {
            ReflectionTestUtils.setField(service, "effectivePermissionService", eps);
            ReflectionTestUtils.setField(service, "governanceGuard", guard);
        }
        ReflectionTestUtils.setField(roles, "userManagementService", userManagementServiceMock);
        rules.put("payroll:VIEW", PAYROLL_ALLOWED);
        rules.put("payroll:CONFIGURE", PAYROLL_ALLOWED);

        lenient().when(permissionRepository.findAllWithModule()).thenReturn(new ArrayList<>(f.permissions.values()));
        for (Role r : List.of(f.employee, f.manager, f.hrAdmin, f.superAdmin, f.userAdmin, f.payrollTeam, custom)) {
            lenient().when(roleRepository.findById(r.getId())).thenReturn(Optional.of(r));
            lenient().when(roleRepository.findByCode(r.getCode())).thenReturn(Optional.of(r));
        }
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
        lenient().when(accountOwnerService.nameOf(any())).thenReturn("Someone");
        // The role_permissions "table" follows writes, so a change re-read in the same transaction is seen (as with JPA).
        lenient().when(rolePermissionRepository.saveAll(any())).thenAnswer(inv -> {
            for (RolePermission rp : inv.<Iterable<RolePermission>>getArgument(0)) if (!f.rows.contains(rp)) f.rows.add(rp);
            return inv.getArgument(0);
        });
        lenient().doAnswer(inv -> {
            for (RolePermission rp : inv.<Iterable<RolePermission>>getArgument(0)) f.rows.remove(rp);
            return null;
        }).when(rolePermissionRepository).deleteAll(any());
        sa = user("sa@test.com", f.superAdmin, f.employee);
        otherSa = user("sa2@test.com", f.superAdmin, f.employee);
        employee = user("emp@test.com", f.employee);
    }

    private User user(String email, Role... rs) {
        User u = User.builder().id(UUID.randomUUID()).email(email).active(true).roles(new HashSet<>(Set.of(rs))).build();
        lenient().when(userRepository.findByEmail(email)).thenReturn(Optional.of(u));
        lenient().when(userRepository.findById(u.getId())).thenReturn(Optional.of(u));
        Employee e = Employee.builder().userId(u.getId()).user(u).fullName(email).joiningDate(LocalDate.now()).build();
        lenient().when(employeeRepository.findById(u.getId())).thenReturn(Optional.of(e));
        return u;
    }

    private void delegate(User u, String moduleAction, String scope) {
        delegations.computeIfAbsent(u.getId(), k -> new HashMap<>()).put(moduleAction, scope);
    }

    private void rollBackCustomRole() {
        f.rows.removeIf(rp -> rp.getRole() == custom);
    }

    private void assertBoundaryRecorded() {
        verify(events).rejected(argThat(c -> GovernanceGuard.BOUNDARY_REJECTED.equals(c.eventType())));
    }

    // ─── Roles & Permissions: delegation, not possession ──────────────────────

    @Test
    void superAdminHoldingPayroll_butWithoutDelegation_cannotPutItOnARole() {
        assertTrue(eps.hasAuthority(sa, "payroll:VIEW:ALL"), "the fence allows Super Admins to exercise payroll");

        GovernanceBoundaryException e = assertThrows(GovernanceBoundaryException.class, () -> roles.setPermissions(
                custom.getId(), List.of(new Grant("payroll", "VIEW", "ALL")), 0, REASON, true, "sa@test.com"));

        assertEquals(List.of("payroll:VIEW:ALL"), e.getAuthorities());
        verify(rolePermissionRepository, never()).saveAll(any());
        assertBoundaryRecorded();
    }

    @Test
    void delegationHolder_canAssignAFencedPermission_yetCannotExerciseIt() {
        rules.put("payroll:VIEW", PAYROLL_DENIED);
        delegate(sa, "payroll:VIEW", "ALL");

        roles.setPermissions(custom.getId(), List.of(new Grant("payroll", "VIEW", "ALL")), 0, REASON, true, "sa@test.com");

        verify(rolePermissionRepository).saveAll(argThat(rows -> rows.iterator().next().getPermission().getAction().equals("VIEW")));
        assertFalse(eps.hasAuthority(sa, "payroll:VIEW:ALL"), "delegation is the right to assign, never to exercise");
    }

    @Test
    void removingAFencedPermission_alsoNeedsDelegation() {
        f.grant(custom, "payroll", "VIEW", "ALL");
        assertThrows(GovernanceBoundaryException.class,
                () -> roles.setPermissions(custom.getId(), List.of(), 0, REASON, true, "sa@test.com"));
    }

    @Test
    void theDelegatedScopeIsTheCeiling() {
        delegate(sa, "payroll:VIEW", "TEAM");
        assertThrows(GovernanceBoundaryException.class, () -> roles.setPermissions(
                custom.getId(), List.of(new Grant("payroll", "VIEW", "ALL")), 0, REASON, true, "sa@test.com"));
    }

    @Test
    void aNonSuperAdminPayrollHolder_withRolesConfigure_cannotRedelegatePayroll() {
        user("payroll-admin@test.com", f.userAdmin, f.payrollTeam);
        assertThrows(GovernanceBoundaryException.class, () -> roles.setPermissions(
                custom.getId(), List.of(new Grant("payroll", "VIEW", "ALL")), 0, REASON, true, "payroll-admin@test.com"));
    }

    @Test
    void aFencedPermission_cannotBeChangedOnARoleYouHold_evenWithDelegation() {
        user("holder@test.com", f.superAdmin, f.payrollTeam);
        delegations.put(userRepository.findByEmail("holder@test.com").orElseThrow().getId(), Map.of("payroll:VIEW", "ALL"));

        GovernanceBoundaryException e = assertThrows(GovernanceBoundaryException.class,
                () -> roles.setPermissions(f.payrollTeam.getId(), List.of(), 0, REASON, true, "holder@test.com"));
        assertTrue(e.getMessage().contains("You hold this role yourself"));
        verify(rolePermissionRepository, never()).deleteAll(any());
    }

    @Test
    void anAccountOwner_putsAFencedPermissionOnARole_withoutADelegation_evenWhenSuperAdminsAreDenied() {
        rules.put("payroll:VIEW", PAYROLL_DENIED);
        owners.add(sa.getId());

        roles.setPermissions(custom.getId(), List.of(new Grant("payroll", "VIEW", "ALL")), 0, REASON, true, "sa@test.com");

        verify(rolePermissionRepository).saveAll(argThat(rows -> rows.iterator().next().getPermission().getAction().equals("VIEW")));
        assertTrue(eps.hasAuthority(sa, "payroll:VIEW:ALL"), "no fence restricts an Account Owner");
        verify(events, never()).rejected(any());
    }

    @Test
    void anAccountOwner_canChangeAFencedPermissionOnARoleTheyHold() {
        User holder = user("owner-holder@test.com", f.superAdmin, f.payrollTeam);
        owners.add(holder.getId());

        roles.setPermissions(f.payrollTeam.getId(), List.of(), 0, REASON, true, "owner-holder@test.com");

        verify(rolePermissionRepository).deleteAll(any());
    }

    @Test
    void unfencedPermissions_keepTheOrdinaryCeiling() {
        user("ua2@test.com", f.userAdmin);
        assertThrows(IllegalArgumentException.class, () -> roles.setPermissions(
                custom.getId(), List.of(new Grant("employees", "EDIT", "ALL")), 0, "ua2@test.com"));
        verifyNoInteractions(events);
    }

    // ─── High-risk confirmation ────────────────────────────────────────────────

    @Test
    void aFencedPermissionChange_needsConfirmationAndAReason_thenOwnersAreTold() {
        delegate(sa, "payroll:VIEW", "ALL");
        UUID ownerId = UUID.randomUUID();
        when(ownerRepository.findActive()).thenReturn(List.of(AccountOwner.builder().userId(ownerId).slot((short) 1).build()));
        List<Grant> grants = List.of(new Grant("payroll", "VIEW", "ALL"));

        HighRiskConfirmationRequiredException e = assertThrows(HighRiskConfirmationRequiredException.class,
                () -> roles.setPermissions(custom.getId(), grants, 0, REASON, null, "sa@test.com"));
        assertEquals("FENCED", e.getItems().get(0).kind());
        rollBackCustomRole(); // a refusal rolls the transaction back; the in-memory table has no transaction
        assertThrows(IllegalArgumentException.class,
                () -> roles.setPermissions(custom.getId(), grants, 0, "too short", true, "sa@test.com"));
        rollBackCustomRole();
        verify(auditService, never()).log(any(), eq("ROLE_PERMISSIONS_UPDATED"), any(), any(), any());

        roles.setPermissions(custom.getId(), grants, 0, REASON, true, "sa@test.com");
        verify(auditService).log(any(), eq("ROLE_PERMISSIONS_UPDATED"), any(), any(), any());
        verify(notificationService).send(eq(ownerId), eq("GOVERNANCE"), anyString(), contains(REASON), anyString());
    }

    @Test
    void anOrdinaryChange_needsNoConfirmation() {
        roles.setPermissions(custom.getId(), List.of(new Grant("employees", "VIEW", "TEAM")), 0, "sa@test.com");
        verify(rolePermissionRepository).saveAll(any());
    }

    // ─── User role assignment ──────────────────────────────────────────────────

    @Test
    void assigningARoleWithFencedPermissions_needsDelegation() {
        assertThrows(GovernanceBoundaryException.class,
                () -> users.setUserRoles(employee.getId(), List.of(f.payrollTeam.getId()), REASON, true, "sa@test.com"));
        assertFalse(employee.getRoles().contains(f.payrollTeam));
        assertBoundaryRecorded();

        delegate(sa, "payroll:VIEW", "ALL");
        users.setUserRoles(employee.getId(), List.of(f.payrollTeam.getId()), REASON, true, "sa@test.com");
        assertTrue(employee.getRoles().contains(f.payrollTeam));
    }

    @Test
    void makingSomeoneSuperAdmin_needsNoFencedDelegation_butIsHighRisk() {
        HighRiskConfirmationRequiredException e = assertThrows(HighRiskConfirmationRequiredException.class,
                () -> users.setUserRoles(employee.getId(), List.of(f.superAdmin.getId()), "sa@test.com"));
        assertEquals("SUPER_ADMIN", e.getItems().get(0).key());
        // Each permission is listed once, at its widest scope — not once per cascaded scope.
        List<String> permissions = e.getItems().stream().skip(1).map(i -> i.key().substring(0, i.key().lastIndexOf(':'))).toList();
        assertEquals(new HashSet<>(permissions).size(), permissions.size(), permissions.toString());
        assertTrue(e.getItems().stream().anyMatch(i -> i.key().equals("user_roles:EDIT:ALL")));
        assertFalse(employee.getRoles().contains(f.superAdmin));

        users.setUserRoles(employee.getId(), List.of(f.superAdmin.getId()), REASON, true, "sa@test.com");
        assertTrue(employee.getRoles().contains(f.superAdmin));
        verify(auditService).log(any(), eq("ROLE_SUPER_ADMIN_CHANGED"), eq(employee.getId()), any(), any());
    }

    // ─── Accounts with governance standing ─────────────────────────────────────

    @Test
    void aSuperAdmin_cannotTakeOverAnAccountOwnersAccount() {
        owners.add(otherSa.getId());

        assertThrows(GovernanceBoundaryException.class, () -> users.resetPassword(otherSa.getId(), "sa@test.com"));
        assertThrows(GovernanceBoundaryException.class, () -> users.setActiveStatus(otherSa.getId(), false, "sa@test.com"));
        assertThrows(GovernanceBoundaryException.class, () -> users.softDeleteUser(otherSa.getId(), "sa@test.com"));
        assertThrows(GovernanceBoundaryException.class,
                () -> users.setUserRoles(otherSa.getId(), List.of(f.manager.getId()), REASON, true, "sa@test.com"));
        verify(passwordEncoder, never()).encode(any());
        verify(userRepository, never()).save(any());
        verify(events, times(4)).rejected(any());
    }

    @Test
    void anExemptionOrDelegationHolder_isProtectedTheSameWay() {
        standing.add(otherSa.getId());
        assertThrows(GovernanceBoundaryException.class, () -> users.resetPassword(otherSa.getId(), "sa@test.com"));
    }

    @Test
    void anAccountOwner_canManageAProtectedAccount() {
        owners.add(sa.getId());
        standing.add(otherSa.getId());
        users.setUserRoles(otherSa.getId(), List.of(f.superAdmin.getId(), f.manager.getId()), REASON, true, "sa@test.com");
        assertTrue(otherSa.getRoles().contains(f.manager));
    }

    @Test
    void theOnlyUsableAccountOwner_cannotBeDeactivatedOrDeleted() {
        owners.add(sa.getId());
        owners.add(otherSa.getId());
        // sa's own owner seat is unusable (e.g. their account is inactive), so otherSa is the only usable owner.
        when(ownerRepository.findActiveWithActiveUser()).thenReturn(List.of(AccountOwner.builder().userId(otherSa.getId()).slot((short) 2).build()));
        lenient().when(userRepository.findActiveSuperAdmins()).thenReturn(List.of(sa, otherSa));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> users.setActiveStatus(otherSa.getId(), false, "sa@test.com"));
        assertTrue(e.getMessage().contains("only Account Owner"));
        assertThrows(IllegalStateException.class, () -> users.softDeleteUser(otherSa.getId(), "sa@test.com"));
        assertTrue(otherSa.isActive());
    }
}
