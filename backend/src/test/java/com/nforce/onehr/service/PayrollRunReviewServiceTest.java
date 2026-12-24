package com.nforce.onehr.service;

import com.nforce.onehr.dto.attendance.PenaltyCancelResultResponse;
import com.nforce.onehr.dto.payroll.*;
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
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Pure Mockito unit tests — same approach as the rest of this epic's service tests. */
@ExtendWith(MockitoExtension.class)
class PayrollRunReviewServiceTest {

    @Mock private PayrollRunReviewItemRepository payrollRunReviewItemRepository;
    @Mock private PayrollRunRepository payrollRunRepository;
    @Mock private AttendancePenaltyService attendancePenaltyService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private com.nforce.onehr.repository.AttendancePenaltyDisputeRepository penaltyDisputeRepository;
    @Mock private PayrollRunEventService eventService;
    @Mock private PayrollRunStepService stepService;
    @Mock private PayrollRunEligibilityService eligibilityService;
    @Mock private PayrollLopCalculationService lopCalculationService;
    @Mock private LeaveDebtService leaveDebtService;
    @Mock private com.nforce.onehr.repository.LeaveBalanceRepository leaveBalanceRepository;
    @Mock private PayrollAbsenceLeaveService absenceLeaveService;

    private PayrollRunReviewService service;

    private final UUID actorId = UUID.randomUUID();
    private final String actorEmail = "hr.admin@test.com";
    private final UUID runId = UUID.randomUUID();
    private final UUID employeeId = UUID.randomUUID();

    private final LocalDate cycleStart = LocalDate.of(2026, 10, 26);
    private final LocalDate cycleEnd = LocalDate.of(2026, 11, 25);
    private final PayCycleWindow window = new PayCycleWindow(cycleStart, cycleEnd);

