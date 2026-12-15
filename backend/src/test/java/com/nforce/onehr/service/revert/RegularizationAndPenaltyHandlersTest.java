package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.service.AttendancePenaltyService;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.ExceptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The Regularization and Penalty revert handlers and the shared penalty reinstatement, with their services mocked. */
class RegularizationAndPenaltyHandlersTest {

    private final RegularizationRequestRepository requests = mock(RegularizationRequestRepository.class);
    private final RegularizationApprovalRepository approvals = mock(RegularizationApprovalRepository.class);
    private final AttendanceRepository attendance = mock(AttendanceRepository.class);
    private final AttendancePunchRepository punches = mock(AttendancePunchRepository.class);
    private final PayslipRepository payslips = mock(PayslipRepository.class);
    private final AttendancePenaltyRepository penaltyRepository = mock(AttendancePenaltyRepository.class);
    private final AttendancePenaltyService penaltyService = mock(AttendancePenaltyService.class);
    private final ExceptionService exceptionService = mock(ExceptionService.class);
    private final EmployeeManagerHistoryRepository managers = mock(EmployeeManagerHistoryRepository.class);
    private final AuditService audit = mock(AuditService.class);

    private final PenaltyReinstateSupport support = new PenaltyReinstateSupport(penaltyRepository, penaltyService, payslips);
    private final RegularizationRevertHandler regularization = new RegularizationRevertHandler(requests, approvals, attendance,
            punches, payslips, support, exceptionService, audit);
    private final PenaltyRevertHandler penalty = new PenaltyRevertHandler(penaltyRepository, penaltyService, payslips, managers);

    private final UUID employee = UUID.randomUUID();
    private final UUID approver = UUID.randomUUID();
    private final User hr = User.builder().id(UUID.randomUUID()).email("hr@x.test").build();
    private final LocalDate day = LocalDate.of(2026, 12, 3);

    @BeforeEach
    void setUp() {
        when(payslips.existsLockedPayslipCovering(any(), any())).thenReturn(false);
        when(punches.findByAttendanceRecordIdOrderByCheckInAtAsc(any())).thenReturn(List.of());
        when(requests.findByEmployeeUserIdInAndAttendanceDateBetween(any(), any(), any())).thenReturn(List.of());
        when(managers.findByEmployeeUserIdAndEffectiveToIsNull(any())).thenReturn(Optional.empty());
    }

    private RevertContext ctx(RevertKind kind) {
        return new RevertContext(hr, "Approved against the wrong date, see ticket", kind, Instant.now());
    }

    private RevertableOperation op(String module, String type, UUID target, Map<String, ?> before, Map<String, ?> after, Map<String, ?> side) {
        return RevertableOperation.builder().id(UUID.randomUUID()).module(module).operationType(type)
                .targetType("X").targetId(target.toString()).subjectUserId(employee).actorId(approver)
                .performedAt(Instant.now()).beforeState(RevertStates.write(before)).afterState(RevertStates.write(after))
                .sideEffects(RevertStates.write(side)).redoable(true)
                .status(RevertableOperation.ACTIVE).version(0L).build();
    }

    private RegularizationRequest request(String status) {
        RegularizationRequest r = RegularizationRequest.builder().id(UUID.randomUUID()).employeeUserId(employee)
                .assignedApproverId(approver).attendanceDate(day).status(status).build();
        when(requests.findById(r.getId())).thenReturn(Optional.of(r));
        when(requests.findLockedById(r.getId())).thenReturn(Optional.of(r));
        return r;
    }

    private Attendance row(LocalDateTime in, LocalDateTime out, String status, int late, String source) {
        Attendance a = Attendance.builder().id(UUID.randomUUID()).employeeUserId(employee).workDate(day)
                .checkInAt(in).checkOutAt(out).status(status).lateByMinutes(late).source(source).shiftId(UUID.randomUUID())
                .timezone("Asia/Kolkata").build();
        a.setWorkedMinutes(out == null ? null : (int) java.time.Duration.between(in, out).toMinutes());
        return a;
    }

