package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.LeaveBalanceResponse;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.LeaveTypeClassification;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveEntitlementPolicyRepository;
import com.nforce.onehr.repository.LeaveOccurrenceRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

/**
 * Leave in advance: a monthly-credited balance can take credits still to come this year, up to the plan's "below zero
 * up to" days (V365) — so never past the year's quota — the balance goes negative, and the "use paid before unpaid"
 * rule, the displayed balance and penalty debits only count what has been credited.
 */
@ExtendWith(MockitoExtension.class)
class LeaveAdvanceTest {

    private static final int Y = 2031;

    @Mock private LeaveTypeRepository typeRepo;
    @Mock private LeaveBalanceRepository balanceRepo;
    @Mock private LeaveRequestRepository requestRepo;
    @Mock private LeaveEntitlementPolicyRepository policyRepo;
    @Mock private LeaveOccurrenceRepository occurrenceRepo;
    @Mock private LeaveAccrualService accrual;
    @Mock private LeaveEligibilityService eligibility;

    private LeaveBalanceService service;
    private final UUID emp = UUID.randomUUID();
    private final LeaveType paid = LeaveType.builder().id(UUID.randomUUID()).code("PAID").name("Paid Leave")
            .systemKey(LeaveType.SYSTEM_PAID).build();
    private final LeaveType unpaid = LeaveType.builder().id(UUID.randomUUID()).code("UNPAID").name("Unpaid Leave")
            .classification(LeaveTypeClassification.UNPAID).build();
    private LeaveBalance balance;
    /** The plan rule of every type: 12 days a year, credited monthly, up to {@code advanceLimit} below zero. */
    private String frequency = "MONTHLY";
    private String timing = com.nforce.onehr.entity.LeavePlanTypeRule.TIMING_START;
    private BigDecimal advanceLimit = new BigDecimal("12");

    private LeavePlanRuleService plans() {
        LeavePlanRuleService plans = mock(LeavePlanRuleService.class);
        lenient().when(plans.ruleFor(any(), any(), any())).thenAnswer(inv -> Optional.of(new LeavePlanCatalog.TypeRule(
                UUID.randomUUID(), UUID.randomUUID(), null, inv.getArgument(1), new BigDecimal("12"), frequency, false, null, null,
                LeaveType.CF_FIRST, LeaveEligibilityService.Rules.EVERYONE,
                new LeavePlanCatalog.Limits(com.nforce.onehr.entity.LeavePlanTypeRule.MODE_QUOTA, null, null, null, null, null, null,
                        null, true, false, null, null, null, null, java.util.Set.of(), LeavePlanCatalog.Sandwich.OFF, null, advanceLimit),
                new LeavePlanCatalog.Accrual(timing, null, null))));
        return plans;
    }