    @BeforeEach
    void setUp() {
        service = new PayrollRunReviewService(payrollRunReviewItemRepository, payrollRunRepository,
                attendancePenaltyService, employeeRepository, userRepository, auditService, auditSnapshot, penaltyDisputeRepository, eventService, stepService, eligibilityService, lopCalculationService,
                leaveDebtService, leaveBalanceRepository, absenceLeaveService);

        User actor = User.builder().id(actorId).email(actorEmail).build();
        lenient().when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
        lenient().when(employeeRepository.findById(any())).thenReturn(Optional.empty());
        lenient().when(userRepository.findById(any())).thenReturn(Optional.empty());

        lenient().when(payrollRunReviewItemRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(payrollRunReviewItemRepository.save(any(PayrollRunReviewItem.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private PayrollRun run() {
        return PayrollRun.builder().id(runId).status(PayrollRunStatus.PROCESSED).build();
    }

    @Test
    void generateItemsForEmployee_createsPenaltyAndNoAttendanceItems_butNoItemForUnpaidLeave() {
        LeaveType unpaid = LeaveType.builder().id(UUID.randomUUID()).name("Unpaid Leave").build();
        LeaveRequest leaveRequest = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(unpaid).startDate(LocalDate.of(2026, 10, 28)).endDate(LocalDate.of(2026, 10, 28))
                .totalDays(new BigDecimal("1")).status("APPROVED").build();

        AttendancePenalty penalty = AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .incidentDate(LocalDate.of(2026, 10, 30)).status(AttendancePenaltyStatus.PENDING_REVIEW)
                .lopDays(new BigDecimal("0.50")).build();

        LocalDate noAttendanceDate = LocalDate.of(2026, 11, 2);
        PayrollLopCalculationResponse lop = PayrollLopCalculationResponse.builder()
                .needsManualReviewDates(List.of(noAttendanceDate)).build();

        service.generateItemsForEmployee(run(), employeeId, window, lop, List.of(leaveRequest), List.of(penalty));

        // The ordering this story depends on: delete-then-recreate, never the other way round —
        // see this method's own Javadoc for the regenerate bug that ordering it backwards caused
        // (a MARK_LOP/REJECTED decision wiped before PayrollLopCalculationService ever read it).
        verify(payrollRunReviewItemRepository).deleteByPayrollRunIdAndEmployeeId(runId, employeeId);
        org.mockito.ArgumentCaptor<List<PayrollRunReviewItem>> captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(payrollRunReviewItemRepository).saveAll(captor.capture());
        List<PayrollRunReviewItem> items = captor.getValue();
        // PRK-03: the unpaid leave request itself is listed by the Leave Applied step, so it is not a review item.
        assertEquals(2, items.size());

        assertTrue(items.stream().noneMatch(i -> PayrollReviewItemSourceType.LEAVE_UNPAID.equals(i.getSourceType())));

        PayrollRunReviewItem penaltyItem = items.stream().filter(i -> PayrollReviewItemSourceType.PENALTY.equals(i.getSourceType())).findFirst().orElseThrow();
        assertEquals(PayrollRunReviewStepType.LEAVE_APPLIED, penaltyItem.getStepType());
        assertEquals(penalty.getId(), penaltyItem.getSourceId());
        assertEquals(0, new BigDecimal("0.50").compareTo(penaltyItem.getDays()));

        PayrollRunReviewItem noAttendanceItem = items.stream().filter(i -> PayrollRunReviewStepType.NO_ATTENDANCE.equals(i.getStepType())).findFirst().orElseThrow();
        assertEquals(PayrollReviewItemSourceType.NO_ATTENDANCE, noAttendanceItem.getSourceType());
        assertNull(noAttendanceItem.getSourceId());
        assertEquals(noAttendanceDate, noAttendanceItem.getItemDate());
        assertEquals(0, BigDecimal.ONE.compareTo(noAttendanceItem.getDays()));
        assertEquals(NoAttendanceReviewDecision.PENDING, noAttendanceItem.getDecision());
    }

    @Test
    void generateItemsForEmployee_nullNeedsManualReviewDates_doesNotThrow() {
        PayrollLopCalculationResponse lop = PayrollLopCalculationResponse.builder().build();

        assertDoesNotThrow(() -> service.generateItemsForEmployee(run(), employeeId, window, lop, List.of(), List.of()));
    }

    @Test
    void generateItemsForEmployee_listsLeaveDebts_keepingADecisionMadeForTheSameDays() {
        LeaveType paid = LeaveType.builder().id(UUID.randomUUID()).name("Paid Leave").build();
        LeaveBalance balance = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(paid).year(2026)
                .totalDays(new BigDecimal("6")).usedDays(new BigDecimal("10")).build();
        LeaveDebtSettlement decided = LeaveDebtSettlement.builder().id(UUID.randomUUID()).decision(LeaveDebtSettlement.WAIVE)
                .comment("Approved by manager").decidedBy(actorId).decidedAt(LocalDateTime.now()).days(new BigDecimal("3")).build();
        List<LeaveDebtService.ReviewLine> lines = List.of(new LeaveDebtService.ReviewLine(
                new LeaveDebtService.Debt(balance, new BigDecimal("3"), BigDecimal.ZERO, new BigDecimal("3")), Optional.of(decided)));
        when(leaveDebtService.reviewLines(runId, employeeId, cycleEnd)).thenReturn(lines);

        service.generateItemsForEmployee(run(), employeeId, window, PayrollLopCalculationResponse.builder().build(), List.of(), List.of());

        verify(leaveDebtService).pruneDecisions(runId, employeeId, lines);
        org.mockito.ArgumentCaptor<List<PayrollRunReviewItem>> captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(payrollRunReviewItemRepository).saveAll(captor.capture());
        PayrollRunReviewItem item = captor.getValue().get(0);
        assertEquals(PayrollRunReviewStepType.LEAVE_DEBT, item.getStepType());
        assertEquals(PayrollReviewItemSourceType.LEAVE_DEBT, item.getSourceType());
        assertEquals(balance.getId(), item.getSourceId());
        assertEquals(0, new BigDecimal("3").compareTo(item.getDays()));
        assertTrue(item.getLeaveTypeName().startsWith("Paid Leave ("), item.getLeaveTypeName());
        assertEquals(LeaveDebtSettlement.WAIVE, item.getDecision());
        assertEquals("Approved by manager", item.getComment());
    }

    @Test
    void decideLeaveDebt_recordsTheDecisionForTheItemsDays() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        LeaveType paid = LeaveType.builder().id(UUID.randomUUID()).name("Paid Leave").build();
        LeaveBalance balance = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(paid).year(2026).build();
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run()).employeeId(employeeId)
                .stepType(PayrollRunReviewStepType.LEAVE_DEBT).sourceType(PayrollReviewItemSourceType.LEAVE_DEBT)
                .sourceId(balance.getId()).itemDate(cycleEnd).days(new BigDecimal("2.5")).decision(LeaveReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findById(item.getId())).thenReturn(Optional.of(item));
        when(leaveBalanceRepository.findById(balance.getId())).thenReturn(Optional.of(balance));
        when(leaveDebtService.decide(runId, balance, new BigDecimal("2.5"), LeaveDebtSettlement.MARK_LOP, null, actorId))
                .thenReturn(LeaveDebtSettlement.builder().decision(LeaveDebtSettlement.MARK_LOP).decidedAt(LocalDateTime.now()).build());
        DecideLeaveDebtRequest req = new DecideLeaveDebtRequest();
        req.setDecision(LeaveDebtSettlement.MARK_LOP);

        service.decideLeaveDebt(runId, item.getId(), req, actorEmail);

        assertEquals(LeaveDebtSettlement.MARK_LOP, item.getDecision());
        assertEquals(actorId, item.getDecidedBy());
        verify(auditService).log(eq(actorId), eq("PAYROLL_RUN_REVIEW_LEAVE_DEBT_DECIDED"), any(), any(), any());
    }

    @Test
    void decideLeaveDebt_onAnotherKindOfItem_rejected() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run()).employeeId(employeeId)
                .stepType(PayrollRunReviewStepType.NO_ATTENDANCE).decision(NoAttendanceReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findById(item.getId())).thenReturn(Optional.of(item));
        DecideLeaveDebtRequest req = new DecideLeaveDebtRequest();
        req.setDecision(LeaveDebtSettlement.MARK_LOP);

        assertThrows(IllegalArgumentException.class, () -> service.decideLeaveDebt(runId, item.getId(), req, actorEmail));
        verifyNoInteractions(leaveDebtService);
    }

    private PayrollRunReviewItem noAttendance(LocalDate date, String decision, String applied) {
        return PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run()).employeeId(employeeId)
                .stepType(PayrollRunReviewStepType.NO_ATTENDANCE).sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE)
                .itemDate(date).days(BigDecimal.ONE).decision(decision).appliedDecision(applied).comment("Never came").decidedBy(actorId)
                .decidedAt(LocalDateTime.of(2026, 11, 26, 10, 0)).build();
    }

    @Test
    void generateItemsForEmployee_processingAgain_keepsWhatHrAlreadyDecided() {
        LocalDate decidedDate = LocalDate.of(2026, 11, 2);
        LocalDate newDate = LocalDate.of(2026, 11, 3);
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndEmployeeId(runId, employeeId))
                .thenReturn(List.of(noAttendance(decidedDate, NoAttendanceReviewDecision.MARK_LOP, NoAttendanceReviewDecision.PENDING)));

        service.generateItemsForEmployee(run(), employeeId, window,
                PayrollLopCalculationResponse.builder().needsManualReviewDates(List.of(decidedDate, newDate)).build(), List.of(), List.of());

        org.mockito.ArgumentCaptor<List<PayrollRunReviewItem>> captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(payrollRunReviewItemRepository).saveAll(captor.capture());
        PayrollRunReviewItem kept = captor.getValue().stream().filter(i -> decidedDate.equals(i.getItemDate())).findFirst().orElseThrow();
        assertEquals(NoAttendanceReviewDecision.MARK_LOP, kept.getDecision());
        assertEquals(NoAttendanceReviewDecision.MARK_LOP, kept.getAppliedDecision()); // now in the payslip
        assertEquals("Never came", kept.getComment());
        assertEquals(actorId, kept.getDecidedBy());
        PayrollRunReviewItem fresh = captor.getValue().stream().filter(i -> newDate.equals(i.getItemDate())).findFirst().orElseThrow();
        assertEquals(NoAttendanceReviewDecision.PENDING, fresh.getDecision());
    }

    private java.util.Set<UUID> toProcessAgain(String lopOnPayslip, PayrollRunReviewItem... items) {
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.NO_ATTENDANCE)).thenReturn(List.of(items));
        return service.employeesToProcessAgain(run(), List.of(Payslip.builder().employeeId(employeeId).lopDays(new BigDecimal(lopOnPayslip)).build()));
    }

    @Test
    void employeesToProcessAgain_lossOfPayMarkedAfterProcessing_untilThePayslipHasIt() {
        LocalDate date = LocalDate.of(2026, 11, 2);
        assertEquals(java.util.Set.of(employeeId), toProcessAgain("0", noAttendance(date, NoAttendanceReviewDecision.MARK_LOP, NoAttendanceReviewDecision.PENDING)));
        assertEquals(java.util.Set.of(employeeId), toProcessAgain("1", noAttendance(date, NoAttendanceReviewDecision.NO_ACTION, NoAttendanceReviewDecision.MARK_LOP)));
        assertEquals(java.util.Set.of(), toProcessAgain("1", noAttendance(date, NoAttendanceReviewDecision.MARK_LOP, NoAttendanceReviewDecision.MARK_LOP)));
        assertEquals(java.util.Set.of(), toProcessAgain("0", noAttendance(date, NoAttendanceReviewDecision.NO_ACTION, NoAttendanceReviewDecision.PENDING)));
    }

    @Test
    void employeesToProcessAgain_lossOfPayOverriddenAfterProcessing() {
        when(lopCalculationService.effectiveLopDays(java.util.Set.of(employeeId), null, null)).thenReturn(java.util.Map.of(employeeId, new BigDecimal("2.00")));

        assertEquals(java.util.Set.of(employeeId), toProcessAgain("3"));
        assertEquals(java.util.Set.of(), toProcessAgain("2"));
    }

    @Test
    void deleteUndecidedExcept_neverPassesAnEmptyListToTheQuery() {
        service.deleteUndecidedExcept(runId, List.of());
        verify(payrollRunReviewItemRepository).deletePendingExcept(eq(runId), argThat(ids -> !ids.isEmpty()));

        service.deleteUndecidedExcept(runId, List.of(employeeId));
        verify(payrollRunReviewItemRepository).deletePendingExcept(runId, List.of(employeeId));
    }

    @Test
    void isStepComplete_noPendingItems_true() {
        when(payrollRunReviewItemRepository.existsByPayrollRunIdAndStepTypeAndDecision(
                runId, PayrollRunReviewStepType.LEAVE_APPLIED, LeaveReviewDecision.PENDING)).thenReturn(false);

        assertTrue(service.isStepComplete(runId, PayrollRunReviewStepType.LEAVE_APPLIED));
    }

    @Test
    void isStepComplete_pendingItemsExist_false() {
        when(payrollRunReviewItemRepository.existsByPayrollRunIdAndStepTypeAndDecision(
                runId, PayrollRunReviewStepType.NO_ATTENDANCE, NoAttendanceReviewDecision.PENDING)).thenReturn(true);

        assertFalse(service.isStepComplete(runId, PayrollRunReviewStepType.NO_ATTENDANCE));
    }

    @Test
    void bulkDecide_approve_isPureAcknowledgement() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.LEAVE_APPLIED)
                .sourceType(PayrollReviewItemSourceType.LEAVE_UNPAID).sourceId(UUID.randomUUID())
                .itemDate(cycleStart).days(BigDecimal.ONE).decision(LeaveReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findByIdIn(List.of(item.getId()))).thenReturn(List.of(item));

        BulkDecideLeaveReviewRequest req = new BulkDecideLeaveReviewRequest();
        req.setItemIds(List.of(item.getId()));
        req.setDecision("APPROVED");

        BulkDecideLeaveReviewResponse resp = service.bulkDecideLeaveApplied(runId, req, actorEmail);

        assertEquals(List.of(item.getId()), resp.getSucceededIds());
        assertEquals(LeaveReviewDecision.APPROVED, item.getDecision());
        verifyNoInteractions(attendancePenaltyService);
        verify(auditService).log(eq(actorId), eq("PAYROLL_RUN_REVIEW_LEAVE_DECIDED"), any(), any(), any());
    }

    @Test
    void bulkDecide_rejectLeaveUnpaid_setsDecisionOnly() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.LEAVE_APPLIED)
                .sourceType(PayrollReviewItemSourceType.LEAVE_UNPAID).sourceId(UUID.randomUUID())
                .itemDate(cycleStart).days(BigDecimal.ONE).decision(LeaveReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findByIdIn(List.of(item.getId()))).thenReturn(List.of(item));

        BulkDecideLeaveReviewRequest req = new BulkDecideLeaveReviewRequest();
        req.setItemIds(List.of(item.getId()));
        req.setDecision("REJECTED");
        req.setReason("Not a real unpaid day");

        BulkDecideLeaveReviewResponse resp = service.bulkDecideLeaveApplied(runId, req, actorEmail);

        assertEquals(List.of(item.getId()), resp.getSucceededIds());
        assertEquals(LeaveReviewDecision.REJECTED, item.getDecision());
        verifyNoInteractions(attendancePenaltyService);
    }

    @Test
    void bulkDecide_rejectPenalty_callsCancelBulk_onlySucceededOnesMarkedRejected() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        UUID penaltyId1 = UUID.randomUUID();
        UUID penaltyId2 = UUID.randomUUID();
        PayrollRunReviewItem item1 = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.LEAVE_APPLIED)
                .sourceType(PayrollReviewItemSourceType.PENALTY).sourceId(penaltyId1)
                .itemDate(cycleStart).days(BigDecimal.ONE).decision(LeaveReviewDecision.PENDING).build();
        PayrollRunReviewItem item2 = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.LEAVE_APPLIED)
                .sourceType(PayrollReviewItemSourceType.PENALTY).sourceId(penaltyId2)
                .itemDate(cycleStart).days(BigDecimal.ONE).decision(LeaveReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findByIdIn(List.of(item1.getId(), item2.getId()))).thenReturn(List.of(item1, item2));
        when(attendancePenaltyService.cancelBulk(eq(actorEmail), any(), eq("reason"))).thenReturn(
                PenaltyCancelResultResponse.builder()
                        .succeededIds(List.of(penaltyId1))
                        .failed(List.of(PenaltyCancelResultResponse.BulkFailureDto.builder()
                                .id(penaltyId2).reason("A pending regularization exists").build()))
                        .build());

        BulkDecideLeaveReviewRequest req = new BulkDecideLeaveReviewRequest();
        req.setItemIds(List.of(item1.getId(), item2.getId()));
        req.setDecision("REJECTED");
        req.setReason("reason");

        BulkDecideLeaveReviewResponse resp = service.bulkDecideLeaveApplied(runId, req, actorEmail);

        assertEquals(List.of(item1.getId()), resp.getSucceededIds());
        assertEquals(1, resp.getFailed().size());
        assertEquals(item2.getId(), resp.getFailed().get(0).getItemId());
        assertEquals(LeaveReviewDecision.REJECTED, item1.getDecision());
        assertEquals(LeaveReviewDecision.PENDING, item2.getDecision());
    }

    @Test
    void bulkDecide_itemNotOnRun_rejected() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        when(payrollRunReviewItemRepository.findByIdIn(any())).thenReturn(List.of());

        BulkDecideLeaveReviewRequest req = new BulkDecideLeaveReviewRequest();
        req.setItemIds(List.of(UUID.randomUUID()));
        req.setDecision("APPROVED");

        assertThrows(NoSuchElementException.class, () -> service.bulkDecideLeaveApplied(runId, req, actorEmail));
    }

    @Test
    void decideNoAttendance_markLop_succeeds() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.NO_ATTENDANCE)
                .sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE).itemDate(cycleStart).days(BigDecimal.ONE)
                .decision(NoAttendanceReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findById(item.getId())).thenReturn(Optional.of(item));

        DecideNoAttendanceReviewRequest req = new DecideNoAttendanceReviewRequest();
        req.setAction("MARK_LOP");

        PayrollRunReviewItemResponse resp = service.decideNoAttendance(runId, item.getId(), req, actorEmail);

        assertEquals("MARK_LOP", resp.getDecision());
        verify(auditService).log(eq(actorId), eq("PAYROLL_RUN_REVIEW_NO_ATTENDANCE_DECIDED"), eq(item.getId()), any(), any());
    }

    @Test
    void decideNoAttendance_deductFromLeave_requiresLeaveTypeId() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.NO_ATTENDANCE)
                .sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE).itemDate(cycleStart).days(BigDecimal.ONE)
                .decision(NoAttendanceReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findById(item.getId())).thenReturn(Optional.of(item));

        DecideNoAttendanceReviewRequest req = new DecideNoAttendanceReviewRequest();
        req.setAction("DEDUCT_FROM_LEAVE");

        assertThrows(IllegalArgumentException.class, () -> service.decideNoAttendance(runId, item.getId(), req, actorEmail));
    }

    private PayrollRunReviewItem absence(LocalDate date, String decision, UUID leaveTypeId) {
        return PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.NO_ATTENDANCE)
                .sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE).itemDate(date).days(BigDecimal.ONE)
                .decision(decision).selectedLeaveTypeId(leaveTypeId).build();
    }

    @Test
    void decideNoAttendance_deductFromLeave_isRefusedWhenTheBalanceDoesNotCoverIt_countingDaysAlreadyDecided() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        LeaveType casual = LeaveType.builder().id(UUID.randomUUID()).name("Casual Leave").build();
        PayrollRunReviewItem decided = absence(cycleStart, "DEDUCT_FROM_LEAVE", casual.getId());
        PayrollRunReviewItem item = absence(cycleStart.plusDays(1), "PENDING", null);
        when(payrollRunReviewItemRepository.findById(item.getId())).thenReturn(Optional.of(item));
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.NO_ATTENDANCE)).thenReturn(List.of(decided, item));
        when(absenceLeaveService.requireDeductible(casual.getId())).thenReturn(casual);
        when(absenceLeaveService.shortOf(casual, java.util.Map.of(employeeId, List.of(cycleStart.plusDays(1), cycleStart))))
                .thenReturn(java.util.Set.of(employeeId));
        DecideNoAttendanceReviewRequest req = new DecideNoAttendanceReviewRequest();
        req.setAction("DEDUCT_FROM_LEAVE");
        req.setSelectedLeaveTypeId(casual.getId());

        assertThrows(IllegalArgumentException.class, () -> service.decideNoAttendance(runId, item.getId(), req, actorEmail));
        assertEquals("PENDING", item.getDecision());
    }

    @Test
    void lockingTheRun_takesOnlyTheDaysDecidedAsDeductFromLeave_andStopsWhenTheBalanceIsShort() {
        UUID casual = UUID.randomUUID();
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(runId, PayrollRunReviewStepType.NO_ATTENDANCE)).thenReturn(List.of(
                absence(cycleStart, "DEDUCT_FROM_LEAVE", casual), absence(cycleStart.plusDays(1), "MARK_LOP", null),
                absence(cycleStart.plusDays(2), "DEDUCT_FROM_LEAVE", casual)));
        when(absenceLeaveService.debit(employeeId, casual, List.of(cycleStart, cycleStart.plusDays(2)), runId, actorId)).thenReturn(true, false);

        service.applyLeaveDeductions(runId, actorId);

        assertThrows(IllegalStateException.class, () -> service.applyLeaveDeductions(runId, actorId));
    }

    @Test
    void decideNoAttendance_noAction_requiresComment() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.NO_ATTENDANCE)
                .sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE).itemDate(cycleStart).days(BigDecimal.ONE)
                .decision(NoAttendanceReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findById(item.getId())).thenReturn(Optional.of(item));

        DecideNoAttendanceReviewRequest req = new DecideNoAttendanceReviewRequest();
        req.setAction("NO_ACTION");

        assertThrows(IllegalArgumentException.class, () -> service.decideNoAttendance(runId, item.getId(), req, actorEmail));
    }

    @Test
    void decideNoAttendance_wrongStepType_rejected() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.LEAVE_APPLIED)
                .sourceType(PayrollReviewItemSourceType.LEAVE_UNPAID).itemDate(cycleStart).days(BigDecimal.ONE)
                .decision(LeaveReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findById(item.getId())).thenReturn(Optional.of(item));

        DecideNoAttendanceReviewRequest req = new DecideNoAttendanceReviewRequest();
        req.setAction("MARK_LOP");

        assertThrows(IllegalArgumentException.class, () -> service.decideNoAttendance(runId, item.getId(), req, actorEmail));
    }

    @Test
    void decideNoAttendance_differentRun_rejected() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRun otherRun = PayrollRun.builder().id(UUID.randomUUID()).status(PayrollRunStatus.PROCESSED).build();
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(otherRun)
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.NO_ATTENDANCE)
                .sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE).itemDate(cycleStart).days(BigDecimal.ONE)
                .decision(NoAttendanceReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findById(item.getId())).thenReturn(Optional.of(item));

        DecideNoAttendanceReviewRequest req = new DecideNoAttendanceReviewRequest();
        req.setAction("MARK_LOP");

        assertThrows(IllegalArgumentException.class, () -> service.decideNoAttendance(runId, item.getId(), req, actorEmail));
    }

    @Test
    void bulkDecideNoAttendance_markLop_decidesEveryItem() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRunReviewItem item1 = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.NO_ATTENDANCE)
                .sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE).itemDate(cycleStart).days(BigDecimal.ONE)
                .decision(NoAttendanceReviewDecision.PENDING).build();
        PayrollRunReviewItem item2 = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.NO_ATTENDANCE)
                .sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE).itemDate(cycleStart.plusDays(1)).days(BigDecimal.ONE)
                .decision(NoAttendanceReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findByIdIn(List.of(item1.getId(), item2.getId()))).thenReturn(List.of(item1, item2));
        // bulkDecide is the real UPDATE ... WHERE id IN (...) — mutate the same mocked entities in
        // place so the service's post-update re-fetch (same findByIdIn stub) reflects it.
        doAnswer(inv -> {
            for (PayrollRunReviewItem item : List.of(item1, item2)) {
                item.setDecision(inv.getArgument(1));
                item.setSelectedLeaveTypeId(inv.getArgument(2));
                item.setComment(inv.getArgument(3));
                item.setDecidedBy(inv.getArgument(4));
                item.setDecidedAt(inv.getArgument(5));
            }
            return null;
        }).when(payrollRunReviewItemRepository).bulkDecide(eq(List.of(item1.getId(), item2.getId())), any(), any(), any(), any(), any());

        BulkDecideNoAttendanceRequest req = new BulkDecideNoAttendanceRequest();
        req.setItemIds(List.of(item1.getId(), item2.getId()));
        req.setAction("MARK_LOP");

        List<PayrollRunReviewItemResponse> result = service.bulkDecideNoAttendance(runId, req, actorEmail);

        assertEquals(2, result.size());
        assertTrue(result.stream().allMatch(r -> "MARK_LOP".equals(r.getDecision())));
        // One summary audit row for the whole batch, not one per item — see the method's own
        // Javadoc: a per-item REQUIRES_NEW audit call at real batch sizes (169 items observed)
        // blew the transaction timeout against Neon.
        verify(auditService, times(1)).log(eq(actorId), eq("PAYROLL_RUN_REVIEW_NO_ATTENDANCE_DECIDED"), eq(runId), any(), any());
    }

    @Test
    void bulkDecideNoAttendance_deductFromLeave_requiresLeaveTypeId() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        BulkDecideNoAttendanceRequest req = new BulkDecideNoAttendanceRequest();
        req.setItemIds(List.of(UUID.randomUUID()));
        req.setAction("DEDUCT_FROM_LEAVE");

        assertThrows(IllegalArgumentException.class, () -> service.bulkDecideNoAttendance(runId, req, actorEmail));
        verifyNoInteractions(payrollRunReviewItemRepository);
    }

    @Test
    void bulkDecideNoAttendance_noAction_requiresComment() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        BulkDecideNoAttendanceRequest req = new BulkDecideNoAttendanceRequest();
        req.setItemIds(List.of(UUID.randomUUID()));
        req.setAction("NO_ACTION");

        assertThrows(IllegalArgumentException.class, () -> service.bulkDecideNoAttendance(runId, req, actorEmail));
    }

    @Test
    void bulkDecideNoAttendance_itemFromDifferentRun_rejectsWholeBatch() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRun otherRun = PayrollRun.builder().id(UUID.randomUUID()).status(PayrollRunStatus.PROCESSED).build();
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(otherRun)
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.NO_ATTENDANCE)
                .sourceType(PayrollReviewItemSourceType.NO_ATTENDANCE).itemDate(cycleStart).days(BigDecimal.ONE)
                .decision(NoAttendanceReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findByIdIn(List.of(item.getId()))).thenReturn(List.of(item));

        BulkDecideNoAttendanceRequest req = new BulkDecideNoAttendanceRequest();
        req.setItemIds(List.of(item.getId()));
        req.setAction("MARK_LOP");

        assertThrows(NoSuchElementException.class, () -> service.bulkDecideNoAttendance(runId, req, actorEmail));
        verify(payrollRunReviewItemRepository, never()).save(any());
    }

    @Test
    void bulkDecideNoAttendance_wrongStepType_rejectsWholeBatch() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        PayrollRunReviewItem item = PayrollRunReviewItem.builder().id(UUID.randomUUID()).payrollRun(run())
                .employeeId(employeeId).stepType(PayrollRunReviewStepType.LEAVE_APPLIED)
                .sourceType(PayrollReviewItemSourceType.LEAVE_UNPAID).itemDate(cycleStart).days(BigDecimal.ONE)
                .decision(LeaveReviewDecision.PENDING).build();
        when(payrollRunReviewItemRepository.findByIdIn(List.of(item.getId()))).thenReturn(List.of(item));

        BulkDecideNoAttendanceRequest req = new BulkDecideNoAttendanceRequest();
        req.setItemIds(List.of(item.getId()));
        req.setAction("MARK_LOP");

        assertThrows(IllegalArgumentException.class, () -> service.bulkDecideNoAttendance(runId, req, actorEmail));
    }

    @Test
    void bulkDecideNoAttendance_missingItem_rejectsWholeBatch() {
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run()));
        BulkDecideNoAttendanceRequest req = new BulkDecideNoAttendanceRequest();
        req.setItemIds(List.of(UUID.randomUUID()));
        req.setAction("MARK_LOP");
        when(payrollRunReviewItemRepository.findByIdIn(req.getItemIds())).thenReturn(List.of());

        assertThrows(NoSuchElementException.class, () -> service.bulkDecideNoAttendance(runId, req, actorEmail));
    }
}
