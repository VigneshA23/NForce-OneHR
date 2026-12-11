package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.LeaveCancellationService;
import com.nforce.onehr.service.LeavePayrollLocks;
import com.nforce.onehr.service.LeaveService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The Leave revert and Approval recall handlers, each with its module's services mocked. */
class LeaveAndRecallHandlersTest {

    private final LeaveRequestRepository leaveRequests = mock(LeaveRequestRepository.class);
    private final LeaveService leaveService = mock(LeaveService.class);
    private final LeaveCancellationService cancellations = mock(LeaveCancellationService.class);
    private final AttendanceRequestRepository attendanceRequests = mock(AttendanceRequestRepository.class);
    private final OvertimeRequestRepository overtimeRequests = mock(OvertimeRequestRepository.class);
    private final RegularizationRequestRepository regularizations = mock(RegularizationRequestRepository.class);
    private final OtCalculationRepository otCalculations = mock(OtCalculationRepository.class);
    private final EmployeeManagerHistoryRepository managers = mock(EmployeeManagerHistoryRepository.class);
    private final LeavePayrollLocks payrollLocks = mock(LeavePayrollLocks.class);
    private final AuditService audit = mock(AuditService.class);
    private final PenaltyReinstateSupport penaltySupport = mock(PenaltyReinstateSupport.class);

    private final LeaveRevertHandler leaveHandler = new LeaveRevertHandler(leaveRequests, leaveService, cancellations);
    private final ApprovalRecallHandler recall = new ApprovalRecallHandler(leaveRequests, leaveService, cancellations,
            attendanceRequests, overtimeRequests, regularizations, otCalculations, managers, payrollLocks, audit, penaltySupport);

    private final UUID employee = UUID.randomUUID();
    private final UUID approver = UUID.randomUUID();
    private final User hr = User.builder().id(UUID.randomUUID()).email("hr@x.test").build();
    private LeaveType annual;

    @BeforeEach
    void setUp() {
        annual = new LeaveType();
        annual.setId(UUID.randomUUID());
        annual.setName("Annual Leave");
        annual.setClassification("PAID");
        when(payrollLocks.lockedCycles(any(), any(), any())).thenReturn(List.of());
        when(leaveService.lockedPayrollCycles(any())).thenReturn(List.of());
        when(cancellations.payrollImpactOfCancelling(any())).thenReturn(new LeaveCancellationService.PayrollImpact(List.of(), List.of()));
        when(penaltySupport.check(any())).thenReturn(new RevertAssessment(List.of(), List.of(), Map.of()));
    }

    private RevertableOperation op(String module, String type, UUID target, Map<String, Object> before, Map<String, Object> after) {
        return RevertableOperation.builder().id(UUID.randomUUID()).module(module).operationType(type)
                .targetType("X").targetId(target.toString()).subjectUserId(employee).actorId(approver)
                .performedAt(Instant.now()).beforeState(RevertStates.write(before)).afterState(RevertStates.write(after))
                .status(RevertableOperation.ACTIVE).version(0L).build();
    }

