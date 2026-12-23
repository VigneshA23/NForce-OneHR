package com.nforce.onehr.security;

import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.RolePermission;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.exception.GovernanceBoundaryException;
import com.nforce.onehr.repository.RolePermissionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Computes a user's effective permissions from the role_permissions a holder's roles grant —
 * the union across every role they hold, with "widest scope wins" implemented by granting the
 * full {@link ScopeCoverage} of each row rather than picking a single winner up front (the union
 * of coverage sets IS the widest-wins result, with no separate comparison step needed — this
 * also sidesteps DEPARTMENT/LOCATION not having a single total order between them, see
 * ScopeCoverage's own note).
 *
 * <p>Authority string format: {@code "<moduleCode>:<ACTION>:<SCOPE>"}, e.g.
 * {@code "attendance:VIEW:TEAM"} — plain hasAuthority(...) equality, no ROLE_-style prefix
 * needed (that prefix exists only because hasRole(...) auto-adds it).
 *
 * <p>Multi-role policy (deterministic, allow-only — there are no deny rules): a user's effective
 * permissions are the union over their ACTIVE roles; an inactive role contributes nothing, and only
 * permissions registered in the permissions table can ever appear (role_permissions has an FK to
 * it). The same coverage set doubles as the administration ceiling — see {@link #assertWithinCeiling}.
 *
 * <p><b>Account Owner fences</b> (V346, {@link GovernanceFenceService}): for an account holding SUPER_ADMIN, a
 * fenced "module:ACTION" is kept only up to the scope the Account Owner allows Super Admins (or that user's
 * exemption). The {@code User} overloads apply the user's own exemptions; the role-collection overloads apply
 * the fence with no exemptions (the safe default when no user is known). An active Account Owner is never fenced,
 * and assigns fenced permissions without a delegation grant: the owner is the one who sets the fences.
 */
@Service
public class EffectivePermissionService {

    private final RolePermissionRepository rolePermissionRepository;
    private final GovernanceFenceService fences;

    @Autowired
    public EffectivePermissionService(RolePermissionRepository rolePermissionRepository, GovernanceFenceService fences) {
        this.rolePermissionRepository = rolePermissionRepository;
        this.fences = fences;
    }

    /** No Account Owner fences: only for unit tests that build this service by hand. */
    public EffectivePermissionService(RolePermissionRepository rolePermissionRepository) {
        this(rolePermissionRepository, GovernanceFenceService.none());
    }

    @Transactional(readOnly = true)
    public List<SimpleGrantedAuthority> computeAuthorities(Collection<Role> roles) {
        return authorities(roles, null).stream().map(SimpleGrantedAuthority::new).toList();
    }

    /** What the request's security context holds for {@code user}: their roles' grants, fenced, with their exemptions. */
    @Transactional(readOnly = true)
    public List<SimpleGrantedAuthority> computeAuthoritiesFor(User user) {
        return authorities(user.getRoles(), user.getId()).stream().map(SimpleGrantedAuthority::new).toList();
    }

    /**
     * The un-cascaded view for display (e.g. GET /api/me/permissions) — module -> action -> the
     * set of scopes actually granted (not the expanded coverage), so a user sees "TEAM", not
     * "OWN, TEAM" when that's the one row backing it. Fenced grants are narrowed or dropped.
     */
    @Transactional(readOnly = true)
    public Map<String, Map<String, Set<String>>> effectivePermissions(Collection<Role> roles) {
        return effectivePermissions(roles, null);
    }

    @Transactional(readOnly = true)
    public Map<String, Map<String, Set<String>>> effectivePermissionsOf(User user) {
        return effectivePermissions(user.getRoles(), user.getId());
    }

    private Map<String, Map<String, Set<String>>> effectivePermissions(Collection<Role> roles, UUID userId) {
        Fence fence = fenceFor(roles, userId);
        Map<String, Map<String, Set<String>>> result = new TreeMap<>();
        for (RolePermission rp : grantsFor(roles)) {
            String moduleCode = rp.getPermission().getModule().getCode();
            String action = rp.getPermission().getAction();
            String scope = fence.narrow(moduleCode + ":" + action, rp.getScope());
            if (scope == null) continue;
            result.computeIfAbsent(moduleCode, k -> new TreeMap<>())
                    .computeIfAbsent(action, k -> new TreeSet<>())
                    .add(scope);
        }
        return result;
    }

    /** Every cascaded authority the given roles grant — the set hasAuthority(...) checks against. */
    @Transactional(readOnly = true)
    public Set<String> coverage(Collection<Role> roles) {
        return authorities(roles, null);
    }

    /** Every cascaded authority {@code user} can exercise, fences and their own exemptions applied. */
    @Transactional(readOnly = true)
    public Set<String> coverageOf(User user) {
        return authorities(user.getRoles(), user.getId());
    }

    /**
     * Privilege ceiling: rejects unless {@code actorRoles} already cover every authority that
     * {@code requiredAuthorities} contains. This is what stops an administrator from granting
     * (via a role's permissions, or by assigning a role) anything they couldn't do themselves, and
     * from managing an account more privileged than their own. SUPER_ADMIN passes every check
     * without a name-based bypass: its matrix is locked (RoleAdminService) and is the superset of
     * every other role's, since nothing can be granted beyond the granter's own coverage.
     */
    public void assertWithinCeiling(Collection<Role> actorRoles, Collection<String> requiredAuthorities, String message) {
        if (!coverage(actorRoles).containsAll(requiredAuthorities)) {
            throw new IllegalArgumentException(message);
        }
    }

    /**
     * What administering these roles touches — their grants, cascaded, before any fence — except the fenced
     * grants of SUPER_ADMIN itself: a Super Admin's reach into a fence is governed by the fence alone, so
     * assigning, removing or managing a Super Admin never requires a delegation of every fenced permission.
     */
    @Transactional(readOnly = true)
    public Set<String> administrationScope(Collection<Role> roles) {
        Set<String> authorities = new LinkedHashSet<>();
        for (RolePermission rp : grantsFor(roles)) {
            String moduleAction = rp.getPermission().getModule().getCode() + ":" + rp.getPermission().getAction();
            if (rp.getRole() != null && GovernanceFenceService.SUPER_ADMIN.equals(rp.getRole().getCode())
                    && fences.isFenced(moduleAction)) continue;
            for (String covered : ScopeCoverage.coverage(rp.getScope())) authorities.add(moduleAction + ":" + covered);
        }
        return authorities;
    }

    /**
     * The administration boundary (V346): what {@code actor} may grant, remove, assign or manage.
     * <ul>
     *   <li>An unfenced authority must be in the actor's own (fenced) coverage — the privilege ceiling, as before;
     *       otherwise {@link IllegalArgumentException} with {@code message}.</li>
     *   <li>A fenced authority must be covered by one of the actor's active delegation grants from an Account
     *       Owner, at that scope or wider. Holding the permission is never enough; otherwise
     *       {@link GovernanceBoundaryException} (403) naming what is missing. An Account Owner needs no delegation.</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public void assertCanAdminister(User actor, Collection<String> requiredAuthorities, String message) {
        Set<String> held = null;
        Map<String, String> delegated = null;
        Boolean owner = null;
        Set<String> undelegated = new TreeSet<>();
        for (String authority : requiredAuthorities) {
            int cut = authority.lastIndexOf(':');
            if (cut < 0) continue;
            String moduleAction = authority.substring(0, cut);
            if (fences.isFenced(moduleAction)) {
                // An Account Owner governs fenced permissions, so they need no delegation to assign them.
                if (owner == null) owner = fences.isOwner(actor.getId());
                if (owner) continue;
                if (delegated == null) delegated = fences.delegationScopes(actor.getId());
                if (!GovernanceFenceService.covers(delegated.get(moduleAction), authority.substring(cut + 1))) undelegated.add(authority);
            } else {
                if (held == null) held = coverageOf(actor);
                if (!held.contains(authority)) throw new IllegalArgumentException(message);
            }
        }
        if (!undelegated.isEmpty()) {
            throw new GovernanceBoundaryException("These permissions are fenced by the Account Owner and need a delegation grant "
                    + "to assign or remove: " + String.join(", ", undelegated) + ".", List.copyOf(undelegated));
        }
    }

    /** One granted (module, action, scope) row and the active roles that grant it — for the read-only effective-permissions view. */
    public record EffectiveGrant(String moduleCode, String moduleName, String action, String scope, List<String> sources) {}

    @Transactional(readOnly = true)
    public List<EffectiveGrant> effectiveGrantsWithSources(Collection<Role> roles) {
        Map<String, EffectiveGrant> byKey = new TreeMap<>();
        for (RolePermission rp : grantsFor(roles)) {
            String moduleCode = rp.getPermission().getModule().getCode();
            String key = moduleCode + ":" + rp.getPermission().getAction() + ":" + rp.getScope();
            byKey.computeIfAbsent(key, k -> new EffectiveGrant(moduleCode, rp.getPermission().getModule().getDisplayName(),
                            rp.getPermission().getAction(), rp.getScope(), new ArrayList<>()))
                    .sources().add(rp.getRole().getDisplayName());
        }
        return List.copyOf(byKey.values());
    }

    /** Inactive roles stay assigned but grant nothing — the one place that rule is applied. */
    public static List<Role> activeRoles(Collection<Role> roles) {
        return roles.stream().filter(Role::isActive).toList();
    }

    /**
     * Service-layer permission check — the replacement for every hardcoded "is HR_ADMIN or
     * SUPER_ADMIN" branch: true if {@code user}'s active roles grant {@code authority}
     * ("module:ACTION:SCOPE", cascaded — an ALL grant satisfies a TEAM check), Account Owner fences
     * applied. Works for any user, not just the caller (e.g. "is this leave's owner a Super
     * Admin-equivalent"). One query per call — compute once per request, not per row.
     */
    @Transactional(readOnly = true)
    public boolean hasAuthority(User user, String authority) {
        return user != null && coverageOf(user).contains(authority);
    }

    /**
     * The explicit organisational responsibility that makes a user eligible to be selected as
     * someone's reporting manager: team-level visibility of employees. Seeded to MANAGER (V268);
     * HR Admin/Super Admin hold it through {@code employees:VIEW:ALL}; a custom role may be granted
     * it. A reporting line itself never grants any permission — this is eligibility only.
     */
    public static final String REPORTING_MANAGER_AUTHORITY = "employees:VIEW:TEAM";

    @Transactional(readOnly = true)
    public boolean isEligibleReportingManager(User user) {
        return hasAuthority(user, REPORTING_MANAGER_AUTHORITY);
    }

    /**
     * Ids of every ACTIVE, non-deleted user whose active roles grant module:ACTION at (at least)
     * {@code scope} — the permission-based replacement for "find all HR_ADMIN/SUPER_ADMIN users"
     * when picking eligible approvers/assignees, so a custom role holding the permission qualifies.
     * Super Admins fenced out of the permission (and not exempt at that scope) are left out.
     */
    @Transactional(readOnly = true)
    public Set<UUID> activeUserIdsWithAuthority(String module, String action, String scope) {
        Set<UUID> ids = new LinkedHashSet<>(rolePermissionRepository.findActiveUserIdsWithGrant(module, action, ScopeCoverage.grantingScopes(scope)));
        String key = module + ":" + action;
        GovernanceFenceService.FenceRule rule = fences.rules().get(key);
        if (rule == null || ids.isEmpty()) return ids;
        Set<UUID> owners = fences.activeOwnerIds();
        for (UUID superAdmin : fences.activeSuperAdminIds()) {
            if (!ids.contains(superAdmin) || owners.contains(superAdmin)) continue;
            String allowed = GovernanceFenceService.allowedScope(rule, fences.exemptionScopes(superAdmin).get(key));
            if (!GovernanceFenceService.covers(allowed, scope)) ids.remove(superAdmin);
        }
        return ids;
    }

    /** True when {@code moduleAction} ("module:ACTION") is governed by an Account Owner fence. */
    public boolean isFenced(String moduleAction) {
        return fences.isFenced(moduleAction);
    }

    /** True for an active Account Owner, whom no fence restricts. */
    public boolean isAccountOwner(UUID userId) {
        return fences.isOwner(userId);
    }

    /** Protected (not private) only so tests can back it with the real seed matrix — see SeedMatrix. */
    protected List<RolePermission> grantsFor(Collection<Role> roles) {
        List<Integer> roleIds = activeRoles(roles).stream().map(Role::getId).toList();
        if (roleIds.isEmpty()) return List.of();
        return rolePermissionRepository.findByRoleIdsWithPermissionAndModule(roleIds);
    }

    // ─── Fence application ──────────────────────────────────────────────────────

    private Set<String> authorities(Collection<Role> roles, UUID userId) {
        Fence fence = fenceFor(roles, userId);
        Set<String> authorities = new LinkedHashSet<>();
        for (RolePermission rp : grantsFor(roles)) {
            String moduleCode = rp.getPermission().getModule().getCode();
            String action = rp.getPermission().getAction();
            String scope = fence.narrow(moduleCode + ":" + action, rp.getScope());
            if (scope == null) continue;
            for (String covered : ScopeCoverage.coverage(scope)) {
                authorities.add(moduleCode + ":" + action + ":" + covered);
            }
        }
        return authorities;
    }

    /**
     * The fence that applies to one account: none unless it holds SUPER_ADMIN and some permission is fenced, and
     * never for an active Account Owner.
     */
    private Fence fenceFor(Collection<Role> roles, UUID userId) {
        if (!GovernanceFenceService.holdsSuperAdmin(roles)) return Fence.OPEN;
        Map<String, GovernanceFenceService.FenceRule> rules = fences.rules();
        if (rules.isEmpty()) return Fence.OPEN;
        if (userId != null && fences.isOwner(userId)) return Fence.OPEN;
        return new Fence(rules, fences.exemptionScopes(userId));
    }

    private record Fence(Map<String, GovernanceFenceService.FenceRule> rules, Map<String, String> exemptions) {
        static final Fence OPEN = new Fence(Map.of(), Map.of());

        /** The scope this grant still has after the fence: unchanged, narrowed to the allowed scope, or null (dropped). */
        String narrow(String moduleAction, String grantedScope) {
            GovernanceFenceService.FenceRule rule = rules.get(moduleAction);
            if (rule == null) return grantedScope;
            String allowed = GovernanceFenceService.allowedScope(rule, exemptions.get(moduleAction));
            if (allowed == null) return null;
            if (GovernanceFenceService.covers(allowed, grantedScope)) return grantedScope;
            // The grant is wider than allowed (e.g. ALL vs TEAM): keep only the allowed part — but only when the
            // granted scope really does contain it (DEPARTMENT/LOCATION don't contain TEAM).
            return GovernanceFenceService.covers(grantedScope, allowed) ? allowed : null;
        }
    }
}
