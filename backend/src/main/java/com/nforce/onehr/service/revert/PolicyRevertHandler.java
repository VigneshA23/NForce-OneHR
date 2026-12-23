package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.Policy;
import com.nforce.onehr.entity.PolicyAcknowledgment;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.PolicyAcknowledgmentRepository;
import com.nforce.onehr.repository.PolicyRepository;
import com.nforce.onehr.service.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

/**
 * Policies REVERT (policies:REVERT:ALL), for operations journaled by {@code PolicyService}:
 * <ul>
 *   <li>{@code POLICY_ARCHIVED} — a deleted policy (D7: delete archives) comes back with its acknowledgments and
 *       the active flag it had; refused if another active policy now has the same title.</li>
 *   <li>{@code POLICY_EDITED} — only the metadata fields that edit changed (title, description, audience).</li>
 *   <li>{@code POLICY_VERSION_PUBLISHED} — the new version is deactivated and the previous one is current again
 *       (it keeps its original publish date); refused once an even newer version exists. Each version keeps its
 *       own acknowledgments — nothing is deleted or reset.</li>
 *   <li>{@code POLICY_DEACTIVATED} / {@code POLICY_REACTIVATED} — the active flag back.</li>
 * </ul>
 * All are redoable once. Replacing an attachment is not revertible (the previous bytes are not kept).
 */
@Component
@RequiredArgsConstructor
public class PolicyRevertHandler implements RevertHandler {

    public static final String ARCHIVED = "POLICY_ARCHIVED";
    public static final String EDITED = "POLICY_EDITED";
    public static final String VERSION_PUBLISHED = "POLICY_VERSION_PUBLISHED";
    public static final String DEACTIVATED = "POLICY_DEACTIVATED";
    public static final String REACTIVATED = "POLICY_REACTIVATED";

    private static final Map<String, String> LABELS = Map.of(
            "title", "Title", "description", "Description", "audience", "Audience", "active", "Active",
            "archived", "Deleted", "previousActive", "Previous version active");

    private final PolicyRepository policyRepository;
    private final PolicyAcknowledgmentRepository ackRepository;
    private final AuditService auditService;

    /** The revertible metadata of a policy. */
    public static Map<String, Object> metadata(Policy p) {
        return RevertStates.state("title", p.getTitle(), "description", p.getDescription(), "audience", p.getAudience());
    }

    public static Map<String, Object> archiveState(Policy p) {
        return RevertStates.state("archived", p.getArchivedAt() != null, "active", p.isActive());
    }

    /** A version publish: the new version's active flag and the previous version's. */
    public static Map<String, Object> versionState(Policy newVersion, Policy previous) {
        return RevertStates.state("active", newVersion.isActive(), "previousActive", previous != null && previous.isActive());
    }

    @Override public String module() { return "policies"; }

    @Override public Set<String> operationTypes() { return Set.of(ARCHIVED, EDITED, VERSION_PUBLISHED, DEACTIVATED, REACTIVATED); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        Policy p = load(op, lock);
        return switch (op.getOperationType()) {
            case ARCHIVED -> archiveState(p);
            case EDITED -> {
                Map<String, Object> all = metadata(p);
                Map<String, Object> out = new LinkedHashMap<>();
                for (String k : RevertStates.read(op.getAfterState()).keySet()) out.put(k, all.get(k));
                yield out;
            }
            case VERSION_PUBLISHED -> versionState(p, previous(p, lock));
            case DEACTIVATED, REACTIVATED -> RevertStates.state("active", p.isActive());
            default -> throw new IllegalStateException("Unsupported operation " + op.getOperationType());
        };
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        Policy p = load(op, false);
        Map<String, Object> target = RevertStates.read(kind == RevertKind.REVERT ? op.getBeforeState() : op.getAfterState());
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        boolean revert = kind == RevertKind.REVERT;
        switch (op.getOperationType()) {
            case ARCHIVED -> {
                if (revert) {
                    if (Boolean.TRUE.equals(target.get("active"))) titleClash(p, Set.of(p.getId())).ifPresent(blockers::add);
                    notes.add("The policy is restored with all its acknowledgments"
                            + (Boolean.TRUE.equals(target.get("active")) ? " and is active again." : " (it was inactive)."));
                } else {
                    notes.add("The policy is deleted (archived) again; its acknowledgments are kept.");
                }
            }
            case EDITED -> {
                archivedBlocker(p).ifPresent(blockers::add);
                if (target.containsKey("title") && p.isActive())
                    titleClash(p.getId(), RevertStates.string(target.get("title")), Set.of(p.getId())).ifPresent(blockers::add);
                notes.add("Only the fields this edit changed are " + (revert ? "restored" : "set again")
                        + "; acknowledgments are not affected.");
            }
            case VERSION_PUBLISHED -> {
                archivedBlocker(p).ifPresent(blockers::add);
                Policy prev = previous(p, false);
                if (prev == null) blockers.add("The previous version no longer exists.");
                else if (prev.getArchivedAt() != null) blockers.add("The previous version has been deleted.");
                policyRepository.findByPreviousVersionId(p.getId()).ifPresent(newer ->
                        blockers.add("A newer version (" + newer.getVersion() + ") has been published since. Revert that one first."));
                if (revert) {
                    if (prev != null && Boolean.TRUE.equals(target.get("previousActive")))
                        titleClash(prev, Set.of(p.getId(), prev.getId())).ifPresent(blockers::add);
                    notes.add("Version " + p.getVersion() + " is withdrawn and "
                            + (prev == null ? "the previous version" : "version " + prev.getVersion())
                            + (Boolean.TRUE.equals(target.get("previousActive")) ? " is the current version again, with its original publish date." : " stays inactive (it was inactive)."));
                    notes.add("Each version keeps its own acknowledgments; nothing is deleted or reset.");
                } else {
                    notes.add("Version " + p.getVersion() + " is the current version again; its acknowledgments are kept.");
                }
            }
            case DEACTIVATED, REACTIVATED -> {
                archivedBlocker(p).ifPresent(blockers::add);
                notes.add(Boolean.TRUE.equals(target.get("active")) ? "The policy is active again and visible to its audience."
                        : "The policy is deactivated and hidden from employees.");
            }
            default -> blockers.add("Unsupported operation.");
        }
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        apply(op, ctx, RevertStates.read(op.getBeforeState()), "POLICY_REVERTED");
    }

