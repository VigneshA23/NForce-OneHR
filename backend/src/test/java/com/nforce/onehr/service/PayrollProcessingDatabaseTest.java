package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Payroll months run end to end against a real (in-memory) database: every call commits like a separate request would,
 * so the bulk updates behind arrears, review decisions and payslips are exercised for real.
 *
 * <p>Asha is paid 50,000 a month (Basic 25,000 and the rest as Special Allowance) and attends every day.
 * June 2026 has 30 days.
 */
// NON_KEYWORDS: salary_structure_components and the leave tables have columns named "value" and "year", which H2 otherwise refuses.
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:payroll;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;NON_KEYWORDS=VALUE,YEAR,MONTH,DAY;INIT=RUNSCRIPT FROM 'classpath:h2-init.sql'")
@ActiveProfiles("test")
class PayrollProcessingDatabaseTest {

    @Autowired private PayrollRunService payrollRunService;
    @Autowired private PayrollOutcomeService outcomeService;
    @Autowired private SalaryHoldService salaryHoldService;
    @Autowired private EmployeeCompensationService compensationService;
    @Autowired private UserRepository userRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private PayGroupRepository payGroupRepository;
    @Autowired private SalaryComponentRepository componentRepository;
    @Autowired private SalaryStructureRepository structureRepository;
    @Autowired private SalaryStructureComponentRepository structureComponentRepository;
    @Autowired private EmployeeCompensationRepository compensationRepository;
    @Autowired private AttendanceRepository attendanceRepository;
    @Autowired private ArrearsRepository arrearsRepository;
    @Autowired private PayslipRepository payslipRepository;
    @Autowired private TransactionTemplate tx;

    private static final LocalDate MAY = LocalDate.of(2026, 5, 1);
    private static final LocalDate JUNE = LocalDate.of(2026, 6, 1);
    private static final LocalDate JULY = LocalDate.of(2026, 7, 1);

