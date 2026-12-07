package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.EmployeeDocument;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.EmployeeDocumentRepository;
import com.nforce.onehr.service.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Documents REVERT (documents:REVERT:ALL), for operations journaled by {@code DocumentService}:
 * <ul>
 *   <li>{@code DOCUMENT_DECISION} — a verify / reject goes back to Pending verification (decision fields cleared),
 *       so it is back in the HR review queue.</li>
 *   <li>{@code DOCUMENT_WITHDRAWN} — the withdrawn document is pending review again and current; refused once the
 *       employee has uploaded another version.</li>
 *   <li>{@code DOCUMENT_VERSION_REPLACED} — the previous version is current again and the newer one is superseded
 *       (withdrawn if it was still pending); refused once a decision was made on the newer one (revert that first)
 *       or an even newer version exists.</li>
 * </ul>
 * File bytes are never deleted. At most one version per employee and document type is current
 * ({@code ux_employee_documents_current}), so the outgoing row is always superseded and flushed before the
 * incoming one is made current. All are redoable once.
 */
@Component
@RequiredArgsConstructor
public class DocumentRevertHandler implements RevertHandler {

    public static final String DECISION = "DOCUMENT_DECISION";
    public static final String WITHDRAWN = "DOCUMENT_WITHDRAWN";
    public static final String VERSION_REPLACED = "DOCUMENT_VERSION_REPLACED";

    private static final Map<String, String> LABELS = Map.of(
            "status", "Status", "verifiedBy", "Decided by", "verifiedAt", "Decided at", "rejectionReason", "Rejection reason",
            "superseded", "Replaced", "previousSuperseded", "Previous version replaced");

    private final EmployeeDocumentRepository docRepository;
    private final AuditService auditService;

    public static Map<String, Object> decisionState(EmployeeDocument d) {
        return RevertStates.state("status", d.getStatus(), "verifiedBy", d.getVerifiedBy(),
                "verifiedAt", RevertStates.instant(d.getVerifiedAt()), "rejectionReason", d.getRejectionReason(),
                "superseded", d.isSuperseded());
    }

    public static Map<String, Object> withdrawState(EmployeeDocument d) {
        return RevertStates.state("status", d.getStatus(), "superseded", d.isSuperseded());
    }

    /** A replacement upload: the new version's status and current flag, and whether the previous one is superseded. */
    public static Map<String, Object> replaceState(EmployeeDocument newVersion, EmployeeDocument previous) {
        return RevertStates.state("status", newVersion.getStatus(), "superseded", newVersion.isSuperseded(),
                "previousSuperseded", previous == null || previous.isSuperseded());
    }

    /** The state a replacement is reverted to: the new version superseded (withdrawn if pending), the previous current. */
    public static Map<String, Object> replacedBefore(Map<String, Object> after) {
        Object status = after.get("status");
        return RevertStates.state("status", "PENDING_VERIFICATION".equals(status) ? "WITHDRAWN" : status,
                "superseded", true, "previousSuperseded", false);
    }

    @Override public String module() { return "documents"; }

    @Override public Set<String> operationTypes() { return Set.of(DECISION, WITHDRAWN, VERSION_REPLACED); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        EmployeeDocument d = load(op, lock);
        return switch (op.getOperationType()) {
            case DECISION -> decisionState(d);
            case WITHDRAWN -> withdrawState(d);
            case VERSION_REPLACED -> replaceState(d, previous(d, lock));
            default -> throw new IllegalStateException("Unsupported operation " + op.getOperationType());
        };
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        EmployeeDocument d = load(op, false);
        Map<String, Object> target = RevertStates.read(kind == RevertKind.REVERT ? op.getBeforeState() : op.getAfterState());
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        boolean revert = kind == RevertKind.REVERT;
        String name = d.getDocumentType() == null ? "The document" : d.getDocumentType().getName();
        switch (op.getOperationType()) {
            case DECISION -> notes.add(revert ? name + " is pending verification again and back in the HR review queue."
                    : "The recorded decision is applied again; it stays attributed to the person who made it.");
            case WITHDRAWN -> {
                if (revert) {
                    otherCurrent(d, null).ifPresent(o -> blockers.add("The employee has uploaded version " + o.getVersionNumber()
                            + " since. That one is current now."));
                    notes.add(name + " is pending verification again.");
                } else {
                    notes.add(name + " is withdrawn again.");
                }
            }
            case VERSION_REPLACED -> {
                EmployeeDocument prev = previous(d, false);
                if (prev == null) blockers.add("The previous version no longer exists.");
                docRepository.findFirstByPreviousVersionId(d.getId()).ifPresent(newer ->
                        blockers.add("Version " + newer.getVersionNumber() + " has been uploaded since."));
                if (revert) {
                    notes.add("Version " + (prev == null ? "?" : prev.getVersionNumber()) + " (" + statusLabel(prev == null ? null : prev.getStatus())
                            + ") is the current version again" + ("WITHDRAWN".equals(target.get("status"))
                            ? "; version " + d.getVersionNumber() + " is withdrawn from the review queue." : "."));
                } else {
                    otherCurrent(d, prev == null ? null : prev.getId()).ifPresent(o ->
                            blockers.add("Another version (" + o.getVersionNumber() + ") is current now."));
                    notes.add("Version " + d.getVersionNumber() + " is the current version again.");
                }
                notes.add("No file is deleted; every version stays in the document history.");
            }
            default -> blockers.add("Unsupported operation.");
        }
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        apply(op, ctx, RevertStates.read(op.getBeforeState()), "DOCUMENT_REVERTED");
    }