    @Override
    public void redo(RevertableOperation op, RevertContext ctx) {
        apply(op, ctx, RevertStates.read(op.getAfterState()), "POLICY_REDONE");
    }

    private void apply(RevertableOperation op, RevertContext ctx, Map<String, Object> s, String auditAction) {
        Policy p = load(op, false);
        Map<String, Object> was = currentState(op, false);
        switch (op.getOperationType()) {
            case ARCHIVED -> {
                if (Boolean.TRUE.equals(s.get("archived"))) {
                    p.setArchivedAt(ctx.at() == null ? Instant.now() : ctx.at());
                    p.setArchivedBy(ctx.actor().getId());
                    p.setArchiveReason(ctx.reason());
                } else {
                    p.setArchivedAt(null);
                    p.setArchivedBy(null);
                    p.setArchiveReason(null);
                }
                p.setActive(Boolean.TRUE.equals(s.get("active")));
            }
            case EDITED -> {
                if (s.containsKey("title")) p.setTitle(RevertStates.string(s.get("title")));
                if (s.containsKey("description")) p.setDescription(RevertStates.string(s.get("description")));
                if (s.containsKey("audience")) p.setAudience(RevertStates.string(s.get("audience")));
            }
            case VERSION_PUBLISHED -> {
                Policy prev = previous(p, false);
                // Deactivate before activating, so at no point are both versions current.
                boolean newActive = Boolean.TRUE.equals(s.get("active"));
                boolean prevActive = Boolean.TRUE.equals(s.get("previousActive"));
                if (!newActive) { p.setActive(false); policyRepository.saveAndFlush(p); }
                if (prev != null) { prev.setActive(prevActive); policyRepository.saveAndFlush(prev); }
                if (newActive) p.setActive(true);
            }
            case DEACTIVATED, REACTIVATED -> p.setActive(Boolean.TRUE.equals(s.get("active")));
            default -> throw new IllegalStateException("Unsupported operation " + op.getOperationType());
        }
        policyRepository.save(p);
        Map<String, Object> after = new LinkedHashMap<>(s);
        after.put("policyId", p.getId());
        after.put("title", p.getTitle());
        after.put("operationType", op.getOperationType());
        after.put("operationId", op.getId());
        after.put("reason", ctx.reason());
        String bj = RevertStates.write(was);
        String aj = RevertStates.write(after);
        UUID actorId = ctx.actor().getId();
        AuditService.afterCommit(() -> auditService.log(actorId, auditAction, null, bj, aj));
    }

    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        Set<UUID> out = new LinkedHashSet<>();
        if (op.getActorId() != null) out.add(op.getActorId());
        Policy p = load(op, false);
        if (p.getPublishedBy() != null) out.add(p.getPublishedBy());
        if (VERSION_PUBLISHED.equals(op.getOperationType())) {
            // The current version changes: tell everyone it applies to, once each — those with an
            // acknowledgment row on the version that is current after this action.
            Policy current = kind == RevertKind.REVERT ? previous(p, false) : p;
            if (current != null) {
                if (current.getPublishedBy() != null) out.add(current.getPublishedBy());
                ackRepository.findByPolicyIdOrderByAcknowledgedAtDesc(current.getId()).stream()
                        .map(PolicyAcknowledgment::getEmployeeUserId).forEach(out::add);
            }
        }
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/my-documents?tab=policies"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    private Optional<String> archivedBlocker(Policy p) {
        return p.getArchivedAt() == null ? Optional.empty()
                : Optional.of("The policy has been deleted since. Restore it first.");
    }

    private Optional<String> titleClash(Policy p, Set<Long> ignore) {
        return titleClash(p.getId(), p.getTitle(), ignore);
    }

    /** Another active, non-archived policy with that title (publishing a same-titled policy retires the older one). */
    private Optional<String> titleClash(Long id, String title, Set<Long> ignore) {
        if (title == null) return Optional.empty();
        return policyRepository.findByTitleOrderByPublishedAtDesc(title).stream()
                .filter(o -> !ignore.contains(o.getId()) && o.isActive() && o.getArchivedAt() == null)
                .findFirst()
                .map(o -> "Another active policy is titled \"" + title + "\" (version " + o.getVersion()
                        + "). Deactivate it first, or the two would both be current.");
    }

    private Policy previous(Policy p, boolean lock) {
        Long prevId = p.getPreviousVersionId();
        if (prevId == null) return null;
        return (lock ? policyRepository.findLockedById(prevId) : policyRepository.findById(prevId)).orElse(null);
    }

    private Policy load(RevertableOperation op, boolean lock) {
        Long id = Long.valueOf(op.getTargetId());
        return (lock ? policyRepository.findLockedById(id) : policyRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The policy no longer exists."));
    }
}
