package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.PayrollOutcomeDtos.*;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

/** PRK-07: release / hold back, payments and the outcome cards. */
@ExtendWith(MockitoExtension.class)
class PayrollOutcomeServiceTest {

    @Mock private PayrollRunRepository runRepository;
    @Mock private PayslipRepository payslipRepository;
    @Mock private PayslipLineItemRepository lineItemRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private SalaryHoldRepository salaryHoldRepository;
    @Mock private PayslipService payslipService;
    @Mock private PayslipBulkDownloadRepository bulkDownloadRepository;
    @Mock private ExitFnfRepository fnfRepository;
    @Mock private ExitCaseRepository exitCaseRepository;
    @Mock private ExitDocumentService exitDocumentService;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private TaxSettingsService taxSettings;
    @InjectMocks private PayrollOutcomeService service;

    private final UUID runId = UUID.randomUUID();
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
    private PayrollRun run;
    private Payslip pa, pb, pc;

    private Payslip slip(UUID emp, String net) {
        return Payslip.builder().id(UUID.randomUUID()).employeeId(emp).netPay(new BigDecimal(net)).build();
    }

    private Employee emp(UUID id, String code, String account, String ifsc) {
        return Employee.builder().userId(id).employeeCode(code).fullName(code).employmentType("FULL_TIME").bankAccountNumber(account).bankIfsc(ifsc).build();
    }

