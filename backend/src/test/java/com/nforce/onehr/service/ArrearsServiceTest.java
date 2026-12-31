package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.ArrearsResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.ArrearsRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LopReversalRequestRepository;
import com.nforce.onehr.repository.PayrollRunRepository;
import com.nforce.onehr.repository.PayslipRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/** Pure Mockito unit tests — same approach as the rest of this epic's service tests. */
@ExtendWith(MockitoExtension.class)
class ArrearsServiceTest {

    @Mock private ArrearsRepository arrearsRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private PayslipRepository payslipRepository;
    @Mock private PayrollRunRepository payrollRunRepository;
    @Mock private LopReversalRequestRepository lopReversalRequestRepository;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;

    @InjectMocks private ArrearsService service;

    private final UUID actorId = UUID.randomUUID();
    private final String actorEmail = "hr.admin@test.com";
    private final UUID employeeId = UUID.randomUUID();
    private final UUID payGroupId = UUID.randomUUID();
    private final LocalDate cycleStart = LocalDate.of(2026, 6, 1);
    private final LocalDate cycleEnd = LocalDate.of(2026, 6, 28);

    @BeforeEach
    void setUp() {
        User actor = User.builder().id(actorId).email(actorEmail).build();
        lenient().when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
        lenient().when(arrearsRepository.save(any(Arrears.class))).thenAnswer(inv -> {
            Arrears a = inv.getArgument(0);
            if (a.getId() == null) a.setId(UUID.randomUUID());
            return a;
        });
    }

