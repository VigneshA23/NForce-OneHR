package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.ExpenseClaim;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.ExpenseClaimRepository;
import com.nforce.onehr.service.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Expenses REVERT (expenses:REVERT:ALL) of an approval-stage decision (manager approve / reject, a final-stage
 * approval, final reject): the claim gets back exactly the status and decision fields it had before, so it is
 * pending again at the stage that decided and reappears in that stage's queue — the approval hierarchy is re-run,
 * never bypassed. A claim marked PAID is never touched (no safe reversal of a disbursement exists). Redoable once:
 * the recorded decision is applied again, still attributed to the original decider; the redo actor is recorded on
 * the revert transaction.
 */
@Component
@RequiredArgsConstructor
public class ExpenseRevertHandler implements RevertHandler {

    public static final String EXPENSE_DECISION = "EXPENSE_DECISION";

    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("status", "Status"), Map.entry("managerDecidedBy", "Manager decision by"),
            Map.entry("managerDecidedAt", "Manager decision at"), Map.entry("managerRejectionReason", "Manager rejection reason"),
            Map.entry("managerApprovedByRole", "Manager stage approved as"), Map.entry("finalDecidedBy", "Final decision by"),
            Map.entry("finalDecidedAt", "Final decision at"), Map.entry("finalRejectionReason", "Final rejection reason"),
            Map.entry("pendingFinalStage", "Awaiting stage"));

    private final ExpenseClaimRepository claimRepository;
    private final EmployeeManagerHistoryRepository managerHistory;
    private final AuditService auditService;

    /** The journaled picture of a claim's decision fields. */
    public static Map<String, Object> state(ExpenseClaim c) {
        return RevertStates.state("status", c.getStatus(),
                "managerDecidedBy", c.getManagerDecidedBy(), "managerDecidedAt", RevertStates.instant(c.getManagerDecidedAt()),
                "managerRejectionReason", c.getManagerRejectionReason(), "managerApprovedByRole", c.getManagerApprovedByRole(),
                "finalDecidedBy", c.getFinalDecidedBy(), "finalDecidedAt", RevertStates.instant(c.getFinalDecidedAt()),
                "finalRejectionReason", c.getFinalRejectionReason(), "pendingFinalStage", c.getPendingFinalStage());
    }

    @Override public String module() { return "expenses"; }

    @Override public Set<String> operationTypes() { return Set.of(EXPENSE_DECISION); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        return state(load(op, lock));
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        ExpenseClaim c = load(op, false);
        Map<String, Object> target = RevertStates.read(kind == RevertKind.REVERT ? op.getBeforeState() : op.getAfterState());
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if ("PAID".equals(c.getStatus()))
            blockers.add("The claim has been paid. A payment can't be reverted, so neither can the decisions before it.");
        String status = RevertStates.string(target.get("status"));
        if (kind == RevertKind.REVERT) {
            notes.add("SUBMITTED".equals(status) ? "The claim goes back to the employee's manager for a decision."
                    : "The claim goes back to the " + stage(RevertStates.string(target.get("pendingFinalStage"))) + " approval queue.");
        } else {
            notes.add("The recorded decision is applied again; it stays attributed to the person who made it.");
        }
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        apply(op, ctx, RevertStates.read(op.getBeforeState()), "EXPENSE_DECISION_REVERTED");
    }

    @Override
    public void redo(RevertableOperation op, RevertContext ctx) {
        apply(op, ctx, RevertStates.read(op.getAfterState()), "EXPENSE_DECISION_REDONE");
    }

    private void apply(RevertableOperation op, RevertContext ctx, Map<String, Object> s, String auditAction) {
        ExpenseClaim c = load(op, false);
        String was = c.getStatus();
        c.setStatus(RevertStates.string(s.get("status")));
        c.setManagerDecidedBy(RevertStates.uuid(s.get("managerDecidedBy")));
        c.setManagerDecidedAt(RevertStates.instantOf(s.get("managerDecidedAt")));
        c.setManagerRejectionReason(RevertStates.string(s.get("managerRejectionReason")));
        c.setManagerApprovedByRole(RevertStates.string(s.get("managerApprovedByRole")));
        c.setFinalDecidedBy(RevertStates.uuid(s.get("finalDecidedBy")));
        c.setFinalDecidedAt(RevertStates.instantOf(s.get("finalDecidedAt")));
        c.setFinalRejectionReason(RevertStates.string(s.get("finalRejectionReason")));
        c.setPendingFinalStage(RevertStates.string(s.get("pendingFinalStage")));
        claimRepository.save(c);
        String before = RevertStates.write(RevertStates.state("status", was));
        String after = RevertStates.write(RevertStates.state("status", c.getStatus(), "pendingFinalStage", c.getPendingFinalStage(),
                "operationId", op.getId(), "reason", ctx.reason()));
        AuditService.afterCommit(() -> auditService.log(ctx.actor().getId(), auditAction, c.getId(), before, after));
    }

    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        ExpenseClaim c = load(op, false);
        Set<UUID> out = new LinkedHashSet<>();
        out.add(c.getEmployeeUserId());
        if (op.getActorId() != null) out.add(op.getActorId());
        if ("SUBMITTED".equals(c.getStatus()))
            managerHistory.findByEmployeeUserIdAndEffectiveToIsNull(c.getEmployeeUserId())
                    .map(EmployeeManagerHistory::getManagerUserId).ifPresent(out::add);
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/assets?tab=claims"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    private static String stage(String code) {
        if (code == null) return "final";
        return switch (code) {
            case "HR_ADMIN" -> "HR Admin";
            case "SUPER_ADMIN" -> "Super Admin";
            default -> RevertStates.humanize(code.toLowerCase(Locale.ROOT));
        };
    }

    private ExpenseClaim load(RevertableOperation op, boolean lock) {
        UUID id = UUID.fromString(op.getTargetId());
        return (lock ? claimRepository.findLockedById(id) : claimRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The expense claim no longer exists."));
    }
}
