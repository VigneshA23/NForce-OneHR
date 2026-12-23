package com.nforce.onehr.controller;

import com.nforce.onehr.dto.assignments.AssignmentBulkResultResponse;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.AllocateRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.AllocationDto;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.BulkAllocateRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.BulkRemoveRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.ConflictCheckRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.EmployeeDetail;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.EmployeeRow;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.ResolutionDto;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.UpdateAllocationRequest;
import com.nforce.onehr.service.WfhPolicyAssignmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * WFH-02: who is on which Work From Home policy. Individual, effective-dated assignments are managed
 * here; assignment by rule uses the shared {@code /api/assignment-rules} endpoints with the
 * WFH_POLICY domain. Same permission as the policies themselves.
 */
@RestController
@RequestMapping("/api/wfh-policy-assignments")
@RequiredArgsConstructor
public class WfhPolicyAssignmentController {

    private final WfhPolicyAssignmentService assignmentService;

    @GetMapping("/employees")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public List<EmployeeRow> employees() {
        return assignmentService.employees();
    }

    @GetMapping("/employees/{employeeUserId}")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public EmployeeDetail employee(@PathVariable UUID employeeUserId) {
        return assignmentService.employee(employeeUserId);
    }

    /** The policy that applies to the employee on a date, and why. */
    @GetMapping("/employees/{employeeUserId}/resolve")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public ResolutionDto resolve(@PathVariable UUID employeeUserId,
                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return assignmentService.resolve(employeeUserId, date);
    }

    @PostMapping("/allocations")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public ResponseEntity<AllocationDto> allocate(@Valid @RequestBody AllocateRequest req, Principal principal) {
        return ResponseEntity.status(HttpStatus.CREATED).body(assignmentService.allocate(req, principal.getName()));
    }

    @PutMapping("/allocations/{id}")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public AllocationDto update(@PathVariable UUID id, @Valid @RequestBody UpdateAllocationRequest req, Principal principal) {
        return assignmentService.update(id, req, principal.getName());
    }

    @DeleteMapping("/allocations/{id}")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public ResponseEntity<Void> remove(@PathVariable UUID id, Principal principal) {
        assignmentService.remove(id, principal.getName());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/allocations/bulk")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public AssignmentBulkResultResponse bulkAllocate(@Valid @RequestBody BulkAllocateRequest req, Principal principal) {
        return assignmentService.bulkAllocate(req, principal.getName());
    }

    @PostMapping("/allocations/bulk-remove")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public AssignmentBulkResultResponse bulkRemove(@Valid @RequestBody BulkRemoveRequest req, Principal principal) {
        return assignmentService.bulkRemove(req, principal.getName());
    }

    @PostMapping("/allocations/check-conflicts")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public Map<UUID, AllocationDto> checkConflicts(@Valid @RequestBody ConflictCheckRequest req) {
        return assignmentService.checkConflicts(req);
    }
}
