package com.nforce.onehr.service;

import com.nforce.onehr.dto.LeaveApprovalStepDto;
import com.nforce.onehr.dto.payroll.LeaveAttendanceDtos.*;
import com.nforce.onehr.dto.LeaveRequestResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** PRK-03: Leave Applied rows, approve/reject through the Leave module, and the LOP Summary breakdown. */
@ExtendWith(MockitoExtension.class)
class PayrollRunLeaveAttendanceServiceTest {

    @Mock private PayrollRunRepository runRepository;
    @Mock private PayrollRunEligibilityService eligibilityService;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private LeaveService leaveService;
    @Mock private LeaveApprovalChainService approvalChainService;
    @Mock private PayrollRunReviewItemRepository reviewItemRepository;
    @Mock private PayrollRunReviewService reviewService;
    @Mock private PayrollLopCalculationRepository lopRepository;
    @Mock private PayrollLopCalculationService lopCalculationService;
    @Mock private LopReversalService lopReversalService;
    @Mock private PayrollRunStepService stepService;

    private PayrollRunLeaveAttendanceService service;
    private final UUID runId = UUID.randomUUID();
    private final UUID empId = UUID.randomUUID();
    private final UUID approverId = UUID.randomUUID();
    private final LocalDate start = LocalDate.of(2026, 11, 26);
    private final LocalDate end = LocalDate.of(2026, 12, 25);
    private PayrollRun run;

