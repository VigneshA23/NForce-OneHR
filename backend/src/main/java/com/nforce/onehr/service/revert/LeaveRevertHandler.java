package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.service.CompOffService;
import com.nforce.onehr.service.LeaveBalanceService;
import com.nforce.onehr.service.LeaveCancellationService;
import com.nforce.onehr.service.LeaveService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Leave REVERT (leave:REVERT:ALL): a wrongly approved leave is cancelled as a whole through the existing HR
 * cancellation path — the days go back to the balance (or comp-off credits) via CANCELLED ledger entries, a closed
 * year's carry-forward is refreshed, penalties on past days are re-checked, and payroll is handled as for any HR
 * cancellation: unpaid days in an approved / disbursed run become arrears in the next payroll (never an edit of the
 * processed run); a submitted run blocks the revert. Not redoable: the employee applies again if needed.
 */
@Component
@RequiredArgsConstructor
public class LeaveRevertHandler implements RevertHandler {

    public static final String LEAVE_APPROVED = "LEAVE_APPROVED";

    private static final Map<String, String> LABELS = Map.of("status", "Status", "startDate", "Start date",
            "endDate", "End date", "totalDays", "Days", "decidedBy", "Decided by", "decisionReason", "Decision note");

    private final LeaveRequestRepository leaveRequestRepository;
    private final LeaveService leaveService;
    private final LeaveCancellationService cancellationService;

    @Override public String module() { return "leave"; }

    @Override public Set<String> operationTypes() { return Set.of(LEAVE_APPROVED); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        return LeaveService.revertState(load(op, lock));
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        LeaveRequest r = load(op, false);
        Map<String, Object> target = new LinkedHashMap<>(current);
        target.put("status", LeaveService.CANCELLED);
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if ("APPROVED".equals(r.getStatus())) {
            if (cancellationService.hasPendingCancellation(r.getId()))
                blockers.add("A cancellation of this leave is waiting for approval. Decide it first.");
            LeaveCancellationService.PayrollImpact payroll = cancellationService.payrollImpactOfCancelling(r);
            blockers.addAll(payroll.blockers());
            notes.add("The whole leave (" + LeaveService.describe(r) + ") is cancelled. " + balanceNote(r));
            notes.addAll(payroll.notes());
            notes.add("Attendance penalties on days already past are re-checked against the attendance now on record.");
        }
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        LeaveRequest r = load(op, false);
        cancellationService.applyHrCancellation(r, r.getStartDate(), r.getEndDate(), "Reverted: " + ctx.reason(), ctx.actor());
    }

    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        LeaveRequest r = load(op, false);
        Set<UUID> out = new LinkedHashSet<>();
        out.add(r.getEmployeeUserId());
        if (op.getActorId() != null) out.add(op.getActorId());
        out.addAll(leaveService.approverRecipients(r.getEmployeeUserId()));
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/my-requests?type=LEAVE"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    private static String balanceNote(LeaveRequest r) {
        if (CompOffService.isCompOffType(r.getLeaveType())) return "The comp-off credits it used are given back.";
        if (!r.getLeaveType().isPaid()) return "It is unpaid leave, so no balance changes.";
        return LeaveBalanceService.formatDays(r.getTotalDays()) + " day(s) go back to the " + r.getLeaveType().getName() + " balance.";
    }

    private LeaveRequest load(RevertableOperation op, boolean lock) {
        UUID id = UUID.fromString(op.getTargetId());
        return (lock ? leaveRequestRepository.findLockedById(id) : leaveRequestRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The leave request no longer exists."));
    }
}
