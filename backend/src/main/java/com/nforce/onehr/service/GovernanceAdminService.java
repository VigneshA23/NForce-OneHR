package com.nforce.onehr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException.Item;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.FenceCoverage;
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
 * exemptions), who may hand fenced permissions to others (delegations), and the governance history. Since V366 owners
 * define the fences themselves (create, edit, delete), and each fence declares the catalogue areas and action types it
 * covers, so only permissions that belong in it can be fenced there. Every
 * command is owner-only, needs an explicit high-risk confirmation and a reason, writes a governance event in
 * the same transaction, and pushes PERMISSIONS_CHANGED to the affected accounts after commit (authorities are
 * re-resolved per request anyway; the push just refreshes open browser tabs).
 */
@Service
@RequiredArgsConstructor
public class GovernanceAdminService {

    private static final Set<String> SCOPES = Set.of("OWN", "TEAM", "ALL");
    private static final ObjectMapper JSON = new ObjectMapper();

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

    /** {@code withinCoverage} false = the rule sits outside the fence's areas/actions (added before V366): it still works, but the fence can't be saved until it is taken out or the areas widened. */
    public record RuleView(String module, String moduleName, String action, String saMaxScope, String minScope, String maxScope,
                           boolean withinCoverage) {}
    public record Restriction(String module, String moduleName, String action, String allowedScope, boolean exempt) {}
    /** {@code accountOwner}: an owner who holds Super Admin, whom no fence restricts. */
    public record AffectedSuperAdmin(UUID userId, String name, String email, List<Restriction> restrictions, boolean accountOwner) {}
    /** {@code areas}/{@code actions} empty = every area / every action. The grants are the active ones on this fence's permissions. */
    public record FenceView(String code, String name, String description, int version, Instant updatedAt, String updatedByName,
                            List<RuleView> rules, List<AffectedSuperAdmin> superAdmins, List<String> areas, List<String> actions,
                            List<GrantView> exemptions, List<GrantView> delegations) {}
    public record GrantView(UUID id, UUID userId, String userName, String userEmail, String module, String moduleName,
                            String action, String maxScope, String reason, UUID grantedBy, String grantedByName, Instant grantedAt) {}
    public record EventView(UUID id, String eventType, String outcome, UUID actorId, String actorName, UUID targetUserId,
                            String targetName, Integer targetRoleId, String fenceCode, String permission, String before,
                            String after, String reason, Instant createdAt, String fenceName) {}
    /** {@code areas}: the permission's catalogue node and its ancestors (root first), to match a fence's areas. */
    public record PermissionOption(String module, String moduleName, String action, String fenceCode, boolean high,
                                   String minScope, String maxScope, List<String> areas) {}
    public record UserOption(UUID userId, String name, String email, boolean superAdmin, boolean accountOwner) {}
    /** One catalogue node for the fence area picker. */
    public record AreaNode(String code, String name, List<AreaNode> children) {}

    public record RuleInput(String module, String action, String saMaxScope) {}
    /** A fence's own settings. On update a null field keeps the current value; an empty list means every area / action. */
    public record FenceDetails(String name, String description, List<String> areas, List<String> actions) {}

