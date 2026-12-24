package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.StatutoryStepDtos.*;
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
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** PRK-05: the Statutory override step — rows, validation, save and clear. */
@ExtendWith(MockitoExtension.class)
class PayrollRunStatutoryOverrideServiceTest {

    @Mock private PayrollRunRepository runRepository;
    @Mock private StatutoryDeductionOverrideRepository overrideRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private PayslipRepository payslipRepository;
    @Mock private PayslipLineItemRepository lineItemRepository;
    @Mock private StatutoryOverrideService overrideService;
    @Mock private StatutoryDeductionService deductionService;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private PayrollRunStepService stepService;
    @Mock private PayrollRunEligibilityService eligibilityService;

    private PayrollRunStatutoryOverrideService service;
    private final UUID runId = UUID.randomUUID();
    private final UUID empId = UUID.randomUUID();
    private final LocalDate start = LocalDate.of(2026, 12, 1);
    private final LocalDate end = LocalDate.of(2026, 12, 31);
    private PayrollRun run;
    private Employee emp;
    private final TaxSettingsService taxSettings = org.mockito.Mockito.mock(TaxSettingsService.class);

    @BeforeEach
    void setUp() {
        service = new PayrollRunStatutoryOverrideService(runRepository, overrideRepository, employeeRepository, payslipRepository,
                lineItemRepository, overrideService, deductionService, userRepository, auditService, auditSnapshot, stepService, taxSettings,
                eligibilityService);
        lenient().when(eligibilityService.eligibleEmployeeIds(any())).thenReturn(List.of(empId));
        run = PayrollRun.builder().id(runId).cycleStart(start).cycleEnd(end).status(PayrollRunStatus.OPEN).build();
        emp = Employee.builder().userId(empId).fullName("Asha Rao").employeeCode("E-101")
                .location(Location.builder().id(UUID.randomUUID()).country("India").build()).build();
        lenient().when(taxSettings.professionalTaxEnabled()).thenReturn(true);
        lenient().when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        lenient().when(employeeRepository.findById(empId)).thenReturn(Optional.of(emp));
        lenient().when(employeeRepository.findAllById(anyCollection())).thenReturn(List.of(emp));
        lenient().when(payslipRepository.findByPayrollRunIdAndEmployeeId(runId, empId)).thenReturn(Optional.empty());
        lenient().when(overrideService.payBasis(empId, end)).thenReturn(Optional.of(new StatutoryOverrideService.PayBasis(new BigDecimal("40000"), new BigDecimal("20000"))));
        lenient().when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(UUID.randomUUID()).email("hr@test.com").build()));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
        lenient().when(overrideRepository.save(any(StatutoryDeductionOverride.class))).thenAnswer(i -> {
            StatutoryDeductionOverride o = i.getArgument(0);
            if (o.getId() == null) o.setId(UUID.randomUUID());
            return o;
        });
    }

    private SaveOverrideRequest req(String employee, String employer, String comment) {
        SaveOverrideRequest r = new SaveOverrideRequest();
        r.setEmployeeId(empId);
        r.setEmployeeAmount(employee == null ? null : new BigDecimal(employee));
        r.setEmployerAmount(employer == null ? null : new BigDecimal(employer));
        r.setComment(comment);
        return r;
    }

    @Test
    void list_showsCalculatedNextToOverride_withEmployerColumnsOnlyWhereTheyApply() {
        StatutoryDeductionOverride o = StatutoryDeductionOverride.builder().employeeId(empId).ruleType("PF").cycleStart(start).cycleEnd(end)
                .overrideAmount(new BigDecimal("1000")).employerOverrideAmount(new BigDecimal("1100")).overrideReason("Court order").build();
        when(overrideRepository.findByRuleTypeAndCycleStartAndCycleEnd("PF", start, end)).thenReturn(List.of(o));
        when(deductionService.previewFormulaAmount("India", "PF", new BigDecimal("20000"), new BigDecimal("40000"), end)).thenReturn(Optional.of(new BigDecimal("1800")));
        when(deductionService.previewEmployerFormulaAmount("India", "PF", new BigDecimal("20000"), new BigDecimal("40000"), end)).thenReturn(Optional.of(new BigDecimal("1800")));

        OverrideRow row = service.list(runId, "PF", null, 0, 10).rows().get(0);

        assertEquals(0, new BigDecimal("1800").compareTo(row.employeeCalculated()));
        assertEquals(0, new BigDecimal("1000").compareTo(row.employeeOverride()));
        assertEquals(0, new BigDecimal("1800").compareTo(row.employerCalculated()));
        assertEquals(0, new BigDecimal("1100").compareTo(row.employerOverride()));
        assertEquals(0, new BigDecimal("40000").compareTo(row.grossSalary()));
        assertEquals("Court order", row.comment());
        assertEquals(start, row.overrideMonth());
    }

    @Test
    void list_ptHasNoEmployerAmounts_andTdsHasNoCalculatedAmount() {
        StatutoryDeductionOverride pt = StatutoryDeductionOverride.builder().employeeId(empId).ruleType("PROFESSIONAL_TAX").overrideAmount(new BigDecimal("150")).overrideReason("x").build();
        StatutoryDeductionOverride tds = StatutoryDeductionOverride.builder().employeeId(empId).ruleType("TDS").overrideAmount(new BigDecimal("4200")).overrideReason("y").build();
        when(overrideRepository.findByRuleTypeAndCycleStartAndCycleEnd("PROFESSIONAL_TAX", start, end)).thenReturn(List.of(pt));
        when(overrideRepository.findByRuleTypeAndCycleStartAndCycleEnd("TDS", start, end)).thenReturn(List.of(tds));
        lenient().when(deductionService.previewFormulaAmount(any(), eq("PROFESSIONAL_TAX"), any(), any(), any())).thenReturn(Optional.of(new BigDecimal("200")));
        lenient().when(deductionService.previewEmployerFormulaAmount(any(), any(), any(), any(), any())).thenReturn(Optional.of(new BigDecimal("9")));

        OverrideRow ptRow = service.list(runId, "PROFESSIONAL_TAX", null, 0, 10).rows().get(0);
        assertEquals(0, new BigDecimal("200").compareTo(ptRow.employeeCalculated()));
        assertNull(ptRow.employerCalculated());
        assertNull(ptRow.employerOverride());

        OverrideRow tdsRow = service.list(runId, "TDS", null, 0, 10).rows().get(0);
        assertNull(tdsRow.employeeCalculated());
        verify(deductionService, never()).previewFormulaAmount(any(), eq("TDS"), any(), any(), any());
    }

    @Test
    void list_searchesNameOrNumber_andPages() {
        List<StatutoryDeductionOverride> many = new ArrayList<>();
        for (int i = 0; i < 25; i++) many.add(StatutoryDeductionOverride.builder().employeeId(empId).ruleType("LWF").overrideAmount(BigDecimal.TEN).overrideReason("c").build());
        when(overrideRepository.findByRuleTypeAndCycleStartAndCycleEnd("LWF", start, end)).thenReturn(many);

        OverridePage p = service.list(runId, "LWF", null, 2, 10);
        assertEquals(25, p.total());
        assertEquals(5, p.rows().size());
        assertEquals(1, service.list(runId, "LWF", "e-101", 0, 1).rows().size());
        assertEquals(0, service.list(runId, "LWF", "nobody", 0, 10).total());
    }

    @Test
    void save_storesBothSides_keyedByTheRunsCycle_andRequiresAComment() {
        when(overrideRepository.findByEmployeeIdAndRuleTypeAndCycleStartAndCycleEnd(empId, "ESI", start, end)).thenReturn(Optional.empty());

        service.save(runId, "ESI", req("100", "300", "  Wage dispute "), "hr@test.com");

        ArgumentCaptor<StatutoryDeductionOverride> saved = ArgumentCaptor.forClass(StatutoryDeductionOverride.class);
        verify(overrideRepository).save(saved.capture());
        assertEquals(start, saved.getValue().getCycleStart());
        assertEquals(end, saved.getValue().getCycleEnd());
        assertEquals(0, new BigDecimal("300").compareTo(saved.getValue().getEmployerOverrideAmount()));
        assertEquals("Wage dispute", saved.getValue().getOverrideReason());
        verify(stepService).touchAs(runId, PayrollRunStep.OVERRIDE, "hr@test.com");

        assertThrows(IllegalArgumentException.class, () -> service.save(runId, "ESI", req("100", null, "  "), "hr@test.com"));
    }

    @Test
    void save_validatesWhatTheTypeAllows() {
        assertThrows(IllegalArgumentException.class, () -> service.save(runId, "PF", req(null, null, "c"), "hr@test.com"));            // no amount
        assertThrows(IllegalArgumentException.class, () -> service.save(runId, "PROFESSIONAL_TAX", req("1", "2", "c"), "hr@test.com")); // PT has no employer side
        assertThrows(IllegalArgumentException.class, () -> service.save(runId, "TDS", req(null, null, "c"), "hr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.save(runId, "LWF", req(null, "5", "c"), "hr@test.com"));            // LWF employee amount is the deduction
        assertThrows(IllegalArgumentException.class, () -> service.save(runId, "PF", req("-1", null, "c"), "hr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.save(runId, "GRATUITY", req("1", null, "c"), "hr@test.com"));
        verify(overrideRepository, never()).save(any());
    }

    @Test
    void save_andClear_areRefusedOnALockedRun() {
        run.setStatus(PayrollRunStatus.LOCKED);
        assertThrows(IllegalStateException.class, () -> service.save(runId, "PF", req("1", null, "c"), "hr@test.com"));
        assertThrows(IllegalStateException.class, () -> service.clear(runId, "PF", empId, "hr@test.com"));
    }

    @Test
    void clear_removesTheOverrideSoTheCalculatedValueApplies() {
        StatutoryDeductionOverride o = StatutoryDeductionOverride.builder().id(UUID.randomUUID()).employeeId(empId).ruleType("PF").overrideAmount(BigDecimal.ONE).overrideReason("c").build();
        when(overrideRepository.findByEmployeeIdAndRuleTypeAndCycleStartAndCycleEnd(empId, "PF", start, end)).thenReturn(Optional.of(o));

        service.clear(runId, "PF", empId, "hr@test.com");

        verify(overrideRepository).delete(o);
        verify(stepService).touchAs(runId, PayrollRunStep.OVERRIDE, "hr@test.com");
    }
}
