package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.LeaveCancellationService;
import com.nforce.onehr.service.LeaveOverlap;
import com.nforce.onehr.service.LeavePayrollLocks;
import com.nforce.onehr.service.LeaveService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.nforce.onehr.service.revert.RevertStates.*;

/**
 * Approvals REVERT (approvals:REVERT:ALL): a decided request goes back to Pending so its approval workflow runs
 * again — it never decides the request itself. Covers leave (approved or rejected), Work From Home / Partial Day,
 * overtime, and rejected regularizations (an approved regularization changed attendance and is reverted through
 * Attendance instead). A recall is refused when payroll already covers the dates, and is never redoable: redoing
 * would skip the re-run approval. The Approval Center's other request types are recalled by sibling handlers in the
 * same module ({@link LeaveCancellationRecallHandler}, {@link AssetRequestRecallHandler},
 * {@link ProfileChangeRecallHandler}, {@link HelpContentRecallHandler}); approved regularizations and expense claims are
 * listed with them but reverted by their own module ({@link RevertService#APPROVAL_CENTER_DECISIONS}).
 */
@Component
@RequiredArgsConstructor
public class ApprovalRecallHandler implements RevertHandler {

    public static final String LEAVE_DECISION = "LEAVE_DECISION";
    public static final String ATTENDANCE_REQUEST_DECISION = "ATTENDANCE_REQUEST_DECISION";
    public static final String OVERTIME_DECISION = "OVERTIME_DECISION";
    public static final String REGULARIZATION_REJECTED = "REGULARIZATION_REJECTED";

    private static final Set<String> LIVE_REGULARIZATION = Set.of("PENDING", "PARTIALLY_APPROVED", "APPROVED");
    private static final Map<String, String> LABELS = Map.of("status", "Status", "startDate", "Start date",
            "endDate", "End date", "totalDays", "Days", "decidedBy", "Decided by", "decisionReason", "Decision note",
            "reviewedBy", "Reviewed by", "reviewedAt", "Reviewed at", "reviewComment", "Review comment");

    private final LeaveRequestRepository leaveRequestRepository;
    private final LeaveService leaveService;
    private final LeaveCancellationService cancellationService;
    private final AttendanceRequestRepository attendanceRequestRepository;
    private final OvertimeRequestRepository overtimeRequestRepository;
    private final RegularizationRequestRepository regularizationRepository;
    private final OtCalculationRepository otCalculationRepository;
    private final EmployeeManagerHistoryRepository managerHistory;
    private final LeavePayrollLocks payrollLocks;
    private final AuditService auditService;
    private final PenaltyReinstateSupport penalties;

    @Override public String module() { return "approvals"; }

