package com.nforce.onehr.service;

import com.nforce.onehr.dto.roles.RoleDtos.*;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Permission;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.RolePermission;
import com.nforce.onehr.entity.RoleVersion;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.exception.GovernanceBoundaryException;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.entity.AuditLog;
import com.nforce.onehr.repository.AuditLogRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.security.ScopeCoverage;
import org.springframework.data.domain.PageRequest;
import com.nforce.onehr.repository.PermissionRepository;
import com.nforce.onehr.repository.RolePermissionRepository;
import com.nforce.onehr.repository.RoleRepository;
import com.nforce.onehr.repository.RoleVersionRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.ForceLogoutBroadcaster;
import com.nforce.onehr.security.PermissionCatalogue;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Roles & Permissions administration: custom-role CRUD, a role's permission matrix, and role
 * membership (which delegates to {@link UserManagementService#setUserRoles} so every assignment
 * path shares one set of guards).
 *
 * <p>Protection rules, all enforced here (the UI only mirrors them):
 * <ul>
 *   <li>System roles (V232 is_system) can't be renamed, deactivated or deleted.</li>
 *   <li>SUPER_ADMIN's permissions are locked — it is the protected all-access role that guarantees
 *       there is always an administrator who can undo any other change.</li>
 *   <li>Only a Super Admin can change a system role's permissions (Employee/Manager/HR Admin
 *       apply org-wide); a custom-role administrator with roles:CONFIGURE manages custom roles only.
 *       A deliberate role-code check — a restriction, never a bypass.</li>
 *   <li>Only permissions registered in the catalogue, in modules marked custom_role_ready, can be
 *       changed; rows for other modules are left exactly as they are.</li>
 *   <li>Privilege ceiling: an actor can only add, change, or remove a grant they hold themselves (at
 *       that scope or wider), and can only toggle/delete a role within their own coverage.</li>
 * </ul>
 * Permission changes take effect on every holder's next request (authorities are re-resolved per
 * request — see CustomUserDetailsService), so no session invalidation is needed for them.
 */
@Service
@RequiredArgsConstructor
public class RoleAdminService {

    private static final String CONFIGURE_AUTHORITY = "roles:CONFIGURE:ALL";

    private final RoleRepository roleRepository;
    private final RoleVersionRepository roleVersionRepository;
    private final PermissionRepository permissionRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final EffectivePermissionService effectivePermissionService;
    private final UserManagementService userManagementService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final ForceLogoutBroadcaster forceLogoutBroadcaster;
    private final AuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;
    private final PermissionCatalogue permissionCatalogue;
    private final GovernanceGuard governanceGuard;

    // ─── Reads ──────────────────────────────────────────────────────────────────

    /** Assignable system roles + every custom role. Seeded placeholders (DELIVERY etc.) are hidden. */
    @Transactional(readOnly = true)
    public List<RoleSummary> list() {
        Map<Integer, Long> users = toCountMap(userRepository.countHoldersByRole());
        Map<Integer, Long> grants = toCountMap(rolePermissionRepository.countByRole());
        return roleRepository.findAll().stream()
                .filter(RoleAdminService::isListed)
                .sorted(Comparator.comparing(Role::isSystem).reversed().thenComparing(Role::getId))
                .map(r -> summary(r, isDefaultCategory(r) ? userRepository.countUsersWithoutAssignedRole()
                        : users.getOrDefault(r.getId(), 0L), grants.getOrDefault(r.getId(), 0L)))
                .toList();
    }

    @Transactional(readOnly = true)
    public RoleDetail get(Integer roleId) {
        Role role = requireListedRole(roleId);
        List<Grant> grants = grantsOf(roleId).stream().map(RoleAdminService::toGrant).sorted(GRANT_ORDER).toList();
        // EMPLOYEE is the default category, not an assignable role: its "members" are the people with
        // no other role (see RoleCategorization), so admins/custom-role holders are never listed here.
        List<User> holders = isDefaultCategory(role) ? userRepository.findUsersWithoutAssignedRole()
                : userRepository.findHoldersOfRole(roleId);
        Map<UUID, Employee> employees = employeeRepository.findAllById(holders.stream().map(User::getId).toList())
                .stream().collect(Collectors.toMap(Employee::getUserId, Function.identity()));
        List<RoleMember> members = holders.stream()
                .map(u -> {
                    Employee e = employees.get(u.getId());
                    return new RoleMember(u.getId(), e != null ? e.getFullName() : u.getEmail(), u.getEmail(),
                            e != null ? e.getEmployeeCode() : null, u.isActive());
                })
                .sorted(Comparator.comparing(RoleMember::fullName, String.CASE_INSENSITIVE_ORDER))
                .toList();
        return new RoleDetail(summary(role, members.size(), grants.size()), grants, members);
    }

    /** The registered permission catalogue, grouped by module, in display order. */
    @Transactional(readOnly = true)
    public List<CatalogueModule> catalogue() {
        Map<String, List<Permission>> byModule = new LinkedHashMap<>();
        for (Permission p : permissionRepository.findAllWithModule()) {
            byModule.computeIfAbsent(p.getModule().getCode(), k -> new ArrayList<>()).add(p);
        }
        return byModule.values().stream()
                .map(ps -> new CatalogueModule(ps.get(0).getModule().getCode(), ps.get(0).getModule().getDisplayName(),
                        ps.get(0).getModule().isCustomRoleReady(),
                        ps.stream().map(Permission::getAction).sorted(Comparator.comparingInt(ACTION_ORDER::indexOf)).toList()))
                .toList();
    }