    private String hr;
    private UUID hrId;
    private UUID asha;
    private PayGroup payGroup;
    private SalaryStructure structure;
    private String tag;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        hr = "hr-" + tag + "@test.com";
        payGroup = payGroupRepository.save(PayGroup.builder().name("Staff " + tag).cycleStartDay(1).cycleEndDay(31).processingDay(1).build());
        hrId = userRepository.save(User.builder().email(hr).passwordHash("x").build()).getId();
        structure = structureRepository.save(SalaryStructure.builder().name("Structure " + tag).build());
        structureComponentRepository.save(SalaryStructureComponent.builder().structure(structure).component(component("Basic", SalaryComponentType.EARNING))
                .calcType(SalaryCalculationType.PERCENT_OF_GROSS).value(new BigDecimal("50")).build());
        structureComponentRepository.save(SalaryStructureComponent.builder().structure(structure).component(component("Special Allowance", SalaryComponentType.EARNING))
                .calcType(SalaryCalculationType.BALANCING_REMAINDER).build());
        component("Arrears", SalaryComponentType.AD_HOC_EARNING);
        component("Arrears Recovery", SalaryComponentType.AD_HOC_DEDUCTION);
        asha = employee("Asha " + tag);
        compensationRepository.save(EmployeeCompensation.builder().employeeId(asha).payGroupId(payGroup.getId()).structure(structure)
                .ctc(new BigDecimal("600000")).effectiveFrom(LocalDate.of(2025, 1, 1)).build());
    }

    private SalaryComponent component(String name, String type) {
        return componentRepository.findByNameIgnoreCase(name)
                .orElseGet(() -> componentRepository.save(SalaryComponent.builder().name(name).type(type).build()));
    }

    private UUID employee(String name) {
        UUID id = tx.execute(s -> {
            User user = userRepository.save(User.builder().email(name.replace(' ', '.') + "@test.com").passwordHash("x").build());
            return employeeRepository.save(Employee.builder().user(user).employeeCode("E" + UUID.randomUUID().toString().substring(0, 8))
                    .fullName(name).joiningDate(LocalDate.of(2020, 1, 1)).build()).getUserId();
        });
        for (LocalDate d = MAY; d.isBefore(LocalDate.of(2026, 8, 1)); d = d.plusDays(1)) {
            attendanceRepository.save(Attendance.builder().employeeUserId(id).workDate(d).checkInAt(d.atTime(9, 30)).build());
        }
        return id;
    }

    private UUID open(LocalDate month) {
        GenerateDraftRequest req = new GenerateDraftRequest();
        req.setPayGroupId(payGroup.getId());
        req.setReferenceDate(month);
        return payrollRunService.open(req, hr).getId();
    }

    private PayslipResponse process(UUID runId) {
        payrollRunService.process(runId, hr);
        return payrollRunService.getPayslip(runId, asha);
    }

    private void unlock(UUID runId) {
        UnlockRunRequest req = new UnlockRunRequest();
        req.setReason("Correction");
        payrollRunService.unlock(runId, req, hr);
    }

    private Arrears owedFromMay() {
        return arrearsRepository.save(Arrears.builder().employeeId(asha).payGroupId(payGroup.getId()).amount(new BigDecimal("4000.00")).reason("Test")
                .sourceType(ArrearsSourceType.SALARY_REVISION).sourceCycleStart(MAY).sourceCycleEnd(LocalDate.of(2026, 5, 31)).createdBy(hrId).build());
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    private AssignCompensationRequest salary(String ctc, LocalDate from) {
        AssignCompensationRequest req = new AssignCompensationRequest();
        req.setEmployeeId(asha);
        req.setPayGroupId(payGroup.getId());
        req.setStructureId(structure.getId());
        req.setCtc(new BigDecimal(ctc));
        req.setEffectiveFrom(from);
        return req;
    }

    @Test
    void arrears_surviveEveryReprocessRecalculateAndUnlock_andArePaidOnce() {
        Arrears owed = owedFromMay();
        UUID june = open(JUNE);

        for (int i = 0; i < 3; i++) assertMoney("54000", process(june).getNetPay());
        RollbackEmployeePayslipRequest recalculate = new RollbackEmployeePayslipRequest();
        recalculate.setReason("Checked by hand");
        assertMoney("54000", payrollRunService.rollbackEmployeePayslip(june, asha, recalculate, hr).getNetPay());
        assertTrue(payrollRunService.listActivity(june).stream().anyMatch(e -> PayrollRunEvent.PAYSLIP_RECALCULATED.equals(e.getEventType())
                && e.getNote().endsWith(": Checked by hand")));

        UUID july = open(JULY);
        assertMoney("50000", process(july).getNetPay()); // June has them

        payrollRunService.lock(june, hr);
        unlock(june);
        assertMoney("54000", process(june).getNetPay());
        payrollRunService.lock(june, hr);
        assertMoney("50000", process(july).getNetPay());
        payrollRunService.lock(july, hr);

        Arrears after = arrearsRepository.findById(owed.getId()).orElseThrow();
        assertEquals(ArrearsStatus.APPLIED, after.getStatus());
        assertEquals(june, after.getAppliedToRunId());
    }

    @Test
    void releasedAndPaid_surviveUnlockAndReprocess_andTheChangedAmountIsPointedOut() {
        UUID june = open(JUNE);
        PayslipResponse first = process(june);
        payrollRunService.lock(june, hr);
        outcomeService.release(june, List.of(asha), hr);
        outcomeService.markPaid(june, List.of(asha), hr);

        unlock(june);
        // A raise from 16 June: 15 days at 50,000 and 15 days at 80,000 a month
        compensationService.assign(salary("960000", LocalDate.of(2026, 6, 16)), hr);
        PayslipResponse second = process(june);

        assertMoney("65000", second.getNetPay());
        assertEquals(first.getId(), second.getId());
        assertTrue(second.isReleased());
        Payslip slip = payslipRepository.findById(second.getId()).orElseThrow();
        assertNotNull(slip.getPaidAt());
        assertMoney("50000", slip.getPaidAmount());
        assertTrue(payrollRunService.getPreApprovalSummary(june).getNeedsAttentionDetails().stream()
                .flatMap(a -> a.getReasons().stream()).anyMatch(r -> r.startsWith("Already paid 50000.00, but the payslip is now 65000.00")));
    }

    @Test
    void raiseDatedInsideALockedMonth_owesOnlyTheDaysFromIt_andUnlockingThatMonthDoesNotPayItTwice() {
        UUID june = open(JUNE);
        process(june);
        payrollRunService.lock(june, hr);

        compensationService.assign(salary("960000", LocalDate.of(2026, 6, 16)), hr);

        // (80,000 - 50,000) x 15 / 30
        Arrears owed = arrearsRepository.findByEmployeeIdAndStatus(asha, ArrearsStatus.PENDING).get(0);
        assertMoney("15000", owed.getAmount());

        UUID july = open(JULY);
        assertMoney("95000", process(july).getNetPay());

        // June is corrected after all: its payslip pays the 15,000 itself, so July may not be locked with it.
        unlock(june);
        assertMoney("65000", process(june).getNetPay());
        assertThrows(IllegalStateException.class, () -> payrollRunService.lock(july, hr));
        assertMoney("80000", process(july).getNetPay());
        payrollRunService.lock(july, hr);
    }

    @Test
    void anotherPayGroupsEmployee_andOneWithoutASalary_areNotPaid_butNamed() {
        PayGroup interns = payGroupRepository.save(PayGroup.builder().name("Interns " + tag).cycleStartDay(1).cycleEndDay(31).processingDay(1).build());
        UUID ravi = employee("Ravi " + tag);
        compensationRepository.save(EmployeeCompensation.builder().employeeId(ravi).payGroupId(interns.getId()).structure(structure)
                .ctc(new BigDecimal("240000")).effectiveFrom(LocalDate.of(2025, 1, 1)).build());
        UUID meena = employee("Meena " + tag);

        UUID june = open(JUNE);
        process(june);

        assertEquals(List.of(asha), payrollRunService.listPayslips(june).stream().map(PayslipResponse::getEmployeeId).toList());
        PayrollRunSummaryResponse summary = payrollRunService.getSummary(june);
        assertEquals(1, summary.getTotalEmployees());
        assertTrue(summary.getNotCovered().stream().anyMatch(n -> n.employeeId().equals(meena)));
        assertTrue(summary.getNotCovered().stream().noneMatch(n -> n.employeeId().equals(ravi) || n.employeeId().equals(asha)));
        PayrollRunEligibilityService.OtherPayGroup other = summary.getOtherPayGroups().stream()
                .filter(g -> g.payGroupId().equals(interns.getId())).findFirst().orElseThrow();
        assertEquals(1, other.employees());
        assertNull(other.runStatus());
    }

    @Test
    void holdReleasedAfterTheLock_isPaidInTheNextPayroll() {
        UUID june = open(JUNE);
        CreateSalaryHoldRequest hold = new CreateSalaryHoldRequest();
        hold.setEmployeeId(asha);
        hold.setReason("Under review");
        hold.setType(SalaryHoldType.PROCESSING);
        UUID holdId = salaryHoldService.create(june, hold, hr).getId();
        payrollRunService.process(june, hr);
        assertTrue(payrollRunService.listPayslips(june).isEmpty());
        payrollRunService.lock(june, hr);

        salaryHoldService.release(june, holdId, hr);

        assertMoney("100000", process(open(JULY)).getNetPay());
    }
}
