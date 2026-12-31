package com.nforce.onehr.dto.workflow;

import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * What the rule builder form is allowed to offer right now — backed entirely by
 * ApprovalRuleService's SUPPORTED_* constants, so adding Leave/Regularization/Asset support in a
 * later phase is a backend constant change picked up automatically here, never a frontend
 * redeploy just to unlock a new dropdown option.
 */
@Data @Builder
public class ApprovalRuleMetadataResponse {
    private List<String> requestTypes;
    /** Condition fields allowed per request type, e.g. {"EXPENSE": ["AMOUNT"]}. */
    private Map<String, List<String>> conditionFieldsByRequestType;
    private List<String> operators;
    /** Every value a stage may hold: MANAGER, HR_ADMIN, SUPER_ADMIN, then active custom role codes. */
    private List<String> approvalRoles;
    /** approvalRoles' code -> display name (a custom role's code isn't meant for display). */
    private Map<String, String> approvalRoleLabels;
    /** LV-12: options for a LEAVE rule — active leave types, level kinds, and who may be named at a level. */
    private List<Option> leaveTypes;
    private List<Option> leaveLevelTypes;
    private List<Option> leaveApprovers;

    /** A value and its label (an id and a name for leave types and users; a code and a label for level kinds). */
    public record Option(String value, String label) {}
}
