package com.nforce.onehr.dto.payroll;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

import java.util.UUID;

/** PRK-04 — sets how one joiner / leaver is paid in a run; applies at the next Process Payroll. */
@Getter @Setter
public class SetPayActionRequest {
    @NotNull
    private UUID employeeId;
    @NotBlank
    @Pattern(regexp = "PAY|HOLD|ARREARS_NEXT", message = "action must be PAY, HOLD or ARREARS_NEXT")
    private String action;
    private String comment;
}