    @Override
    public void redo(RevertableOperation op, RevertContext ctx) {
        apply(op, ctx, RevertStates.read(op.getAfterState()), "DOCUMENT_REDONE");
    }

    private void apply(RevertableOperation op, RevertContext ctx, Map<String, Object> s, String auditAction) {
        EmployeeDocument d = load(op, false);
        Map<String, Object> was = currentState(op, false);
        boolean superseded = Boolean.TRUE.equals(s.get("superseded"));
        switch (op.getOperationType()) {
            case DECISION -> {
                d.setStatus(RevertStates.string(s.get("status")));
                d.setVerifiedBy(RevertStates.uuid(s.get("verifiedBy")));
                d.setVerifiedAt(RevertStates.instantOf(s.get("verifiedAt")));
                d.setRejectionReason(RevertStates.string(s.get("rejectionReason")));
                d.setSuperseded(superseded);
                docRepository.save(d);
            }
            case WITHDRAWN -> {
                d.setStatus(RevertStates.string(s.get("status")));
                d.setSuperseded(superseded);
                docRepository.saveAndFlush(d);
            }
            case VERSION_REPLACED -> {
                EmployeeDocument prev = previous(d, false);
                boolean prevSuperseded = Boolean.TRUE.equals(s.get("previousSuperseded"));
                d.setStatus(RevertStates.string(s.get("status")));
                // Supersede the outgoing version (and flush) before making the other one current.
                if (superseded) {
                    d.setSuperseded(true);
                    docRepository.saveAndFlush(d);
                    if (prev != null) { prev.setSuperseded(prevSuperseded); docRepository.saveAndFlush(prev); }
                } else {
                    if (prev != null) { prev.setSuperseded(prevSuperseded); docRepository.saveAndFlush(prev); }
                    d.setSuperseded(false);
                    docRepository.saveAndFlush(d);
                }
            }
            default -> throw new IllegalStateException("Unsupported operation " + op.getOperationType());
        }
        Map<String, Object> after = new LinkedHashMap<>(s);
        after.put("documentId", d.getId());
        after.put("document", d.getDocumentType() == null ? null : d.getDocumentType().getName());
        after.put("operationType", op.getOperationType());
        after.put("operationId", op.getId());
        after.put("reason", ctx.reason());
        String bj = RevertStates.write(was);
        String aj = RevertStates.write(after);
        UUID actorId = ctx.actor().getId();
        UUID employee = d.getEmployeeUserId();
        AuditService.afterCommit(() -> auditService.log(actorId, auditAction, employee, bj, aj));
    }

    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        Set<UUID> out = new LinkedHashSet<>();
        EmployeeDocument d = load(op, false);
        out.add(d.getEmployeeUserId());
        if (op.getActorId() != null) out.add(op.getActorId());
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/documents"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    /** The current row for the same employee and document type, other than {@code d} and {@code ignore}. */
    private Optional<EmployeeDocument> otherCurrent(EmployeeDocument d, UUID ignore) {
        if (d.getDocumentType() == null) return Optional.empty();
        return docRepository.findByEmployeeUserIdAndDocumentTypeIdAndSupersededFalse(d.getEmployeeUserId(), d.getDocumentType().getId())
                .filter(o -> !o.getId().equals(d.getId()) && !o.getId().equals(ignore));
    }

    private static String statusLabel(String status) {
        if (status == null) return "unknown";
        return switch (status) {
            case "PENDING_VERIFICATION" -> "pending verification";
            default -> status.toLowerCase(Locale.ROOT);
        };
    }

    private EmployeeDocument previous(EmployeeDocument d, boolean lock) {
        UUID prevId = d.getPreviousVersionId();
        if (prevId == null) return null;
        return (lock ? docRepository.findLockedById(prevId) : docRepository.findById(prevId)).orElse(null);
    }

    private EmployeeDocument load(RevertableOperation op, boolean lock) {
        UUID id = UUID.fromString(op.getTargetId());
        return (lock ? docRepository.findLockedById(id) : docRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The document no longer exists."));
    }
}
