package com.nforce.onehr.security;

import com.nforce.onehr.entity.GovernanceGrant;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AccountOwnerRepository;
import com.nforce.onehr.repository.GovernanceDelegationRepository;
import com.nforce.onehr.repository.GovernanceExemptionRepository;
import com.nforce.onehr.repository.GovernanceFenceRuleRepository;
import com.nforce.onehr.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * The Account Owner's security boundary for Super Admins (V346), read by {@link EffectivePermissionService}.
 *
 * <p>A <b>fenced</b> permission ("module:ACTION") is one an Account Owner governs. For any account that holds
 * the SUPER_ADMIN role — whichever role actually supplied the grant — a fenced authority survives permission
 * resolution only up to the fence's {@code sa_max_scope} or that user's own exemption, whichever is wider.
 * An active Account Owner is the one exception: fences never apply to them.
 * Super Admin's role_permissions rows are never touched, so the V233 "Super Admin holds every permission"
 * invariant (and the seed-matrix tests built on it) still hold; the fence is applied on top.
 *
 * <p>This is the one class that names the SUPER_ADMIN role for governance (see NoRawRoleChecksTest): the
 * fence is a restriction on that role, never a grant.
 *
 * <p>Fence rules are a handful of rows read on every request, so they are kept as an in-memory snapshot,
 * refreshed whenever this application changes them ({@link #invalidate()}) and at most {@link #TTL_MILLIS}
 * old otherwise (covers a second instance changing them).
 */
@Service
public class GovernanceFenceService {

    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    static final long TTL_MILLIS = 30_000;
    private static final List<String> SCOPE_RANK = List.of("OWN", "TEAM", "ALL");

    /** One fenced permission: which fence it belongs to and how far Super Admins may still exercise it (null = not at all). */
    public record FenceRule(String fenceCode, String saMaxScope) {}

    private record Snapshot(Map<String, FenceRule> rules, long loadedAt) {}

    private final GovernanceFenceRuleRepository ruleRepository;
    private final GovernanceExemptionRepository exemptionRepository;
    private final GovernanceDelegationRepository delegationRepository;
    private final AccountOwnerRepository ownerRepository;
    private final UserRepository userRepository;
    private volatile Snapshot snapshot;

    @Autowired
    public GovernanceFenceService(GovernanceFenceRuleRepository ruleRepository,
                                  GovernanceExemptionRepository exemptionRepository,
                                  GovernanceDelegationRepository delegationRepository,
                                  AccountOwnerRepository ownerRepository,
                                  UserRepository userRepository) {
        this.ruleRepository = ruleRepository;
        this.exemptionRepository = exemptionRepository;
        this.delegationRepository = delegationRepository;
        this.ownerRepository = ownerRepository;
        this.userRepository = userRepository;
    }

    /** No fences, no owners, no grants: for unit tests that build an EffectivePermissionService by hand. */
    public static GovernanceFenceService none() {
        return new GovernanceFenceService(null, null, null, null, null) {
            @Override public Map<String, FenceRule> rules() { return Map.of(); }
            @Override public Map<String, String> exemptionScopes(UUID userId) { return Map.of(); }
            @Override public Map<String, String> delegationScopes(UUID userId) { return Map.of(); }
            @Override public boolean isOwner(UUID userId) { return false; }
            @Override public Set<UUID> activeOwnerIds() { return Set.of(); }
            @Override public boolean holdsGovernanceStanding(UUID userId) { return false; }
            @Override public Set<UUID> activeSuperAdminIds() { return Set.of(); }
            @Override public void invalidate() { }
        };
    }

    /** Every fenced permission, keyed "module:ACTION". */
    @Transactional(readOnly = true)
    public Map<String, FenceRule> rules() {
        Snapshot s = snapshot;
        if (s == null || System.currentTimeMillis() - s.loadedAt() > TTL_MILLIS) {
            Map<String, FenceRule> rules = new HashMap<>();
            ruleRepository.findAllWithPermission().forEach(r -> rules.put(
                    r.getPermission().getModule().getCode() + ":" + r.getPermission().getAction(),
                    new FenceRule(r.getFence().getCode(), r.getSaMaxScope())));
            s = new Snapshot(Map.copyOf(rules), System.currentTimeMillis());
            snapshot = s;
        }
        return s.rules();
    }

    /** Drop the cached rules; the next request reloads them. Called by every write to the fence tables. */
    public void invalidate() {
        snapshot = null;
    }

    public boolean isFenced(String moduleAction) {
        return rules().containsKey(moduleAction);
    }

    /** This user's active exemptions: "module:ACTION" -> the widest scope they may exercise. */
    @Transactional(readOnly = true)
    public Map<String, String> exemptionScopes(UUID userId) {
        if (userId == null) return Map.of();
        return toScopes(exemptionRepository.findActiveByUserId(userId));
    }

    /** This user's active delegation grants: "module:ACTION" -> the widest scope they may assign. */
    @Transactional(readOnly = true)
    public Map<String, String> delegationScopes(UUID userId) {
        if (userId == null) return Map.of();
        return toScopes(delegationRepository.findActiveByUserId(userId));
    }

    /**
     * An Account Owner is never fenced: the owner is the one who sets the fences, so a fence restricting an owner who
     * also holds Super Admin would only make them exempt themselves. Owners also assign fenced permissions to roles
     * without a delegation grant (see EffectivePermissionService).
     */
    @Transactional(readOnly = true)
    public boolean isOwner(UUID userId) {
        return userId != null && ownerRepository.isActiveOwner(userId);
    }

    @Transactional(readOnly = true)
    public Set<UUID> activeOwnerIds() {
        return ownerRepository.findActive().stream().map(o -> o.getUserId()).collect(Collectors.toSet());
    }

    /**
     * True for an Account Owner and for anyone holding an owner-granted exemption or delegation. Such an account
     * can only be managed (password, email, status, roles) by an Account Owner: otherwise a Super Admin could
     * reset its password and inherit powers the owner deliberately kept from Super Admins.
     */
    @Transactional(readOnly = true)
    public boolean holdsGovernanceStanding(UUID userId) {
        return userId != null && (ownerRepository.isActiveOwner(userId)
                || exemptionRepository.hasActive(userId) || delegationRepository.hasActive(userId));
    }

    @Transactional(readOnly = true)
    public Set<UUID> activeSuperAdminIds() {
        return userRepository.findActiveSuperAdmins().stream().map(User::getId).collect(Collectors.toSet());
    }

    public static boolean holdsSuperAdmin(Collection<Role> roles) {
        return roles != null && roles.stream().anyMatch(r -> SUPER_ADMIN.equals(r.getCode()));
    }

    /**
     * The widest scope a Super Admin may exercise for a fenced "module:ACTION": the fence's default or the
     * user's exemption, whichever is wider. Null = not at all.
     */
    public static String allowedScope(FenceRule rule, String exemptionScope) {
        return wider(rule.saMaxScope(), exemptionScope);
    }

    /** The wider of two scopes (OWN < TEAM < ALL); null counts as nothing. */
    public static String wider(String a, String b) {
        if (a == null) return b;
        if (b == null) return a;
        return SCOPE_RANK.indexOf(a) >= SCOPE_RANK.indexOf(b) ? a : b;
    }

    /** True when a grant at {@code granted} scope satisfies a requirement at {@code required} scope. */
    public static boolean covers(String granted, String required) {
        return granted != null && ScopeCoverage.coverage(granted).contains(required);
    }

    private static Map<String, String> toScopes(List<? extends GovernanceGrant> grants) {
        Map<String, String> out = new HashMap<>();
        for (GovernanceGrant g : grants) out.merge(g.permissionKey(), g.getMaxScope(), GovernanceFenceService::wider);
        return out;
    }
}
