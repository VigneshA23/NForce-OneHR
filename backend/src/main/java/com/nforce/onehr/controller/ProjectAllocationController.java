package com.nforce.onehr.controller;

import com.nforce.onehr.dto.allocation.BulkAllocationResponse;
import com.nforce.onehr.dto.allocation.BulkProjectAllocationRequest;
import com.nforce.onehr.dto.allocation.EmployeeCapacityResponse;
import com.nforce.onehr.dto.allocation.ProjectAllocationRequest;
import com.nforce.onehr.dto.allocation.ProjectAllocationResponse;
import com.nforce.onehr.dto.allocation.ProjectAllocationUpdateRequest;
import com.nforce.onehr.dto.allocation.UtilizationReportPoint;
import com.nforce.onehr.service.ProjectAllocationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/allocations")
@RequiredArgsConstructor
public class ProjectAllocationController {

    private final ProjectAllocationService service;

    /**
     * US-B04: single-employee allocation — the baseline {@link ProjectAllocationService} validates for both this and bulk.
     * Managers may call it, but the service only lets them through for projects they own (US-B03).
     * US-B06: 201 when saved; 200 + {@code warning} (nothing saved) when it would push the employee
     * over 100% — resubmit with confirm=true. Intentionally a soft block, not a 4xx.
     */
    @PostMapping
    @PreAuthorize("hasAuthority('project_allocations:CREATE:TEAM')")
    public ResponseEntity<ProjectAllocationResponse> allocate(@Valid @RequestBody ProjectAllocationRequest req, Principal principal) {
        ProjectAllocationResponse res = service.allocate(principal.getName(), req);
        return ResponseEntity.status(res.getId() != null ? HttpStatus.CREATED : HttpStatus.OK).body(res);
    }

    /** Employee picker for the allocation page, scoped like allocate itself (direct reports for TEAM, everyone for ALL). */
    @GetMapping("/employees")
    @PreAuthorize("hasAuthority('project_allocations:CREATE:TEAM')")
    public List<com.nforce.onehr.dto.EmployeeResponse> employees(Principal principal) {
        return service.allocatableEmployees(principal.getName());
    }

    /** US-B03: edit or release an allocation; the service only lets the project's owner or HR through. */
    @PatchMapping("/{id}")
    @PreAuthorize("hasAuthority('project_allocations:CREATE:TEAM')")
    public ProjectAllocationResponse update(@PathVariable UUID id, @Valid @RequestBody ProjectAllocationUpdateRequest req,
                                            Principal principal) {
        return service.update(principal.getName(), id, req);
    }

    /** Remove an allocation; same rule as edit, limited to people in the caller's scope. */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('project_allocations:CREATE:TEAM')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID id, Principal principal) {
        service.remove(principal.getName(), id);
    }

    /** US-B10: bulk-allocate the same project/capacity/date-range to multiple employees, with per-employee partial success. */
    @PostMapping("/bulk")
    @PreAuthorize("hasAuthority('project_allocations:CREATE:TEAM')")
    public BulkAllocationResponse bulkAllocate(@Valid @RequestBody BulkProjectAllocationRequest req, Principal principal) {
        return service.bulkAllocate(principal.getName(), req);
    }

    /**
     * US-B05/US-B13: a Manager's own team capacity (department/project filters optional, ANDed) —
     * the read a Manager needs for their own reports.
     */
    @GetMapping("/capacity")
    @PreAuthorize("hasAuthority('project_allocations:VIEW:TEAM')")
    public List<EmployeeCapacityResponse> capacity(@RequestParam(required = false) UUID departmentId,
                                                     @RequestParam(required = false) UUID projectId,
                                                     Principal principal) {
        return service.capacityView(principal.getName(), departmentId, projectId);
    }

    /**
     * HR org-wide utilization report: total committed capacity across the org, excluding anyone
     * on bench, as a time series over {@code [startDate, endDate]}. Org-wide only, so the gate is
     * {@code project_allocations:VIEW:ALL} rather than the TEAM-scoped {@link #capacity} endpoint's
     * authority — the service enforces the same check again, so a caller who somehow reaches the
     * method without it still gets an {@link org.springframework.security.access.AccessDeniedException}.
     */
    @GetMapping("/utilization")
    @PreAuthorize("hasAuthority('project_allocations:VIEW:ALL')")
    public List<UtilizationReportPoint> utilization(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "MONTH") ProjectAllocationService.UtilizationGranularity granularity,
            Principal principal) {
        return service.utilizationReport(principal.getName(), startDate, endDate, granularity);
    }
}
