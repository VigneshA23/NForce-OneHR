package com.nforce.onehr.service;

import com.nforce.onehr.dto.bench.BenchStatusRequest;
import com.nforce.onehr.dto.bench.BenchStatusResponse;
import com.nforce.onehr.dto.bench.EndBenchRequest;
import com.nforce.onehr.dto.bench.TeamBenchResponse;
import com.nforce.onehr.entity.BenchCloseReason;
import com.nforce.onehr.entity.BenchReasonCode;
import com.nforce.onehr.entity.BenchStatus;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Project;
import com.nforce.onehr.entity.ProjectAllocation;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.BenchStatusRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ProjectAllocationRepository;
import com.nforce.onehr.repository.ProjectRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * US-A01: marking/ending bench status is validated, defaulted and audited. US-A02: the team read
 * only ever loads bench rows for the caller's own direct reports (never HR-wide), and "last
 * project" comes from the employee's latest-ending allocation.
 */
@ExtendWith(MockitoExtension.class)
class BenchStatusServiceTest {

    private static final String ACTOR_EMAIL = "hr@test.com";

    @Mock private BenchStatusRepository benchRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private ProjectAllocationRepository allocationRepository;
    @Mock private ProjectRepository projectRepository;
    @Mock private DirectReportScopeService directReportScopeService;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer snapshotSerializer;
    @Mock private BenchAgingService agingService;
    @Mock private NotificationService notificationService;

    private BenchStatusService service;

    private final UUID actorId = UUID.randomUUID();
    private final UUID employeeId = UUID.randomUUID();
    private Employee employee;

