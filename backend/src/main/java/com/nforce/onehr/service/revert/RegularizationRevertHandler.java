package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.Attendance;
import com.nforce.onehr.entity.RegularizationApproval;
import com.nforce.onehr.entity.RegularizationRequest;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.AttendancePunchRepository;
import com.nforce.onehr.repository.AttendanceRepository;
import com.nforce.onehr.repository.PayslipRepository;
import com.nforce.onehr.repository.RegularizationApprovalRepository;
import com.nforce.onehr.repository.RegularizationRequestRepository;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.ExceptionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Attendance REVERT (attendance:REVERT:ALL) of an approved regularization: the attendance row for that day goes back
 * to exactly the values it had before the approval (or is removed, if the approval created it), the request is
 * marked REVERTED with a REVERTED row in its approval trail, and the penalties the approval waived are put back in
 * force ({@link PenaltyReinstateSupport}). Punch rows are never touched. Redoable once: the approved values are
 * applied again and the day is re-checked for penalties exactly as the approval did.
 *
 * <p>Refused when the attendance has changed since (new punches, another correction), when payroll covering the
 * date is approved or paid, or — for a redo — when another regularization for the date is pending or approved.
 */
@Component
@RequiredArgsConstructor
public class RegularizationRevertHandler implements RevertHandler {

