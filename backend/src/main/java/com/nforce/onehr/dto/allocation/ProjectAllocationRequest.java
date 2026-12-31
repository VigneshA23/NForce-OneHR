package com.nforce.onehr.dto.allocation;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.util.UUID;

/** US-B04: single-employee project allocation request. */
@Getter @Setter
public class ProjectAllocationRequest {

    @NotNull(message = "Employee is required")
    private UUID employeeId;

    @NotNull(message = "Project is required")
    private UUID projectId;

    @NotNull(message = "Capacity percent is required")
    @Min(value = 1, message = "Capacity percent must be between 1 and 100")
    @Max(value = 100, message = "Capacity percent must be between 1 and 100")
    private Integer capacityPercent;

    @NotNull(message = "Start date is required")
    private LocalDate startDate;

    /** Optional: blank runs to the project's end date, or stays ongoing if the project has none. */
    private LocalDate endDate;

    /** US-B06: resubmit with true to persist despite an over-100% warning. */
    private boolean confirm;

    /** Set by the opportunity flow, which tells the employee itself: one notification per event. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private boolean skipNotification;

    /** Set by the opportunity flow, which ends the bench period itself. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private boolean skipBenchEnd;
}
