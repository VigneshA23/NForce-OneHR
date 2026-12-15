package com.nforce.onehr.service;

import com.nforce.onehr.entity.AccountOwner;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.exception.GovernanceBoundaryException;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException.Item;
import com.nforce.onehr.repository.AccountOwnerRepository;
import com.nforce.onehr.security.GovernanceFenceService;
import com.nforce.onehr.security.HighRiskChangePolicy;
import com.nforce.onehr.security.ScopeCoverage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * The Account Owner rules that ordinary administration paths (Roles & Permissions, User Management) must
 * respect (V346, phase G2). The permission arithmetic itself — what an actor may grant or manage — lives in
 * {@code EffectivePermissionService#assertCanAdminister}; this class adds what surrounds it:
 * <ul>
 *   <li>a refusal at the governance boundary is recorded (REJECTED event + audit) even though the caller rolls back;</li>
 *   <li>Account Owner accounts, and accounts holding an exemption or delegation, can be managed only by an
 *       Account Owner — otherwise a Super Admin could reset such an account's password and inherit its standing;</li>
 *   <li>the last usable Account Owner can never be deactivated or deleted;</li>
 *   <li>high-risk access changes need {@code confirmHighRisk} and a reason (428 otherwise), and once applied are
 *       audited as such and reported to every Account Owner.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class GovernanceGuard {

    public static final String BOUNDARY_REJECTED = "GOVERNANCE_BOUNDARY_REJECTED";
    public static final String HIGH_RISK_AUDIT = "ROLE_HIGH_RISK_CHANGE";

    private final GovernanceFenceService fences;
    private final HighRiskChangePolicy highRiskChangePolicy;
    private final GovernanceEventRecorder events;
    private final AccountOwnerRepository ownerRepository;
    private final AccountOwnerService accountOwnerService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    /** Records a refusal at the governance boundary in its own transaction, so it survives the caller's rollback. */
    public void recordRejection(User actor, UUID targetUserId, Integer targetRoleId, GovernanceBoundaryException e) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("refused", e.getMessage());
        if (!e.getAuthorities().isEmpty()) after.put("authorities", e.getAuthorities());
        String permission = e.getAuthorities().size() == 1 ? e.getAuthorities().get(0) : null;
        events.rejected(GovernanceEventRecorder.Change.of(BOUNDARY_REJECTED, actor.getId())
                .target(targetUserId).role(targetRoleId).permission(permission).after(after));
    }

    /**
     * Only an Account Owner may manage an account with governance standing (an owner, or a holder of an active
     * exemption or delegation). Acting on your own account is left to each path's own self rules.
     */
    public void assertMayManageAccount(User actor, User target, String verb) {
        if (target == null || actor.getId().equals(target.getId())) return;
        if (!fences.holdsGovernanceStanding(target.getId()) || fences.isOwner(actor.getId())) return;
        GovernanceBoundaryException e = new GovernanceBoundaryException("This account is protected by Account Owner governance "
                + "(an Account Owner, or someone holding an exemption or delegation). Only an Account Owner can " + verb + " it.");
        recordRejection(actor, target.getId(), null, e);
        throw e;
    }

    /** The last usable Account Owner can't be deactivated or deleted — someone must always hold governance. */
    public void assertNotLastOwner(User target, String verb) {
        if (!fences.isOwner(target.getId())) return;
        boolean anotherUsableOwner = ownerRepository.findActiveWithActiveUser().stream()
                .anyMatch(o -> !o.getUserId().equals(target.getId()));
        if (!anotherUsableOwner)
            throw new IllegalStateException("Cannot " + verb + " the only Account Owner. Nominate another Account Owner first.");
    }

    /**
     * The high-risk items among {@code changedAuthorities} (plus the Super Admin role itself when it is gained or
     * lost). Non-empty means the request must be confirmed with a reason, else 428 and nothing is written.
     */
    public List<Item> requireConfirmation(Collection<String> changedAuthorities, boolean superAdminChanged,
                                          Boolean confirmHighRisk, String reason) {
        List<Item> items = new ArrayList<>();
        if (superAdminChanged) items.add(new Item(GovernanceFenceService.SUPER_ADMIN, "Super Admin role", GovernanceFenceService.SUPER_ADMIN));
        items.addAll(highRiskChangePolicy.classify(widestPerPermission(changedAuthorities)));
        HighRiskChangePolicy.requireConfirmed(items, confirmHighRisk, reason);
        return items;
    }

    /**
     * A confirmed high-risk change went through: a ROLE_HIGH_RISK_CHANGE audit entry once the transaction commits
     * (so a change that later fails leaves no "success" record) and a notice to every other Account Owner.
     */
    public void highRiskApplied(User actor, UUID targetUserId, Integer targetRoleId, String what, List<Item> items, String reason) {
        if (items == null || items.isEmpty()) return;
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("change", what);
        if (targetRoleId != null) after.put("roleId", targetRoleId);
        after.put("items", items.stream().map(Item::key).toList());
        after.put("reason", reason == null ? null : reason.trim());
        after.put("highRisk", true);
        String json = auditSnapshot.toJson(after);
        UUID actorId = actor.getId();
        AuditService.afterCommit(() -> auditService.log(actorId, HIGH_RISK_AUDIT, targetUserId, null, json));
        String message = accountOwnerService.nameOf(actor) + ": " + what + ". Reason: " + (reason == null ? "" : reason.trim());
        for (AccountOwner owner : ownerRepository.findActive()) {
            if (owner.getUserId().equals(actorId)) continue;
            notificationService.send(owner.getUserId(), "GOVERNANCE", "High-risk access change", message, "/governance");
        }
    }

    /**
     * One authority per "module:ACTION" — the widest scope among those given. A cascaded coverage set lists every
     * scope an ALL grant implies (OWN, TEAM, DEPARTMENT, ...); confirming a change should list the permission once.
     */
    static List<String> widestPerPermission(Collection<String> authorities) {
        Map<String, String> widest = new TreeMap<>();
        for (String a : authorities) {
            int cut = a.lastIndexOf(':');
            if (cut < 0) { widest.putIfAbsent(a, a); continue; }
            String key = a.substring(0, cut);
            String scope = a.substring(cut + 1);
            String held = widest.get(key);
            if (held == null || ScopeCoverage.coverage(scope).size() > ScopeCoverage.coverage(held.substring(held.lastIndexOf(':') + 1)).size())
                widest.put(key, a);
        }
        return new ArrayList<>(widest.values());
    }

    /** Authorities in exactly one of the two sets — what a change actually added or removed. */
    public static Set<String> changed(Collection<String> before, Collection<String> after) {
        Set<String> changed = new TreeSet<>(before);
        changed.addAll(after);
        Set<String> unchanged = new HashSet<>(before);
        unchanged.retainAll(after);
        changed.removeAll(unchanged);
        return changed;
    }
}
