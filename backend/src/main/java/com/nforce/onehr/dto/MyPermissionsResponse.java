package com.nforce.onehr.dto;

import lombok.Value;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Drives the frontend's nav/route/action-button gating (GET /api/me/permissions). */
@Value
public class MyPermissionsResponse {
    String primaryRole;
    List<String> roles;
    Map<String, Map<String, Set<String>>> permissions;
    // The subset granted by custom (non-system) roles. The sidebar is still chosen by primaryRole
    // (curated per system role), so this is how a custom role's grants surface extra nav items
    // without reshaping any system role's curated nav — see frontend permissions.ts.
    Map<String, Map<String, Set<String>>> customRolePermissions;
    /** True for an active Account Owner (V346): unlocks the Governance page. */
    boolean accountOwner;
    /** Every "module:ACTION" an Account Owner fence governs (for the Roles editor's "Fenced" badge). */
    List<String> fencedPermissions;
    /** Fenced "module:ACTION" -> the widest scope this user may assign to others (delegation grants). */
    Map<String, String> delegablePermissions;
    /** Their custom role is a stage of the expense approval flow: opens the Approval Center for those claims only. */
    boolean expenseStageApprover;

    public MyPermissionsResponse(String primaryRole, List<String> roles, Map<String, Map<String, Set<String>>> permissions,
                                 Map<String, Map<String, Set<String>>> customRolePermissions) {
        this(primaryRole, roles, permissions, customRolePermissions, false, List.of(), Map.of(), false);
    }

    public MyPermissionsResponse(String primaryRole, List<String> roles, Map<String, Map<String, Set<String>>> permissions,
                                 Map<String, Map<String, Set<String>>> customRolePermissions, boolean accountOwner,
                                 List<String> fencedPermissions, Map<String, String> delegablePermissions, boolean expenseStageApprover) {
        this.primaryRole = primaryRole;
        this.roles = roles;
        this.permissions = permissions;
        this.customRolePermissions = customRolePermissions;
        this.accountOwner = accountOwner;
        this.fencedPermissions = fencedPermissions;
        this.delegablePermissions = delegablePermissions;
        this.expenseStageApprover = expenseStageApprover;
    }
}
