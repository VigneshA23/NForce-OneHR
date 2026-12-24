package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.PayrollJoinersExitsResponse;
import com.nforce.onehr.dto.payroll.SetPayActionRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** PRK-04: the New Joinees & Exits step — rows, pay actions and Full & Final settlements. */
@ExtendWith(MockitoExtension.class)
class PayrollJoinersExitsServiceTest {

    @Mock private PayrollRunRepository payrollRunRepository;
    @Mock private PayrollRunEligibilityService eligibilityService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private LeaveExitService leaveExitService;
    @Mock private PayrollLopCalculationRepository lopRepository;
    @Mock private PayrollRunPayActionRepository payActionRepository;
    @Mock private ExitNoticeService noticeService;
    @Mock private ExitFnfService fnfService;
    @Mock private UserRepository userRepository;
    @Mock private PayrollRunStepService stepService;

    private PayrollJoinersExitsService service;
    private final UUID runId = UUID.randomUUID();
    private final UUID joinerId = UUID.randomUUID();
    private final UUID leaverId = UUID.randomUUID();
    private final LocalDate cycleStart = LocalDate.of(2026, 6, 1);
    private final LocalDate cycleEnd = LocalDate.of(2026, 6, 30);
    private PayrollRun run;

    @BeforeEach
    void setUp() {
        service = new PayrollJoinersExitsService(payrollRunRepository, eligibilityService, employeeRepository, leaveExitService,
                lopRepository, payActionRepository, noticeService, fnfService, userRepository, stepService);
        run = PayrollRun.builder().id(runId).cycleStart(cycleStart).cycleEnd(cycleEnd).status(PayrollRunStatus.OPEN).build();
        lenient().when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(run));
        lenient().when(eligibilityService.eligibleEmployeeIds(run)).thenReturn(List.of(joinerId, leaverId));
        lenient().when(payActionRepository.findByPayrollRunId(runId)).thenReturn(List.of());
        lenient().when(leaveExitService.stored(anyList())).thenReturn(Map.of());
        lenient().when(fnfService.cycleEntries(anyList(), eq(cycleStart), eq(cycleEnd))).thenReturn(List.of());
        lenient().when(lopRepository.findByEmployeeIdAndCycleStartAndCycleEnd(any(), any(), any())).thenReturn(Optional.empty());
        lenient().when(noticeService.monthlyPay(any(), any(), eq(ExitNoticeService.GROSS))).thenReturn(new BigDecimal("30000"));
    }

    private Employee joiner() {
        return Employee.builder().userId(joinerId).fullName("New Joiner").employeeCode("E-9").joiningDate(LocalDate.of(2026, 6, 16)).build();
    }

    private Employee leaver() {
        return Employee.builder().userId(leaverId).fullName("Leaver").employeeCode("E-1").joiningDate(LocalDate.of(2020, 1, 1))
                .lastWorkingDay(LocalDate.of(2026, 6, 10)).build();
    }

    @Test
    void build_worksOnAnOpenRunWithNoPayslips_andProratesFromTheJoiningDate() {
        when(employeeRepository.findJoinersInRange(anyList(), eq(cycleStart), eq(cycleEnd))).thenReturn(List.of(joiner()));
        when(employeeRepository.findExitsInRange(anyList(), eq(cycleStart), eq(cycleEnd))).thenReturn(List.of());

        PayrollJoinersExitsResponse resp = service.build(runId);

        PayrollJoinersExitsResponse.JoinerRow row = resp.joiners().get(0);
        assertEquals(0, new BigDecimal("15").compareTo(row.unitsWorked())); // 16 Jun .. 30 Jun
        assertEquals(30, row.cycleDays());
        assertEquals(0, new BigDecimal("15000.00").compareTo(row.salary()));
        assertEquals("PAY", row.payAction());
        assertTrue(resp.editable());
    }

    @Test
    void build_leaverUnitsTakeLopOffAndShowTheSavedPayActionAndComment() {
        when(employeeRepository.findJoinersInRange(anyList(), any(), any())).thenReturn(List.of());
        when(employeeRepository.findExitsInRange(anyList(), eq(cycleStart), eq(cycleEnd))).thenReturn(List.of(leaver()));
        when(lopRepository.findByEmployeeIdAndCycleStartAndCycleEnd(leaverId, cycleStart, cycleEnd)).thenReturn(Optional.of(
                PayrollLopCalculation.builder().computedLopDays(new BigDecimal("2")).overrideLopDays(new BigDecimal("1")).build()));
        when(payActionRepository.findByPayrollRunId(runId)).thenReturn(List.of(PayrollRunPayAction.builder().payrollRunId(runId)
                .employeeId(leaverId).payAction("HOLD").comment("Awaiting clearance").build()));
        LeaveExitSettlement s = new LeaveExitSettlement();
        s.setEncashableDays(new BigDecimal("4")); s.setRecoveryDays(new BigDecimal("1.5"));
        when(leaveExitService.stored(anyList())).thenReturn(Map.of(leaverId, List.of(s)));

        PayrollJoinersExitsResponse.ExitRow row = service.build(runId).exits().get(0);

        assertEquals(0, new BigDecimal("9").compareTo(row.unitsWorked())); // 10 days employed - 1 LOP (override wins)
        assertEquals("HOLD", row.payAction());
        assertEquals("Awaiting clearance", row.comment());
        assertEquals(0, new BigDecimal("4").compareTo(row.leaveToEncash()));
        assertEquals(0, new BigDecimal("1.5").compareTo(row.leaveToRecover()));
    }

    @Test
    void build_settlementsAreDraftUntilFinalisedAndShowWhetherAddedToTheRun() {
        when(employeeRepository.findJoinersInRange(anyList(), any(), any())).thenReturn(List.of());
        when(employeeRepository.findExitsInRange(anyList(), any(), any())).thenReturn(List.of());
        UUID case1 = UUID.randomUUID(), case2 = UUID.randomUUID();
        when(fnfService.cycleEntries(anyList(), eq(cycleStart), eq(cycleEnd))).thenReturn(List.of(
                new ExitFnfService.CycleEntry(case1, leaverId, LocalDate.of(2026, 6, 10), new BigDecimal("50000"), true, runId),
                new ExitFnfService.CycleEntry(case2, joinerId, LocalDate.of(2026, 6, 12), null, false, null)));
        when(employeeRepository.findAllById(anyList())).thenReturn(List.of(leaver(), joiner()));

        List<PayrollJoinersExitsResponse.SettlementRow> rows = service.build(runId).settlements();

        assertEquals("FINALISED", rows.get(0).status());
        assertTrue(rows.get(0).addedToRun());
        assertEquals("DRAFT", rows.get(1).status());
        assertNull(rows.get(1).amount());
        assertFalse(rows.get(1).addedToRun());
    }

    @Test
    void setPayAction_storesTheChoice_andTouchesTheStep() {
        when(employeeRepository.findJoinersInRange(anyList(), any(), any())).thenReturn(List.of(joiner()));
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(UUID.randomUUID()).email("hr@test.com").build()));
        when(payActionRepository.findByPayrollRunIdAndEmployeeId(runId, joinerId)).thenReturn(Optional.empty());
        SetPayActionRequest req = new SetPayActionRequest();
        req.setEmployeeId(joinerId); req.setAction("ARREARS_NEXT"); req.setComment("  Bank details pending ");

        service.setPayAction(runId, req, "hr@test.com");

        org.mockito.ArgumentCaptor<PayrollRunPayAction> saved = org.mockito.ArgumentCaptor.forClass(PayrollRunPayAction.class);
        verify(payActionRepository).save(saved.capture());
        assertEquals("ARREARS_NEXT", saved.getValue().getPayAction());
        assertEquals("Bank details pending", saved.getValue().getComment());
        verify(stepService).touchAs(runId, PayrollRunStep.JOINERS_EXITS, "hr@test.com");
    }

    @Test
    void setPayAction_refusesPeopleWhoNeitherJoinNorLeaveInTheCycle_andLockedRuns() {
        when(employeeRepository.findJoinersInRange(anyList(), any(), any())).thenReturn(List.of());
        when(employeeRepository.findExitsInRange(anyList(), any(), any())).thenReturn(List.of());
        SetPayActionRequest req = new SetPayActionRequest();
        req.setEmployeeId(UUID.randomUUID()); req.setAction("HOLD");
        assertThrows(IllegalArgumentException.class, () -> service.setPayAction(runId, req, "hr@test.com"));

        run.setStatus(PayrollRunStatus.LOCKED);
        assertThrows(IllegalStateException.class, () -> service.setPayAction(runId, req, "hr@test.com"));
        verify(payActionRepository, never()).save(any());
    }

    @Test
    void build_unknownRun_throwsNoSuchElement() {
        UUID other = UUID.randomUUID();
        when(payrollRunRepository.findById(other)).thenReturn(Optional.empty());
        assertThrows(NoSuchElementException.class, () -> service.build(other));
    }
}
