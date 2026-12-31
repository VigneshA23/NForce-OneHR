package com.nforce.onehr.dto.workflow;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/**
 * LV-12: one level of a LEAVE rule. In a request: {@code approverType} (REPORTING_MANAGER, SKIP_LEVEL_MANAGER,
 * HR or USER), {@code approverUserId} (USER only) and {@code slaHours} (optional, 1–720). In a response the
 * named user's name and a readable label are filled in as well.
 */
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ApprovalRuleLevelDto {
    private String approverType;
    private UUID approverUserId;
    private Integer slaHours;
    /** Response only: the named user's name (USER levels). */
    private String approverName;
    /** Response only: e.g. "Reporting manager", "HR", "Ravi Kumar". */
    private String label;
}
