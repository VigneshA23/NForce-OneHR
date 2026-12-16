package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.FnfSheetDto;
import com.nforce.onehr.dto.exit.ExitDtos.ManualLineRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** US-E11: the F&F rules (including the service-year boundaries) and the sheet life cycle. */
@ExtendWith(MockitoExtension.class)
class ExitFnfServiceTest {

    // ---------------------------------------------------------------- pure rules

    private static final LocalDate JOINED = LocalDate.of(2020, 1, 1);

    @Test
    void service_fourYears239DaysIsNotYetFive_240DaysIs_andExactlyFiveIs() {
        // 2020-01-01 + 4 years = 2024-01-01; the last working day is counted, so 239 days later ends on 2024-08-26.
        ExitFnfService.ServiceSpan s239 = ExitFnfService.service(JOINED, LocalDate.of(2024, 8, 26), 240);
        assertEquals(4, s239.completedYears());
        assertEquals(239, s239.extraDays());
        assertEquals(4, s239.countedYears());

        ExitFnfService.ServiceSpan s240 = ExitFnfService.service(JOINED, LocalDate.of(2024, 8, 27), 240);
        assertEquals(240, s240.extraDays());
        assertEquals(5, s240.countedYears());

        ExitFnfService.ServiceSpan exact = ExitFnfService.service(JOINED, LocalDate.of(2024, 12, 31), 240);
        assertEquals(5, exact.completedYears());
        assertEquals(0, exact.extraDays());
        assertEquals(5, exact.countedYears());
    }

    @Test
    void service_oneDayShortOfFiveYearsIsFourYearsAnd365Days() {
        ExitFnfService.ServiceSpan s = ExitFnfService.service(JOINED, LocalDate.of(2024, 12, 30), 240);
        assertEquals(4, s.completedYears());
        assertEquals(5, s.countedYears(), "4 years 364 days is past the 240-day threshold");
    }

    @Test
    void proRata_midMonthLwdIsMonthlyOverDaysInMonthTimesDaysWorked() {
        assertEquals(new BigDecimal("15000.00"), ExitFnfService.proRata(new BigDecimal("31000"), 31, 15));
        assertEquals(new BigDecimal("10000.00"), ExitFnfService.proRata(new BigDecimal("30000"), 30, 10));
    }

    @Test
    void gratuity_isFifteenOverTwentySixTimesBasicTimesYears_andCapped() {
        assertEquals(new BigDecimal("75000.00"), ExitFnfService.gratuity(new BigDecimal("26000"), 5, 15, 26, new BigDecimal("2000000")));
        assertEquals(new BigDecimal("2000000.00"), ExitFnfService.gratuity(new BigDecimal("500000"), 10, 15, 26, new BigDecimal("2000000")).setScale(2));
    }

    @Test
    void encashment_isBasicOverDivisorTimesDays() {
        assertEquals(new BigDecimal("2066.67"), LeaveEncashmentService.amount(new BigDecimal("4"), new BigDecimal("15500"), 30));
        assertEquals(new BigDecimal("2384.62"), LeaveEncashmentService.amount(new BigDecimal("4"), new BigDecimal("15500"), 26));
    }

    @Test
    void net_isEarningsMinusDeductions() {
        assertEquals(new BigDecimal("-500.00"), ExitFnfService.net(new BigDecimal("1000"), new BigDecimal("1500")));
    }

    // ---------------------------------------------------------------- sheet

    @Mock private ExitFnfRepository fnfRepository;
    @Mock private ExitSettlementLineRepository lineRepository;
    @Mock private ExitCaseRepository caseRepository;
    @Mock private ExitEventRepository eventRepository;
    @Mock private ExitSettingsRepository settingsRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private ExpenseClaimRepository expenseClaimRepository;
    @Mock private AdHocDeductionRepository adHocDeductionRepository;
    @Mock private ExitNoticeService noticeService;
    @Mock private LeaveExitService leaveExitService;
    @Mock private LeaveDebtService leaveDebtService;
    @Mock private LeaveEncashmentService encashmentService;
    @Mock private StatutoryDeductionService statutoryService;
    @Mock private AuditService auditService;
    @Mock private NotificationService notificationService;
    @Mock private PayrollRunRepository payrollRunRepository;
    @InjectMocks private ExitFnfService service;

    private final UUID empId = UUID.randomUUID();
    private final UUID hrId = UUID.randomUUID();
    private final LocalDate lwd = LocalDate.of(2026, 3, 15);
    private final List<ExitSettlementLine> lines = new ArrayList<>();
    private ExitFnf stored;
    private ExitCase exit;
    private Employee emp;

