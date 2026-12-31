package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.CreateSalaryHoldRequest;
import com.nforce.onehr.dto.payroll.SalaryHoldResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** PRK-04: what Process Payroll does with pay actions and finalised Full & Final settlements. */
@ExtendWith(MockitoExtension.class)
class PayrollRunSettlementServiceTest {

    @Mock private PayrollRunPayActionRepository payActionRepository;
    @Mock private SalaryHoldRepository salaryHoldRepository;
    @Mock private SalaryHoldService salaryHoldService;
    @Mock private ArrearsRepository arrearsRepository;
    @Mock private ArrearsService arrearsService;
    @Mock private ExitFnfService fnfService;
    @Mock private SalaryComponentRepository salaryComponentRepository;
    @Mock private PayrollRunEligibilityService eligibilityService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private PayrollRunRepository payrollRunRepository;

    private PayrollRunSettlementService service;
    private final UUID runId = UUID.randomUUID();
    private final UUID empId = UUID.randomUUID();
    private final LocalDate start = LocalDate.of(2026, 6, 1);
    private final LocalDate end = LocalDate.of(2026, 6, 30);
    private PayrollRun run;

    @BeforeEach
    void setUp() {
        service = new PayrollRunSettlementService(payActionRepository, salaryHoldRepository, salaryHoldService, arrearsRepository,
                arrearsService, fnfService, salaryComponentRepository, eligibilityService, employeeRepository, payrollRunRepository);
        run = PayrollRun.builder().id(runId).payGroupId(UUID.randomUUID()).cycleStart(start).cycleEnd(end).build();
    }

    private void inThisPayroll() {
        when(eligibilityService.eligibleEmployeeIds(run)).thenReturn(List.of(empId));
    }

    private PayrollRunPayAction action(String a) {
        return PayrollRunPayAction.builder().payrollRunId(runId).employeeId(empId).payAction(a).build();
    }

    @Test
    void holdSalary_placesAPayoutHold_andRemembersIt() {
        inThisPayroll();
        PayrollRunPayAction a = action("HOLD");
        when(payActionRepository.findByPayrollRunId(runId)).thenReturn(List.of(a));
        when(salaryHoldRepository.existsByPayrollRunIdAndEmployeeIdAndStatus(runId, empId, SalaryHoldStatus.ACTIVE)).thenReturn(false);
        UUID holdId = UUID.randomUUID();
        SalaryHoldResponse created = mock(SalaryHoldResponse.class);
        when(created.getId()).thenReturn(holdId);
        when(salaryHoldService.create(eq(runId), any(CreateSalaryHoldRequest.class), eq("hr@test.com"))).thenReturn(created);

        Set<UUID> deferred = service.applyPayActions(run, "hr@test.com");

        assertTrue(deferred.isEmpty());
        ArgumentCaptor<CreateSalaryHoldRequest> req = ArgumentCaptor.forClass(CreateSalaryHoldRequest.class);
        verify(salaryHoldService).create(eq(runId), req.capture(), eq("hr@test.com"));
        assertEquals(SalaryHoldType.PAYOUT, req.getValue().getType());
        assertEquals(holdId, a.getSalaryHoldId());
    }

    @Test
    void holdSalary_doesNotDoubleUpOnAnExistingActiveHold() {
        inThisPayroll();
        when(payActionRepository.findByPayrollRunId(runId)).thenReturn(List.of(action("HOLD")));
        when(salaryHoldRepository.existsByPayrollRunIdAndEmployeeIdAndStatus(runId, empId, SalaryHoldStatus.ACTIVE)).thenReturn(true);

        service.applyPayActions(run, "hr@test.com");

        verify(salaryHoldService, never()).create(any(), any(), any());
    }

    @Test
    void someoneOfAnotherPayGroup_isLeftAlone() {
        when(payActionRepository.findByPayrollRunId(runId)).thenReturn(List.of(action("HOLD"), action("ARREARS_NEXT")));

        assertTrue(service.applyPayActions(run, "hr@test.com").isEmpty());

        verifyNoInteractions(salaryHoldService);
    }

    @Test
    void changingAwayFromHold_releasesTheHoldItPlaced() {
        inThisPayroll();
        UUID holdId = UUID.randomUUID();
        PayrollRunPayAction a = action("PAY");
        a.setSalaryHoldId(holdId);
        when(payActionRepository.findByPayrollRunId(runId)).thenReturn(List.of(a));
        when(salaryHoldRepository.findById(holdId)).thenReturn(Optional.of(SalaryHold.builder().id(holdId).status(SalaryHoldStatus.ACTIVE).build()));

        service.applyPayActions(run, "hr@test.com");

        verify(salaryHoldService).release(runId, holdId, "hr@test.com");
        assertNull(a.getSalaryHoldId());
    }

