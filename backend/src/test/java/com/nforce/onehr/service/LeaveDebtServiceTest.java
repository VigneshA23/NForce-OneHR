package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.LeaveEmployeeProfile;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveDebtSettlement;
import com.nforce.onehr.entity.LeaveLedgerEntry;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.PayrollRun;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveDebtSettlementRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * V365 leave debts: days taken in advance whose credits will never arrive. Uncovered days are matched to approved
 * leave still to come first (the employee is told), the rest is settled in payroll (loss of pay or waived) when the
 * run is locked, undone when it is unlocked, and an exit recovers it in the Full &amp; Final.
 */
@ExtendWith(MockitoExtension.class)
class LeaveDebtServiceTest {

    private static final int Y = 2031;
    private static final LocalDate CYCLE_END = LocalDate.of(Y, 6, 30);

    @Mock private LeaveBalanceRepository balanceRepo;
    @Mock private LeaveRequestRepository requestRepo;
    @Mock private LeaveAccrualService accrual;
    @Mock private LeaveDebtSettlementRepository settlementRepo;
    @Mock private LeaveLedger ledger;
    @Mock private EmployeeRepository employeeRepo;
    @Mock private EmployeeManagerHistoryRepository managerRepo;
    @Mock private NotificationService notifications;
    @Mock private LeaveExitService exitService;