    @BeforeEach
    void setUp() {
        run = PayrollRun.builder().id(runId).status(PayrollRunStatus.LOCKED).cycleStart(LocalDate.of(2026, 12, 1)).cycleEnd(LocalDate.of(2026, 12, 31)).build();
        pa = slip(a, "50000"); pb = slip(b, "40000"); pc = slip(c, "30000");
        lenient().when(taxSettings.professionalTaxEnabled()).thenReturn(true);
        lenient().when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        lenient().when(payslipRepository.findByPayrollRunId(runId)).thenReturn(List.of(pa, pb, pc));
        lenient().when(employeeRepository.findAllById(anyCollection())).thenReturn(List.of(
                emp(a, "E1", "111122223333", "IFSC1"), emp(b, "E2", null, null), emp(c, "E3", "999988887777", "IFSC1")));
        lenient().when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(runId, SalaryHoldType.PAYOUT)).thenReturn(Set.of());
        lenient().when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(UUID.randomUUID()).email("hr@test.com").build()));
    }

    @Test
    void everythingNeedsALockedRun() {
        run.setStatus(PayrollRunStatus.PROCESSED);
        assertThrows(IllegalStateException.class, () -> service.outcome(runId));
        assertThrows(IllegalStateException.class, () -> service.release(runId, List.of(a), "hr@test.com"));
        assertThrows(IllegalStateException.class, () -> service.payments(runId));
    }

    @Test
    void release_stampsWhenAndBy_andHoldBackHidesAgain() {
        service.release(runId, List.of(a), "hr@test.com");
        assertTrue(pa.isReleased());
        assertNotNull(pa.getReleasedAt());
        assertNotNull(pa.getReleasedBy());
        assertFalse(pb.isReleased());

        ActionResult r = service.holdBack(runId, List.of(a, b), "hr@test.com");
        assertFalse(pa.isReleased());
        assertNull(pa.getReleasedAt());
        assertEquals(1, r.done());   // b was never released
        assertEquals(1, r.skipped());
    }

    @Test
    void payments_leaveOutPayoutHolds_andDeriveModeFromBankDetails() {
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(runId, SalaryHoldType.PAYOUT)).thenReturn(Set.of(c));

        Payments p = service.payments(runId);

        assertEquals(1, p.onHold());
        assertEquals(2, p.rows().size());
        assertEquals(PayrollOutcomeService.BANK_TRANSFER, p.rows().stream().filter(r -> r.employeeId().equals(a)).findFirst().orElseThrow().mode());
        assertEquals(PayrollOutcomeService.CASH, p.rows().stream().filter(r -> r.employeeId().equals(b)).findFirst().orElseThrow().mode());
        assertEquals("3333", p.rows().stream().filter(r -> r.employeeId().equals(a)).findFirst().orElseThrow().accountLast4());
    }

    @Test
    void markPaid_skipsHeldEmployeesAndAlreadyPaid() {
        when(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(runId, SalaryHoldType.PAYOUT)).thenReturn(Set.of(c));
        pb.setPaidAt(java.time.LocalDateTime.now());

        ActionResult r = service.markPaid(runId, List.of(a, b, c), "hr@test.com");

        assertEquals(1, r.done());
        assertNotNull(pa.getPaidAt());
        assertNull(pc.getPaidAt());
        assertEquals(new BigDecimal("50000"), pa.getPaidAmount()); // kept, so a later recalculation shows the difference
    }

    @Test
    void email_withoutPan_isCountedSeparately_andTheOthersStillGoOut() {
        when(payslipService.sendPayslipEmail("hr@test.com", a, "2026-12")).thenReturn(true);
        when(payslipService.sendPayslipEmail("hr@test.com", b, "2026-12")).thenThrow(new PayslipPasswordMissingException("No PAN"));

        ActionResult r = service.sendPayslipEmails(runId, List.of(a, b), "hr@test.com");

        assertEquals(1, r.done());
        assertEquals(1, r.skipped());
        assertTrue(r.message().contains("1 not sent because the employee has no PAN"), r.message());
        assertNull(pb.getEmailSentAt());
    }

    @Test
    void setPaymentMode_rejectsUnknownModes_andDoesNotChangePaidOnes() {
        assertThrows(IllegalArgumentException.class, () -> service.setPaymentMode(runId, List.of(a), "BITCOIN", "hr@test.com"));
        pa.setPaidAt(java.time.LocalDateTime.now());
        service.setPaymentMode(runId, List.of(a, b), "CHEQUE", "hr@test.com");
        assertNull(pa.getPaymentMode());
        assertEquals("CHEQUE", pb.getPaymentMode());
    }

    @Test
    void outcome_hidesTheProfessionalTaxCard_whenPtIsSwitchedOff() {
        when(taxSettings.professionalTaxEnabled()).thenReturn(false);
        when(lineItemRepository.findRowsByPayrollRunId(runId)).thenReturn(List.<Object[]>of(
                new Object[]{c, UUID.randomUUID(), "Professional Tax", "DEDUCTION", new BigDecimal("200")}));
        assertNull(service.outcome(runId).professionalTax());
    }

    @Test
    void outcome_addsUpTheStatutoryLines_andHidesEsiAndLwfWithoutAmounts() {
        pa.setReleased(true);
        List<Object[]> rows = List.of(
                new Object[]{a, UUID.randomUUID(), "TDS", "DEDUCTION", new BigDecimal("4000")},
                new Object[]{b, UUID.randomUUID(), "TDS", "DEDUCTION", new BigDecimal("1000")},
                new Object[]{a, UUID.randomUUID(), "PF", "DEDUCTION", new BigDecimal("1800")},
                new Object[]{a, UUID.randomUUID(), "Employer PF", "CONTRIBUTION", new BigDecimal("1800")},
                new Object[]{c, UUID.randomUUID(), "Professional Tax", "DEDUCTION", new BigDecimal("200")});
        when(lineItemRepository.findRowsByPayrollRunId(runId)).thenReturn(rows);

        Outcome o = service.outcome(runId);

        assertEquals(3, o.payslips().employees());
        assertEquals(1, o.payslips().released());
        assertEquals(2, o.payslips().onHold());
        assertEquals(2, o.tds().employees());
        assertEquals(0, new BigDecimal("5000").compareTo(o.tds().incomeTax()));
        assertEquals(0, BigDecimal.ZERO.compareTo(o.tds().surcharge()));
        assertEquals(0, BigDecimal.ZERO.compareTo(o.tds().cess()));
        assertEquals(0, new BigDecimal("1800").compareTo(o.pf().employerShare()));
        assertEquals(1, o.professionalTax().employees());
        assertNull(o.esi());
        assertNull(o.lwf());
        assertEquals(3, o.payables().toBePaid());
        assertEquals(2, o.payables().bankTransfer());
        assertEquals(1, o.payables().cash());
    }

    @Test
    void employeeFilter_matchesWorkerTypeAndSearch() {
        Employee e = emp(a, "E1", null, null);
        assertTrue(PayrollOutcomeService.matches(e, new EmployeeFilter("FULL_TIME", null, null, null, null, "e1")));
        assertFalse(PayrollOutcomeService.matches(e, new EmployeeFilter("CONTRACT", null, null, null, null, null)));
        assertFalse(PayrollOutcomeService.matches(e, new EmployeeFilter(null, null, null, null, null, "zzz")));
    }
}