    @Test
    void createPending_zeroAmount_returnsNullAndDoesNotSave() {
        Arrears result = service.createPending(employeeId, payGroupId, BigDecimal.ZERO, "reason",
                ArrearsSourceType.LOP_REVERSAL, cycleStart, cycleEnd, actorEmail);

        assertNull(result);
        verify(arrearsRepository, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void createPending_positiveAmount_savesPendingRowAndAudits() {
        Arrears result = service.createPending(employeeId, payGroupId, new BigDecimal("1500.00"), "backdated revision",
                ArrearsSourceType.SALARY_REVISION, cycleStart, cycleEnd, actorEmail);

        assertNotNull(result);
        assertEquals(employeeId, result.getEmployeeId());
        assertEquals(payGroupId, result.getPayGroupId());
        assertEquals(0, new BigDecimal("1500.00").compareTo(result.getAmount()));
        assertEquals(ArrearsSourceType.SALARY_REVISION, result.getSourceType());
        assertEquals(actorId, result.getCreatedBy());
        verify(auditService).log(eq(actorId), eq("ARREARS_CREATED"), any(), isNull(), any());
    }

    @Test
    void createPending_negativeAmount_isStillSaved_asARecovery() {
        Arrears result = service.createPending(employeeId, payGroupId, new BigDecimal("-500.00"), "LOP reversal recovery",
                ArrearsSourceType.LOP_REVERSAL, cycleStart, cycleEnd, actorEmail);

        assertNotNull(result);
        assertEquals(0, new BigDecimal("-500.00").compareTo(result.getAmount()));
        verify(arrearsRepository).save(any(Arrears.class));
    }

    private Arrears arrears(String amount, String sourceType, UUID appliedTo) {
        return Arrears.builder().id(UUID.randomUUID()).employeeId(employeeId).payGroupId(payGroupId).amount(new BigDecimal(amount))
                .reason("r").sourceType(sourceType).sourceCycleStart(cycleStart).sourceCycleEnd(cycleEnd)
                .status(appliedTo == null ? ArrearsStatus.PENDING : ArrearsStatus.APPLIED).appliedToRunId(appliedTo).build();
    }

    private PayrollRun runWith(String status, LocalDate start, LocalDate end) {
        PayrollRun run = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(payGroupId).cycleStart(start).cycleEnd(end).status(status).build();
        lenient().when(payrollRunRepository.findAllById(java.util.Set.of(run.getId()))).thenReturn(List.of(run));
        return run;
    }

    @Test
    void findPendingFor_paysOnlyCorrectionsOfEarlierCycles_neverTheCycleItself() {
        Arrears juneCorrection = arrears("1500.00", ArrearsSourceType.SALARY_REVISION, null);
        when(arrearsRepository.findByEmployeeIdAndStatus(employeeId, ArrearsStatus.PENDING)).thenReturn(List.of(juneCorrection));

        assertEquals(List.of(), service.findPendingFor(employeeId, cycleStart)); // June itself, unlocked and processed again
        assertEquals(List.of(juneCorrection), service.findPendingFor(employeeId, cycleStart.plusMonths(1)));
    }

    @Test
    void markApplied_onlyWhenNoOtherRunTookTheRow() {
        Arrears row = arrears("1500.00", ArrearsSourceType.SALARY_REVISION, null);
        UUID runId = UUID.randomUUID();
        when(arrearsRepository.claim(row.getId(), runId)).thenReturn(1).thenReturn(0);

        assertTrue(service.markApplied(row, runId));
        assertFalse(service.markApplied(row, runId));
    }

    @Test
    void absorbCycle_processingAnUnlockedMonthAgain_dropsCorrectionsItsPayslipNowContains() {
        PayrollRun june = runWith(PayrollRunStatus.PROCESSED, cycleStart, cycleEnd);
        PayrollRun openJuly = runWith(PayrollRunStatus.PROCESSED, cycleStart.plusMonths(1), cycleEnd.plusMonths(1));
        Arrears revision = arrears("1500.00", ArrearsSourceType.SALARY_REVISION, null);
        Arrears deferred = arrears("40000.00", ArrearsSourceType.PAY_DEFERRED, null);
        Arrears reversal = arrears("2000.00", ArrearsSourceType.LOP_REVERSAL, openJuly.getId());
        reversal.setSourceId(UUID.randomUUID());
        when(arrearsRepository.findBySourceCycleStartAndSourceCycleEnd(cycleStart, cycleEnd)).thenReturn(List.of(revision, deferred, reversal));

        service.absorbCycle(june, List.of(employeeId), actorId);

        verify(arrearsRepository).delete(revision);
        verify(arrearsRepository, times(1)).delete(any());
        // The approved reversal is still owed, but the July run that carried it has to be processed again.
        assertEquals(ArrearsStatus.PENDING, reversal.getStatus());
        assertNull(reversal.getAppliedToRunId());
    }

    @Test
    void absorbCycle_correctionAlreadyPaidInALockedMonth_isNeverTouched() {
        PayrollRun june = runWith(PayrollRunStatus.PROCESSED, cycleStart, cycleEnd);
        PayrollRun july = runWith(PayrollRunStatus.LOCKED, cycleStart.plusMonths(1), cycleEnd.plusMonths(1));
        Arrears paid = arrears("1500.00", ArrearsSourceType.SALARY_REVISION, july.getId());
        when(arrearsRepository.findBySourceCycleStartAndSourceCycleEnd(cycleStart, cycleEnd)).thenReturn(List.of(paid));

        service.absorbCycle(june, List.of(employeeId), actorId);

        verify(arrearsRepository, never()).delete(any());
        assertEquals(july.getId(), paid.getAppliedToRunId());
    }

    @Test
    void requireCorrectionsUnpaid_unlockingAMonthWhoseCorrectionWasPaidInALaterLockedMonth_refused() {
        PayrollRun june = runWith(PayrollRunStatus.LOCKED, cycleStart, cycleEnd);
        PayrollRun july = runWith(PayrollRunStatus.LOCKED, cycleStart.plusMonths(1), cycleEnd.plusMonths(1));
        when(payslipRepository.findByPayrollRunId(june.getId())).thenReturn(List.of(Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId).build()));
        when(arrearsRepository.findBySourceCycleStartAndSourceCycleEnd(cycleStart, cycleEnd))
                .thenReturn(List.of(arrears("1500.00", ArrearsSourceType.SALARY_REVISION, july.getId())));

        assertThrows(IllegalStateException.class, () -> service.requireCorrectionsUnpaid(june));

        july.setStatus(PayrollRunStatus.PROCESSED);
        assertDoesNotThrow(() -> service.requireCorrectionsUnpaid(june));
    }

    @Test
    void requireRunCurrent_refusesWhenThePayslipsShowOtherArrearsThanTheRunHolds() {
        UUID runId = UUID.randomUUID();
        when(arrearsRepository.findByAppliedToRunId(runId)).thenReturn(List.of(
                arrears("4000.00", ArrearsSourceType.SALARY_REVISION, runId), arrears("-1500.00", ArrearsSourceType.LOP_REVERSAL, runId)));

        assertDoesNotThrow(() -> service.requireRunCurrent(runId, Map.of(employeeId, new BigDecimal("2500.00"))));
        assertThrows(IllegalStateException.class, () -> service.requireRunCurrent(runId, Map.of(employeeId, new BigDecimal("4000.00"))));
        assertThrows(IllegalStateException.class, () -> service.requireRunCurrent(runId, Map.of()));
    }

    @Test
    void lopDaysGivenBack_addsUpReversalsOverridesAndCancelledLeave_countingEachOnce() {
        PayrollRun june = runWith(PayrollRunStatus.LOCKED, cycleStart, cycleEnd);
        Payslip slip = Payslip.builder().id(UUID.randomUUID()).payrollRun(june).employeeId(employeeId).cycleDays(28)
                .grossPay(new BigDecimal("28000.00")).build();
        LopReversalRequest approved = LopReversalRequest.builder().id(UUID.randomUUID()).payslipId(slip.getId())
                .status(LopReversalRequest.APPROVED).reversalDays(new BigDecimal("1.00")).build();
        LopReversalRequest rejected = LopReversalRequest.builder().id(UUID.randomUUID()).payslipId(slip.getId())
                .status(LopReversalRequest.REJECTED).reversalDays(new BigDecimal("2.00")).build();
        when(lopReversalRequestRepository.findByPayslipIdIn(List.of(slip.getId()))).thenReturn(List.of(approved, rejected));
        Arrears ofTheReversal = arrears("1000.00", ArrearsSourceType.LOP_REVERSAL, null);
        ofTheReversal.setSourceId(approved.getId());
        ofTheReversal.setDays(new BigDecimal("1.00"));
        Arrears override = arrears("500.00", ArrearsSourceType.LOP_REVERSAL, null);
        override.setDays(new BigDecimal("0.50"));
        Arrears oldLeaveCancel = arrears("2000.00", ArrearsSourceType.LEAVE_CANCEL, null); // no days stored: 2,000 at 1,000 a day
        when(arrearsRepository.findByEmployeeIdIn(List.of(employeeId))).thenReturn(List.of(ofTheReversal, override, oldLeaveCancel));

        assertEquals(0, new BigDecimal("3.5").compareTo(service.lopDaysGivenBack(List.of(slip)).get(slip.getId())));
    }

    @Test
    void listForRun_noPayslips_returnsEmptyListWithoutQueryingArrears() {
        UUID runId = UUID.randomUUID();
        when(payslipRepository.findByPayrollRunId(runId)).thenReturn(List.of());

        List<ArrearsResponse> result = service.listForRun(runId);

        assertTrue(result.isEmpty());
        verifyNoInteractions(arrearsRepository);
    }

    @Test
    void listForRun_resolvesEmployeeNamesAndSortsNewestFirst() {
        UUID runId = UUID.randomUUID();
        Payslip payslip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId).build();
        when(payslipRepository.findByPayrollRunId(runId)).thenReturn(List.of(payslip));

        Employee employee = Employee.builder().userId(employeeId).fullName("Chandu Shyam").build();
        when(employeeRepository.findAllByIdWithDepartment(List.of(employeeId))).thenReturn(List.of(employee));

        Arrears older = Arrears.builder().id(UUID.randomUUID()).employeeId(employeeId).amount(new BigDecimal("100"))
                .reason("older").sourceType(ArrearsSourceType.LOP_REVERSAL).status(ArrearsStatus.APPLIED)
                .createdAt(LocalDateTime.of(2026, 1, 1, 0, 0)).build();
        Arrears newer = Arrears.builder().id(UUID.randomUUID()).employeeId(employeeId).amount(new BigDecimal("200"))
                .reason("newer").sourceType(ArrearsSourceType.SALARY_REVISION).status(ArrearsStatus.PENDING)
                .createdAt(LocalDateTime.of(2026, 6, 1, 0, 0)).build();
        when(arrearsRepository.findByEmployeeIdIn(List.of(employeeId))).thenReturn(List.of(older, newer));

        List<ArrearsResponse> result = service.listForRun(runId);

        assertEquals(2, result.size());
        assertEquals(newer.getId(), result.get(0).getId());
        assertEquals(older.getId(), result.get(1).getId());
        assertEquals("Chandu Shyam", result.get(0).getEmployeeName());
    }

    @Test
    void listForRun_unknownEmployeeName_fallsBackToUnknown() {
        UUID runId = UUID.randomUUID();
        Payslip payslip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId).build();
        when(payslipRepository.findByPayrollRunId(runId)).thenReturn(List.of(payslip));
        when(employeeRepository.findAllByIdWithDepartment(List.of(employeeId))).thenReturn(List.of());

        Arrears row = Arrears.builder().id(UUID.randomUUID()).employeeId(employeeId).amount(BigDecimal.TEN)
                .reason("r").sourceType(ArrearsSourceType.HOLD_RELEASE).status(ArrearsStatus.PENDING)
                .createdAt(LocalDateTime.now()).build();
        when(arrearsRepository.findByEmployeeIdIn(List.of(employeeId))).thenReturn(List.of(row));

        List<ArrearsResponse> result = service.listForRun(runId);

        assertEquals("Unknown", result.get(0).getEmployeeName());
    }
}