    @BeforeEach
    void setUp() {
        exit = ExitCase.builder().id(UUID.randomUUID()).employeeUserId(empId).status(ExitCase.CLEARANCE_COMPLETED).exitType("RESIGNATION")
                .finalLwd(lwd).build();
        emp = Employee.builder().userId(empId).fullName("Asha Rao").employeeCode("E1").joiningDate(lwd.minusYears(6)).build();
        lenient().when(caseRepository.findById(exit.getId())).thenReturn(Optional.of(exit));
        lenient().when(userRepository.findByEmail("hr@x.com")).thenReturn(Optional.of(User.builder().id(hrId).email("hr@x.com").build()));
        lenient().when(userRepository.findByEmail("emp@x.com")).thenReturn(Optional.of(User.builder().id(empId).email("emp@x.com").build()));
        lenient().when(employeeRepository.findById(empId)).thenReturn(Optional.of(emp));
        lenient().when(settingsRepository.findById(ExitSettings.SINGLETON_ID)).thenReturn(Optional.of(ExitSettings.builder().build()));
        lenient().when(noticeService.monthlyPay(eq(empId), any(), eq(ExitNoticeService.GROSS))).thenReturn(new BigDecimal("31000"));
        lenient().when(noticeService.monthlyPay(eq(empId), any(), eq(ExitNoticeService.BASIC))).thenReturn(new BigDecimal("15500"));
        lenient().when(encashmentService.monthlyBase(eq(empId), any(), anyString())).thenReturn(new BigDecimal("15500"));
        lenient().when(leaveExitService.encashableDays(empId)).thenReturn(new BigDecimal("4"));
        lenient().when(leaveDebtService.exitRecoveryDays(empId)).thenReturn(BigDecimal.ZERO);
        lenient().when(expenseClaimRepository.findByEmployeeUserIdOrderByCreatedAtDesc(empId)).thenReturn(List.of());
        lenient().when(adHocDeductionRepository.findByEmployeeIdAndStatus(any(), anyString())).thenReturn(List.of());
        lenient().when(statutoryService.computeDeductions(any(), any(), any(), any(), any())).thenReturn(
                List.of(new StatutoryDeductionService.ComputedDeduction(SalaryComponent.builder().name("PF").build(), new BigDecimal("900.00"))));
        // an in-memory settlement-line and F&F store
        lenient().when(lineRepository.save(any(ExitSettlementLine.class))).thenAnswer(i -> {
            ExitSettlementLine l = i.getArgument(0);
            if (l.getId() == null) l.setId(UUID.randomUUID());
            lines.add(l);
            return l;
        });
        lenient().when(lineRepository.findByCaseId(exit.getId())).thenAnswer(i -> new ArrayList<>(lines));
        lenient().when(lineRepository.findById(any(UUID.class))).thenAnswer(i -> lines.stream().filter(l -> l.getId().equals(i.getArgument(0))).findFirst());
        lenient().doAnswer(i -> lines.remove(i.<ExitSettlementLine>getArgument(0))).when(lineRepository).delete(any(ExitSettlementLine.class));
        lenient().when(fnfRepository.findByCaseId(exit.getId())).thenAnswer(i -> Optional.ofNullable(stored));
        lenient().when(fnfRepository.save(any(ExitFnf.class))).thenAnswer(i -> stored = i.getArgument(0));
        // the earlier stories' deduction lines are already there
        lines.add(ExitSettlementLine.builder().id(UUID.randomUUID()).caseId(exit.getId()).lineType(ExitSettlementLine.NOTICE_RECOVERY)
                .direction(ExitSettlementLine.DEDUCTION).description("Notice recovery").amount(new BigDecimal("5000.00")).build());
    }

    @Test
    void calculate_buildsEarningsAndDeductionsAndNetMatchesTheirDifference() {
        FnfSheetDto sheet = service.calculate(exit.getId(), "hr@x.com");
        // salary 31000/31 x 15 days, encashment 4 x 15500/30, gratuity 15/26 x 15500 x 6 years
        assertEquals(new BigDecimal("15000.00"), amount(sheet.earnings(), ExitSettlementLine.SALARY));
        assertEquals(new BigDecimal("2066.67"), amount(sheet.earnings(), ExitSettlementLine.LEAVE_ENCASHMENT));
        assertEquals(new BigDecimal("53653.85"), amount(sheet.earnings(), ExitSettlementLine.GRATUITY));
        assertEquals(new BigDecimal("900.00"), amount(sheet.deductions(), ExitSettlementLine.STATUTORY));
        assertEquals(new BigDecimal("5000.00"), amount(sheet.deductions(), ExitSettlementLine.NOTICE_RECOVERY), "the E06 notice line flows in");
        assertEquals(new BigDecimal("70720.52"), sheet.totalEarnings());
        assertEquals(new BigDecimal("5900.00"), sheet.totalDeductions());
        assertEquals(sheet.totalEarnings().subtract(sheet.totalDeductions()), sheet.netAmount());
        assertFalse(sheet.recoverable());
        assertEquals("Net Payable to Employee", sheet.netLabel());
        assertEquals(lwd.plusDays(2), sheet.paymentDate());
    }

