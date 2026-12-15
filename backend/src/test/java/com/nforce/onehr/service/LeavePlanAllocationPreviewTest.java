package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.LeavePlanDtos.AllocationPreview;
import com.nforce.onehr.dto.LeavePlanDtos.AllocationPreviewRequest;
import com.nforce.onehr.dto.LeavePlanDtos.BalanceChangeLine;
import com.nforce.onehr.entity.LeaveAccrualCredit;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeavePlan;
import com.nforce.onehr.entity.LeavePlanAllocation;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeavePlanAllocationRepository;
import com.nforce.onehr.repository.LeavePlanRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The assignment preview: what assigning a plan would do to balances, with nothing saved. */
@ExtendWith(MockitoExtension.class)
class LeavePlanAllocationPreviewTest {

    @Mock LeavePlanAllocationRepository allocationRepository;
    @Mock LeavePlanRepository planRepository;
    @Mock EmployeeRepository employeeRepository;
    @Mock UserRepository userRepository;
    @Mock LeavePlanRuleService planRuleService;
    @Mock LeaveAccrualService accrualService;
    @Mock AuditService auditService;
    @Mock AuditSnapshotSerializer auditSnapshot;
    @Mock NotificationService notificationService;

    LeavePlanAllocationService service;

    final UUID planId = UUID.randomUUID();
    final UUID emp = UUID.randomUUID();
    final UUID busy = UUID.randomUUID();
    final LeaveType casual = LeaveType.builder().id(UUID.randomUUID()).code("CL").name("Casual Leave").build();
    final LeaveType sick = LeaveType.builder().id(UUID.randomUUID()).code("SL").name("Sick Leave").build();
    final LeavePlanCatalog now = org.mockito.Mockito.mock(LeavePlanCatalog.class);
    final LeavePlanCatalog after = org.mockito.Mockito.mock(LeavePlanCatalog.class);

    @BeforeEach
    void setUp() {
        service = new LeavePlanAllocationService(allocationRepository, planRepository, employeeRepository, userRepository,
                planRuleService, accrualService, auditService, auditSnapshot, notificationService, new AttendanceProperties());
        lenient().when(planRepository.findById(planId)).thenReturn(Optional.of(LeavePlan.builder().id(planId).name("Senior Plan").build()));
        lenient().when(planRuleService.catalog(anyCollection())).thenReturn(now);
        lenient().when(planRuleService.catalogWith(anyCollection(), anyCollection())).thenReturn(after);
        lenient().when(employeeRepository.findNamesByUserIds(any())).thenReturn(List.<Object[]>of(new Object[] {emp, "Asha Rao"}));
        lenient().when(employeeRepository.findCodesByUserIds(any())).thenReturn(List.<Object[]>of(new Object[] {emp, "E001"}));
    }

    @Test
    void midMonthPastDate_keepsThatMonth_reCreditsLaterMonths_andSkipsEmployeesAlreadyAssigned() {
        LocalDate from = LocalDate.of(2026, 6, 15);
        lenient().when(allocationRepository.findOverlapping(eq(busy), eq(from), any(), any()))
                .thenReturn(List.of(LeavePlanAllocation.builder().employeeUserId(busy).planId(UUID.randomUUID())
                        .effectiveFrom(LocalDate.of(2026, 1, 1)).build()));
        LeaveBalance balance = LeaveBalance.builder().employeeUserId(emp).leaveType(casual).year(2026)
                .totalDays(new BigDecimal("12")).usedDays(new BigDecimal("10")).build();
        LeaveAccrualCredit jul = LeaveAccrualCredit.builder().year(2026).month(7).days(BigDecimal.ONE).build();
        when(accrualService.recredits(eq(after), argThat((Collection<UUID> ids) -> ids.equals(List.of(emp))), eq(from), eq(false)))
                .thenReturn(List.of(new LeaveAccrualService.Recredit(balance, 2026, false,
                        List.of(new LeaveAccrualService.MonthShare(jul, 7, BigDecimal.ONE, BigDecimal.ZERO)), new BigDecimal("-6"))));
        // Sick Leave is only in the new plan: the next run would credit it.
        when(accrualService.dueCredits(now, emp)).thenReturn(List.of());
        when(accrualService.dueCredits(after, emp)).thenReturn(List.of(new LeaveAccrualService.DueCredit(sick, 2026, new BigDecimal("3"))));

        AllocationPreview p = service.preview(new AllocationPreviewRequest(List.of(emp, busy), planId, from, null));

        assertTrue(p.pastDate());
        assertEquals("Jun 2026", p.keptMonth());
        assertEquals("Jul 2026", p.firstMonth());
        assertFalse(p.endsInPast());
        assertEquals(1, p.employeesSkipped());
        assertEquals(1, p.employeesPreviewed());
        assertEquals(1, p.employees().size());
        List<BalanceChangeLine> lines = p.employees().get(0).lines();
        assertEquals("Asha Rao", p.employees().get(0).fullName());
        BalanceChangeLine cl = lines.get(0);
        assertEquals("RECREDIT", cl.kind());
        assertEquals(0, new BigDecimal("6").compareTo(cl.creditedAfter()));
        assertEquals(0, new BigDecimal("2").compareTo(cl.leftBefore()));
        assertEquals(0, new BigDecimal("-4").compareTo(cl.leftAfter()), "credits taken back below what was used go negative");
        assertEquals("Jul 2026", cl.months().get(0).month());
        BalanceChangeLine sl = lines.get(1);
        assertEquals("NEXT_RUN", sl.kind());
        assertEquals(0, BigDecimal.ZERO.compareTo(sl.nextRunBefore()));
        assertEquals(0, new BigDecimal("3").compareTo(sl.nextRunAfter()));
        // Only a preview: nothing assigned, nothing re-credited.
        verify(allocationRepository, never()).save(any());
        verify(accrualService, never()).reconcile(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void firstOfTheMonth_startsThatMonth_andAPastUntilIsFlagged() {
        AllocationPreview p = service.preview(new AllocationPreviewRequest(List.of(emp), planId,
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 4, 30)));
        assertNull(p.keptMonth());
        assertEquals("Mar 2026", p.firstMonth());
        assertTrue(p.endsInPast());
        assertTrue(p.employees().isEmpty());
    }

    @Test
    void nextRunLines_onlyWhereTheNewPlanCreditsDifferently() {
        List<BalanceChangeLine> lines = LeavePlanAllocationService.nextRunLines(
                List.of(new LeaveAccrualService.DueCredit(casual, 2026, BigDecimal.ONE),
                        new LeaveAccrualService.DueCredit(sick, 2026, BigDecimal.ONE)),
                List.of(new LeaveAccrualService.DueCredit(casual, 2026, BigDecimal.ONE)));
        assertEquals(1, lines.size());
        assertEquals("Sick Leave", lines.get(0).leaveTypeName());
        assertEquals(0, BigDecimal.ZERO.compareTo(lines.get(0).nextRunAfter()));
    }
}
