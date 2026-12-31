package com.nforce.onehr.dto.payroll;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

/** PRK-01 — Unlock needs a reason, which is kept in the run's activity history. */
@Getter
@Setter
public class UnlockRunRequest {

    @NotBlank
    private String reason;
}