    @BeforeEach
    void setUp() {
        service = new BenchStatusService(benchRepository, employeeRepository, userRepository, allocationRepository,
                projectRepository, directReportScopeService, auditService, snapshotSerializer, agingService, notificationService);
        User actor = new User();
        actor.setId(actorId);
        employee = Employee.builder().userId(employeeId).fullName("Asha Rao").build();
        lenient().when(userRepository.findByEmail(ACTOR_EMAIL)).thenReturn(Optional.of(actor));
        lenient().when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee));
        lenient().when(snapshotSerializer.toJson(any())).thenReturn("{}");
        lenient().when(benchRepository.save(any())).thenAnswer(inv -> {
            BenchStatus b = inv.getArgument(0);
            if (b.getId() == null) b.setId(UUID.randomUUID());
            return b;
        });
    }

    private BenchStatusRequest request(LocalDate startDate) {
        BenchStatusRequest req = new BenchStatusRequest();
        req.setEmployeeId(employeeId);
        req.setReasonCode(BenchReasonCode.PROJECT_ENDED);
        req.setStartDate(startDate);
        return req;
    }

    // ---- US-A01 ----

    @Test
    void start_defaultsStartDateToToday_andAudits() {
        BenchStatusResponse res = service.start(ACTOR_EMAIL, request(null));

        assertEquals(LocalDate.now(), res.getStartDate());
        assertEquals(BenchReasonCode.PROJECT_ENDED, res.getReasonCode());
        assertTrue(res.isActive());
        verify(auditService).log(eq(actorId), eq("BENCH_STATUS_CHANGE"), eq(employeeId), isNull(), eq("{}"));
    }

    @Test
    void start_tellsTheEmployee() {
        service.start(ACTOR_EMAIL, request(null));
        verify(notificationService, times(1)).send(eq(employeeId), eq("BENCH_STARTED"), any(), any(), eq("/bench-opportunities"));
    }

    @Test
    void start_keepsAnExplicitStartDate() {
        LocalDate explicit = LocalDate.of(2026, 9, 1);
        assertEquals(explicit, service.start(ACTOR_EMAIL, request(explicit)).getStartDate());
    }

    @Test
    void start_rejectsADateBeforeTheEmployeeJoined() {
        employee.setJoiningDate(LocalDate.of(2026, 12, 24));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.start(ACTOR_EMAIL, request(LocalDate.of(2026, 12, 23))));

        assertEquals("Bench cannot start before the employee's date of joining (24 Dec 2026)", e.getMessage());
        verify(benchRepository, never()).save(any());
        verifyNoInteractions(auditService, notificationService);
    }

    @Test
    void start_acceptsTheJoiningDateItself() {
        LocalDate joined = LocalDate.of(2026, 12, 24);
        employee.setJoiningDate(joined);

        assertEquals(joined, service.start(ACTOR_EMAIL, request(joined)).getStartDate());
    }

    @Test
    void start_withoutADate_isRejectedForSomeoneWhoHasNotJoinedYet() {
        employee.setJoiningDate(LocalDate.now().plusDays(5));

        assertThrows(IllegalArgumentException.class, () -> service.start(ACTOR_EMAIL, request(null)));
    }

    @Test
    void start_checksTheThresholdNotificationImmediately() {
        // ONEHR-729: a back-dated mark must not wait for the nightly job to notify the manager.
        service.start(ACTOR_EMAIL, request(LocalDate.now().minusDays(40)));

        verify(agingService).notifyThresholdCrossings(argThat(l -> l.size() == 1
                && l.get(0).getEmployeeUserId().equals(employeeId)), eq(LocalDate.now()));
    }

    @Test
    void start_rejectsAnEmployeeAlreadyOnBench() {
        when(benchRepository.existsByEmployeeUserIdAndActiveTrue(employeeId)).thenReturn(true);

        assertThrows(IllegalStateException.class, () -> service.start(ACTOR_EMAIL, request(null)));
        verify(benchRepository, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void start_rejectsAnUnknownEmployee() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> service.start(ACTOR_EMAIL, request(null)));
    }

    @Test
    void end_closesTheEpisodeAndAuditsBeforeAndAfter() {
        BenchStatus bench = activeBench(employeeId, LocalDate.now().minusDays(10));
        when(benchRepository.findById(bench.getId())).thenReturn(Optional.of(bench));
        when(snapshotSerializer.toJson(any())).thenReturn("before", "after");

        EndBenchRequest req = new EndBenchRequest();
        req.setCloseReason(BenchCloseReason.RETURNED_TO_ACTIVE);

        BenchStatusResponse res = service.end(ACTOR_EMAIL, bench.getId(), req);

        assertFalse(res.isActive());
        assertEquals(LocalDate.now(), res.getEndDate());
        assertEquals(BenchCloseReason.RETURNED_TO_ACTIVE, res.getCloseReason());
        verify(auditService).log(actorId, "BENCH_STATUS_CHANGE", employeeId, "before", "after");
    }

    @Test
    void end_rejectsAnEndDateBeforeTheStartDate() {
        BenchStatus bench = activeBench(employeeId, LocalDate.of(2026, 9, 10));
        when(benchRepository.findById(bench.getId())).thenReturn(Optional.of(bench));
        EndBenchRequest req = new EndBenchRequest();
        req.setEndDate(LocalDate.of(2026, 9, 1));
        req.setCloseReason(BenchCloseReason.OTHER);
        req.setCloseNote("n/a");

        assertThrows(IllegalArgumentException.class, () -> service.end(ACTOR_EMAIL, bench.getId(), req));
    }

    // ---- US-A06 ----

    @Test
    void end_withoutAllocationOrReason_isRejected() {
        BenchStatus bench = activeBench(employeeId, LocalDate.of(2026, 9, 1));
        when(benchRepository.findById(bench.getId())).thenReturn(Optional.of(bench));

        assertThrows(IllegalArgumentException.class, () -> service.end(ACTOR_EMAIL, bench.getId(), new EndBenchRequest()));
        assertTrue(bench.isActive());
        verifyNoInteractions(auditService);
    }

    @Test
    void end_withAnAllocation_linksItAndNeedsNoReason() {
        BenchStatus bench = activeBench(employeeId, LocalDate.now().minusDays(5));
        UUID allocationId = UUID.randomUUID();
        when(benchRepository.findById(bench.getId())).thenReturn(Optional.of(bench));
        when(allocationRepository.findById(allocationId)).thenReturn(Optional.of(
                ProjectAllocation.builder().id(allocationId).employeeUserId(employeeId).build()));
        EndBenchRequest req = new EndBenchRequest();
        req.setAllocationId(allocationId);

        BenchStatusResponse res = service.end(ACTOR_EMAIL, bench.getId(), req);

        assertFalse(res.isActive());
        assertEquals(allocationId, res.getAllocationId());
        assertNull(res.getCloseReason());
    }

    @Test
    void end_rejectsAnAllocationThatBelongsToSomeoneElse() {
        BenchStatus bench = activeBench(employeeId, LocalDate.now().minusDays(5));
        UUID allocationId = UUID.randomUUID();
        when(benchRepository.findById(bench.getId())).thenReturn(Optional.of(bench));
        when(allocationRepository.findById(allocationId)).thenReturn(Optional.of(
                ProjectAllocation.builder().id(allocationId).employeeUserId(UUID.randomUUID()).build()));
        EndBenchRequest req = new EndBenchRequest();
        req.setAllocationId(allocationId);

        assertThrows(IllegalArgumentException.class, () -> service.end(ACTOR_EMAIL, bench.getId(), req));
        assertTrue(bench.isActive());
    }

    @Test
    void end_rejectsAnUnknownAllocation() {
        BenchStatus bench = activeBench(employeeId, LocalDate.now().minusDays(5));
        UUID allocationId = UUID.randomUUID();
        when(benchRepository.findById(bench.getId())).thenReturn(Optional.of(bench));
        when(allocationRepository.findById(allocationId)).thenReturn(Optional.empty());
        EndBenchRequest req = new EndBenchRequest();
        req.setAllocationId(allocationId);

        assertThrows(NoSuchElementException.class, () -> service.end(ACTOR_EMAIL, bench.getId(), req));
    }

    @Test
    void endForAllocation_clampsABackdatedEndToTheBenchStart_andAudits() {
        LocalDate benchStart = LocalDate.now().minusDays(3);
        BenchStatus bench = activeBench(employeeId, benchStart);
        UUID allocationId = UUID.randomUUID();
        when(benchRepository.findByEmployeeUserIdAndActiveTrue(employeeId)).thenReturn(Optional.of(bench));
        when(allocationRepository.findById(allocationId)).thenReturn(Optional.of(
                ProjectAllocation.builder().id(allocationId).employeeUserId(employeeId).build()));

        BenchStatusResponse res = service.endForAllocation(actorId, employeeId, allocationId, benchStart.minusDays(10));

        assertEquals(benchStart, res.getEndDate());
        verify(auditService).log(eq(actorId), eq("BENCH_STATUS_CHANGE"), eq(employeeId), any(), any());
    }

    @Test
    void endIfAllocated_leavesBenchOpenForAnAllocationThatIsAlreadyOver() {
        BenchStatus bench = activeBench(employeeId, LocalDate.now().minusDays(30));
        when(benchRepository.findByEmployeeUserIdAndActiveTrue(employeeId)).thenReturn(Optional.of(bench));

        assertFalse(service.endIfAllocated(actorId, ProjectAllocation.builder().id(UUID.randomUUID())
                .employeeUserId(employeeId).startDate(LocalDate.now().minusDays(20))
                .endDate(LocalDate.now().minusDays(1)).build()));

        assertTrue(bench.isActive());
    }

    @Test
    void endForAllocation_failsWhenTheEmployeeIsNotOnBench() {
        when(benchRepository.findByEmployeeUserIdAndActiveTrue(employeeId)).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class,
                () -> service.endForAllocation(actorId, employeeId, UUID.randomUUID(), LocalDate.now()));
    }

    @Test
    void end_rejectsAnAlreadyEndedEpisode() {
        BenchStatus bench = activeBench(employeeId, LocalDate.of(2026, 9, 1));
        bench.setActive(false);
        bench.setEndDate(LocalDate.of(2026, 9, 5));
        when(benchRepository.findById(bench.getId())).thenReturn(Optional.of(bench));

        assertThrows(IllegalStateException.class, () -> service.end(ACTOR_EMAIL, bench.getId(), null));
        verifyNoInteractions(auditService);
    }

    @Test
    void end_closeReasonOther_needsANote() {
        BenchStatus bench = activeBench(employeeId, LocalDate.of(2026, 9, 1));
        when(benchRepository.findById(bench.getId())).thenReturn(Optional.of(bench));
        EndBenchRequest req = new EndBenchRequest();
        req.setCloseReason(BenchCloseReason.OTHER);
        req.setCloseNote("   ");

        assertThrows(IllegalArgumentException.class, () -> service.end(ACTOR_EMAIL, bench.getId(), req));
        assertTrue(bench.isActive());
        verifyNoInteractions(auditService);
    }

    @Test
    void end_recordsTheNoteAndDurationInTheAuditSnapshot() {
        BenchStatus bench = activeBench(employeeId, LocalDate.now().minusDays(10));
        when(benchRepository.findById(bench.getId())).thenReturn(Optional.of(bench));
        when(snapshotSerializer.toJson(any())).thenReturn("before", "after");
        EndBenchRequest req = new EndBenchRequest();
        req.setCloseReason(BenchCloseReason.OTHER);
        req.setCloseNote("Moved to a client site");

        BenchStatusResponse res = service.end(ACTOR_EMAIL, bench.getId(), req);

        org.mockito.ArgumentCaptor<java.util.Map<String, Object>> fields = org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        verify(snapshotSerializer, times(2)).toJson(fields.capture());
        java.util.Map<String, Object> after = fields.getAllValues().get(1);
        assertEquals("Moved to a client site", after.get("closeNote"));
        assertEquals(10L, after.get("durationDays"));
        assertEquals("Moved to a client site", res.getCloseNote());
        assertEquals(10L, res.getDurationDays());
    }

    @Test
    void history_listsEndedEpisodesWithDuration() {
        BenchStatus ended = activeBench(employeeId, LocalDate.of(2026, 10, 20));
        ended.setActive(false);
        ended.setEndDate(LocalDate.of(2026, 11, 25));
        ended.setCloseReason(BenchCloseReason.RESIGNED);
        ended.setCloseNote("Notice served");
        when(benchRepository.findByActiveFalseOrderByEndDateDescStartDateDesc()).thenReturn(List.of(ended));
        when(employeeRepository.findAllById(any())).thenReturn(List.of(employee));

        var rows = service.history();

        assertEquals(1, rows.size());
        assertEquals(36L, rows.get(0).durationDays());
        assertEquals(BenchCloseReason.RESIGNED, rows.get(0).closeReason());
        assertEquals("Notice served", rows.get(0).closeNote());
    }

    @Test
    void history_isEmptyWhenNothingHasEnded() {
        when(benchRepository.findByActiveFalseOrderByEndDateDescStartDateDesc()).thenReturn(List.of());

        assertTrue(service.history().isEmpty());
    }

    // ---- US-A02 ----

    @Test
    void teamBench_isEmptyWithoutDirectReports_andLoadsNoBenchRows() {
        when(directReportScopeService.directReportIds(ACTOR_EMAIL)).thenReturn(Set.of());

        assertTrue(service.teamBench(ACTOR_EMAIL).isEmpty());
        verifyNoInteractions(benchRepository);
    }

    @Test
    void teamBench_queriesOnlyTheCallersDirectReports() {
        UUID reportId = UUID.randomUUID();
        when(directReportScopeService.directReportIds(ACTOR_EMAIL)).thenReturn(Set.of(reportId));
        when(benchRepository.findActiveForActiveEmployeesIn(Set.of(reportId))).thenReturn(List.of());

        assertTrue(service.teamBench(ACTOR_EMAIL).isEmpty());
        verify(benchRepository).findActiveForActiveEmployeesIn(Set.of(reportId));
    }

    @Test
    void teamBench_showsReasonDaysAndLastProject_longestOnBenchFirst() {
        UUID shortId = UUID.randomUUID();
        UUID longId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        when(directReportScopeService.directReportIds(ACTOR_EMAIL)).thenReturn(Set.of(shortId, longId));
        when(benchRepository.findActiveForActiveEmployeesIn(any())).thenReturn(List.of(
                activeBench(shortId, LocalDate.now().minusDays(3)),
                activeBench(longId, LocalDate.now().minusDays(40))));
        when(employeeRepository.findAllById(any())).thenReturn(List.of(
                Employee.builder().userId(shortId).fullName("Short").build(),
                Employee.builder().userId(longId).fullName("Long").build()));
        when(allocationRepository.findLatestEndingForEmployees(any())).thenReturn(List.of(
                ProjectAllocation.builder().employeeUserId(longId).projectId(projectId).build()));
        when(projectRepository.findAllById(any())).thenReturn(List.of(
                Project.builder().id(projectId).name("Apollo").build()));

        List<TeamBenchResponse> rows = service.teamBench(ACTOR_EMAIL);

        assertEquals(2, rows.size());
        assertEquals("Long", rows.get(0).getEmployeeName());
        assertEquals(40, rows.get(0).getDaysOnBench());
        assertEquals("Apollo", rows.get(0).getLastProject());
        assertEquals(BenchReasonCode.PROJECT_ENDED, rows.get(0).getReasonCode());
        assertEquals("Short", rows.get(1).getEmployeeName());
        assertNull(rows.get(1).getLastProject());
    }

    private BenchStatus activeBench(UUID forEmployee, LocalDate start) {
        return BenchStatus.builder()
                .id(UUID.randomUUID())
                .employeeUserId(forEmployee)
                .reasonCode(BenchReasonCode.PROJECT_ENDED)
                .startDate(start)
                .build();
    }

    // ---- ONEHR-1170: going on bench takes the employee off their projects ----

    @Test
    void start_releasesRunningAllocationsAndDeletesOnesNotBegun() {
        LocalDate today = LocalDate.now();
        ProjectAllocation running = ProjectAllocation.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .projectId(UUID.randomUUID()).capacityPercent(50).startDate(today.minusDays(30)).endDate(today.plusDays(30)).build();
        ProjectAllocation upcoming = ProjectAllocation.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .projectId(UUID.randomUUID()).capacityPercent(50).startDate(today.plusDays(5)).endDate(today.plusDays(30)).build();
        ProjectAllocation startingToday = ProjectAllocation.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .projectId(UUID.randomUUID()).capacityPercent(10).startDate(today).endDate(today.plusDays(30)).build();
        when(allocationRepository.findByEmployeeUserIdIn(List.of(employeeId))).thenReturn(List.of(running, upcoming, startingToday));

        service.start(ACTOR_EMAIL, request(today));

        assertEquals(today.minusDays(1), running.getActualEndDate());
        verify(allocationRepository).save(running);
        verify(allocationRepository).delete(upcoming);
        verify(allocationRepository).delete(startingToday);
    }
}
