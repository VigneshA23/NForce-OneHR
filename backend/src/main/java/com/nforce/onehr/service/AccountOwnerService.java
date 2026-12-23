package com.nforce.onehr.service;

import com.nforce.onehr.entity.AccountOwner;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.exception.GovernanceBoundaryException;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException.Item;
import com.nforce.onehr.repository.AccountOwnerRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.ForceLogoutBroadcaster;
import com.nforce.onehr.security.GovernanceFenceService;
import com.nforce.onehr.security.HighRiskChangePolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * Account Owners (V346): one or two people per organisation who control the security boundary for Super
 * Admins. Owner status is held in {@code account_owners}, never in a role, so the Roles & Permissions screens
 * can't hand it out. Only an existing owner can nominate or remove an owner; there are never more than two,
 * and the last one can't be removed (an owner may step down only while another owner remains). The first
 * owner is created at start-up by AccountOwnerBootstrapRunner — there is no HTTP path to it.
 */
@Service
@RequiredArgsConstructor
public class AccountOwnerService {

    public static final int MAX_OWNERS = 2;

    private final AccountOwnerRepository ownerRepository;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final GovernanceEventRecorder events;
    private final NotificationService notificationService;
    private final GovernanceFenceService fences;
    private final ForceLogoutBroadcaster broadcaster;

    public record OwnerView(UUID userId, String name, String email, int slot, UUID nominatedBy, String nominatedByName,
                            Instant nominatedAt, String nominationReason, boolean you) {}

    @Transactional(readOnly = true)
    public List<OwnerView> listOwners(String actorEmail) {
        User actor = requireOwner(actorEmail);
        return ownerRepository.findActive().stream().map(o -> view(o, actor.getId())).toList();
    }

    /** Ids of every active Account Owner (for notifications). */
    @Transactional(readOnly = true)
    public List<UUID> activeOwnerIds() {
        return ownerRepository.findActive().stream().map(AccountOwner::getUserId).toList();
    }

    /** Whether any Account Owner exists (a signed-in user may ask; it tells them nothing else). */
    @Transactional(readOnly = true)
    public boolean ownersConfigured() {
        return !ownerRepository.findActive().isEmpty();
    }

