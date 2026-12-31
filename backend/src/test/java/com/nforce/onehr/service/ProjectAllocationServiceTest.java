package com.nforce.onehr.service;

import com.nforce.onehr.dto.allocation.BulkAllocationResponse;
import com.nforce.onehr.dto.allocation.BulkProjectAllocationRequest;
import com.nforce.onehr.dto.allocation.EmployeeCapacityResponse;
import com.nforce.onehr.dto.allocation.ProjectAllocationRequest;
import com.nforce.onehr.dto.allocation.ProjectAllocationResponse;
import com.nforce.onehr.dto.allocation.ProjectAllocationUpdateRequest;
import com.nforce.onehr.dto.allocation.UtilizationReportPoint;
import com.nforce.onehr.entity.BenchReasonCode;
import com.nforce.onehr.entity.BenchStatus;
import com.nforce.onehr.entity.Department;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.entity.Project;
import com.nforce.onehr.entity.ProjectAllocation;
import com.nforce.onehr.entity.ProjectStatus;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.BenchStatusRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ExitCaseRepository;
import com.nforce.onehr.repository.ProjectAllocationRepository;
import com.nforce.onehr.repository.ProjectRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

/**
 * US-B04 (single allocate) / US-B06 (capacity validation) / US-B10 (bulk allocate): verifies both
 * entry points share the same validation (no inactive project, no inverted dates, no over-100%
 * capacity) and that a bulk request isolates one employee's failure from the rest.
 *
 * <p>US-B05/US-B13 (capacityView): verifies the department/project filters combine with AND, and
 * that a Manager's visibility (sourced from {@link DirectReportScopeService}, the same hierarchy
 * query behind Leave approvals) is never widened by either filter — only narrowed.
 */
@ExtendWith(MockitoExtension.class)
class ProjectAllocationServiceTest {

    @Mock private ProjectAllocationRepository allocationRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private ProjectRepository projectRepository;
    @Mock private UserRepository userRepository;
    @Mock private DirectReportScopeService directReportScopeService;
    @Mock private BenchStatusRepository benchStatusRepository;
    @Mock private EmployeeService employeeService;
    @Mock private NotificationService notificationService;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer snapshotSerializer;
    @Mock private BenchStatusService benchStatusService;
    @Mock private ExitCaseRepository exitCaseRepository;

    // Real seed matrix (V241: project_allocations:VIEW is MANAGER TEAM, HR_ADMIN/SUPER_ADMIN ALL) plus two custom roles.
    private final EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService(Map.of(
            "CUSTOM_CAPACITY_ALL", Map.of("project_allocations:VIEW", "ALL"),
            "CUSTOM_CAPACITY_TEAM", Map.of("project_allocations:VIEW", "TEAM")));

    private ProjectAllocationService service;

    private final UUID projectId = UUID.randomUUID();
    private final UUID employeeId = UUID.randomUUID();
    private final LocalDate start = LocalDate.of(2026, 1, 1);
    private final LocalDate end = LocalDate.of(2026, 1, 31);