    @Override
    public Set<String> operationTypes() {
        return Set.of(LEAVE_DECISION, ATTENDANCE_REQUEST_DECISION, OVERTIME_DECISION, REGULARIZATION_REJECTED);
    }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        UUID id = UUID.fromString(op.getTargetId());
        return switch (op.getOperationType()) {
            case LEAVE_DECISION -> LeaveService.revertState(leave(id, lock));
            case ATTENDANCE_REQUEST_DECISION -> RevertSnapshots.decision(attendance(id, lock));
            case OVERTIME_DECISION -> RevertSnapshots.decision(overtime(id, lock));
            case REGULARIZATION_REJECTED -> RevertSnapshots.decision(regularization(id, lock));
            default -> throw new IllegalStateException("Unsupported operation " + op.getOperationType());
        };
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        UUID id = UUID.fromString(op.getTargetId());
        Map<String, Object> before = read(op.getBeforeState());
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        switch (op.getOperationType()) {
            case LEAVE_DECISION -> {
                LeaveRequest r = leave(id, false);
                if ("APPROVED".equals(r.getStatus())) {
                    if (cancellationService.hasPendingCancellation(r.getId()))
                        blockers.add("A cancellation of this leave is waiting for approval. Decide it first.");
                    lockBlocker(leaveService.lockedPayrollCycles(r), blockers);
                    notes.add("The days this leave used go back to the balance until it is decided again.");
                    notes.add("Attendance penalties waived because of this approval stay waived.");
                } else {
                    for (LeaveRequest other : leaveRequestRepository.findActiveInRange(r.getEmployeeUserId(),
                            Set.of("PENDING", "APPROVED"), r.getStartDate(), r.getEndDate())) {
                        // Opposite halves of a shared date don't clash (e.g. two requests raised when the balance ran short).
                        if (!other.getId().equals(r.getId())
                                && LeaveOverlap.conflicts(LeaveOverlap.Span.of(other), LeaveOverlap.Span.of(r))) {
                            blockers.add("Another leave request (" + LeaveService.describe(other) + ") now covers these dates.");
                            break;
                        }
                    }
                }
                notes.add("The request is routed to its approvers again; multi-level approval starts from the first level.");
            }
            case ATTENDANCE_REQUEST_DECISION -> {
                AttendanceRequest r = attendance(id, false);
                lockBlocker(payrollLocks.lockedCycles(r.getEmployeeUserId(), r.getRequestDate(), r.getRequestDate()), blockers);
                // A partial-day approval may have waived penalties for the day; recalling it puts them back in force.
                RevertAssessment p = penalties.check(PenaltyReinstateSupport.reversedIds(read(op.getSideEffects())));
                blockers.addAll(p.blockers());
                notes.addAll(p.notes());
                if ("REJECTED".equals(r.getStatus())) {
                    for (AttendanceRequest other : attendanceRequestRepository.findByEmployeeUserIdAndRequestTypeAndRequestDate(
                            r.getEmployeeUserId(), r.getRequestType(), r.getRequestDate())) {
                        if (!other.getId().equals(r.getId()) && Set.of("PENDING", "APPROVED").contains(other.getStatus())) {
                            blockers.add("Another " + typeName(r) + " request for " + r.getRequestDate() + " is now pending or approved.");
                            break;
                        }
                    }
                }
                notes.add("The request goes back to its approver's queue.");
            }
            case OVERTIME_DECISION -> {
                OvertimeRequest r = overtime(id, false);
                lockBlocker(payrollLocks.lockedCycles(r.getEmployeeUserId(), r.getWorkDate(), r.getWorkDate()), blockers);
                otCalculationRepository.findByEmployeeUserIdAndWorkDate(r.getEmployeeUserId(), r.getWorkDate())
                        .filter(c -> c.getPayrollRunId() != null)
                        .ifPresent(c -> blockers.add("The overtime for " + r.getWorkDate() + " is already in a payroll run."));
                notes.add("The request goes back to its approver's queue.");
            }
            case REGULARIZATION_REJECTED -> {
                RegularizationRequest r = regularization(id, false);
                lockBlocker(payrollLocks.lockedCycles(r.getEmployeeUserId(), r.getAttendanceDate(), r.getAttendanceDate()), blockers);
                for (RegularizationRequest other : regularizationRepository.findByEmployeeUserIdOrderByCreatedAtDesc(r.getEmployeeUserId())) {
                    if (!other.getId().equals(r.getId()) && r.getAttendanceDate().equals(other.getAttendanceDate())
                            && LIVE_REGULARIZATION.contains(other.getStatus())) {
                        blockers.add("Another regularization for " + r.getAttendanceDate() + " is now pending or approved.");
                        break;
                    }
                }
                notes.add("The request goes back to " + ("PARTIALLY_APPROVED".equals(before.get("status"))
                        ? "HR for the final approval." : "its approver's queue."));
            }
            default -> blockers.add("Unsupported operation.");
        }
        Map<String, Object> target = new LinkedHashMap<>(current);
        target.putAll(LEAVE_DECISION.equals(op.getOperationType())
                ? state("status", "PENDING", "decidedBy", null, "decisionReason", null)
                : before);
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        UUID id = UUID.fromString(op.getTargetId());
        Map<String, Object> before = read(op.getBeforeState());
        switch (op.getOperationType()) {
            case LEAVE_DECISION -> leaveService.recallDecision(leave(id, false), ctx.actor(), ctx.reason());
            case ATTENDANCE_REQUEST_DECISION -> {
                AttendanceRequest r = attendance(id, false);
                String was = r.getStatus();
                r.setStatus(string(before.get("status")));
                r.setReviewedBy(uuid(before.get("reviewedBy")));
                r.setReviewedAt(localDateTime(before.get("reviewedAt")));
                r.setReviewComment(string(before.get("reviewComment")));
                attendanceRequestRepository.save(r);
                penalties.reinstate(PenaltyReinstateSupport.reversedIds(read(op.getSideEffects())), ctx.actor().getId(),
                        "Partial-day approval recalled: " + ctx.reason());
                audit(ctx, "ATTENDANCE_REQUEST_RECALLED", r.getEmployeeUserId(), r.getId(), was, r.getStatus());
            }
            case OVERTIME_DECISION -> {
                OvertimeRequest r = overtime(id, false);
                String was = r.getStatus();
                r.setStatus(string(before.get("status")));
                r.setReviewedBy(uuid(before.get("reviewedBy")));
                r.setReviewedAt(localDateTime(before.get("reviewedAt")));
                r.setReviewComment(string(before.get("reviewComment")));
                overtimeRequestRepository.save(r);
                audit(ctx, "OVERTIME_RECALLED", r.getEmployeeUserId(), r.getId(), was, r.getStatus());
            }
            case REGULARIZATION_REJECTED -> {
                RegularizationRequest r = regularization(id, false);
                String was = r.getStatus();
                r.setStatus(string(before.get("status")));
                r.setReviewedBy(uuid(before.get("reviewedBy")));
                r.setReviewedAt(localDateTime(before.get("reviewedAt")));
                r.setReviewComment(string(before.get("reviewComment")));
                regularizationRepository.save(r);
                audit(ctx, "REGULARIZATION_RECALLED", r.getEmployeeUserId(), r.getId(), was, r.getStatus());
            }
            default -> throw new IllegalStateException("Unsupported operation " + op.getOperationType());
        }
    }

    /** The employee, the original decider and whoever must now decide (a multi-level leave's first level was told by routing). */
    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        UUID id = UUID.fromString(op.getTargetId());
        Set<UUID> out = new LinkedHashSet<>();
        if (op.getSubjectUserId() != null) out.add(op.getSubjectUserId());
        if (op.getActorId() != null) out.add(op.getActorId());
        switch (op.getOperationType()) {
            case LEAVE_DECISION -> {
                LeaveRequest r = leave(id, false);
                if (!"PENDING".equals(r.getStatus()) || !leaveService.isChained(r.getId()))
                    out.addAll(leaveService.approverRecipients(r.getEmployeeUserId()));
            }
            case ATTENDANCE_REQUEST_DECISION -> approver(out, attendance(id, false).getAssignedApproverId(), op.getSubjectUserId());
            case OVERTIME_DECISION -> approver(out, overtime(id, false).getAssignedApproverId(), op.getSubjectUserId());
            case REGULARIZATION_REJECTED -> approver(out, regularization(id, false).getAssignedApproverId(), op.getSubjectUserId());
            default -> { }
        }
        return out;
    }

    @Override
    public String link(RevertableOperation op) {
        return switch (op.getOperationType()) {
            case LEAVE_DECISION -> "/my-requests?type=LEAVE";
            case OVERTIME_DECISION -> "/my-requests?type=OVERTIME";
            case REGULARIZATION_REJECTED -> "/my-requests?type=REGULARIZATION";
            default -> "/my-requests";
        };
    }

    @Override public String label(String field) { return LABELS.getOrDefault(field, humanize(field)); }

    // ── helpers ──

    private void approver(Set<UUID> out, UUID assigned, UUID employee) {
        if (assigned != null) out.add(assigned);
        else if (employee != null)
            managerHistory.findByEmployeeUserIdAndEffectiveToIsNull(employee).map(EmployeeManagerHistory::getManagerUserId).ifPresent(out::add);
    }

    private static void lockBlocker(List<String> lockedCycles, List<String> blockers) {
        if (!lockedCycles.isEmpty())
            blockers.add(LeavePayrollLocks.describe(lockedCycles) + ", so this decision can't go back to Pending.");
    }

    private void audit(RevertContext ctx, String action, UUID employee, UUID requestId, String was, String now) {
        auditRecall(auditService, ctx, action, employee, requestId, was, now);
    }

    /** The audit row of a recall, written once the revert has committed (shared by every Approval Center recall handler). */
    static void auditRecall(AuditService auditService, RevertContext ctx, String action, UUID employee, Object requestId,
                            String was, String now) {
        String before = write(state("status", was, "requestId", requestId));
        String after = write(state("status", now, "requestId", requestId, "reason", ctx.reason()));
        AuditService.afterCommit(() -> auditService.log(ctx.actor().getId(), action, employee, before, after));
    }

    private static String typeName(AttendanceRequest r) {
        return "WFH".equals(r.getRequestType()) ? "Work From Home" : "Partial Day";
    }

    private LeaveRequest leave(UUID id, boolean lock) {
        return (lock ? leaveRequestRepository.findLockedById(id) : leaveRequestRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The leave request no longer exists."));
    }

    private AttendanceRequest attendance(UUID id, boolean lock) {
        return (lock ? attendanceRequestRepository.findLockedById(id) : attendanceRequestRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The request no longer exists."));
    }

    private OvertimeRequest overtime(UUID id, boolean lock) {
        return (lock ? overtimeRequestRepository.findLockedById(id) : overtimeRequestRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The overtime request no longer exists."));
    }

    private RegularizationRequest regularization(UUID id, boolean lock) {
        return (lock ? regularizationRepository.findLockedById(id) : regularizationRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The regularization request no longer exists."));
    }
}