    @Transactional
    public OwnerView nominate(UUID userId, String reason, Boolean confirmHighRisk, String actorEmail) {
        User actor = requireOwner(actorEmail);
        User nominee = userRepository.findById(userId).filter(u -> u.getDeletedAt() == null)
                .orElseThrow(() -> new NoSuchElementException("User not found"));
        String why = confirm(confirmHighRisk, reason, "ACCOUNT_OWNER_ADD:" + userId, "Make " + nameOf(nominee) + " an Account Owner");

        if (nominee.getId().equals(actor.getId()))
            throw new IllegalStateException("You are already an Account Owner.");
        if (!nominee.isActive())
            throw new IllegalArgumentException("Only an active user can be an Account Owner.");
        if (employeeRepository.findExitedAt(nominee.getId()) != null)
            throw new IllegalArgumentException("An ex-employee can't be an Account Owner.");

        List<AccountOwner> active = ownerRepository.findActiveForUpdate();
        if (active.stream().anyMatch(o -> o.getUserId().equals(nominee.getId())))
            throw new IllegalStateException(nameOf(nominee) + " is already an Account Owner.");
        if (active.size() >= MAX_OWNERS)
            throw new IllegalStateException("There can be at most " + MAX_OWNERS + " Account Owners. Remove one first.");
        short slot = (short) (active.stream().anyMatch(o -> o.getSlot() == 1) ? 2 : 1);

        AccountOwner saved = ownerRepository.save(AccountOwner.builder()
                .userId(nominee.getId()).slot(slot).nominatedBy(actor.getId()).nominationReason(why).build());
        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_OWNER_ADDED", actor.getId())
                .target(nominee.getId())
                .before(Map.of("owners", ownerIds(active)))
                .after(Map.of("owners", append(ownerIds(active), nominee.getId()), "slot", (int) slot))
                .reason(why));
        notificationService.send(nominee.getId(), "GOVERNANCE", "You are now an Account Owner",
                nameOf(actor) + " made you an Account Owner. You now control which high-risk modules Super Admins can use.",
                "/governance");
        notifyOtherOwners(active, actor.getId(), "Account Owner added",
                nameOf(actor) + " made " + nameOf(nominee) + " an Account Owner. Reason: " + why);
        refreshAfterCommit(nominee.getId());
        return view(saved, actor.getId());
    }

    @Transactional
    public void remove(UUID userId, String reason, Boolean confirmHighRisk, String actorEmail) {
        User actor = requireOwner(actorEmail);
        List<AccountOwner> active = ownerRepository.findActiveForUpdate();
        AccountOwner target = active.stream().filter(o -> o.getUserId().equals(userId)).findFirst()
                .orElseThrow(() -> new NoSuchElementException("That user is not an Account Owner."));
        User targetUser = userRepository.findById(userId).orElse(null);
        String why = confirm(confirmHighRisk, reason, "ACCOUNT_OWNER_REMOVE:" + userId,
                "Remove " + (targetUser == null ? "this user" : nameOf(targetUser)) + " as Account Owner");

        // Never leave the organisation without an owner who can still act. Counting only owners whose
        // account is active means a deactivated co-owner doesn't count as "another owner".
        boolean anotherUsableOwner = ownerRepository.findActiveWithActiveUser().stream()
                .anyMatch(o -> !o.getUserId().equals(userId));
        if (!anotherUsableOwner) {
            throw new IllegalStateException(userId.equals(actor.getId())
                    ? "You are the only Account Owner. Nominate another owner before stepping down."
                    : "Cannot remove the last Account Owner.");
        }

        target.setRevokedAt(Instant.now());
        target.setRevokedBy(actor.getId());
        target.setRevokeReason(why);
        ownerRepository.save(target);
        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_OWNER_REMOVED", actor.getId())
                .target(userId)
                .before(Map.of("owners", ownerIds(active)))
                .after(Map.of("owners", ownerIds(active).stream().filter(id -> !id.equals(userId.toString())).toList()))
                .reason(why));
        if (!userId.equals(actor.getId())) {
            notificationService.send(userId, "GOVERNANCE", "You are no longer an Account Owner",
                    nameOf(actor) + " removed you as Account Owner. Reason: " + why, "/");
        }
        notifyOtherOwners(active.stream().filter(o -> !o.getUserId().equals(userId)).toList(), actor.getId(),
                "Account Owner removed", nameOf(actor) + " removed " + (targetUser == null ? "an owner" : nameOf(targetUser))
                        + " as Account Owner. Reason: " + why);
        refreshAfterCommit(userId);
    }

    /**
     * Start-up bootstrap only (AccountOwnerBootstrapRunner): makes {@code user} the first owner when there is no
     * active owner at all. Returns false, changing nothing, in every other case.
     */
    @Transactional
    public boolean bootstrap(User user) {
        List<AccountOwner> active = ownerRepository.findActiveForUpdate();
        if (!active.isEmpty()) return false;
        ownerRepository.save(AccountOwner.builder().userId(user.getId()).slot((short) 1)
                .nominationReason("Bootstrap: first Account Owner set at start-up").build());
        events.applied(GovernanceEventRecorder.Change.of("GOVERNANCE_OWNER_BOOTSTRAPPED", null)
                .target(user.getId())
                .after(Map.of("owners", List.of(user.getId().toString())))
                .reason("First Account Owner set at start-up (ONEHR_BOOTSTRAP_ACCOUNT_OWNER_EMAIL)"));
        notificationService.send(user.getId(), "GOVERNANCE", "You are the Account Owner",
                "You were set as the organisation's first Account Owner. Nominate a second owner so access can't be lost.",
                "/governance");
        fences.invalidate();
        return true;
    }

    /** The actor, who must be an active Account Owner; otherwise 403 (the endpoint is already owner-gated). */
    User requireOwner(String actorEmail) {
        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + actorEmail));
        if (!ownerRepository.isActiveOwner(actor.getId()))
            throw new GovernanceBoundaryException("Only an Account Owner can do this.");
        return actor;
    }

    private String confirm(Boolean confirmHighRisk, String reason, String key, String label) {
        // Every owner change is high-risk: always needs explicit confirmation and a reason.
        HighRiskChangePolicy.requireConfirmed(List.of(new Item(key, label, "GOVERNANCE")), confirmHighRisk, reason);
        return HighRiskChangePolicy.validateReason(reason);
    }

    /**
     * Owner status changes what the person may do (the Governance page, and fences no longer / again apply to them):
     * drop the fence cache and, once committed, refresh their open tabs.
     */
    private void refreshAfterCommit(UUID userId) {
        fences.invalidate();
        AuditService.afterCommit(() -> {
            fences.invalidate();
            broadcaster.permissionsChanged(Set.of(userId));
        });
    }

    private void notifyOtherOwners(List<AccountOwner> owners, UUID except, String title, String message) {
        owners.stream().map(AccountOwner::getUserId).filter(id -> !id.equals(except)).distinct()
                .forEach(id -> notificationService.send(id, "GOVERNANCE", title, message, "/governance"));
    }

    private OwnerView view(AccountOwner o, UUID actorId) {
        User u = userRepository.findById(o.getUserId()).orElse(null);
        String nominatedByName = o.getNominatedBy() == null ? "System (start-up)"
                : userRepository.findById(o.getNominatedBy()).map(this::nameOf).orElse("Unknown");
        return new OwnerView(o.getUserId(), u == null ? "Unknown" : nameOf(u), u == null ? null : u.getEmail(), o.getSlot(),
                o.getNominatedBy(), nominatedByName, o.getNominatedAt(), o.getNominationReason(), o.getUserId().equals(actorId));
    }

    String nameOf(User u) {
        return employeeRepository.findById(u.getId()).map(Employee::getFullName).filter(n -> !n.isBlank()).orElse(u.getEmail());
    }

    private static List<String> ownerIds(List<AccountOwner> owners) {
        return owners.stream().map(o -> o.getUserId().toString()).toList();
    }

    private static List<String> append(List<String> list, UUID id) {
        List<String> out = new ArrayList<>(list);
        out.add(id.toString());
        return out;
    }
}
