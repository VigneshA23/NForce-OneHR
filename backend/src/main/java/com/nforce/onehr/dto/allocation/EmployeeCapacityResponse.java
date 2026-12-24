package com.nforce.onehr.dto.allocation;

import lombok.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** US-B05/US-B13: one employee's project allocations and total committed capacity. */
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class EmployeeCapacityResponse {
    private UUID employeeId;
    private String employeeName;
    private UUID departmentId;
    private String departmentName;
    /** Allocations running today; ended and upcoming ones are listed but not counted. */
    private int totalCapacityPercent;
    private List<AllocationSummary> allocations;
    /** True when the employee has an active {@code BenchStatus} row — drives the "no bench status"
     *  amber-flag exception on the manager capacity view (an under-100% total is expected, not
     *  unaccounted, while the employee is intentionally on bench). */
    private boolean onBench;

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class AllocationSummary {
        private UUID id;
        private UUID projectId;
        private String projectName;
        private Integer capacityPercent;
        private LocalDate startDate;
        private LocalDate endDate;
        /** Set when the allocation was released before its planned end. */
        private LocalDate actualEndDate;
        /** The viewer may edit, release or remove this allocation (HR, or the owner of its project). */
        private boolean editable;
    }
}
