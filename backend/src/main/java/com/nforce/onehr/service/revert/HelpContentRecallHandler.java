package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.HelpContent;
import com.nforce.onehr.entity.HelpContentApproval;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.HelpContentApprovalRepository;
import com.nforce.onehr.repository.HelpContentRepository;
import com.nforce.onehr.service.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Approvals REVERT (approvals:REVERT:ALL) of an Approval Center decision on an FAQ / guide: the approval attempt goes
 * back to Pending and the content back to "pending approval", in its approver's queue again (a rejection's reason is
 * cleared). Once the approved content has been published, or a rejected one edited and submitted again, the content's
 * status is no longer the one the decision left and the shared state check refuses the recall. Not redoable.
 */
@Component
@RequiredArgsConstructor
public class HelpContentRecallHandler implements RevertHandler {

    public static final String HELP_CONTENT_DECISION = "HELP_CONTENT_DECISION";

    private static final Map<String, String> LABELS = Map.of("status", "Approval status", "decidedAt", "Decided at",
            "rejectionReason", "Rejection reason", "contentStatus", "Content status",
            "contentRejectionReason", "Content rejection note");

    private final HelpContentApprovalRepository approvalRepository;
    private final HelpContentRepository contentRepository;
    private final AuditService auditService;

    /** The journaled picture of an approval attempt and its content's lifecycle fields. */
    public static Map<String, Object> state(HelpContentApproval a, HelpContent c) {
        return RevertStates.state("status", a.getStatus(), "decidedAt", RevertStates.instant(a.getDecidedAt()),
                "rejectionReason", a.getRejectionReason(), "contentStatus", c.getStatus(),
                "contentRejectionReason", c.getRejectionReason());
    }

    @Override public String module() { return "approvals"; }

    @Override public Set<String> operationTypes() { return Set.of(HELP_CONTENT_DECISION); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        HelpContentApproval a = attempt(op, lock);
        return state(a, content(a));
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        HelpContentApproval a = attempt(op, false);
        List<String> blockers = new ArrayList<>();
        approvalRepository.findByContentIdAndStatus(a.getContentId(), "PENDING")
                .filter(other -> !other.getId().equals(a.getId()))
                .ifPresent(other -> blockers.add("This content has been submitted for approval again. Decide that request instead."));
        List<String> notes = new ArrayList<>();
        notes.add("The content goes back to its approver's queue as pending approval.");
        if ("APPROVED".equals(current.get("status"))) notes.add("It can't be published until it is approved again.");
        return new RevertAssessment(blockers, notes, RevertStates.read(op.getBeforeState()));
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        HelpContentApproval a = attempt(op, false);
        HelpContent c = content(a);
        Map<String, Object> before = RevertStates.read(op.getBeforeState());
        String was = a.getStatus();
        a.setStatus(RevertStates.string(before.get("status")));
        a.setDecidedAt(RevertStates.instantOf(before.get("decidedAt")));
        a.setRejectionReason(RevertStates.string(before.get("rejectionReason")));
        approvalRepository.save(a);
        c.setStatus(RevertStates.string(before.get("contentStatus")));
        c.setRejectionReason(RevertStates.string(before.get("contentRejectionReason")));
        c.setUpdatedBy(ctx.actor().getId());
        contentRepository.save(c);
        ApprovalRecallHandler.auditRecall(auditService, ctx, "HELP_CONTENT_DECISION_RECALLED", a.getSubmittedBy(), a.getId(), was, a.getStatus());
    }

    /** The author, the original decider and the assigned approver (who decides it again). */
    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        Set<UUID> out = new LinkedHashSet<>();
        if (op.getSubjectUserId() != null) out.add(op.getSubjectUserId());
        if (op.getActorId() != null) out.add(op.getActorId());
        out.add(attempt(op, false).getApproverId());
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/help"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    private HelpContentApproval attempt(RevertableOperation op, boolean lock) {
        UUID id = UUID.fromString(op.getTargetId());
        return (lock ? approvalRepository.findLockedById(id) : approvalRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The approval request no longer exists."));
    }

    private HelpContent content(HelpContentApproval a) {
        return contentRepository.findById(a.getContentId())
                .orElseThrow(() -> new NoSuchElementException("The FAQ / guide no longer exists."));
    }
}
