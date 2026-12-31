package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.LeaveCancellation;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.LeaveCancellationRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.CompOffService;
import com.nforce.onehr.service.LeaveCancellationService;
import com.nforce.onehr.service.LeaveOverlap;
import com.nforce.onehr.service.LeavePayrollLocks;
import com.nforce.onehr.service.LeaveService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Approvals REVERT (approvals:REVERT:ALL) of an approver's decision on a request to cancel approved leave: the
 * cancellation goes back to Pending, in the approver's queue again. Recalling an approval also undoes it — the leave
 * gets back the dates it had and its cancelled days are charged to the balance again
 * ({@link LeaveCancellationService#recallDecision}). Refused when payroll already covers the cancelled days, for a
 * Comp-Off leave (its credits were given back and may have expired or been used), and when another leave now covers
 * the freed dates. Not redoable: the cancellation is decided again.
 */
@Component
@RequiredArgsConstructor
public class LeaveCancellationRecallHandler implements RevertHandler {

    public static final String LEAVE_CANCELLATION_DECISION = "LEAVE_CANCELLATION_DECISION";

    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("status", "Cancellation status"), Map.entry("decidedBy", "Decided by"), Map.entry("decidedAt", "Decided at"),
            Map.entry("decisionReason", "Decision note"), Map.entry("days", "Days to cancel"), Map.entry("payrollFlag", "Payroll"),
            Map.entry("leaveStatus", "Leave status"), Map.entry("startDate", "Leave start"), Map.entry("endDate", "Leave end"),
            Map.entry("totalDays", "Leave days"), Map.entry("startSession", "First-day session"),
            Map.entry("endSession", "Last-day session"), Map.entry("dayCounts", "Charged days"));

    private final LeaveCancellationRepository cancellationRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final LeaveCancellationService cancellationService;
    private final LeaveService leaveService;
    private final LeavePayrollLocks payrollLocks;
    private final AuditService auditService;

    @Override public String module() { return "approvals"; }

    @Override public Set<String> operationTypes() { return Set.of(LEAVE_CANCELLATION_DECISION); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        LeaveCancellation c = cancellation(op, lock);
        return LeaveCancellationService.revertState(c, leave(c, lock));
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        LeaveCancellation c = cancellation(op, false);
        LeaveRequest r = leave(c, false);
        Map<String, Object> before = RevertStates.read(op.getBeforeState());
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        cancellationRepository.findByLeaveRequestIdAndStatus(r.getId(), LeaveCancellation.PENDING)
                .filter(other -> !other.getId().equals(c.getId()))
                .ifPresent(other -> blockers.add("Another cancellation of this leave is waiting for approval. Decide it first."));
        if (LeaveCancellation.APPROVED.equals(c.getStatus())) {
            if (CompOffService.isCompOffType(r.getLeaveType()))
                blockers.add("A Comp-Off leave's cancellation can't be recalled: its credits were given back and may since have been used or expired.");
            if (LeaveCancellation.PAYROLL_ARREARS.equals(c.getPayrollFlag()) || LeaveCancellation.PAYROLL_REVIEW.equals(c.getPayrollFlag()))
                blockers.add("Payroll has already been adjusted for the cancelled days" + (c.getPayrollNote() == null ? "." : ": " + c.getPayrollNote()));
            List<String> locked = payrollLocks.lockedCycles(r.getEmployeeUserId(), c.getCancelFrom(), c.getCancelTo());
            if (!locked.isEmpty())
                blockers.add(LeavePayrollLocks.describe(locked) + ", so this cancellation can't go back to Pending.");
            if (before.get("dayCounts") == null)
                blockers.add("This leave has no recorded day counts, so its cancelled days can't be charged again.");
            for (LeaveRequest other : leaveRequestRepository.findActiveInRange(r.getEmployeeUserId(), Set.of("PENDING", "APPROVED"),
                    c.getCancelFrom(), c.getCancelTo())) {
                // Opposite halves of a shared date don't clash (e.g. two requests raised when the balance ran short).
                if (!other.getId().equals(r.getId()) && LeaveOverlap.conflicts(LeaveOverlap.Span.of(other),
                        LeaveOverlap.Span.of(r, c.getCancelFrom(), c.getCancelTo()))) {
                    blockers.add("Another leave request (" + LeaveService.describe(other) + ") now covers the cancelled dates.");
                    break;
                }
            }
            notes.add("The leave covers the cancelled days again and they are charged to the balance again; if the balance no longer covers them, the recall is refused.");
            notes.add("Attendance penalties on those days are re-checked against the restored leave.");
        }
        notes.add("The cancellation goes back to the approver's queue.");
        Map<String, Object> target = new LinkedHashMap<>(before);
        target.remove("dayCounts");
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        LeaveCancellation c = cancellation(op, false);
        LeaveRequest r = leave(c, false);
        String was = c.getStatus();
        cancellationService.recallDecision(c, r, RevertStates.read(op.getBeforeState()), ctx.actor());
        ApprovalRecallHandler.auditRecall(auditService, ctx, "LEAVE_CANCELLATION_RECALLED", r.getEmployeeUserId(), c.getId(), was, c.getStatus());
    }

    /** The employee, the original decider and whoever decides the employee's leave now. */
    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        Set<UUID> out = new LinkedHashSet<>();
        if (op.getSubjectUserId() != null) out.add(op.getSubjectUserId());
        if (op.getActorId() != null) out.add(op.getActorId());
        LeaveRequest r = leave(cancellation(op, false), false);
        out.addAll(leaveService.approverRecipients(r.getEmployeeUserId()));
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/my-requests?type=LEAVE"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    private LeaveCancellation cancellation(RevertableOperation op, boolean lock) {
        UUID id = UUID.fromString(op.getTargetId());
        return (lock ? cancellationRepository.findLockedById(id) : cancellationRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The cancellation request no longer exists."));
    }

    private LeaveRequest leave(LeaveCancellation c, boolean lock) {
        return (lock ? leaveRequestRepository.findLockedById(c.getLeaveRequestId()) : leaveRequestRepository.findById(c.getLeaveRequestId()))
                .orElseThrow(() -> new NoSuchElementException("The leave request no longer exists."));
    }
}