    private LeaveRequest leave(String status) {
        LeaveRequest r = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employee).leaveType(annual)
                .startDate(LocalDate.of(2026, 12, 14)).endDate(LocalDate.of(2026, 12, 15)).totalDays(new BigDecimal("2"))
                .status(status).decidedBy(approver).build();
        when(leaveRequests.findById(r.getId())).thenReturn(Optional.of(r));
        when(leaveRequests.findLockedById(r.getId())).thenReturn(Optional.of(r));
        return r;
    }

    // ── Leave revert ─────────────────────────────────────────────────────────────────────────────

    @Test
    void leaveRevert_cancelsTheWholeLeave_throughTheHrCancellationPath() {
        LeaveRequest r = leave("APPROVED");
        RevertableOperation op = op("leave", "LEAVE_APPROVED", r.getId(), Map.of("status", "PENDING"), LeaveService.revertState(r));

        RevertAssessment a = leaveHandler.assess(op, RevertKind.REVERT, leaveHandler.currentState(op, true));
        assertThat(a.blockers()).isEmpty();
        assertThat(a.target()).containsEntry("status", "CANCELLED");
        assertThat(a.notes()).anyMatch(n -> n.contains("go back to the Annual Leave balance"));
        verify(leaveRequests).findLockedById(r.getId());

        leaveHandler.revert(op, new RevertContext(hr, "Approved by mistake, wrong dates", RevertKind.REVERT, Instant.now()));
        verify(cancellations).applyHrCancellation(r, r.getStartDate(), r.getEndDate(), "Reverted: Approved by mistake, wrong dates", hr);
    }

    @Test
    void leaveRevert_isBlockedByAPendingCancellation_andBySubmittedPayroll() {
        LeaveRequest r = leave("APPROVED");
        RevertableOperation op = op("leave", "LEAVE_APPROVED", r.getId(), Map.of("status", "PENDING"), LeaveService.revertState(r));
        when(cancellations.hasPendingCancellation(r.getId())).thenReturn(true);
        when(cancellations.payrollImpactOfCancelling(r)).thenReturn(new LeaveCancellationService.PayrollImpact(
                List.of("2 unpaid day(s) fall in the submitted payroll."), List.of("arrears note")));

        RevertAssessment a = leaveHandler.assess(op, RevertKind.REVERT, leaveHandler.currentState(op, false));
        assertThat(a.blockers()).hasSize(2).anyMatch(b -> b.contains("waiting for approval")).anyMatch(b -> b.contains("submitted payroll"));
        assertThat(a.notes()).contains("arrears note");
    }

    @Test
    void leaveRevert_tellsTheEmployee_theApprover_andTheManager() {
        LeaveRequest r = leave("APPROVED");
        UUID manager = UUID.randomUUID();
        when(leaveService.approverRecipients(employee)).thenReturn(List.of(manager));
        RevertableOperation op = op("leave", "LEAVE_APPROVED", r.getId(), Map.of(), LeaveService.revertState(r));
        assertThat(leaveHandler.recipients(op, RevertKind.REVERT)).containsExactly(employee, approver, manager);
    }

    // ── Approval recall ──────────────────────────────────────────────────────────────────────────

    @Test
    void recallOfAnApprovedLeave_goesThroughLeaveService_andIsBlockedByProcessedPayroll() {
        LeaveRequest r = leave("APPROVED");
        RevertableOperation op = op("approvals", "LEAVE_DECISION", r.getId(), Map.of("status", "PENDING"), LeaveService.revertState(r));
        RevertAssessment ok = recall.assess(op, RevertKind.REVERT, recall.currentState(op, false));
        assertThat(ok.blockers()).isEmpty();
        assertThat(ok.target()).containsEntry("status", "PENDING").containsEntry("decidedBy", null);

        recall.revert(op, new RevertContext(hr, "Approved without the cover plan", RevertKind.REVERT, Instant.now()));
        verify(leaveService).recallDecision(r, hr, "Approved without the cover plan");

        when(leaveService.lockedPayrollCycles(r)).thenReturn(List.of("1 Dec 2026 to 31 Dec 2026"));
        when(cancellations.hasPendingCancellation(r.getId())).thenReturn(false);
        RevertAssessment locked = recall.assess(op, RevertKind.REVERT, recall.currentState(op, false));
        assertThat(locked.blockers()).singleElement().asString().contains("already processed");
    }

    @Test
    void recallOfARejectedLeave_isBlocked_whenAnotherRequestNowCoversTheDates() {
        LeaveRequest r = leave("REJECTED");
        LeaveRequest other = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employee).leaveType(annual)
                .startDate(r.getStartDate()).endDate(r.getStartDate()).totalDays(BigDecimal.ONE).status("PENDING").build();
        when(leaveRequests.findActiveInRange(eq(employee), any(), eq(r.getStartDate()), eq(r.getEndDate()))).thenReturn(List.of(r, other));
        RevertableOperation op = op("approvals", "LEAVE_DECISION", r.getId(), Map.of("status", "PENDING"), LeaveService.revertState(r));
        assertThat(recall.assess(op, RevertKind.REVERT, recall.currentState(op, false)).blockers())
                .singleElement().asString().startsWith("Another leave request");
    }

    @Test
    void recallOfAWfhDecision_restoresThePendingState_exactlyAsRecorded() {
        AttendanceRequest r = AttendanceRequest.builder().id(UUID.randomUUID()).employeeUserId(employee).assignedApproverId(approver)
                .requestType("WFH").requestDate(LocalDate.of(2026, 12, 10)).status("REJECTED").reviewedBy(approver)
                .reviewedAt(LocalDateTime.of(2026, 12, 9, 10, 0, 0, 123_456_789)).reviewComment("No").build();
        when(attendanceRequests.findById(r.getId())).thenReturn(Optional.of(r));
        when(attendanceRequests.findLockedById(r.getId())).thenReturn(Optional.of(r));
        when(attendanceRequests.findByEmployeeUserIdAndRequestTypeAndRequestDate(employee, "WFH", r.getRequestDate())).thenReturn(List.of(r));
        Map<String, Object> before = RevertStates.state("status", "PENDING", "reviewedBy", null, "reviewedAt", null, "reviewComment", null);
        RevertableOperation op = op("approvals", "ATTENDANCE_REQUEST_DECISION", r.getId(), before, RevertSnapshots.decision(r));

        // the recorded decision time (ms) still matches what is read back (the DB keeps at most µs)
        assertThat(RevertStates.differingFields(RevertStates.read(op.getAfterState()), recall.currentState(op, true))).isEmpty();
        RevertAssessment a = recall.assess(op, RevertKind.REVERT, recall.currentState(op, false));
        assertThat(a.blockers()).isEmpty();

        recall.revert(op, new RevertContext(hr, "Rejected by mistake, policy allows it", RevertKind.REVERT, Instant.now()));
        assertThat(r.getStatus()).isEqualTo("PENDING");
        assertThat(r.getReviewedBy()).isNull();
        assertThat(r.getReviewedAt()).isNull();
        assertThat(r.getReviewComment()).isNull();
        verify(attendanceRequests).save(r);
        verify(audit).log(eq(hr.getId()), eq("ATTENDANCE_REQUEST_RECALLED"), eq(employee), any(), contains("policy allows it"));
        assertThat(recall.recipients(op, RevertKind.REVERT)).containsExactly(employee, approver);
    }

    @Test
    void recallOfAPartialDayApproval_putsTheWaivedPenaltiesBackInForce() {
        AttendanceRequest r = AttendanceRequest.builder().id(UUID.randomUUID()).employeeUserId(employee)
                .requestType("PARTIAL_DAY").requestDate(LocalDate.of(2026, 12, 10)).status("APPROVED").build();
        when(attendanceRequests.findById(r.getId())).thenReturn(Optional.of(r));
        RevertableOperation op = op("approvals", "ATTENDANCE_REQUEST_DECISION", r.getId(), Map.of("status", "PENDING"), RevertSnapshots.decision(r));
        String penaltyId = UUID.randomUUID().toString();
        op.setSideEffects(RevertStates.write(Map.of("reversedPenaltyIds", List.of(penaltyId))));
        when(penaltySupport.check(List.of(penaltyId)))
                .thenReturn(new RevertAssessment(List.of("payroll locked"), List.of("put back in force"), Map.of()));

        RevertAssessment a = recall.assess(op, RevertKind.REVERT, recall.currentState(op, false));
        assertThat(a.blockers()).contains("payroll locked");
        assertThat(a.notes()).contains("put back in force");

        recall.revert(op, new RevertContext(hr, "Approved by mistake, no partial day", RevertKind.REVERT, Instant.now()));
        assertThat(r.getStatus()).isEqualTo("PENDING");
        verify(penaltySupport).reinstate(eq(List.of(penaltyId)), eq(hr.getId()), contains("no partial day"));
    }

    @Test
    void recallOfOvertime_isBlocked_onceTheOvertimeIsInAPayrollRun() {
        OvertimeRequest r = OvertimeRequest.builder().id(UUID.randomUUID()).employeeUserId(employee)
                .workDate(LocalDate.of(2026, 12, 6)).status("APPROVED").reviewedBy(approver).build();
        when(overtimeRequests.findById(r.getId())).thenReturn(Optional.of(r));
        RevertableOperation op = op("approvals", "OVERTIME_DECISION", r.getId(), Map.of("status", "PENDING"), RevertSnapshots.decision(r));
        assertThat(recall.assess(op, RevertKind.REVERT, recall.currentState(op, false)).blockers()).isEmpty();

        OtCalculation calc = new OtCalculation();
        calc.setPayrollRunId(UUID.randomUUID());
        when(otCalculations.findByEmployeeUserIdAndWorkDate(employee, r.getWorkDate())).thenReturn(Optional.of(calc));
        assertThat(recall.assess(op, RevertKind.REVERT, recall.currentState(op, false)).blockers())
                .singleElement().asString().contains("already in a payroll run");
    }

    @Test
    void recallOfARejectedRegularization_returnsItToTheStageItWasRejectedAt() {
        LocalDateTime stage1 = LocalDateTime.of(2026, 12, 2, 9, 30);
        RegularizationRequest r = RegularizationRequest.builder().id(UUID.randomUUID()).employeeUserId(employee)
                .attendanceDate(LocalDate.of(2026, 12, 1)).status("REJECTED").reviewedBy(hr.getId())
                .reviewedAt(LocalDateTime.of(2026, 12, 3, 11, 0)).reviewComment("Not justified").build();
        when(regularizations.findById(r.getId())).thenReturn(Optional.of(r));
        when(regularizations.findByEmployeeUserIdOrderByCreatedAtDesc(employee)).thenReturn(List.of(r));
        Map<String, Object> before = RevertStates.state("status", "PARTIALLY_APPROVED", "reviewedBy", approver,
                "reviewedAt", stage1, "reviewComment", "Looks fine");
        RevertableOperation op = op("approvals", "REGULARIZATION_REJECTED", r.getId(), before, RevertSnapshots.decision(r));

        RevertAssessment a = recall.assess(op, RevertKind.REVERT, recall.currentState(op, false));
        assertThat(a.blockers()).isEmpty();
        assertThat(a.notes()).anyMatch(n -> n.contains("HR for the final approval"));

        recall.revert(op, new RevertContext(hr, "Rejected the wrong day's request", RevertKind.REVERT, Instant.now()));
        assertThat(r.getStatus()).isEqualTo("PARTIALLY_APPROVED");
        assertThat(r.getReviewedBy()).isEqualTo(approver);
        assertThat(r.getReviewedAt()).isEqualTo(stage1);
        assertThat(r.getReviewComment()).isEqualTo("Looks fine");
    }
}
