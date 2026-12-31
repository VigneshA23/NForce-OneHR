package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.NeedsAttentionItemResponse;
import com.nforce.onehr.dto.payroll.PayrollOutcomeDtos.*;
import com.nforce.onehr.dto.payroll.PreApprovalSummaryResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** PRK-06: Pay Register rows, status, totals that follow the filters, and View Calculation. */
@ExtendWith(MockitoExtension.class)
class PayrollRunPayRegisterServiceTest {

    @Mock private PayrollRunRepository runRepository;
    @Mock private PayslipRepository payslipRepository;
    @Mock private PayslipLineItemRepository lineItemRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private SalaryHoldRepository salaryHoldRepository;
    @Mock private PayrollRunService payrollRunService;
    @Mock private EmployeeCompensationRepository compensationRepository;
    @Mock private SalaryStructureComponentRepository structureComponentRepository;
    @Mock private SalaryStructureResolutionService resolutionService;
    @Mock private StatutoryDeductionOverrideRepository overrideRepository;
    @Mock private OutsideAnnualPayService outsideAnnualPayService;
    @InjectMocks private PayrollRunPayRegisterService service;

    private final UUID runId = UUID.randomUUID();
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
    private PayrollRun run;

    private Payslip slip(UUID emp, String gross, String net, String lop) {
        return Payslip.builder().id(UUID.randomUUID()).employeeId(emp).cycleDays(31).employedDays(31).lopDays(new BigDecimal(lop))
                .prorationFactor(BigDecimal.ONE).ctc(new BigDecimal("600000")).grossPay(new BigDecimal(gross)).netPay(new BigDecimal(net))
                .totalDeductions(new BigDecimal(gross).subtract(new BigDecimal(net))).build();
    }

    private Employee emp(UUID id, String name, String type) {
        return Employee.builder().userId(id).employeeCode("E-" + name).fullName(name).employmentType(type).build();
    }

