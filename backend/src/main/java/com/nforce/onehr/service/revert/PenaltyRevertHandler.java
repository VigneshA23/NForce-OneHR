package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.AttendancePenalty;
import com.nforce.onehr.entity.AttendancePenaltyStatus;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.AttendancePenaltyRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.PayslipRepository;
import com.nforce.onehr.service.AttendancePenaltyService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;

/**
 * Penalization REVERT (penalization:REVERT:ALL), on the penalty row itself (the V156 unique index means a penalty is
 * never re-created):
 * <ul>
 *   <li>{@code PENALTY_APPLIED} — a wrongly applied penalty is waived: status REVERSED and the leave it took is
 *       credited back, through the same reversal the automatic path uses. Redo puts it back in force once.</li>
 *   <li>{@code PENALTY_CANCELLED} — a wrongly cancelled penalty is put back in force: PENDING_REVIEW, the deduction
 *       applied again (leave where available, the rest Loss of Pay). Redo cancels it again once.</li>
 * </ul>
 * An approved or paid payslip covering the incident date blocks either way: payroll counts penalties by incident
 * date and a processed run is never edited (the LOP part of a processed run is handled by LOP Reversal instead).
 */
@Component
@RequiredArgsConstructor
public class PenaltyRevertHandler implements RevertHandler {

    public static final String PENALTY_APPLIED = "PENALTY_APPLIED";
    public static final String PENALTY_CANCELLED = "PENALTY_CANCELLED";

    private static final Map<String, String> LABELS = Map.of("status", "Penalty status", "deductionMethod", "Deduction method",
            "deductionDays", "Penalty days", "leaveDeductionDays", "Leave deducted (days)", "lopDays", "Loss of Pay (days)");

    private final AttendancePenaltyRepository penaltyRepository;
    private final AttendancePenaltyService penaltyService;
    private final PayslipRepository payslipRepository;
    private final EmployeeManagerHistoryRepository managerHistory;

    /** The journaled picture of a penalty. */
    public static Map<String, Object> state(AttendancePenalty p) {
        return RevertStates.state("status", p.getStatus(), "deductionMethod", p.getDeductionMethod(),
                "deductionDays", p.getDeductionDays(), "leaveDeductionDays", p.getLeaveDeductionDays(), "lopDays", p.getLopDays());
    }

    @Override public String module() { return "penalization"; }

    @Override public Set<String> operationTypes() { return Set.of(PENALTY_APPLIED, PENALTY_CANCELLED); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        return state(load(op, lock));
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        AttendancePenalty p = load(op, false);
        boolean waive = PENALTY_APPLIED.equals(op.getOperationType()) == (kind == RevertKind.REVERT);
        String what = PenaltyReinstateSupport.describe(p);
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (payslipRepository.existsLockedPayslipCovering(p.getEmployeeUserId(), p.getIncidentDate()))
            blockers.add("Payroll covering " + what.substring(what.indexOf(" for ") + 5)
                    + " is already approved or paid, so the penalty can't be changed here. Use LOP Reversal for the Loss of Pay part.");
        Map<String, Object> target = new LinkedHashMap<>(current);
        if (waive) {
            target.put("status", PENALTY_CANCELLED.equals(op.getOperationType()) ? AttendancePenaltyStatus.CANCELLED : AttendancePenaltyStatus.REVERSED);
            notes.add(what + " is waived.");
            BigDecimal leave = p.getLeaveDeductionDays();
            if (leave != null && leave.signum() > 0)
                notes.add(leave.stripTrailingZeros().toPlainString() + " day(s) of leave it took go back to the balance.");
            if (p.getLopDays() != null && p.getLopDays().signum() > 0)
                notes.add("Its " + p.getLopDays().stripTrailingZeros().toPlainString() + " day(s) of Loss of Pay are no longer counted in payroll.");
        } else {
            target.put("status", AttendancePenaltyStatus.PENDING_REVIEW);
            notes.add(what + " is put back in force. The deduction is applied again: leave where available, the rest as Loss of Pay,"
                    + " so the split may differ from before if balances changed.");
        }
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        if (PENALTY_APPLIED.equals(op.getOperationType())) waive(op, ctx, AttendancePenaltyStatus.REVERSED, "Penalty waived by HR: ");
        else reinstate(op, ctx, Set.of(AttendancePenaltyStatus.CANCELLED), "Cancellation reverted by HR: ");
    }

    @Override
    public void redo(RevertableOperation op, RevertContext ctx) {
        if (PENALTY_APPLIED.equals(op.getOperationType())) reinstate(op, ctx, Set.of(AttendancePenaltyStatus.REVERSED), "Penalty re-applied by HR: ");
        else waive(op, ctx, AttendancePenaltyStatus.CANCELLED, "Penalty cancelled again by HR: ");
    }

    private void waive(RevertableOperation op, RevertContext ctx, String status, String prefix) {
        penaltyService.waiveForRevert(UUID.fromString(op.getTargetId()), status, ctx.actor().getId(), prefix + ctx.reason());
    }

    private void reinstate(RevertableOperation op, RevertContext ctx, Set<String> from, String prefix) {
        penaltyService.reinstateForRevert(UUID.fromString(op.getTargetId()), from, ctx.actor().getId(), prefix + ctx.reason());
    }

    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        AttendancePenalty p = load(op, false);
        Set<UUID> out = new LinkedHashSet<>();
        out.add(p.getEmployeeUserId());
        managerHistory.findByEmployeeUserIdAndEffectiveToIsNull(p.getEmployeeUserId())
                .map(EmployeeManagerHistory::getManagerUserId).ifPresent(out::add);
        if (op.getActorId() != null) out.add(op.getActorId());
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/attendance"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    private AttendancePenalty load(RevertableOperation op, boolean lock) {
        UUID id = UUID.fromString(op.getTargetId());
        return (lock ? penaltyRepository.findLockedById(id) : penaltyRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The penalty no longer exists."));
    }
}
