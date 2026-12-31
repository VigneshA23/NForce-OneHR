package com.nforce.onehr.service;

import com.nforce.onehr.dto.probation.ProbationDtos.*;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ProbationEvent;
import com.nforce.onehr.entity.ProbationSettings;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProbationServiceTest {

    @Mock ProbationSettingsRepository settingsRepository;
    @Mock ProbationEventRepository eventRepository;
    @Mock EmployeeRepository employeeRepository;
    @Mock EmployeeManagerHistoryRepository historyRepository;
    @Mock UserRepository userRepository;
    @Mock EffectivePermissionService permissionService;
    @Mock NotificationService notificationService;
    @Mock AuditService auditService;
    @Mock AuditSnapshotSerializer auditSnapshot;
    @Mock ApplicationEventPublisher eventPublisher;
    @InjectMocks ProbationService service;

    private ProbationSettings settings;
    private final UUID actorId = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.now();

    @BeforeEach
    void setUp() {
        settings = ProbationSettings.builder().defaultMonths(6).internMonths(3).maxExtensions(1).reminderDaysBefore(15).build();
        lenient().when(settingsRepository.findById(ProbationSettings.SINGLETON_ID)).thenReturn(Optional.of(settings));
        User actor = User.builder().id(actorId).email("hr@x.com").build();
        lenient().when(userRepository.findByEmail("hr@x.com")).thenReturn(Optional.of(actor));
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(any())).thenReturn(Optional.empty());
        lenient().when(eventRepository.findByEmployeeUserIdOrderByCreatedAtDesc(any())).thenReturn(List.of());
    }

    private Employee emp(LocalDate joining, String type) {
        Employee e = Employee.builder().userId(UUID.randomUUID()).fullName("Asha Rao").joiningDate(joining).employmentType(type).build();
        lenient().when(employeeRepository.findById(e.getUserId())).thenReturn(Optional.of(e));
        return e;
    }

    // ── Defaults ──

    @Test
    void defaultEndDateIsTheDayBeforeJoiningPlusMonths() {
        assertEquals(LocalDate.of(2026, 6, 30), ProbationService.defaultEndDate(settings, LocalDate.of(2026, 1, 1), "FULL_TIME"));
        assertEquals(LocalDate.of(2026, 3, 31), ProbationService.defaultEndDate(settings, LocalDate.of(2026, 1, 1), "INTERN"));
    }

    @Test
    void noDefaultWhenDisabledOrZeroMonths() {
        settings.setContractMonths(0);
        assertNull(ProbationService.defaultEndDate(settings, LocalDate.of(2026, 1, 1), "CONTRACT"));
        settings.setEnabled(false);
        assertNull(ProbationService.defaultEndDate(settings, LocalDate.of(2026, 1, 1), "FULL_TIME"));
    }

    @Test
    void applyOnCreateUsesExplicitDateThenNoProbationThenDefault() {
        Employee e = emp(LocalDate.of(2026, 1, 1), "FULL_TIME");
        service.applyOnCreate(e, null, null);
        assertEquals(LocalDate.of(2026, 6, 30), e.getProbationEndDate());
        service.applyOnCreate(e, LocalDate.of(2026, 3, 31), null);
        assertEquals(LocalDate.of(2026, 3, 31), e.getProbationEndDate());
        service.applyOnCreate(e, LocalDate.of(2026, 3, 31), true);
        assertNull(e.getProbationEndDate());
    }

    @Test
    void applyOnCreateRejectsEndBeforeJoining() {
        Employee e = emp(LocalDate.of(2026, 1, 10), "FULL_TIME");
        assertThrows(IllegalArgumentException.class, () -> service.applyOnCreate(e, LocalDate.of(2026, 1, 9), null));
    }

    // ── Status ──

    @Test
    void statusReadsTheDatesLikeLeaveAndExitDo() {
        Employee e = emp(TODAY.minusMonths(2), "FULL_TIME");
        assertEquals(ProbationService.Status.NOT_APPLICABLE, ProbationService.status(e, TODAY));
        e.setProbationEndDate(TODAY.plusDays(10));
        assertEquals(ProbationService.Status.ON_PROBATION, ProbationService.status(e, TODAY));
        e.setProbationExtensionCount(1);
        assertEquals(ProbationService.Status.EXTENDED, ProbationService.status(e, TODAY));
        e.setProbationEndDate(TODAY.minusDays(1));
        assertEquals(ProbationService.Status.OVERDUE, ProbationService.status(e, TODAY));
        e.setConfirmationDate(TODAY);
        assertEquals(ProbationService.Status.CONFIRMED, ProbationService.status(e, TODAY));
    }

    // ── HR list ──

    @Test
    void onProbationListMatchesItsCountAndLeavesOverdueToConfirmationPending() {
        Employee running = emp(TODAY.minusMonths(1), "FULL_TIME");
        running.setProbationEndDate(TODAY.plusMonths(5));
        Employee overdue = emp(TODAY.minusMonths(7), "FULL_TIME");
        overdue.setProbationEndDate(TODAY.minusDays(3));
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of(running, overdue));

        ListResponse active = service.list("ACTIVE");

        assertEquals(1, active.stats().onProbation());
        assertEquals(List.of(running.getUserId()), active.rows().stream().map(ProbationRow::userId).toList());
        assertEquals(List.of(overdue.getUserId()), service.list("OVERDUE").rows().stream().map(ProbationRow::userId).toList());
    }

    @Test
    void listNamesTheManagerOfSomeoneWithNoProbationOnFile() {
        Employee manager = emp(TODAY.minusYears(2), "FULL_TIME");
        manager.setFullName("Ramesh A");
        Employee report = emp(TODAY.minusMonths(1), "FULL_TIME");
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of(manager, report));
        when(historyRepository.findByEffectiveToIsNull()).thenReturn(List.of(com.nforce.onehr.entity.EmployeeManagerHistory
                .builder().employeeUserId(report.getUserId()).managerUserId(manager.getUserId()).build()));

        ProbationRow row = service.list("NOT_SET").rows().stream()
                .filter(r -> r.userId().equals(report.getUserId())).findFirst().orElseThrow();

        assertEquals("Ramesh A", row.managerName());
    }

    // ── Joining date change ──

    @Test
    void defaultEndDateFollowsAJoiningDateChange() {
        Employee e = emp(LocalDate.of(2026, 1, 1), "FULL_TIME");
        e.setProbationEndDate(LocalDate.of(2026, 6, 30));
        e.setJoiningDate(LocalDate.of(2026, 2, 1));
        service.onJoiningDateChanged(e, LocalDate.of(2026, 1, 1), actorId);
        assertEquals(LocalDate.of(2026, 7, 31), e.getProbationEndDate());
    }

    @Test
    void handSetEndDateIsKeptOnJoiningDateChange() {
        Employee e = emp(LocalDate.of(2026, 1, 1), "FULL_TIME");
        e.setProbationEndDate(LocalDate.of(2026, 9, 30));
        e.setJoiningDate(LocalDate.of(2026, 2, 1));
        service.onJoiningDateChanged(e, LocalDate.of(2026, 1, 1), actorId);
        assertEquals(LocalDate.of(2026, 9, 30), e.getProbationEndDate());
    }

    // ── Actions ──

    @Test
    void extendMovesTheEndDateCountsAndRecordsTheReason() {
        Employee e = emp(TODAY.minusMonths(5), "FULL_TIME");
        e.setProbationEndDate(TODAY.plusDays(5));
        service.extend(e.getUserId(), new ExtendRequest(TODAY.plusDays(65), "Needs more time on module X"), "hr@x.com");
        assertEquals(TODAY.plusDays(65), e.getProbationEndDate());
        assertEquals(1, e.getProbationExtensionCount());
        ArgumentCaptor<ProbationEvent> ev = ArgumentCaptor.forClass(ProbationEvent.class);
        verify(eventRepository).save(ev.capture());
        assertEquals(ProbationEvent.EXTENDED, ev.getValue().getEvent());
        assertEquals("Needs more time on module X", ev.getValue().getNote());
        verify(notificationService).send(eq(e.getUserId()), eq("PROBATION_EXTENDED"), any(), any(), any());
    }

    @Test
    void extensionReasonIsSharedWithTheEmployeeButNotTheirManager() {
        Employee e = emp(TODAY.minusMonths(5), "FULL_TIME");
        e.setProbationEndDate(TODAY.plusDays(5));
        UUID managerId = UUID.randomUUID();
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(e.getUserId())).thenReturn(Optional.of(
                com.nforce.onehr.entity.EmployeeManagerHistory.builder().employeeUserId(e.getUserId()).managerUserId(managerId).build()));

        service.extend(e.getUserId(), new ExtendRequest(TODAY.plusDays(65), "Needs more time on module X"), "hr@x.com");

        verify(notificationService).send(eq(e.getUserId()), eq("PROBATION_EXTENDED"), any(), contains("Reason: Needs more time on module X"), any());
        verify(notificationService).send(eq(managerId), eq("PROBATION_EXTENDED"), any(), argThat((String m) -> !m.contains("module X")), any());
    }

    @Test
    void extendRespectsTheCapAndMustMoveForward() {
        Employee e = emp(TODAY.minusMonths(5), "FULL_TIME");
        e.setProbationEndDate(TODAY.plusDays(5));
        assertThrows(IllegalArgumentException.class,
                () -> service.extend(e.getUserId(), new ExtendRequest(TODAY.plusDays(5), "r"), "hr@x.com"));
        e.setProbationExtensionCount(1);
        assertThrows(IllegalStateException.class,
                () -> service.extend(e.getUserId(), new ExtendRequest(TODAY.plusDays(40), "r"), "hr@x.com"));
    }

    @Test
    void confirmSetsTheConfirmationDateAndLocksFurtherChanges() {
        Employee e = emp(TODAY.minusMonths(6), "FULL_TIME");
        e.setProbationEndDate(TODAY.minusDays(1));
        service.confirm(e.getUserId(), new ConfirmRequest(TODAY, "Great work"), "hr@x.com");
        assertEquals(TODAY, e.getConfirmationDate());
        assertThrows(IllegalStateException.class,
                () -> service.setEndDate(e.getUserId(), new SetRequest(TODAY.plusDays(30), null), "hr@x.com"));
    }

    @Test
    void setEndDateToNullRemovesProbation() {
        Employee e = emp(TODAY.minusMonths(1), "FULL_TIME");
        e.setProbationEndDate(TODAY.plusMonths(5));
        service.setEndDate(e.getUserId(), new SetRequest(null, "Lateral hire"), "hr@x.com");
        assertNull(e.getProbationEndDate());
        ArgumentCaptor<ProbationEvent> ev = ArgumentCaptor.forClass(ProbationEvent.class);
        verify(eventRepository).save(ev.capture());
        assertEquals(ProbationEvent.REMOVED, ev.getValue().getEvent());
    }

    // ── Daily job ──

    @Test
    void dailyJobRemindsOncePerEndDate() {
        Employee e = emp(TODAY.minusMonths(6), "FULL_TIME");
        e.setProbationEndDate(TODAY.plusDays(10));
        UUID hr = UUID.randomUUID();
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of(e));
        when(permissionService.activeUserIdsWithAuthority("employees", "EDIT", "ALL")).thenReturn(Set.of(hr));
        assertEquals(1, service.runDaily(TODAY));
        assertEquals(0, service.runDaily(TODAY));
        verify(notificationService, times(1)).send(eq(hr), eq("PROBATION_ENDING"), any(), any(), any());
    }

    @Test
    void dailyJobAutoConfirmsWhenEnabled() {
        settings.setAutoConfirm(true);
        Employee e = emp(TODAY.minusMonths(6), "FULL_TIME");
        e.setProbationEndDate(TODAY.minusDays(2));
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of(e));
        when(permissionService.activeUserIdsWithAuthority(any(), any(), any())).thenReturn(Set.of());
        service.runDaily(TODAY);
        assertEquals(TODAY.minusDays(1), e.getConfirmationDate());
    }

    @Test
    void dailyJobFlagsOverdueWithoutConfirmingByDefault() {
        Employee e = emp(TODAY.minusMonths(6), "FULL_TIME");
        e.setProbationEndDate(TODAY.minusDays(2));
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of(e));
        when(permissionService.activeUserIdsWithAuthority(any(), any(), any())).thenReturn(Set.of(UUID.randomUUID()));
        service.runDaily(TODAY);
        assertNull(e.getConfirmationDate());
        assertEquals(e.getProbationEndDate(), e.getProbationDueNotifiedFor());
        verify(notificationService).send(any(), eq("PROBATION_OVERDUE"), any(), any(), any());
    }
}
