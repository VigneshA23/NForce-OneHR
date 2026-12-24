package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.CancelLeaveRequest;
import com.nforce.onehr.entity.Arrears;
import com.nforce.onehr.entity.LeaveCancellation;
import com.nforce.onehr.entity.LeavePlan;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.LeaveTypeClassification;
import com.nforce.onehr.entity.PayrollRun;
import com.nforce.onehr.entity.PayrollRunStatus;
import com.nforce.onehr.entity.Payslip;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.LeaveCancellationRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.PayslipRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LeaveCancellationServiceTest {

    private static final String ZONE = "Asia/Kolkata";

    @Mock private LeaveService leaveService;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private LeaveCancellationRepository cancellationRepository;
    @Mock private LeaveBalanceService leaveBalanceService;
    @Mock private CompOffService compOffService;
    @Mock private LeaveYearEndService leaveYearEndService;
    @Mock private LeaveDayCalculator dayCalculator;
    @Mock private LeavePlanRuleService planRuleService;
    @Mock private PayslipRepository payslipRepository;
    @Mock private ArrearsService arrearsService;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private NotificationService notificationService;
    @Mock private AttendanceProperties attendanceProperties;
    @Mock private EffectivePermissionService effectivePermissionService;
    @Mock private LeavePlanCatalog catalog;
    @Mock private com.nforce.onehr.service.revert.RevertJournal revertJournal;
    @InjectMocks private LeaveCancellationService service;

    private final UUID employeeId = UUID.randomUUID();
    private final UUID managerId = UUID.randomUUID();
    private final UUID hrId = UUID.randomUUID();
    private final User employee = User.builder().id(employeeId).email("emp@test.com").build();
    private final User hr = User.builder().id(hrId).email("hr@test.com").build();
    private final User manager = User.builder().id(managerId).email("mgr@test.com").build();
    private final LeaveType paid = LeaveType.builder().id(UUID.randomUUID()).code("PAID").name("Paid Leave")
            .classification(LeaveTypeClassification.PAID).entitlementBasis(LeaveType.BASIS_ANNUAL).build();
    private final LeaveType unpaid = LeaveType.builder().id(UUID.randomUUID()).code("UNPAID").name("Unpaid Leave")
            .classification(LeaveTypeClassification.UNPAID).entitlementBasis(LeaveType.BASIS_ANNUAL).build();
    private final LeavePlan plan = LeavePlan.builder().id(UUID.randomUUID()).name("Default").build();
    private final LocalDate today = LocalDate.now(ZoneId.of(ZONE));

    @BeforeEach
    void setUp() {
        when(attendanceProperties.getZone()).thenReturn(ZONE);
        when(leaveService.requireActor("emp@test.com")).thenReturn(employee);
        when(leaveService.requireActor("hr@test.com")).thenReturn(hr);
        when(leaveService.requireActor("mgr@test.com")).thenReturn(manager);
        when(leaveService.hasOverrideRole(hr)).thenReturn(true);
        when(leaveService.approverRecipients(employeeId)).thenReturn(List.of(managerId));
        when(leaveService.employeeName(any())).thenReturn("Asha");
        when(cancellationRepository.save(any())).thenAnswer(i -> {
            LeaveCancellation c = i.getArgument(0);
            if (c.getId() == null) c.setId(UUID.randomUUID());
            return c;
        });
        when(leaveRequestRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(cancellationRepository.findByLeaveRequestIdAndStatus(any(), any())).thenReturn(Optional.empty());
        when(planRuleService.catalog(any())).thenReturn(catalog);
        when(catalog.planOf(any(), any())).thenReturn(new LeavePlanCatalog.PlanResolution(plan.getId(), "DEFAULT", null));
        when(catalog.plan(plan.getId())).thenReturn(Optional.of(plan));
        when(payslipRepository.findVisibleForEmployeeBetween(any(), any(), any(), any())).thenReturn(List.of());
    }

    /** Monday..Friday working days from {@code start} (a Monday) with no sandwiched days. */
    private LeaveRequest approved(LeaveType type, LocalDate start, int days) {
        TreeMap<LocalDate, BigDecimal> working = new TreeMap<>();
        for (int i = 0; i < days; i++) working.put(start.plusDays(i), BigDecimal.ONE);
        LeaveRequest r = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(type)
                .startDate(start).endDate(start.plusDays(days - 1)).totalDays(BigDecimal.valueOf(days))
                .status("APPROVED").employeeReason("Trip")
                .dayCounts(new LeaveDayCounts(working, new TreeMap<>()).toJson()).build();
        when(leaveRequestRepository.findById(r.getId())).thenReturn(Optional.of(r));
        return r;
    }

    private static LocalDate nextMonday(LocalDate from) {
        LocalDate d = from.plusDays(1);
        while (d.getDayOfWeek() != DayOfWeek.MONDAY) d = d.plusDays(1);
        return d;
    }

    private LeaveCancellation savedCancellation() {
        ArgumentCaptor<LeaveCancellation> c = ArgumentCaptor.forClass(LeaveCancellation.class);
        verify(cancellationRepository, atLeastOnce()).save(c.capture());
        return c.getValue();
    }

    // ── withdraw ──

    @Test
    void withdrawingAPendingRequestMarksItWithdrawnAndTellsTheApprover() {
        LeaveRequest r = approved(paid, nextMonday(today), 2);
        r.setStatus("PENDING");
        when(leaveService.currentApproverRecipients(r)).thenReturn(List.of(managerId));

        service.withdraw(r.getId(), "emp@test.com");

        assertEquals(LeaveService.WITHDRAWN, r.getStatus());
        verify(notificationService).send(eq(managerId), eq("LEAVE_WITHDRAWN"), any(), contains("withdrawn"), any());
        verify(leaveService).closeApprovalChain(r.getId(), "Withdrawn by the employee");
        verify(auditService).log(eq(employeeId), eq("LEAVE_REQUEST_WITHDRAWN"), eq(r.getId()), any(), any());
        verify(leaveYearEndService).refreshTransfers(employeeId, paid, r.getStartDate(), r.getEndDate());
        verifyNoInteractions(leaveBalanceService);
    }

    @Test
    void anApprovedRequestCannotBeWithdrawn() {
        LeaveRequest r = approved(paid, nextMonday(today), 2);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.withdraw(r.getId(), "emp@test.com"));
        assertTrue(e.getMessage().contains("cancel it instead"));
    }

    @Test
    void onlyTheEmployeeCanWithdrawTheirRequest() {
        LeaveRequest r = approved(paid, nextMonday(today), 2);
        r.setStatus("PENDING");
        assertThrows(AccessDeniedException.class, () -> service.withdraw(r.getId(), "hr@test.com"));
    }

    // ── employee cancels future leave ──

    @Test
    void cancellingFutureLeaveWaitsForTheManagerAndKeepsTheLeaveApproved() {
        LeaveRequest r = approved(paid, nextMonday(today), 3);

        service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Plans changed"), "emp@test.com");

        LeaveCancellation c = savedCancellation();
        assertEquals(LeaveCancellation.PENDING, c.getStatus());
        assertEquals(0, new BigDecimal("3").compareTo(c.getDays()));
        assertEquals("APPROVED", r.getStatus());
        verify(notificationService).send(eq(managerId), eq("LEAVE_CANCELLATION_REQUESTED"), any(), any(), any());
        verifyNoInteractions(leaveBalanceService);
    }

    @Test
    void aPlanThatAutoApprovesCancelsAtOnceAndGivesTheDaysBack() {
        plan.setCancellationAutoApprove(true);
        LeaveRequest r = approved(paid, nextMonday(today), 3);

        service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Plans changed"), "emp@test.com");

        assertEquals(LeaveService.CANCELLED, r.getStatus());
        LeaveCancellation c = savedCancellation();
        assertEquals(LeaveCancellation.APPROVED, c.getStatus());
        assertTrue(c.isAutoApproved());
        verify(leaveBalanceService).release(eq(employeeId), eq(paid), eq(r.getStartDate()),
                argThat(m -> m.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(new BigDecimal("3")) == 0), eq(r.getId()), any());
        verify(notificationService).send(eq(managerId), eq("LEAVE_CANCELLED"), any(), contains("automatically"), any());
    }

    @Test
    void theEmployeeCannotCancelLeaveThatHasStarted() {
        LeaveRequest r = approved(paid, today.minusDays(1), 3);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Back early"), "emp@test.com"));
        assertTrue(e.getMessage().contains("Ask HR"));
    }

    @Test
    void aSecondCancellationWhileOneIsPendingIsRefused() {
        LeaveRequest r = approved(paid, nextMonday(today), 3);
        when(cancellationRepository.findByLeaveRequestIdAndStatus(r.getId(), LeaveCancellation.PENDING))
                .thenReturn(Optional.of(new LeaveCancellation()));
        assertThrows(IllegalStateException.class,
                () -> service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Again"), "emp@test.com"));
    }

    @Test
    void daysInTheMiddleCannotBeCancelled() {
        LeaveRequest r = approved(paid, nextMonday(today), 5);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.cancel(r.getId(),
                new CancelLeaveRequest(r.getStartDate().plusDays(1), r.getStartDate().plusDays(2), "Half"), "emp@test.com"));
        assertTrue(e.getMessage().contains("start or the end"));
    }

    @Test
    void anotherEmployeeWithoutHrRightsCannotCancel() {
        LeaveRequest r = approved(paid, nextMonday(today), 3);
        assertThrows(AccessDeniedException.class,
                () -> service.cancel(r.getId(), new CancelLeaveRequest(null, null, "No"), "mgr@test.com"));
    }

    // ── HR cancels started / past leave ──

    @Test
    void hrCancelsTheLastTwoOfFiveDaysOfPastLeave() {
        LeaveRequest r = approved(paid, today.minusDays(10), 5);
        LocalDate from = r.getStartDate().plusDays(3);

        service.cancel(r.getId(), new CancelLeaveRequest(from, r.getEndDate(), "Came back to work"), "hr@test.com");

        assertEquals("APPROVED", r.getStatus());
        assertEquals(r.getStartDate().plusDays(2), r.getEndDate());
        assertEquals(0, new BigDecimal("3").compareTo(r.getTotalDays()));
        LeaveCancellation c = savedCancellation();
        assertTrue(c.isByHr());
        assertEquals(0, new BigDecimal("2").compareTo(c.getDays()));
        verify(leaveBalanceService).release(eq(employeeId), eq(paid), eq(r.getStartDate()),
                argThat(m -> m.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(new BigDecimal("2")) == 0), eq(r.getId()), eq(hrId));
        verify(leaveService).reevaluatePenalties(employeeId, from, from.plusDays(1), "Leave cancelled for ", hr);
        verify(notificationService).send(eq(employeeId), eq("LEAVE_CANCELLED"), any(), contains("Came back to work"), any());
        verify(auditService).log(eq(hrId), eq("LEAVE_REQUEST_CANCELLED"), eq(r.getId()), any(), any());
    }

    @Test
    void cancellingTheHalfDayLastDateDropsItsSessionAndGivesBackOnlyWhatWasCharged() {
        // Five dates, starting in the second half and ending after the first half: 0.5 + 1 + 1 + 1 + 0.5 = 4.
        LeaveRequest r = approved(paid, today.minusDays(10), 5);
        TreeMap<LocalDate, BigDecimal> working = new TreeMap<>(LeaveDayCounts.parse(r.getDayCounts()).working());
        working.put(r.getStartDate(), new BigDecimal("0.5"));
        working.put(r.getEndDate(), new BigDecimal("0.5"));
        r.setDayCounts(new LeaveDayCounts(working, new TreeMap<>()).toJson());
        r.setTotalDays(new BigDecimal("4"));
        r.setStartSession("SECOND_HALF");
        r.setEndSession("FIRST_HALF");

        service.cancel(r.getId(), new CancelLeaveRequest(r.getStartDate().plusDays(3), r.getEndDate(), "Back early"), "hr@test.com");

        assertEquals(r.getStartDate().plusDays(2), r.getEndDate());
        assertEquals(0, new BigDecimal("2.5").compareTo(r.getTotalDays()));
        assertEquals("SECOND_HALF", r.getStartSession(), "the first date is still a half day");
        assertNull(r.getEndSession(), "the new last date is a full day");
        assertEquals(0, new BigDecimal("1.5").compareTo(savedCancellation().getDays()));
    }

    @Test
    void unpaidLeaveInAnApprovedPayrollRaisesArrears() {
        LeaveRequest r = approved(unpaid, today.minusDays(10), 2);
        PayrollRun run = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(UUID.randomUUID())
                .cycleStart(r.getStartDate().minusDays(5)).cycleEnd(r.getEndDate().plusDays(5)).status(PayrollRunStatus.LOCKED).build();
        Payslip slip = Payslip.builder().id(UUID.randomUUID()).payrollRun(run).cycleDays(30).grossPay(new BigDecimal("30000")).lopDays(new BigDecimal("2.00")).build();
        when(payslipRepository.findVisibleForEmployeeBetween(any(), any(), any(), any())).thenReturn(List.of(slip));
        Arrears arrears = Arrears.builder().id(UUID.randomUUID()).build();
        when(arrearsService.createPending(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(arrears);

        service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Worked these days"), "hr@test.com");

        verify(arrearsService).createPending(eq(employeeId), eq(run.getPayGroupId()), eq(new BigDecimal("2000.00")), any(),
                eq("LEAVE_CANCEL"), eq(run.getCycleStart()), eq(run.getCycleEnd()), isNull(), argThat(d -> d.compareTo(new BigDecimal("2")) == 0), eq("hr@test.com"));
        LeaveCancellation c = savedCancellation();
        assertEquals(LeaveCancellation.PAYROLL_ARREARS, c.getPayrollFlag());
        assertEquals(arrears.getId(), c.getArrearsId());
    }

    /** A five day leave (Mon-Fri) over a cycle that ended on the Wednesday; 30,000 a month over 30 days = 1,000 a day. */
    private Payslip lockedCycleEndingOnDayThree(LeaveRequest r, String lopDays, String details) {
        PayrollRun run = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(UUID.randomUUID())
                .cycleStart(r.getStartDate().minusDays(27)).cycleEnd(r.getStartDate().plusDays(2)).status(PayrollRunStatus.LOCKED).build();
        Payslip slip = Payslip.builder().id(UUID.randomUUID()).payrollRun(run).cycleDays(30).grossPay(new BigDecimal("30000"))
                .lopDays(new BigDecimal(lopDays)).calculationDetails(details).build();
        when(payslipRepository.findVisibleForEmployeeBetween(any(), any(), any(), any())).thenReturn(List.of(slip));
        when(arrearsService.createPending(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Arrears.builder().id(UUID.randomUUID()).build());
        return slip;
    }

    private void verifyArrears(Payslip slip, String amount) {
        verify(arrearsService).createPending(eq(employeeId), any(), eq(new BigDecimal(amount)), any(), eq("LEAVE_CANCEL"),
                eq(slip.getPayrollRun().getCycleStart()), eq(slip.getPayrollRun().getCycleEnd()), any(), any(), any());
    }

    @Test
    void unpaidLeaveOverTwoCyclesGivesBackOnlyTheDaysTheLockedCycleDeducted() {
        LeaveRequest r = approved(unpaid, nextMonday(today.minusDays(40)), 5);
        Payslip slip = lockedCycleEndingOnDayThree(r, "3.00", new PayslipCalculationDetails(List.of(), java.util.Map.of(),
                java.util.Map.of(r.getId().toString(), new BigDecimal("3"))).toJson());

        service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Worked these days"), "hr@test.com");

        verifyArrears(slip, "3000.00"); // the other two days belong to the cycle that is not processed yet
    }

    @Test
    void unpaidLeaveDeductedInFullByAnOldPayslipGivesEveryDayBack() {
        LeaveRequest r = approved(unpaid, nextMonday(today.minusDays(40)), 5);
        Payslip slip = lockedCycleEndingOnDayThree(r, "5.00", null);

        service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Worked these days"), "hr@test.com");

        verifyArrears(slip, "5000.00");
    }

    @Test
    void daysAlreadyGivenBackByAReversalAreNotPaidAgainWhenTheLeaveIsCancelled() {
        LeaveRequest r = approved(unpaid, nextMonday(today.minusDays(40)), 5);
        Payslip slip = lockedCycleEndingOnDayThree(r, "5.00", null);
        when(arrearsService.lopDaysGivenBack(List.of(slip))).thenReturn(java.util.Map.of(slip.getId(), new BigDecimal("4.00")));

        service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Worked these days"), "hr@test.com");

        verifyArrears(slip, "1000.00");
    }

    @Test
    void paidLeaveInALockedPayrollIsFlaggedWithoutMoney() {
        LeaveRequest r = approved(paid, today.minusDays(10), 2);
        PayrollRun run = PayrollRun.builder().cycleStart(r.getStartDate().minusDays(5)).cycleEnd(r.getEndDate().plusDays(5))
                .status(PayrollRunStatus.LOCKED).build();
        when(payslipRepository.findVisibleForEmployeeBetween(any(), any(), any(), any()))
                .thenReturn(List.of(Payslip.builder().payrollRun(run).cycleDays(30).grossPay(BigDecimal.TEN).build()));

        service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Worked"), "hr@test.com");

        assertEquals(LeaveCancellation.PAYROLL_NO_PAY_CHANGE, savedCancellation().getPayrollFlag());
        verifyNoInteractions(arrearsService);
    }

    @Test
    void compOffLeaveGivesTheCreditsBack() {
        LeaveType compOff = LeaveType.builder().id(UUID.randomUUID()).code(CompOffService.LEAVE_TYPE_CODE).name("Comp-Off")
                .classification(LeaveTypeClassification.PAID).entitlementBasis(LeaveType.BASIS_ANNUAL).build();
        LeaveRequest r = approved(compOff, today.minusDays(3), 1);

        service.cancel(r.getId(), new CancelLeaveRequest(null, null, "Worked"), "hr@test.com");

        verify(compOffService).releaseForCancelledLeave(r, new BigDecimal("1"), hrId);
        verify(leaveBalanceService, never()).release(any(), any(), any(), any(), any(), any());
    }

    // ── manager decides ──

    @Test
    void theManagerApprovesACancellationAndItIsApplied() {
        LeaveRequest r = approved(paid, nextMonday(today), 2);
        LeaveCancellation pending = LeaveCancellation.builder().id(UUID.randomUUID()).leaveRequestId(r.getId())
                .cancelFrom(r.getStartDate()).cancelTo(r.getEndDate()).reason("Plans changed").requestedBy(employeeId).build();
        when(cancellationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));

        service.approveCancellation(pending.getId(), null, "mgr@test.com");

        verify(leaveService).requireAuthorizedApprover(manager, employeeId);
        assertEquals(LeaveService.CANCELLED, r.getStatus());
        assertEquals(LeaveCancellation.APPROVED, pending.getStatus());
        assertEquals(managerId, pending.getDecidedBy());
        verify(notificationService).send(eq(employeeId), eq("LEAVE_CANCELLED"), any(), any(), any());
    }

    @Test
    void rejectingACancellationNeedsAReasonAndKeepsTheLeave() {
        LeaveRequest r = approved(paid, nextMonday(today), 2);
        LeaveCancellation pending = LeaveCancellation.builder().id(UUID.randomUUID()).leaveRequestId(r.getId())
                .cancelFrom(r.getStartDate()).cancelTo(r.getEndDate()).reason("Plans changed").requestedBy(employeeId).build();
        when(cancellationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));

        assertThrows(IllegalArgumentException.class, () -> service.rejectCancellation(pending.getId(), " ", "mgr@test.com"));
        service.rejectCancellation(pending.getId(), "Release is that week", "mgr@test.com");

        assertEquals(LeaveCancellation.REJECTED, pending.getStatus());
        assertEquals("APPROVED", r.getStatus());
        verifyNoInteractions(leaveBalanceService);
        verify(notificationService).send(eq(employeeId), eq("LEAVE_CANCELLATION_REJECTED"), any(), contains("Release"), any());
    }

    // ── HR Revert: recalling the approver's decision (approvals:REVERT) ──

    private com.nforce.onehr.service.revert.RevertJournal.Entry journaled() {
        ArgumentCaptor<com.nforce.onehr.service.revert.RevertJournal.Entry> e =
                ArgumentCaptor.forClass(com.nforce.onehr.service.revert.RevertJournal.Entry.class);
        verify(revertJournal).record(e.capture());
        return e.getValue();
    }

    @Test
    void approvingAPartCancellationIsJournaled_andRecallingItRestoresTheLeaveAndChargesTheDaysAgain() {
        LocalDate start = nextMonday(today);
        LeaveRequest r = approved(paid, start, 4);
        LeaveCancellation pending = LeaveCancellation.builder().id(UUID.randomUUID()).leaveRequestId(r.getId())
                .cancelFrom(start.plusDays(2)).cancelTo(start.plusDays(3)).days(new BigDecimal("2"))
                .reason("Back early").requestedBy(employeeId).build();
        when(cancellationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));

        service.approveCancellation(pending.getId(), null, "mgr@test.com");

        com.nforce.onehr.service.revert.RevertJournal.Entry entry = journaled();
        assertEquals("approvals", entry.module());
        assertEquals(com.nforce.onehr.service.revert.LeaveCancellationRecallHandler.LEAVE_CANCELLATION_DECISION, entry.operationType());
        assertEquals(start.plusDays(1), r.getEndDate());
        Map<String, Object> before = com.nforce.onehr.service.revert.RevertStates.normalize(entry.before());
        assertEquals("PENDING", before.get("status"));
        assertEquals(LeaveCancellation.APPROVED, com.nforce.onehr.service.revert.RevertStates.normalize(entry.after()).get("status"));

        service.recallDecision(pending, r, before, hr);

        assertEquals("APPROVED", r.getStatus());
        assertEquals(start, r.getStartDate());
        assertEquals(start.plusDays(3), r.getEndDate());
        assertEquals(0, new BigDecimal("4").compareTo(r.getTotalDays()));
        assertEquals(LeaveCancellation.PENDING, pending.getStatus());
        assertNull(pending.getDecidedBy());
        assertNull(pending.getDecidedAt());
        ArgumentCaptor<LeaveDayCounts> charged = ArgumentCaptor.forClass(LeaveDayCounts.class);
        verify(leaveBalanceService).consume(eq(employeeId), eq(paid), eq(start.plusDays(2)), eq(start.plusDays(3)),
                argThat(d -> d.compareTo(new BigDecimal("2")) == 0), charged.capture(), eq(r.getId()), eq(hrId));
        assertEquals(java.util.Set.of(start.plusDays(2), start.plusDays(3)), charged.getValue().working().keySet());
    }

    @Test
    void theRecordedChargedDays_matchTheRowAsPostgresHandsItBack() {
        // day_counts is jsonb: Postgres re-spaces the text, so a recorded string would never match the row again.
        LeaveRequest r = approved(paid, nextMonday(today), 2);
        LeaveCancellation c = LeaveCancellation.builder().id(UUID.randomUUID()).leaveRequestId(r.getId()).build();
        Map<String, Object> recorded = LeaveCancellationService.revertState(c, r);
        r.setDayCounts(r.getDayCounts().replace("\":1", "\": 1.0").replace(",", ", ").replace("\":{", "\": {"));
        assertTrue(com.nforce.onehr.service.revert.RevertStates.differingFields(recorded, LeaveCancellationService.revertState(c, r)).isEmpty());
    }

    @Test
    void recallingAWholeCancellation_chargesEveryDayAgain() {
        LocalDate start = nextMonday(today);
        LeaveRequest r = approved(paid, start, 2);
        LeaveCancellation pending = LeaveCancellation.builder().id(UUID.randomUUID()).leaveRequestId(r.getId())
                .cancelFrom(start).cancelTo(start.plusDays(1)).days(new BigDecimal("2")).reason("Plans changed").requestedBy(employeeId).build();
        when(cancellationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        service.approveCancellation(pending.getId(), null, "mgr@test.com");
        assertEquals(LeaveService.CANCELLED, r.getStatus());

        service.recallDecision(pending, r, com.nforce.onehr.service.revert.RevertStates.normalize(journaled().before()), hr);

        assertEquals("APPROVED", r.getStatus());
        verify(leaveBalanceService).consume(eq(employeeId), eq(paid), eq(start), eq(start.plusDays(1)),
                argThat(d -> d.compareTo(new BigDecimal("2")) == 0), any(), eq(r.getId()), eq(hrId));
    }

    @Test
    void recallingARejectedCancellation_onlyPutsItBackInTheQueue() {
        LeaveRequest r = approved(paid, nextMonday(today), 2);
        LeaveCancellation pending = LeaveCancellation.builder().id(UUID.randomUUID()).leaveRequestId(r.getId())
                .cancelFrom(r.getStartDate()).cancelTo(r.getEndDate()).days(new BigDecimal("2")).reason("Plans changed").requestedBy(employeeId).build();
        when(cancellationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        service.rejectCancellation(pending.getId(), "Release is that week", "mgr@test.com");

        service.recallDecision(pending, r, com.nforce.onehr.service.revert.RevertStates.normalize(journaled().before()), hr);

        assertEquals(LeaveCancellation.PENDING, pending.getStatus());
        assertNull(pending.getDecisionReason());
        assertEquals("APPROVED", r.getStatus());
        verifyNoInteractions(leaveBalanceService);
    }

    @Test
    void theEmployeeCanTakeBackAPendingCancellation() {
        LeaveRequest r = approved(paid, nextMonday(today), 2);
        LeaveCancellation pending = LeaveCancellation.builder().id(UUID.randomUUID()).leaveRequestId(r.getId())
                .cancelFrom(r.getStartDate()).cancelTo(r.getEndDate()).reason("Plans changed").requestedBy(employeeId).build();
        when(cancellationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));

        service.withdrawCancellation(pending.getId(), "emp@test.com");

        assertEquals(LeaveCancellation.WITHDRAWN, pending.getStatus());
        assertEquals("APPROVED", r.getStatus());
        // The approver who was asked to decide it learns there is nothing left to decide.
        verify(notificationService, times(1)).send(eq(managerId), eq("LEAVE_CANCELLATION_WITHDRAWN"), any(), contains("The leave stands"), any());
    }

    // ── what remains ──

    @Test
    void aSandwichedWeekendNextToTheCancelledDaysIsGivenBackToo() {
        LocalDate thu = nextMonday(today).plusDays(3);
        TreeMap<LocalDate, BigDecimal> working = new TreeMap<>(Map.of(thu, BigDecimal.ONE, thu.plusDays(1), BigDecimal.ONE,
                thu.plusDays(4), BigDecimal.ONE, thu.plusDays(5), BigDecimal.ONE));
        TreeMap<LocalDate, BigDecimal> sandwiched = new TreeMap<>(Map.of(thu.plusDays(2), BigDecimal.ONE, thu.plusDays(3), BigDecimal.ONE));
        LeaveDayCounts old = new LeaveDayCounts(working, sandwiched);

        // Cancel Monday-Tuesday: Thursday-Friday remain; the weekend is no longer between two days of leave.
        LeaveDayCounts kept = LeaveCancellationService.remaining(old, thu.plusDays(4), thu.plusDays(5));
        assertEquals(0, new BigDecimal("2").compareTo(kept.total()));
        assertTrue(kept.sandwiched().isEmpty());

        // Cancel Thursday only: Friday-Tuesday remain with the weekend still between them.
        LeaveDayCounts kept2 = LeaveCancellationService.remaining(old, thu, thu);
        assertEquals(0, new BigDecimal("5").compareTo(kept2.total()));
        assertEquals(2, kept2.sandwiched().size());
    }
}
