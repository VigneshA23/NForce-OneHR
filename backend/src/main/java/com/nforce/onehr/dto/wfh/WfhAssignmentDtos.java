package com.nforce.onehr.dto.wfh;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * WFH-02: payloads for assigning Work From Home policies to employees. Same shapes as the leave plan
 * assignment (LV-01), so the two screens and clients read alike.
 */
public final class WfhAssignmentDtos {

    private WfhAssignmentDtos() {}

    /** One individual, effective-dated assignment. {@code status} is CURRENT, FUTURE or HISTORICAL. */
    public record AllocationDto(UUID id, UUID employeeUserId, UUID policyId, String policyName,
                                LocalDate effectiveFrom, LocalDate effectiveTo, String status, LocalDateTime createdAt) {}

    /** An employee with the policy they are on today and why (ALLOCATION, RULE or DEFAULT). */
    public record EmployeeRow(UUID employeeUserId, String employeeCode, String fullName, boolean active,
                              UUID departmentId, String departmentName, UUID locationId, String locationName,
                              UUID policyId, String policyName, String source, String ruleName,
                              AllocationDto currentAllocation, AllocationDto upcomingAllocation) {}

    /** A stretch of time an employee was assigned a policy by a rule. */
    public record RuleStint(UUID policyId, String policyName, String ruleName, LocalDate effectiveFrom, LocalDate effectiveTo) {}

    /** Everything about one employee: individual assignments and rule-based history, newest first. */
    public record EmployeeDetail(EmployeeRow employee, List<AllocationDto> history, List<RuleStint> ruleHistory) {}

    /** Which policy applies to an employee on a date, and why. */
    public record ResolutionDto(LocalDate date, UUID policyId, String policyName, String source, String ruleName) {}

    public record AllocateRequest(@NotNull UUID employeeUserId, @NotNull UUID policyId,
                                  @NotNull LocalDate effectiveFrom, LocalDate effectiveTo) {}

    public record UpdateAllocationRequest(@NotNull UUID policyId, @NotNull LocalDate effectiveFrom, LocalDate effectiveTo) {}

    public record BulkAllocateRequest(@NotEmpty List<UUID> employeeUserIds, @NotNull UUID policyId,
                                      @NotNull LocalDate effectiveFrom, LocalDate effectiveTo) {}

    public record BulkRemoveRequest(@NotEmpty List<UUID> employeeUserIds) {}

    public record ConflictCheckRequest(@NotEmpty List<UUID> employeeUserIds, @NotNull LocalDate effectiveFrom,
                                       LocalDate effectiveTo, UUID excludeAllocationId) {}
}
