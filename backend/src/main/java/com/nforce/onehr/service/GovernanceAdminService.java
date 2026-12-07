package com.nforce.onehr.service;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException.Item;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.ForceLogoutBroadcaster;
import com.nforce.onehr.security.GovernanceFenceService;
import com.nforce.onehr.security.HighRiskChangePolicy;
import com.nforce.onehr.security.PermissionCatalogue;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The Account Owner's controls (V346): which fenced permissions Super Admins may exercise (fences and per-user
 * exemptions), who may hand fenced permissions to others (delegations), and the governance history. Every
 * command is owner-only, needs an explicit high-risk confirmation and a reason, writes a governance event in
 * the same transaction, and pushes PERMISSIONS_CHANGED to the affected accounts after commit (authorities are
 * re-resolved per request anyway; the push just refreshes open browser tabs).
 */
@Service
@RequiredArgsConstructor
public class GovernanceAdminService {

    private static final Set<String> SCOPES = Set.of("OWN", "TEAM", "ALL");

    private final GovernanceFenceRepository fenceRepository;
    private final GovernanceFenceRuleRepository ruleRepository;
    private final GovernanceExemptionRepository exemptionRepository;
    private final GovernanceDelegationRepository delegationRepository;
    private final GovernanceEventRepository eventRepository;
    private final PermissionRepository permissionRepository;
    private final PermissionCatalogue permissionCatalogue;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final AccountOwnerService accountOwnerService;
    private final GovernanceEventRecorder events;
    private final NotificationService notificationService;
    private final GovernanceFenceService fences;
    private final ForceLogoutBroadcaster broadcaster;

    // ─── Views ──────────────────────────────────────────────────────────────────

    public record RuleView(String module, String moduleName, String action, String saMaxScope, String minScope, String maxScope) {}
    public record Restriction(String module, String moduleName, String action, String allowedScope, boolean exempt) {}
    public record AffectedSuperAdmin(UUID userId, String name, String email, List<Restriction> restrictions) {}
    public record FenceView(String code, String name, String description, int version, Instant updatedAt, String updatedByName,
                            List<RuleView> rules, List<AffectedSuperAdmin> superAdmins) {}
    public record GrantView(UUID id, UUID userId, String userName, String userEmail, String module, String moduleName,
                            String action, String maxScope, String reason, UUID grantedBy, String grantedByName, Instant grantedAt) {}
    public record EventView(UUID id, String eventType, String outcome, UUID actorId, String actorName, UUID targetUserId,
                            String targetName, Integer targetRoleId, String fenceCode, String permission, String before,
                            String after, String reason, Instant createdAt) {}
    public record PermissionOption(String module, String moduleName, String action, String fenceCode, boolean high,
                                   String minScope, String maxScope) {}
    public record UserOption(UUID userId, String name, String email, boolean superAdmin, boolean accountOwner) {}

    public record RuleInput(String module, String action, String saMaxScope) {}

