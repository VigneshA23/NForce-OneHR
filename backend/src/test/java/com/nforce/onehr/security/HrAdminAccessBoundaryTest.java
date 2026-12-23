package com.nforce.onehr.security;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Locks the HR Admin user-management boundary the governance work relies on (V346 plan §4.4), against the real
 * seed: HR Admin manages employee records but holds no user-management, role-administration or role-assignment
 * permission, and never the synthetic Account Owner authority — so it can't create admins, assign
 * Super Admin, reset administrator passwords or reach any governance endpoint.
 */
class HrAdminAccessBoundaryTest {

    private final Set<String> hr = SeedMatrix.permissionService().coverage(List.of(SeedMatrix.role("HR_ADMIN")));

    @Test
    void hrAdmin_holdsNoUserManagementRoleAdministrationOrRoleAssignment() {
        // (payroll is also SA-only since V275, a DELETE the seed parser does not model — verified on a migrated DB instead.)
        for (String module : List.of("user_management:", "roles:", "user_roles:")) {
            assertTrue(hr.stream().noneMatch(a -> a.startsWith(module)), "HR Admin must not hold " + module + "*");
        }
    }

    @Test
    void hrAdmin_isNeverAnAccountOwner_byPermission() {
        assertFalse(hr.contains(CustomUserDetailsService.ACCOUNT_OWNER_AUTHORITY));
    }

    @Test
    void hrAdmin_keepsEmployeeMasterAccess() {
        assertTrue(hr.contains("employees:VIEW:ALL"));
        assertTrue(hr.contains("employees:EDIT:ALL"));
    }

    @Test
    void superAdmin_remainsTheSupersetForThePermissionsHrLacks() {
        Set<String> sa = SeedMatrix.permissionService().coverage(List.of(SeedMatrix.role("SUPER_ADMIN")));
        assertTrue(sa.contains("user_roles:EDIT:ALL"));
        assertTrue(sa.contains("user_management:EDIT:ALL"));
        assertTrue(sa.containsAll(hr));
    }
}
