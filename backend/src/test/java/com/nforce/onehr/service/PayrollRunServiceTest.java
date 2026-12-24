package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.*;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Pure Mockito unit tests — same approach as the rest of this epic's service tests. */
@ExtendWith(MockitoExtension.class)
class PayrollRunServiceTest {

    @Mock private PayrollRunRepository payrollRunRepository;
    @Mock private PayslipRepository payslipRepository;
    @Mock private PayslipLineItemRepository payslipLineItemRepository;
    @Mock private PayGroupRepository payGroupRepository;
    @Mock private EmployeeCompensationRepository employeeCompensationRepository;
    @Mock private SalaryStructureComponentRepository salaryStructureComponentRepository;
    @Mock private PayrollLopCalculationService payrollLopCalculationService;
    @Mock private PayrollProrationService payrollProrationService;
    @Mock private AdHocPaymentRepository adHocPaymentRepository;
    @Mock private RecurringAdHocPaymentRuleRepository recurringAdHocPaymentRuleRepository;
    @Mock private AdHocDeductionRepository adHocDeductionRepository;
    @Mock private AdHocDeductionInstallmentRepository adHocDeductionInstallmentRepository;
    @Mock private SalaryHoldRepository salaryHoldRepository;
    @Mock private PayrollRunReviewService payrollRunReviewService;
    @Mock private LeaveDebtService leaveDebtService;
    @Mock private StatutoryDeductionService statutoryDeductionService;
    @Mock private ArrearsService arrearsService;
    @Mock private SalaryComponentRepository salaryComponentRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private PayslipService payslipService;
    @Mock private PayRegisterExcelService payRegisterExcelService;
    @Mock private PayrollRunEventService eventService;
    @Mock private ArrearsRepository arrearsRepository;
    @Mock private PayrollRunReviewItemRepository payrollRunReviewItemRepository;
    @Mock private BankTransferExcelService bankTransferExcelService;
    @Mock private OtCalculationRepository otCalculationRepository;
    @Mock private LopReversalService lopReversalService;

    private PayrollRunService service;

    private final UUID actorId = UUID.randomUUID();
    private final String actorEmail = "hr.admin@test.com";
    private final UUID payGroupId = UUID.randomUUID();
    private final UUID employeeId = UUID.randomUUID();
    private final UUID structureId = UUID.randomUUID();

    private final LocalDate referenceDate = LocalDate.of(2026, 6, 15);
    private final LocalDate cycleStart = LocalDate.of(2026, 6, 1);
    private final LocalDate cycleEnd = LocalDate.of(2026, 6, 28); // 28-day cycle, same pattern as other tests

    private final Role hrAdminRole = Role.builder().id(1).code("HR_ADMIN").displayName("HR Admin").build();
    private final Role superAdminRole = Role.builder().id(2).code("SUPER_ADMIN").displayName("Super Admin").build();

    @BeforeEach
    void setUp() {
        service = new PayrollRunService(payrollRunRepository, payslipRepository, payslipLineItemRepository,
                payGroupRepository, employeeCompensationRepository, salaryStructureComponentRepository,
                payrollLopCalculationService, payrollProrationService,
                adHocPaymentRepository, recurringAdHocPaymentRuleRepository, adHocDeductionRepository, adHocDeductionInstallmentRepository,
                salaryHoldRepository, payrollRunReviewService, leaveDebtService, new SalaryStructureResolutionService(),
                statutoryDeductionService, arrearsService, salaryComponentRepository, employeeRepository,
                userRepository, auditService, auditSnapshot, payslipService, payRegisterExcelService, eventService,
                arrearsRepository, payrollRunReviewItemRepository, bankTransferExcelService, otCalculationRepository,
                mock(LeaveEncashmentService.class), mock(PayrollRunSettlementService.class),
                new PayrollRunEligibilityService(employeeCompensationRepository, employeeRepository, payslipRepository,
                        payGroupRepository, payrollRunRepository), lopReversalService);

        lenient().when(recurringAdHocPaymentRuleRepository.findActiveForPayGroup(any())).thenReturn(List.of());

        // US-C13 Phase 3 default: no statutory deductions, no Location — every existing test in
        // this class predates the statutory engine and asserts totals/line-items without it: it
        // may compute to "nothing" in them, never throw. Tests exercising the engine itself live in
        // StatutoryDeductionServiceTest; tests here that care about the integration point override
        // this stub explicitly.
        // Joined well before any test's cycle window, never exited — every existing test's
        // employee passes generateDraft's own "actually employed through this window" filter by
        // default; the filter's own exclusion behavior is covered by its dedicated tests below.
        // Bank details set on the shared default so existing tests don't spuriously trip the
        // "missing bank details" needs-attention check added for the bank-transfer file — tests
        // that specifically exercise that check build their own bank-detail-less Employee instead.
        Employee defaultEmployee = Employee.builder().userId(employeeId).joiningDate(LocalDate.of(2000, 1, 1))
                .bankAccountNumber("1234567890").bankIfsc("HDFC0000001").panNumber("ABCDE1234F").build();
        lenient().when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(defaultEmployee));
        lenient().when(employeeRepository.findAllById(any())).thenReturn(List.of(defaultEmployee));
        lenient().when(statutoryDeductionService.computeDeductions(any(), any(), any(), any(), any())).thenReturn(List.of());
        // Arrears default: nothing PENDING — tests exercising the trigger/apply integration
        // override this stub explicitly.
        lenient().when(arrearsService.findPendingFor(any(), any())).thenReturn(List.of());
        lenient().when(arrearsService.markApplied(any(), any())).thenReturn(true);

        // Default actor holds HR_ADMIN — matches this app's one real approver role before US-C09,
        // and the legacy single-HR_ADMIN-stage default evaluatePayrollRun falls back to below.
        User actor = User.builder().id(actorId).email(actorEmail).roles(Set.of(hrAdminRole)).build();
        lenient().when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");

        PayGroup payGroup = PayGroup.builder().id(payGroupId).cycleStartDay(1).cycleEndDay(28).build();
        lenient().when(payGroupRepository.findById(payGroupId)).thenReturn(Optional.of(payGroup));