    private AttendancePenalty penaltyRow(String status, String method) {
        AttendancePenalty p = AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(employee).incidentDate(day)
                .discrepancyType("LATE_ARRIVAL").status(status).deductionMethod(method).deductionDays(new BigDecimal("0.5"))
                .leaveDeductionDays(new BigDecimal("0.5")).lopDays(BigDecimal.ZERO).build();
        when(penaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(penaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));
        when(penaltyRepository.findAllById(List.of(p.getId()))).thenReturn(List.of(p));
        return p;
    }

    // ── Regularization ───────────────────────────────────────────────────────────────────────────

    @Test
    void regularizationRevert_restoresTheAttendanceExactly_marksTheRequestReverted_andReinstatesWaivedPenalties() {
        RegularizationRequest r = request("APPROVED");
        Attendance a = row(day.atTime(10, 40, 12, 345_678_000), day.atTime(19, 0), "LATE", 70, "PUNCH");
        Map<String, Object> before = RegularizationRevertHandler.state(a, "PENDING");
        a.setCheckInAt(day.atTime(9, 0));
        a.setStatus("PRESENT");
        a.setLateByMinutes(0);
        a.setWorkedMinutes(600);
        a.setSource("REGULARIZATION");
        when(attendance.findByEmployeeUserIdAndWorkDate(employee, day)).thenReturn(Optional.of(a));
        AttendancePenalty waived = penaltyRow("REVERSED", "PAID_LEAVE");
        RevertableOperation op = op("attendance", RegularizationRevertHandler.REGULARIZATION_APPROVED, r.getId(), before,
                RegularizationRevertHandler.state(a, "APPROVED"), Map.of("reversedPenaltyIds", List.of(waived.getId().toString())));

        Map<String, Object> current = RevertStates.normalize(regularization.currentState(op, true));
        assertThat(RevertStates.differingFields(RevertStates.read(op.getAfterState()), current)).isEmpty();
        RevertAssessment assessment = regularization.assess(op, RevertKind.REVERT, current);
        assertThat(assessment.blockers()).isEmpty();
        assertThat(assessment.target()).containsEntry("requestStatus", "REVERTED").containsEntry("status", "LATE");
        assertThat(assessment.notes()).anyMatch(n -> n.contains("put back in force"));

        regularization.revert(op, ctx(RevertKind.REVERT));

        assertThat(a.getCheckInAt()).isEqualTo(day.atTime(10, 40, 12, 345_000_000)); // as journaled (ms)
        assertThat(a.getStatus()).isEqualTo("LATE");
        assertThat(a.getLateByMinutes()).isEqualTo(70);
        assertThat(a.getSource()).isEqualTo("PUNCH");
        verify(attendance).save(a);
        assertThat(r.getStatus()).isEqualTo("REVERTED");
        ArgumentCaptor<RegularizationApproval> trail = ArgumentCaptor.forClass(RegularizationApproval.class);
        verify(approvals).save(trail.capture());
        assertThat(trail.getValue().getActionType()).isEqualTo("REVERTED");
        assertThat(trail.getValue().getActionBy()).isEqualTo(hr.getId());
        verify(penaltyService).reinstateForRevert(eq(waived.getId()), eq(Set.of("REVERSED")), eq(hr.getId()), contains("Regularization reverted"));
        verify(audit).log(eq(hr.getId()), eq("REGULARIZATION_REVERTED"), eq(r.getId()), any(), contains("wrong date"));
        verifyNoInteractions(exceptionService); // a revert reinstates exactly the journaled penalties, it does not re-evaluate
    }

