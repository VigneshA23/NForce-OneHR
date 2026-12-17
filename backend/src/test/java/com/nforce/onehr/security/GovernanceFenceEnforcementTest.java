package com.nforce.onehr.security;

import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.RolePermissionRepository;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Account Owner fences (V346) through the real permission resolution, backed by the seed matrix: a fenced
 * permission disappears (or narrows) for any account holding SUPER_ADMIN, whichever role supplied it, unless
 * the fence default or that user's exemption allows it — and nobody else is affected.
 */
class GovernanceFenceEnforcementTest {

    private static final UUID SA_ID = UUID.randomUUID();
    private static final UUID EXEMPT_SA_ID = UUID.randomUUID();

    /** A test double: fixed rules and exemptions, no database, no Account Owners. */
    static GovernanceFenceService fences(Map<String, GovernanceFenceService.FenceRule> rules,
                                         Map<UUID, Map<String, String>> exemptions, Set<UUID> superAdmins) {
        return fences(rules, exemptions, superAdmins, Set.of());
    }

    /** A test double with Account Owners: fixed rules, exemptions and owners, no database. */
    static GovernanceFenceService fences(Map<String, GovernanceFenceService.FenceRule> rules,
                                         Map<UUID, Map<String, String>> exemptions, Set<UUID> superAdmins, Set<UUID> owners) {
        return new GovernanceFenceService(null, null, null, null, null) {
            @Override public Map<String, FenceRule> rules() { return rules; }
            @Override public Map<String, String> exemptionScopes(UUID userId) { return userId == null ? Map.of() : exemptions.getOrDefault(userId, Map.of()); }
            @Override public Map<String, String> delegationScopes(UUID userId) { return Map.of(); }
            @Override public boolean isOwner(UUID userId) { return owners.contains(userId); }
            @Override public Set<UUID> activeOwnerIds() { return owners; }
            @Override public boolean holdsGovernanceStanding(UUID userId) { return owners.contains(userId); }
            @Override public Set<UUID> activeSuperAdminIds() { return superAdmins; }
            @Override public void invalidate() { }
        };
    }

    private static final UUID OWNER_SA_ID = UUID.randomUUID();

    private static final Map<String, GovernanceFenceService.FenceRule> PAYROLL_DENIED = Map.of(
            "payroll:VIEW", new GovernanceFenceService.FenceRule("PAYROLL", null),
            "payroll:CONFIGURE", new GovernanceFenceService.FenceRule("PAYROLL", null));

    private static User user(UUID id, Role... roles) {
        return User.builder().id(id).email(id + "@x.com").roles(new HashSet<>(List.of(roles))).build();
    }

    private static Role custom(String code) {
        return Role.builder().id(code.hashCode()).code(code).displayName(code).active(true).build();
    }

    @Test
    void withoutFences_superAdminHoldsPayroll_asSeeded() {
        EffectivePermissionService eps = SeedMatrix.permissionService();
        assertTrue(eps.coverageOf(user(SA_ID, SeedMatrix.role("SUPER_ADMIN"))).contains("payroll:VIEW:ALL"));
    }

    @Test
    void deniedFence_removesPayrollFromEverySuperAdmin_inEveryView() {
        EffectivePermissionService eps = SeedMatrix.permissionService(Map.of(), fences(PAYROLL_DENIED, Map.of(), Set.of(SA_ID)));
        User sa = user(SA_ID, SeedMatrix.role("SUPER_ADMIN"));

        Set<String> coverage = eps.coverageOf(sa);
        assertFalse(coverage.contains("payroll:VIEW:ALL"));
        assertFalse(coverage.contains("payroll:CONFIGURE:ALL"));
        // Everything outside the fence is untouched: Super Admin still administers the rest.
        assertTrue(coverage.contains("user_management:EDIT:ALL"));
        assertTrue(coverage.contains("roles:CONFIGURE:ALL"));

        assertFalse(eps.hasAuthority(sa, "payroll:VIEW:ALL"));
        assertTrue(eps.computeAuthoritiesFor(sa).stream().noneMatch(a -> a.getAuthority().startsWith("payroll:")));
        assertFalse(eps.effectivePermissionsOf(sa).containsKey("payroll"));
        // The role-only view (no user known) applies the fence too, with no exemptions.
        assertFalse(eps.coverage(List.of(SeedMatrix.role("SUPER_ADMIN"))).contains("payroll:VIEW:ALL"));
    }