    private static final String HR_EMAIL = "hr@test.com";
    private static final String OWNER_EMAIL = "owner@test.com";
    private final UUID managerId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new ProjectAllocationService(allocationRepository, employeeRepository, projectRepository,
                userRepository, directReportScopeService, effectivePermissionService, benchStatusRepository,
                employeeService, notificationService, auditService, snapshotSerializer,
                benchStatusService, exitCaseRepository);
        lenient().when(userRepository.findByEmail(HR_EMAIL)).thenReturn(Optional.of(User.builder()
                .id(UUID.randomUUID()).email(HR_EMAIL).roles(Set.of(Role.builder().code("HR_ADMIN").build())).build()));
        lenient().when(userRepository.findByEmail(OWNER_EMAIL)).thenReturn(Optional.of(User.builder()
                .id(managerId).email(OWNER_EMAIL).roles(Set.of(Role.builder().code("MANAGER").build())).build()));
        lenient().when(allocationRepository.save(any())).thenAnswer(inv -> {
            ProjectAllocation a = inv.getArgument(0);
            if (a.getId() == null) a.setId(UUID.randomUUID());
            return a;
        });
    }

    private Employee employee(UUID id) {
        return Employee.builder().userId(id).fullName("Test Employee").build();
    }

    private Employee employee(UUID id, String name, Department department) {
        return Employee.builder().userId(id).fullName(name).department(department).build();
    }

    private User userWithRole(String roleCode) {
        Role role = roleCode.startsWith("CUSTOM_")
                ? Role.builder().id(99).code(roleCode).displayName(roleCode).build() : SeedMatrix.role(roleCode);
        return User.builder().id(UUID.randomUUID()).email("actor@test.com")
                .roles(Set.of(SeedMatrix.role("EMPLOYEE"), role)).build();
    }

    private Project activeProject() {
        return Project.builder().id(projectId).name("Phoenix").status(ProjectStatus.ACTIVE).build();
    }

    private ProjectAllocationRequest request(UUID empId, int capacity, LocalDate from, LocalDate to) {
        ProjectAllocationRequest req = new ProjectAllocationRequest();
        req.setEmployeeId(empId);
        req.setProjectId(projectId);
        req.setCapacityPercent(capacity);
        req.setStartDate(from);
        req.setEndDate(to);
        return req;
    }

    @Test
    void allocate_withoutAnEndDateIsOngoing() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));

        ProjectAllocationResponse res = service.allocate(HR_EMAIL, request(employeeId, 60, start, null));

        assertNull(res.getEndDate());
        verify(allocationRepository).sumOverlappingCapacity(employeeId, start, ProjectAllocation.NO_END);
    }

    @Test
    void allocate_withoutAnEndDateRunsToTheProjectsEndDate() {
        Project project = activeProject();
        project.setEndDate(LocalDate.now().plusYears(1));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        LocalDate from = LocalDate.now();

        ProjectAllocationResponse res = service.allocate(HR_EMAIL, request(employeeId, 60, from, null));

        assertEquals(project.getEndDate(), res.getEndDate());
        verify(allocationRepository).sumOverlappingCapacity(employeeId, from, project.getEndDate());
    }

    @Test
    void allocate_cannotStartBeforeTheProjectDoes() {
        Project project = activeProject();
        project.setStartDate(start.plusDays(1));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.allocate(HR_EMAIL, request(employeeId, 60, start, end)));

        assertTrue(e.getMessage().startsWith("Start date cannot be before the project's start date"), e.getMessage());
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void allocate_savesWhenWithinCapacity() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(allocationRepository.sumOverlappingCapacity(employeeId, start, end)).thenReturn(0L);

        ProjectAllocationResponse res = service.allocate(HR_EMAIL, request(employeeId, 60, start, end));

        assertEquals(employeeId, res.getEmployeeId());
        assertEquals(projectId, res.getProjectId());
        assertEquals(60, res.getCapacityPercent());
        verify(allocationRepository).save(any());
    }

    @Test
    void allocate_endsTheBenchPeriodOfTheAllocatedEmployee() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));

        service.allocate(HR_EMAIL, request(employeeId, 60, start, end));

        verify(benchStatusService).endIfAllocated(any(), argThat(a -> a.getEmployeeUserId().equals(employeeId)));
    }

    @Test
    void allocate_ignoresAnAllocationReleasedOnItsFirstDay() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(allocationRepository.findByEmployeeUserIdIn(List.of(employeeId))).thenReturn(List.of(ProjectAllocation.builder()
                .employeeUserId(employeeId).projectId(projectId).capacityPercent(100)
                .startDate(start).endDate(end).actualEndDate(start).build()));

        assertNotNull(service.allocate(HR_EMAIL, request(employeeId, 100, start, end)).getId());
    }

    @Test
    void allocate_throwsWhenEmployeeMissing() {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> service.allocate(HR_EMAIL, request(employeeId, 50, start, end)));
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void allocate_throwsWhenProjectInactive() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(
                Project.builder().id(projectId).name("Legacy").status(ProjectStatus.CLOSED).build()));

        assertThrows(IllegalArgumentException.class, () -> service.allocate(HR_EMAIL, request(employeeId, 50, start, end)));
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void allocate_throwsWhenEndBeforeStart() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));

        assertThrows(IllegalArgumentException.class,
                () -> service.allocate(HR_EMAIL, request(employeeId, 50, end, start)));
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void allocate_over100Percent_warnsAndDoesNotSave() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(allocationRepository.sumOverlappingCapacity(employeeId, start, end)).thenReturn(70L);

        ProjectAllocationResponse res = service.allocate(HR_EMAIL, request(employeeId, 40, start, end));

        assertNull(res.getId());
        assertEquals(110, res.getProjectedCapacityPercent());
        assertNotNull(res.getWarning());
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void allocate_over100Percent_confirmed_savesWithWarning() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(allocationRepository.sumOverlappingCapacity(employeeId, start, end)).thenReturn(70L);
        ProjectAllocationRequest req = request(employeeId, 40, start, end);
        req.setConfirm(true);

        ProjectAllocationResponse res = service.allocate(HR_EMAIL, req);

        assertNotNull(res.getId());
        assertNotNull(res.getWarning());
        verify(allocationRepository).save(any());
    }

    @Test
    void allocate_exactly100Percent_savesWithoutWarning() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(allocationRepository.sumOverlappingCapacity(employeeId, start, end)).thenReturn(60L);

        ProjectAllocationResponse res = service.allocate(HR_EMAIL, request(employeeId, 40, start, end));

        assertNotNull(res.getId());
        assertNull(res.getWarning());
    }

    @Test
    void bulkAllocate_isolatesOneFailureFromTheRest() {
        UUID okEmployee = UUID.randomUUID();
        UUID overAllocatedEmployee = UUID.randomUUID();
        UUID missingEmployee = UUID.randomUUID();

        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(employeeRepository.findById(okEmployee)).thenReturn(Optional.of(employee(okEmployee)));
        when(employeeRepository.findById(overAllocatedEmployee)).thenReturn(Optional.of(employee(overAllocatedEmployee)));
        when(employeeRepository.findById(missingEmployee)).thenReturn(Optional.empty());

        when(allocationRepository.sumOverlappingCapacity(okEmployee, start, end)).thenReturn(0L);
        when(allocationRepository.sumOverlappingCapacity(overAllocatedEmployee, start, end)).thenReturn(80L);

        BulkProjectAllocationRequest req = new BulkProjectAllocationRequest();
        req.setEmployeeIds(List.of(okEmployee, overAllocatedEmployee, missingEmployee));
        req.setProjectId(projectId);
        req.setCapacityPercent(50);
        req.setStartDate(start);
        req.setEndDate(end);

        BulkAllocationResponse res = service.bulkAllocate(HR_EMAIL, req);

        assertEquals(3, res.getResults().size());
        assertEquals("SUCCESS", statusFor(res, okEmployee));
        assertEquals("WARNING", statusFor(res, overAllocatedEmployee));
        assertEquals("FAILED", statusFor(res, missingEmployee));
        verify(allocationRepository, times(1)).save(any());

        // Resubmitting just the warned employee with confirm=true persists it.
        req.setEmployeeIds(List.of(overAllocatedEmployee));
        req.setConfirm(true);
        assertEquals("SUCCESS", statusFor(service.bulkAllocate(HR_EMAIL, req), overAllocatedEmployee));
        verify(allocationRepository, times(2)).save(any());
    }

    private String statusFor(BulkAllocationResponse res, UUID employeeId) {
        return res.getResults().stream()
                .filter(r -> r.getEmployeeId().equals(employeeId))
                .findFirst().orElseThrow()
                .getStatus();
    }

    // ── capacityView() — US-B05 baseline + US-B13 department/project filters ──────────────────

    private static final String MANAGER_EMAIL = "manager@test.com";

    private List<UUID> idsOf(List<EmployeeCapacityResponse> rows) {
        return rows.stream().map(EmployeeCapacityResponse::getEmployeeId).collect(Collectors.toList());
    }

    // ── US-B03: only the project owner or HR may allocate ───────────────────────

    private Project projectOwnedBy(UUID ownerId) {
        return Project.builder().id(projectId).name("Phoenix").status(ProjectStatus.ACTIVE).ownerEmployeeId(ownerId).build();
    }

    @Test
    void allocate_managerWhoOwnsProject_isAllowed() {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(projectOwnedBy(managerId)));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(directReportScopeService.directReportIds(OWNER_EMAIL)).thenReturn(Set.of(employeeId));
        when(allocationRepository.sumOverlappingCapacity(employeeId, start, end)).thenReturn(0L);

        ProjectAllocationResponse res = service.allocate(OWNER_EMAIL, request(employeeId, 50, start, end));

        assertEquals(projectId, res.getProjectId());
        verify(allocationRepository).save(any());
    }

    @Test
    void allocate_ownerManager_cannotAllocateSomeoneOutsideTheirTeam() {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(projectOwnedBy(managerId)));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(directReportScopeService.directReportIds(OWNER_EMAIL)).thenReturn(Set.of(UUID.randomUUID()));

        assertThrows(AccessDeniedException.class,
                () -> service.allocate(OWNER_EMAIL, request(employeeId, 50, start, end)));
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void bulkAllocate_ownerManager_outOfTeamEmployeeFailsOthersSucceed() {
        UUID mine = UUID.randomUUID();
        UUID notMine = UUID.randomUUID();
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(projectOwnedBy(managerId)));
        when(employeeRepository.findById(mine)).thenReturn(Optional.of(employee(mine)));
        when(employeeRepository.findById(notMine)).thenReturn(Optional.of(employee(notMine)));
        when(directReportScopeService.directReportIds(OWNER_EMAIL)).thenReturn(Set.of(mine));
        when(allocationRepository.sumOverlappingCapacity(mine, start, end)).thenReturn(0L);
        BulkProjectAllocationRequest req = new BulkProjectAllocationRequest();
        req.setEmployeeIds(List.of(mine, notMine));
        req.setProjectId(projectId);
        req.setCapacityPercent(50);
        req.setStartDate(start);
        req.setEndDate(end);

        BulkAllocationResponse res = service.bulkAllocate(OWNER_EMAIL, req);

        assertEquals("SUCCESS", statusFor(res, mine));
        assertEquals("FAILED", statusFor(res, notMine));
        verify(allocationRepository, times(1)).save(any());
    }

    @Test
    void allocatableEmployees_teamScopeGetsDirectReports_organizationGetsAll() {
        UUID report = UUID.randomUUID();
        when(directReportScopeService.directReportIds(OWNER_EMAIL)).thenReturn(Set.of(report));
        service.allocatableEmployees(OWNER_EMAIL);
        verify(employeeService).listEmployees(Set.of(report));
        verify(employeeService, never()).listEmployees();

        service.allocatableEmployees(HR_EMAIL);
        verify(employeeService).listEmployees();
    }

    @Test
    void allocate_managerWhoDoesNotOwnProject_isDeniedAndNothingSaved() {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(projectOwnedBy(UUID.randomUUID())));

        assertThrows(AccessDeniedException.class,
                () -> service.allocate(OWNER_EMAIL, request(employeeId, 50, start, end)));
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void allocate_managerOnUnownedProject_isDenied() {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(projectOwnedBy(null)));

        assertThrows(AccessDeniedException.class,
                () -> service.allocate(OWNER_EMAIL, request(employeeId, 50, start, end)));
    }

    @Test
    void allocate_hrAdmin_mayAllocateOnAnyonesProject() {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(projectOwnedBy(UUID.randomUUID())));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(allocationRepository.sumOverlappingCapacity(employeeId, start, end)).thenReturn(0L);

        service.allocate(HR_EMAIL, request(employeeId, 50, start, end));

        verify(allocationRepository).save(any());
    }

    @Test
    void bulkAllocate_nonOwner_rejectsWholeRequestInsteadOfPerEmployeeFailures() {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(projectOwnedBy(UUID.randomUUID())));
        BulkProjectAllocationRequest req = new BulkProjectAllocationRequest();
        req.setEmployeeIds(List.of(employeeId));
        req.setProjectId(projectId);
        req.setCapacityPercent(50);
        req.setStartDate(start);
        req.setEndDate(end);

        assertThrows(AccessDeniedException.class, () -> service.bulkAllocate(OWNER_EMAIL, req));
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void allocate_onHoldProject_isRejected() {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(
                Project.builder().id(projectId).name("Paused").status(ProjectStatus.ON_HOLD).build()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));

        assertThrows(IllegalArgumentException.class, () -> service.allocate(HR_EMAIL, request(employeeId, 50, start, end)));
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void capacityView_noFilters_managerSeesExactlyTheirDirectReports() {
        Department deptX = Department.builder().id(UUID.randomUUID()).name("Engineering").build();
        UUID empA = UUID.randomUUID();
        UUID empB = UUID.randomUUID();
        when(userRepository.findByEmail(MANAGER_EMAIL)).thenReturn(Optional.of(userWithRole("MANAGER")));
        when(directReportScopeService.directReportIds(MANAGER_EMAIL)).thenReturn(Set.of(empA, empB));
        when(employeeRepository.findAllById(Set.of(empA, empB))).thenReturn(
                List.of(employee(empA, "Alice", deptX), employee(empB, "Bob", deptX)));
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of());

        List<EmployeeCapacityResponse> res = service.capacityView(MANAGER_EMAIL, null, null);

        assertEquals(2, res.size());
        assertTrue(idsOf(res).containsAll(List.of(empA, empB)));
        verify(employeeRepository, never()).findAll();
    }

    // ── capacityView() — "active projects" filtering + onBench flag ───────────

    private BenchStatus activeBenchStatus(UUID employeeUserId) {
        return BenchStatus.builder().id(UUID.randomUUID()).employeeUserId(employeeUserId)
                .reasonCode(BenchReasonCode.PROJECT_ENDED).startDate(LocalDate.now()).build();
    }

    @Test
    void capacityView_excludesPastDatedAllocation_fromTotalOnly_butStillListsIt() {
        UUID empA = UUID.randomUUID();
        when(userRepository.findByEmail(MANAGER_EMAIL)).thenReturn(Optional.of(userWithRole("MANAGER")));
        when(directReportScopeService.directReportIds(MANAGER_EMAIL)).thenReturn(Set.of(empA));
        when(employeeRepository.findAllById(Set.of(empA))).thenReturn(List.of(employee(empA)));
        ProjectAllocation pastAllocation = ProjectAllocation.builder()
                .employeeUserId(empA).projectId(projectId).capacityPercent(60)
                .startDate(LocalDate.now().minusDays(60)).endDate(LocalDate.now().minusDays(1)).build();
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of(pastAllocation));
        when(projectRepository.findAllById(Set.of(projectId))).thenReturn(List.of(activeProject()));
        when(benchStatusRepository.findActiveForActiveEmployeesIn(any())).thenReturn(List.of());

        List<EmployeeCapacityResponse> res = service.capacityView(MANAGER_EMAIL, null, null);

        assertEquals(0, res.get(0).getTotalCapacityPercent());
        assertEquals(1, res.get(0).getAllocations().size(), "still listed for history/editing, just not counted");
    }

    @Test
    void capacityView_excludesAllocationAgainstNoLongerActiveProject_fromTotalOnly_butStillListsIt() {
        UUID empA = UUID.randomUUID();
        when(userRepository.findByEmail(MANAGER_EMAIL)).thenReturn(Optional.of(userWithRole("MANAGER")));
        when(directReportScopeService.directReportIds(MANAGER_EMAIL)).thenReturn(Set.of(empA));
        when(employeeRepository.findAllById(Set.of(empA))).thenReturn(List.of(employee(empA)));
        ProjectAllocation currentAllocation = ProjectAllocation.builder()
                .employeeUserId(empA).projectId(projectId).capacityPercent(60)
                .startDate(LocalDate.now().minusDays(5)).endDate(LocalDate.now().plusDays(5)).build();
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of(currentAllocation));
        Project closedProject = Project.builder().id(projectId).name("Phoenix").status(ProjectStatus.CLOSED).build();
        when(projectRepository.findAllById(Set.of(projectId))).thenReturn(List.of(closedProject));
        when(benchStatusRepository.findActiveForActiveEmployeesIn(any())).thenReturn(List.of());

        List<EmployeeCapacityResponse> res = service.capacityView(MANAGER_EMAIL, null, null);

        assertEquals(0, res.get(0).getTotalCapacityPercent());
        assertEquals(1, res.get(0).getAllocations().size(), "still listed for history/editing, just not counted");
    }

    @Test
    void capacityView_includesCurrentAllocationAgainstActiveProject_inTotalAndBreakdown() {
        UUID empA = UUID.randomUUID();
        when(userRepository.findByEmail(MANAGER_EMAIL)).thenReturn(Optional.of(userWithRole("MANAGER")));
        when(directReportScopeService.directReportIds(MANAGER_EMAIL)).thenReturn(Set.of(empA));
        when(employeeRepository.findAllById(Set.of(empA))).thenReturn(List.of(employee(empA)));
        ProjectAllocation currentAllocation = ProjectAllocation.builder()
                .employeeUserId(empA).projectId(projectId).capacityPercent(60)
                .startDate(LocalDate.now().minusDays(5)).endDate(LocalDate.now().plusDays(5)).build();
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of(currentAllocation));
        when(projectRepository.findAllById(Set.of(projectId))).thenReturn(List.of(activeProject()));
        when(benchStatusRepository.findActiveForActiveEmployeesIn(any())).thenReturn(List.of());

        List<EmployeeCapacityResponse> res = service.capacityView(MANAGER_EMAIL, null, null);

        assertEquals(60, res.get(0).getTotalCapacityPercent());
        assertEquals(1, res.get(0).getAllocations().size());
        assertFalse(res.get(0).isOnBench());
    }

    @Test
    void capacityView_onBenchFlag_trueOnlyForEmployeesWithAnActiveBenchStatusRow() {
        UUID empA = UUID.randomUUID();
        UUID empB = UUID.randomUUID();
        when(userRepository.findByEmail(MANAGER_EMAIL)).thenReturn(Optional.of(userWithRole("MANAGER")));
        when(directReportScopeService.directReportIds(MANAGER_EMAIL)).thenReturn(Set.of(empA, empB));
        when(employeeRepository.findAllById(Set.of(empA, empB))).thenReturn(
                List.of(employee(empA), employee(empB)));
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of());
        when(benchStatusRepository.findActiveForActiveEmployeesIn(any())).thenReturn(List.of(activeBenchStatus(empA)));

        List<EmployeeCapacityResponse> res = service.capacityView(MANAGER_EMAIL, null, null);

        assertTrue(res.stream().filter(r -> r.getEmployeeId().equals(empA)).findFirst().orElseThrow().isOnBench());
        assertFalse(res.stream().filter(r -> r.getEmployeeId().equals(empB)).findFirst().orElseThrow().isOnBench());
    }

    @Test
    void capacityView_departmentFilter_narrowsWithinManagerHierarchy_excludesOutsideEmployeeInSameDepartment() {
        Department deptX = Department.builder().id(UUID.randomUUID()).name("Engineering").build();
        Department deptZ = Department.builder().id(UUID.randomUUID()).name("Sales").build();
        UUID empA = UUID.randomUUID(); // manager's report, deptX
        UUID empD = UUID.randomUUID(); // manager's report, deptZ
        UUID empOutside = UUID.randomUUID(); // NOT a report — same deptX as empA

        when(userRepository.findByEmail(MANAGER_EMAIL)).thenReturn(Optional.of(userWithRole("MANAGER")));
        when(directReportScopeService.directReportIds(MANAGER_EMAIL)).thenReturn(Set.of(empA, empD));
        // Manager's scope is resolved via findAllById — empOutside is never even looked up,
        // so there is no path by which the department filter could surface them.
        when(employeeRepository.findAllById(Set.of(empA, empD))).thenReturn(
                List.of(employee(empA, "Alice", deptX), employee(empD, "Dana", deptZ)));
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of());

        List<EmployeeCapacityResponse> res = service.capacityView(MANAGER_EMAIL, deptX.getId(), null);

        assertEquals(1, res.size());
        assertEquals(empA, res.get(0).getEmployeeId());
        assertFalse(idsOf(res).contains(empOutside));
    }

    @Test
    void capacityView_projectFilter_narrowsWithinManagerHierarchy_cannotWidenToOutsideEmployeeOnSameProject() {
        UUID empA = UUID.randomUUID(); // manager's report, allocated to the project
        UUID empD = UUID.randomUUID(); // manager's report, NOT allocated to the project
        UUID empOutside = UUID.randomUUID(); // NOT a report — also allocated to the project

        when(userRepository.findByEmail(MANAGER_EMAIL)).thenReturn(Optional.of(userWithRole("MANAGER")));
        when(directReportScopeService.directReportIds(MANAGER_EMAIL)).thenReturn(Set.of(empA, empD));
        when(allocationRepository.findDistinctEmployeeUserIdsByProjectId(projectId))
                .thenReturn(List.of(empA, empOutside));
        when(employeeRepository.findAllById(Set.of(empA))).thenReturn(List.of(employee(empA)));
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of());

        List<EmployeeCapacityResponse> res = service.capacityView(MANAGER_EMAIL, null, projectId);

        assertEquals(1, res.size());
        assertEquals(empA, res.get(0).getEmployeeId());
        verify(employeeRepository, never()).findAllById(argThat(ids -> containsId(ids, empOutside)));
    }

    private static boolean containsId(Iterable<UUID> ids, UUID target) {
        for (UUID id : ids) {
            if (target.equals(id)) return true;
        }
        return false;
    }

    @Test
    void capacityView_departmentAndProject_combineWithAnd() {
        Department deptX = Department.builder().id(UUID.randomUUID()).name("Engineering").build();
        UUID empA = UUID.randomUUID(); // deptX, allocated to projectId — matches both filters
        UUID empD = UUID.randomUUID(); // deptX, NOT allocated to projectId — fails the AND

        when(userRepository.findByEmail(MANAGER_EMAIL)).thenReturn(Optional.of(userWithRole("MANAGER")));
        when(directReportScopeService.directReportIds(MANAGER_EMAIL)).thenReturn(Set.of(empA, empD));
        when(allocationRepository.findDistinctEmployeeUserIdsByProjectId(projectId)).thenReturn(List.of(empA));
        when(employeeRepository.findAllById(Set.of(empA))).thenReturn(
                List.of(employee(empA, "Alice", deptX)));
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of());

        List<EmployeeCapacityResponse> res = service.capacityView(MANAGER_EMAIL, deptX.getId(), projectId);

        assertEquals(1, res.size());
        assertEquals(empA, res.get(0).getEmployeeId());
    }

    @Test
    void capacityView_managerWithNoDirectReports_returnsEmptyRegardlessOfFilters() {
        when(userRepository.findByEmail(MANAGER_EMAIL)).thenReturn(Optional.of(userWithRole("MANAGER")));
        when(directReportScopeService.directReportIds(MANAGER_EMAIL)).thenReturn(Set.of());

        List<EmployeeCapacityResponse> res = service.capacityView(MANAGER_EMAIL, UUID.randomUUID(), projectId);

        assertTrue(res.isEmpty());
        verifyNoInteractions(employeeRepository);
    }

    @Test
    void capacityView_hrAdminOverride_seesOrgWideUnrestrictedByHierarchy() {
        String hrEmail = "hr@test.com";
        UUID anyEmployee = UUID.randomUUID();
        when(userRepository.findByEmail(hrEmail)).thenReturn(Optional.of(userWithRole("HR_ADMIN")));
        when(employeeRepository.findAll()).thenReturn(List.of(employee(anyEmployee)));
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of());

        List<EmployeeCapacityResponse> res = service.capacityView(hrEmail, null, null);

        assertEquals(1, res.size());
        verifyNoInteractions(directReportScopeService);
    }

    @Test
    void capacityView_superAdminAndACustomRoleWithViewAll_seeOrgWide() {
        for (String code : List.of("SUPER_ADMIN", "CUSTOM_CAPACITY_ALL")) {
            String email = code + "@test.com";
            when(userRepository.findByEmail(email)).thenReturn(Optional.of(userWithRole(code)));
            when(employeeRepository.findAll()).thenReturn(List.of(employee(UUID.randomUUID())));
            when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of());

            assertEquals(1, service.capacityView(email, null, null).size(), code);
        }
        verifyNoInteractions(directReportScopeService);
    }

    @Test
    void capacityView_aCustomRoleWithOnlyTeamScope_staysWithinItsDirectReports() {
        String email = "custom@test.com";
        when(userRepository.findByEmail(email)).thenReturn(Optional.of(userWithRole("CUSTOM_CAPACITY_TEAM")));
        when(directReportScopeService.directReportIds(email)).thenReturn(Set.of());

        assertTrue(service.capacityView(email, null, null).isEmpty());
        verify(employeeRepository, never()).findAll();
    }

    // ── utilizationReport() — org-wide HR report, time-series + bench exclusion ────────────────

    @Test
    void utilizationReport_managerWithOnlyTeamScope_isDenied() {
        assertThrows(AccessDeniedException.class, () -> service.utilizationReport(
                OWNER_EMAIL, start, end, ProjectAllocationService.UtilizationGranularity.MONTH));
    }

    @Test
    void utilizationReport_hrAdminSuperAdminAndCustomRoleWithViewAll_succeed() {
        for (String code : List.of("HR_ADMIN", "SUPER_ADMIN", "CUSTOM_CAPACITY_ALL")) {
            String email = code + "@test.com";
            when(userRepository.findByEmail(email)).thenReturn(Optional.of(userWithRole(code)));
            when(employeeRepository.findAll()).thenReturn(List.of());

            List<UtilizationReportPoint> points = service.utilizationReport(
                    email, start, end, ProjectAllocationService.UtilizationGranularity.MONTH);

            assertEquals(1, points.size(), code);
        }
    }

    @Test
    void utilizationReport_endDateBeforeStartDate_throws() {
        assertThrows(IllegalArgumentException.class, () -> service.utilizationReport(
                HR_EMAIL, end, start, ProjectAllocationService.UtilizationGranularity.MONTH));
    }

    @Test
    void utilizationReport_excludesEmployeeOnBenchDuringPeriod_butIncludesAfterBenchEnds() {
        UUID empA = UUID.randomUUID();
        when(employeeRepository.findAll()).thenReturn(List.of(employee(empA)));
        ProjectAllocation allocation = ProjectAllocation.builder()
                .employeeUserId(empA).projectId(projectId).capacityPercent(50)
                .startDate(LocalDate.of(2026, 1, 1)).endDate(LocalDate.of(2026, 2, 28)).build();
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of(allocation));
        when(projectRepository.findAllById(Set.of(projectId))).thenReturn(List.of(activeProject()));
        // Closed bench episode covering only January — still returned by findByEmployeeUserIdIn
        // (unlike findActiveForActiveEmployeesIn), since a past period's exclusion depends on
        // the episode's own date range, not on whether it's still open today.
        BenchStatus benchJanuary = BenchStatus.builder().id(UUID.randomUUID()).employeeUserId(empA)
                .reasonCode(BenchReasonCode.PROJECT_ENDED).active(false)
                .startDate(LocalDate.of(2026, 1, 1)).endDate(LocalDate.of(2026, 1, 31)).build();
        when(benchStatusRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of(benchJanuary));

        List<UtilizationReportPoint> points = service.utilizationReport(HR_EMAIL,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 28), ProjectAllocationService.UtilizationGranularity.MONTH);

        assertEquals(2, points.size());
        UtilizationReportPoint january = points.get(0);
        UtilizationReportPoint february = points.get(1);
        assertEquals(0, january.getTotalAllocationPercent());
        assertEquals(0, january.getEmployeeCount());
        assertEquals(50, february.getTotalAllocationPercent());
        assertEquals(1, february.getEmployeeCount());
        assertEquals(50.0, february.getAverageUtilizationPercent());
    }

    @Test
    void utilizationReport_excludesAllocationAgainstNonActiveProject() {
        UUID empA = UUID.randomUUID();
        when(employeeRepository.findAll()).thenReturn(List.of(employee(empA)));
        ProjectAllocation allocation = ProjectAllocation.builder()
                .employeeUserId(empA).projectId(projectId).capacityPercent(40).startDate(start).endDate(end).build();
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of(allocation));
        when(projectRepository.findAllById(Set.of(projectId))).thenReturn(
                List.of(Project.builder().id(projectId).name("Wound down").status(ProjectStatus.CLOSED).build()));

        List<UtilizationReportPoint> points = service.utilizationReport(
                HR_EMAIL, start, end, ProjectAllocationService.UtilizationGranularity.MONTH);

        assertEquals(0, points.get(0).getTotalAllocationPercent());
        assertEquals(1, points.get(0).getEmployeeCount());
    }

    @Test
    void utilizationReport_allocationOnlyCountsForThePeriodItOverlaps() {
        UUID empA = UUID.randomUUID();
        when(employeeRepository.findAll()).thenReturn(List.of(employee(empA)));
        ProjectAllocation januaryOnly = ProjectAllocation.builder()
                .employeeUserId(empA).projectId(projectId).capacityPercent(30)
                .startDate(LocalDate.of(2026, 1, 1)).endDate(LocalDate.of(2026, 1, 31)).build();
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of(januaryOnly));
        when(projectRepository.findAllById(Set.of(projectId))).thenReturn(List.of(activeProject()));

        List<UtilizationReportPoint> points = service.utilizationReport(HR_EMAIL,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 28), ProjectAllocationService.UtilizationGranularity.MONTH);

        assertEquals(30, points.get(0).getTotalAllocationPercent());
        assertEquals(0, points.get(1).getTotalAllocationPercent());
    }

    @Test
    void utilizationReport_monthGranularity_splitsIntoCalendarMonthsClippedToRange() {
        when(employeeRepository.findAll()).thenReturn(List.of());

        List<UtilizationReportPoint> points = service.utilizationReport(HR_EMAIL,
                LocalDate.of(2026, 1, 15), LocalDate.of(2026, 2, 10), ProjectAllocationService.UtilizationGranularity.MONTH);

        assertEquals(2, points.size());
        assertEquals(LocalDate.of(2026, 1, 15), points.get(0).getPeriodStart());
        assertEquals(LocalDate.of(2026, 1, 31), points.get(0).getPeriodEnd());
        assertEquals("Jan 2026", points.get(0).getPeriodLabel());
        assertEquals(LocalDate.of(2026, 2, 1), points.get(1).getPeriodStart());
        assertEquals(LocalDate.of(2026, 2, 10), points.get(1).getPeriodEnd());
        assertEquals("Feb 2026", points.get(1).getPeriodLabel());
    }

    @Test
    void utilizationReport_weekGranularity_splitsIntoSevenDayBucketsClippedToEndDate() {
        when(employeeRepository.findAll()).thenReturn(List.of());

        List<UtilizationReportPoint> points = service.utilizationReport(HR_EMAIL,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 10), ProjectAllocationService.UtilizationGranularity.WEEK);

        assertEquals(2, points.size());
        assertEquals(LocalDate.of(2026, 1, 1), points.get(0).getPeriodStart());
        assertEquals(LocalDate.of(2026, 1, 7), points.get(0).getPeriodEnd());
        assertEquals(LocalDate.of(2026, 1, 8), points.get(1).getPeriodStart());
        assertEquals(LocalDate.of(2026, 1, 10), points.get(1).getPeriodEnd());
    }

    // ── what counts towards capacity today ─────────────────────────────────────────────────────

    private ProjectAllocation stored(int percent, LocalDate from, LocalDate to, LocalDate actualEnd) {
        ProjectAllocation a = ProjectAllocation.builder().id(UUID.randomUUID()).employeeUserId(employeeId).projectId(projectId)
                .capacityPercent(percent).startDate(from).endDate(to).actualEndDate(actualEnd).build();
        lenient().when(allocationRepository.findById(a.getId())).thenReturn(Optional.of(a));
        return a;
    }

    @Test
    void capacityView_totalCountsOnlyAllocationsRunningToday() {
        LocalDate today = LocalDate.now();
        when(employeeRepository.findAll()).thenReturn(List.of(employee(employeeId)));
        when(projectRepository.findAllById(any())).thenReturn(List.of(activeProject()));
        List<ProjectAllocation> rows = List.of(
                stored(40, today.minusDays(5), today.plusDays(5), null),
                stored(10, today.minusDays(5), today, null),                      // last day counts
                stored(60, today.minusDays(50), today.minusDays(1), null),        // ended
                stored(70, today.minusDays(5), today.plusDays(5), today.minusDays(1)), // released early
                stored(80, today.plusDays(1), today.plusDays(50), null));         // not started
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(rows);

        EmployeeCapacityResponse res = service.capacityView(HR_EMAIL, null, null).get(0);

        assertEquals(50, res.getTotalCapacityPercent());
        assertEquals(5, res.getAllocations().size(), "every allocation is still listed");
        assertTrue(res.getAllocations().stream().allMatch(EmployeeCapacityResponse.AllocationSummary::isEditable));
    }

    @Test
    void capacityView_aManagerMayEditOnlyRowsOnTheirOwnProjects() {
        UUID otherProject = UUID.randomUUID();
        when(directReportScopeService.directReportIds(OWNER_EMAIL)).thenReturn(Set.of(employeeId));
        when(employeeRepository.findAllById(Set.of(employeeId))).thenReturn(List.of(employee(employeeId)));
        when(projectRepository.findAllById(any())).thenReturn(List.of(projectOwnedBy(managerId),
                Project.builder().id(otherProject).name("Other").ownerEmployeeId(UUID.randomUUID()).status(ProjectStatus.ACTIVE).build()));
        ProjectAllocation mine = stored(40, start, end, null);
        ProjectAllocation theirs = stored(40, start, end, null);
        theirs.setProjectId(otherProject);
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of(mine, theirs));

        List<EmployeeCapacityResponse.AllocationSummary> rows = service.capacityView(OWNER_EMAIL, null, null).get(0).getAllocations();

        assertTrue(rows.get(0).isEditable());
        assertFalse(rows.get(1).isEditable());
    }

    // ── edit, release, remove ──────────────────────────────────────────────────────────────────

    private ProjectAllocationUpdateRequest change(Integer capacity, LocalDate newEnd, LocalDate actualEnd, boolean confirm) {
        ProjectAllocationUpdateRequest r = new ProjectAllocationUpdateRequest();
        r.setCapacityPercent(capacity);
        r.setEndDate(newEnd);
        r.setActualEndDate(actualEnd);
        r.setConfirm(confirm);
        return r;
    }

    @Test
    void update_over100Percent_warnsAndChangesNothingUntilConfirmed() {
        ProjectAllocation a = stored(40, start, end, null);
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(allocationRepository.sumOverlappingCapacity(employeeId, start, end)).thenReturn(90L); // this row's 40 + 50 elsewhere

        ProjectAllocationResponse res = service.update(HR_EMAIL, a.getId(), change(60, null, null, false));
        assertNull(res.getId());
        assertTrue(res.getWarning().contains("110%"), res.getWarning());
        assertEquals(40, a.getCapacityPercent());
        verify(allocationRepository, never()).save(any());

        assertNotNull(service.update(HR_EMAIL, a.getId(), change(60, null, null, true)).getId());
        assertEquals(60, a.getCapacityPercent());
        assertNull(service.update(HR_EMAIL, a.getId(), change(50, null, null, false)).getWarning(), "a lower share is never held up");
    }

    @Test
    void update_release_keepsThePlanAndRefusesADateOutsideIt() {
        ProjectAllocation a = stored(40, start, end, null);
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        assertThrows(IllegalArgumentException.class, () -> service.update(HR_EMAIL, a.getId(), change(null, null, end.plusDays(1), false)));
        assertThrows(IllegalArgumentException.class, () -> service.update(HR_EMAIL, a.getId(), change(null, null, start.minusDays(1), false)));
        service.update(HR_EMAIL, a.getId(), change(null, null, start.plusDays(3), false));
        assertEquals(start.plusDays(3), a.getActualEndDate());
        assertEquals(end, a.getEndDate());
    }

    @Test
    void remove_deletesAndAudits_butOnlyForTheOwnerOrHr_andNeverBenchHistory() {
        ProjectAllocation a = stored(40, start, end, null);
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(projectOwnedBy(UUID.randomUUID())));
        assertThrows(AccessDeniedException.class, () -> service.remove(OWNER_EMAIL, a.getId()));

        when(benchStatusRepository.existsByAllocationId(a.getId())).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> service.remove(HR_EMAIL, a.getId()));
        verify(allocationRepository, never()).delete(any());

        when(benchStatusRepository.existsByAllocationId(a.getId())).thenReturn(false);
        service.remove(HR_EMAIL, a.getId());
        verify(allocationRepository).delete(a);
        verify(auditService).log(any(), eq("PROJECT_ALLOCATION_REMOVED"), eq(employeeId), any(), isNull());
    }

    @Test
    void remove_anOwnerCannotRemoveSomeoneOutsideTheirTeam() {
        ProjectAllocation a = stored(40, start, end, null);
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(projectOwnedBy(managerId)));
        when(directReportScopeService.directReportIds(OWNER_EMAIL)).thenReturn(Set.of(UUID.randomUUID()));
        assertThrows(AccessDeniedException.class, () -> service.remove(OWNER_EMAIL, a.getId()));
        verify(allocationRepository, never()).delete(any());
    }

    // ── the employee is told ───────────────────────────────────────────────────────────────────

    @Test
    void allocate_tellsTheEmployeeOnce_andOnlyWhenSaved() {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(allocationRepository.sumOverlappingCapacity(employeeId, start, end)).thenReturn(70L);
        service.allocate(HR_EMAIL, request(employeeId, 50, start, end)); // over 100%: only a warning
        verifyNoInteractions(notificationService);

        service.allocate(HR_EMAIL, request(employeeId, 30, start, end));
        verify(notificationService, times(1)).send(eq(employeeId), eq("PROJECT_ALLOCATED"), any(), contains("Phoenix"), any());

        ProjectAllocationRequest quiet = request(employeeId, 30, start, end);
        quiet.setSkipNotification(true);
        service.allocate(HR_EMAIL, quiet);
        verifyNoMoreInteractions(notificationService);
    }

    // ---- ONEHR-1167/1169/1173: rules about the person ----

    private void assertAllocateRefused(Employee e, LocalDate from, LocalDate to, String expected) {
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(activeProject()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(e));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.allocate(HR_EMAIL, request(employeeId, 50, from, to)));
        assertTrue(ex.getMessage().contains(expected), ex.getMessage());
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void allocate_beforeTheDateOfJoining_isRefused() {
        Employee e = employee(employeeId);
        e.setJoiningDate(start.plusDays(1));
        assertAllocateRefused(e, start, end, "date of joining");
    }

    @Test
    void allocate_exitedEmployee_isRefused() {
        Employee e = employee(employeeId);
        e.setLastWorkingDay(LocalDate.now().minusDays(1));
        assertAllocateRefused(e, start, end, "has exited");
    }

    @Test
    void allocate_lastWorkingDayToday_isRefused() {
        Employee e = employee(employeeId);
        e.setLastWorkingDay(LocalDate.now());
        assertAllocateRefused(e, start, end, "last working day");
    }

    @Test
    void allocate_managerApprovedLastDayTodayAwaitingHr_isRefused() {
        when(exitCaseRepository.findFirstByEmployeeUserIdAndStatusIn(employeeId, List.of(ExitCase.PENDING_HR)))
                .thenReturn(Optional.of(ExitCase.builder().employeeUserId(employeeId).status(ExitCase.PENDING_HR)
                        .managerDecision("APPROVED").managerLwd(LocalDate.now()).build()));
        assertAllocateRefused(employee(employeeId), start, end, "last working day");
    }

    @Test
    void allocate_sameProjectForOverlappingDates_isRefused() {
        when(allocationRepository.findByEmployeeUserIdIn(List.of(employeeId))).thenReturn(List.of(ProjectAllocation.builder()
                .employeeUserId(employeeId).projectId(projectId).capacityPercent(50).startDate(start).endDate(end).build()));
        assertAllocateRefused(employee(employeeId), end, end.plusDays(10), "already allocated");
    }

    @Test
    void update_extension_stopsAtTheProjectEndAndAtAnotherAllocation() {
        ProjectAllocation mine = stored(40, start, end, null);
        ProjectAllocation later = stored(40, end.plusDays(10), end.plusDays(20), null);
        Project project = activeProject();
        project.setEndDate(end.plusDays(30));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee(employeeId)));
        when(allocationRepository.findByEmployeeUserIdIn(any())).thenReturn(List.of(mine, later));

        assertThrows(IllegalArgumentException.class, () -> service.update(HR_EMAIL, mine.getId(), change(null, end.plusDays(31), null, false)));
        assertThrows(IllegalArgumentException.class, () -> service.update(HR_EMAIL, mine.getId(), change(null, end.plusDays(10), null, false)));
        service.update(HR_EMAIL, mine.getId(), change(null, end.plusDays(9), null, false));
        assertEquals(end.plusDays(9), mine.getEndDate());
    }
}