    private LeaveDebtService service;
    private final UUID emp = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();
    private final LeaveType paid = LeaveType.builder().id(UUID.randomUUID()).code("PAID").name("Paid Leave").build();
    private final List<LeaveDebtSettlement> settlements = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new LeaveDebtService(balanceRepo, requestRepo, accrual, settlementRepo, ledger, employeeRepo, managerRepo,
                notifications, new AttendanceProperties(), exitService);
        lenient().when(employeeRepo.findLeaveProfile(emp)).thenReturn(Optional.of(profile(null)));
        lenient().when(requestRepo.findActiveInRange(any(), any(), any(), any())).thenReturn(List.of());
        lenient().when(settlementRepo.sumUnappliedElsewhere(any(), any(), anyInt(), any())).thenReturn(BigDecimal.ZERO);
        lenient().when(settlementRepo.findByPayrollRunIdAndEmployeeUserId(runId, emp)).thenAnswer(inv -> List.copyOf(settlements));
        lenient().when(settlementRepo.findByPayrollRunId(runId)).thenAnswer(inv -> List.copyOf(settlements));
        lenient().when(settlementRepo.save(any(LeaveDebtSettlement.class))).thenAnswer(inv -> {
            LeaveDebtSettlement s = inv.getArgument(0);
            if (s.getId() == null) s.setId(UUID.randomUUID());
            if (!settlements.contains(s)) settlements.add(s);
            return s;
        });
        lenient().when(balanceRepo.save(any(LeaveBalance.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private LeaveEmployeeProfile profile(LocalDate lastWorkingDay) {
        return new LeaveEmployeeProfile(emp, null, null, null, null, LocalDate.of(2020, 1, 1), lastWorkingDay, true, null);
    }

    /** A balance of {@code year}: credited / used so far, and the credits still to come. */
    private LeaveBalance balance(int year, String credited, String used, String upcoming) {
        LeaveBalance b = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).year(year)
                .totalDays(new BigDecimal(credited)).usedDays(new BigDecimal(used)).build();
        lenient().when(accrual.project(emp, paid, year))
                .thenReturn(new LeaveAccrualService.Projection("MONTHLY", new BigDecimal(upcoming), null, null));
        lenient().when(balanceRepo.findByEmployeeUserIdAndLeaveTypeIdAndYear(emp, paid.getId(), year)).thenReturn(Optional.of(b));
        return b;
    }

    private LeaveRequest approved(LocalDate start, LocalDate end, String days) {
        return LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).startDate(start).endDate(end)
                .totalDays(new BigDecimal(days)).status("APPROVED").build();
    }

    private static void assertDays(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void uncovered_isWhatIsUsedBeyondEverythingTheYearWillCredit() {
        // 6 credited + 3 to come = 9; 10 used: 1 uncovered (e.g. a credit was paused after leave was taken in advance).
        assertDays("1", service.uncovered(balance(Y, "6", "10", "3")));
        // Advance still covered by credits to come: nothing owed.
        assertDays("0", service.uncovered(balance(Y, "6", "9", "3")));
    }

    @Test
    void payrollReview_settlesOnlyWhatApprovedLeaveStillToComeDoesNotAccountFor() {
        LeaveBalance b = balance(Y, "6", "10", "1"); // 3 uncovered
        when(balanceRepo.findByEmployeeUserIdAndYear(emp, Y)).thenReturn(List.of(b));
        when(balanceRepo.findByEmployeeUserIdAndYear(emp, Y - 1)).thenReturn(List.of());
        // 1 day of approved leave after the cycle can still be cancelled: only 2 are settled now.
        when(requestRepo.findActiveInRange(eq(emp), any(), any(), any()))
                .thenReturn(List.of(approved(LocalDate.of(Y, 8, 3), LocalDate.of(Y, 8, 3), "1")));

        List<LeaveDebtService.ReviewLine> lines = service.reviewLines(runId, emp, CYCLE_END);
        assertEquals(1, lines.size());
        assertDays("3", lines.get(0).debt().uncovered());
        assertDays("1", lines.get(0).debt().future());
        assertDays("2", lines.get(0).debt().settleable());
        assertTrue(lines.get(0).settlement().isEmpty());

        // Days already decided in another run that isn't locked yet aren't asked for twice.
        when(settlementRepo.sumUnappliedElsewhere(emp, paid.getId(), Y, runId)).thenReturn(new BigDecimal("2"));
        assertTrue(service.reviewLines(runId, emp, CYCLE_END).isEmpty());
    }

    @Test
    void anEmployeeWithALastWorkingDay_isSettledInTheFullAndFinal_notInPayroll() {
        when(employeeRepo.findLeaveProfile(emp)).thenReturn(Optional.of(profile(LocalDate.of(Y, 7, 31))));
        assertTrue(service.reviewLines(runId, emp, CYCLE_END).isEmpty());
        verify(balanceRepo, never()).findByEmployeeUserIdAndYear(any(), anyInt());
    }

    @Test
    void aDecision_staysWithItsDebt_onlyWhileTheDaysAreTheSame_andOnlyLossOfPayIsCharged() {
        LeaveBalance b = balance(Y, "6", "10", "1"); // 3 uncovered, all settleable
        when(balanceRepo.findByEmployeeUserIdAndYear(emp, Y)).thenReturn(List.of(b));
        when(balanceRepo.findByEmployeeUserIdAndYear(emp, Y - 1)).thenReturn(List.of());
        when(settlementRepo.findByPayrollRunIdAndEmployeeUserIdAndLeaveTypeIdAndYear(runId, emp, paid.getId(), Y))
                .thenAnswer(inv -> settlements.stream().findFirst());

        service.decide(runId, b, new BigDecimal("3"), LeaveDebtSettlement.MARK_LOP, null, UUID.randomUUID());
        assertDays("3", service.lopDays(runId, emp, CYCLE_END));

        service.decide(runId, b, new BigDecimal("3"), LeaveDebtSettlement.WAIVE, "Manager approved the advance", UUID.randomUUID());
        assertDays("0", service.lopDays(runId, emp, CYCLE_END));
        assertEquals(1, settlements.size());

        // The debt grew (another credit was paused): the old decision no longer applies and is removed.
        b.setUsedDays(new BigDecimal("11"));
        List<LeaveDebtService.ReviewLine> lines = service.reviewLines(runId, emp, CYCLE_END);
        assertTrue(lines.get(0).settlement().isEmpty());
        service.pruneDecisions(runId, emp, lines);
        verify(settlementRepo).deleteAll(List.of(settlements.get(0)));
    }

    @Test
    void waiving_needsAReason() {
        LeaveBalance b = balance(Y, "6", "10", "1");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.decide(runId, b, new BigDecimal("3"), LeaveDebtSettlement.WAIVE, " ", UUID.randomUUID()));
        assertTrue(e.getMessage().contains("reason"), e.getMessage());
    }

    @Test
    void lockingTheRun_givesTheBalanceTheDaysBack_andUnlockingTakesThemAgain() {
        LeaveBalance b = balance(Y, "6", "10", "1");
        settlements.add(LeaveDebtSettlement.builder().id(UUID.randomUUID()).payrollRunId(runId).employeeUserId(emp)
                .leaveTypeId(paid.getId()).year(Y).days(new BigDecimal("3")).decision(LeaveDebtSettlement.MARK_LOP)
                .decidedAt(LocalDateTime.now()).build());
        UUID actor = UUID.randomUUID();

        service.applySettlements(runId, actor);
        assertDays("7", b.getUsedDays());
        assertNotNull(settlements.get(0).getAppliedAt());
        verify(ledger).record(eq(emp), eq(paid), eq(Y), any(), eq(LeaveLedgerEntry.DEBT_SETTLED), eq(LeaveLedgerEntry.CURRENT),
                eq(new BigDecimal("3")), eq("PAYROLL_RUN"), eq(runId), any(), eq(actor));
        service.applySettlements(runId, actor); // already applied: nothing more
        assertDays("7", b.getUsedDays());

        service.reverseSettlements(runId, actor);
        assertDays("10", b.getUsedDays());
        assertNull(settlements.get(0).getAppliedAt());
    }

    @Test
    void lock_isRefused_whenADecisionIsNewerThanTheLastProcessPayroll() {
        LeaveBalance b = balance(Y, "6", "10", "1");
        when(balanceRepo.findByEmployeeUserIdAndYear(emp, Y)).thenReturn(List.of(b));
        lenient().when(balanceRepo.findByEmployeeUserIdAndYear(emp, Y - 1)).thenReturn(List.of());
        LocalDateTime processed = LocalDateTime.now().minusHours(1);
        PayrollRun run = PayrollRun.builder().id(runId).cycleEnd(CYCLE_END).processedAt(processed).build();
        settlements.add(LeaveDebtSettlement.builder().id(UUID.randomUUID()).payrollRunId(runId).employeeUserId(emp)
                .leaveTypeId(paid.getId()).year(Y).days(new BigDecimal("3")).decision(LeaveDebtSettlement.MARK_LOP)
                .decidedAt(processed.plusMinutes(5)).build());

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.requireSettlementsCurrent(run));
        assertTrue(e.getMessage().contains("process the payroll again"), e.getMessage());

        settlements.get(0).setDecidedAt(processed.minusMinutes(5));
        service.requireSettlementsCurrent(run);

        b.setUsedDays(new BigDecimal("9")); // a day was cancelled since: the decision no longer matches the debt
        assertThrows(IllegalStateException.class, () -> service.requireSettlementsCurrent(run));
    }