        lenient().when(payrollRunRepository.save(any(PayrollRun.class))).thenAnswer(inv -> {
            PayrollRun r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
        lenient().when(payslipRepository.save(any(Payslip.class))).thenAnswer(inv -> {
            Payslip p = inv.getArgument(0);
            if (p.getId() == null) p.setId(UUID.randomUUID());
            return p;
        });
        lenient().when(payslipLineItemRepository.save(any(PayslipLineItem.class))).thenAnswer(inv -> inv.getArgument(0));

        // No LOP/proration reduction by default — full 28-day cycle, fully employed, no LOP.
        lenient().when(payrollLopCalculationService.recomputeWithDetails(any(), any())).thenReturn(
                new PayrollLopCalculationService.RecomputeResult(
                        PayrollLopCalculationResponse.builder().effectiveLopDays(BigDecimal.ZERO).build(), List.of(), List.of()));
        lenient().when(payrollProrationService.recompute(any(), any())).thenReturn(
                PayrollProrationResponse.builder().cycleDays(28).employedDays(28).prorationFactor(new BigDecimal("1.0000")).build());

        // US-C24: no ad-hoc payments by default.
        lenient().when(adHocPaymentRepository.findByPayrollRunIdAndEmployeeId(any(), any())).thenReturn(List.of());

        // US-C25: no ad-hoc deductions by default.
        lenient().when(adHocDeductionRepository.findByEmployeeIdAndStatus(any(), any())).thenReturn(List.of());
        lenient().when(adHocDeductionInstallmentRepository.save(any(AdHocDeductionInstallment.class))).thenAnswer(inv -> {
            AdHocDeductionInstallment i = inv.getArgument(0);
            if (i.getId() == null) i.setId(UUID.randomUUID());
            return i;
        });
        lenient().when(adHocDeductionRepository.save(any(AdHocDeduction.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(adHocDeductionInstallmentRepository.findByPayrollRunId(any())).thenReturn(List.of());

        // US-C22/US-C23: no pending review items by default — individual tests override to verify
        // submit()'s gating.
        lenient().when(payrollRunReviewService.isStepComplete(any(), any())).thenReturn(true);

        // US-C26: no active salary holds (of either type) by default.
        lenient().when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(any(), any())).thenReturn(Set.of());
    }

    private SalaryComponent catalogComponent(String name, String type, boolean prorateOnLop) {
        return SalaryComponent.builder().id(UUID.randomUUID()).name(name).type(type).prorateOnLop(prorateOnLop).build();
    }

    private SalaryStructureComponent structureComponent(SalaryComponent catalog, String calcType, BigDecimal value, UUID referenceId) {
        return SalaryStructureComponent.builder().id(UUID.randomUUID()).component(catalog).calcType(calcType)
                .value(value).referenceStructureComponentId(referenceId).build();
    }

    private EmployeeCompensation compensation(BigDecimal ctc) {
        SalaryStructure structure = SalaryStructure.builder().id(structureId).name("Test Structure").build();
        return EmployeeCompensation.builder().id(UUID.randomUUID()).employeeId(employeeId).payGroupId(payGroupId).structure(structure)
                .ctc(ctc).effectiveFrom(LocalDate.of(2026, 1, 1)).build();
    }

    /** Runs Process Payroll against a freshly opened (OPEN, empty) run for the test cycle. */
    private PayrollRunResponse generate() {
        PayrollRun open = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(payGroupId).cycleStart(cycleStart).cycleEnd(cycleEnd)
                .status(PayrollRunStatus.OPEN).totalGross(BigDecimal.ZERO).totalDeductions(BigDecimal.ZERO).totalNet(BigDecimal.ZERO).build();
        lenient().when(payrollRunRepository.findById(open.getId())).thenReturn(Optional.of(open));
        return service.process(open.getId(), actorEmail);
    }

    private GenerateDraftRequest generateReq() {
        GenerateDraftRequest req = new GenerateDraftRequest();
        req.setPayGroupId(payGroupId);
        req.setReferenceDate(referenceDate);
        return req;
    }

    @Test
    void generateDraft_realKekaStructure_computesEveryComponentCorrectly() {
        // The org's actual confirmed 2026-27 structure (Keka screenshot, 2026-11-05): Basic =
        // 50% of Gross, HRA = 40% of Basic, LTA = 20% of Basic, Conveyance fixed 19,200/year
        // (not prorated), Other Allowances = balancing remainder. All FIXED/PERCENT_OF_* values
        // are ANNUAL — confirmed by that same screenshot showing Conveyance as 19,200, i.e.
        // 1,600/month x 12, not 1,600 itself.
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryComponent hraCatalog = catalogComponent("HRA", SalaryComponentType.EARNING, true);
        SalaryComponent ltaCatalog = catalogComponent("LTA (Travel Reimbursement)", SalaryComponentType.REIMBURSEMENT, true);
        SalaryComponent conveyanceCatalog = catalogComponent("Conveyance Allowance", SalaryComponentType.EARNING, false);
        SalaryComponent otherCatalog = catalogComponent("Other/Special Allowance", SalaryComponentType.EARNING, true);

        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.PERCENT_OF_GROSS, new BigDecimal("50"), null);
        SalaryStructureComponent hra = structureComponent(hraCatalog, SalaryCalculationType.PERCENT_OF_COMPONENT, new BigDecimal("40"), basic.getId());
        SalaryStructureComponent lta = structureComponent(ltaCatalog, SalaryCalculationType.PERCENT_OF_COMPONENT, new BigDecimal("20"), basic.getId());
        SalaryStructureComponent conveyance = structureComponent(conveyanceCatalog, SalaryCalculationType.FIXED, new BigDecimal("19200"), null);
        SalaryStructureComponent balancing = structureComponent(otherCatalog, SalaryCalculationType.BALANCING_REMAINDER, null, null);

        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic, hra, lta, conveyance, balancing));

        PayrollRunResponse resp = generate();

        org.mockito.ArgumentCaptor<PayslipLineItem> captor = org.mockito.ArgumentCaptor.forClass(PayslipLineItem.class);
        verify(payslipLineItemRepository, times(5)).save(captor.capture());
        Map<String, BigDecimal> byName = captor.getAllValues().stream()
                .collect(java.util.stream.Collectors.toMap(PayslipLineItem::getComponentName, PayslipLineItem::getAmount));

        // Annual: Basic=600,000; HRA=240,000; LTA=120,000; Conveyance=19,200; Other=1,200,000-979,200=220,800.
        // Monthly (/12): Basic=50,000; HRA=20,000; LTA=10,000; Conveyance=1,600; Other=18,400. Sums to CTC/12 exactly.
        assertEquals(0, new BigDecimal("50000.00").compareTo(byName.get("Basic")));
        assertEquals(0, new BigDecimal("20000.00").compareTo(byName.get("HRA")));
        assertEquals(0, new BigDecimal("10000.00").compareTo(byName.get("LTA (Travel Reimbursement)")));
        assertEquals(0, new BigDecimal("1600.00").compareTo(byName.get("Conveyance Allowance")));
        assertEquals(0, new BigDecimal("18400.00").compareTo(byName.get("Other/Special Allowance")));

        assertEquals(PayrollRunStatus.PROCESSED, resp.getStatus());
        assertEquals(1, resp.getEmployeeCount());
        assertEquals(0, new BigDecimal("100000.00").compareTo(resp.getTotalGross()));
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getTotalDeductions()));
        assertEquals(0, new BigDecimal("100000.00").compareTo(resp.getTotalNet()));
        verify(auditService).log(eq(actorId), eq("PAYROLL_RUN_PROCESSED"), any(), any(), any());
    }

    @Test
    void generateDraft_percentOfGross_usesCtcMonthlyAsGross() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.PERCENT_OF_GROSS, new BigDecimal("40"), null);

        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        PayrollRunResponse resp = generate();

        // 40% of CTC monthly (100,000) = 40,000.
        assertEquals(0, new BigDecimal("40000.00").compareTo(resp.getTotalGross()));
    }

    @Test
    void generateDraft_statutoryDeductions_addedAsLineItemsAndToTotalDeductions() {
        // US-C13 Phase 3 — PayrollRunService doesn't compute PF/ESI/PT itself, it just passes this
        // payslip's own Basic/grossPay to StatutoryDeductionService and turns whatever comes back
        // into line items; the formulas themselves are covered by StatutoryDeductionServiceTest.
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.PERCENT_OF_GROSS, new BigDecimal("50"), null);

        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        SalaryComponent pfCatalog = SalaryComponent.builder().id(UUID.randomUUID()).name("PF").type(SalaryComponentType.DEDUCTION).build();
        when(statutoryDeductionService.computeDeductions(any(), any(), any(), any(), eq(cycleEnd)))
                .thenReturn(List.of(new StatutoryDeductionService.ComputedDeduction(pfCatalog, new BigDecimal("6000.00"))));

        PayrollRunResponse resp = generate();

        org.mockito.ArgumentCaptor<PayslipLineItem> captor = org.mockito.ArgumentCaptor.forClass(PayslipLineItem.class);
        verify(payslipLineItemRepository, times(2)).save(captor.capture());
        PayslipLineItem pfLine = captor.getAllValues().stream().filter(i -> "PF".equals(i.getComponentName())).findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("6000.00").compareTo(pfLine.getAmount()));
        assertFalse(pfLine.isProrated());

        // Gross (50% of 100,000 CTC-monthly = 50,000) unaffected; deduction subtracted into net.
        assertEquals(0, new BigDecimal("50000.00").compareTo(resp.getTotalGross()));
        assertEquals(0, new BigDecimal("6000.00").compareTo(resp.getTotalDeductions()));
        assertEquals(0, new BigDecimal("44000.00").compareTo(resp.getTotalNet()));
    }

    @Test
    void generateDraft_noStatutoryRulesConfigured_behavesExactlyAsBeforeThisPhase() {
        // The default stub (empty list) from setUp — an unconfigured tenant must still generate
        // payroll with zero statutory line items, not fail.
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.PERCENT_OF_GROSS, new BigDecimal("50"), null);

        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        PayrollRunResponse resp = generate();

        verify(payslipLineItemRepository, times(1)).save(any(PayslipLineItem.class));
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getTotalDeductions()));
    }

    @Test
    void generateDraft_pendingPositiveArrears_becomesAnEarningLineItem_andIsMarkedApplied() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.PERCENT_OF_GROSS, new BigDecimal("50"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        Arrears pending = Arrears.builder().id(UUID.randomUUID()).employeeId(employeeId).amount(new BigDecimal("4000.00")).build();
        when(arrearsService.findPendingFor(employeeId, cycleStart)).thenReturn(List.of(pending));
        SalaryComponent arrearsCatalog = SalaryComponent.builder().id(UUID.randomUUID()).name("Arrears").type(SalaryComponentType.AD_HOC_EARNING).active(true).build();
        when(salaryComponentRepository.findByNameIgnoreCase("Arrears")).thenReturn(Optional.of(arrearsCatalog));

        PayrollRunResponse resp = generate();

        org.mockito.ArgumentCaptor<PayslipLineItem> captor = org.mockito.ArgumentCaptor.forClass(PayslipLineItem.class);
        verify(payslipLineItemRepository, times(2)).save(captor.capture());
        PayslipLineItem arrearsLine = captor.getAllValues().stream().filter(i -> "Arrears".equals(i.getComponentName())).findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("4000.00").compareTo(arrearsLine.getAmount()));
        assertFalse(arrearsLine.isProrated());

        // 50,000 (50% of CTC-monthly) + 4,000 arrears = 54,000 gross; no deductions.
        assertEquals(0, new BigDecimal("54000.00").compareTo(resp.getTotalGross()));
        verify(arrearsService).markApplied(pending, resp.getId());
    }

    @Test
    void generateDraft_pendingNegativeArrears_becomesARecoveryDeduction() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.PERCENT_OF_GROSS, new BigDecimal("50"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        Arrears pending = Arrears.builder().id(UUID.randomUUID()).employeeId(employeeId).amount(new BigDecimal("-1500.00")).build();
        when(arrearsService.findPendingFor(employeeId, cycleStart)).thenReturn(List.of(pending));
        SalaryComponent recoveryCatalog = SalaryComponent.builder().id(UUID.randomUUID()).name("Arrears Recovery").type(SalaryComponentType.AD_HOC_DEDUCTION).active(true).build();
        when(salaryComponentRepository.findByNameIgnoreCase("Arrears Recovery")).thenReturn(Optional.of(recoveryCatalog));

        PayrollRunResponse resp = generate();

        org.mockito.ArgumentCaptor<PayslipLineItem> captor = org.mockito.ArgumentCaptor.forClass(PayslipLineItem.class);
        verify(payslipLineItemRepository, times(2)).save(captor.capture());
        PayslipLineItem recoveryLine = captor.getAllValues().stream().filter(i -> "Arrears Recovery".equals(i.getComponentName())).findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("1500.00").compareTo(recoveryLine.getAmount())); // stored as a positive deduction amount

        assertEquals(0, new BigDecimal("1500.00").compareTo(resp.getTotalDeductions()));
        verify(arrearsService).markApplied(pending, resp.getId());
    }

    @Test
    void generateDraft_pendingArrearsWithNoCatalogComponent_isLeftPendingNotSilentlyDropped() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.PERCENT_OF_GROSS, new BigDecimal("50"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        Arrears pending = Arrears.builder().id(UUID.randomUUID()).employeeId(employeeId).amount(new BigDecimal("4000.00")).build();
        when(arrearsService.findPendingFor(employeeId, cycleStart)).thenReturn(List.of(pending));
        when(salaryComponentRepository.findByNameIgnoreCase("Arrears")).thenReturn(Optional.empty());

        generate();

        verify(payslipLineItemRepository, times(1)).save(any(PayslipLineItem.class)); // just Basic, no arrears line
        verify(arrearsService, never()).markApplied(any(), any());
    }

    @Test
    void generateDraft_prorationReducesOnlyProrateOnLopComponents() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryComponent conveyanceCatalog = catalogComponent("Conveyance Allowance", SalaryComponentType.EARNING, false);
        // FIXED values are annual — 336,000/year = 28,000/month; 19,200/year = 1,600/month (the real Conveyance figure).
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("336000"), null);
        SalaryStructureComponent conveyance = structureComponent(conveyanceCatalog, SalaryCalculationType.FIXED, new BigDecimal("19200"), null);

        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic, conveyance));
        // 2 LOP days out of a 28-day cycle, fully employed: factor = (28-2)/28 = 0.9286
        when(payrollLopCalculationService.recomputeWithDetails(any(), any())).thenReturn(
                new PayrollLopCalculationService.RecomputeResult(
                        PayrollLopCalculationResponse.builder().effectiveLopDays(new BigDecimal("2")).build(), List.of(), List.of()));

        generate();

        org.mockito.ArgumentCaptor<PayslipLineItem> captor = org.mockito.ArgumentCaptor.forClass(PayslipLineItem.class);
        verify(payslipLineItemRepository, times(2)).save(captor.capture());
        PayslipLineItem basicItem = captor.getAllValues().stream().filter(i -> i.getComponentName().equals("Basic")).findFirst().orElseThrow();
        PayslipLineItem conveyanceItem = captor.getAllValues().stream().filter(i -> i.getComponentName().equals("Conveyance Allowance")).findFirst().orElseThrow();

        // Basic: 28,000 * 0.9286 (26/28 rounded to 4dp) = 26,000.80 -> whole rupees 26,001.00;
        // Conveyance untouched (prorateOnLop=false).
        assertEquals(0, new BigDecimal("26001.00").compareTo(basicItem.getAmount()));
        assertEquals(0, new BigDecimal("1600.00").compareTo(conveyanceItem.getAmount()));
    }

    @Test
    void generateDraft_adHocPayment_addedAtFaceValue_neverProrated() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("336000"), null);

        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));
        // 2 LOP days out of 28 — would reduce a prorated component, but must NOT reduce the ad-hoc one.
        when(payrollLopCalculationService.recomputeWithDetails(any(), any())).thenReturn(
                new PayrollLopCalculationService.RecomputeResult(
                        PayrollLopCalculationResponse.builder().effectiveLopDays(new BigDecimal("2")).build(), List.of(), List.of()));

        UUID adHocComponentId = UUID.randomUUID();
        AdHocPayment adHoc = AdHocPayment.builder().id(UUID.randomUUID())
                .employeeId(employeeId).componentId(adHocComponentId).componentName("Referral Bonus")
                .componentType(SalaryComponentType.AD_HOC_EARNING).amount(new BigDecimal("5000.00"))
                .reason("Referral").addedBy(actorId).build();
        when(adHocPaymentRepository.findByPayrollRunIdAndEmployeeId(any(), eq(employeeId))).thenReturn(List.of(adHoc));

        PayrollRunResponse resp = generate();

        org.mockito.ArgumentCaptor<PayslipLineItem> captor = org.mockito.ArgumentCaptor.forClass(PayslipLineItem.class);
        verify(payslipLineItemRepository, times(2)).save(captor.capture());
        PayslipLineItem bonusItem = captor.getAllValues().stream()
                .filter(i -> i.getComponentName().equals("Referral Bonus")).findFirst().orElseThrow();

        assertFalse(bonusItem.isProrated());
        assertEquals(0, new BigDecimal("5000.00").compareTo(bonusItem.getAmount()));
        // Basic: 28,000 * (26/28 rounded) = 26,000.80 -> 26,001 (prorated, whole rupees); + 5,000.00 ad-hoc.
        assertEquals(0, new BigDecimal("31001.00").compareTo(resp.getTotalGross()));
    }

    @Test
    void generateDraft_activeRecurringRule_createsAdHocPaymentForIncludedEmployee() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("336000"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        UUID ruleComponentId = UUID.randomUUID();
        RecurringAdHocPaymentRule rule = RecurringAdHocPaymentRule.builder().id(UUID.randomUUID())
                .componentId(ruleComponentId).componentName("Food Allowance").componentType(SalaryComponentType.AD_HOC_EARNING)
                .amount(new BigDecimal("1100.00")).reason("Monthly food allowance").active(true).createdBy(actorId).build();
        when(recurringAdHocPaymentRuleRepository.findActiveForPayGroup(payGroupId)).thenReturn(List.of(rule));
        when(adHocPaymentRepository.findEmployeeIdsByPayrollRunIdAndComponentName(any(), eq("Food Allowance"))).thenReturn(List.of());

        generate();

        org.mockito.ArgumentCaptor<List<AdHocPayment>> captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(adHocPaymentRepository).saveAll(captor.capture());
        List<AdHocPayment> created = captor.getValue();
        assertEquals(1, created.size());
        assertEquals(employeeId, created.get(0).getEmployeeId());
        assertEquals("Food Allowance", created.get(0).getComponentName());
        assertEquals(0, new BigDecimal("1100.00").compareTo(created.get(0).getAmount()));
    }

    @Test
    void generateDraft_recurringRule_skipsEmployeeAlreadyCoveredInThisRun() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("336000"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        RecurringAdHocPaymentRule rule = RecurringAdHocPaymentRule.builder().id(UUID.randomUUID())
                .componentId(UUID.randomUUID()).componentName("Food Allowance").componentType(SalaryComponentType.AD_HOC_EARNING)
                .amount(new BigDecimal("1100.00")).reason("Monthly food allowance").active(true).createdBy(actorId).build();
        when(recurringAdHocPaymentRuleRepository.findActiveForPayGroup(payGroupId)).thenReturn(List.of(rule));
        // Already has this exact component in this run — e.g. HR manually added it first.
        when(adHocPaymentRepository.findEmployeeIdsByPayrollRunIdAndComponentName(any(), eq("Food Allowance"))).thenReturn(List.of(employeeId));

        generate();

        verify(adHocPaymentRepository, never()).saveAll(any());
    }

    @Test
    void generateDraft_adHocDeduction_firstInstallment_appliedAndBalanceDecremented() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("600000"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        AdHocDeduction deduction = AdHocDeduction.builder().id(UUID.randomUUID()).employeeId(employeeId)
                .componentId(UUID.randomUUID()).componentName("Asset Damage Recovery (ADR)")
                .componentType(SalaryComponentType.AD_HOC_DEDUCTION)
                .totalAmount(new BigDecimal("6000.00")).installmentAmount(new BigDecimal("2000.00"))
                .remainingBalance(new BigDecimal("6000.00")).status(AdHocDeductionStatus.ACTIVE).build();
        when(adHocDeductionRepository.findByEmployeeIdAndStatus(employeeId, AdHocDeductionStatus.ACTIVE)).thenReturn(List.of(deduction));
        when(adHocDeductionInstallmentRepository.findByAdHocDeductionIdAndPayrollRunId(eq(deduction.getId()), any()))
                .thenReturn(Optional.empty());

        PayrollRunResponse resp = generate();

        org.mockito.ArgumentCaptor<PayslipLineItem> captor = org.mockito.ArgumentCaptor.forClass(PayslipLineItem.class);
        verify(payslipLineItemRepository, times(2)).save(captor.capture());
        PayslipLineItem deductionItem = captor.getAllValues().stream()
                .filter(i -> i.getComponentName().equals("Asset Damage Recovery (ADR)")).findFirst().orElseThrow();

        assertFalse(deductionItem.isProrated());
        assertEquals(0, new BigDecimal("2000.00").compareTo(deductionItem.getAmount()));
        assertEquals(0, new BigDecimal("4000.00").compareTo(deduction.getRemainingBalance()));
        assertEquals(AdHocDeductionStatus.ACTIVE, deduction.getStatus());
        assertEquals(0, new BigDecimal("50000.00").compareTo(resp.getTotalGross()));
        assertEquals(0, new BigDecimal("2000.00").compareTo(resp.getTotalDeductions()));
    }

    @Test
    void generateDraft_adHocDeduction_lastInstallment_capsAtRemainingBalance_andCompletes() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("600000"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        AdHocDeduction deduction = AdHocDeduction.builder().id(UUID.randomUUID()).employeeId(employeeId)
                .componentId(UUID.randomUUID()).componentName("Asset Damage Recovery (ADR)")
                .componentType(SalaryComponentType.AD_HOC_DEDUCTION)
                .totalAmount(new BigDecimal("6000.00")).installmentAmount(new BigDecimal("2000.00"))
                .remainingBalance(new BigDecimal("1500.00")).status(AdHocDeductionStatus.ACTIVE).build();
        when(adHocDeductionRepository.findByEmployeeIdAndStatus(employeeId, AdHocDeductionStatus.ACTIVE)).thenReturn(List.of(deduction));
        when(adHocDeductionInstallmentRepository.findByAdHocDeductionIdAndPayrollRunId(eq(deduction.getId()), any()))
                .thenReturn(Optional.empty());

        generate();

        assertEquals(0, BigDecimal.ZERO.compareTo(deduction.getRemainingBalance()));
        assertEquals(AdHocDeductionStatus.COMPLETED, deduction.getStatus());
    }

    @Test
    void generateDraft_adHocDeduction_regenerate_reusesExistingInstallment_doesNotDecrementBalanceAgain() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("600000"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        AdHocDeduction deduction = AdHocDeduction.builder().id(UUID.randomUUID()).employeeId(employeeId)
                .componentId(UUID.randomUUID()).componentName("Asset Damage Recovery (ADR)")
                .componentType(SalaryComponentType.AD_HOC_DEDUCTION)
                .totalAmount(new BigDecimal("6000.00")).installmentAmount(new BigDecimal("2000.00"))
                .remainingBalance(new BigDecimal("4000.00")).status(AdHocDeductionStatus.ACTIVE).build();
        when(adHocDeductionRepository.findByEmployeeIdAndStatus(employeeId, AdHocDeductionStatus.ACTIVE)).thenReturn(List.of(deduction));
        // An installment for this exact (deduction, run) pair already exists — simulating a regenerate.
        AdHocDeductionInstallment existing = AdHocDeductionInstallment.builder().id(UUID.randomUUID())
                .adHocDeduction(deduction).amount(new BigDecimal("2000.00")).build();
        when(adHocDeductionInstallmentRepository.findByAdHocDeductionIdAndPayrollRunId(eq(deduction.getId()), any()))
                .thenReturn(Optional.of(existing));

        generate();

        // Balance must stay untouched — no new installment was created, the existing one was reused.
        assertEquals(0, new BigDecimal("4000.00").compareTo(deduction.getRemainingBalance()));
        verify(adHocDeductionRepository, never()).save(any());
        verify(adHocDeductionInstallmentRepository, never()).save(any());
    }

    @Test
    void generateDraft_circularPercentOfComponentReference_throws() {
        SalaryComponent aCatalog = catalogComponent("A", SalaryComponentType.EARNING, true);
        SalaryComponent bCatalog = catalogComponent("B", SalaryComponentType.EARNING, true);
        SalaryStructureComponent a = structureComponent(aCatalog, SalaryCalculationType.PERCENT_OF_COMPONENT, new BigDecimal("10"), null);
        SalaryStructureComponent b = structureComponent(bCatalog, SalaryCalculationType.PERCENT_OF_COMPONENT, new BigDecimal("10"), a.getId());
        a.setReferenceStructureComponentId(b.getId()); // a references b, b references a — circular

        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(a, b));

        assertThrows(IllegalStateException.class, () -> generate());
    }

    @Test
    void generateDraft_heldEmployee_excludedEntirely_noPayslipNoDeductions() {
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(any(), eq(SalaryHoldType.PROCESSING))).thenReturn(Set.of(employeeId));

        PayrollRunResponse resp = generate();

        assertEquals(0, resp.getEmployeeCount());
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getTotalGross()));
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getTotalNet()));
        verify(payslipRepository, never()).save(any());
        verify(payslipLineItemRepository, never()).save(any());
    }

    @Test
    void generateDraft_perEmployee_generatesReviewItems() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.BALANCING_REMAINDER, null, null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        generate();

        verify(payrollRunReviewService).generateItemsForEmployee(any(), eq(employeeId), any(), any(), any(), any());
        verify(payrollRunReviewService).deleteUndecidedExcept(any(), eq(Set.of(employeeId)));
    }

    @Test
    void generateDraft_heldEmployee_deletesTheirStaleReviewItems() {
        // US-C22/US-C23: a PROCESSING-held employee never reaches buildPayslip (and therefore
        // never reaches generateItemsForEmployee's own delete-then-recreate), so generateDraft
        // must delete their review items from a prior regenerate itself — otherwise those stale
        // PENDING rows would block submit() forever for a step that no longer applies to them.
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(any(), eq(SalaryHoldType.PROCESSING))).thenReturn(Set.of(employeeId));

        generate();

        verify(payrollRunReviewService).deleteUndecidedExcept(any(), eq(Set.of()));
        verify(payrollRunReviewService, never()).generateItemsForEmployee(any(), any(), any(), any(), any(), any());
    }

    @Test
    void generateDraft_employeeJoinsAfterThisCycleEnds_excludedEntirely_doesNotRollBackTheWholeRun() {
        // A compensation row effective-dated at window.end() doesn't mean the employee was actually
        // employed through the window — e.g. comp set up ahead of a future joining date. Before this
        // guard, buildPayslip's own PayrollProrationService#recompute would throw for them and roll
        // back payslip generation for every OTHER employee in the same @Transactional run too.
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(employeeRepository.findAllById(any())).thenReturn(
                List.of(Employee.builder().userId(employeeId).joiningDate(cycleEnd.plusDays(1)).build()));

        PayrollRunResponse resp = generate();

        assertEquals(0, resp.getEmployeeCount());
        verify(payslipRepository, never()).save(any());
        verify(payrollProrationService, never()).recompute(any(), any());
    }

    @Test
    void generateDraft_employeeExitedBeforeThisCycleStarts_excludedEntirely() {
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(employeeRepository.findAllById(any())).thenReturn(
                List.of(Employee.builder().userId(employeeId).joiningDate(LocalDate.of(2000, 1, 1))
                        .lastWorkingDay(cycleStart.minusDays(1)).build()));

        PayrollRunResponse resp = generate();

        assertEquals(0, resp.getEmployeeCount());
        verify(payslipRepository, never()).save(any());
    }

    @Test
    void generateDraft_noEmployeesWithCompensation_rejected() {
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of());

        assertThrows(IllegalArgumentException.class, () -> generate());
    }

    private PayrollRun run(String status) {
        return PayrollRun.builder().id(UUID.randomUUID()).payGroupId(payGroupId).cycleStart(cycleStart).cycleEnd(cycleEnd)
                .status(status).totalGross(new BigDecimal("100000.00")).totalDeductions(BigDecimal.ZERO).totalNet(new BigDecimal("100000.00")).build();
    }

    // ── PRK-01: open → process → lock → unlock ──

    @Test
    void open_createsAnOpenRun_withoutCalculatingAnything() {
        when(payrollRunRepository.findByPayGroupIdAndCycleStartAndCycleEnd(payGroupId, cycleStart, cycleEnd)).thenReturn(Optional.empty());

        PayrollRunResponse resp = service.open(generateReq(), actorEmail);

        assertEquals(PayrollRunStatus.OPEN, resp.getStatus());
        assertEquals(0, resp.getEmployeeCount());
        assertEquals(cycleStart, resp.getCycleStart());
        verifyNoInteractions(payslipRepository, employeeCompensationRepository);
        verify(auditService).log(eq(actorId), eq("PAYROLL_RUN_OPENED"), any(), any(), any());
        verify(eventService).record(any(), eq(PayrollRunEvent.OPENED), eq(actorId), any());
    }

    @Test
    void open_monthAlreadyOpened_returnsTheExistingRun() {
        PayrollRun existing = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findByPayGroupIdAndCycleStartAndCycleEnd(payGroupId, cycleStart, cycleEnd)).thenReturn(Optional.of(existing));

        PayrollRunResponse resp = service.open(generateReq(), actorEmail);

        assertEquals(existing.getId(), resp.getId());
        assertEquals(PayrollRunStatus.PROCESSED, resp.getStatus());
        verify(payrollRunRepository, never()).save(any());
        verifyNoInteractions(eventService);
    }

    @Test
    void process_stampsWhoAndWhen_andLogsAuditAndActivity() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("600000"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        PayrollRunResponse resp = generate();

        assertEquals(PayrollRunStatus.PROCESSED, resp.getStatus());
        assertNotNull(resp.getProcessedAt());
        assertEquals(actorId, resp.getProcessedBy());
        verify(auditService).log(eq(actorId), eq("PAYROLL_RUN_PROCESSED"), any(), any(), any());
        verify(eventService).record(any(), eq(PayrollRunEvent.PROCESSED), eq(actorId), any());
    }

    @Test
    void process_canBeRunAgainWhileProcessed_andCountsTheAttempt() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("600000"), null);
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));

        PayrollRunResponse resp = service.process(processed.getId(), actorEmail);

        assertEquals(PayrollRunStatus.PROCESSED, resp.getStatus());
        assertEquals(1, processed.getRegenerateCount());
        verify(payslipLineItemRepository).deleteByPayrollRunId(processed.getId());
    }

    @Test
    void process_lockedRun_rejected() {
        PayrollRun locked = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(locked.getId())).thenReturn(Optional.of(locked));

        assertThrows(IllegalStateException.class, () -> service.process(locked.getId(), actorEmail));
        verify(payslipLineItemRepository, never()).deleteByPayrollRunId(any());
    }

    @Test
    void lock_reconciliationMatches_locksTheRun() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payslipLineItemRepository.sumAmountByComponentType(processed.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.EARNING, new BigDecimal("100000.00")}));

        PayrollRunResponse resp = service.lock(processed.getId(), actorEmail);

        assertEquals(PayrollRunStatus.LOCKED, resp.getStatus());
        assertNotNull(resp.getLockedAt());
        assertEquals(actorId, resp.getLockedBy());
        verify(auditService).log(eq(actorId), eq("PAYROLL_RUN_LOCKED"), any(), any(), any());
        verify(eventService).record(any(), eq(PayrollRunEvent.LOCKED), eq(actorId), any());
    }

    @Test
    void lock_openRun_rejected() {
        PayrollRun open = run(PayrollRunStatus.OPEN);
        when(payrollRunRepository.findById(open.getId())).thenReturn(Optional.of(open));

        assertThrows(IllegalStateException.class, () -> service.lock(open.getId(), actorEmail));
    }

    @Test
    void lock_alreadyLocked_rejected() {
        PayrollRun locked = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(locked.getId())).thenReturn(Optional.of(locked));

        assertThrows(IllegalStateException.class, () -> service.lock(locked.getId(), actorEmail));
    }

    @Test
    void lock_reconciliationMismatch_rejected() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payslipLineItemRepository.sumAmountByComponentType(processed.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.EARNING, new BigDecimal("99999.00")}));

        assertThrows(IllegalStateException.class, () -> service.lock(processed.getId(), actorEmail));
        assertEquals(PayrollRunStatus.PROCESSED, processed.getStatus());
    }

    @Test
    void lock_leaveAppliedStepIncomplete_rejected() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payrollRunReviewService.isStepComplete(processed.getId(), PayrollRunReviewStepType.LEAVE_APPLIED)).thenReturn(false);

        assertThrows(IllegalStateException.class, () -> service.lock(processed.getId(), actorEmail));
    }

    @Test
    void lock_noAttendanceStepIncomplete_rejected() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payrollRunReviewService.isStepComplete(processed.getId(), PayrollRunReviewStepType.NO_ATTENDANCE)).thenReturn(false);

        assertThrows(IllegalStateException.class, () -> service.lock(processed.getId(), actorEmail));
    }

    @Test
    void lock_leaveDebtStepIncomplete_rejected_andNothingIsSettled() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payrollRunReviewService.isStepComplete(processed.getId(), PayrollRunReviewStepType.LEAVE_DEBT)).thenReturn(false);

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.lock(processed.getId(), actorEmail));
        assertTrue(e.getMessage().contains("Leave Debts"), e.getMessage());
        verify(leaveDebtService, never()).applySettlements(any(), any());
    }

    @Test
    void lock_leaveDebtDecisionNewerThanProcessing_rejected() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        doThrow(new IllegalStateException("process the payroll again")).when(leaveDebtService).requireSettlementsCurrent(processed);

        assertThrows(IllegalStateException.class, () -> service.lock(processed.getId(), actorEmail));
        assertEquals(PayrollRunStatus.PROCESSED, processed.getStatus());
        verify(leaveDebtService, never()).applySettlements(any(), any());
    }

    @Test
    void lock_settlesTheDecidedLeaveDebts_andUnlockUndoesThem() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payslipLineItemRepository.sumAmountByComponentType(processed.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.EARNING, new BigDecimal("100000.00")}));

        service.lock(processed.getId(), actorEmail);
        verify(leaveDebtService).applySettlements(processed.getId(), actorId);
        verify(payrollRunReviewService).applyLeaveDeductions(processed.getId(), actorId);

        when(payrollRunRepository.findLaterLockedRuns(payGroupId, cycleStart)).thenReturn(List.of());
        service.unlock(processed.getId(), unlockReq("Wrong LOP"), actorEmail);
        verify(leaveDebtService).reverseSettlements(processed.getId(), actorId);
        verify(payrollRunReviewService).giveBackLeaveDeductions(processed.getId(), actorId);
    }

    @Test
    void lock_withActivePayoutHold_flagsThatEmployeesPaymentWithheld() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payslipLineItemRepository.sumAmountByComponentType(processed.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.EARNING, new BigDecimal("100000.00")}));
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(processed.getId(), SalaryHoldType.PAYOUT))
                .thenReturn(Set.of(employeeId));
        Payslip heldPayslip = Payslip.builder().id(UUID.randomUUID()).payrollRun(processed).employeeId(employeeId).build();
        Payslip otherPayslip = Payslip.builder().id(UUID.randomUUID()).payrollRun(processed).employeeId(UUID.randomUUID()).build();
        when(payslipRepository.findByPayrollRunId(processed.getId())).thenReturn(List.of(heldPayslip, otherPayslip));

        service.lock(processed.getId(), actorEmail);

        assertTrue(heldPayslip.isPaymentWithheld());
        assertFalse(otherPayslip.isPaymentWithheld());
        verify(payslipRepository).save(heldPayslip);
        verify(payslipRepository, never()).save(otherPayslip);
    }

    private UnlockRunRequest unlockReq(String reason) {
        UnlockRunRequest req = new UnlockRunRequest();
        req.setReason(reason);
        return req;
    }

    @Test
    void unlock_fromLocked_returnsToProcessed_withReasonInHistory() {
        PayrollRun locked = run(PayrollRunStatus.LOCKED);
        locked.setLockedAt(LocalDateTime.now());
        when(payrollRunRepository.findById(locked.getId())).thenReturn(Optional.of(locked));
        when(payrollRunRepository.findLaterLockedRuns(payGroupId, cycleStart)).thenReturn(List.of());

        PayrollRunResponse resp = service.unlock(locked.getId(), unlockReq("Reconciliation error found"), actorEmail);

        assertEquals(PayrollRunStatus.PROCESSED, resp.getStatus());
        assertNull(resp.getLockedAt());
        verify(eventService).record(any(), eq(PayrollRunEvent.UNLOCKED), eq(actorId), eq("Reconciliation error found"));
        verify(auditService).log(eq(actorId), eq("PAYROLL_RUN_UNLOCKED"), any(), any(), any());
        // Payslips and installments are left alone — Process Payroll rebuilds them if the inputs change.
        verifyNoInteractions(adHocDeductionInstallmentRepository);
    }

    @Test
    void unlock_notLocked_rejected() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));

        assertThrows(IllegalStateException.class, () -> service.unlock(processed.getId(), unlockReq("test"), actorEmail));
    }

    @Test
    void unlock_laterMonthAlreadyLocked_rejected() {
        PayrollRun locked = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(locked.getId())).thenReturn(Optional.of(locked));
        when(payrollRunRepository.findLaterLockedRuns(payGroupId, cycleStart)).thenReturn(List.of(run(PayrollRunStatus.LOCKED)));

        assertThrows(IllegalStateException.class, () -> service.unlock(locked.getId(), unlockReq("test"), actorEmail));
        assertEquals(PayrollRunStatus.LOCKED, locked.getStatus());
    }

    @Test
    void getSummary_costEquation_isDepositPlusDeductionsPlusContributions_withLastMonthsFigures() {
        PayrollRun current = run(PayrollRunStatus.PROCESSED);
        current.setTotalNet(new BigDecimal("80000.00")); current.setTotalDeductions(new BigDecimal("20000.00")); current.setEmployeeCount(1);
        PayrollRun previous = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(payGroupId)
                .cycleStart(cycleStart.minusMonths(1)).cycleEnd(cycleEnd.minusMonths(1)).status(PayrollRunStatus.LOCKED)
                .totalGross(new BigDecimal("90000.00")).totalDeductions(new BigDecimal("10000.00")).totalNet(new BigDecimal("80000.00")).build();
        when(payrollRunRepository.findById(current.getId())).thenReturn(Optional.of(current));
        when(payrollRunRepository.findPreviousFinalizedRun(payGroupId, cycleStart)).thenReturn(Optional.of(previous));
        when(payslipLineItemRepository.sumAmountByComponentType(current.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.CONTRIBUTION, new BigDecimal("5000.00")}));
        when(payslipLineItemRepository.sumAmountByComponentType(previous.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.CONTRIBUTION, new BigDecimal("4000.00")}));
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("1200000"))));

        PayrollRunSummaryResponse summary = service.getSummary(current.getId());

        assertEquals(1, summary.getTotalEmployees());
        assertEquals(28, summary.getCalendarDays());
        assertEquals(0, new BigDecimal("105000.00").compareTo(summary.getTotalPayrollCost()));
        assertEquals(0, new BigDecimal("94000.00").compareTo(summary.getPreviousTotalPayrollCost()));
    }

    private RollbackEmployeePayslipRequest rollbackEmployeeReq(String reason) {
        RollbackEmployeePayslipRequest req = new RollbackEmployeePayslipRequest();
        req.setReason(reason);
        return req;
    }

    @Test
    void rollbackEmployeePayslip_lockedRun_rejected() {
        PayrollRun locked = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(locked.getId())).thenReturn(Optional.of(locked));

        assertThrows(IllegalStateException.class,
                () -> service.rollbackEmployeePayslip(locked.getId(), employeeId, rollbackEmployeeReq("test"), actorEmail));
    }

    @Test
    void rollbackEmployeePayslip_noPayslipForEmployee_rejected() {
        PayrollRun approved = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(approved.getId())).thenReturn(Optional.of(approved));
        when(payslipRepository.findByPayrollRunIdAndEmployeeId(approved.getId(), employeeId)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class,
                () -> service.rollbackEmployeePayslip(approved.getId(), employeeId, rollbackEmployeeReq("test"), actorEmail));
    }

    @Test
    void rollbackEmployeePayslip_noCurrentCompensation_rejected() {
        PayrollRun approved = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(approved.getId())).thenReturn(Optional.of(approved));
        Payslip existing = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId).build();
        when(payslipRepository.findByPayrollRunIdAndEmployeeId(approved.getId(), employeeId)).thenReturn(Optional.of(existing));
        when(employeeCompensationRepository.findByEmployeeIdAndEffectiveAt(employeeId, cycleEnd)).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class,
                () -> service.rollbackEmployeePayslip(approved.getId(), employeeId, rollbackEmployeeReq("test"), actorEmail));
    }

    @Test
    void rollbackEmployeePayslip_success_rebuildsInPlaceRefreshesRunTotalsAndKeepsTheReason() {
        SalaryComponent basicCatalog = catalogComponent("Basic", SalaryComponentType.EARNING, true);
        SalaryStructureComponent basic = structureComponent(basicCatalog, SalaryCalculationType.FIXED, new BigDecimal("600000"), null);

        PayrollRun approvedRun = run(PayrollRunStatus.PROCESSED);
        Payslip existing = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId).payrollRun(approvedRun).netPay(new BigDecimal("48000.00")).build();
        Payslip recomputed = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId).payrollRun(approvedRun)
                .grossPay(new BigDecimal("50000.00")).totalDeductions(BigDecimal.ZERO).netPay(new BigDecimal("50000.00")).build();

        when(payrollRunRepository.findById(approvedRun.getId())).thenReturn(Optional.of(approvedRun));
        when(payslipRepository.findByPayrollRunIdAndEmployeeId(approvedRun.getId(), employeeId))
                .thenReturn(Optional.of(existing))
                .thenReturn(Optional.of(recomputed));
        EmployeeCompensation comp = compensation(new BigDecimal("1200000"));
        when(employeeCompensationRepository.findByEmployeeIdAndEffectiveAt(employeeId, cycleEnd)).thenReturn(Optional.of(comp));
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(comp));
        when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));
        when(payslipLineItemRepository.sumAmountByComponentType(approvedRun.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.EARNING, new BigDecimal("50000.00")}));

        PayslipResponse resp = service.rollbackEmployeePayslip(approvedRun.getId(), employeeId, rollbackEmployeeReq("Fixed a data entry error"), actorEmail);

        verify(payslipLineItemRepository).deleteByPayrollRunIdAndEmployeeId(approvedRun.getId(), employeeId);
        verify(payslipRepository, never()).deleteByIds(any());
        verify(payslipRepository, atLeastOnce()).save(existing);
        // The arrears this payslip had taken are owed again before it is calculated, so they are taken again.
        verify(arrearsService).releaseRun(approvedRun.getId(), employeeId);
        // The run's own status is untouched — still PROCESSED.
        assertEquals(PayrollRunStatus.PROCESSED, approvedRun.getStatus());
        assertEquals(0, new BigDecimal("50000.00").compareTo(approvedRun.getTotalGross()));
        assertEquals(0, BigDecimal.ZERO.compareTo(approvedRun.getTotalDeductions()));
        assertEquals(0, new BigDecimal("50000.00").compareTo(approvedRun.getTotalNet()));
        assertEquals(employeeId, resp.getEmployeeId());
        verify(auditService).log(eq(actorId), eq("PAYROLL_PAYSLIP_RECOMPUTED"), any(), any(), any());
        verify(auditSnapshot).toJson(argThat(v -> v != null && "Fixed a data entry error".equals(v.get("reason"))));
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(eventService).record(eq(approvedRun.getId()), eq(PayrollRunEvent.PAYSLIP_RECALCULATED), eq(actorId), detail.capture());
        assertTrue(detail.getValue().endsWith(": Fixed a data entry error"), detail.getValue());
    }

    @Test
    void get_unknownRun_throwsNoSuchElement() {
        UUID missing = UUID.randomUUID();
        when(payrollRunRepository.findById(missing)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> service.get(missing));
    }

    private DistributePayslipsRequest distributeReq(Set<String> channels) {
        DistributePayslipsRequest req = new DistributePayslipsRequest();
        req.setChannels(channels);
        return req;
    }

    @Test
    void distributePayslips_draftRun_rejected() {
        PayrollRun draft = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(draft.getId())).thenReturn(Optional.of(draft));

        assertThrows(IllegalStateException.class, () -> service.distributePayslips(draft.getId(), distributeReq(Set.of("PORTAL")), actorEmail));
    }

    @Test
    void distributePayslips_portalOnly_releasesEveryEmployeeInRun_sendsNoEmail() {
        PayrollRun approved = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(approved.getId())).thenReturn(Optional.of(approved));
        UUID otherEmployeeId = UUID.randomUUID();
        Payslip p1 = Payslip.builder().id(UUID.randomUUID()).payrollRun(approved).employeeId(employeeId).build();
        Payslip p2 = Payslip.builder().id(UUID.randomUUID()).payrollRun(approved).employeeId(otherEmployeeId).build();
        when(payslipRepository.findByPayrollRunId(approved.getId())).thenReturn(List.of(p1, p2));

        DistributePayslipsResponse resp = service.distributePayslips(approved.getId(), distributeReq(Set.of("PORTAL")), actorEmail);

        assertEquals(2, resp.getReleasedCount());
        assertEquals(0, resp.getEmailedCount());
        verify(payslipRepository).releaseByPayrollRunIdAndEmployeeIdIn(approved.getId(), List.of(employeeId, otherEmployeeId));
        verifyNoInteractions(payslipService);
    }

    @Test
    void distributePayslips_emailOnly_doesNotRelease_emailsEveryEmployee() {
        PayrollRun approved = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(approved.getId())).thenReturn(Optional.of(approved));
        Payslip p1 = Payslip.builder().id(UUID.randomUUID()).payrollRun(approved).employeeId(employeeId).build();
        when(payslipRepository.findByPayrollRunId(approved.getId())).thenReturn(List.of(p1));
        when(payslipService.sendPayslipEmail(eq(actorEmail), eq(employeeId), any())).thenReturn(true);

        DistributePayslipsResponse resp = service.distributePayslips(approved.getId(), distributeReq(Set.of("EMAIL")), actorEmail);

        assertEquals(0, resp.getReleasedCount());
        assertEquals(1, resp.getEmailedCount());
        assertEquals(0, resp.getEmailFailedCount());
        verify(payslipRepository, never()).releaseByPayrollRunIdAndEmployeeIdIn(any(), any());
    }

    @Test
    void distributePayslips_emailFailsForOneEmployee_othersStillCounted() {
        PayrollRun approved = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(approved.getId())).thenReturn(Optional.of(approved));
        UUID otherEmployeeId = UUID.randomUUID();
        Payslip p1 = Payslip.builder().id(UUID.randomUUID()).payrollRun(approved).employeeId(employeeId).build();
        Payslip p2 = Payslip.builder().id(UUID.randomUUID()).payrollRun(approved).employeeId(otherEmployeeId).build();
        when(payslipRepository.findByPayrollRunId(approved.getId())).thenReturn(List.of(p1, p2));
        when(payslipService.sendPayslipEmail(eq(actorEmail), eq(employeeId), any())).thenReturn(true);
        when(payslipService.sendPayslipEmail(eq(actorEmail), eq(otherEmployeeId), any()))
                .thenThrow(new IllegalStateException("This employee has no email address on file"));

        DistributePayslipsResponse resp = service.distributePayslips(approved.getId(), distributeReq(Set.of("EMAIL")), actorEmail);

        assertEquals(1, resp.getEmailedCount());
        assertEquals(1, resp.getEmailFailedCount());
    }

    @Test
    void distributePayslips_bothChannels_releasesAndEmails() {
        PayrollRun approved = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(approved.getId())).thenReturn(Optional.of(approved));
        Payslip p1 = Payslip.builder().id(UUID.randomUUID()).payrollRun(approved).employeeId(employeeId).build();
        when(payslipRepository.findByPayrollRunId(approved.getId())).thenReturn(List.of(p1));
        when(payslipService.sendPayslipEmail(eq(actorEmail), eq(employeeId), any())).thenReturn(true);

        DistributePayslipsResponse resp = service.distributePayslips(approved.getId(), distributeReq(Set.of("PORTAL", "EMAIL")), actorEmail);

        assertEquals(1, resp.getReleasedCount());
        assertEquals(1, resp.getEmailedCount());
        verify(payslipRepository).releaseByPayrollRunIdAndEmployeeIdIn(approved.getId(), List.of(employeeId));
    }

    @Test
    void bulkPayslipPdf_archivesEveryPayslipOfTheRun() {
        PayrollRun approved = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(approved.getId())).thenReturn(Optional.of(approved));
        UUID otherEmployeeId = UUID.randomUUID();
        Payslip p1 = Payslip.builder().id(UUID.randomUUID()).payrollRun(approved).employeeId(employeeId).build();
        Payslip p2 = Payslip.builder().id(UUID.randomUUID()).payrollRun(approved).employeeId(otherEmployeeId).build();
        when(payslipRepository.findByPayrollRunId(approved.getId())).thenReturn(List.of(p1, p2));
        when(payslipService.archive(List.of(employeeId, otherEmployeeId), "2026-06", actorEmail))
                .thenReturn(new PayslipService.Archive(new byte[]{1, 2, 3}, 2));

        PayslipService.PayslipFile zip = service.bulkPayslipPdf(approved.getId(), actorEmail);

        assertEquals("application/zip", zip.contentType());
        assertEquals("payslips-2026-06.zip", zip.fileName());
        assertEquals(3, zip.data().length);
    }

    @Test
    void payRegisterExcel_sortsColumnsByCatalogDisplayOrder_andCapturesEachEmployeesAmounts() {
        PayrollRun approved = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(approved.getId())).thenReturn(Optional.of(approved));
        Payslip p1 = Payslip.builder().id(UUID.randomUUID()).payrollRun(approved).employeeId(employeeId)
                .grossPay(new BigDecimal("42000.00")).totalDeductions(new BigDecimal("3600.00")).netPay(new BigDecimal("38400.00")).build();
        when(payslipRepository.findByPayrollRunId(approved.getId())).thenReturn(List.of(p1));

        UUID basicId = UUID.randomUUID();
        UUID hraId = UUID.randomUUID();
        UUID pfId = UUID.randomUUID();
        when(payslipLineItemRepository.findRowsByPayrollRunId(approved.getId())).thenReturn(List.<Object[]>of(
                new Object[]{employeeId, hraId, "HRA", SalaryComponentType.EARNING, new BigDecimal("12000.00")},
                new Object[]{employeeId, basicId, "Basic", SalaryComponentType.EARNING, new BigDecimal("30000.00")},
                new Object[]{employeeId, pfId, "PF", SalaryComponentType.DEDUCTION, new BigDecimal("3600.00")}));
        when(salaryComponentRepository.findAllById(any())).thenReturn(List.of(
                SalaryComponent.builder().id(basicId).displayOrder(0).build(),
                SalaryComponent.builder().id(hraId).displayOrder(1).build(),
                SalaryComponent.builder().id(pfId).displayOrder(0).build()));
        Employee emp = Employee.builder().userId(employeeId).fullName("Asha Rao").employeeCode("EMP001").build();
        when(employeeRepository.findAllById(List.of(employeeId))).thenReturn(List.of(emp));

        ArgumentCaptor<PayRegisterExcelService.Model> captor = ArgumentCaptor.forClass(PayRegisterExcelService.Model.class);
        when(payRegisterExcelService.render(captor.capture())).thenReturn(new byte[]{9, 9});

        PayslipService.PayslipFile file = service.payRegisterExcel(approved.getId());

        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", file.contentType());
        PayRegisterExcelService.Model model = captor.getValue();
        assertEquals(List.of("Basic", "HRA"), model.earningColumns());
        assertEquals(List.of("PF"), model.deductionColumns());
        assertEquals(1, model.draftNumber());
        assertEquals(List.of(), model.contributionColumns());
        assertEquals(new BigDecimal("30000.00"), model.amountsByEmployee().get(employeeId).get("Basic"));
        assertEquals("Asha Rao", model.employees().get(employeeId).getFullName());
    }

    @Test
    void getPreApprovalSummary_noPreviousRun_returnsNullPreviousAndEmptyVariances() {
        PayrollRun current = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(current.getId())).thenReturn(Optional.of(current));
        when(payrollRunRepository.findPreviousFinalizedRun(payGroupId, cycleStart)).thenReturn(Optional.empty());
        when(payslipLineItemRepository.sumAmountByComponentType(current.getId())).thenReturn(List.of());
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(current.getId(), SalaryHoldType.PROCESSING)).thenReturn(Set.of());
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(eq(current.getId()), any())).thenReturn(List.of());

        PreApprovalSummaryResponse resp = service.getPreApprovalSummary(current.getId());

        assertNull(resp.getPrevious());
        assertEquals(List.of(), resp.getVariances());
        assertEquals(0, resp.getOnHoldCount());
        assertEquals(0, resp.getNeedsAttentionCount());
    }

    @Test
    void getPreApprovalSummary_withPreviousRun_flagsLopAndStatutoryDrivers() {
        PayrollRun current = run(PayrollRunStatus.PROCESSED);
        PayrollRun previousRun = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(payGroupId)
                .cycleStart(cycleStart.minusMonths(1)).cycleEnd(cycleEnd.minusMonths(1)).status(PayrollRunStatus.LOCKED)
                .totalGross(new BigDecimal("100000.00")).totalDeductions(BigDecimal.ZERO).totalNet(new BigDecimal("100000.00")).build();
        when(payrollRunRepository.findById(current.getId())).thenReturn(Optional.of(current));
        when(payrollRunRepository.findPreviousFinalizedRun(payGroupId, cycleStart)).thenReturn(Optional.of(previousRun));
        when(payslipLineItemRepository.sumAmountByComponentType(any())).thenReturn(List.of());
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(current.getId(), SalaryHoldType.PROCESSING)).thenReturn(Set.of());
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(eq(current.getId()), any())).thenReturn(List.of());

        Payslip currentPayslip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId)
                .ctc(new BigDecimal("500000")).lopDays(BigDecimal.ONE).netPay(new BigDecimal("41000.00")).build();
        Payslip previousPayslip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId)
                .ctc(new BigDecimal("500000")).lopDays(BigDecimal.ZERO).netPay(new BigDecimal("42000.00")).build();
        when(payslipRepository.findByPayrollRunId(current.getId())).thenReturn(List.of(currentPayslip));
        when(payslipRepository.findByPayrollRunId(previousRun.getId())).thenReturn(List.of(previousPayslip));
        when(adHocPaymentRepository.findByPayrollRunId(current.getId())).thenReturn(List.of());
        when(adHocDeductionInstallmentRepository.findByPayrollRunId(current.getId())).thenReturn(List.of());
        when(arrearsRepository.findByAppliedToRunId(current.getId())).thenReturn(List.of());
        when(payslipLineItemRepository.findByPayslipId(currentPayslip.getId())).thenReturn(List.of(
                PayslipLineItem.builder().componentName("PF").amount(new BigDecimal("2500.00")).build()));
        when(payslipLineItemRepository.findByPayslipId(previousPayslip.getId())).thenReturn(List.of(
                PayslipLineItem.builder().componentName("PF").amount(new BigDecimal("2400.00")).build()));
        Employee emp = Employee.builder().userId(employeeId).fullName("Asha Rao").build();
        when(employeeRepository.findAllById(List.of(employeeId))).thenReturn(List.of(emp));

        PreApprovalSummaryResponse resp = service.getPreApprovalSummary(current.getId());

        assertEquals(1, resp.getVariances().size());
        EmployeeVarianceResponse variance = resp.getVariances().get(0);
        assertEquals("Asha Rao", variance.getEmployeeName());
        assertEquals(new BigDecimal("-1000.00"), variance.getDelta());
        assertTrue(variance.getDrivers().contains("LOP change"));
        assertTrue(variance.getDrivers().contains("Statutory deduction change"));
        assertFalse(variance.getDrivers().contains("Salary revision"));
    }

    @Test
    void getPreApprovalSummary_withPreviousRun_unchangedNetPay_producesNoVariance() {
        PayrollRun current = run(PayrollRunStatus.PROCESSED);
        PayrollRun previousRun = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(payGroupId)
                .cycleStart(cycleStart.minusMonths(1)).cycleEnd(cycleEnd.minusMonths(1)).status(PayrollRunStatus.LOCKED)
                .totalGross(new BigDecimal("100000.00")).totalDeductions(BigDecimal.ZERO).totalNet(new BigDecimal("100000.00")).build();
        when(payrollRunRepository.findById(current.getId())).thenReturn(Optional.of(current));
        when(payrollRunRepository.findPreviousFinalizedRun(payGroupId, cycleStart)).thenReturn(Optional.of(previousRun));
        when(payslipLineItemRepository.sumAmountByComponentType(any())).thenReturn(List.of());
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(current.getId(), SalaryHoldType.PROCESSING)).thenReturn(Set.of());
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(eq(current.getId()), any())).thenReturn(List.of());

        Payslip currentPayslip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId)
                .ctc(new BigDecimal("500000")).lopDays(BigDecimal.ZERO).netPay(new BigDecimal("41000.00")).build();
        Payslip previousPayslip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId)
                .ctc(new BigDecimal("500000")).lopDays(BigDecimal.ZERO).netPay(new BigDecimal("41000.00")).build();
        when(payslipRepository.findByPayrollRunId(current.getId())).thenReturn(List.of(currentPayslip));
        when(payslipRepository.findByPayrollRunId(previousRun.getId())).thenReturn(List.of(previousPayslip));
        when(adHocPaymentRepository.findByPayrollRunId(current.getId())).thenReturn(List.of());
        when(adHocDeductionInstallmentRepository.findByPayrollRunId(current.getId())).thenReturn(List.of());
        when(arrearsRepository.findByAppliedToRunId(current.getId())).thenReturn(List.of());

        PreApprovalSummaryResponse resp = service.getPreApprovalSummary(current.getId());

        assertEquals(List.of(), resp.getVariances());
    }

    @Test
    void getPreApprovalSummary_employeeMissingBankDetails_countsTowardNeedsAttention() {
        PayrollRun current = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(current.getId())).thenReturn(Optional.of(current));
        when(payrollRunRepository.findPreviousFinalizedRun(payGroupId, cycleStart)).thenReturn(Optional.empty());
        when(payslipLineItemRepository.sumAmountByComponentType(current.getId())).thenReturn(List.of());
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(current.getId(), SalaryHoldType.PROCESSING)).thenReturn(Set.of());
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(eq(current.getId()), any())).thenReturn(List.of());

        Payslip payslip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId).build();
        when(payslipRepository.findByPayrollRunId(current.getId())).thenReturn(List.of(payslip));
        Employee noBankDetails = Employee.builder().userId(employeeId).fullName("Asha Rao").build();
        when(employeeRepository.findAllById(List.of(employeeId))).thenReturn(List.of(noBankDetails));

        PreApprovalSummaryResponse resp = service.getPreApprovalSummary(current.getId());

        assertEquals(1, resp.getNeedsAttentionCount());
    }

    // lock() refuses while a leave debt is undecided, so the summary has to name it as well.
    @Test
    void getPreApprovalSummary_pendingLeaveDebt_needsAttention() {
        PayrollRun current = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(current.getId())).thenReturn(Optional.of(current));
        when(payrollRunRepository.findPreviousFinalizedRun(payGroupId, cycleStart)).thenReturn(Optional.empty());
        when(payslipLineItemRepository.sumAmountByComponentType(current.getId())).thenReturn(List.of());
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(current.getId(), SalaryHoldType.PROCESSING)).thenReturn(Set.of());
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(eq(current.getId()), any())).thenReturn(List.of());
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(current.getId(), PayrollRunReviewStepType.LEAVE_DEBT))
                .thenReturn(List.of(PayrollRunReviewItem.builder().employeeId(employeeId).decision("PENDING").build()));
        when(payslipRepository.findByPayrollRunId(current.getId())).thenReturn(List.of());

        PreApprovalSummaryResponse resp = service.getPreApprovalSummary(current.getId());

        assertEquals(List.of("Pending Leave Debts review"), resp.getNeedsAttentionDetails().get(0).getReasons());
    }

    @Test
    void getPreApprovalSummary_employeeMissingPan_countsTowardNeedsAttention() {
        PayrollRun current = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(current.getId())).thenReturn(Optional.of(current));
        when(payrollRunRepository.findPreviousFinalizedRun(payGroupId, cycleStart)).thenReturn(Optional.empty());
        when(payslipLineItemRepository.sumAmountByComponentType(current.getId())).thenReturn(List.of());
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(current.getId(), SalaryHoldType.PROCESSING)).thenReturn(Set.of());
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(eq(current.getId()), any())).thenReturn(List.of());

        Payslip payslip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId).build();
        when(payslipRepository.findByPayrollRunId(current.getId())).thenReturn(List.of(payslip));
        Employee missingPan = Employee.builder().userId(employeeId).fullName("Asha Rao")
                .bankAccountNumber("123").bankIfsc("IFSC0001").build();
        when(employeeRepository.findAllById(List.of(employeeId))).thenReturn(List.of(missingPan));

        PreApprovalSummaryResponse resp = service.getPreApprovalSummary(current.getId());

        assertEquals(1, resp.getNeedsAttentionCount());
    }

    @Test
    void getPreApprovalSummary_needsAttentionDetails_namesEachEmployeeAndTheirSpecificReasons() {
        PayrollRun current = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(current.getId())).thenReturn(Optional.of(current));
        when(payrollRunRepository.findPreviousFinalizedRun(payGroupId, cycleStart)).thenReturn(Optional.empty());
        when(payslipLineItemRepository.sumAmountByComponentType(current.getId())).thenReturn(List.of());
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(current.getId(), SalaryHoldType.PROCESSING)).thenReturn(Set.of());
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndStepType(eq(current.getId()), any())).thenReturn(List.of());

        Payslip payslip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId).build();
        when(payslipRepository.findByPayrollRunId(current.getId())).thenReturn(List.of(payslip));
        Employee missingEverything = Employee.builder().userId(employeeId).fullName("Asha Rao").build();
        when(employeeRepository.findAllById(List.of(employeeId))).thenReturn(List.of(missingEverything));

        PreApprovalSummaryResponse resp = service.getPreApprovalSummary(current.getId());

        assertEquals(1, resp.getNeedsAttentionDetails().size());
        NeedsAttentionItemResponse item = resp.getNeedsAttentionDetails().get(0);
        assertEquals("Asha Rao", item.getEmployeeName());
        assertEquals(List.of("Missing bank account number", "Missing IFSC code", "Missing PAN"), item.getReasons());
    }

    @Test
    void bankTransferExcel_listsEveryoneItLeavesOutWithTheReason() {
        PayrollRun approved = run(PayrollRunStatus.LOCKED);
        when(payrollRunRepository.findById(approved.getId())).thenReturn(Optional.of(approved));

        UUID payoutHeldId = UUID.randomUUID();
        UUID noBankDetailsId = UUID.randomUUID();
        UUID eligibleId = UUID.randomUUID();
        Payslip p1 = Payslip.builder().id(UUID.randomUUID()).employeeId(payoutHeldId).netPay(new BigDecimal("40000.00")).build();
        Payslip p2 = Payslip.builder().id(UUID.randomUUID()).employeeId(noBankDetailsId).netPay(new BigDecimal("35000.00")).build();
        Payslip p3 = Payslip.builder().id(UUID.randomUUID()).employeeId(eligibleId).netPay(new BigDecimal("50000.00")).build();
        when(payslipRepository.findByPayrollRunId(approved.getId())).thenReturn(List.of(p1, p2, p3));
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(approved.getId(), SalaryHoldType.PAYOUT)).thenReturn(Set.of(payoutHeldId));

        Employee heldEmployee = Employee.builder().userId(payoutHeldId).fullName("Held Employee")
                .bankAccountNumber("111").bankIfsc("IFSC0001").build();
        Employee noBankEmployee = Employee.builder().userId(noBankDetailsId).fullName("No Bank Employee").build();
        Employee eligibleEmployee = Employee.builder().userId(eligibleId).fullName("Eligible Employee")
                .bankAccountNumber("222").bankIfsc("IFSC0002").build();
        when(employeeRepository.findAllById(List.of(payoutHeldId, noBankDetailsId, eligibleId)))
                .thenReturn(List.of(heldEmployee, noBankEmployee, eligibleEmployee));

        ArgumentCaptor<BankTransferExcelService.Model> captor = ArgumentCaptor.forClass(BankTransferExcelService.Model.class);
        when(bankTransferExcelService.render(captor.capture())).thenReturn(new byte[]{1, 2});

        PayslipService.PayslipFile file = service.bankTransferExcel(approved.getId());

        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", file.contentType());
        BankTransferExcelService.Model model = captor.getValue();
        assertEquals(1, model.rows().size());
        assertEquals("Eligible Employee", model.rows().get(0).accountHolderName());
        assertEquals("222", model.rows().get(0).accountNumber());
        assertEquals(new BigDecimal("50000.00"), model.rows().get(0).netPay());
        assertEquals(List.of("Held Employee: Payout hold", "No Bank Employee: No bank account number or IFSC code"),
                model.leftOut().stream().map(r -> r.employeeName() + ": " + r.reason()).toList());
        assertEquals(new BigDecimal("35000.00"), model.leftOut().get(1).netPay());
        assertEquals(model.leftOut(), service.bankTransferLeftOut(approved.getId()));
    }

    // ── processing again (items 1, 2, 10) ──

    private Payslip payslipOf(PayrollRun run, UUID employee) {
        return Payslip.builder().id(UUID.randomUUID()).payrollRun(run).employeeId(employee).cycleDays(28).employedDays(28)
                .lopDays(BigDecimal.ZERO).netPay(new BigDecimal("48000.00")).build();
    }

    /** One 50,000 a month salary, paid from Basic only. */
    private void monthlyFiftyThousand() {
        SalaryStructureComponent basic = structureComponent(catalogComponent("Basic", SalaryComponentType.EARNING, true),
                SalaryCalculationType.FIXED, new BigDecimal("600000"), null);
        lenient().when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(compensation(new BigDecimal("600000"))));
        lenient().when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));
    }

    @Test
    void process_again_givesTheArrearsBackBeforeTakingThemAgain() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        monthlyFiftyThousand();
        Arrears owed = Arrears.builder().id(UUID.randomUUID()).employeeId(employeeId).amount(new BigDecimal("4000.00")).build();
        when(arrearsService.findPendingFor(employeeId, cycleStart)).thenReturn(List.of(owed));
        when(salaryComponentRepository.findByNameIgnoreCase("Arrears")).thenReturn(Optional.of(
                SalaryComponent.builder().id(UUID.randomUUID()).name("Arrears").type(SalaryComponentType.AD_HOC_EARNING).active(true).build()));

        for (int i = 0; i < 3; i++) {
            assertEquals(0, new BigDecimal("54000.00").compareTo(service.process(processed.getId(), actorEmail).getTotalNet()));
        }

        org.mockito.InOrder order = inOrder(arrearsService);
        order.verify(arrearsService).releaseRun(processed.getId());
        order.verify(arrearsService).findPendingFor(employeeId, cycleStart);
        order.verify(arrearsService).markApplied(owed, processed.getId());
        order.verify(arrearsService).releaseRun(processed.getId());
    }

    @Test
    void process_arrearsTakenByAnotherRunMeanwhile_areNotPaidHereToo() {
        monthlyFiftyThousand();
        Arrears taken = Arrears.builder().id(UUID.randomUUID()).employeeId(employeeId).amount(new BigDecimal("4000.00")).build();
        when(arrearsService.findPendingFor(employeeId, cycleStart)).thenReturn(List.of(taken));
        when(salaryComponentRepository.findByNameIgnoreCase("Arrears")).thenReturn(Optional.of(
                SalaryComponent.builder().id(UUID.randomUUID()).name("Arrears").type(SalaryComponentType.AD_HOC_EARNING).active(true).build()));
        when(arrearsService.markApplied(eq(taken), any())).thenReturn(false);

        assertEquals(0, new BigDecimal("50000.00").compareTo(generate().getTotalNet()));
    }

    @Test
    void process_againAfterUnlock_keepsReleasedPaidAndPaymentMode_andRemembersWhatWasPaid() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        monthlyFiftyThousand();
        Payslip slip = payslipOf(processed, employeeId);
        slip.setReleased(true);
        slip.setPaidAt(LocalDateTime.of(2026, 6, 30, 12, 0));
        slip.setPaymentMode("CHEQUE");
        slip.setEmailSentAt(LocalDateTime.of(2026, 6, 30, 12, 0));
        UUID id = slip.getId();
        when(payslipRepository.findByPayrollRunId(processed.getId())).thenReturn(List.of(slip));

        service.process(processed.getId(), actorEmail);

        verify(payslipRepository, never()).deleteByIds(any());
        assertEquals(id, slip.getId());
        assertTrue(slip.isReleased());
        assertNotNull(slip.getPaidAt());
        assertEquals("CHEQUE", slip.getPaymentMode());
        assertEquals(0, new BigDecimal("50000.00").compareTo(slip.getNetPay()));
        assertEquals(0, new BigDecimal("48000.00").compareTo(slip.getPaidAmount()));
        assertNull(slip.getEmailSentAt()); // the emailed copy showed 48,000
    }

    @Test
    void process_wouldDropSomeoneAlreadyPaid_refused() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        monthlyFiftyThousand();
        Payslip slip = payslipOf(processed, employeeId);
        slip.setPaidAt(LocalDateTime.now());
        when(payslipRepository.findByPayrollRunId(processed.getId())).thenReturn(List.of(slip));
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(processed.getId(), SalaryHoldType.PROCESSING)).thenReturn(Set.of(employeeId));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.process(processed.getId(), actorEmail));
        assertTrue(e.getMessage().startsWith("Already marked as paid"), e.getMessage());
        verify(payslipRepository, never()).deleteByIds(any());
    }

    @Test
    void lock_lossOfPayDecidedAfterProcessing_refusedUntilProcessedAgain() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        lenient().when(payslipLineItemRepository.sumAmountByComponentType(processed.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.EARNING, new BigDecimal("100000.00")}));
        when(payrollRunReviewService.employeesToProcessAgain(eq(processed), any())).thenReturn(Set.of(employeeId)).thenReturn(Set.of());

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.lock(processed.getId(), actorEmail));
        assertTrue(e.getMessage().contains("process the payroll again"), e.getMessage());
        assertEquals(PayrollRunStatus.PROCESSED, processed.getStatus());

        assertEquals(PayrollRunStatus.LOCKED, service.lock(processed.getId(), actorEmail).getStatus());
    }

    @Test
    void lock_checksTheArrearsOnThePayslips_withoutLinesHrAddedByHand() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payslipLineItemRepository.sumAmountByComponentType(processed.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.EARNING, new BigDecimal("100000.00")}));
        when(payslipLineItemRepository.findRowsByPayrollRunId(processed.getId())).thenReturn(List.<Object[]>of(
                new Object[]{employeeId, UUID.randomUUID(), "Arrears", SalaryComponentType.AD_HOC_EARNING, new BigDecimal("4000.00")},
                new Object[]{employeeId, UUID.randomUUID(), "Arrears", SalaryComponentType.AD_HOC_EARNING, new BigDecimal("700.00")},
                new Object[]{employeeId, UUID.randomUUID(), "Arrears Recovery", SalaryComponentType.AD_HOC_DEDUCTION, new BigDecimal("1500.00")}));
        when(adHocPaymentRepository.findByPayrollRunId(processed.getId())).thenReturn(List.of(
                AdHocPayment.builder().employeeId(employeeId).componentName("Arrears").amount(new BigDecimal("700.00")).build()));

        service.lock(processed.getId(), actorEmail);

        verify(arrearsService).requireRunCurrent(eq(processed.getId()), argThat(m -> new BigDecimal("2500.00").compareTo(m.get(employeeId)) == 0));
    }

    @Test
    void lock_marksTheReversalsItPaysProcessed_andUnlockReopensThem() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payslipLineItemRepository.sumAmountByComponentType(processed.getId()))
                .thenReturn(List.<Object[]>of(new Object[]{SalaryComponentType.EARNING, new BigDecimal("100000.00")}));
        UUID requestId = UUID.randomUUID();
        when(arrearsRepository.findByAppliedToRunId(processed.getId())).thenReturn(List.of(
                Arrears.builder().sourceId(requestId).build(), Arrears.builder().build()));

        service.lock(processed.getId(), actorEmail);
        verify(lopReversalService).markPaidByRun(Set.of(requestId), actorId);

        service.unlock(processed.getId(), unlockReq("Wrong LOP"), actorEmail);
        verify(arrearsService).requireCorrectionsUnpaid(processed);
        verify(lopReversalService).reopenPaidByRun(Set.of(requestId));
    }

    // ── only the run's own pay group (item 3) ──

    @Test
    void process_paysOnlyTheRunsOwnPayGroup() {
        monthlyFiftyThousand();
        UUID otherEmployee = UUID.randomUUID();
        EmployeeCompensation mine = compensation(new BigDecimal("600000"));
        EmployeeCompensation theirs = compensation(new BigDecimal("600000"));
        theirs.setEmployeeId(otherEmployee);
        theirs.setPayGroupId(UUID.randomUUID());
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(mine, theirs));
        lenient().when(employeeRepository.findAllById(any())).thenReturn(List.of(
                Employee.builder().userId(employeeId).joiningDate(LocalDate.of(2000, 1, 1)).build(),
                Employee.builder().userId(otherEmployee).joiningDate(LocalDate.of(2000, 1, 1)).build()));

        PayrollRunResponse resp = generate();

        assertEquals(1, resp.getEmployeeCount());
        assertEquals(0, new BigDecimal("50000.00").compareTo(resp.getTotalNet()));
        verify(payslipRepository, never()).save(argThat(p -> otherEmployee.equals(p.getEmployeeId())));
    }

    @Test
    void process_nobodyInThePayGroup_saysWhichGroupAndWhatToDo() {
        EmployeeCompensation theirs = compensation(new BigDecimal("600000"));
        theirs.setPayGroupId(UUID.randomUUID());
        when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(theirs));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> generate());
        assertTrue(e.getMessage().contains("Employee Compensation"), e.getMessage());
    }

    // ── a salary change inside the cycle (item 11) ──

    /** 28,000 a month until 14 June and 56,000 from 15 June, on a 28 day cycle: 1,000 and 2,000 a day. */
    private List<EmployeeCompensation> raiseOnTheFifteenth() {
        SalaryStructureComponent basic = structureComponent(catalogComponent("Basic", SalaryComponentType.EARNING, true),
                SalaryCalculationType.PERCENT_OF_GROSS, new BigDecimal("100"), null);
        lenient().when(salaryStructureComponentRepository.findByStructureId(structureId)).thenReturn(List.of(basic));
        EmployeeCompensation before = compensation(new BigDecimal("336000"));
        before.setEffectiveTo(LocalDate.of(2026, 6, 15));
        EmployeeCompensation after = compensation(new BigDecimal("672000"));
        after.setEffectiveFrom(LocalDate.of(2026, 6, 15));
        lenient().when(employeeCompensationRepository.findAllEffectiveAt(cycleEnd)).thenReturn(List.of(after));
        lenient().when(employeeCompensationRepository.findAllEffectiveBetween(cycleStart, cycleEnd)).thenReturn(List.of(before, after));
        lenient().when(employeeCompensationRepository.findByEmployeeIdOrderByEffectiveFromDesc(employeeId)).thenReturn(List.of(after, before));
        lenient().when(employeeCompensationRepository.findByEmployeeIdAndEffectiveAt(employeeId, cycleEnd)).thenReturn(Optional.of(after));
        return List.of(after, before);
    }

    private void lossOfPay(String total, Map<LocalDate, BigDecimal> byDate) {
        when(payrollLopCalculationService.recomputeWithDetails(any(), any())).thenReturn(new PayrollLopCalculationService.RecomputeResult(
                PayrollLopCalculationResponse.builder().effectiveLopDays(new BigDecimal(total)).build(), List.of(), List.of(), byDate, Map.of()));
    }

    @Test
    void process_raiseInsideTheCycle_paysEachSalaryForItsOwnDays() {
        raiseOnTheFifteenth();

        // 14 days x 1,000 + 14 days x 2,000
        assertEquals(0, new BigDecimal("42000.00").compareTo(generate().getTotalGross()));
        verify(statutoryDeductionService).computeDeductions(any(), argThat(b -> new BigDecimal("42000").compareTo(b) == 0),
                argThat(g -> new BigDecimal("42000").compareTo(g) == 0), eq(cycleStart), eq(cycleEnd)); // PF and ESI see the split pay
    }

    @Test
    void process_raiseInsideTheCycle_deductsLossOfPayAtTheSalaryOfThatDay() {
        raiseOnTheFifteenth();
        lossOfPay("1", Map.of(LocalDate.of(2026, 6, 10), BigDecimal.ONE));
        assertEquals(0, new BigDecimal("41000.00").compareTo(generate().getTotalGross()));

        lossOfPay("1", Map.of(LocalDate.of(2026, 6, 20), BigDecimal.ONE));
        assertEquals(0, new BigDecimal("40000.00").compareTo(generate().getTotalGross()));
    }

    @Test
    void previewNetPay_ofALockedCycle_isWhatThatCycleShouldHavePaid() {
        List<EmployeeCompensation> withRaise = raiseOnTheFifteenth();
        Payslip locked = payslipOf(run(PayrollRunStatus.LOCKED), employeeId);

        assertEquals(0, new BigDecimal("28000.00").compareTo(service.previewNetPay(List.of(withRaise.get(1)), locked)));
        assertEquals(0, new BigDecimal("42000.00").compareTo(service.previewNetPay(withRaise, locked)));
        verify(payslipRepository, never()).save(any());
    }

    // ── a hold released after the lock (item 5) ──

    @Test
    void heldNetPay_isTheSalaryLessLossOfPayPlusTheMonthsAdHocPayments() {
        monthlyFiftyThousand();
        PayrollRun locked = run(PayrollRunStatus.LOCKED);
        when(employeeCompensationRepository.findByEmployeeIdAndEffectiveAt(employeeId, cycleEnd)).thenReturn(Optional.of(compensation(new BigDecimal("600000"))));
        lossOfPay("7", Map.of());
        when(adHocPaymentRepository.findByPayrollRunIdAndEmployeeId(locked.getId(), employeeId)).thenReturn(List.of(
                AdHocPayment.builder().employeeId(employeeId).amount(new BigDecimal("2500.00")).build()));

        // 50,000 x 21 / 28 + 2,500
        assertEquals(0, new BigDecimal("40000.00").compareTo(service.heldNetPay(locked, employeeId, actorEmail)));
        verify(payslipRepository, never()).save(any());
    }

    // ── balancing component below zero (item 13) ──

    @Test
    void preApprovalSummary_pointsOutANegativeLine() {
        PayrollRun processed = run(PayrollRunStatus.PROCESSED);
        when(payrollRunRepository.findById(processed.getId())).thenReturn(Optional.of(processed));
        when(payslipRepository.findByPayrollRunId(processed.getId())).thenReturn(List.of(payslipOf(processed, employeeId)));
        when(payslipLineItemRepository.findRowsByPayrollRunId(processed.getId())).thenReturn(List.<Object[]>of(
                new Object[]{employeeId, UUID.randomUUID(), "Special Allowance", SalaryComponentType.EARNING, new BigDecimal("-5000.00")}));

        PreApprovalSummaryResponse resp = service.getPreApprovalSummary(processed.getId());

        assertEquals(List.of("Special Allowance is negative: the salary is too low for its structure"), resp.getNeedsAttentionDetails().get(0).getReasons());
    }
}
