package com.nforce.onehr.service;

import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveLedgerEntry;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveLedgerEntryRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PayrollAbsenceLeaveServiceTest {

    @Mock private LeaveTypeRepository typeRepository;
    @Mock private LeaveBalanceRepository balanceRepository;
    @Mock private LeaveBalanceService leaveBalanceService;
    @Mock private LeaveEligibilityService eligibilityService;
    @Mock private LeaveLedgerEntryRepository ledgerRepository;

    private PayrollAbsenceLeaveService service;

    private final UUID employee = UUID.randomUUID(), run = UUID.randomUUID(), hr = UUID.randomUUID();
    private final LeaveType casual = LeaveType.builder().id(UUID.randomUUID()).code("CASUAL").name("Casual Leave").build();
    private final List<LeaveLedgerEntry> written = new ArrayList<>();
    private final LocalDate day = LocalDate.of(2026, 12, 7);
    private LeaveBalance balance;

    @BeforeEach
    void setUp() {
        service = new PayrollAbsenceLeaveService(typeRepository, balanceRepository, leaveBalanceService, eligibilityService,
                new LeaveLedger(ledgerRepository), ledgerRepository);
        balance = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(employee).leaveType(casual)
                .year(LeaveBalanceService.leaveYearOf(day)).totalDays(new BigDecimal("5")).usedDays(new BigDecimal("3")).build();
        lenient().when(typeRepository.findById(casual.getId())).thenReturn(Optional.of(casual));
        lenient().when(eligibilityService.isEligible(employee, casual)).thenReturn(true);
        lenient().when(eligibilityService.eligibleEmployees(any(), eq(casual))).thenReturn(Set.of(employee));
        lenient().when(leaveBalanceService.ensureBalance(eq(employee), eq(casual), anyInt())).thenReturn(balance);
        lenient().when(leaveBalanceService.today()).thenReturn(day);
        lenient().when(balanceRepository.findByEmployeeUserIdInAndYear(any(), any())).thenReturn(List.of(balance));
        lenient().when(balanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(employee, casual.getId(), balance.getYear())).thenReturn(Optional.of(balance));
        lenient().when(ledgerRepository.save(any())).thenAnswer(i -> { written.add(i.getArgument(0)); return i.getArgument(0); });
        lenient().when(ledgerRepository.findBySourceTypeAndSourceId(PayrollAbsenceLeaveService.SOURCE, run)).thenAnswer(i -> List.copyOf(written));
    }

    private static void assertDays(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void lockingTakesTheDays_carriedForwardFirst_andUnlockingGivesBackExactlyThoseDays_once() {
        balance.setCarriedForwardDays(BigDecimal.ONE);

        assertTrue(service.debit(employee, casual.getId(), List.of(day, day.plusDays(1)), run, hr));
        assertDays("1", balance.getCarriedForwardUsedDays());
        assertDays("4", balance.getUsedDays());

        service.giveBack(run, hr);
        service.giveBack(run, hr); // a second unlock finds nothing left to give back
        assertDays("0", balance.getCarriedForwardUsedDays());
        assertDays("3", balance.getUsedDays());
    }

    @Test
    void neverTakesABalanceBelowZero() {
        List<LocalDate> three = List.of(day, day.plusDays(1), day.plusDays(2));

        assertFalse(service.debit(employee, casual.getId(), three, run, hr));
        assertDays("3", balance.getUsedDays());
        assertTrue(written.isEmpty());
        assertEquals(Set.of(employee), service.shortOf(casual, Map.of(employee, three)));
        assertEquals(Set.of(), service.shortOf(casual, Map.of(employee, three.subList(0, 2))));
    }

    @Test
    void someoneWithoutTheLeaveTypeIsReportedWhenDeciding() {
        when(eligibilityService.eligibleEmployees(any(), eq(casual))).thenReturn(Set.of());
        assertEquals(Set.of(employee), service.shortOf(casual, Map.of(employee, List.of(day))));
    }

    @Test
    void onlyPaidLeaveWithAYearlyBalanceCanBeUsed() {
        LeaveType compOff = LeaveType.builder().id(UUID.randomUUID()).code("COMP_OFF").name("Comp-Off").build();
        when(typeRepository.findById(compOff.getId())).thenReturn(Optional.of(compOff));
        assertThrows(IllegalArgumentException.class, () -> service.requireDeductible(compOff.getId()));
    }
}