    // ─── Fences ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<FenceView> listFences(String actorEmail) {
        accountOwnerService.requireOwner(actorEmail);
        List<User> superAdmins = userRepository.findActiveSuperAdmins();
        Set<UUID> owners = fences.activeOwnerIds();
        List<GovernanceExemption> activeExemptions = exemptionRepository.findAllActive();
        List<GovernanceDelegation> activeDelegations = delegationRepository.findAllActive();
        Map<UUID, Map<String, String>> exemptions = new HashMap<>();
        for (GovernanceExemption e : activeExemptions) {
            exemptions.computeIfAbsent(e.getUserId(), k -> new HashMap<>())
                    .merge(e.permissionKey(), e.getMaxScope(), GovernanceFenceService::wider);
        }
        Map<UUID, String> names = names(superAdmins.stream().map(User::getId).toList());
        List<FenceView> out = new ArrayList<>();
        for (GovernanceFence f : fenceRepository.findAllWithRules()) {
            List<RuleView> rules = f.getRules().stream()
                    .sorted(Comparator.comparing((GovernanceFenceRule r) -> r.getPermission().getModule().getDisplayName())
                            .thenComparing(r -> r.getPermission().getAction()))
                    .map(r -> ruleView(r, f)).toList();
            List<AffectedSuperAdmin> affected = new ArrayList<>();
            for (User sa : superAdmins) {
                String name = names.getOrDefault(sa.getId(), sa.getEmail());
                if (owners.contains(sa.getId())) {
                    affected.add(new AffectedSuperAdmin(sa.getId(), name, sa.getEmail(), List.of(), true));
                    continue;
                }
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
                affected.add(new AffectedSuperAdmin(sa.getId(), name, sa.getEmail(), restrictions, false));
            }
            Set<String> keys = ruleKeys(f);
            String updatedBy = f.getUpdatedBy() == null ? null : names(List.of(f.getUpdatedBy())).get(f.getUpdatedBy());
            out.add(new FenceView(f.getCode(), f.getName(), f.getDescription(), f.getVersion(), f.getUpdatedAt(), updatedBy, rules, affected,
                    sortedAreas(f.getAreas()), sortedActions(f.getActions()),
                    grantViews(activeExemptions.stream().filter(g -> keys.contains(g.permissionKey())).toList()),
                    grantViews(activeDelegations.stream().filter(g -> keys.contains(g.permissionKey())).toList())));
        }
        return out;
    }

    /**
     * Creates a fence (V366): a name, what it is about (catalogue areas and/or action types) and, optionally, its first
     * fenced permissions. The code is derived from the name and never changes, since History refers to it.
     */
    @Transactional
    public FenceView createFence(FenceDetails details, List<RuleInput> requested, String reason, Boolean confirmHighRisk,
                                 String actorEmail) {
        User actor = accountOwnerService.requireOwner(actorEmail);
        if (details == null) throw new IllegalArgumentException("Give the fence a name and say which areas it covers.");
        String name = validName(details.name(), null);
        Set<String> areas = validAreas(details.areas());
        Set<String> actions = validActions(details.actions());
        requireFocus(areas, actions);
        String why = confirm(confirmHighRisk, reason, "FENCE_CREATE:" + name, "Create the " + name + " fence");

        GovernanceFence fence = GovernanceFence.builder().code(newCode(name)).name(name)
                .description(validDescription(details.description())).areas(areas).actions(actions)
                .updatedBy(actor.getId()).updatedAt(Instant.now()).build();
        Map<String, Permission> registered = registered();
        Map<String, String> wanted = validRules(requested == null ? List.of() : requested, areas, actions, registered, otherFences(null));
        wanted.forEach((k, scope) -> fence.getRules().add(GovernanceFenceRule.builder().fence(fence)
                .permission(registered.get(k)).saMaxScope(scope).build()));
        fenceRepository.saveAndFlush(fence);

        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_FENCE_CREATED", actor.getId())
                .fence(fence.getCode()).after(definition(fence)).reason(why));
        Set<UUID> superAdmins = wanted.isEmpty() ? Set.of() : restrictableSuperAdmins();
        for (UUID sa : superAdmins) {
            notificationService.send(sa, "GOVERNANCE", "Your access to " + name + " changed",
                    "An Account Owner created the " + name + " fence, which governs what Super Admins can do there. Reason: " + why, "/");
        }
        notifyOtherOwners(actor.getId(), "Fence created: " + name,
                accountOwnerService.nameOf(actor) + " created the " + name + " fence. Reason: " + why);
        refreshAfterCommit(superAdmins);
        return viewOf(fence.getCode(), actorEmail);
    }

    /** Changes a fence's rules only (the original V346 command). */
    @Transactional
    public FenceView updateFence(String code, List<RuleInput> requested, Integer expectedVersion, String reason,
                                 Boolean confirmHighRisk, String actorEmail) {
        return updateFence(code, null, requested, expectedVersion, reason, confirmHighRisk, actorEmail);
    }

    /**
     * Changes a fence: its name, description and coverage ({@code details}; null fields kept) and its rules
     * ({@code requested}; null keeps them). The listed permissions are fenced at the given Super Admin scope (null =
     * Super Admins may not exercise it); permissions left out are un-fenced, and their active exemptions and
     * delegations are revoked. A permission can be in only one fence, and every rule must sit inside the fence's
     * areas and actions.
     */
    @Transactional
    public FenceView updateFence(String code, FenceDetails details, List<RuleInput> requested, Integer expectedVersion,
                                 String reason, Boolean confirmHighRisk, String actorEmail) {
        User actor = accountOwnerService.requireOwner(actorEmail);
        GovernanceFence fence = fenceRepository.findByCode(code)
                .orElseThrow(() -> new NoSuchElementException("Unknown fence: " + code));
        String why = confirm(confirmHighRisk, reason, "FENCE:" + code, "Change the " + fence.getName() + " fence");
        if (expectedVersion != null && expectedVersion != fence.getVersion())
            throw new IllegalStateException("This fence was changed by someone else. Reload and try again.");

        String name = details == null || details.name() == null ? fence.getName() : validName(details.name(), fence.getId());
        String description = details == null || details.description() == null ? fence.getDescription()
                : validDescription(details.description());
        boolean coverageEdited = details != null && (details.areas() != null || details.actions() != null);
        Set<String> areas = details == null || details.areas() == null ? new HashSet<>(fence.getAreas()) : validAreas(details.areas());
        Set<String> actions = details == null || details.actions() == null ? new HashSet<>(fence.getActions()) : validActions(details.actions());
        if (coverageEdited) requireFocus(areas, actions);

        Map<String, Permission> registered = registered();
        List<RuleInput> inputs = requested != null ? requested : fence.getRules().stream()
                .map(r -> new RuleInput(r.getPermission().getModule().getCode(), r.getPermission().getAction(), r.getSaMaxScope())).toList();
        Map<String, String> wanted = validRules(inputs, areas, actions, registered, otherFences(fence.getId()));

        Map<String, String> rulesBefore = snapshot(fence);
        Map<String, Object> detailsBefore = details(fence);
        Map<String, GovernanceFenceRule> current = fence.getRules().stream()
                .collect(Collectors.toMap(r -> key(r.getPermission()), Function.identity()));
        Set<String> unfenced = new TreeSet<>(current.keySet());
        unfenced.removeAll(wanted.keySet());

        fence.setName(name);
        fence.setDescription(description);
        if (!fence.getAreas().equals(areas)) { fence.getAreas().clear(); fence.getAreas().addAll(areas); }
        if (!fence.getActions().equals(actions)) { fence.getActions().clear(); fence.getActions().addAll(actions); }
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
        Map<String, String> rulesAfter = snapshot(fence);
        Map<String, Object> detailsAfter = details(fence);
        boolean rulesChanged = !rulesBefore.equals(rulesAfter);
        if (!rulesChanged && detailsBefore.equals(detailsAfter)) return viewOf(code, actorEmail);

        fence.setUpdatedBy(actor.getId());
        fence.setUpdatedAt(Instant.now()); // makes the fence itself dirty so its @Version moves with its rules
        fenceRepository.saveAndFlush(fence);

        // History: the rules (as before V366) plus whichever of the fence's own settings changed.
        Map<String, Object> before = new LinkedHashMap<>(rulesBefore);
        Map<String, Object> after = new LinkedHashMap<>(rulesAfter);
        detailsBefore.forEach((k, v) -> {
            if (!Objects.equals(v, detailsAfter.get(k))) { before.put(k, v); after.put(k, detailsAfter.get(k)); }
        });
        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_FENCE_CHANGED", actor.getId())
                .fence(code).before(before).after(after).reason(why));
        Set<UUID> refresh = new HashSet<>(revokeGrantsFor(unfenced, fence, actor, why));
        if (rulesChanged) {
            Set<UUID> superAdmins = restrictableSuperAdmins();
            for (UUID sa : superAdmins) {
                notificationService.send(sa, "GOVERNANCE", "Your access to " + fence.getName() + " changed",
                        "An Account Owner changed what Super Admins can do in " + fence.getName() + ". Reason: " + why, "/");
            }
            refresh.addAll(superAdmins);
        }
        notifyOtherOwners(actor.getId(), "Fence changed: " + fence.getName(),
                accountOwnerService.nameOf(actor) + " changed the " + fence.getName() + " fence. Reason: " + why);
        refreshAfterCommit(refresh);
        return viewOf(code, actorEmail);
    }

    /**
     * Deletes a fence: its permissions are no longer fenced, so Super Admins can use them again as their role allows,
     * and every active exemption and delegation on them is revoked. History keeps the fence's last definition.
     */
    @Transactional
    public void deleteFence(String code, Integer expectedVersion, String reason, Boolean confirmHighRisk, String actorEmail) {
        User actor = accountOwnerService.requireOwner(actorEmail);
        GovernanceFence fence = fenceRepository.findByCode(code)
                .orElseThrow(() -> new NoSuchElementException("Unknown fence: " + code));
        String why = confirm(confirmHighRisk, reason, "FENCE_DELETE:" + code, "Delete the " + fence.getName() + " fence");
        if (expectedVersion != null && expectedVersion != fence.getVersion())
            throw new IllegalStateException("This fence was changed by someone else. Reload and try again.");

        Map<String, Object> before = definition(fence);
        Set<String> unfenced = ruleKeys(fence);
        Set<UUID> refresh = new HashSet<>(revokeGrantsFor(unfenced, fence, actor, why));
        fenceRepository.delete(fence);
        fenceRepository.flush();

        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_FENCE_DELETED", actor.getId())
                .fence(code).before(before).reason(why));
        if (!unfenced.isEmpty()) {
            Set<UUID> superAdmins = restrictableSuperAdmins();
            for (UUID sa : superAdmins) {
                notificationService.send(sa, "GOVERNANCE", "Your access to " + fence.getName() + " changed",
                        "An Account Owner deleted the " + fence.getName() + " fence. Super Admins can use its permissions again. Reason: " + why, "/");
            }
            refresh.addAll(superAdmins);
        }
        notifyOtherOwners(actor.getId(), "Fence deleted: " + fence.getName(),
                accountOwnerService.nameOf(actor) + " deleted the " + fence.getName() + " fence. Reason: " + why);
        refreshAfterCommit(refresh);
    }

    /** The catalogue tree, for choosing the areas a fence covers. */
    @Transactional(readOnly = true)
    public List<AreaNode> areas(String actorEmail) {
        accountOwnerService.requireOwner(actorEmail);
        return permissionCatalogue.modules().stream().map(GovernanceAdminService::areaNode).toList();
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
        if (fences.isOwner(userId))
            throw new IllegalArgumentException(accountOwnerService.nameOf(user) + " is an Account Owner. Fences don't restrict "
                    + "Account Owners, so no exemption is needed.");
        GovernanceFenceService.FenceRule rule = fences.rules().get(key(permission));
        if (rule != null && GovernanceFenceService.covers(rule.saMaxScope(), maxScope))
            throw new IllegalArgumentException("The fence already lets every Super Admin use " + label(permission) + " at "
                    + rule.saMaxScope() + ". An exemption has to be wider than what the fence allows.");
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
        if (fences.isOwner(userId))
            throw new IllegalArgumentException(accountOwnerService.nameOf(user) + " is an Account Owner and can already "
                    + "assign fenced permissions, so no delegation is needed.");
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
        Map<String, String> fenceNames = fenceRepository.findAll().stream()
                .collect(Collectors.toMap(GovernanceFence::getCode, GovernanceFence::getName, (a, b) -> a, HashMap::new));
        fenceNames.putAll(deletedFenceNames(rows.stream().map(GovernanceEvent::getFenceCode)
                .filter(c -> c != null && !fenceNames.containsKey(c)).collect(Collectors.toSet())));
        return rows.map(e -> new EventView(e.getId(), e.getEventType(), e.getOutcome(), e.getActorId(),
                e.getActorId() == null ? "System" : names.getOrDefault(e.getActorId(), "Unknown"),
                e.getTargetUserId(), e.getTargetUserId() == null ? null : names.getOrDefault(e.getTargetUserId(), "Unknown"),
                e.getTargetRoleId(), e.getFenceCode(), e.getPermission(), e.getBeforeState(), e.getAfterState(), e.getReason(),
                e.getCreatedAt(), e.getFenceCode() == null ? null : fenceNames.getOrDefault(e.getFenceCode(), e.getFenceCode())));
    }

    /**
     * Every fenceable permission, with the fence it is in (if any) and its catalogue areas: the fence editor's "add
     * permission" list, filtered per fence by its areas and actions. Self-service (OWN-only) permissions are left out.
     */
    @Transactional(readOnly = true)
    public List<PermissionOption> permissionOptions(String actorEmail) {
        accountOwnerService.requireOwner(actorEmail);
        Map<String, String> fenced = new HashMap<>();
        fences.rules().forEach((k, r) -> fenced.put(k, r.fenceCode()));
        return permissionRepository.findAllWithModule().stream()
                .filter(p -> FenceCoverage.fenceable(permissionCatalogue.range(p.getModule().getCode(), p.getAction()).orElse(null)))
                .map(p -> {
                    String module = p.getModule().getCode();
                    Optional<PermissionCatalogue.ScopeRange> range = permissionCatalogue.range(module, p.getAction());
                    return new PermissionOption(module, p.getModule().getDisplayName(), p.getAction(), fenced.get(key(p)),
                            permissionCatalogue.leaf(module).map(PermissionCatalogue.Node::high).orElse(false),
                            range.map(PermissionCatalogue.ScopeRange::min).orElse("OWN"),
                            range.map(PermissionCatalogue.ScopeRange::max).orElse("ALL"),
                            permissionCatalogue.ancestry(module));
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

    private RuleView ruleView(GovernanceFenceRule r, GovernanceFence f) {
        String module = r.getPermission().getModule().getCode();
        String action = r.getPermission().getAction();
        Optional<PermissionCatalogue.ScopeRange> range = permissionCatalogue.range(module, action);
        return new RuleView(module, r.getPermission().getModule().getDisplayName(), action, r.getSaMaxScope(),
                range.map(PermissionCatalogue.ScopeRange::min).orElse("OWN"), range.map(PermissionCatalogue.ScopeRange::max).orElse("ALL"),
                FenceCoverage.allows(f.getAreas(), f.getActions(), permissionCatalogue.ancestry(module), action));
    }

    // ─── Fence validation & helpers (V366) ──────────────────────────────────────

    private static final int MAX_CODE = 40;

    private String validName(String raw, Integer exceptFenceId) {
        String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (name.length() < 3 || name.length() > 100)
            throw new IllegalArgumentException("A fence name must be 3 to 100 characters.");
        for (GovernanceFence other : fenceRepository.findAll()) {
            if (!other.getId().equals(exceptFenceId) && other.getName().equalsIgnoreCase(name))
                throw new IllegalArgumentException("There is already a fence called " + other.getName() + ".");
        }
        return name;
    }

    private static String validDescription(String raw) {
        String d = raw == null ? "" : raw.trim();
        if (d.length() > 500) throw new IllegalArgumentException("A fence description can be at most 500 characters.");
        return d.isEmpty() ? null : d;
    }

    private Set<String> validAreas(List<String> raw) {
        Set<String> out = new HashSet<>();
        for (String code : raw == null ? List.<String>of() : raw) {
            if (code == null || permissionCatalogue.node(code).isEmpty())
                throw new IllegalArgumentException("Unknown area: " + code);
            out.add(code);
        }
        return out;
    }

    private static Set<String> validActions(List<String> raw) {
        Set<String> out = new HashSet<>();
        for (String action : raw == null ? List.<String>of() : raw) {
            if (action == null || !PermissionCatalogue.ACTION_ORDER.contains(action))
                throw new IllegalArgumentException("Unknown action type: " + action);
            out.add(action);
        }
        return out;
    }

    private static void requireFocus(Set<String> areas, Set<String> actions) {
        if (FenceCoverage.coversEverything(areas, actions))
            throw new IllegalArgumentException("Choose the areas this fence covers, or the action types, or both. "
                    + "A fence can't cover every action in every area.");
    }

    /** Requested rules, checked: registered, fenceable, not in another fence, inside this fence's coverage, a valid scope. */
    private Map<String, String> validRules(List<RuleInput> requested, Set<String> areas, Set<String> actions,
                                           Map<String, Permission> registered, Map<String, String> otherFences) {
        Map<String, String> wanted = new LinkedHashMap<>();
        List<String> outside = new ArrayList<>();
        for (RuleInput in : requested) {
            String k = in.module() + ":" + in.action();
            if (!registered.containsKey(k)) throw new IllegalArgumentException("Unknown permission: " + k);
            if (otherFences.containsKey(k))
                throw new IllegalArgumentException(k + " is already governed by the " + otherFences.get(k) + " fence.");
            if (in.saMaxScope() != null && !SCOPES.contains(in.saMaxScope()))
                throw new IllegalArgumentException("Scope must be OWN, TEAM, ALL or empty (not allowed).");
            if (wanted.containsKey(k)) throw new IllegalArgumentException("Duplicate permission: " + k);
            PermissionCatalogue.ScopeRange range = permissionCatalogue.range(in.module(), in.action()).orElse(null);
            if (!FenceCoverage.fenceable(range))
                throw new IllegalArgumentException(label(registered.get(k)) + " only covers a person's own records, so it can't be fenced.");
            if (in.saMaxScope() != null && range != null && !range.allows(in.saMaxScope()))
                throw new IllegalArgumentException(label(registered.get(k)) + " can't be granted at " + in.saMaxScope() + ".");
            if (!FenceCoverage.allows(areas, actions, permissionCatalogue.ancestry(in.module()), in.action())) outside.add(label(registered.get(k)));
            wanted.put(k, in.saMaxScope());
        }
        if (!outside.isEmpty())
            throw new IllegalArgumentException("Outside this fence's areas or action types: " + String.join(", ", outside)
                    + ". Take them out or widen what the fence covers.");
        return wanted;
    }

    private Map<String, Permission> registered() {
        return permissionRepository.findAllWithModule().stream().collect(Collectors.toMap(this::key, Function.identity()));
    }

    /** Fenced "module:ACTION" -> the name of its fence, for every fence except {@code exceptFenceId}. */
    private Map<String, String> otherFences(Integer exceptFenceId) {
        Map<String, String> out = new HashMap<>();
        for (GovernanceFenceRule r : ruleRepository.findAllWithPermission()) {
            if (!r.getFence().getId().equals(exceptFenceId)) out.put(key(r.getPermission()), r.getFence().getName());
        }
        return out;
    }

    /** A new, unused fence code from its name: UPPER_SNAKE, at most 40 characters, "_2", "_3"... when taken. */
    /** A deleted fence's last name, read from its latest GOVERNANCE_FENCE_DELETED event (oldest first, so the latest wins); codes without one keep showing the code. */
    private Map<String, String> deletedFenceNames(Set<String> codes) {
        if (codes.isEmpty()) return Map.of();
        Map<String, String> out = new HashMap<>();
        for (GovernanceEvent e : eventRepository.findByEventTypeAndFenceCodeInOrderByCreatedAtAsc("GOVERNANCE_FENCE_DELETED", codes)) {
            if (e.getBeforeState() == null) continue;
            try {
                JsonNode name = JSON.readTree(e.getBeforeState()).get("name");
                if (name != null && name.isTextual()) out.put(e.getFenceCode(), name.asText());
            } catch (Exception ignored) {
                // An unreadable snapshot just leaves the code on show.
            }
        }
        return out;
    }

    private String newCode(String name) {
        String base = name.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (base.isEmpty()) base = "FENCE";
        if (base.length() > MAX_CODE) base = base.substring(0, MAX_CODE).replaceAll("_+$", "");
        Set<String> taken = fenceRepository.findAll().stream().map(GovernanceFence::getCode).collect(Collectors.toSet());
        String code = base;
        // A code stays in History after its fence is deleted, so a new fence never reuses one History knows.
        for (int n = 2; taken.contains(code) || eventRepository.existsByFenceCode(code); n++) {
            String suffix = "_" + n;
            code = (base.length() + suffix.length() > MAX_CODE ? base.substring(0, MAX_CODE - suffix.length()) : base) + suffix;
        }
        return code;
    }

    /**
     * Revokes every active exemption and delegation on permissions that are no longer fenced: once un-fenced they mean
     * nothing, yet they would keep protecting the holder's account and come back to life if the permission were fenced
     * again. Each revocation is recorded and the holder told. Returns the holders.
     */
    private Set<UUID> revokeGrantsFor(Collection<String> unfenced, GovernanceFence fence, User actor, String why) {
        if (unfenced.isEmpty()) return Set.of();
        String note = fence.getName() + " fence: permission no longer fenced. " + why;
        if (note.length() > HighRiskChangePolicy.MAX_REASON) note = note.substring(0, HighRiskChangePolicy.MAX_REASON);
        Set<UUID> holders = new HashSet<>();
        for (GovernanceExemption g : exemptionRepository.findAllActive()) {
            if (!unfenced.contains(g.permissionKey())) continue;
            revoke(g, actor, note);
            exemptionRepository.save(g);
            events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_EXEMPTION_REVOKED", actor.getId())
                    .target(g.getUserId()).fence(fence.getCode()).permission(g.permissionKey() + ":" + g.getMaxScope())
                    .before(Map.of("maxScope", g.getMaxScope())).reason(note));
            notificationService.send(g.getUserId(), "GOVERNANCE", "Exemption ended: " + label(g.getPermission()),
                    label(g.getPermission()) + " is no longer fenced, so your exemption for it ended. Reason: " + why, "/");
            holders.add(g.getUserId());
        }
        for (GovernanceDelegation g : delegationRepository.findAllActive()) {
            if (!unfenced.contains(g.permissionKey())) continue;
            revoke(g, actor, note);
            delegationRepository.save(g);
            events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_DELEGATION_REVOKED", actor.getId())
                    .target(g.getUserId()).fence(fence.getCode()).permission(g.permissionKey() + ":" + g.getMaxScope())
                    .before(Map.of("maxScope", g.getMaxScope())).reason(note));
            notificationService.send(g.getUserId(), "GOVERNANCE", "Delegation ended: " + label(g.getPermission()),
                    label(g.getPermission()) + " is no longer fenced, so your delegation for it ended; the usual role rules "
                            + "apply to it now. Reason: " + why, "/roles");
            holders.add(g.getUserId());
        }
        return holders;
    }

    /** Active Super Admins that fences actually restrict: everyone but the Account Owners. */
    private Set<UUID> restrictableSuperAdmins() {
        Set<UUID> ids = new HashSet<>(fences.activeSuperAdminIds());
        ids.removeAll(fences.activeOwnerIds());
        return ids;
    }

    private Set<String> ruleKeys(GovernanceFence f) {
        return f.getRules().stream().map(r -> key(r.getPermission())).collect(Collectors.toCollection(TreeSet::new));
    }

    /** The fence's own settings, for History (comparable before/after). */
    private Map<String, Object> details(GovernanceFence f) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", f.getName());
        out.put("description", f.getDescription() == null ? "" : f.getDescription());
        out.put("areas", sortedAreas(f.getAreas()).isEmpty() ? List.of("ALL_AREAS") : sortedAreas(f.getAreas()));
        out.put("actions", sortedActions(f.getActions()).isEmpty() ? List.of("ALL_ACTIONS") : sortedActions(f.getActions()));
        return out;
    }

    /** Settings and rules together: what a created or deleted fence looked like. */
    private Map<String, Object> definition(GovernanceFence f) {
        Map<String, Object> out = details(f);
        out.put("rules", snapshot(f));
        return out;
    }

    private static List<String> sortedAreas(Collection<String> areas) {
        return areas == null ? List.of() : areas.stream().sorted().toList();
    }

    private static List<String> sortedActions(Collection<String> actions) {
        return actions == null ? List.of() : actions.stream()
                .sorted(Comparator.comparingInt(PermissionCatalogue.ACTION_ORDER::indexOf)).toList();
    }

    private static AreaNode areaNode(PermissionCatalogue.Node n) {
        return new AreaNode(n.code(), n.name(), n.children().stream().map(GovernanceAdminService::areaNode).toList());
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