    @Test
    void calculate_leaveTakenBeyondTheEntitlement_isRecoveredAtTheEncashmentRate() {
        when(leaveDebtService.exitRecoveryDays(empId)).thenReturn(new BigDecimal("2"));
        FnfSheetDto sheet = service.calculate(exit.getId(), "hr@x.com");
        // 2 days x 15500 / 30, the same rate leave is encashed at
        assertEquals(new BigDecimal("1033.33"), amount(sheet.deductions(), ExitSettlementLine.LEAVE_RECOVERY));
        assertEquals(new BigDecimal("6933.33"), sheet.totalDeductions());

        // recalculated with nothing owed any more: the line goes
        when(leaveDebtService.exitRecoveryDays(empId)).thenReturn(BigDecimal.ZERO);
        assertNull(amount(service.calculate(exit.getId(), "hr@x.com").deductions(), ExitSettlementLine.LEAVE_RECOVERY));
    }

    @Test
    void calculate_leaveRecoveryWithoutASalaryStructure_isAWarning_notALine() {
        when(leaveDebtService.exitRecoveryDays(empId)).thenReturn(new BigDecimal("2"));
        when(encashmentService.monthlyBase(eq(empId), any(), anyString())).thenReturn(null);
        FnfSheetDto sheet = service.calculate(exit.getId(), "hr@x.com");
        assertNull(amount(sheet.deductions(), ExitSettlementLine.LEAVE_RECOVERY));
        assertTrue(sheet.warnings().stream().anyMatch(w -> w.startsWith("Leave taken beyond the entitlement could not be recovered")), sheet.warnings().toString());
    }

    @Test
    void calculate_belowTheServiceThresholdHasNoGratuityAndSaysWhy() {
        emp.setJoiningDate(lwd.minusYears(2));
        FnfSheetDto sheet = service.calculate(exit.getId(), "hr@x.com");
        assertNull(amount(sheet.earnings(), ExitSettlementLine.GRATUITY));
        assertTrue(sheet.warnings().stream().anyMatch(w -> w.startsWith("Not eligible for gratuity")));
    }

    @Test
    void calculate_aNegativeNetIsShownAsRecoverableFromTheEmployee() {
        lines.add(ExitSettlementLine.builder().id(UUID.randomUUID()).caseId(exit.getId()).lineType(ExitSettlementLine.ASSET_RECOVERY)
                .direction(ExitSettlementLine.DEDUCTION).description("Laptop lost").amount(new BigDecimal("500000.00")).build());
        FnfSheetDto sheet = service.calculate(exit.getId(), "hr@x.com");
        assertTrue(sheet.netAmount().signum() < 0);
        assertTrue(sheet.recoverable());
        assertEquals("Amount Recoverable from Employee", sheet.netLabel());
    }

    @Test
    void finalize_locksTheSheet_andEditsNeedAReopenWithAReason() {
        service.calculate(exit.getId(), "hr@x.com");
        FnfSheetDto done = service.finalizeSheet(exit.getId(), "hr@x.com");
        assertEquals("FINALIZED", done.status());
        assertThrows(IllegalStateException.class, () -> service.calculate(exit.getId(), "hr@x.com"));
        ManualLineRequest bonus = new ManualLineRequest("BONUS", "Spot bonus", new BigDecimal("1000"));
        assertThrows(IllegalStateException.class, () -> service.addLine(exit.getId(), bonus, "hr@x.com"));
        assertThrows(IllegalArgumentException.class, () -> service.reopen(exit.getId(), " ", "hr@x.com"));

        FnfSheetDto reopened = service.reopen(exit.getId(), "Bonus was missed", "hr@x.com");
        assertEquals("DRAFT", reopened.status());
        assertEquals(1, reopened.reopenCount());
        assertEquals("Bonus was missed", reopened.reopenReason());
        FnfSheetDto edited = service.addLine(exit.getId(), bonus, "hr@x.com");
        assertEquals(new BigDecimal("1000.00"), amount(edited.earnings(), ExitSettlementLine.BONUS));
    }

