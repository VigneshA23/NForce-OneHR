package com.nforce.onehr.service;

import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Splits the free-text {@code audit_log.action} values into the two slices the read API
 * exposes per role: HR Admin only ever sees {@link #HR_OPERATIONAL}; Super Admin sees both.
 * The split is by originating service (confirmed with product): everything logged by
 * AuthService/UserManagementService is access-control, everything else is HR-operational.
 *
 * <p>This is also the single source of truth for which actions are trackable in this feature
 * at all — the audit pages were narrowed from a system-wide trail to a personal activity
 * history, so pure authentication/session events (AuthService's login and password
 * self-service flows), self-service attendance punches (attendance check-in/out, web
 * clock-in requests and checkout), self-submitted requests (leave/expense/asset
 * submissions, regularization requests/edits), and HelpdeskService's ticket-created/replied
 * actions (self-submitted or mixed-sender, same treatment) are deliberately omitted from both
 * sets below — they never appear anywhere in the feature (table, cards, stats, or export),
 * since {@link AuditActionGroup#knownActions()} and every query in {@code AuditQueryService}
 * derive from {@link #allActions()}.
 */
public enum AuditActionCategory {

    ACCESS_CONTROL(Set.of(
            // UserManagementService — real admin actions performed ON another account (resets,
            // activation, removal). USER_CREATED belongs here too — creating a new user account
            // (with a role, not just an EMPLOYEE-only profile) is Super-Admin-only, unlike
            // USER_UPDATED, which is classified as HR_OPERATIONAL (Employee Management) instead
            // — see below. AuthService's login and password self-service events are intentionally
            // absent — see class Javadoc.
            "USER_CREATED", "PASSWORD_RESET", "USER_UNLOCKED",
            "USER_ACTIVATED", "USER_DEACTIVATED", "USER_SOFT_DELETED", "USER_RESTORED",
            // UserManagementService's role-change block, split out from the generic USER_UPDATED
            // it used to fall under (that one stays HR_OPERATIONAL for ordinary field edits) —
            // who holds admin privileges is access-control-sensitive in a way a routine profile
            // edit isn't, and deserves its own filterable/queryable action.
            "ROLE_CHANGED",
            // ProfileService — someone with employee_sensitive:VIEW opened another employee's
            // unmasked sensitive fields (field names only are recorded, never the values). The USER_
            // prefix keeps it in AuditActionGroup.ACCESS.
            "USER_SENSITIVE_DATA_VIEWED",
            // HISTORICAL rows only (the automatic MANAGER grant was retired in V269): MANAGER role auto-granted/revoked as reporting lines
            // change (not an admin's own action, but still access-control-sensitive; logged
            // against the actor who triggered the underlying manager-history change).
            "ROLE_AUTO_GRANTED", "ROLE_AUTO_REVOKED",
            // RoleAdminService — Roles & Permissions administration (target_id is null: roles have
            // no UUID; the role code/name is in the before/after snapshot).
            "ROLE_CREATED", "ROLE_UPDATED", "ROLE_ACTIVATED", "ROLE_DEACTIVATED", "ROLE_DELETED",
            "ROLE_PERMISSIONS_UPDATED",
            // RoleAdminService#restore — a role put back to one of its saved versions (itself saved as a new version).
            "ROLE_RESTORED",
            // An administrator's review of a Manager whose role was converted from automatic to explicit (V280).
            "ROLE_MANAGER_CONVERSION_REVIEWED",
            // Gaining or losing the Super Admin role (logged next to ROLE_CHANGED).
            "ROLE_SUPER_ADMIN_CHANGED",
            // Break-glass restoration of the Super Admin role (SuperAdminRecoveryRunner).
            "ROLE_SUPER_ADMIN_RECOVERED",
            // A role/permission change touching high-sensitivity or Account Owner-fenced permissions (V346).
            "ROLE_HIGH_RISK_CHANGE",
            // Account Owner governance (V346, GovernanceEventRecorder mirrors governance_events here).
            "GOVERNANCE_OWNER_BOOTSTRAPPED", "GOVERNANCE_OWNER_ADDED", "GOVERNANCE_OWNER_REMOVED",
            "GOVERNANCE_FENCE_CHANGED",
            "GOVERNANCE_EXEMPTION_GRANTED", "GOVERNANCE_EXEMPTION_REVOKED",
            "GOVERNANCE_DELEGATION_GRANTED", "GOVERNANCE_DELEGATION_REVOKED",
            "GOVERNANCE_BOUNDARY_REJECTED"
    )),

    HR_OPERATIONAL(Set.of(
            // AssetService — ASSET_REQUEST_SUBMITTED (self-submitted) intentionally omitted
            "ASSET_REQUEST_APPROVED", "ASSET_REQUEST_REJECTED",
            "ASSET_CREATED", "ASSETS_BULK_CREATED", "ASSET_ASSIGNED", "ASSET_REASSIGNED", "ASSET_RETURNED",
            "ASSET_RETIRED", "ASSET_DELETED", "ASSET_UPDATED", "ASSET_REPAIRED", "ASSET_REQUEST_FULFILLED",
            // EmployeeService — HR Admin's employee create/update path
            "EMPLOYEE_CREATED", "EMPLOYEE_UPDATED",
            // ProfileService — HR correcting an employee's name, date of birth, gender or marital status from their
            // profile (field names only in the snapshot, never the values).
            "EMPLOYEE_PERSONAL_DETAILS_UPDATED",
            // UserManagementService — Super Admin's parallel *update* path for the same kind of
            // edit (same fields, via a different screen/endpoint) as EMPLOYEE_UPDATED above, so
            // it's classified as Employee Management rather than access-control despite
            // originating from the same service as USER_CREATED (ACCESS_CONTROL, above).
            "USER_UPDATED",
            // ProfileChangeRequestService — an employee's bank / government-ID edit waiting for HR
            // approval. Field names only are recorded, never the values. HR_OPERATIONAL so the
            // approver sees their own decisions in Audit History; the org-wide access view lists them too.
            "PROFILE_SENSITIVE_CHANGE_REQUESTED", "PROFILE_SENSITIVE_CHANGE_APPROVED",
            "PROFILE_SENSITIVE_CHANGE_REJECTED",
            // ExpenseService — EXPENSE_SUBMITTED (self-submitted) intentionally omitted
            "EXPENSE_MANAGER_APPROVED", "EXPENSE_MANAGER_REJECTED",
            "EXPENSE_FINAL_APPROVED", "EXPENSE_FINAL_REJECTED", "EXPENSE_MARKED_PAID",
            "EXPENSE_DECISION_REVERTED", "EXPENSE_DECISION_REDONE",
            // LeaveService — LEAVE_REQUEST_SUBMITTED (self-submitted) intentionally omitted
            "LEAVE_REQUEST_APPROVED", "LEAVE_REQUEST_REJECTED",
            // LV-07: a pending request's day count changed because the adjacent request it was
            // sandwiched with was rejected (a side effect of the approver's decision).
            "LEAVE_REQUEST_RECALCULATED",
            // LV-08: withdrawals and cancellations. Unlike submissions, the employee's own steps are listed too:
            // a cancellation gives days back and may raise payroll arrears, so HR needs the full trail.
            "LEAVE_REQUEST_WITHDRAWN", "LEAVE_REQUEST_CANCELLED_ON_EXIT", "LEAVE_CANCELLATION_REQUESTED", "LEAVE_CANCELLATION_WITHDRAWN",
            "LEAVE_CANCELLATION_APPROVED", "LEAVE_CANCELLATION_REJECTED", "LEAVE_REQUEST_CANCELLED",
            // RegularizationService — REGULARIZATION_REQUESTED/UPDATED (self-submitted/self-edit)
            // intentionally omitted
            "REGULARIZATION_APPROVED", "REGULARIZATION_REJECTED",
            // WebClockInService — WEB_CLOCK_IN_CHECKED_IN/WEB_CLOCK_OUT/WEB_CLOCK_IN_CANCELLED
            // (self-service punches, same treatment as AttendanceService's own check-in/
            // check-out) intentionally omitted — there is no approval decision to track at all.
            // PenalizationPolicyService — Organization Masters configuration changes, not a
            // self-service action, so both HR Admin and Super Admin see them (unlike
            // ACCESS_CONTROL, which is Super-Admin-only).
            "PENALIZATION_POLICY_CREATED", "PENALIZATION_POLICY_UPDATED",
            // LeaveTypeService — Organization Masters > Leave configuration changes, same
            // treatment as PenalizationPolicyService above.
            "LEAVE_TYPE_CREATED", "LEAVE_TYPE_UPDATED",
            // LeavePlanService / LeavePlanAllocationService — LV-01 leave plans and who is on them,
            // same treatment (all plan changes must reach the audit trail).
            "LEAVE_PLAN_CREATED", "LEAVE_PLAN_UPDATED", "LEAVE_PLAN_CLONED", "LEAVE_PLAN_STATUS_CHANGED",
            "LEAVE_PLAN_SET_AS_DEFAULT", "LEAVE_PLAN_DELETED", "LEAVE_PLAN_VERSION_SAVED",
            "LEAVE_PLAN_ALLOCATION_ASSIGNED", "LEAVE_PLAN_ALLOCATION_UPDATED", "LEAVE_PLAN_ALLOCATION_REMOVED",
            "LEAVE_PLAN_ALLOCATION_BULK_ASSIGNED", "LEAVE_PLAN_ALLOCATION_BULK_REMOVED",
            // LeaveYearEndWizardService — LV-05 closing a leave year, HR's adjustments and rollbacks.
            "LEAVE_YEAR_END_RUN_PREVIEWED", "LEAVE_YEAR_END_LINE_ADJUSTED", "LEAVE_YEAR_END_RUN_CONFIRMED",
            "LEAVE_YEAR_END_RUN_ROLLED_BACK",
            // LeaveTypeService / LeaveLedgerService — LV-11 manual credits / debits of a leave balance (single,
            // bulk upload or opening balance); the reason is in the after-state and the ledger.
            "LEAVE_BALANCE_ADJUSTED",
            // LeaveJobMonitor - YE-07 a crediting / carried-forward-expiry run (counts and failed employees). Shown to
            // the person who clicked Run now; nightly runs have no actor (their status is the "Last run" line).
            "LEAVE_ACCRUAL_PROCESSED", "LEAVE_YEAR_END_PROCESSED",
            // LeaveYearEndNoticeService - YE-05 year-end reminders / digests / new-year summaries sent (scheduler).
            "LEAVE_YEAR_END_NOTICES_SENT",
            // LeaveYearSettingsService - YE-06 the leave-year start month changed.
            "LEAVE_YEAR_START_MONTH_CHANGED",
            // LeaveYearChangeService - the leave year changed after balances existed (one year stretched or shrunk,
            // approved leave and credits moved), and such a change undone.
            "LEAVE_YEAR_CHANGED", "LEAVE_YEAR_CHANGE_UNDONE",
            // LeaveApprovalChainService / ApprovalDelegationService - LV-12 a level of a multi-level leave approval
            // approved or escalated past its SLA, and approvers handing their leave approvals to someone else.
            "LEAVE_APPROVAL_LEVEL_APPROVED", "LEAVE_APPROVAL_ESCALATED",
            "APPROVAL_DELEGATION_CREATED", "APPROVAL_DELEGATION_REVOKED",
            // OptionalHolidayService - LV-14 a location's optional-holiday allowance and approval setting.
            "OPTIONAL_HOLIDAY_SETTINGS_UPDATED",
            // HolidayService - a location's holidays added, changed or removed.
            "HOLIDAY_CREATED", "HOLIDAY_UPDATED", "HOLIDAY_DELETED",
            // CompOffService - a Comp-Off balance changed by hand, with the reason.
            "COMP_OFF_ADJUSTED",
            // SalaryStructureService — Payroll Epic (ONEHR-579) US-C01: defining a Salary
            // Structure template is HR configuration, not a self-submitted request, same
            // treatment as LeaveTypeService above.
            "SALARY_STRUCTURE_CREATED",
            // SalaryComponentService — US-C20: the shared component catalog is HR configuration,
            // same treatment as the two above.
            "SALARY_COMPONENT_CREATED", "SALARY_COMPONENT_UPDATED",
            // PayGroupService — US-C19: pay group/schedule configuration, same treatment.
            "PAY_GROUP_CREATED", "PAY_GROUP_UPDATED",
            // EmployeeCompensationService — US-C02: an HR Admin assigning/revising someone else's
            // CTC and structure, not a self-submitted request, same treatment as above.
            "EMPLOYEE_COMPENSATION_ASSIGNED",
            // StatutoryRuleService — US-C13: statutory deduction rule configuration, same treatment.
            "STATUTORY_RULE_CREATED",
            // PayrollLopCalculationService — US-C04/US-C05: an HR Admin computing/overriding
            // someone else's LOP days, not a self-submitted request, same treatment as above.
            "PAYROLL_LOP_COMPUTED", "PAYROLL_LOP_OVERRIDDEN",
            // PayrollProrationService — US-C07: same treatment.
            "PAYROLL_PRORATION_COMPUTED",
            // PayrollRunService — US-C08/C10/C11/C27: an HR Admin generating/transitioning/rolling
            // back a payroll run, same treatment. PAYROLL_RUN_STAGE_APPROVED (US-C09) is a single
            // intermediate stage clearing in a multi-stage chain, distinct from the final
            // SUBMITTED->APPROVED transition PAYROLL_RUN_TRANSITION already covers.
            "PAYROLL_RUN_DRAFT_GENERATED", "PAYROLL_RUN_TRANSITION", "PAYROLL_RUN_STAGE_APPROVED",
            // PRK-01: open / process / lock / unlock of a payroll run (replace the DRAFT..DISBURSED transitions above, kept for history).
            "PAYROLL_RUN_OPENED", "PAYROLL_RUN_PROCESSED", "PAYROLL_RUN_LOCKED", "PAYROLL_RUN_UNLOCKED",
            // PRK-02: "Mark as Complete" on one of the run's six input steps.
            "PAYROLL_RUN_STEP_COMPLETED",
            // AdHocPaymentService — US-C24: an HR Admin adding/removing a one-off payment on a
            // DRAFT run, same treatment.
            "PAYROLL_ADHOC_PAYMENT_ADDED", "PAYROLL_ADHOC_PAYMENT_REMOVED",
            // AdHocDeductionService — US-C25: an HR Admin creating/cancelling a deduction recovery
            // plan, same treatment.
            "PAYROLL_ADHOC_DEDUCTION_CREATED", "PAYROLL_ADHOC_DEDUCTION_CANCELLED",
            // SalaryHoldService — US-C26: an HR Admin excluding/re-including an employee from a
            // DRAFT run ("Hold processing"), same treatment.
            "PAYROLL_SALARY_HOLD_CREATED", "PAYROLL_SALARY_HOLD_RELEASED",
            // PayrollRunService#rollbackEmployeePayslip — US-C27: an HR Admin deleting/recomputing
            // one employee's payslip within an otherwise-locked run, same treatment.
            "PAYROLL_PAYSLIP_RECOMPUTED",
            // PayrollRunReviewService — US-C22/US-C23: an HR Admin deciding a run's "Leave Applied"
            // or "No Attendance" review items before the run can be submitted, same treatment.
            "PAYROLL_RUN_REVIEW_LEAVE_DECIDED", "PAYROLL_RUN_REVIEW_NO_ATTENDANCE_DECIDED",
            // HelpdeskService — ticket-created and reply actions are self-submitted/mixed-sender
            // (like the other *_SUBMITTED actions above) and are intentionally omitted; only the
            // two actions that are always an HR/Super Admin operational decision are included.
            "HELPDESK_TICKET_STATUS_CHANGED", "HELPDESK_TICKET_ASSIGNED", "HELPDESK_TICKET_PRIORITY_CHANGED",
            // BenchStatusService — HR Admin marking/ending an employee's bench status
            "BENCH_STATUS_CHANGE", "INTERNAL_OPPORTUNITY_ASSIGNED",
            "INTERNAL_OPPORTUNITY_CLOSED", "PROJECT_ALLOCATION_REMOVED",
            // Talent & Skills (SkillMasterService/ProficiencyLevelService/CertificateCategoryService
            // /SkillRequestService) — Settings configuration changes, same treatment as
            // PenalizationPolicyService/LeaveTypeService above (both HR Admin and Super Admin see
            // them). SKILL_REQUEST_SUBMITTED (self-submitted) is intentionally omitted, same as
            // every other *_SUBMITTED action in this set.
            "SKILL_MASTER_CREATED", "SKILL_MASTER_UPDATED", "SKILL_MASTER_MERGED",
            "SKILL_MASTER_DEACTIVATED", "SKILL_MASTER_REACTIVATED",
            "PROFICIENCY_LEVEL_CREATED", "PROFICIENCY_LEVEL_UPDATED", "PROFICIENCY_LEVEL_DEACTIVATED",
            "PROFICIENCY_LEVEL_REACTIVATED",
            "CERTIFICATE_CATEGORY_CREATED", "CERTIFICATE_CATEGORY_UPDATED",
            "CERTIFICATE_CATEGORY_DEACTIVATED", "CERTIFICATE_CATEGORY_REACTIVATED",
            "SKILL_REQUEST_APPROVED", "SKILL_REQUEST_REJECTED", "SKILL_REQUEST_MAPPED",
            "SKILL_MIGRATION_RESOLVED", "SKILL_MIGRATION_REOPENED",
            // Talent & Skills' org-wide read side (Employee Directory drill-down, CSV/Excel
            // export) — the spec requires logging every HR/Super Admin view of an individual
            // employee profile and every export, unlike every *_SUBMITTED self-service action
            // above. Registered here ahead of that read service itself (a later increment).
            "TALENT_PROFILE_VIEWED", "TALENT_EXPORTED",
            // HR Revert / Undo (RevertService, V348): a completed HR operation reverted or redone, and a
            // refused attempt (no permission, own record, conflict). The original operation's row is untouched.
            "RECORD_REVERTED", "RECORD_REDONE", "RECORD_REVERT_REJECTED",
            // Approvals REVERT: the module-level trail of a decision recalled to Pending.
            "LEAVE_REQUEST_RECALLED", "ATTENDANCE_REQUEST_RECALLED", "OVERTIME_RECALLED", "REGULARIZATION_RECALLED",
            "LEAVE_CANCELLATION_RECALLED", "ASSET_REQUEST_RECALLED", "PROFILE_SENSITIVE_CHANGE_RECALLED", "HELP_CONTENT_DECISION_RECALLED",
            // Attendance / Penalization REVERT: the module-level trail (RegularizationRevertHandler, PenaltyRevertHandler).
            "REGULARIZATION_REVERTED", "REGULARIZATION_REDONE", "ATTENDANCE_PENALTY_REINSTATED",
            // Company policies (PolicyService had no audit before; D7: delete archives) and Policies / Documents REVERT.
            "POLICY_PUBLISHED", "POLICY_VERSION_PUBLISHED", "POLICY_EDITED", "POLICY_ATTACHMENT_REPLACED",
            "POLICY_DEACTIVATED", "POLICY_REACTIVATED", "POLICY_ARCHIVED", "POLICY_ACKNOWLEDGMENT_RESET",
            "POLICY_REVERTED", "POLICY_REDONE", "DOCUMENT_REVERTED", "DOCUMENT_REDONE"
    ));

    private final Set<String> actions;

    AuditActionCategory(Set<String> actions) {
        this.actions = actions;
    }

    public Set<String> actions() {
        return actions;
    }

    /**
     * Classifies an action string. Unrecognized/future actions default to HR_OPERATIONAL —
     * visible to more roles — rather than silently vanishing from HR Admin's view.
     */
    public static AuditActionCategory of(String action) {
        return ACCESS_CONTROL.actions.contains(action) ? ACCESS_CONTROL : HR_OPERATIONAL;
    }

    /** Sensitive-data actions that are not access-control but belong in the org-wide access view when asked for by name. */
    private static final Set<String> SENSITIVE_DATA_ACTIONS = Set.of(
            "PROFILE_SENSITIVE_CHANGE_REQUESTED", "PROFILE_SENSITIVE_CHANGE_APPROVED", "PROFILE_SENSITIVE_CHANGE_REJECTED");

    /**
     * What the Super Admin's org-wide "access changes" view lists by default: who changed users, roles and
     * permissions. Excludes the high-volume {@code USER_SENSITIVE_DATA_VIEWED} reads, which are still
     * available by choosing that action explicitly ({@link #accessViewSelectableActions()}).
     */
    public static Set<String> accessChangeActions() {
        return ACCESS_CONTROL.actions.stream()
                .filter(a -> !"USER_SENSITIVE_DATA_VIEWED".equals(a))
                .collect(Collectors.toSet());
    }

    /** Every action the access view can be narrowed to: the defaults, sensitive-data reads and sensitive-data change decisions. */
    public static Set<String> accessViewSelectableActions() {
        return Stream.concat(ACCESS_CONTROL.actions.stream(), SENSITIVE_DATA_ACTIONS.stream())
                .collect(Collectors.toSet());
    }

    public static Set<String> allActions() {
        return Stream.concat(ACCESS_CONTROL.actions.stream(), HR_OPERATIONAL.actions.stream())
                .collect(Collectors.toSet());
    }
}