    @Test
    void fenceAppliesWhicheverRoleSuppliedTheGrant_soACustomPayrollRoleDoesNotGetASuperAdminAround() {
        EffectivePermissionService eps = SeedMatrix.permissionService(
                Map.of("PAYROLL_TEAM", Map.of("payroll:VIEW", "ALL")), fences(PAYROLL_DENIED, Map.of(), Set.of(SA_ID)));
        User sa = user(SA_ID, SeedMatrix.role("SUPER_ADMIN"), custom("PAYROLL_TEAM"));
        assertFalse(eps.hasAuthority(sa, "payroll:VIEW:ALL"));
    }

    @Test
    void nonSuperAdminHolders_areNeverFenced() {
        EffectivePermissionService eps = SeedMatrix.permissionService(
                Map.of("PAYROLL_TEAM", Map.of("payroll:VIEW", "ALL")), fences(PAYROLL_DENIED, Map.of(), Set.of(SA_ID)));
        User payrollClerk = user(UUID.randomUUID(), custom("PAYROLL_TEAM"));
        assertTrue(eps.hasAuthority(payrollClerk, "payroll:VIEW:ALL"));
        // HR Admin's own grants are unaffected by a fence on things HR doesn't hold.
        assertTrue(eps.hasAuthority(user(UUID.randomUUID(), SeedMatrix.role("HR_ADMIN")), "employees:VIEW:ALL"));
    }

    @Test
    void anExemption_letsThatOneSuperAdminExerciseIt_andNobodyElse() {
        EffectivePermissionService eps = SeedMatrix.permissionService(Map.of(),
                fences(PAYROLL_DENIED, Map.of(EXEMPT_SA_ID, Map.of("payroll:VIEW", "ALL")), Set.of(SA_ID, EXEMPT_SA_ID)));
        assertTrue(eps.hasAuthority(user(EXEMPT_SA_ID, SeedMatrix.role("SUPER_ADMIN")), "payroll:VIEW:ALL"));
        assertFalse(eps.hasAuthority(user(EXEMPT_SA_ID, SeedMatrix.role("SUPER_ADMIN")), "payroll:CONFIGURE:ALL"));
        assertFalse(eps.hasAuthority(user(SA_ID, SeedMatrix.role("SUPER_ADMIN")), "payroll:VIEW:ALL"));
    }

    @Test
    void aFenceAtTeamScope_narrowsSuperAdminFromAllToTeam() {
        Map<String, GovernanceFenceService.FenceRule> rules = Map.of(
                "leave:APPROVE", new GovernanceFenceService.FenceRule("POLICY_CONFIG", "TEAM"));
        EffectivePermissionService eps = SeedMatrix.permissionService(Map.of(), fences(rules, Map.of(), Set.of(SA_ID)));
        User sa = user(SA_ID, SeedMatrix.role("SUPER_ADMIN"));

        assertTrue(eps.hasAuthority(sa, "leave:APPROVE:TEAM"));
        assertTrue(eps.hasAuthority(sa, "leave:APPROVE:OWN"));
        assertFalse(eps.hasAuthority(sa, "leave:APPROVE:ALL"));
        assertEquals(Set.of("TEAM"), eps.effectivePermissionsOf(sa).get("leave").get("APPROVE"));
    }

    @Test
    void aFenceAtAll_changesNothing_soSeedingTheFencesOpenIsBehaviourPreserving() {
        Map<String, GovernanceFenceService.FenceRule> open = Map.of(
                "payroll:VIEW", new GovernanceFenceService.FenceRule("PAYROLL", "ALL"),
                "payroll:CONFIGURE", new GovernanceFenceService.FenceRule("PAYROLL", "ALL"));
        EffectivePermissionService fenced = SeedMatrix.permissionService(Map.of(), fences(open, Map.of(), Set.of(SA_ID)));
        EffectivePermissionService plain = SeedMatrix.permissionService();
        User sa = user(SA_ID, SeedMatrix.role("SUPER_ADMIN"));
        assertEquals(plain.coverageOf(sa), fenced.coverageOf(sa));
    }

    @Test
    void approverAndRecipientLookups_leaveOutFencedSuperAdmins_butKeepExemptOnes() {
        RolePermissionRepository repo = mock(RolePermissionRepository.class);
        UUID clerk = UUID.randomUUID();
        when(repo.findActiveUserIdsWithGrant(eq("payroll"), eq("VIEW"), any())).thenReturn(Set.of(SA_ID, EXEMPT_SA_ID, clerk));
        EffectivePermissionService eps = new EffectivePermissionService(repo,
                fences(PAYROLL_DENIED, Map.of(EXEMPT_SA_ID, Map.of("payroll:VIEW", "ALL")), Set.of(SA_ID, EXEMPT_SA_ID)));

        assertEquals(Set.of(EXEMPT_SA_ID, clerk), eps.activeUserIdsWithAuthority("payroll", "VIEW", "ALL"));
    }

