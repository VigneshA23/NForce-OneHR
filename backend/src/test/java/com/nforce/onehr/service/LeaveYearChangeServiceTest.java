package com.nforce.onehr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveSettings;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.LeaveYearChange;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveSettingsRepository;
import com.nforce.onehr.repository.LeaveYearChangeRepository;
import org.junit.jupiter.api.AfterEach;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Changing the leave-year start month after balances exist: options, moving approved leave, credits, undo. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LeaveYearChangeServiceTest {

    @Mock private LeaveYearSettingsService settings;
    @Mock private LeaveSettingsRepository settingsRepo;
    @Mock private LeaveYearChangeRepository changeRepo;
    @Mock private LeaveRequestRepository requestRepo;
    @Mock private LeaveBalanceRepository balanceRepo;
    @Mock private LeaveBalanceService balances;
    @Mock private LeaveAccrualService accrual;
    @Mock private LeavePlanRuleService planRules;
    @Mock private OptionalHolidayService optionalHolidays;
    @Mock private EmployeeRepository employeeRepo;
    @Mock private NotificationService notifications;
    @Mock private AuditService audit;

    private LeaveYearChangeService service;
    private final UUID actor = UUID.randomUUID();
    private final UUID emp = UUID.randomUUID();
    private final LeaveType paid = LeaveType.builder().id(UUID.randomUUID()).code("PAID").name("Paid Leave").build();
    private final List<LeaveYearChange> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new LeaveYearChangeService(settings, settingsRepo, changeRepo, requestRepo, balanceRepo, balances, accrual,
                planRules, optionalHolidays, employeeRepo, notifications, audit, new ObjectMapper().findAndRegisterModules());
        when(settingsRepo.lockById(LeaveYearSettingsService.ROW_ID))
                .thenReturn(Optional.of(LeaveSettings.builder().id((short) 1).leaveYearStartMonth(1).build()));
        when(settings.lockReason()).thenReturn("Leave balances already exist");
        when(changeRepo.save(any())).thenAnswer(i -> {
            saved.add(i.getArgument(0));
            return i.getArgument(0);
        });
        List<Object[]> recipients = new ArrayList<>();
        recipients.add(new Object[] {emp, "Pavan Peer", "pavan@test"});
        recipients.add(new Object[] {UUID.randomUUID(), "Someone Else", "else@test"});
        when(employeeRepo.findActiveNoticeRecipients()).thenReturn(recipients);
    }

    @AfterEach
    void resetToJanuary() {
        LeaveYear.setStartMonth(1);
    }

    private void on(LocalDate today, LeaveYearCalendar cal) {
        when(balances.today()).thenReturn(today);
        when(settings.loadCalendar()).thenReturn(cal);
        LeaveYear.setCalendar(cal);
    }

    private LeaveRequest approved(LocalDate start, LocalDate end, String days) {
        return LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).startDate(start).endDate(end)
                .totalDays(new BigDecimal(days)).status("APPROVED").build();
    }

    private void approvedLeave(LeaveRequest... requests) {
        when(requestRepo.findAllInRange(eq(List.of("APPROVED")), any(), any())).thenReturn(List.of(requests));
    }

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private static LeaveAccrualService.MonthShare share(int month, String before, String after) {
        return new LeaveAccrualService.MonthShare(null, month, d(before), d(after));
    }

    // ── Options ──

    @Test
    void options_inDecember_offerApril2027ByStretchingThisYear_orApril2028ByStretchingNextYear() {
        on(LocalDate.of(2026, 12, 21), LeaveYearCalendar.of(1));
        LeaveYearChangeService.Options o = service.options(LeaveYearCalendar.of(1), LocalDate.of(2026, 12, 21), 4, false);
        assertNull(o.blockedReason());
        assertEquals(2, o.options().size());
        LeaveYearChangeService.Option first = o.options().get(0);
        assertEquals(LocalDate.of(2027, 4, 1), first.firstNewYearStart());
        assertEquals("FY 2027-28", first.firstNewYearLabel());
        assertEquals(2026, first.reshapedYear());
        assertEquals("2026", first.reshapedLabelBefore());
        assertEquals("Jan 2026 – Mar 2027", first.reshapedLabelAfter());
        assertEquals(LocalDate.of(2026, 12, 31), first.oldEnd());
        assertEquals(LocalDate.of(2027, 3, 31), first.newEnd());
        assertEquals(12, first.monthsBefore());
        assertEquals(15, first.monthsAfter());
        assertTrue(first.currentYear());
        LeaveYearChangeService.Option second = o.options().get(1);
        assertEquals(LocalDate.of(2028, 4, 1), second.firstNewYearStart());
        assertEquals("Jan 2027 – Mar 2028", second.reshapedLabelAfter());
        assertFalse(second.currentYear());
    }

    @Test
    void options_whenItIsTooLateToShrinkThisYear_onlyTheNextYearIsOffered() {
        // FY 2026-27 (Apr–Mar), 10 Feb 2027, to January: this year would have to end 31 Dec 2026, already past.
        LeaveYearCalendar april = LeaveYearCalendar.of(4);
        LeaveYearChangeService.Options o = service.options(april, LocalDate.of(2027, 2, 10), 1, false);
        assertEquals(1, o.options().size());
        LeaveYearChangeService.Option only = o.options().get(0);
        assertEquals(LocalDate.of(2028, 1, 1), only.firstNewYearStart());
        assertEquals("2028", only.firstNewYearLabel());
        assertEquals("Apr 2027 – Dec 2027", only.reshapedLabelAfter());
        assertEquals(9, only.monthsAfter());
    }

    @Test
    void options_areBlockedForTheSameMonth_andWhileAChangeIsWaiting() {
        assertNotNull(service.options(LeaveYearCalendar.of(1), LocalDate.of(2026, 12, 21), 1, false).blockedReason());
        when(changeRepo.findByStatusOrderByFromYearAsc(LeaveYearChange.APPLIED)).thenReturn(List.of(
                LeaveYearChange.builder().id(UUID.randomUUID()).fromYear(2027).startMonth(4).build()));
        LeaveYearChangeService.Options o = service.options(LeaveYearCalendar.of(1).with(2027, 4), LocalDate.of(2026, 12, 21), 7, false);
        assertTrue(o.blockedReason().contains("waiting"), o.blockedReason());
        assertTrue(o.options().isEmpty());
    }

    @Test
    void options_withoutBalances_saveTheMonthDirectly() {
        LeaveYearChangeService.Options o = service.options(LeaveYearCalendar.of(1), LocalDate.of(2026, 12, 21), 4, true);
        assertTrue(o.direct());
        assertTrue(o.options().isEmpty());
    }

    // ── Apply ──

    @Test
    void apply_stretch_movesApprovedLeaveIntoTheStretchedYear_includingLaterYearBoundaries() {
        on(LocalDate.of(2026, 12, 21), LeaveYearCalendar.of(1));
        LeaveRequest feb2027 = approved(LocalDate.of(2027, 2, 8), LocalDate.of(2027, 2, 10), "3");
        LeaveRequest overNewYear = approved(LocalDate.of(2026, 12, 30), LocalDate.of(2027, 1, 2), "4");
        LeaveRequest feb2028 = approved(LocalDate.of(2028, 2, 1), LocalDate.of(2028, 2, 1), "1");
        LeaveRequest june2027 = approved(LocalDate.of(2027, 6, 1), LocalDate.of(2027, 6, 2), "2"); // stays in 2027
        approvedLeave(feb2027, overNewYear, feb2028, june2027);

        LeaveYearChangeService.ChangeView view = service.apply(4, LocalDate.of(2027, 4, 1), "Align with the financial year", actor);

        verify(balances).moveOut(eq(emp), eq(paid), eq(2027), argThat(x -> x.compareTo(d("3")) == 0), any(), contains("Jan 2026 – Mar 2027"), eq(actor));
        verify(balances).moveIn(eq(emp), eq(paid), eq(2026), argThat(x -> x.compareTo(d("3")) == 0), any(), anyString(), eq(actor));
        // 30 Dec - 2 Jan: the two January days join 2026
        verify(balances).moveOut(eq(emp), eq(paid), eq(2027), argThat(x -> x.compareTo(d("2")) == 0), any(), anyString(), eq(actor));
        verify(balances).moveIn(eq(emp), eq(paid), eq(2026), argThat(x -> x.compareTo(d("2")) == 0), any(), anyString(), eq(actor));
        // February 2028 now belongs to FY 2027-28
        verify(balances).moveOut(eq(emp), eq(paid), eq(2028), argThat(x -> x.compareTo(d("1")) == 0), any(), anyString(), eq(actor));
        verify(balances).moveIn(eq(emp), eq(paid), eq(2027), argThat(x -> x.compareTo(d("1")) == 0), any(), anyString(), eq(actor));
        // June 2027 stays in 2027: three requests moved, nothing else
        verify(balances, times(3)).moveOut(any(), any(), anyInt(), any(), any(), anyString(), any());
        verify(balances, times(3)).moveIn(any(), any(), anyInt(), any(), any(), anyString(), any());
        verify(accrual, never()).applyRecredits(any()); // a stretch takes no credits back

        LeaveYearChange change = saved.get(0);
        assertEquals(2027, change.getFromYear());
        assertEquals(4, change.getStartMonth());
        assertEquals(1, change.getPreviousStartMonth());
        assertEquals(2026, change.getReshapedYear());
        assertEquals(LocalDate.of(2026, 12, 31), change.getOldEnd());
        assertEquals(LocalDate.of(2027, 3, 31), change.getNewEnd());
        assertEquals(LeaveYearChange.APPLIED, change.getStatus());
        assertTrue(change.getSummary().contains("\"approvedRequestsMoved\":3"), change.getSummary());
        assertTrue(view.canUndo());

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).send(eq(emp), eq(LeaveYearChangeService.NOTIFICATION_TYPE), eq("The leave year now runs April–March"),
                message.capture(), eq("/leave"));
        assertTrue(message.getValue().startsWith("2026 now runs 1 Jan 2026 – 31 Mar 2027 (15 months instead of 12), and leave years run "
                + "April–March from FY 2027-28 (1 Apr 2027)."), message.getValue());
        assertTrue(message.getValue().contains("your approved Paid Leave on 8 Feb 2027 – 10 Feb 2027 now counts in Jan 2026 – Mar 2027"),
                message.getValue());
        verify(notifications, times(2)).send(any(), eq(LeaveYearChangeService.NOTIFICATION_TYPE), anyString(), anyString(), eq("/leave"));
        verify(audit).log(eq(actor), eq(LeaveYearChangeService.AUDIT_APPLIED), isNull(), anyString(), contains("Align with the financial year"));
        // with no transaction running (a unit test) the new leave years apply at once
        assertEquals(15, LeaveYear.monthsIn(2026));
    }

    @Test
    void apply_shrink_movesLeaveOutOfTheShrunkYear_andTakesBackCreditsForItsLostMonths() {
        LeaveYearCalendar april = LeaveYearCalendar.of(4);
        on(LocalDate.of(2026, 12, 21), april);
        approvedLeave(approved(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 2), "2"));
        LeaveBalance fy2026 = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).year(2026)
                .totalDays(d("18")).usedDays(d("0")).build();
        // months 10–12 (Jan–Mar 2027) taken back; month 3 differs too, but that is not the change's business
        when(accrual.recredits(any(), isNull(), eq(LocalDate.of(2026, 4, 1)), eq(false))).thenReturn(List.of(
                new LeaveAccrualService.Recredit(fy2026, 2026, false, List.of(share(3, "1.5", "1.25"), share(10, "1.5", "0"),
                        share(11, "1.5", "0"), share(12, "1.5", "0")), d("-4.75"))));

        service.apply(1, LocalDate.of(2027, 1, 1), "Back to calendar years", actor);

        verify(balances).moveOut(eq(emp), eq(paid), eq(2026), argThat(x -> x.compareTo(d("2")) == 0), any(), anyString(), eq(actor));
        verify(balances).moveIn(eq(emp), eq(paid), eq(2027), argThat(x -> x.compareTo(d("2")) == 0), any(), anyString(), eq(actor));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Collection<LeaveAccrualService.Recredit>> applied = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(accrual).applyRecredits(applied.capture());
        LeaveAccrualService.Recredit r = applied.getValue().iterator().next();
        assertEquals(List.of(10, 11, 12), r.months().stream().map(LeaveAccrualService.MonthShare::month).toList());
        assertEquals(0, d("-4.5").compareTo(r.delta()));
        verify(accrual, never()).reconcile(any(), any(), anyBoolean());
        assertEquals(LocalDate.of(2026, 12, 31), saved.get(0).getNewEnd());
        assertEquals(LocalDate.of(2027, 3, 31), saved.get(0).getOldEnd());
    }

    @Test
    void apply_needsAReason_aDateOffered_andExistingBalances() {
        on(LocalDate.of(2026, 12, 21), LeaveYearCalendar.of(1));
        assertThrows(IllegalArgumentException.class, () -> service.apply(4, LocalDate.of(2027, 4, 1), " ", actor));
        assertThrows(IllegalArgumentException.class, () -> service.apply(4, LocalDate.of(2027, 5, 1), "FY", actor));
        when(settings.lockReason()).thenReturn(null);
        assertThrows(IllegalStateException.class, () -> service.apply(4, LocalDate.of(2027, 4, 1), "FY", actor));
        verify(changeRepo, never()).save(any());
        verifyNoInteractions(notifications);
    }

    // ── Preview ──

    @Test
    void preview_listsTheMovedLeave_creditChanges_andBalancesGoingBelowZero() {
        LeaveYearCalendar april = LeaveYearCalendar.of(4);
        on(LocalDate.of(2026, 12, 21), april);
        approvedLeave(approved(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 5), "5"));
        when(accrual.entitlementChanges(eq(2026), any(), any())).thenReturn(List.of(
                new LeaveAccrualService.EntitlementChange(emp, paid, d("18"), d("13.5"))));
        LeaveBalance fy2026 = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).year(2026)
                .totalDays(d("18")).usedDays(d("16")).build();
        when(balanceRepo.findByEmployeeUserIdInAndYearGreaterThanEqual(any(), eq(2026))).thenReturn(List.of(fy2026));
        when(accrual.recredits(any(), isNull(), any(), eq(false))).thenReturn(List.of(
                new LeaveAccrualService.Recredit(fy2026, 2026, false, List.of(share(10, "1.5", "0"), share(11, "1.5", "0"), share(12, "1.5", "0")), d("-4.5"))));

        when(accrual.project(emp, paid, 2027)).thenReturn(new LeaveAccrualService.Projection("MONTHLY", d("18"), null, null));

        LeaveYearChangeService.Preview p = service.preview(1, LocalDate.of(2027, 1, 1));

        assertEquals(1, p.approvedMoves().size());
        LeaveYearChangeService.MovedLeave m = p.approvedMoves().get(0);
        assertEquals("FY 2026-27", m.before().get(0).label());
        assertEquals("2027", m.after().get(0).label());
        LeaveYearChangeService.CreditChange c = p.creditChanges().get(0);
        assertEquals(0, d("13.5").compareTo(c.entitlementAfter()));
        assertEquals(0, d("13.5").compareTo(c.creditedAfter()));
        assertEquals(0, d("4.5").compareTo(p.credits().get(0).creditsTakenBack()));
        // FY 2026-27 (now Apr–Dec 2026): 18 − 16 = 2 left, 4.5 taken back, 5 days moved out → 2.5, not in debt.
        // 2027: 5 days moved in with nothing credited yet (−5), but 18 days still to come → not in debt either.
        assertTrue(p.leaveDebts().isEmpty(), p.leaveDebts().toString());
        assertEquals(2, p.employeesNotified());
        verify(balances, never()).moveOut(any(), any(), anyInt(), any(), any(), any(), any());
        verify(changeRepo, never()).save(any());
    }

    @Test
    void preview_aShrinkTakingBackCreditsAlreadyUsed_showsTheLeaveDebtPayrollWillReview() {
        on(LocalDate.of(2026, 12, 21), LeaveYearCalendar.of(4));
        LeaveBalance fy2026 = LeaveBalance.builder().id(UUID.randomUUID()).employeeUserId(emp).leaveType(paid).year(2026)
                .totalDays(d("18")).usedDays(d("17")).build();
        when(accrual.recredits(any(), isNull(), any(), eq(false))).thenReturn(List.of(
                new LeaveAccrualService.Recredit(fy2026, 2026, false, List.of(share(10, "1.5", "0"), share(11, "1.5", "0"), share(12, "1.5", "0")), d("-4.5"))));
        when(accrual.project(emp, paid, 2026)).thenReturn(new LeaveAccrualService.Projection("YEARLY", d("0"), null, null));

        LeaveYearChangeService.Preview p = service.preview(1, LocalDate.of(2027, 1, 1));

        assertEquals(1, p.leaveDebts().size());
        LeaveYearChangeService.LeaveDebt debt = p.leaveDebts().get(0);
        assertEquals("Apr 2026 – Dec 2026", debt.yearLabel());
        assertEquals(0, d("1").compareTo(debt.before()));
        assertEquals(0, d("-3.5").compareTo(debt.after()));
        assertEquals(0, d("3.5").compareTo(debt.debt()));
    }

    // ── Undo ──

    @Test
    void undo_beforeTheMovedDatesArrive_movesTheLeaveBack_andMarksTheChangeUndone() {
        LeaveYearCalendar stretched = LeaveYearCalendar.of(1).with(2027, 4);
        on(LocalDate.of(2026, 12, 22), stretched);
        LeaveYearChange change = LeaveYearChange.builder().id(UUID.randomUUID()).fromYear(2027).startMonth(4).previousStartMonth(1)
                .reshapedYear(2026).oldEnd(LocalDate.of(2026, 12, 31)).newEnd(LocalDate.of(2027, 3, 31))
                .status(LeaveYearChange.APPLIED).build();
        when(changeRepo.findById(change.getId())).thenReturn(Optional.of(change));
        when(changeRepo.findByStatusOrderByFromYearAsc(LeaveYearChange.APPLIED)).thenReturn(List.of(change));
        approvedLeave(approved(LocalDate.of(2027, 2, 8), LocalDate.of(2027, 2, 10), "3"));

        LeaveYearChangeService.ChangeView view = service.undo(change.getId(), actor);

        verify(balances).moveOut(eq(emp), eq(paid), eq(2026), argThat(x -> x.compareTo(d("3")) == 0), eq(change.getId()), anyString(), eq(actor));
        verify(balances).moveIn(eq(emp), eq(paid), eq(2027), argThat(x -> x.compareTo(d("3")) == 0), eq(change.getId()), anyString(), eq(actor));
        assertEquals(LeaveYearChange.UNDONE, change.getStatus());
        assertEquals(actor, change.getUndoneBy());
        assertFalse(view.canUndo());
        verify(audit).log(eq(actor), eq(LeaveYearChangeService.AUDIT_UNDONE), isNull(), anyString(), anyString());
        assertEquals(LocalDate.of(2026, 12, 31), LeaveYear.end(2026));
    }

    @Test
    void undo_isRefusedOnceTheMovedDatesHaveStarted() {
        on(LocalDate.of(2027, 1, 1), LeaveYearCalendar.of(1).with(2027, 4));
        LeaveYearChange change = LeaveYearChange.builder().id(UUID.randomUUID()).fromYear(2027).startMonth(4).previousStartMonth(1)
                .reshapedYear(2026).oldEnd(LocalDate.of(2026, 12, 31)).newEnd(LocalDate.of(2027, 3, 31))
                .status(LeaveYearChange.APPLIED).build();
        when(changeRepo.findById(change.getId())).thenReturn(Optional.of(change));
        when(changeRepo.findByStatusOrderByFromYearAsc(LeaveYearChange.APPLIED)).thenReturn(List.of(change));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.undo(change.getId(), actor));
        assertTrue(e.getMessage().contains("1 Jan 2027"), e.getMessage());
        assertEquals(LeaveYearChange.APPLIED, change.getStatus());
        verifyNoInteractions(notifications);
    }
}