    /**
     * The catalogue as a Module > Submodule > Section tree. The hierarchy, labels, sensitivity and per-action
     * scope ranges come from permission-catalogue.yml; {@code configurable} and which actions are really
     * registered come from the database, so a node that is in the file but not yet migrated shows read-only
     * with no actions rather than offering grants that would be refused.
     */
    @Transactional(readOnly = true)
    public List<CatalogueNode> catalogueTree() {
        Set<String> registered = new HashSet<>();
        Map<String, Boolean> ready = new HashMap<>();
        for (Permission p : permissionRepository.findAllWithModule()) {
            registered.add(key(p.getModule().getCode(), p.getAction()));
            ready.put(p.getModule().getCode(), p.getModule().isCustomRoleReady());
        }
        return permissionCatalogue.modules().stream().map(n -> toTreeNode(n, registered, ready)).toList();
    }

    private CatalogueNode toTreeNode(PermissionCatalogue.Node n, Set<String> registered, Map<String, Boolean> ready) {
        List<CatalogueAction> actions = n.actions().entrySet().stream()
                .filter(e -> registered.contains(key(n.code(), e.getKey())))
                .map(e -> new CatalogueAction(e.getKey(), e.getValue().min(), e.getValue().max()))
                .toList();
        return new CatalogueNode(n.code(), n.name(), n.type(), n.description(), n.high(),
                n.isLeaf() && !actions.isEmpty() && ready.getOrDefault(n.code(), false), actions,
                n.children().stream().map(c -> toTreeNode(c, registered, ready)).toList());
    }

    // ─── History & reverse lookup ───────────────────────────────────────────────

    private static final int HISTORY_LIMIT = 50;
    private static final int MEMBERSHIP_SCAN = 500;

    /**
     * The role's saved versions (newest first, each diffed against the one before it) merged with
     * membership changes from the audit log. Membership entries are informational: only versions can be
     * restored, and a restore never touches who holds the role.
     */
    @Transactional(readOnly = true)
    public List<RoleHistoryEntry> history(Integer roleId) {
        Role role = requireListedRole(roleId);
        // one extra row so the oldest entry shown can still be diffed against its predecessor
        List<RoleVersion> versions = roleVersionRepository.findByRoleIdOrderByVersionNoDesc(roleId, PageRequest.of(0, HISTORY_LIMIT + 1));
        List<AuditLog> membership = auditLogRepository.findByActionInOrderByOccurredAtDesc(List.of("ROLE_CHANGED"), PageRequest.of(0, MEMBERSHIP_SCAN));

        Set<UUID> personIds = new HashSet<>();
        versions.stream().map(RoleVersion::getActorId).filter(Objects::nonNull).forEach(personIds::add);
        List<AuditLog> mine = new ArrayList<>();
        for (AuditLog row : membership) {
            boolean had = strings(json(row.getBeforeState()), "roles").contains(role.getCode());
            boolean has = strings(json(row.getAfterState()), "roles").contains(role.getCode());
            if (had == has) continue;
            mine.add(row);
            if (row.getActorId() != null) personIds.add(row.getActorId());
            if (row.getTargetId() != null) personIds.add(row.getTargetId());
        }
        Map<UUID, String> names = personIds.isEmpty() ? Map.of() : employeeRepository.findNamesByUserIds(personIds).stream()
                .collect(Collectors.toMap(r -> (UUID) r[0], r -> (String) r[1], (a, b) -> a));

        List<RoleHistoryEntry> out = new ArrayList<>();
        for (int i = 0; i < Math.min(versions.size(), HISTORY_LIMIT); i++) {
            RoleVersion v = versions.get(i);
            RoleVersion prev = i + 1 < versions.size() ? versions.get(i + 1) : null;
            List<String> added = new ArrayList<>(v.getPermissions());
            List<String> removed = new ArrayList<>();
            if (prev != null) {
                added.removeAll(prev.getPermissions());
                removed.addAll(prev.getPermissions());
                removed.removeAll(v.getPermissions());
            }
            String summary = switch (v.getChangeType()) {
                case "BASELINE" -> "Baseline: the role as it was when version history began";
                case "CREATED" -> "Role created";
                case "UPDATED" -> "Details changed" + renameSuffix(prev != null ? prev.getName() : null, v.getName());
                case "ACTIVATED" -> "Role activated";
                case "DEACTIVATED" -> "Role deactivated — holders keep it but it grants nothing";
                case "RESTORED" -> "Restored to version " + v.getRestoredFromVersion();
                default -> "Permissions changed";
            };
            out.add(new RoleHistoryEntry(v.getId(), v.getCreatedAt(), historyAction(v.getChangeType()),
                    v.getActorId() == null ? null : names.getOrDefault(v.getActorId(), "Unknown"),
                    summary, added, removed, v.getVersionNo(), v.getReason(), i > 0));
        }
        for (AuditLog row : mine) {
            boolean added = strings(json(row.getAfterState()), "roles").contains(role.getCode());
            String who = row.getTargetId() == null ? "a user" : names.getOrDefault(row.getTargetId(), "a user");
            // Negative ids keep membership entries from colliding with version row ids.
            out.add(new RoleHistoryEntry(-row.getId(), row.getOccurredAt(),
                    added ? "ROLE_MEMBER_ADDED" : "ROLE_MEMBER_REMOVED",
                    row.getActorId() == null ? null : names.getOrDefault(row.getActorId(), "Unknown"),
                    (added ? "Member added: " : "Member removed: ") + who, List.of(), List.of()));
        }
        out.sort(Comparator.comparing(RoleHistoryEntry::occurredAt).reversed());
        return out.size() > HISTORY_LIMIT ? new ArrayList<>(out.subList(0, HISTORY_LIMIT)) : out;
    }

