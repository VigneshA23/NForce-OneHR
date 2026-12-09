package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.AssetRequest;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.AssetRequestRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.service.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Approvals REVERT (approvals:REVERT:ALL) of an Approval Center decision on an asset request: an approved or rejected
 * request goes back to Pending, in its approver's queue again. Once HR has fulfilled the request (an asset was handed
 * over) its status is no longer the one the decision left, so the recall is refused by the shared state check.
 * Not redoable: the request is decided again.
 */
@Component
@RequiredArgsConstructor
public class AssetRequestRecallHandler implements RevertHandler {

    public static final String ASSET_REQUEST_DECISION = "ASSET_REQUEST_DECISION";

    private static final Map<String, String> LABELS = Map.of("status", "Status", "managerDecidedBy", "Decided by",
            "managerDecidedAt", "Decided at", "rejectionReason", "Rejection reason");

    private final AssetRequestRepository requestRepository;
    private final EmployeeManagerHistoryRepository managerHistory;
    private final AuditService auditService;

    /** The journaled picture of a request's decision fields. */
    public static Map<String, Object> state(AssetRequest r) {
        return RevertStates.state("status", r.getStatus(), "managerDecidedBy", r.getManagerDecidedBy(),
                "managerDecidedAt", RevertStates.instant(r.getManagerDecidedAt()), "rejectionReason", r.getRejectionReason());
    }

    @Override public String module() { return "approvals"; }

    @Override public Set<String> operationTypes() { return Set.of(ASSET_REQUEST_DECISION); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        return state(load(op, lock));
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        Map<String, Object> target = RevertStates.read(op.getBeforeState());
        List<String> notes = new ArrayList<>();
        notes.add("The request goes back to its approver's queue.");
        if ("APPROVED".equals(current.get("status")))
            notes.add("HR can no longer fulfil it until it is approved again.");
        return new RevertAssessment(List.of(), notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        AssetRequest r = load(op, false);
        Map<String, Object> before = RevertStates.read(op.getBeforeState());
        String was = r.getStatus();
        r.setStatus(RevertStates.string(before.get("status")));
        r.setManagerDecidedBy(RevertStates.uuid(before.get("managerDecidedBy")));
        r.setManagerDecidedAt(RevertStates.instantOf(before.get("managerDecidedAt")));
        r.setRejectionReason(RevertStates.string(before.get("rejectionReason")));
        requestRepository.save(r);
        ApprovalRecallHandler.auditRecall(auditService, ctx, "ASSET_REQUEST_RECALLED", r.getEmployeeUserId(), r.getId(), was, r.getStatus());
    }

    /** The employee, the original decider and the employee's current manager (who decides it again). */
    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        Set<UUID> out = new LinkedHashSet<>();
        if (op.getSubjectUserId() != null) {
            out.add(op.getSubjectUserId());
            managerHistory.findByEmployeeUserIdAndEffectiveToIsNull(op.getSubjectUserId())
                    .map(EmployeeManagerHistory::getManagerUserId).ifPresent(out::add);
        }
        if (op.getActorId() != null) out.add(op.getActorId());
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/assets"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    private AssetRequest load(RevertableOperation op, boolean lock) {
        Long id = Long.valueOf(op.getTargetId());
        return (lock ? requestRepository.findLockedById(id) : requestRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The asset request no longer exists."));
    }
}