    @Test
    void payAsArrears_isDeferred_andCreatesPendingArrearsForTheNetPay() {
        inThisPayroll();
        when(payActionRepository.findByPayrollRunId(runId)).thenReturn(List.of(action("ARREARS_NEXT")));
        assertEquals(Set.of(empId), service.applyPayActions(run, "hr@test.com"));

        when(arrearsRepository.findByEmployeeIdAndSourceTypeAndSourceCycleStartAndSourceCycleEnd(empId, ArrearsSourceType.PAY_DEFERRED, start, end))
                .thenReturn(List.of());
        service.settleDeferred(run, Map.of(empId, new BigDecimal("24000")), "hr@test.com");

        verify(arrearsService).createPending(eq(empId), eq(run.getPayGroupId()), eq(new BigDecimal("24000")), any(),
                eq(ArrearsSourceType.PAY_DEFERRED), eq(start), eq(end), eq("hr@test.com"));
    }

    @Test
    void reprocessing_updatesThePendingArrearsInsteadOfDuplicatingIt() {
        Arrears pending = Arrears.builder().employeeId(empId).amount(new BigDecimal("1")).status(ArrearsStatus.PENDING).build();
        when(payActionRepository.findByPayrollRunId(runId)).thenReturn(List.of(action("ARREARS_NEXT")));
        when(arrearsRepository.findByEmployeeIdAndSourceTypeAndSourceCycleStartAndSourceCycleEnd(empId, ArrearsSourceType.PAY_DEFERRED, start, end))
                .thenReturn(List.of(pending));

        service.settleDeferred(run, Map.of(empId, new BigDecimal("26000")), "hr@test.com");

        assertEquals(0, new BigDecimal("26000").compareTo(pending.getAmount()));
        verify(arrearsService, never()).createPending(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void switchingBackToPay_dropsThePendingDeferredArrears_butNeverAnAppliedOne() {
        Arrears pending = Arrears.builder().status(ArrearsStatus.PENDING).build();
        Arrears applied = Arrears.builder().status(ArrearsStatus.APPLIED).build();
        when(payActionRepository.findByPayrollRunId(runId)).thenReturn(List.of(action("PAY")));
        when(arrearsRepository.findByEmployeeIdAndSourceTypeAndSourceCycleStartAndSourceCycleEnd(empId, ArrearsSourceType.PAY_DEFERRED, start, end))
                .thenReturn(List.of(pending, applied));

        service.settleDeferred(run, Map.of(), "hr@test.com");

        verify(arrearsRepository).deleteAll(List.of(pending));
    }

    @Test
    void settlementPostings_putsFinalisedLinesOnThePayslipUnderTheFnfComponents() {
        SalaryComponent earn = SalaryComponent.builder().id(UUID.randomUUID()).name("Full & Final Settlement").type("AD_HOC_EARNING").active(true).build();
        SalaryComponent ded = SalaryComponent.builder().id(UUID.randomUUID()).name("Full & Final Recovery").type("AD_HOC_DEDUCTION").active(true).build();
        when(salaryComponentRepository.findByNameIgnoreCase("Full & Final Settlement")).thenReturn(Optional.of(earn));
        when(salaryComponentRepository.findByNameIgnoreCase("Full & Final Recovery")).thenReturn(Optional.of(ded));
        when(fnfService.claimForRun(empId, start, end, runId)).thenReturn(List.of(
                new ExitFnfService.RunLine(ExitSettlementLine.LEAVE_ENCASHMENT, "4 day(s)", ExitSettlementLine.EARNING, new BigDecimal("4000")),
                new ExitFnfService.RunLine(ExitSettlementLine.LOAN, "Outstanding advance", ExitSettlementLine.DEDUCTION, new BigDecimal("1500"))));

        List<PayrollRunSettlementService.Posting> out = service.settlementPostings(run, empId);

        assertEquals(2, out.size());
        assertTrue(out.get(0).earning());
        assertEquals("F&F - Leave Encashment", out.get(0).name());
        assertEquals(earn, out.get(0).component());
        assertFalse(out.get(1).earning());
        assertEquals("F&F - Loan Recovery", out.get(1).name());
    }

    @Test
    void settlementPostings_failsLoudlyWhenTheCatalogComponentIsMissing() {
        when(fnfService.claimForRun(empId, start, end, runId)).thenReturn(List.of(
                new ExitFnfService.RunLine(ExitSettlementLine.GRATUITY, "x", ExitSettlementLine.EARNING, BigDecimal.TEN)));
        when(salaryComponentRepository.findByNameIgnoreCase(any())).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> service.settlementPostings(run, empId));
    }

    @Test
    void settlementPostings_isEmptyForADraftOrAlreadyClaimedSettlement() {
        when(fnfService.claimForRun(empId, start, end, runId)).thenReturn(List.of());
        assertTrue(service.settlementPostings(run, empId).isEmpty());
    }
}
