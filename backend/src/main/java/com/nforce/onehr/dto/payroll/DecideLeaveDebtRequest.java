package com.nforce.onehr.dto.payroll;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

/** V365 — HR's decision on a run's LEAVE_DEBT review item (leave taken beyond credits that will never arrive). */
@Getter
@Setter
public class DecideLeaveDebtRequest {

    @NotBlank
    @Pattern(regexp = "MARK_LOP|WAIVE", message = "decision must be MARK_LOP or WAIVE")
    private String decision;

    /** Required when decision is WAIVE. */
    private String comment;
}