    @Test
    void finalize_needsClearanceCompletedAndNoUnreleasedHold() {
        exit.setStatus(ExitCase.APPROVED);
        assertThrows(IllegalStateException.class, () -> service.finalizeSheet(exit.getId(), "hr@x.com"));
        exit.setStatus(ExitCase.CLEARANCE_COMPLETED);
        exit.setFnfHold(true);
        assertThrows(IllegalStateException.class, () -> service.finalizeSheet(exit.getId(), "hr@x.com"));
        exit.setFnfReleasedAt(java.time.LocalDateTime.now());
        assertEquals("FINALIZED", service.finalizeSheet(exit.getId(), "hr@x.com").status());
    }

    @Test
    void theEmployeeCannotProcessTheirOwnSettlement() {
        assertThrows(AccessDeniedException.class, () -> service.calculate(exit.getId(), "emp@x.com"));
    }

    private static BigDecimal amount(List<com.nforce.onehr.dto.exit.ExitDtos.FnfLineDto> list, String type) {
        return list.stream().filter(l -> l.lineType().equals(type)).map(com.nforce.onehr.dto.exit.ExitDtos.FnfLineDto::amount).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ PRK-04: payroll run

    private ExitFnf finalized(UUID runId) {
        stored = ExitFnf.builder().caseId(exit.getId()).status(ExitFnf.FINALIZED).payrollRunId(runId).build();
        return stored;
    }

    private void salaryAndEncashmentLines() {
        lines.add(ExitSettlementLine.builder().id(UUID.randomUUID()).caseId(exit.getId()).lineType(ExitSettlementLine.SALARY).direction(ExitSettlementLine.EARNING).description("Salary").amount(new BigDecimal("15000")).build());
        lines.add(ExitSettlementLine.builder().id(UUID.randomUUID()).caseId(exit.getId()).lineType(ExitSettlementLine.STATUTORY).direction(ExitSettlementLine.DEDUCTION).description("PF").amount(new BigDecimal("900")).build());
        lines.add(ExitSettlementLine.builder().id(UUID.randomUUID()).caseId(exit.getId()).lineType(ExitSettlementLine.LEAVE_ENCASHMENT).direction(ExitSettlementLine.EARNING).description("4 days").amount(new BigDecimal("2000")).build());
    }

    @Test
    void claimForRun_returnsFinalisedLinesWithoutSalaryOrStatutory_andLinksTheRun() {
        UUID runId = UUID.randomUUID();
        finalized(null);
        salaryAndEncashmentLines();
        when(caseRepository.findInCycle(any(), any(), any(), any())).thenReturn(List.of(exit));

        List<ExitFnfService.RunLine> out = service.claimForRun(empId, lwd.withDayOfMonth(1), lwd.withDayOfMonth(31), runId);

        // the notice recovery (from setUp) and the leave encashment; the run itself pays the salary and statutory deductions
        assertEquals(java.util.Set.of(ExitSettlementLine.NOTICE_RECOVERY, ExitSettlementLine.LEAVE_ENCASHMENT),
                out.stream().map(ExitFnfService.RunLine::lineType).collect(java.util.stream.Collectors.toSet()));
        assertEquals(runId, stored.getPayrollRunId());
    }

    @Test
    void claimForRun_skipsADraft_andOneAlreadyAddedToAnotherRun() {
        UUID runId = UUID.randomUUID();
        salaryAndEncashmentLines();
        when(caseRepository.findInCycle(any(), any(), any(), any())).thenReturn(List.of(exit));

        stored = ExitFnf.builder().caseId(exit.getId()).status(ExitFnf.DRAFT).build();
        assertTrue(service.claimForRun(empId, lwd, lwd, runId).isEmpty());

        finalized(UUID.randomUUID());
        assertTrue(service.claimForRun(empId, lwd, lwd, runId).isEmpty());
    }

    @Test
    void reopen_isRefusedOnceTheSettlementIsInALockedRun_andUnlinksItFromAnOpenOne() {
        UUID runId = UUID.randomUUID();
        finalized(runId);
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(PayrollRun.builder().id(runId).status(PayrollRunStatus.LOCKED).build()));
        assertThrows(IllegalStateException.class, () -> service.reopen(exit.getId(), "Correction", "hr@x.com"));

        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(PayrollRun.builder().id(runId).status(PayrollRunStatus.PROCESSED).build()));
        service.reopen(exit.getId(), "Correction", "hr@x.com");
        assertNull(stored.getPayrollRunId());
        assertEquals(ExitFnf.DRAFT, stored.getStatus());
    }
}
