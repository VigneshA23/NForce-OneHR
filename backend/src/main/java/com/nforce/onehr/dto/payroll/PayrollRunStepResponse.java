package com.nforce.onehr.dto.payroll;

import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;
import java.util.UUID;

/** PRK-02 — one card of the Run Payroll panel. {@code lastChangedAt} is null while nothing has changed ("No Action taken"). */
@Getter
@Builder
public class PayrollRunStepResponse {
    private String stepKey;
    private String label;
    private String status;
    private LocalDateTime lastChangedAt;
    private UUID lastChangedBy;
    private String lastChangedByName;
    private LocalDateTime completedAt;
    private UUID completedBy;
    private String completedByName;
}