    public static final String REGULARIZATION_APPROVED = "REGULARIZATION_APPROVED";
    public static final String STATUS_REVERTED = "REVERTED";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy");
    private static final Set<String> LIVE_STATUSES = Set.of("PENDING", "PARTIALLY_APPROVED", "APPROVED");
    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("existed", "Attendance record"), Map.entry("checkInAt", "Check-in"), Map.entry("checkOutAt", "Check-out"),
            Map.entry("status", "Attendance status"), Map.entry("lateByMinutes", "Late by (minutes)"),
            Map.entry("workedMinutes", "Worked (minutes)"), Map.entry("source", "Source"), Map.entry("shiftId", "Shift"),
            Map.entry("noShiftAssigned", "No shift assigned"), Map.entry("requestStatus", "Request status"));

    private final RegularizationRequestRepository requestRepository;
    private final RegularizationApprovalRepository approvalRepository;
    private final AttendanceRepository attendanceRepository;
    private final AttendancePunchRepository punchRepository;
    private final PayslipRepository payslipRepository;
    private final PenaltyReinstateSupport penalties;
    private final ExceptionService exceptionService;
    private final AuditService auditService;

    /** The journaled picture of one day's attendance row plus the request's status. */
    public static Map<String, Object> state(Attendance a, String requestStatus) {
        if (a == null) return RevertStates.state("existed", false, "checkInAt", null, "checkOutAt", null, "status", null,
                "lateByMinutes", null, "workedMinutes", null, "source", null, "shiftId", null, "noShiftAssigned", null,
                "requestStatus", requestStatus);
        return RevertStates.state("existed", true,
                "checkInAt", RevertStates.time(a.getCheckInAt()),
                "checkOutAt", RevertStates.time(a.getCheckOutAt()),
                "status", a.getStatus(),
                "lateByMinutes", a.getLateByMinutes(),
                "workedMinutes", a.getWorkedMinutes(),
                "source", a.getSource(),
                "shiftId", a.getShiftId(),
                "noShiftAssigned", a.isNoShiftAssigned(),
                "requestStatus", requestStatus);
    }

    @Override public String module() { return "attendance"; }

    @Override public Set<String> operationTypes() { return Set.of(REGULARIZATION_APPROVED); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        RegularizationRequest r = load(op, lock);
        return state(attendance(r).orElse(null), r.getStatus());
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        RegularizationRequest r = load(op, false);
        Map<String, Object> side = RevertStates.read(op.getSideEffects());
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        String day = r.getAttendanceDate().format(DATE);
        if (payslipRepository.existsLockedPayslipCovering(r.getEmployeeUserId(), r.getAttendanceDate()))
            blockers.add("Payroll covering " + day + " is already approved or paid, so its attendance can't be changed.");

        Map<String, Object> target;
        if (kind == RevertKind.REVERT) {
            Map<String, Object> before = RevertStates.read(op.getBeforeState());
            target = new LinkedHashMap<>(before);
            target.put("requestStatus", STATUS_REVERTED);
            if (Boolean.FALSE.equals(before.get("existed"))) {
                notes.add("The regularization created the attendance record for " + day + "; it is removed.");
                attendance(r).ifPresent(a -> {
                    if (!punchRepository.findByAttendanceRecordIdOrderByCheckInAtAsc(a.getId()).isEmpty())
                        blockers.add("Punches were recorded on " + day + " since, so the record can't be removed.");
                });
            } else {
                notes.add("Attendance for " + day + " goes back to what it was before the regularization. Punches are not changed.");
            }
            notes.add("The request is marked Reverted; the employee can apply again.");
            RevertAssessment p = penalties.check(PenaltyReinstateSupport.reversedIds(side));
            blockers.addAll(p.blockers());
            notes.addAll(p.notes());
        } else {
            target = new LinkedHashMap<>(RevertStates.read(op.getAfterState()));
            for (RegularizationRequest other : requestRepository.findByEmployeeUserIdInAndAttendanceDateBetween(
                    List.of(r.getEmployeeUserId()), r.getAttendanceDate(), r.getAttendanceDate())) {
                if (!other.getId().equals(r.getId()) && LIVE_STATUSES.contains(other.getStatus())) {
                    blockers.add("Another regularization for " + day + " is " + other.getStatus().toLowerCase(Locale.ROOT).replace('_', ' ')
                            + "; decide or withdraw it first.");
                    break;
                }
            }
            notes.add("The approved attendance for " + day + " is applied again and the request is approved again.");
            notes.add("Attendance penalties for the day are re-checked against the corrected attendance, as on approval.");
        }
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        RegularizationRequest r = load(op, false);
        Map<String, Object> before = RevertStates.read(op.getBeforeState());
        Optional<Attendance> row = attendance(r);
        if (Boolean.FALSE.equals(before.get("existed"))) {
            row.ifPresent(attendanceRepository::delete);
        } else {
            Attendance a = row.orElseThrow(() -> new IllegalStateException("The attendance record no longer exists."));
            apply(a, before);
            attendanceRepository.save(a);
        }
        r.setStatus(STATUS_REVERTED);
        requestRepository.save(r);
        trail(r, ctx, STATUS_REVERTED);
        List<String> reinstated = penalties.reinstate(PenaltyReinstateSupport.reversedIds(RevertStates.read(op.getSideEffects())),
                ctx.actor().getId(), "Regularization reverted: " + ctx.reason());
        String auditBefore = op.getAfterState();
        String auditAfter = RevertStates.write(RevertStates.state("attendance", before, "reinstatedPenaltyIds", reinstated, "reason", ctx.reason()));
        AuditService.afterCommit(() -> auditService.log(ctx.actor().getId(), "REGULARIZATION_REVERTED", r.getId(), auditBefore, auditAfter));
    }

    @Override
    public void redo(RevertableOperation op, RevertContext ctx) {
        RegularizationRequest r = load(op, false);
        Map<String, Object> after = RevertStates.read(op.getAfterState());
        Map<String, Object> side = RevertStates.read(op.getSideEffects());
        Attendance a = attendance(r).orElseGet(() -> Attendance.builder()
                .employeeUserId(r.getEmployeeUserId())
                .workDate(r.getAttendanceDate())
                .timezone(RevertStates.string(side.get("timezone")))
                .build());
        apply(a, after);
        attendanceRepository.save(a);
        r.setStatus("APPROVED");
        requestRepository.save(r);
        trail(r, ctx, "REDONE");
        exceptionService.reevaluateAndReverseIfInvalid(r.getEmployeeUserId(), r.getAttendanceDate(),
                ExceptionService.REGULARIZATION_REEVALUATION_TYPES, ctx.actor().getId(),
                "Attendance corrected via re-applied regularization", "ATTENDANCE_PENALTY_REVERSED");
        String auditAfter = RevertStates.write(RevertStates.state("attendance", after, "reason", ctx.reason()));
        AuditService.afterCommit(() -> auditService.log(ctx.actor().getId(), "REGULARIZATION_REDONE", r.getId(), null, auditAfter));
    }

    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        RegularizationRequest r = load(op, false);
        Set<UUID> out = new LinkedHashSet<>();
        out.add(r.getEmployeeUserId());
        if (op.getActorId() != null) out.add(op.getActorId());
        if (r.getAssignedApproverId() != null) out.add(r.getAssignedApproverId());
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/my-requests?type=REGULARIZATION"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    private static void apply(Attendance a, Map<String, Object> s) {
        a.setCheckInAt(RevertStates.localDateTime(s.get("checkInAt")));
        a.setCheckOutAt(RevertStates.localDateTime(s.get("checkOutAt")));
        a.setStatus(RevertStates.string(s.get("status")));
        a.setLateByMinutes(s.get("lateByMinutes") == null ? null : ((Number) s.get("lateByMinutes")).intValue());
        a.setWorkedMinutes(s.get("workedMinutes") == null ? null : ((Number) s.get("workedMinutes")).intValue());
        a.setSource(RevertStates.string(s.get("source")));
        a.setShiftId(RevertStates.uuid(s.get("shiftId")));
        if (s.get("noShiftAssigned") != null) a.setNoShiftAssigned(Boolean.TRUE.equals(s.get("noShiftAssigned")));
    }

    private void trail(RegularizationRequest r, RevertContext ctx, String actionType) {
        approvalRepository.save(RegularizationApproval.builder()
                .requestId(r.getId())
                .actionBy(ctx.actor().getId())
                .actionType(actionType)
                .comments(ctx.reason())
                .actionDate(LocalDateTime.now())
                .build());
    }

    private Optional<Attendance> attendance(RegularizationRequest r) {
        return attendanceRepository.findByEmployeeUserIdAndWorkDate(r.getEmployeeUserId(), r.getAttendanceDate());
    }

    private RegularizationRequest load(RevertableOperation op, boolean lock) {
        UUID id = UUID.fromString(op.getTargetId());
        return (lock ? requestRepository.findLockedById(id) : requestRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The regularization request no longer exists."));
    }
}