    @BeforeEach
    void setUp() {
        service = new PayrollRunLeaveAttendanceService(runRepository, eligibilityService, leaveRequestRepository, employeeRepository,
                userRepository, leaveService, approvalChainService, reviewItemRepository, reviewService, lopRepository,
                lopCalculationService, lopReversalService, stepService);
        run = PayrollRun.builder().id(runId).payGroupId(UUID.randomUUID()).cycleStart(start).cycleEnd(end).status(PayrollRunStatus.OPEN).build();
        lenient().when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        lenient().when(eligibilityService.eligibleEmployeeIds(run)).thenReturn(List.of(empId));
        Employee e = new Employee();
        e.setUserId(empId); e.setFullName("Asha Rao"); e.setEmployeeCode("E-101");
        lenient().when(employeeRepository.findAllById(anyCollection())).thenReturn(List.of(e));
        lenient().when(userRepository.findAllById(anyCollection())).thenReturn(List.of());
        lenient().when(reviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.LEAVE_APPLIED)).thenReturn(List.of());
    }

    private LeaveRequest leave(String status, boolean paid, boolean half) {
        LeaveType type = LeaveType.builder().name(paid ? "Casual Leave" : "Loss of Pay")
                .classification(paid ? LeaveTypeClassification.PAID : LeaveTypeClassification.UNPAID).build();
        return LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(empId).leaveType(type)
                .startDate(start.plusDays(3)).endDate(start.plusDays(3)).halfDay(half).totalDays(new BigDecimal(half ? "0.5" : "1"))
                .status(status).build();
    }

    @Test
    void leaveApplied_listsPaidAndUnpaid_inEveryStatus_withPenaltyApprovedByPolicy() {
        LeaveRequest approved = leave("APPROVED", true, false);
        approved.setDecidedBy(approverId);
        LeaveRequest pending = leave("PENDING", false, true);
        when(leaveRequestRepository.findInCycle(anyCollection(), anyCollection(), eq(start), eq(end))).thenReturn(List.of(approved, pending));
        when(approvalChainService.stepsFor(anyCollection())).thenReturn(Map.of(pending.getId(), List.of(
                new LeaveApprovalStepDto(1, "MANAGER", "Manager", "M", "APPROVED", null, null, null, null, null, null, null),
                new LeaveApprovalStepDto(2, "HR", "HR", "H", "PENDING", null, null, null, null, null, null, null))));
        when(leaveService.currentApproverRecipients(pending)).thenReturn(List.of(approverId));
        Employee approver = new Employee();
        approver.setUserId(approverId); approver.setFullName("Vik Manager");
        when(employeeRepository.findAllById(anyCollection())).thenReturn(List.of(approver));
        PayrollRunReviewItem penalty = PayrollRunReviewItem.builder().id(UUID.randomUUID()).employeeId(empId)
                .stepType(PayrollRunReviewStepType.LEAVE_APPLIED).sourceType(PayrollReviewItemSourceType.PENALTY)
                .itemDate(start.plusDays(5)).days(new BigDecimal("0.5")).decision(LeaveReviewDecision.PENDING).build();
        when(reviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.LEAVE_APPLIED)).thenReturn(List.of(penalty));

        List<LeaveAppliedRow> rows = service.leaveApplied(runId, null, null, null);

        assertEquals(3, rows.size());
        LeaveAppliedRow pend = rows.stream().filter(r -> r.getId().equals(pending.getId())).findFirst().orElseThrow();
        assertEquals("PARTIALLY_APPROVED", pend.getStatus());
        assertTrue(pend.isActionable());
        assertTrue(pend.isHalfDay());
        assertEquals("UNPAID", pend.getClassification());
        LeaveAppliedRow appr = rows.stream().filter(r -> r.getId().equals(approved.getId())).findFirst().orElseThrow();
        assertEquals("APPROVED", appr.getStatus());
        assertFalse(appr.isActionable());
        LeaveAppliedRow pen = rows.stream().filter(r -> "PENALTY".equals(r.getKind())).findFirst().orElseThrow();
        assertEquals("Attendance Penalisation Policy", pen.getApprover());
        assertTrue(pen.isActionable());
    }

    @Test
    void leaveApplied_filtersByStatusAndSearchesNameOrEmployeeNumber() {
        LeaveRequest approved = leave("APPROVED", true, false);
        LeaveRequest pending = leave("PENDING", true, false);
        when(leaveRequestRepository.findInCycle(anyCollection(), anyCollection(), any(), any())).thenReturn(List.of(approved, pending));
        when(approvalChainService.stepsFor(anyCollection())).thenReturn(Map.of());
        when(leaveService.currentApproverRecipients(pending)).thenReturn(List.of());

        assertEquals(1, service.leaveApplied(runId, null, "PENDING", null).size());
        assertEquals(2, service.leaveApplied(runId, null, null, "e-101").size());
        assertEquals(2, service.leaveApplied(runId, "casual leave", null, "asha").size());
        assertTrue(service.leaveApplied(runId, null, null, "nobody").isEmpty());
    }

    @Test
    void decide_approvesThroughTheLeaveModuleAndRefreshesLop() {
        UUID id = UUID.randomUUID();
        when(leaveService.approve(id, "hr@test.com")).thenReturn(LeaveRequestResponse.builder().employeeUserId(empId).build());
        DecideLeaveAppliedRequest req = new DecideLeaveAppliedRequest();
        req.setLeaveRequestIds(List.of(id)); req.setDecision("APPROVED");

        DecideLeaveAppliedResponse res = service.decide(runId, req, "hr@test.com");

        assertEquals(List.of(id), res.getSucceeded());
        assertTrue(res.getFailed().isEmpty());
        verify(lopCalculationService).recompute(any(), eq("hr@test.com"));
        verify(stepService).touchAs(runId, PayrollRunStep.LEAVE_ATTENDANCE, "hr@test.com");
    }

    @Test
    void decide_reportsLeaveTheLeaveModuleRefuses_withoutStoppingTheOthers() {
        UUID bad = UUID.randomUUID(), good = UUID.randomUUID();
        when(leaveService.approve(bad, "hr@test.com")).thenThrow(new IllegalStateException("Already decided"));
        when(leaveService.approve(good, "hr@test.com")).thenReturn(LeaveRequestResponse.builder().employeeUserId(empId).build());
        DecideLeaveAppliedRequest req = new DecideLeaveAppliedRequest();
        req.setLeaveRequestIds(List.of(bad, good)); req.setDecision("APPROVED");

        DecideLeaveAppliedResponse res = service.decide(runId, req, "hr@test.com");

        assertEquals(List.of(good), res.getSucceeded());
        assertEquals(1, res.getFailed().size());
        assertEquals("Already decided", res.getFailed().get(0).getReason());
    }

    @Test
    void decide_rejectNeedsAReason_andLockedRunsAreReadOnly() {
        DecideLeaveAppliedRequest req = new DecideLeaveAppliedRequest();
        req.setLeaveRequestIds(List.of(UUID.randomUUID())); req.setDecision("REJECTED");
        assertThrows(IllegalArgumentException.class, () -> service.decide(runId, req, "hr@test.com"));
        verifyNoInteractions(leaveService);

        run.setStatus(PayrollRunStatus.LOCKED);
        req.setReason("Not eligible");
        assertThrows(IllegalStateException.class, () -> service.decide(runId, req, "hr@test.com"));
        verifyNoInteractions(leaveService);
    }

    @Test
    void lopSummary_splitsLopBySource_andShowsTheOverrideWithWhoAndWhy() {
        UUID overrider = UUID.randomUUID();
        PayrollLopCalculation calc = PayrollLopCalculation.builder().employeeId(empId).cycleStart(start).cycleEnd(end)
                .unpaidLeaveDays(new BigDecimal("2")).penaltyLopDays(new BigDecimal("1")).computedLopDays(new BigDecimal("4.5"))
                .overrideLopDays(new BigDecimal("3")).overrideReason("Approved by CFO").overriddenBy(overrider)
                .overriddenAt(LocalDateTime.of(2026, 12, 10, 9, 0)).build();
        when(lopRepository.findByEmployeeIdAndCycleStartAndCycleEnd(empId, start, end)).thenReturn(Optional.of(calc));
        Employee boss = new Employee();
        boss.setUserId(overrider); boss.setFullName("Priya HR");
        when(employeeRepository.findAllById(anyCollection())).thenAnswer(inv -> {
            Collection<UUID> ids = inv.getArgument(0);
            Employee e = new Employee(); e.setUserId(empId); e.setFullName("Asha Rao"); e.setEmployeeCode("E-101");
            return ids.contains(overrider) ? List.of(boss) : List.of(e);
        });

        List<LopSummaryRow> rows = service.lopSummary(runId, null);

        assertEquals(1, rows.size());
        LopSummaryRow r = rows.get(0);
        assertEquals(0, new BigDecimal("1.5").compareTo(r.getNoAttendanceLopDays()));
        assertEquals(0, new BigDecimal("3").compareTo(r.getFinalLopDays()));
        assertEquals("Priya HR", r.getOverriddenByName());
        assertEquals("Approved by CFO", r.getOverrideReason());
    }
}