    @Test
    void exit_recoversTheNegativeBalanceAndAnyEarlierUnsettledDebt() {
        when(employeeRepo.findLeaveProfile(emp)).thenReturn(Optional.of(profile(LocalDate.of(Y, 3, 15))));
        when(exitService.recoveryDays(emp)).thenReturn(new BigDecimal("1.5"));
        LeaveBalance lastYear = balance(Y - 1, "12", "14", "0"); // 2 never settled in payroll
        when(balanceRepo.findByEmployeeUserIdAndYear(emp, Y - 1)).thenReturn(List.of(lastYear));
        assertDays("3.5", service.exitRecoveryDays(emp));
    }

    @Test
    void approvedFutureLeaveThatLostItsCover_isToldOncePerIncrease_andTheCountResets() {
        int year = LeaveBalanceService.leaveYearOf(LocalDate.now(ZoneId.of(new AttendanceProperties().getZone())));
        int next = year + 1;
        LeaveBalance b = balance(next, "0", "3", "1"); // next year's leave approved in advance; 2 no longer covered
        when(balanceRepo.findUncoveredCandidates(List.of(year, next))).thenReturn(List.of(b));
        LocalDate start = LeaveBalanceService.yearStart(next).plusDays(2);
        when(requestRepo.findActiveInRange(eq(emp), any(), any(), any())).thenReturn(List.of(approved(start, start.plusDays(2), "3")));
        UUID manager = UUID.randomUUID();
        when(managerRepo.findByEmployeeUserIdAndEffectiveToIsNull(emp))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(emp).managerUserId(manager).build()));
        when(employeeRepo.findById(emp)).thenReturn(Optional.empty());

        assertEquals(1, service.notifyUncoveredFutureLeave());
        verify(notifications).send(eq(emp), eq("LEAVE_UNCOVERED"), eq("Paid Leave no longer fully covered"),
                contains("Your approved Paid Leave after today is no longer fully covered: 2 days won't be credited"), eq("/leave"));
        verify(notifications).send(eq(manager), eq("LEAVE_UNCOVERED"), any(), any(), eq("/leave"));
        assertDays("2", b.getUncoveredNotifiedDays());

        assertEquals(0, service.notifyUncoveredFutureLeave()); // nothing new: not told again
        verify(notifications, times(2)).send(any(), any(), any(), any(), any());

        b.setUsedDays(BigDecimal.ONE); // the leave was cut back: covered again
        assertEquals(0, service.notifyUncoveredFutureLeave());
        assertDays("0", b.getUncoveredNotifiedDays());
    }

    @Test
    void leaveName_neverSaysLeaveTwice() {
        assertEquals("Paid Leave", LeaveDebtService.leaveName("Paid Leave"));
        assertEquals("Study leave", LeaveDebtService.leaveName("Study"));
    }
}
