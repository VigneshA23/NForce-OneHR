package com.nforce.onehr.service;

import com.nforce.onehr.dto.allocation.BulkAllocationResponse;
import com.nforce.onehr.dto.allocation.BulkAllocationResponse.AllocationResult;
import com.nforce.onehr.dto.allocation.BulkProjectAllocationRequest;
import com.nforce.onehr.dto.allocation.EmployeeCapacityResponse;
import com.nforce.onehr.dto.allocation.ProjectAllocationRequest;
import com.nforce.onehr.dto.allocation.ProjectAllocationResponse;
import com.nforce.onehr.dto.allocation.UtilizationReportPoint;
import com.nforce.onehr.dto.EmployeeResponse;
import com.nforce.onehr.entity.BenchStatus;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Project;
import com.nforce.onehr.entity.ProjectAllocation;
import com.nforce.onehr.entity.ProjectStatus;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.BenchStatusRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ProjectAllocationRepository;
import com.nforce.onehr.repository.ProjectRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.nforce.onehr.dto.allocation.ProjectAllocationUpdateRequest;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Single source of truth for project-allocation validation (US-B04 create / US-B06 over-allocation
 * warning): {@link #validate} holds the hard rules, {@link #allocatedCapacity} is the one capacity
 * aggregation behind the soft over-100% warning, and {@link #requireCanAllocate} (US-B03) the one
 * place that decides who may allocate.
 * {@link #allocate} (single) and {@link #bulkAllocate} (US-B10) both call it instead of
 * re-implementing the rule — do not duplicate this logic in a new allocation path.
 *
 * <p>{@link #capacityView} (US-B05, filterable by {@link #capacityView} since US-B13) is the team
 * capacity read path. Its visibility is deliberately the same hierarchy rule {@link LeaveService}
 * uses for approvals — {@link DirectReportScopeService}'s direct-report set for a plain Manager,
 * unrestricted only for holders of project_allocations:VIEW:ALL (HR_ADMIN/SUPER_ADMIN by default) —
 * so a Manager's department/project filters can only
 * narrow that set further, never substitute for it.
 */
@Service
@RequiredArgsConstructor
public class ProjectAllocationService {

    private final ProjectAllocationRepository allocationRepository;
    private final EmployeeRepository employeeRepository;
    private final ProjectRepository projectRepository;
    private final UserRepository userRepository;
    private final DirectReportScopeService directReportScopeService;
    private final EffectivePermissionService effectivePermissionService;
    private final BenchStatusRepository benchStatusRepository;
    private final EmployeeService employeeService;

    @Transactional
    public ProjectAllocationResponse allocate(String actorEmail, ProjectAllocationRequest req) {
        Project project = findProject(req.getProjectId());
        User actor = resolveUser(actorEmail);
        requireCanAllocate(actor, project);
        Employee employee = findEmployee(req.getEmployeeId());
        requireInScope(actor, employee.getUserId());
        validate(project, req.getStartDate(), req.getEndDate());
        int projected = allocatedCapacity(employee.getUserId(), req.getStartDate(), req.getEndDate()) + req.getCapacityPercent();
        String warning = overAllocationWarning(projected);
        ProjectAllocation allocation = build(employee.getUserId(), project, req.getCapacityPercent(),
                req.getStartDate(), req.getEndDate());
        // US-B06 soft block: over 100% is only persisted once the caller confirms; otherwise id stays null.
        if (warning == null || req.isConfirm()) {
            allocation = allocationRepository.save(allocation);
        }
        return toResponse(allocation, employee, project, projected, warning);
    }

    /**
     * US-B04/B05/B06/B10: the one capacity aggregation — total capacity% of the employee's active
     * allocations overlapping [startDate, endDate]. Every capacity check must go through here.
     * ponytail: sums every overlapping row even if those rows don't overlap each other (over-reports
     * for a long range); switch to a per-day peak if that produces false warnings in practice.
     */
    public int allocatedCapacity(UUID employeeUserId, LocalDate startDate, LocalDate endDate) {
        return (int) allocationRepository.sumOverlappingCapacity(employeeUserId, startDate, endDate);
    }

    private static String overAllocationWarning(int projectedPercent) {
        return projectedPercent > 100
                ? "Employee would be allocated " + projectedPercent + "% for this date range (over 100%)"
                : null;
    }

    /**
     * US-B03: edit or release (actualEndDate) an allocation. The ownership gate runs against the
     * allocation's own project, so a Manager can only touch allocations on projects they own.
     */
    @Transactional
    public ProjectAllocationResponse update(String actorEmail, UUID allocationId, ProjectAllocationUpdateRequest req) {
        ProjectAllocation allocation = allocationRepository.findById(allocationId)
                .orElseThrow(() -> new NoSuchElementException("Allocation not found"));
        Project project = findProject(allocation.getProjectId());
        requireCanAllocate(resolveUser(actorEmail), project);
        if (req.getCapacityPercent() != null) allocation.setCapacityPercent(req.getCapacityPercent());
        if (req.getEndDate() != null) allocation.setEndDate(req.getEndDate());
        if (req.getActualEndDate() != null) allocation.setActualEndDate(req.getActualEndDate());
        LocalDate end = allocation.getEndDate();
        if (end.isBefore(allocation.getStartDate())
                || (allocation.getActualEndDate() != null && allocation.getActualEndDate().isBefore(allocation.getStartDate()))) {
            throw new IllegalArgumentException("End date cannot be before start date");
        }
        Employee employee = findEmployee(allocation.getEmployeeUserId());
        return toResponse(allocationRepository.save(allocation), employee, project,
                allocatedCapacity(employee.getUserId(), allocation.getStartDate(), end), null);
    }

    /** US-B10: project/capacity/dates are shared across the request; each employee is still validated on its own. */
    @Transactional
    public BulkAllocationResponse bulkAllocate(String actorEmail, BulkProjectAllocationRequest req) {
        Project project = findProject(req.getProjectId());
        // Whole-request gate, not a per-employee failure: the caller either owns the project or doesn't.
        User actor = resolveUser(actorEmail);
        requireCanAllocate(actor, project);
        Set<UUID> scope = allocatableIds(actor);
        List<AllocationResult> results = new ArrayList<>();
        for (UUID employeeId : req.getEmployeeIds()) {
            try {
                Employee employee = findEmployee(employeeId);
                if (scope != null && !scope.contains(employee.getUserId())) throw OUT_OF_SCOPE.get();
                validate(project, req.getStartDate(), req.getEndDate());
                String warning = overAllocationWarning(
                        allocatedCapacity(employee.getUserId(), req.getStartDate(), req.getEndDate()) + req.getCapacityPercent());
                if (warning != null && !req.isConfirm()) {
                    results.add(AllocationResult.warning(employeeId, warning));
                    continue;
                }
                allocationRepository.save(build(employee.getUserId(), project,
                        req.getCapacityPercent(), req.getStartDate(), req.getEndDate()));
                results.add(AllocationResult.success(employeeId));
            } catch (RuntimeException e) {
                results.add(AllocationResult.failed(employeeId, e.getMessage()));
            }
        }
        return BulkAllocationResponse.builder().results(results).build();
    }

    /**
     * US-B03: only the project's owner or a holder of project_allocations:CREATE:ALL
     * (HR_ADMIN/SUPER_ADMIN by default) may create or edit allocations against it. Enforced here rather than in the UI, so every allocation path (single, bulk,
     * opportunity close) is covered — any future allocation-edit path must call this too.
     */
    private void requireCanAllocate(User actor, Project project) {
        if (effectivePermissionService.hasAuthority(actor, "project_allocations:CREATE:ALL")) return;
        if (project.getOwnerEmployeeId() == null || !project.getOwnerEmployeeId().equals(actor.getId())) {
            throw new AccessDeniedException(
                    "Only the project owner or HR can allocate resources to \"" + project.getName() + "\"");
        }
    }

    private static final java.util.function.Supplier<AccessDeniedException> OUT_OF_SCOPE =
            () -> new AccessDeniedException("You can only allocate employees within your permitted scope");

    /** null = every employee (project_allocations:CREATE:ALL); otherwise the actor's current direct reports (TEAM). */
    private Set<UUID> allocatableIds(User actor) {
        return effectivePermissionService.hasAuthority(actor, "project_allocations:CREATE:ALL")
                ? null : directReportScopeService.directReportIds(actor.getEmail());
    }

    private void requireInScope(User actor, UUID employeeUserId) {
        Set<UUID> ids = allocatableIds(actor);
        if (ids != null && !ids.contains(employeeUserId)) throw OUT_OF_SCOPE.get();
    }

    /** Employees the actor may pick on the allocation page: everyone for CREATE:ALL, direct reports for CREATE:TEAM. */
    @Transactional(readOnly = true)
    public List<EmployeeResponse> allocatableEmployees(String actorEmail) {
        Set<UUID> ids = allocatableIds(resolveUser(actorEmail));
        return ids == null ? employeeService.listEmployees() : employeeService.listEmployees(ids);
    }

    /** Hard rules (4xx). Over-allocation is deliberately NOT here — it's a soft warning (US-B06). */
    private static void validate(Project project, LocalDate startDate, LocalDate endDate) {
        // An expired project is closed even if the daily sweep hasn't flipped its status yet.
        boolean expired = project.getEndDate() != null && project.getEndDate().isBefore(LocalDate.now());
        if (project.getStatus() != ProjectStatus.ACTIVE || expired) {
            throw new IllegalArgumentException("Project \"" + project.getName() + "\" is not active");
        }
        if (endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("End date cannot be before start date");
        }
    }

    private static ProjectAllocation build(UUID employeeUserId, Project project, Integer capacityPercent,
                                           LocalDate startDate, LocalDate endDate) {
        return ProjectAllocation.builder()
                .employeeUserId(employeeUserId)
                .projectId(project.getId())
                .capacityPercent(capacityPercent)
                .startDate(startDate)
                .endDate(endDate)
                .build();
    }

    /**
     * US-B05 team capacity view, extended by US-B13 with optional {@code departmentId}/{@code
     * projectId} filters that combine with AND. Visibility is resolved exactly once, up front, via
     * {@link DirectReportScopeService} (the same hierarchy query Leave approvals is built on) as a
     * set of allowed employee ids, which {@code projectId} can only narrow further by intersection
     * — never widen, never replace — so a Manager can never see outside their own direct reports
     * no matter which filters are supplied. Only project_allocations:VIEW:ALL holders get no such set at all.
     */
    @Transactional(readOnly = true)
    public List<EmployeeCapacityResponse> capacityView(String actorEmail, UUID departmentId, UUID projectId) {
        User actor = resolveUser(actorEmail);

        // null = unrestricted (project_allocations:VIEW:ALL only); any other value is the hard ceiling
        // every further filter gets intersected into, never unioned or bypassed.
        Set<UUID> allowedIds = null;
        if (!effectivePermissionService.hasAuthority(actor, "project_allocations:VIEW:ALL")) {
            allowedIds = directReportScopeService.directReportIds(actorEmail);
            if (allowedIds.isEmpty()) {
                return List.of();
            }
        }

        if (projectId != null) {
            Set<UUID> projectEmployeeIds = new HashSet<>(allocationRepository.findDistinctEmployeeUserIdsByProjectId(projectId));
            allowedIds = allowedIds == null ? projectEmployeeIds : intersect(allowedIds, projectEmployeeIds);
            if (allowedIds.isEmpty()) {
                return List.of();
            }
        }

        List<Employee> employees = allowedIds != null
                ? employeeRepository.findAllById(allowedIds)
                : employeeRepository.findAll();
        employees = employees.stream()
                .filter(e -> e.getUser() == null || e.getUser().getDeletedAt() == null)
                .filter(e -> departmentId == null || (e.getDepartment() != null && departmentId.equals(e.getDepartment().getId())))
                .toList();
        if (employees.isEmpty()) {
            return List.of();
        }

        List<UUID> employeeIds = employees.stream().map(Employee::getUserId).toList();
        List<ProjectAllocation> allocations = allocationRepository.findByEmployeeUserIdIn(employeeIds);
        Map<UUID, Project> projectsById = projectRepository
                .findAllById(allocations.stream().map(ProjectAllocation::getProjectId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Project::getId, p -> p));

        // "Across all their active projects": today falls within the allocation's date range, and
        // the project itself hasn't since gone ON_HOLD/CLOSED — a past-dated or now-closed-project
        // allocation row no longer reflects the employee's current load, so it's excluded here
        // rather than left for the UI to filter (keeps totalCapacityPercent and the allocations
        // breakdown list always consistent with each other).
        LocalDate today = LocalDate.now();
        Map<UUID, List<ProjectAllocation>> allocationsByEmployee = allocations.stream()
                .filter(a -> isCurrentlyActive(a, projectsById.get(a.getProjectId()), today))
                .collect(Collectors.groupingBy(ProjectAllocation::getEmployeeUserId));

        Set<UUID> onBenchEmployeeIds = new HashSet<>(
                benchStatusRepository.findByActiveTrueAndEmployeeUserIdIn(employeeIds).stream()
                        .map(BenchStatus::getEmployeeUserId)
                        .toList());

        return employees.stream()
                .map(e -> toCapacityResponse(e, allocationsByEmployee.getOrDefault(e.getUserId(), List.of()),
                        projectsById, onBenchEmployeeIds.contains(e.getUserId())))
                .toList();
    }

    private static boolean isCurrentlyActive(ProjectAllocation allocation, Project project, LocalDate today) {
        return project != null && project.getStatus() == ProjectStatus.ACTIVE
                && !today.isBefore(allocation.getStartDate()) && !today.isAfter(allocation.getEndDate());
    }

    private EmployeeCapacityResponse toCapacityResponse(Employee e, List<ProjectAllocation> allocations,
                                                          Map<UUID, Project> projectsById, boolean onBench) {
        List<EmployeeCapacityResponse.AllocationSummary> summaries = allocations.stream()
                .map(a -> EmployeeCapacityResponse.AllocationSummary.builder()
                        .projectId(a.getProjectId())
                        .projectName(Optional.ofNullable(projectsById.get(a.getProjectId())).map(Project::getName).orElse(null))
                        .capacityPercent(a.getCapacityPercent())
                        .startDate(a.getStartDate())
                        .endDate(a.getEndDate())
                        .build())
                .toList();
        return EmployeeCapacityResponse.builder()
                .employeeId(e.getUserId())
                .employeeName(e.getFullName())
                .departmentId(e.getDepartment() != null ? e.getDepartment().getId() : null)
                .departmentName(e.getDepartment() != null ? e.getDepartment().getName() : null)
                .totalCapacityPercent(allocations.stream().mapToInt(ProjectAllocation::getCapacityPercent).sum())
                .allocations(summaries)
                .onBench(onBench)
                .build();
    }

    public enum UtilizationGranularity { WEEK, MONTH }

    /**
     * HR org utilization report: total committed capacity across every non-bench employee, as a
     * time series over {@code [startDate, endDate]} bucketed by {@code granularity}. Org-wide only
     * — unlike {@link #capacityView}, there is no Manager/direct-report variant, so visibility is
     * a hard gate on {@code project_allocations:VIEW:ALL} rather than a narrowable scope.
     *
     * <p>Each period's figures are a snapshot as of that period's last day ({@code periodEnd}),
     * reusing the same two simplifications {@link #capacityView} already makes for "today": only
     * allocations against a currently-ACTIVE project count (this schema has no historical
     * project-status log), and "on bench" is resolved from {@link BenchStatus}'s own date range —
     * extended here to closed episodes too, since a past period's exclusion depends on bench
     * status AT that date, not on whether the episode is still open today.
     */
    @Transactional(readOnly = true)
    public List<UtilizationReportPoint> utilizationReport(String actorEmail, LocalDate startDate, LocalDate endDate,
                                                            UtilizationGranularity granularity) {
        User actor = resolveUser(actorEmail);
        if (!effectivePermissionService.hasAuthority(actor, "project_allocations:VIEW:ALL")) {
            throw new AccessDeniedException("Only HR can view the organization utilization report");
        }
        if (endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("End date cannot be before start date");
        }

        List<UUID> employeeIds = employeeRepository.findAll().stream()
                .filter(e -> e.getUser() == null || e.getUser().getDeletedAt() == null)
                .map(Employee::getUserId)
                .toList();

        List<ProjectAllocation> allocations = allocationRepository.findByEmployeeUserIdIn(employeeIds);
        Map<UUID, Project> projectsById = projectRepository
                .findAllById(allocations.stream().map(ProjectAllocation::getProjectId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Project::getId, p -> p));
        List<ProjectAllocation> activeProjectAllocations = allocations.stream()
                .filter(a -> {
                    Project p = projectsById.get(a.getProjectId());
                    return p != null && p.getStatus() == ProjectStatus.ACTIVE;
                })
                .toList();

        List<BenchStatus> benchEpisodes = benchStatusRepository.findByEmployeeUserIdIn(employeeIds);

        List<UtilizationReportPoint> points = new ArrayList<>();
        for (LocalDate[] period : buildPeriods(startDate, endDate, granularity)) {
            LocalDate periodEnd = period[1];
            Set<UUID> onBenchAtPeriodEnd = benchEpisodes.stream()
                    .filter(b -> isOnBenchAt(b, periodEnd))
                    .map(BenchStatus::getEmployeeUserId)
                    .collect(Collectors.toSet());

            int total = activeProjectAllocations.stream()
                    .filter(a -> !onBenchAtPeriodEnd.contains(a.getEmployeeUserId()))
                    .filter(a -> !periodEnd.isBefore(a.getStartDate()) && !periodEnd.isAfter(a.getEndDate()))
                    .mapToInt(ProjectAllocation::getCapacityPercent)
                    .sum();
            long headcount = employeeIds.stream().filter(id -> !onBenchAtPeriodEnd.contains(id)).count();

            points.add(UtilizationReportPoint.builder()
                    .periodStart(period[0])
                    .periodEnd(periodEnd)
                    .periodLabel(periodLabel(period[0], periodEnd, granularity))
                    .totalAllocationPercent(total)
                    .employeeCount((int) headcount)
                    .averageUtilizationPercent(headcount == 0 ? 0.0 : Math.round(total * 10000.0 / headcount) / 100.0)
                    .build());
        }
        return points;
    }

    private static boolean isOnBenchAt(BenchStatus b, LocalDate refDate) {
        return !refDate.isBefore(b.getStartDate()) && (b.getEndDate() == null || !refDate.isAfter(b.getEndDate()));
    }

    /** Each element is {periodStart, periodEnd}, in chronological order, clipped to [startDate, endDate]. */
    private static List<LocalDate[]> buildPeriods(LocalDate startDate, LocalDate endDate, UtilizationGranularity granularity) {
        List<LocalDate[]> periods = new ArrayList<>();
        if (granularity == UtilizationGranularity.WEEK) {
            // Rolling 7-day buckets from startDate — not aligned to the ISO calendar week, since
            // nothing here depends on Monday being a boundary.
            LocalDate cursor = startDate;
            while (!cursor.isAfter(endDate)) {
                LocalDate periodEnd = cursor.plusDays(6);
                if (periodEnd.isAfter(endDate)) periodEnd = endDate;
                periods.add(new LocalDate[]{cursor, periodEnd});
                cursor = cursor.plusDays(7);
            }
        } else {
            YearMonth cursor = YearMonth.from(startDate);
            YearMonth last = YearMonth.from(endDate);
            while (!cursor.isAfter(last)) {
                LocalDate periodStart = cursor.atDay(1).isBefore(startDate) ? startDate : cursor.atDay(1);
                LocalDate periodEnd = cursor.atEndOfMonth().isAfter(endDate) ? endDate : cursor.atEndOfMonth();
                periods.add(new LocalDate[]{periodStart, periodEnd});
                cursor = cursor.plusMonths(1);
            }
        }
        return periods;
    }

    private static final DateTimeFormatter MONTH_LABEL = DateTimeFormatter.ofPattern("MMM yyyy");

    private static String periodLabel(LocalDate periodStart, LocalDate periodEnd, UtilizationGranularity granularity) {
        return granularity == UtilizationGranularity.MONTH
                ? YearMonth.from(periodEnd).format(MONTH_LABEL)
                : periodStart + " to " + periodEnd;
    }

    private static Set<UUID> intersect(Set<UUID> a, Set<UUID> b) {
        Set<UUID> result = new HashSet<>(a);
        result.retainAll(b);
        return result;
    }

    private User resolveUser(String actorEmail) {
        return userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private Employee findEmployee(UUID employeeId) {
        return employeeRepository.findById(employeeId)
                .orElseThrow(() -> new NoSuchElementException("Employee not found"));
    }

    private Project findProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NoSuchElementException("Project not found"));
    }

    private ProjectAllocationResponse toResponse(ProjectAllocation a, Employee employee, Project project,
                                                 int projectedCapacityPercent, String warning) {
        return ProjectAllocationResponse.builder()
                .id(a.getId())
                .employeeId(employee.getUserId())
                .employeeName(employee.getFullName())
                .projectId(project.getId())
                .projectName(project.getName())
                .capacityPercent(a.getCapacityPercent())
                .startDate(a.getStartDate())
                .endDate(a.getEndDate())
                .actualEndDate(a.getActualEndDate())
                .projectedCapacityPercent(projectedCapacityPercent)
                .warning(warning)
                .build();
    }
}