    @BeforeEach
    void setUp() {
        run = PayrollRun.builder().id(runId).status(PayrollRunStatus.PROCESSED).cycleStart(LocalDate.of(2026, 12, 1)).cycleEnd(LocalDate.of(2026, 12, 31)).build();
        Payslip pa = slip(a, "50000", "44000", "0"), pb = slip(b, "40000", "36000", "2"), pc = slip(c, "30000", "27000", "0");
        lenient().when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        lenient().when(payslipRepository.findByPayrollRunId(runId)).thenReturn(List.of(pa, pb, pc));
        lenient().when(employeeRepository.findAllById(anyCollection())).thenReturn(List.of(emp(a, "Asha", "FULL_TIME"), emp(b, "Bala", "FULL_TIME"), emp(c, "Chitra", "CONTRACT")));
        lenient().when(lineItemRepository.findRowsByPayrollRunId(runId)).thenReturn(List.of(
                new Object[]{a, UUID.randomUUID(), "Basic", "EARNING", new BigDecimal("50000")},
                new Object[]{a, UUID.randomUUID(), "PF", "DEDUCTION", new BigDecimal("6000")},
                new Object[]{a, UUID.randomUUID(), "Employer PF", "CONTRIBUTION", new BigDecimal("1800")},
                new Object[]{b, UUID.randomUUID(), "Basic", "EARNING", new BigDecimal("40000")},
                new Object[]{b, UUID.randomUUID(), "Employer PF", "CONTRIBUTION", new BigDecimal("1000")},
                new Object[]{c, UUID.randomUUID(), "Basic", "EARNING", new BigDecimal("30000")}));
        lenient().when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(runId, SalaryHoldType.PAYOUT)).thenReturn(Set.of(c));
        PreApprovalSummaryResponse summary = PreApprovalSummaryResponse.builder().needsAttentionDetails(List.of(
                NeedsAttentionItemResponse.builder().employeeId(b).employeeName("Bala").reasons(List.of("Missing PAN")).build())).build();
        lenient().when(payrollRunService.getPreApprovalSummary(runId)).thenReturn(summary);
    }

    @Test
    void register_showsStatusFromAttentionAndHolds_andTotalsEquation() {
        PayRegister r = service.register(runId, new RegisterFilter(null, null, null, null, null));

        assertEquals("DEC 2026", r.monthLabel());
        assertEquals("PROCESSED", r.rows().get(0).status());        // Asha
        assertEquals("NEEDS_ATTENTION", r.rows().get(1).status());  // Bala
        assertEquals("ON_HOLD", r.rows().get(2).status());          // Chitra
        RegisterTotals t = r.totals();
        assertEquals(0, new BigDecimal("107000").compareTo(t.employeeDeposit()));
        assertEquals(0, new BigDecimal("13000").compareTo(t.totalDeductions()));
        assertEquals(0, new BigDecimal("2800").compareTo(t.totalContributions()));
        assertEquals(0, t.employeeDeposit().add(t.totalDeductions()).add(t.totalContributions()).compareTo(t.totalPayrollCost()));
        assertEquals(List.of("Basic", "PF"), r.columns().stream().map(RegisterColumn::name).toList()); // contributions are not columns
        assertEquals(0, new BigDecimal("29.00").compareTo(r.rows().get(1).payableDays()));             // 31 days - 2 LOP
    }

    @Test
    void totals_followTheFilters() {
        PayRegister r = service.register(runId, new RegisterFilter("FULL_TIME", null, null, null, null));
        assertEquals(2, r.totals().employees());
        assertEquals(0, new BigDecimal("80000").compareTo(r.totals().employeeDeposit()));

        PayRegister held = service.register(runId, new RegisterFilter(null, "ON_HOLD", null, null, null));
        assertEquals(1, held.rows().size());
        assertEquals(0, new BigDecimal("27000").compareTo(held.totals().employeeDeposit()));
    }

    @Test
    void register_isNotAvailableBeforePayrollIsProcessed() {
        run.setStatus(PayrollRunStatus.OPEN);
        assertThrows(IllegalStateException.class, () -> service.register(runId, null));
    }

    @Test
    void excel_hasOneRowPerFilteredEmployee() throws Exception {
        PayslipService.PayslipFile f = service.excel(runId, new RegisterFilter("CONTRACT", null, null, null, null));
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(f.data()))) {
            var sheet = wb.getSheetAt(0);
            assertEquals("Chitra", sheet.getRow(1).getCell(2).getStringCellValue());
            assertTrue(sheet.getRow(0).getCell(12).getStringCellValue().equals("Basic"));
        }
    }

    @Test
    void calculation_marksOverriddenStatutoryLines_andShowsStructureVsProrated() {
        Payslip pa = slip(a, "50000", "44000", "0");
        when(payslipRepository.findByPayrollRunIdAndEmployeeId(runId, a)).thenReturn(Optional.of(pa));
        when(employeeRepository.findById(a)).thenReturn(Optional.of(emp(a, "Asha", "FULL_TIME")));
        PayslipLineItem basic = PayslipLineItem.builder().componentName("Basic").componentType("EARNING").amount(new BigDecimal("50000")).prorated(true).build();
        PayslipLineItem pf = PayslipLineItem.builder().componentName("PF").componentType("DEDUCTION").amount(new BigDecimal("6000")).build();
        when(lineItemRepository.findByPayslipId(pa.getId())).thenReturn(List.of(pf, basic));
        when(compensationRepository.findByEmployeeIdAndEffectiveAt(a, run.getCycleEnd())).thenReturn(Optional.empty());
        when(overrideRepository.findByEmployeeId(a)).thenReturn(List.of(StatutoryDeductionOverride.builder().employeeId(a).ruleType("PF")
                .cycleStart(run.getCycleStart()).cycleEnd(run.getCycleEnd()).overrideAmount(new BigDecimal("6000")).build()));

        Calculation calc = service.calculation(runId, a);

        assertTrue(calc.editable());
        assertEquals(31, calc.cycleDays());
        assertEquals(0, new BigDecimal("50000").compareTo(calc.statutoryBaseBasic()));
        CalcLine pfLine = calc.lines().stream().filter(l -> l.name().equals("PF")).findFirst().orElseThrow();
        assertTrue(pfLine.overridden());
        assertEquals("STATUTORY", pfLine.category());
    }
}