    @Test
    void ceilingChecksSeeTheFence_soAFencedSuperAdminCannotGrantPayrollThroughTheOldRule() {
        EffectivePermissionService eps = SeedMatrix.permissionService(Map.of(), fences(PAYROLL_DENIED, Map.of(), Set.of(SA_ID)));
        assertThrows(IllegalArgumentException.class, () -> eps.assertWithinCeiling(
                List.of(SeedMatrix.role("SUPER_ADMIN")), List.of("payroll:VIEW:ALL"), "no"));
    }

    // ─── Account Owners are never fenced (V366) ─────────────────────────────────

    @Test
    void anOwnerWhoIsSuperAdmin_isNotNarrowedByAnyFence_evenAClosedOne() {
        EffectivePermissionService eps = SeedMatrix.permissionService(Map.of(),
                fences(PAYROLL_DENIED, Map.of(), Set.of(SA_ID, OWNER_SA_ID), Set.of(OWNER_SA_ID)));
        User owner = user(OWNER_SA_ID, SeedMatrix.role("SUPER_ADMIN"));

        assertTrue(eps.hasAuthority(owner, "payroll:VIEW:ALL"));
        assertTrue(eps.hasAuthority(owner, "payroll:CONFIGURE:ALL"));
        assertEquals(Set.of("ALL"), eps.effectivePermissionsOf(owner).get("payroll").get("VIEW"));
        assertTrue(eps.computeAuthoritiesFor(owner).stream().anyMatch(a -> a.getAuthority().equals("payroll:VIEW:ALL")));
        // The other Super Admin is still fenced.
        assertFalse(eps.hasAuthority(user(SA_ID, SeedMatrix.role("SUPER_ADMIN")), "payroll:VIEW:ALL"));
    }

    @Test
    void approverLookups_keepAnOwnerSuperAdmin() {
        RolePermissionRepository repo = mock(RolePermissionRepository.class);
        when(repo.findActiveUserIdsWithGrant(eq("payroll"), eq("VIEW"), any())).thenReturn(Set.of(SA_ID, OWNER_SA_ID));
        EffectivePermissionService eps = new EffectivePermissionService(repo,
                fences(PAYROLL_DENIED, Map.of(), Set.of(SA_ID, OWNER_SA_ID), Set.of(OWNER_SA_ID)));

        assertEquals(Set.of(OWNER_SA_ID), eps.activeUserIdsWithAuthority("payroll", "VIEW", "ALL"));
    }

    @Test
    void anOwner_assignsFencedPermissionsWithoutADelegation_butAnotherSuperAdminCannot() {
        EffectivePermissionService eps = SeedMatrix.permissionService(Map.of(),
                fences(PAYROLL_DENIED, Map.of(), Set.of(SA_ID, OWNER_SA_ID), Set.of(OWNER_SA_ID)));
        List<String> payroll = List.of("payroll:VIEW:ALL", "payroll:CONFIGURE:ALL", "employees:VIEW:ALL");

        assertDoesNotThrow(() -> eps.assertCanAdminister(user(OWNER_SA_ID, SeedMatrix.role("SUPER_ADMIN")), payroll, "no"));
        assertThrows(com.nforce.onehr.exception.GovernanceBoundaryException.class,
                () -> eps.assertCanAdminister(user(SA_ID, SeedMatrix.role("SUPER_ADMIN")), payroll, "no"));
    }

    @Test
    void anOwnerWithoutAPermission_stillCannotGrantUnfencedPermissionsTheyDoNotHold() {
        EffectivePermissionService eps = SeedMatrix.permissionService(Map.of(),
                fences(PAYROLL_DENIED, Map.of(), Set.of(), Set.of(OWNER_SA_ID)));
        User employeeOwner = user(OWNER_SA_ID, SeedMatrix.role("EMPLOYEE"));
        // Fenced: the owner governs it.
        assertDoesNotThrow(() -> eps.assertCanAdminister(employeeOwner, List.of("payroll:VIEW:ALL"), "no"));
        // Unfenced: the ordinary privilege ceiling still applies.
        assertThrows(IllegalArgumentException.class,
                () -> eps.assertCanAdminister(employeeOwner, List.of("user_management:EDIT:ALL"), "no"));
    }
}