    @Test
    void regularizationRevert_removesARowTheApprovalCreated_unlessPunchesWereRecordedSince() {
        RegularizationRequest r = request("APPROVED");
        Attendance a = row(day.atTime(9, 0), day.atTime(18, 0), "PRESENT", 0, "REGULARIZATION");
        when(attendance.findByEmployeeUserIdAndWorkDate(employee, day)).thenReturn(Optional.of(a));
        RevertableOperation op = op("attendance", RegularizationRevertHandler.REGULARIZATION_APPROVED, r.getId(),
                RegularizationRevertHandler.state(null, "PENDING"), RegularizationRevertHandler.state(a, "APPROVED"), Map.of());

        RevertAssessment ok = regularization.assess(op, RevertKind.REVERT, regularization.currentState(op, false));
        assertThat(ok.blockers()).isEmpty();
        assertThat(ok.notes()).anyMatch(n -> n.contains("is removed"));
        regularization.revert(op, ctx(RevertKind.REVERT));
        verify(attendance).delete(a);

        when(punches.findByAttendanceRecordIdOrderByCheckInAtAsc(a.getId())).thenReturn(List.of(new AttendancePunch()));
        assertThat(regularization.assess(op, RevertKind.REVERT, regularization.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("Punches were recorded"));
    }

    @Test
    void regularizationRevert_isBlockedByLockedPayroll() {
        RegularizationRequest r = request("APPROVED");
        Attendance a = row(day.atTime(9, 0), day.atTime(18, 0), "PRESENT", 0, "REGULARIZATION");
        when(attendance.findByEmployeeUserIdAndWorkDate(employee, day)).thenReturn(Optional.of(a));
        when(payslips.existsLockedPayslipCovering(employee, day)).thenReturn(true);
        RevertableOperation op = op("attendance", RegularizationRevertHandler.REGULARIZATION_APPROVED, r.getId(),
                RegularizationRevertHandler.state(null, "PENDING"), RegularizationRevertHandler.state(a, "APPROVED"), Map.of());
        assertThat(regularization.assess(op, RevertKind.REVERT, regularization.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("approved or paid"));
    }

    @Test
    void regularizationRedo_reappliesTheApprovedAttendance_andRechecksPenalties_unlessAnotherRequestIsLive() {
        RegularizationRequest r = request("REVERTED");
        Attendance approved = row(day.atTime(9, 0), day.atTime(18, 0), "PRESENT", 0, "REGULARIZATION");
        RevertableOperation op = op("attendance", RegularizationRevertHandler.REGULARIZATION_APPROVED, r.getId(),
                RegularizationRevertHandler.state(null, "PENDING"), RegularizationRevertHandler.state(approved, "APPROVED"),
                Map.of("timezone", "Asia/Kolkata"));
        when(attendance.findByEmployeeUserIdAndWorkDate(employee, day)).thenReturn(Optional.empty());

        assertThat(regularization.assess(op, RevertKind.REDO, regularization.currentState(op, false)).blockers()).isEmpty();
        regularization.redo(op, ctx(RevertKind.REDO));

        ArgumentCaptor<Attendance> saved = ArgumentCaptor.forClass(Attendance.class);
        verify(attendance).save(saved.capture());
        assertThat(saved.getValue().getCheckInAt()).isEqualTo(day.atTime(9, 0));
        assertThat(saved.getValue().getSource()).isEqualTo("REGULARIZATION");
        assertThat(saved.getValue().getTimezone()).isEqualTo("Asia/Kolkata");
        assertThat(r.getStatus()).isEqualTo("APPROVED");
        verify(exceptionService).reevaluateAndReverseIfInvalid(eq(employee), eq(day), eq(ExceptionService.REGULARIZATION_REEVALUATION_TYPES),
                eq(hr.getId()), any(), eq("ATTENDANCE_PENALTY_REVERSED"));

        RegularizationRequest other = RegularizationRequest.builder().id(UUID.randomUUID()).employeeUserId(employee)
                .attendanceDate(day).status("PENDING").build();
        when(requests.findByEmployeeUserIdInAndAttendanceDateBetween(List.of(employee), day, day)).thenReturn(List.of(r, other));
        assertThat(regularization.assess(op, RevertKind.REDO, regularization.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("Another regularization"));
    }

    // ── Penalties ────────────────────────────────────────────────────────────────────────────────

    @Test
    void appliedPenaltyRevert_waivesIt_andRedoPutsItBackInForce() {
        AttendancePenalty p = penaltyRow("PENDING_REVIEW", "PAID_LEAVE");
        RevertableOperation op = op("penalization", PenaltyRevertHandler.PENALTY_APPLIED, p.getId(),
                RevertStates.state("status", null), PenaltyRevertHandler.state(p), Map.of());

        RevertAssessment a = penalty.assess(op, RevertKind.REVERT, penalty.currentState(op, true));
        assertThat(a.blockers()).isEmpty();
        assertThat(a.target()).containsEntry("status", "REVERSED");
        assertThat(a.notes()).anyMatch(n -> n.contains("go back to the balance"));
        penalty.revert(op, ctx(RevertKind.REVERT));
        verify(penaltyService).waiveForRevert(eq(p.getId()), eq("REVERSED"), eq(hr.getId()), contains("Penalty waived by HR"));

        assertThat(penalty.assess(op, RevertKind.REDO, penalty.currentState(op, false)).target()).containsEntry("status", "PENDING_REVIEW");
        penalty.redo(op, ctx(RevertKind.REDO));
        verify(penaltyService).reinstateForRevert(eq(p.getId()), eq(Set.of("REVERSED")), eq(hr.getId()), contains("re-applied"));
    }

    @Test
    void cancelledPenaltyRevert_reinstatesIt_andRedoCancelsItAgain() {
        AttendancePenalty p = penaltyRow("CANCELLED", "LOSS_OF_PAY");
        RevertableOperation op = op("penalization", PenaltyRevertHandler.PENALTY_CANCELLED, p.getId(),
                RevertStates.state("status", "PENDING_REVIEW"), PenaltyRevertHandler.state(p), Map.of());

        RevertAssessment a = penalty.assess(op, RevertKind.REVERT, penalty.currentState(op, false));
        assertThat(a.target()).containsEntry("status", "PENDING_REVIEW");
        penalty.revert(op, ctx(RevertKind.REVERT));
        verify(penaltyService).reinstateForRevert(eq(p.getId()), eq(Set.of("CANCELLED")), eq(hr.getId()), contains("Cancellation reverted"));

        penalty.redo(op, ctx(RevertKind.REDO));
        verify(penaltyService).waiveForRevert(eq(p.getId()), eq("CANCELLED"), eq(hr.getId()), contains("cancelled again"));
    }

    @Test
    void penaltyRevert_isBlockedByLockedPayroll_andNotifiesEmployeeManagerAndOriginalActor() {
        AttendancePenalty p = penaltyRow("PENDING_REVIEW", "PAID_LEAVE");
        when(payslips.existsLockedPayslipCovering(employee, day)).thenReturn(true);
        UUID manager = UUID.randomUUID();
        when(managers.findByEmployeeUserIdAndEffectiveToIsNull(employee))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(employee).managerUserId(manager).build()));
        RevertableOperation op = op("penalization", PenaltyRevertHandler.PENALTY_APPLIED, p.getId(),
                RevertStates.state("status", null), PenaltyRevertHandler.state(p), Map.of());

        assertThat(penalty.assess(op, RevertKind.REVERT, penalty.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("3 Dec 2026") && b.contains("LOP Reversal"));
        assertThat(penalty.recipients(op, RevertKind.REVERT)).containsExactly(employee, manager, approver);
    }

    @Test
    void reinstateSupport_onlyTouchesPenaltiesStillWaived_andBlocksOnLockedPayroll() {
        AttendancePenalty waived = penaltyRow("REVERSED", "PAID_LEAVE");
        AttendancePenalty cancelled = penaltyRow("CANCELLED", "PAID_LEAVE");
        List<String> ids = List.of(waived.getId().toString(), cancelled.getId().toString());
        when(penaltyRepository.findAllById(List.of(waived.getId(), cancelled.getId()))).thenReturn(List.of(waived, cancelled));

        RevertAssessment check = support.check(ids);
        assertThat(check.blockers()).isEmpty();
        assertThat(check.notes()).anyMatch(n -> n.contains("put back in force")).anyMatch(n -> n.contains("stays cancelled"));

        assertThat(support.reinstate(ids, hr.getId(), "why")).containsExactly(waived.getId().toString());
        verify(penaltyService).reinstateForRevert(waived.getId(), Set.of("REVERSED"), hr.getId(), "why");
        verify(penaltyService, never()).reinstateForRevert(eq(cancelled.getId()), any(), any(), any());

        when(payslips.existsLockedPayslipCovering(employee, day)).thenReturn(true);
        assertThat(support.check(ids).blockers()).hasSize(1);
    }
}
