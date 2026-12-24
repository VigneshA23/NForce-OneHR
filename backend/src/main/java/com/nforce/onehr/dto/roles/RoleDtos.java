package com.nforce.onehr.dto.roles;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Roles & Permissions administration shapes — see RoleAdminService / RoleController. */
public final class RoleDtos {

    private RoleDtos() {}

    /** One (module, action, scope) grant — the same triple a role_permissions row stores. */
    public record Grant(@NotBlank String module, @NotBlank String action, @NotBlank String scope) {}

    /** Only name/description/grants are accepted — code, is_system and status are never client-settable. */
    public record CreateRoleRequest(
            @NotBlank @Size(min = 2, max = 50) String name,
            @Size(max = 255) String description,
            @Valid List<Grant> grants,
            @Size(max = 500) String reason,
            Boolean confirmHighRisk) {
        public CreateRoleRequest(String name, String description, List<Grant> grants) { this(name, description, grants, null, null); }
    }

    /** {@code version}: the RoleSummary.version the client loaded — a stale one is rejected (409). */
    public record UpdateRoleRequest(
            @NotBlank @Size(min = 2, max = 50) String name,
            @Size(max = 255) String description,
            @NotNull Integer version,
            @Size(max = 500) String reason) {
        public UpdateRoleRequest(String name, String description, Integer version) { this(name, description, version, null); }
    }

    /** {@code reason} is optional everywhere: it is kept on the role's version and in the audit entry when given. */
    public record UpdateRolePermissionsRequest(@NotNull @Valid List<Grant> grants, @NotNull Integer version,
                                               @Size(max = 500) String reason, Boolean confirmHighRisk) {
        public UpdateRolePermissionsRequest(List<Grant> grants, Integer version) { this(grants, version, null, null); }
        public UpdateRolePermissionsRequest(List<Grant> grants, Integer version, String reason) { this(grants, version, reason, null); }
    }

    public record UpdateRoleStatusRequest(@NotNull Boolean active, @NotNull Integer version, @Size(max = 500) String reason) {
        public UpdateRoleStatusRequest(Boolean active, Integer version) { this(active, version, null); }
    }

    /** Restore a role to one of its saved versions. {@code version}: the RoleSummary.version loaded (stale is rejected). */
    public record RestoreRoleVersionRequest(@NotNull Integer version, @Size(max = 500) String reason, Boolean confirmHighRisk) {
        public RestoreRoleVersionRequest(Integer version, String reason) { this(version, reason, null); }
    }

    /*
     * High-risk confirmation (V346): on any request below, {@code reason} + {@code confirmHighRisk: true} are
     * required when the change touches a HIGH-sensitivity or Account-Owner-fenced permission, or the Super Admin
     * role — otherwise 428 HIGH_RISK_CONFIRMATION_REQUIRED lists what needs confirming and nothing is written.
     */

    /** {@code skipped}: authorities in the restored version that no longer exist or can no longer be configured. */
    public record RoleRestoreResult(RoleDetail role, List<String> skipped) {}

    public record UpdateUserRolesRequest(@NotNull List<Integer> roleIds, @Size(max = 500) String reason, Boolean confirmHighRisk) {
        public UpdateUserRolesRequest(List<Integer> roleIds) { this(roleIds, null, null); }
    }

    public record AddRoleMemberRequest(@NotNull UUID userId, @Size(max = 500) String reason, Boolean confirmHighRisk) {
        public AddRoleMemberRequest(UUID userId) { this(userId, null, null); }
    }

    /** Add ({@code remove=false}) or remove one role for up to 100 users in one call. */
    public record BulkRoleMembersRequest(@NotNull @Size(min = 1, max = 100) List<UUID> userIds, boolean remove,
                                         @Size(max = 500) String reason, Boolean confirmHighRisk) {
        public BulkRoleMembersRequest(List<UUID> userIds, boolean remove) { this(userIds, remove, null, null); }
    }

    /** Per-user outcome of a bulk membership change — one failure never blocks the others. */
    public record BulkMemberResult(UUID userId, String name, boolean ok, String message) {}

    /** One audited change to a role. {@code added}/{@code removed} are "module:ACTION:SCOPE" strings (permission edits only). */
    public record RoleHistoryEntry(Long id, java.time.Instant occurredAt, String action, String actorName,
                                   String summary, List<String> added, List<String> removed,
                                   Integer versionNo, String reason, boolean restorable) {
        /** Entries that are not restore points (membership changes). */
        public RoleHistoryEntry(Long id, java.time.Instant occurredAt, String action, String actorName,
                                String summary, List<String> added, List<String> removed) {
            this(id, occurredAt, action, actorName, summary, added, removed, null, null, false);
        }
    }

    /** A user who holds a permission through an active role, at the widest scope any of those roles grants. */
    public record PermissionHolder(UUID userId, String fullName, String email, boolean active, String scope,
                                   List<String> roles) {}

    /**
     * @param permissionsEditable false for SUPER_ADMIN (locked) — tells the UI up front instead of
     *                            letting a save fail.
     * @param metadataEditable    false for every system role (name/description/status are fixed).
     */
    public record RoleSummary(Integer id, String code, String name, String description, boolean system,
                              boolean active, boolean permissionsEditable, boolean metadataEditable,
                              long userCount, long permissionCount, LocalDateTime createdAt,
                              LocalDateTime updatedAt, int version) {}

    public record RoleMember(UUID userId, String fullName, String email, String employeeCode, boolean active) {}

    public record RoleDetail(RoleSummary role, List<Grant> grants, List<RoleMember> members) {}

    /** @param configurable see modules.custom_role_ready (V232) — false means read-only in the editor. */
    public record CatalogueModule(String code, String name, boolean configurable, List<String> actions) {}

    /** One action of a permission node and the scope range the backend evaluates for it (OWN < TEAM < ALL). */
    public record CatalogueAction(String action, String minScope, String maxScope) {}

    /**
     * A node of the Module > Submodule > Section tree. Only a leaf (non-empty {@code actions}) can hold grants;
     * {@code configurable} is false when the leaf is read-only in the editor (modules.custom_role_ready).
     */
    public record CatalogueNode(String code, String name, String type, String description, boolean sensitive,
                                boolean configurable, List<CatalogueAction> actions, List<CatalogueNode> children) {}

    /** One person whose MANAGER role was auto-granted before V269 and kept as an explicit assignment. */
    public record ConvertedManager(UUID userId, String fullName, String email, String employeeCode,
                                   LocalDateTime autoGrantedAt, boolean holdsManagerNow,
                                   long directReportsAtConversion, long directReportsNow, LocalDateTime reviewedAt) {}

    public record RoleRef(Integer id, String code, String name, boolean system, boolean active,
                          boolean autoGranted) {}

    public record EffectiveGrant(String module, String moduleName, String action, String scope, List<String> sources) {}

    public record UserRolesResponse(UUID userId, String fullName, String email, List<RoleRef> roles,
                                    List<EffectiveGrant> effective) {}
}
