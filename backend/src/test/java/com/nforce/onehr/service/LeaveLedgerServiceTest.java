package com.nforce.onehr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.dto.LeaveLedgerDtos.AdjustmentRequest;
import com.nforce.onehr.dto.LeaveLedgerDtos.LedgerView;
import com.nforce.onehr.dto.LeaveLedgerDtos.Mismatch;
import com.nforce.onehr.dto.LeaveLedgerDtos.UploadRow;
import com.nforce.onehr.dto.LeaveLedgerDtos.UploadValidation;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveCarryForwardTransfer;
import com.nforce.onehr.entity.LeaveLedgerEntry;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveCarryForwardTransferRepository;
import com.nforce.onehr.repository.LeaveLedgerEntryRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LeaveLedgerServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

    @Mock private LeaveLedgerEntryRepository entryRepository;
    @Mock private LeaveBalanceRepository balanceRepository;
    @Mock private LeaveCarryForwardTransferRepository transferRepository;
    @Mock private LeaveTypeRepository typeRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private LeaveBalanceService balanceService;
    @Mock private LeaveYearEndService yearEndService;
    @Mock private AuditService auditService;

    private LeaveLedgerService service;
    private final List<LeaveLedgerEntry> saved = new ArrayList<>();
    private final UUID emp = UUID.randomUUID();
    private final User hr = User.builder().id(UUID.randomUUID()).email("hr@test.com").build();
    private final LeaveType paid = LeaveType.builder().id(UUID.randomUUID()).code("PAID").name("Paid Leave")
            .classification("PAID").entitlementBasis(LeaveType.BASIS_ANNUAL).active(true).build();
    private LeaveBalance balance;

    @BeforeEach
    void setUp() {
        LeaveLedger ledger = new LeaveLedger(entryRepository);
        when(entryRepository.save(any())).thenAnswer(i -> {
            LeaveLedgerEntry e = i.getArgument(0);
            saved.add(e);
            return e;
        });
        service = new LeaveLedgerService(entryRepository, balanceRepository, transferRepository, typeRepository, employeeRepository,
                userRepository, balanceService, yearEndService, ledger, auditService, new AuditSnapshotSerializer(new ObjectMapper()));
        balance = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).year(2026)
                .totalDays(new BigDecimal("15")).usedDays(new BigDecimal("5")).carriedForwardDays(new BigDecimal("4"))
                .carriedForwardUsedDays(new BigDecimal("1")).carriedForwardExpiredDays(BigDecimal.ZERO).build();
        when(balanceService.today()).thenReturn(TODAY);
        when(balanceService.ensureBalance(emp, paid, 2026)).thenReturn(balance);
        when(balanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(emp, paid.getId(), 2026)).thenReturn(Optional.of(balance));
        when(typeRepository.findById(paid.getId())).thenReturn(Optional.of(paid));
        when(typeRepository.findByActiveTrueOrderByNameAsc()).thenReturn(List.of(paid));
        when(typeRepository.findAll()).thenReturn(List.of(paid));
        when(employeeRepository.findById(emp)).thenReturn(Optional.of(Employee.builder().userId(emp).fullName("Asha").employeeCode("E1").build()));
        when(employeeRepository.findActiveCodeRows()).thenReturn(List.<Object[]>of(new Object[] {emp, "E1", "Asha"}));
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(hr));
        when(transferRepository.findByEmployeeUserIdAndLeaveTypeIdAndFromYear(any(), any(), any())).thenReturn(Optional.empty());
    }

    private AdjustmentRequest req(String days, String bucket, String reason) {
        return new AdjustmentRequest(emp, paid.getId(), 2026, new BigDecimal(days), bucket, reason);
    }

    @Test
    void aCreditRaisesTheBalanceAndIsRecordedAndAudited() {
        service.adjust(req("2", null, "Worked on a holiday"), "hr@test.com");

        assertEquals(0, new BigDecimal("17").compareTo(balance.getTotalDays()));
        assertEquals(1, saved.size());
        LeaveLedgerEntry e = saved.get(0);
        assertEquals(LeaveLedgerEntry.ADJUSTMENT, e.getEntryType());
        assertEquals(LeaveLedgerEntry.CURRENT, e.getBucket());
        assertEquals(0, new BigDecimal("2").compareTo(e.getDays()));
        assertEquals("Worked on a holiday", e.getNote());
        assertEquals(hr.getId(), e.getCreatedBy());
        verify(auditService).log(eq(hr.getId()), eq("LEAVE_BALANCE_ADJUSTED"), eq(balance.getId()), any(), contains("Worked on a holiday"));
        verify(yearEndService, never()).refreshTransfers(any(), any(), any(), any());
    }

    @Test
    void aDebitCantTakeMoreThanIsLeftInTheBucket() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.adjust(req("-11", null, "Correction"), "hr@test.com"));
        assertTrue(e.getMessage().contains("only 10 day(s) left"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> service.adjust(req("-4", "CARRIED_FORWARD", "Correction"), "hr@test.com"));

        service.adjust(req("-3", "CARRIED_FORWARD", "Correction"), "hr@test.com");
        assertEquals(0, BigDecimal.ONE.compareTo(balance.getCarriedForwardDays()));
        assertEquals(LeaveLedgerEntry.CARRIED, saved.get(0).getBucket());
    }

    @Test
    void anAdjustmentNeedsAReasonAndNonZeroHalfDays() {
        assertThrows(IllegalArgumentException.class, () -> service.adjust(req("1", null, " "), "hr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.adjust(req("0", null, "x"), "hr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.adjust(req("0.3", null, "x"), "hr@test.com"));
        assertTrue(saved.isEmpty());
    }

    @Test
    void adjustingAClosedYearRefreshesItsCarryForward() {
        LeaveBalance old = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).year(2025)
                .totalDays(BigDecimal.TEN).usedDays(BigDecimal.ZERO).carriedForwardDays(BigDecimal.ZERO)
                .carriedForwardUsedDays(BigDecimal.ZERO).carriedForwardExpiredDays(BigDecimal.ZERO).build();
        when(balanceService.ensureBalance(emp, paid, 2025)).thenReturn(old);

        service.adjust(new AdjustmentRequest(emp, paid.getId(), 2025, BigDecimal.ONE, null, "Late correction"), "hr@test.com");

        verify(yearEndService).refreshTransfers(emp, paid, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 1));
    }

    @Test
    void theLedgerViewRunsTheBalanceAndChecksItAgainstTheRow() {
        when(balanceRepository.findByEmployeeUserIdAndYear(emp, 2026)).thenReturn(List.of(balance));
        when(entryRepository.findByEmployeeUserIdAndYearOrderByEntryDateAscCreatedAtAsc(emp, 2026)).thenReturn(List.of(
                entry(LeaveLedgerEntry.OPENING, "15"), entry(LeaveLedgerEntry.CARRY_FORWARD, "4"),
                entry(LeaveLedgerEntry.AVAILED, "-5"), entry(LeaveLedgerEntry.AVAILED, "-1")));

        LedgerView v = service.ledgerFor(emp, 2026);

        assertEquals(1, v.types().size());
        var t = v.types().get(0);
        assertEquals(0, new BigDecimal("13").compareTo(t.ledgerTotal()));
        assertEquals(0, new BigDecimal("13").compareTo(t.balanceTotal()), "15 - 5 + (4 - 1)");
        assertTrue(t.reconciled());
        assertEquals(0, new BigDecimal("19").compareTo(t.entries().get(1).balanceAfter()));
    }

    @Test
    void reconciliationListsOnlyBalancesThatDontAddUp_andCountsWhatLeftAClosedYear() {
        LeaveBalance closed = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(UUID.randomUUID()).leaveType(paid).year(2026)
                .totalDays(BigDecimal.TEN).usedDays(BigDecimal.ZERO).carriedForwardDays(BigDecimal.ZERO)
                .carriedForwardUsedDays(BigDecimal.ZERO).carriedForwardExpiredDays(BigDecimal.ZERO).build();
        when(balanceRepository.findByYear(2026)).thenReturn(List.of(balance, closed));
        when(transferRepository.findByFromYear(2026)).thenReturn(List.of(LeaveCarryForwardTransfer.builder()
                .employeeUserId(closed.getEmployeeUserId()).leaveType(paid).fromYear(2026)
                .carriedDays(new BigDecimal("6")).encashedDays(new BigDecimal("2")).lapsedDays(new BigDecimal("2")).build()));
        when(entryRepository.totalsForYear(2026)).thenReturn(List.of(
                new Object[] {emp, paid.getId(), 2026, new BigDecimal("12")},
                new Object[] {closed.getEmployeeUserId(), paid.getId(), 2026, BigDecimal.ZERO}));
        when(employeeRepository.findNamesByUserIds(Set.of(emp))).thenReturn(List.<Object[]>of(new Object[] {emp, "Asha"}));

        List<Mismatch> off = service.reconcile(2026);

        assertEquals(1, off.size(), "the closed balance: 10 - 10 closed out = 0, matches");
        assertEquals(emp, off.get(0).employeeUserId());
        assertEquals(0, BigDecimal.ONE.compareTo(off.get(0).difference()), "13 held, 12 in the ledger");
    }

    @Test
    void anUploadIsCheckedRowByRow_includingDebitsAddedUpAcrossRows() {
        UploadValidation v = service.validate(List.of(
                new UploadRow(2, "E1", "Paid Leave", "2026", "-6", "", "Correction"),
                new UploadRow(3, "E1", "PAID", "2026", "-6", "Current", "Correction again"),
                new UploadRow(4, "NOPE", "Paid Leave", "2026", "1", "", "x"),
                new UploadRow(5, "E1", "Paid Leave", "2026", "1", "sideways", "x"),
                new UploadRow(6, "E1", "Paid Leave", "2026", "2", "Carried forward", "")));

        assertEquals(4, v.errorRows());
        assertTrue(v.results().get(0).errors().isEmpty());
        assertEquals(0, new BigDecimal("13").compareTo(v.results().get(0).balanceBefore()));
        assertEquals(0, new BigDecimal("7").compareTo(v.results().get(0).balanceAfter()));
        assertTrue(v.results().get(1).errors().get(0).contains("only 4 day(s) left"), v.results().get(1).errors().toString());
        assertTrue(v.results().get(2).errors().get(0).contains("No active employee"));
        assertTrue(v.results().get(3).errors().get(0).contains("Bucket"));
        assertTrue(v.results().get(4).errors().get(0).contains("Reason"));
        assertThrows(IllegalArgumentException.class, () -> service.applyUpload(List.of(
                new UploadRow(2, "NOPE", "Paid Leave", "2026", "1", "", "x")), "hr@test.com"));
        assertTrue(saved.isEmpty());
    }

    @Test
    void aCleanUploadIsAppliedRowByRow() {
        var result = service.applyUpload(List.of(
                new UploadRow(2, "E1", "Paid Leave", "2026", "1.5", "", "Award"),
                new UploadRow(3, "E1", "Paid Leave", "2026", "-1", "CF", "Correction")), "hr@test.com");

        assertEquals(2, result.applied());
        assertEquals(0, new BigDecimal("16.5").compareTo(balance.getTotalDays()));
        assertEquals(0, new BigDecimal("3").compareTo(balance.getCarriedForwardDays()));
        assertEquals(2, saved.size());
        assertTrue(saved.get(0).getNote().startsWith("Bulk adjustment: "));
    }

    @Test
    void theWriterSkipsZeroDaysAndTypesWithoutAYearlyBalance_andYearEndEntriesBalance() {
        LeaveLedger ledger = new LeaveLedger(entryRepository);
        LeaveType unpaid = LeaveType.builder().id(UUID.randomUUID()).classification("UNPAID").entitlementBasis(LeaveType.BASIS_ANNUAL).build();
        ledger.record(emp, paid, 2026, TODAY, LeaveLedgerEntry.ADJUSTMENT, null, BigDecimal.ZERO, null, null, null, null);
        ledger.record(emp, unpaid, 2026, TODAY, LeaveLedgerEntry.ADJUSTMENT, null, BigDecimal.ONE, null, null, null, null);
        assertTrue(saved.isEmpty());

        ledger.yearEnd(emp, paid, 2026, new BigDecimal("5"), new BigDecimal("2"), new BigDecimal("1"), null, null, false);
        assertEquals(4, saved.size());
        BigDecimal closedYear = saved.stream().filter(e -> e.getYear() == 2026).map(LeaveLedgerEntry::getDays).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal nextYear = saved.stream().filter(e -> e.getYear() == 2027).map(LeaveLedgerEntry::getDays).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, new BigDecimal("-8").compareTo(closedYear));
        assertEquals(0, new BigDecimal("5").compareTo(nextYear));

        ledger.yearEnd(emp, paid, 2026, new BigDecimal("5"), new BigDecimal("2"), new BigDecimal("1"), null, null, true);
        assertEquals(0, saved.stream().map(LeaveLedgerEntry::getDays).reduce(BigDecimal.ZERO, BigDecimal::add).signum(),
                "a rollback cancels the close out");
    }

    @Test
    void bucketTextAcceptsTheUsualSpellings() {
        assertEquals(LeaveLedgerEntry.CURRENT, LeaveLedgerService.bucketText(null));
        assertEquals(LeaveLedgerEntry.CURRENT, LeaveLedgerService.bucketText(" current "));
        assertEquals(LeaveLedgerEntry.CARRIED, LeaveLedgerService.bucketText("Carried forward"));
        assertEquals(LeaveLedgerEntry.CARRIED, LeaveLedgerService.bucketText("cf"));
        assertNull(LeaveLedgerService.bucketText("sideways"));
    }

    private LeaveLedgerEntry entry(String type, String days) {
        return LeaveLedgerEntry.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveTypeId(paid.getId()).year(2026)
                .entryDate(TODAY).entryType(type).bucket(LeaveLedgerEntry.CURRENT).days(new BigDecimal(days)).build();
    }
}