    private static String historyAction(String changeType) {
        return switch (changeType) {
            case "BASELINE" -> "ROLE_BASELINE";
            case "CREATED" -> "ROLE_CREATED";
            case "UPDATED" -> "ROLE_UPDATED";
            case "ACTIVATED" -> "ROLE_ACTIVATED";
            case "DEACTIVATED" -> "ROLE_DEACTIVATED";
            case "RESTORED" -> "ROLE_RESTORED";
            default -> "ROLE_PERMISSIONS_UPDATED";
        };
    }

    /** Who holds {@code module:action} through an active role — the reverse of the role editor. */
    @Transactional(readOnly = true)
    public List<PermissionHolder> holders(String module, String action) {
        boolean registered = permissionRepository.findAllWithModule().stream()
                .anyMatch(p -> p.getModule().getCode().equals(module) && p.getAction().equals(action));
        if (!registered) throw new NoSuchElementException("Unknown permission: " + module + ":" + action);
        record Acc(User user, String[] scope, Set<String> roles) {}
        Map<UUID, Acc> byUser = new LinkedHashMap<>();
        for (RolePermission rp : rolePermissionRepository.findActiveGrants(module, action)) {
            for (User u : userRepository.findHoldersOfRole(rp.getRole().getId())) {
                Acc acc = byUser.computeIfAbsent(u.getId(), id -> new Acc(u, new String[]{rp.getScope()}, new TreeSet<>()));
                acc.roles().add(rp.getRole().getDisplayName());
                if (ScopeCoverage.coverage(rp.getScope()).size() > ScopeCoverage.coverage(acc.scope()[0]).size())
                    acc.scope()[0] = rp.getScope();
            }
        }
        Map<UUID, String> names = byUser.isEmpty() ? Map.of() : employeeRepository.findNamesByUserIds(byUser.keySet()).stream()
                .collect(Collectors.toMap(r -> (UUID) r[0], r -> (String) r[1], (a, b) -> a));
        return byUser.values().stream()
                .map(a -> new PermissionHolder(a.user().getId(), names.getOrDefault(a.user().getId(), a.user().getEmail()),
                        a.user().getEmail(), a.user().isActive(), a.scope()[0], List.copyOf(a.roles())))
                .sorted(Comparator.comparing(PermissionHolder::fullName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    private JsonNode json(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return objectMapper.readTree(raw); } catch (Exception e) { return null; }
    }

    private static List<String> strings(JsonNode n, String field) {
        List<String> out = new ArrayList<>();
        if (n != null && n.has(field) && n.get(field).isArray()) n.get(field).forEach(x -> out.add(x.asText()));
        return out;
    }

    private static String renameSuffix(String from, String to) {
        return from != null && to != null && !from.equals(to) ? " (renamed “" + from + "” → “" + to + "”)" : "";
    }

    // ─── Role CRUD ──────────────────────────────────────────────────────────────

    @Transactional
    public RoleDetail create(CreateRoleRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        String name = req.name().trim();
        if (roleRepository.existsByDisplayNameIgnoreCase(name))
            throw new IllegalArgumentException("A role named '" + name + "' already exists.");
        Role role = roleRepository.save(Role.builder()
                .code(newCode(name))
                .displayName(name)
                .description(blankToNull(req.description()))
                .system(false)
                .phase1(false)
                .active(true)
                .build());
        List<Grant> grants = req.grants() == null ? List.of() : req.grants();
        List<HighRiskConfirmationRequiredException.Item> highRisk = List.of();
        if (!grants.isEmpty()) {
            requireAuthority(actor, CONFIGURE_AUTHORITY);
            applyGrants(actor, role, grants);
            // Still inside the transaction: a refusal here rolls the new role back with its grants.
            highRisk = governanceGuard.requireConfirmation(authorityStrings(grantsOf(role.getId())), false, req.confirmHighRisk(), req.reason());
        }
        Map<String, Object> created = new LinkedHashMap<>(Map.of("role", role.getCode(), "name", name, "permissions", authorityStrings(grantsOf(role.getId()))));
        withReason(created, req.reason());
        if (!highRisk.isEmpty()) created.put("highRisk", true);
        auditService.log(actor.getId(), "ROLE_CREATED", null, null, auditSnapshot.toJson(created));
        recordVersion(role, "CREATED", actor, req.reason(), null);
        governanceGuard.highRiskApplied(actor, null, role.getId(), "Created role " + name + " with high-risk permissions", highRisk, req.reason());
        return get(role.getId());
    }

    @Transactional
    public RoleDetail update(Integer roleId, UpdateRoleRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        Role role = requireCustomRole(roleId, "renamed");
        requireVersion(role, req.version());
        String name = req.name().trim();
        if (roleRepository.existsByDisplayNameIgnoreCaseAndIdNot(name, roleId))
            throw new IllegalArgumentException("A role named '" + name + "' already exists.");
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("name", role.getDisplayName());
        before.put("description", role.getDescription());
        role.setDisplayName(name);
        role.setDescription(blankToNull(req.description()));
        roleRepository.save(role);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("role", role.getCode());
        after.put("name", name);
        after.put("description", role.getDescription());
        withReason(after, req.reason());
        auditService.log(actor.getId(), "ROLE_UPDATED", null, auditSnapshot.toJson(before), auditSnapshot.toJson(after));
        recordVersion(role, "UPDATED", actor, req.reason(), null);
        return get(roleId);
    }

    /** Deactivated roles stay assigned but grant nothing (EffectivePermissionService#activeRoles). */
    public RoleDetail setActive(Integer roleId, boolean active, int expectedVersion, String actorEmail) {
        return setActive(roleId, active, expectedVersion, null, actorEmail);
    }

    @Transactional
    public RoleDetail setActive(Integer roleId, boolean active, int expectedVersion, String reason, String actorEmail) {
        User actor = requireActor(actorEmail);
        Role role = requireCustomRole(roleId, active ? "activated" : "deactivated");
        requireVersion(role, expectedVersion);
        if (role.isActive() == active) return get(roleId);
        assertRoleWithinCeiling(actor, role);
        role.setActive(active);
        roleRepository.save(role);
        notifyHoldersAfterCommit(roleId);
        Map<String, Object> afterState = new LinkedHashMap<>();
        afterState.put("role", role.getCode());
        afterState.put("name", role.getDisplayName());
        afterState.put("active", active);
        withReason(afterState, reason);
        auditService.log(actor.getId(), active ? "ROLE_ACTIVATED" : "ROLE_DEACTIVATED", null,
                auditSnapshot.toJson(Map.of("role", role.getCode(), "active", !active)),
                auditSnapshot.toJson(afterState));
        recordVersion(role, active ? "ACTIVATED" : "DEACTIVATED", actor, reason, null);
        return get(roleId);
    }

    /**
     * Deletes a custom role. A role still assigned to users is refused unless
     * {@code removeFromUsers}: then it is first taken off every holder through
     * UserManagementService#setUserRoles — the same guards (role-assignment permission, privilege
     * ceiling, no self-change), session sign-out and ROLE_CHANGED audit as Manage Roles — all in this
     * one transaction, so any refusal leaves both the role and every assignment untouched.
     */
    public void delete(Integer roleId, boolean removeFromUsers, String actorEmail) {
        delete(roleId, removeFromUsers, null, null, actorEmail);
    }

    /** {@code reason}/{@code confirmHighRisk}: needed when removing the role from its holders is a high-risk change. */
    @Transactional
    public void delete(Integer roleId, boolean removeFromUsers, String reason, Boolean confirmHighRisk, String actorEmail) {
        User actor = requireActor(actorEmail);
        Role role = requireCustomRole(roleId, "deleted");
        assertRoleWithinCeiling(actor, role);
        List<User> holders = userRepository.findHoldersOfRole(roleId);
        if (!holders.isEmpty() && !removeFromUsers)
            throw new IllegalStateException("This role is assigned to " + holders.size() + " user" + (holders.size() == 1 ? "" : "s")
                    + ". Remove it from them first, or deactivate the role instead.");
        if (holders.stream().anyMatch(u -> u.getId().equals(actor.getId())))
            throw new IllegalArgumentException("You hold this role yourself. Ask another administrator to remove it from you first.");
        for (User holder : holders) {
            Set<Integer> remaining = holder.getRoles().stream().map(Role::getId)
                    .filter(id -> !id.equals(roleId)).collect(Collectors.toCollection(LinkedHashSet::new));
            userManagementService.setUserRoles(holder.getId(), remaining, reason, confirmHighRisk, actorEmail);
        }
        List<String> permissions = authorityStrings(grantsOf(roleId));
        rolePermissionRepository.deleteByRole_Id(roleId);
        roleRepository.deleteAssignments(roleId);
        roleRepository.delete(role);
        auditService.log(actor.getId(), "ROLE_DELETED", null,
                auditSnapshot.toJson(Map.of("role", role.getCode(), "name", role.getDisplayName(), "permissions", permissions)), null);
    }

    // ─── Permissions ────────────────────────────────────────────────────────────

    /** Replaces the role's grants in configurable modules with exactly {@code grants}. */
    public RoleDetail setPermissions(Integer roleId, List<Grant> grants, int expectedVersion, String actorEmail) {
        return setPermissions(roleId, grants, expectedVersion, null, null, actorEmail);
    }

    public RoleDetail setPermissions(Integer roleId, List<Grant> grants, int expectedVersion, String reason, String actorEmail) {
        return setPermissions(roleId, grants, expectedVersion, reason, null, actorEmail);
    }

    /**
     * {@code confirmHighRisk}: a change touching a HIGH-sensitivity or fenced permission must be confirmed with a
     * reason (428 otherwise — the whole transaction, grants included, rolls back).
     */
    @Transactional
    public RoleDetail setPermissions(Integer roleId, List<Grant> grants, int expectedVersion, String reason,
                                     Boolean confirmHighRisk, String actorEmail) {
        User actor = requireActor(actorEmail);
        Role role = requireListedRole(roleId);
        requireVersion(role, expectedVersion);
        if (role.isSystem() && EffectivePermissionService.activeRoles(actor.getRoles()).stream()
                .noneMatch(r -> "SUPER_ADMIN".equals(r.getCode())))
            throw new IllegalArgumentException("Only a Super Admin can change the permissions of a system role.");
        List<String> before = authorityStrings(grantsOf(roleId));
        applyGrants(actor, role, grants);
        List<String> after = authorityStrings(grantsOf(roleId));
        if (!before.equals(after)) {
            // Authorities added or removed on a HIGH-sensitivity node (roles, user management, payroll, ...)
            // are called out so the history and any alerting can single them out.
            Set<String> changed = GovernanceGuard.changed(before, after);
            List<HighRiskConfirmationRequiredException.Item> highRisk =
                    governanceGuard.requireConfirmation(changed, false, confirmHighRisk, reason);
            role.setUpdatedAt(LocalDateTime.now());
            roleRepository.save(role);
            notifyHoldersAfterCommit(roleId);
            List<String> highImpact = changed.stream().filter(this::isHighImpact).toList();
            Map<String, Object> afterState = new LinkedHashMap<>();
            afterState.put("role", role.getCode());
            afterState.put("name", role.getDisplayName()); // so the audit entry names the role even after a rename or delete
            afterState.put("permissions", after);
            if (!highImpact.isEmpty()) afterState.put("highImpact", highImpact);
            if (!highRisk.isEmpty()) afterState.put("highRisk", true);
            withReason(afterState, reason);
            auditService.log(actor.getId(), "ROLE_PERMISSIONS_UPDATED", null,
                    auditSnapshot.toJson(Map.of("role", role.getCode(), "permissions", before)),
                    auditSnapshot.toJson(afterState));
            recordVersion(role, "PERMISSIONS", actor, reason, null);
            governanceGuard.highRiskApplied(actor, null, roleId, "Changed high-risk permissions of role " + role.getDisplayName(), highRisk, reason);
        }
        return get(roleId);
    }

    /**
     * Validates every requested grant, then diffs against the role's current rows in configurable
     * modules only: changed scopes are updated in place (keeps uq_role_permission happy within one
     * flush), removed rows deleted, new rows inserted. Every touched row — before and after value —
     * must be within the actor's own coverage. Runs inside the caller's transaction, so any
     * rejection rolls the whole change back.
     */
    private void applyGrants(User actor, Role role, List<Grant> requested) {
        if ("SUPER_ADMIN".equals(role.getCode()))
            throw new IllegalArgumentException("Super Admin's permissions are protected and cannot be changed.");
        // Granting permissions to "everyone with no additional role" would be an implicit privilege:
        // baseline access is not a role grant, so extra capabilities go in an explicit custom role.
        if (isDefaultCategory(role))
            throw new IllegalArgumentException("Employee is the default category and can't hold permissions. Create a custom role and assign it to the people who need extra access.");

        Map<String, Permission> registered = permissionRepository.findAllWithModule().stream()
                .collect(Collectors.toMap(p -> key(p.getModule().getCode(), p.getAction()), Function.identity()));
        Map<String, String> wanted = new LinkedHashMap<>(); // module:ACTION -> scope
        for (Grant g : requested) {
            String k = key(g.module(), g.action());
            Permission p = registered.get(k);
            if (p == null) throw new IllegalArgumentException("Unknown permission: " + k);
            // Only scopes the backend really evaluates for this permission (no DEPARTMENT/LOCATION, no TEAM
            // on an organisation-only function): a grant outside the catalogue range would silently do nothing.
            String problem = permissionCatalogue.problemWith(g.module(), g.action(), g.scope());
            if (problem != null) throw new IllegalArgumentException(problem);
            if (!p.getModule().isCustomRoleReady())
                throw new IllegalArgumentException(p.getModule().getDisplayName() + " permissions can't be configured yet.");
            if (wanted.put(k, g.scope()) != null) throw new IllegalArgumentException("Duplicate permission: " + k);
        }

        Map<String, RolePermission> current = grantsOf(role.getId()).stream()
                .filter(rp -> rp.getPermission().getModule().isCustomRoleReady())
                .collect(Collectors.toMap(rp -> key(rp.getPermission().getModule().getCode(), rp.getPermission().getAction()),
                        Function.identity()));

        Set<String> touched = new HashSet<>();
        List<RolePermission> toDelete = new ArrayList<>();
        List<RolePermission> toSave = new ArrayList<>();
        for (Map.Entry<String, RolePermission> e : current.entrySet()) {
            RolePermission rp = e.getValue();
            String scope = wanted.get(e.getKey());
            if (scope == null) {
                touched.add(e.getKey() + ":" + rp.getScope());
                toDelete.add(rp);
            } else if (!scope.equals(rp.getScope())) {
                touched.add(e.getKey() + ":" + rp.getScope());
                touched.add(e.getKey() + ":" + scope);
                rp.setScope(scope);
                toSave.add(rp);
            }
        }
        for (Map.Entry<String, String> e : wanted.entrySet()) {
            if (current.containsKey(e.getKey())) continue;
            touched.add(e.getKey() + ":" + e.getValue());
            toSave.add(RolePermission.builder().role(role).permission(registered.get(e.getKey())).scope(e.getValue()).build());
        }
        if (touched.isEmpty()) return;
        // A fenced permission can't be put on (or taken off) a role you hold: that would be self-delegation. An
        // Account Owner is exempt: the owner sets the fences, so no fence restricts them.
        boolean ownRole = actor.getRoles().stream().anyMatch(r -> Objects.equals(r.getId(), role.getId()));
        if (ownRole && !effectivePermissionService.isAccountOwner(actor.getId())) {
            List<String> fenced = touched.stream().filter(a -> effectivePermissionService.isFenced(a.substring(0, a.lastIndexOf(':'))))
                    .sorted().toList();
            if (!fenced.isEmpty()) {
                GovernanceBoundaryException e = new GovernanceBoundaryException("You hold this role yourself, so you can't add or remove "
                        + "permissions the Account Owner has fenced on it: " + String.join(", ", fenced) + ".", fenced);
                governanceGuard.recordRejection(actor, null, role.getId(), e);
                throw e;
            }
        }
        try {
            effectivePermissionService.assertCanAdminister(actor, touched,
                    "You can only grant or remove permissions you hold yourself, at the same scope or wider.");
        } catch (GovernanceBoundaryException e) {
            governanceGuard.recordRejection(actor, null, role.getId(), e);
            throw e;
        }
        rolePermissionRepository.deleteAll(toDelete);
        rolePermissionRepository.saveAll(toSave);
    }

    /** An authority string ("module:ACTION:SCOPE") on a node the catalogue marks HIGH sensitivity. */
    private boolean isHighImpact(String authority) {
        String module = authority.substring(0, authority.indexOf(':'));
        return permissionCatalogue.leaf(module).map(PermissionCatalogue.Node::high).orElse(false);
    }

    // ─── Versions & restore ─────────────────────────────────────────────────────

    /**
     * Restores a role to one of its saved versions: permissions in configurable modules, plus name,
     * description and active flag for a custom role. Membership is never touched. It goes through the
     * same guarded path as a manual edit (optimistic lock, privilege ceiling, catalogue scope check,
     * system-role rule, holder notification) and is saved as a NEW version of its own, so a restore
     * can itself be undone. Only a Super Admin may restore.
     */
    public RoleRestoreResult restore(Integer roleId, int versionNo, int expectedVersion, String reason, String actorEmail) {
        return restore(roleId, versionNo, expectedVersion, reason, null, actorEmail);
    }

    @Transactional
    public RoleRestoreResult restore(Integer roleId, int versionNo, int expectedVersion, String reason,
                                     Boolean confirmHighRisk, String actorEmail) {
        User actor = requireActor(actorEmail);
        if (EffectivePermissionService.activeRoles(actor.getRoles()).stream().noneMatch(r -> "SUPER_ADMIN".equals(r.getCode())))
            throw new IllegalArgumentException("Only a Super Admin can restore a previous version of a role.");
        Role role = requireListedRole(roleId);
        requireVersion(role, expectedVersion);
        RoleVersion target = roleVersionRepository.findByRoleIdAndVersionNo(roleId, versionNo)
                .orElseThrow(() -> new IllegalArgumentException("Version " + versionNo + " of this role was not found."));

        // Only grants that are still registered, configurable and valid at that scope can be put back;
        // the rest are reported, never silently dropped.
        Map<String, Permission> registered = permissionRepository.findAllWithModule().stream()
                .collect(Collectors.toMap(p -> key(p.getModule().getCode(), p.getAction()), Function.identity()));
        List<Grant> grants = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String authority : target.getPermissions()) {
            String[] parts = authority.split(":");
            Permission p = parts.length == 3 ? registered.get(key(parts[0], parts[1])) : null;
            if (p == null || !p.getModule().isCustomRoleReady()
                    || permissionCatalogue.problemWith(parts[0], parts[1], parts[2]) != null) {
                // A grant in a module that is not configurable was never part of the editable set: it stays as it is.
                if (p == null || p.getModule().isCustomRoleReady()) skipped.add(authority);
                continue;
            }
            grants.add(new Grant(parts[0], parts[1], parts[2]));
        }

        List<String> beforePerms = authorityStrings(grantsOf(roleId));
        String beforeName = role.getDisplayName();
        boolean beforeActive = role.isActive();
        applyGrants(actor, role, grants);
        boolean detailsChanged = false;
        if (!role.isSystem()) {
            if (!target.getName().equals(role.getDisplayName())) {
                if (roleRepository.existsByDisplayNameIgnoreCaseAndIdNot(target.getName(), roleId))
                    throw new IllegalArgumentException("Another role is now named '" + target.getName() + "', so this version can't be restored as it was. Rename that role first.");
                role.setDisplayName(target.getName());
                detailsChanged = true;
            }
            if (!Objects.equals(target.getDescription(), role.getDescription())) {
                role.setDescription(target.getDescription());
                detailsChanged = true;
            }
            if (target.isActive() != role.isActive()) {
                assertRoleWithinCeiling(actor, role);
                role.setActive(target.isActive());
                detailsChanged = true;
            }
        }
        List<String> afterPerms = authorityStrings(grantsOf(roleId));
        if (beforePerms.equals(afterPerms) && !detailsChanged)
            throw new IllegalArgumentException("This role already matches version " + versionNo + ".");
        List<HighRiskConfirmationRequiredException.Item> highRisk =
                governanceGuard.requireConfirmation(GovernanceGuard.changed(beforePerms, afterPerms), false, confirmHighRisk, reason);

        role.setUpdatedAt(LocalDateTime.now());
        roleRepository.save(role);
        notifyHoldersAfterCommit(roleId);

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("role", role.getCode());
        before.put("name", beforeName);
        before.put("active", beforeActive);
        before.put("permissions", beforePerms);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("role", role.getCode());
        after.put("name", role.getDisplayName());
        after.put("active", role.isActive());
        after.put("permissions", afterPerms);
        after.put("restoredFromVersion", versionNo);
        if (!skipped.isEmpty()) after.put("skipped", skipped);
        if (!highRisk.isEmpty()) after.put("highRisk", true);
        withReason(after, reason);
        auditService.log(actor.getId(), "ROLE_RESTORED", null, auditSnapshot.toJson(before), auditSnapshot.toJson(after));
        recordVersion(role, "RESTORED", actor, reason, versionNo);
        governanceGuard.highRiskApplied(actor, null, roleId, "Restored role " + role.getDisplayName() + " to version " + versionNo, highRisk, reason);
        return new RoleRestoreResult(get(roleId), skipped);
    }

    /** Saves the role's current state as its next version, in the same transaction as the change that produced it. */
    private void recordVersion(Role role, String changeType, User actor, String reason, Integer restoredFrom) {
        int next = roleVersionRepository.findTopByRoleIdOrderByVersionNoDesc(role.getId())
                .map(v -> v.getVersionNo() + 1).orElse(1);
        roleVersionRepository.save(RoleVersion.builder()
                .roleId(role.getId()).versionNo(next)
                .name(role.getDisplayName()).description(role.getDescription()).active(role.isActive())
                .permissions(authorityStrings(grantsOf(role.getId())))
                .changeType(changeType).actorId(actor.getId()).reason(blankToNull(reason))
                .restoredFromVersion(restoredFrom).build());
    }

    private static void withReason(Map<String, Object> state, String reason) {
        String r = blankToNull(reason);
        if (r != null) state.put("reason", r);
    }

    // ─── Membership ─────────────────────────────────────────────────────────────

    public RoleDetail addMember(Integer roleId, UUID userId, String actorEmail) {
        return addMember(roleId, userId, null, null, actorEmail);
    }

    @Transactional
    public RoleDetail addMember(Integer roleId, UUID userId, String reason, Boolean confirmHighRisk, String actorEmail) {
        if (isDefaultCategory(requireListedRole(roleId)))
            throw new IllegalArgumentException("Employee is the default category for people with no additional role — it can't be assigned.");
        Set<Integer> ids = currentRoleIds(userId);
        if (ids.add(roleId)) userManagementService.setUserRoles(userId, ids, reason, confirmHighRisk, actorEmail);
        return get(roleId);
    }

    /**
     * Adds or removes one role for several users. Deliberately NOT one transaction: each user goes
     * through the same guarded assignment path as a single change (privilege ceiling, no self-change,
     * last Super Admin…) in its own transaction, so a refused user is reported without blocking the rest.
     */
    public List<BulkMemberResult> bulkMembers(Integer roleId, List<UUID> userIds, boolean remove, String actorEmail) {
        return bulkMembers(roleId, userIds, remove, null, null, actorEmail);
    }

    /**
     * A high-risk role (HIGH-sensitivity or fenced permissions, or Super Admin) is confirmed once for the whole
     * batch, up front — so a missing confirmation is one 428, not a failure per user.
     */
    public List<BulkMemberResult> bulkMembers(Integer roleId, List<UUID> userIds, boolean remove, String reason,
                                              Boolean confirmHighRisk, String actorEmail) {
        Role role = requireListedRole(roleId);
        governanceGuard.requireConfirmation(effectivePermissionService.administrationScope(List.of(role)),
                "SUPER_ADMIN".equals(role.getCode()), confirmHighRisk, reason);
        if (isDefaultCategory(role))
            throw new IllegalArgumentException("Employee is the default category for people with no additional role — it can't be assigned or removed.");
        List<UUID> distinct = userIds.stream().distinct().toList();
        if (distinct.isEmpty() || distinct.size() > 100)
            throw new IllegalArgumentException("Choose between 1 and 100 users.");
        Map<UUID, String> names = employeeRepository.findNamesByUserIds(new HashSet<>(distinct)).stream()
                .collect(Collectors.toMap(r -> (UUID) r[0], r -> (String) r[1], (a, b) -> a));
        List<BulkMemberResult> results = new ArrayList<>();
        for (UUID userId : distinct) {
            String name = names.getOrDefault(userId, userId.toString());
            try {
                Set<Integer> ids = currentRoleIds(userId);
                boolean changed = remove ? ids.remove(roleId) : ids.add(roleId);
                if (changed) userManagementService.setUserRoles(userId, ids, reason, confirmHighRisk, actorEmail);
                results.add(new BulkMemberResult(userId, name, true,
                        !changed ? (remove ? "Didn't hold this role" : "Already held this role") : (remove ? "Removed" : "Added")));
            } catch (RuntimeException e) {
                results.add(new BulkMemberResult(userId, name, false, e.getMessage() != null ? e.getMessage() : "Could not update this user (" + e.getClass().getSimpleName() + ")"));
            }
        }
        return results;
    }

    public RoleDetail removeMember(Integer roleId, UUID userId, String actorEmail) {
        return removeMember(roleId, userId, null, null, actorEmail);
    }

    @Transactional
    public RoleDetail removeMember(Integer roleId, UUID userId, String reason, Boolean confirmHighRisk, String actorEmail) {
        Role role = requireListedRole(roleId);
        if (isDefaultCategory(role))
            throw new IllegalArgumentException("Employee is the default category for people with no additional role — it can't be removed. Assign or remove other roles instead.");
        Set<Integer> ids = currentRoleIds(userId);
        if (ids.remove(roleId)) userManagementService.setUserRoles(userId, ids, reason, confirmHighRisk, actorEmail);
        return get(roleId);
    }

    // ─── Helpers ────────────────────────────────────────────────────────────────

    private static final List<String> ACTION_ORDER = List.of(
            Permission.VIEW, Permission.CREATE, Permission.EDIT, Permission.DELETE,
            Permission.APPROVE, Permission.REVERT, Permission.EXPORT, Permission.CONFIGURE, Permission.ADJUST);
    private static final Comparator<Grant> GRANT_ORDER = Comparator.comparing(Grant::module)
            .thenComparingInt(g -> ACTION_ORDER.indexOf(g.action()));

    /** The built-in Employee entry: a derived, read-only category rather than an assignable role. */
    private static boolean isDefaultCategory(Role r) {
        return "EMPLOYEE".equals(r.getCode());
    }

    private static boolean isListed(Role r) {
        return !r.isSystem() || r.isPhase1();
    }

    private RoleSummary summary(Role r, long userCount, long permissionCount) {
        return new RoleSummary(r.getId(), r.getCode(), r.getDisplayName(), r.getDescription(), r.isSystem(), r.isActive(),
                !"SUPER_ADMIN".equals(r.getCode()) && !isDefaultCategory(r), !r.isSystem(), userCount, permissionCount, r.getCreatedAt(), r.getUpdatedAt(),
                r.getVersion());
    }

    /**
     * Two admins editing the same role: the second save carries the version it loaded, which the
     * first save already bumped, so it's rejected (409) instead of silently overwriting. @Version
     * on Role still catches a race between two requests that both passed this check.
     */
    private static void requireVersion(Role role, int expectedVersion) {
        if (role.getVersion() != expectedVersion)
            throw new IllegalStateException("This role was changed by someone else since you opened it. Reload to see the latest version, then try again.");
    }

    private Role requireListedRole(Integer roleId) {
        return roleRepository.findById(roleId).filter(RoleAdminService::isListed)
                .orElseThrow(() -> new NoSuchElementException("Role not found"));
    }

    private Role requireCustomRole(Integer roleId, String verb) {
        Role role = requireListedRole(roleId);
        if (role.isSystem()) throw new IllegalArgumentException("System roles can't be " + verb + ".");
        return role;
    }

    private void assertRoleWithinCeiling(User actor, Role role) {
        try {
            effectivePermissionService.assertCanAdminister(actor, effectivePermissionService.administrationScope(List.of(role)),
                    "This role has permissions beyond your own.");
        } catch (GovernanceBoundaryException e) {
            governanceGuard.recordRejection(actor, null, role.getId(), e);
            throw e;
        }
    }

    private void requireAuthority(User actor, String authority) {
        if (!effectivePermissionService.coverageOf(actor).contains(authority))
            throw new AccessDeniedException("Missing " + authority);
    }

    /**
     * Tells every current holder's open sessions (once this transaction commits) that their
     * permissions changed, so nav/route guards update immediately without a re-login. Purely a UX
     * nudge: authorities are re-resolved on every request, so enforcement is already current.
     */
    private void notifyHoldersAfterCommit(Integer roleId) {
        List<UUID> holderIds = userRepository.findHoldersOfRole(roleId).stream().map(User::getId).toList();
        if (holderIds.isEmpty()) return;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    forceLogoutBroadcaster.permissionsChanged(holderIds);
                }
            });
            return;
        }
        forceLogoutBroadcaster.permissionsChanged(holderIds);
    }

    private Set<Integer> currentRoleIds(UUID userId) {
        User user = userRepository.findById(userId).filter(u -> u.getDeletedAt() == null)
                .orElseThrow(() -> new NoSuchElementException("User not found"));
        return user.getRoles().stream().map(Role::getId).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private List<RolePermission> grantsOf(Integer roleId) {
        return rolePermissionRepository.findByRoleIdsWithPermissionAndModule(List.of(roleId));
    }

    private static Grant toGrant(RolePermission rp) {
        return new Grant(rp.getPermission().getModule().getCode(), rp.getPermission().getAction(), rp.getScope());
    }

    private static List<String> authorityStrings(List<RolePermission> rows) {
        return rows.stream().map(rp -> key(rp.getPermission().getModule().getCode(), rp.getPermission().getAction()) + ":" + rp.getScope())
                .sorted().toList();
    }

    private static String key(String module, String action) {
        return module + ":" + action;
    }

    /** Stable, never-reused machine code derived from the first name — "CUSTOM_" keeps it disjoint from every system code. */
    private String newCode(String name) {
        String slug = name.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
        String base = "CUSTOM_" + (slug.isEmpty() ? "ROLE" : slug.substring(0, Math.min(slug.length(), 20)));
        String code = base;
        for (int i = 2; roleRepository.existsByCode(code); i++) code = base + "_" + i;
        return code;
    }

    private static Map<Integer, Long> toCountMap(List<Object[]> rows) {
        Map<Integer, Long> m = new HashMap<>();
        for (Object[] row : rows) m.put(((Number) row[0]).intValue(), ((Number) row[1]).longValue());
        return m;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }
}