    @BeforeEach
    void setUp() {
        service = new LeaveBalanceService(typeRepo, balanceRepo, requestRepo, plans(),
                occurrenceRepo, new AttendanceProperties(), accrual, eligibility, org.mockito.Mockito.mock(LeaveLedger.class));
        // 2 days credited so far (Jan, Feb of a 12-day monthly quota), 10 still to come.
        balance = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).year(Y)
                .totalDays(new BigDecimal("2")).usedDays(BigDecimal.ZERO).build();
        lenient().when(balanceRepo.findByEmployeeUserIdAndLeaveTypeIdAndYear(emp, paid.getId(), Y)).thenReturn(Optional.of(balance));
        lenient().when(accrual.project(emp, paid, Y)).thenAnswer(inv -> new LeaveAccrualService.Projection("MONTHLY",
                new BigDecimal("10"), LocalDate.of(Y, 3, 1), BigDecimal.ONE));
        lenient().when(eligibility.isEligible(any(), any())).thenReturn(true);
        lenient().when(eligibility.eligibleTypes(any(), any())).thenAnswer(inv -> List.copyOf(inv.<java.util.Collection<LeaveType>>getArgument(1)));
        lenient().when(typeRepo.findByActiveTrueOrderByNameAsc()).thenReturn(List.of(paid, unpaid));
    }

    @Test
    void canApplyBeyondWhatIsCredited_upToTheYearsQuota_butNotBeyond() {
        LocalDate from = LocalDate.of(Y, 2, 10);
        service.requireAvailable(emp, paid, from, from.plusDays(4), new BigDecimal("5"), null);
        service.requireAvailable(emp, paid, from, from.plusDays(11), new BigDecimal("12"), null);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.requireAvailable(emp, paid, from, from.plusDays(12), new BigDecimal("13"), null));
        assertTrue(e.getMessage().contains("12"), e.getMessage());
    }

    @Test
    void approvingAdvanceLeave_makesTheBalanceNegative_andShowsBothFigures() {
        when(balanceRepo.save(any(LeaveBalance.class))).thenAnswer(inv -> inv.getArgument(0));
        service.consume(emp, paid, LocalDate.of(Y, 2, 10), LocalDate.of(Y, 2, 14), new BigDecimal("5"));
        assertEquals(0, new BigDecimal("5").compareTo(balance.getUsedDays()));

        LeaveBalanceResponse r = service.toResponse(balance);
        assertEquals(0, new BigDecimal("-3").compareTo(r.getRemainingDays()));
        assertEquals(0, new BigDecimal("7").compareTo(r.getAvailableToApplyDays()));
        assertEquals(0, new BigDecimal("12").compareTo(r.getAnnualQuotaDays()));
        assertEquals("MONTHLY", r.getCreditFrequency());
        assertEquals(LocalDate.of(Y, 3, 1), r.getNextCreditDate());
    }

    @Test
    void advanceDays_areTheDaysTheCreditedBalanceDoesNotCover_afterOtherPendingRequests() {
        LocalDate from = LocalDate.of(Y, 2, 10);
        // 2 credited: a 2-day request is fully covered, a 5-day one takes 3 in advance.
        assertEquals(0, BigDecimal.ZERO.compareTo(service.advanceDays(emp, paid, from, from.plusDays(1), new BigDecimal("2"), null, null)));
        assertEquals(0, new BigDecimal("3").compareTo(service.advanceDays(emp, paid, from, from.plusDays(4), new BigDecimal("5"), null, null)));

        // Balance already at 0 (both credited days used): a single day is all in advance.
        balance.setUsedDays(new BigDecimal("2"));
        assertEquals(0, BigDecimal.ONE.compareTo(service.advanceDays(emp, paid, from, from, BigDecimal.ONE, null, null)));

        // Unpaid leave never has advance days.
        assertEquals(0, BigDecimal.ZERO.compareTo(service.advanceDays(emp, unpaid, from, from, BigDecimal.ONE, null, null)));
    }

    @Test
    void approval_returnsTheDaysTakenInAdvance() {
        when(balanceRepo.save(any(LeaveBalance.class))).thenAnswer(inv -> inv.getArgument(0));
        BigDecimal advance = service.consume(emp, paid, LocalDate.of(Y, 2, 10), LocalDate.of(Y, 2, 14), new BigDecimal("5"),
                null, null, null);
        assertEquals(0, new BigDecimal("3").compareTo(advance));
        // The next approval, with the balance already negative, is all in advance.
        advance = service.consume(emp, paid, LocalDate.of(Y, 3, 10), LocalDate.of(Y, 3, 11), new BigDecimal("2"), null, null, null);
        assertEquals(0, new BigDecimal("2").compareTo(advance));
    }

    @Test
    void approvalBeyondTheYearsQuota_isRefused() {
        assertThrows(IllegalStateException.class,
                () -> service.consume(emp, paid, LocalDate.of(Y, 2, 10), LocalDate.of(Y, 2, 22), new BigDecimal("13")));
        verify(balanceRepo, never()).save(any());
    }

    @Test
    void paidBeforeUnpaid_andPenaltyDebits_countCreditedDaysOnly() {
        balance.setUsedDays(new BigDecimal("2")); // everything credited is used; 10 still to come
        assertEquals(0, BigDecimal.ZERO.compareTo(service.availablePaidDays(emp, Y, null)));
        assertEquals(0, BigDecimal.ZERO.compareTo(service.debitUpTo(emp, paid, LocalDate.of(Y, 2, 20), BigDecimal.ONE)));
    }

    @Test
    void penaltyDebit_skipsATypeTheEmployeeIsNotEligibleFor() {
        when(eligibility.isEligible(emp, paid)).thenReturn(false);
        assertEquals(0, BigDecimal.ZERO.compareTo(service.debitUpTo(emp, paid, LocalDate.of(Y, 2, 20), BigDecimal.ONE)));
        verify(balanceRepo, never()).save(any());
    }

    @Test
    void deactivatedType_isHiddenFromTheEmployee_butListedForHrAsInactive_andIgnoredByPayroll() {
        LeaveType maternity = LeaveType.builder().id(UUID.randomUUID()).code("MATERNITY").name("maternity").active(false).build();
        LeaveBalance kept = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(maternity).year(Y)
                .totalDays(new BigDecimal("182")).usedDays(BigDecimal.ZERO).build();
        when(typeRepo.findAllByOrderByNameAsc()).thenReturn(List.of(maternity, paid));
        when(balanceRepo.findByEmployeeUserIdAndYear(emp, Y)).thenReturn(List.of(kept, balance));
        lenient().when(accrual.project(emp, maternity, Y)).thenReturn(LeaveAccrualService.Projection.NONE);

        assertEquals(List.of("PAID"), service.balancesFor(emp, Y).stream().map(LeaveBalanceResponse::getLeaveTypeCode).toList());

        List<LeaveBalanceResponse> hr = service.balancesFor(emp, Y, true);
        assertEquals(List.of("MATERNITY", "PAID"), hr.stream().map(LeaveBalanceResponse::getLeaveTypeCode).toList());
        assertFalse(hr.get(0).isLeaveTypeActive());
        assertTrue(hr.get(1).isLeaveTypeActive());

        when(balanceRepo.findByEmployeeUserIdInAndYear(List.of(emp), Y)).thenReturn(List.of(kept, balance));
        assertEquals(List.of("PAID"), service.existingBalances(List.of(emp), Y).stream().map(LeaveBalanceResponse::getLeaveTypeCode).toList());

        // Payroll: 2 credited Paid days count, the deactivated type's 182 don't.
        assertEquals(0, new BigDecimal("2").compareTo(new LeaveBalanceAvailabilityService(balanceRepo).availablePaidDays(emp, Y)));
    }

    @Test
    void ineligibleTypes_getNoBalanceRowAndNoCard() {
        when(typeRepo.findAllByOrderByNameAsc()).thenReturn(List.of(paid, unpaid));
        when(balanceRepo.findByEmployeeUserIdAndYear(emp, Y)).thenReturn(List.of());
        doReturn(List.of(unpaid)).when(eligibility).eligibleTypes(any(), any());
        List<LeaveBalanceResponse> cards = service.balancesFor(emp, Y);
        assertEquals(1, cards.size());
        assertEquals("UNPAID", cards.get(0).getLeaveTypeCode());
        verify(balanceRepo, never()).insertIfAbsent(any(), any(), anyInt(), any());
    }

    // ── V365: "below zero up to" caps advance leave; the year never gives more than its quota ─────────────────────

    @Test
    void advance_isCappedByTheBelowZeroLimit() {
        advanceLimit = new BigDecimal("5");
        LocalDate from = LocalDate.of(Y, 2, 10);
        // 2 credited + up to 5 of the 10 still to come.
        service.requireAvailable(emp, paid, from, from.plusDays(6), new BigDecimal("7"), null);
        assertThrows(IllegalArgumentException.class,
                () -> service.requireAvailable(emp, paid, from, from.plusDays(7), new BigDecimal("7.5"), null));
        assertEquals(0, new BigDecimal("7").compareTo(service.toResponse(balance).getAvailableToApplyDays()));
        assertThrows(IllegalStateException.class,
                () -> service.consume(emp, paid, from, from.plusDays(7), new BigDecimal("7.5")));
    }

    @Test
    void noBelowZeroLimit_meansNoAdvance() {
        advanceLimit = BigDecimal.ZERO;
        LocalDate from = LocalDate.of(Y, 2, 10);
        service.requireAvailable(emp, paid, from, from.plusDays(1), new BigDecimal("2"), null);
        assertThrows(IllegalArgumentException.class,
                () -> service.requireAvailable(emp, paid, from, from.plusDays(2), new BigDecimal("2.5"), null));
    }

    /**
     * The reported case: 15 a year credited monthly, below zero up to 15. After January's 1.25 is used, the rest of the
     * year (13.75) can be taken in advance, but not 15 — and once February is credited nothing more opens: the year's
     * total stays at 15.
     */
    @Test
    void reportedCase_monthlyCreditsNeverReopenRoomPastTheYearsQuota() {
        advanceLimit = new BigDecimal("15");
        when(balanceRepo.save(any(LeaveBalance.class))).thenAnswer(inv -> inv.getArgument(0));
        BigDecimal[] upcoming = { new BigDecimal("13.75") };
        when(accrual.project(emp, paid, Y)).thenAnswer(inv -> new LeaveAccrualService.Projection("MONTHLY", upcoming[0], null, null));
        balance.setTotalDays(new BigDecimal("1.25"));
        balance.setUsedDays(new BigDecimal("1.25")); // January's credit, used

        LocalDate jan = LocalDate.of(Y, 1, 20);
        assertThrows(IllegalArgumentException.class,
                () -> service.requireAvailable(emp, paid, jan, jan.plusDays(14), new BigDecimal("15"), null));
        service.consume(emp, paid, jan, jan.plusDays(13), new BigDecimal("13.75"));
        assertEquals(0, new BigDecimal("-13.75").compareTo(service.toResponse(balance).getRemainingDays()));

        // February's 1.25 arrives: the balance goes to -12.5, but there is still nothing left to take.
        balance.setTotalDays(new BigDecimal("2.5"));
        upcoming[0] = new BigDecimal("12.5");
        assertEquals(0, new BigDecimal("-12.5").compareTo(service.toResponse(balance).getRemainingDays()));
        assertEquals(0, BigDecimal.ZERO.compareTo(service.toResponse(balance).getAvailableToApplyDays()));
        LocalDate feb = LocalDate.of(Y, 2, 20);
        assertThrows(IllegalArgumentException.class, () -> service.requireAvailable(emp, paid, feb, feb, new BigDecimal("0.5"), null));
        assertThrows(IllegalStateException.class, () -> service.consume(emp, paid, feb, feb, new BigDecimal("0.5")));
    }

    @Test
    void allAtOnce_ignoresABelowZeroLimit_leftOnTheRule() {
        frequency = "YEARLY";
        advanceLimit = new BigDecimal("5");
        LocalDate from = LocalDate.of(Y, 2, 10);
        assertThrows(IllegalArgumentException.class,
                () -> service.requireAvailable(emp, paid, from, from.plusDays(2), new BigDecimal("2.5"), null));
        assertEquals(0, BigDecimal.ZERO.compareTo(service.toResponse(balance).getNegativeLimitDays()));
    }

    @Test
    void yearlyCreditedAtTheEnd_stillTakesAdvanceUpToTheLimit() {
        frequency = "YEARLY";
        timing = com.nforce.onehr.entity.LeavePlanTypeRule.TIMING_END;
        advanceLimit = new BigDecimal("5");
        LocalDate from = LocalDate.of(Y, 2, 10);
        service.requireAvailable(emp, paid, from, from.plusDays(6), new BigDecimal("7"), null);
    }

    @Test
    void nextYearsLeave_isAllAdvance_soOnlyUpToTheLimit() {
        advanceLimit = new BigDecimal("4");
        int next = Y + 1;
        LeaveBalance nextYear = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).year(next)
                .totalDays(BigDecimal.ZERO).usedDays(BigDecimal.ZERO).build();
        when(balanceRepo.findByEmployeeUserIdAndLeaveTypeIdAndYear(emp, paid.getId(), next)).thenReturn(Optional.of(nextYear));
        when(accrual.project(emp, paid, next)).thenReturn(new LeaveAccrualService.Projection("MONTHLY", new BigDecimal("12"), null, null));
        LocalDate jan = LocalDate.of(next, 1, 5);
        service.requireAvailable(emp, paid, jan, jan.plusDays(3), new BigDecimal("4"), null);
        assertThrows(IllegalArgumentException.class,
                () -> service.requireAvailable(emp, paid, jan, jan.plusDays(4), new BigDecimal("4.5"), null));
    }
}