    // ─── Fences ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<FenceView> listFences(String actorEmail) {
        accountOwnerService.requireOwner(actorEmail);
        List<User> superAdmins = userRepository.findActiveSuperAdmins();
        Map<UUID, Map<String, String>> exemptions = new HashMap<>();
        for (GovernanceExemption e : exemptionRepository.findAllActive()) {
            exemptions.computeIfAbsent(e.getUserId(), k -> new HashMap<>())
                    .merge(e.permissionKey(), e.getMaxScope(), GovernanceFenceService::wider);
        }
        Map<UUID, String> names = names(superAdmins.stream().map(User::getId).toList());
        List<FenceView> out = new ArrayList<>();
        for (GovernanceFence f : fenceRepository.findAllWithRules()) {
            List<RuleView> rules = f.getRules().stream()
                    .sorted(Comparator.comparing((GovernanceFenceRule r) -> r.getPermission().getModule().getDisplayName())
                            .thenComparing(r -> r.getPermission().getAction()))
                    .map(this::ruleView).toList();
            List<AffectedSuperAdmin> affected = new ArrayList<>();
            for (User sa : superAdmins) {
                List<Restriction> restrictions = new ArrayList<>();
                for (GovernanceFenceRule r : f.getRules()) {
                    String key = key(r.getPermission());
                    String exemption = exemptions.getOrDefault(sa.getId(), Map.of()).get(key);
                    String allowed = GovernanceFenceService.allowedScope(
                            new GovernanceFenceService.FenceRule(f.getCode(), r.getSaMaxScope()), exemption);
                    if (!"ALL".equals(allowed) || exemption != null) {
                        restrictions.add(new Restriction(r.getPermission().getModule().getCode(),
                                r.getPermission().getModule().getDisplayName(), r.getPermission().getAction(), allowed, exemption != null));
                    }
                }
                affected.add(new AffectedSuperAdmin(sa.getId(), names.getOrDefault(sa.getId(), sa.getEmail()), sa.getEmail(), restrictions));
            }
            String updatedBy = f.getUpdatedBy() == null ? null : names(List.of(f.getUpdatedBy())).get(f.getUpdatedBy());
            out.add(new FenceView(f.getCode(), f.getName(), f.getDescription(), f.getVersion(), f.getUpdatedAt(), updatedBy, rules, affected));
        }
        return out;
    }

    /**
     * Replaces a fence's rules: the listed permissions are fenced at the given Super Admin scope (null = Super
     * Admins may not exercise it), permissions left out are un-fenced. A permission can be in only one fence.
     */
    @Transactional
    public FenceView updateFence(String code, List<RuleInput> requested, Integer expectedVersion, String reason,
                                 Boolean confirmHighRisk, String actorEmail) {
        User actor = accountOwnerService.requireOwner(actorEmail);
        GovernanceFence fence = fenceRepository.findByCode(code)
                .orElseThrow(() -> new NoSuchElementException("Unknown fence: " + code));
        String why = confirm(confirmHighRisk, reason, "FENCE:" + code, "Change who can use " + fence.getName());
        if (expectedVersion != null && expectedVersion != fence.getVersion())
            throw new IllegalStateException("This fence was changed by someone else. Reload and try again.");

        Map<String, Permission> registered = permissionRepository.findAllWithModule().stream()
                .collect(Collectors.toMap(this::key, Function.identity()));
        Map<String, String> otherFences = new HashMap<>();
        for (GovernanceFenceRule r : ruleRepository.findAllWithPermission()) {
            if (!r.getFence().getId().equals(fence.getId())) otherFences.put(key(r.getPermission()), r.getFence().getName());
        }
        Map<String, String> wanted = new LinkedHashMap<>();
        for (RuleInput in : requested == null ? List.<RuleInput>of() : requested) {
            String k = in.module() + ":" + in.action();
            if (!registered.containsKey(k)) throw new IllegalArgumentException("Unknown permission: " + k);
            if (otherFences.containsKey(k))
                throw new IllegalArgumentException(k + " is already governed by the " + otherFences.get(k) + " fence.");
            if (in.saMaxScope() != null && !SCOPES.contains(in.saMaxScope()))
                throw new IllegalArgumentException("Scope must be OWN, TEAM, ALL or empty (not allowed).");
            if (wanted.containsKey(k)) throw new IllegalArgumentException("Duplicate permission: " + k);
            wanted.put(k, in.saMaxScope());
        }

        Map<String, String> before = snapshot(fence);
        Map<String, GovernanceFenceRule> current = fence.getRules().stream()
                .collect(Collectors.toMap(r -> key(r.getPermission()), Function.identity()));
        fence.getRules().removeIf(r -> !wanted.containsKey(key(r.getPermission())));
        for (Map.Entry<String, String> e : wanted.entrySet()) {
            GovernanceFenceRule existing = current.get(e.getKey());
            if (existing != null) {
                existing.setSaMaxScope(e.getValue());
            } else {
                fence.getRules().add(GovernanceFenceRule.builder().fence(fence)
                        .permission(registered.get(e.getKey())).saMaxScope(e.getValue()).build());
            }
        }
        Map<String, String> after = snapshot(fence);
        if (before.equals(after)) return viewOf(code, actorEmail);

        fence.setUpdatedBy(actor.getId());
        fence.setUpdatedAt(Instant.now()); // makes the fence itself dirty so its @Version moves with its rules
        fenceRepository.saveAndFlush(fence);

        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_FENCE_CHANGED", actor.getId())
                .fence(code).before(new LinkedHashMap<>(before)).after(new LinkedHashMap<>(after)).reason(why));
        Set<UUID> superAdmins = fences.activeSuperAdminIds();
        for (UUID sa : superAdmins) {
            notificationService.send(sa, "GOVERNANCE", "Your access to " + fence.getName() + " changed",
                    "An Account Owner changed what Super Admins can do in " + fence.getName() + ". Reason: " + why, "/");
        }
        notifyOtherOwners(actor.getId(), "Fence changed: " + fence.getName(),
                accountOwnerService.nameOf(actor) + " changed the " + fence.getName() + " fence. Reason: " + why);
        refreshAfterCommit(superAdmins);
        return viewOf(code, actorEmail);
    }

    // ─── Exemptions (a Super Admin may exercise a fenced permission) ────────────

    @Transactional(readOnly = true)
    public List<GrantView> listExemptions(String actorEmail) {
        accountOwnerService.requireOwner(actorEmail);
        return grantViews(exemptionRepository.findAllActive());
    }

    @Transactional
    public GrantView grantExemption(UUID userId, String module, String action, String maxScope, String reason,
                                    Boolean confirmHighRisk, String actorEmail) {
        User actor = accountOwnerService.requireOwner(actorEmail);
        User user = activeUser(userId);
        Permission permission = fencedPermission(module, action, maxScope);
        String why = confirm(confirmHighRisk, reason, "EXEMPTION:" + userId + ":" + key(permission),
                "Let " + accountOwnerService.nameOf(user) + " use " + label(permission) + " (" + maxScope + ")");
        if (!GovernanceFenceService.holdsSuperAdmin(user.getRoles()))
            throw new IllegalArgumentException("Exemptions are for Super Admins. Other users get a permission through a role.");
        if (exemptionRepository.findActiveByUserId(userId).stream().anyMatch(g -> g.permissionKey().equals(key(permission))))
            throw new IllegalStateException(accountOwnerService.nameOf(user) + " already has an exemption for " + label(permission) + ". Revoke it first.");

        GovernanceExemption saved = new GovernanceExemption();
        fill(saved, userId, permission, maxScope, why, actor.getId());
        saved = exemptionRepository.save(saved);
        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_EXEMPTION_GRANTED", actor.getId())
                .target(userId).fence(fenceCodeOf(permission)).permission(key(permission) + ":" + maxScope)
                .after(Map.of("maxScope", maxScope)).reason(why));
        notificationService.send(userId, "GOVERNANCE", "Access granted: " + label(permission),
                "An Account Owner let you use " + label(permission) + " (" + maxScope + "). Reason: " + why, "/");
        notifyOtherOwners(actor.getId(), "Exemption granted", accountOwnerService.nameOf(actor) + " let "
                + accountOwnerService.nameOf(user) + " use " + label(permission) + ". Reason: " + why);
        refreshAfterCommit(Set.of(userId));
        return grantViews(List.of(saved)).get(0);
    }

    @Transactional
    public void revokeExemption(UUID id, String reason, String actorEmail) {
        User actor = accountOwnerService.requireOwner(actorEmail);
        GovernanceExemption g = exemptionRepository.findById(id).filter(GovernanceGrant::isActive)
                .orElseThrow(() -> new NoSuchElementException("Exemption not found"));
        String why = HighRiskChangePolicy.validateReason(reason);
        revoke(g, actor, why);
        exemptionRepository.save(g);
        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_EXEMPTION_REVOKED", actor.getId())
                .target(g.getUserId()).fence(fenceCodeOf(g.getPermission())).permission(g.permissionKey() + ":" + g.getMaxScope())
                .before(Map.of("maxScope", g.getMaxScope())).reason(why));
        notificationService.send(g.getUserId(), "GOVERNANCE", "Access removed: " + label(g.getPermission()),
                "An Account Owner removed your exemption for " + label(g.getPermission()) + ". Reason: " + why, "/");
        refreshAfterCommit(Set.of(g.getUserId()));
    }

    // ─── Delegations (a user may assign a fenced permission to others) ─────────

    @Transactional(readOnly = true)
    public List<GrantView> listDelegations(String actorEmail) {
        accountOwnerService.requireOwner(actorEmail);
        return grantViews(delegationRepository.findAllActive());
    }

    @Transactional
    public GrantView grantDelegation(UUID userId, String module, String action, String maxScope, String reason,
                                     Boolean confirmHighRisk, String actorEmail) {
        User actor = accountOwnerService.requireOwner(actorEmail);
        User user = activeUser(userId);
        Permission permission = fencedPermission(module, action, maxScope);
        String why = confirm(confirmHighRisk, reason, "DELEGATION:" + userId + ":" + key(permission),
                "Let " + accountOwnerService.nameOf(user) + " assign " + label(permission) + " (up to " + maxScope + ")");
        if (employeeRepository.findExitedAt(userId) != null)
            throw new IllegalArgumentException("An ex-employee can't be given delegation authority.");
        if (delegationRepository.findActiveByUserId(userId).stream().anyMatch(g -> g.permissionKey().equals(key(permission))))
            throw new IllegalStateException(accountOwnerService.nameOf(user) + " can already assign " + label(permission) + ". Revoke it first.");

        GovernanceDelegation saved = new GovernanceDelegation();
        fill(saved, userId, permission, maxScope, why, actor.getId());
        saved = delegationRepository.save(saved);
        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_DELEGATION_GRANTED", actor.getId())
                .target(userId).fence(fenceCodeOf(permission)).permission(key(permission) + ":" + maxScope)
                .after(Map.of("maxScope", maxScope)).reason(why));
        notificationService.send(userId, "GOVERNANCE", "You can now assign " + label(permission),
                "An Account Owner let you assign " + label(permission) + " (up to " + maxScope
                        + ") to roles. This does not let you use it yourself. Reason: " + why, "/roles");
        notifyOtherOwners(actor.getId(), "Delegation granted", accountOwnerService.nameOf(actor) + " let "
                + accountOwnerService.nameOf(user) + " assign " + label(permission) + ". Reason: " + why);
        refreshAfterCommit(Set.of(userId));
        return grantViews(List.of(saved)).get(0);
    }

    @Transactional
    public void revokeDelegation(UUID id, String reason, String actorEmail) {
        User actor = accountOwnerService.requireOwner(actorEmail);
        GovernanceDelegation g = delegationRepository.findById(id).filter(GovernanceGrant::isActive)
                .orElseThrow(() -> new NoSuchElementException("Delegation not found"));
        String why = HighRiskChangePolicy.validateReason(reason);
        revoke(g, actor, why);
        delegationRepository.save(g);
        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_DELEGATION_REVOKED", actor.getId())
                .target(g.getUserId()).fence(fenceCodeOf(g.getPermission())).permission(g.permissionKey() + ":" + g.getMaxScope())
                .before(Map.of("maxScope", g.getMaxScope())).reason(why));
        notificationService.send(g.getUserId(), "GOVERNANCE", "You can no longer assign " + label(g.getPermission()),
                "An Account Owner removed your authority to assign " + label(g.getPermission()) + ". Reason: " + why, "/roles");
        refreshAfterCommit(Set.of(g.getUserId()));
    }

    // ─── History & pickers ──────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<EventView> events(String type, String outcome, UUID actorId, UUID targetUserId, Instant from, Instant to,
                                  int page, int size, String actorEmail) {
        accountOwnerService.requireOwner(actorEmail);
        Specification<GovernanceEvent> spec = (root, q, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (type != null && !type.isBlank()) p.add(cb.equal(root.get("eventType"), type));
            if (outcome != null && !outcome.isBlank()) p.add(cb.equal(root.get("outcome"), outcome));
            if (actorId != null) p.add(cb.equal(root.get("actorId"), actorId));
            if (targetUserId != null) p.add(cb.equal(root.get("targetUserId"), targetUserId));
            if (from != null) p.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            if (to != null) p.add(cb.lessThan(root.get("createdAt"), to));
            return cb.and(p.toArray(new Predicate[0]));
        };
        Page<GovernanceEvent> rows = eventRepository.findAll(spec,
                PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200), Sort.by(Sort.Direction.DESC, "createdAt")));
        Set<UUID> ids = new HashSet<>();
        rows.forEach(e -> { if (e.getActorId() != null) ids.add(e.getActorId()); if (e.getTargetUserId() != null) ids.add(e.getTargetUserId()); });
        Map<UUID, String> names = names(ids);
        return rows.map(e -> new EventView(e.getId(), e.getEventType(), e.getOutcome(), e.getActorId(),
                e.getActorId() == null ? "System" : names.getOrDefault(e.getActorId(), "Unknown"),
                e.getTargetUserId(), e.getTargetUserId() == null ? null : names.getOrDefault(e.getTargetUserId(), "Unknown"),
                e.getTargetRoleId(), e.getFenceCode(), e.getPermission(), e.getBeforeState(), e.getAfterState(), e.getReason(),
                e.getCreatedAt()));
    }

    /** Every registered permission, with the fence it is in (if any): the fence editor's "add permission" list. */
    @Transactional(readOnly = true)
    public List<PermissionOption> permissionOptions(String actorEmail) {
        accountOwnerService.requireOwner(actorEmail);
        Map<String, String> fenced = new HashMap<>();
        fences.rules().forEach((k, r) -> fenced.put(k, r.fenceCode()));
        return permissionRepository.findAllWithModule().stream().map(p -> {
            String module = p.getModule().getCode();
            Optional<PermissionCatalogue.ScopeRange> range = permissionCatalogue.range(module, p.getAction());
            return new PermissionOption(module, p.getModule().getDisplayName(), p.getAction(), fenced.get(key(p)),
                    permissionCatalogue.leaf(module).map(PermissionCatalogue.Node::high).orElse(false),
                    range.map(PermissionCatalogue.ScopeRange::min).orElse("OWN"),
                    range.map(PermissionCatalogue.ScopeRange::max).orElse("ALL"));
        }).toList();
    }

    /** Active, non-deleted users for the owner/exemption/delegation pickers. */
    @Transactional(readOnly = true)
    public List<UserOption> userOptions(String actorEmail) {
        accountOwnerService.requireOwner(actorEmail);
        Set<UUID> superAdmins = fences.activeSuperAdminIds();
        List<User> users = userRepository.findAll().stream()
                .filter(u -> u.isActive() && u.getDeletedAt() == null).toList();
        Map<UUID, String> names = names(users.stream().map(User::getId).toList());
        return users.stream()
                .map(u -> new UserOption(u.getId(), names.getOrDefault(u.getId(), u.getEmail()), u.getEmail(),
                        superAdmins.contains(u.getId()), fences.isOwner(u.getId())))
                .sorted(Comparator.comparing(UserOption::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    // ─── Helpers ────────────────────────────────────────────────────────────────

    private FenceView viewOf(String code, String actorEmail) {
        return listFences(actorEmail).stream().filter(f -> f.code().equals(code)).findFirst().orElseThrow();
    }

    private String confirm(Boolean confirmHighRisk, String reason, String key, String label) {
        HighRiskChangePolicy.requireConfirmed(List.of(new Item(key, label, "GOVERNANCE")), confirmHighRisk, reason);
        return HighRiskChangePolicy.validateReason(reason);
    }

    private User activeUser(UUID userId) {
        User user = userRepository.findById(userId).filter(u -> u.getDeletedAt() == null)
                .orElseThrow(() -> new NoSuchElementException("User not found"));
        if (!user.isActive()) throw new IllegalArgumentException("That user is not active.");
        return user;
    }

    private Permission fencedPermission(String module, String action, String maxScope) {
        Permission p = permissionRepository.findByModule_CodeAndAction(module, action)
                .orElseThrow(() -> new IllegalArgumentException("Unknown permission: " + module + ":" + action));
        if (!fences.isFenced(key(p)))
            throw new IllegalArgumentException(label(p) + " is not fenced. Exemptions and delegations apply to fenced permissions only.");
        if (maxScope == null || !SCOPES.contains(maxScope))
            throw new IllegalArgumentException("Scope must be OWN, TEAM or ALL.");
        String problem = permissionCatalogue.problemWith(module, action, maxScope);
        if (problem != null) throw new IllegalArgumentException(problem);
        return p;
    }

    private void fill(GovernanceGrant g, UUID userId, Permission p, String scope, String reason, UUID actorId) {
        g.setUserId(userId);
        g.setPermission(p);
        g.setMaxScope(scope);
        g.setReason(reason);
        g.setGrantedBy(actorId);
        g.setGrantedAt(Instant.now());
    }

    private void revoke(GovernanceGrant g, User actor, String why) {
        g.setRevokedAt(Instant.now());
        g.setRevokedBy(actor.getId());
        g.setRevokeReason(why);
    }

    /** After commit: drop the fence cache (again — another request may have reloaded it mid-transaction) and refresh open tabs. */
    private void refreshAfterCommit(Collection<UUID> userIds) {
        fences.invalidate();
        Set<UUID> ids = Set.copyOf(userIds);
        AuditService.afterCommit(() -> {
            fences.invalidate();
            if (!ids.isEmpty()) broadcaster.permissionsChanged(ids);
        });
    }

    private void notifyOtherOwners(UUID except, String title, String message) {
        accountOwnerService.activeOwnerIds().stream().filter(id -> !id.equals(except))
                .forEach(id -> notificationService.send(id, "GOVERNANCE", title, message, "/governance"));
    }

    private List<GrantView> grantViews(List<? extends GovernanceGrant> grants) {
        Set<UUID> ids = new HashSet<>();
        grants.forEach(g -> { ids.add(g.getUserId()); ids.add(g.getGrantedBy()); });
        Map<UUID, String> names = names(ids);
        Map<UUID, String> emails = userRepository.findAllById(ids).stream().collect(Collectors.toMap(User::getId, User::getEmail));
        return grants.stream().map(g -> new GrantView(g.getId(), g.getUserId(), names.getOrDefault(g.getUserId(), "Unknown"),
                emails.get(g.getUserId()), g.getPermission().getModule().getCode(), g.getPermission().getModule().getDisplayName(),
                g.getPermission().getAction(), g.getMaxScope(), g.getReason(), g.getGrantedBy(),
                names.getOrDefault(g.getGrantedBy(), "Unknown"), g.getGrantedAt())).toList();
    }

    private Map<UUID, String> names(Collection<UUID> ids) {
        Map<UUID, String> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        employeeRepository.findAllById(ids).forEach(e -> {
            if (e.getFullName() != null && !e.getFullName().isBlank()) out.put(e.getUserId(), e.getFullName());
        });
        userRepository.findAllById(ids).forEach(u -> out.putIfAbsent(u.getId(), u.getEmail()));
        return out;
    }

    private RuleView ruleView(GovernanceFenceRule r) {
        String module = r.getPermission().getModule().getCode();
        Optional<PermissionCatalogue.ScopeRange> range = permissionCatalogue.range(module, r.getPermission().getAction());
        return new RuleView(module, r.getPermission().getModule().getDisplayName(), r.getPermission().getAction(), r.getSaMaxScope(),
                range.map(PermissionCatalogue.ScopeRange::min).orElse("OWN"), range.map(PermissionCatalogue.ScopeRange::max).orElse("ALL"));
    }

    private Map<String, String> snapshot(GovernanceFence fence) {
        Map<String, String> out = new TreeMap<>();
        fence.getRules().forEach(r -> out.put(key(r.getPermission()), r.getSaMaxScope() == null ? "NOT_ALLOWED" : r.getSaMaxScope()));
        return out;
    }

    private String fenceCodeOf(Permission p) {
        GovernanceFenceService.FenceRule rule = fences.rules().get(key(p));
        return rule == null ? null : rule.fenceCode();
    }

    private String key(Permission p) {
        return p.getModule().getCode() + ":" + p.getAction();
    }

    private String label(Permission p) {
        return p.getModule().getDisplayName() + " · " + p.getAction();
    }
}
