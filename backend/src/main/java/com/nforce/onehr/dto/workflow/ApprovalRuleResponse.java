package com.nforce.onehr.dto.workflow;

import lombok.Builder;
import lombok.Data;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Data @Builder
public class ApprovalRuleResponse {
    private UUID id;
    private String ruleName;
    private String requestType;
    private String conditionField;
    private String operator;
    private String conditionValue;
    private List<String> approvalStages;
    private boolean active;
    /** LV-12 (LEAVE only): the leave type the rule is limited to (null = every type) and its name. */
    private UUID leaveTypeId;
    private String leaveTypeName;
    /** LV-12 (LEAVE only): order among active LEAVE rules (lower first). */
    private Integer priority;
    /** LV-12 (LEAVE only): the levels in order; empty for other request types. */
    private List<ApprovalRuleLevelDto> levels;
    private String createdByName;
    private Instant createdAt;
    private String updatedByName;
    private Instant updatedAt;
}
