package com.nforce.onehr.service;

import com.nforce.onehr.dto.audit.AffectedUserDto;
import com.nforce.onehr.entity.ApprovalDelegation;
import com.nforce.onehr.entity.Attendance;
import com.nforce.onehr.entity.AttendancePenaltyDispute;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ExpenseClaim;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveCarryForwardTransfer;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveYearEndRunLine;
import com.nforce.onehr.entity.PenalizationPolicyVersion;
import com.nforce.onehr.repository.ApprovalDelegationRepository;
import com.nforce.onehr.repository.AttendancePenaltyDisputeRepository;
import com.nforce.onehr.repository.AttendanceRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ExpenseClaimRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveCarryForwardTransferRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveYearEndRunLineRepository;
import com.nforce.onehr.repository.PenalizationPolicyVersionRepository;
import com.nforce.onehr.repository.RegularizationRequestRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.repository.WebClockInRequestRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Resolves the "Affected User" for an audit-log row — the employee/user whose record, request,
 * account, attendance, leave, expense, or asset was actually affected by the action, which is
 * NOT necessarily the actor. {@code audit_log.target_id} has no FK and points at a different
 * entity type depending on the action, so resolution dispatches by action-prefix.
 *
 * <p>For {@code LEAVE_REQUEST_*}/{@code EXPENSE_*}/{@code ATTENDANCE_*}, {@code target_id} is a
 * domain-record id (LeaveRequest/ExpenseClaim/Attendance) that must be looked up to find the
 * affected employee's own id. For every other tracked action ({@code EMPLOYEE_*}, {@code USER_*},
 * {@code PASSWORD_RESET}, {@code ASSET_*} approve/assign/reassign/return/fulfill,
 * {@code REGULARIZATION_APPROVED}/{@code REJECTED}), {@code target_id} already IS the affected
 * employee's own id directly — those call
 * sites pass it straight through rather than a domain-record id (see AssetService: Asset/
 * AssetAssignment/AssetRequest use Long primary keys that can't fit AuditService.log's UUID
 * target slot, so those services pass the affected employee's UUID instead of a record id, the
 * same convention EmployeeService/UserManagementService already use). Only {@code ASSET_CREATED}/
 * {@code ASSET_RETIRED} have no distinct affected employee at all and correctly fall back to the
 * actor's own id.
 *
 * <p>A plain prefix dispatch is preferred over a pluggable strategy registry — the action set is
 * small and unlikely to grow fast enough to need more abstraction. The resolved label is always
 * just the affected employee's name/email — no domain prefix (e.g. "Leave: ") — matching how
 * ASSET_* rows have always displayed.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AuditTargetResolver {

    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final AttendanceRepository attendanceRepository;
    private final WebClockInRequestRepository webClockInRequestRepository;
    private final RegularizationRequestRepository regularizationRequestRepository;
    private final PenalizationPolicyVersionRepository penalizationPolicyVersionRepository;
    private final PenalizationPolicyService penalizationPolicyService;
    private final LeaveBalanceRepository leaveBalanceRepository;
    private final LeaveCarryForwardTransferRepository leaveCarryForwardTransferRepository;
    private final LeaveYearEndRunLineRepository leaveYearEndRunLineRepository;
    private final ApprovalDelegationRepository approvalDelegationRepository;
    private final AttendancePenaltyDisputeRepository penaltyDisputeRepository;

    /**
     * Leave configuration actions whose {@code target_id} is a leave type, leave plan, year-end run or location:
     * a setting, not a person. They have no affected user, so the label is "—" rather than a shortened raw id.
     * (The per-employee plan allocations ASSIGNED / UPDATED / REMOVED do pass the employee's id.)
     */
    private boolean hasNoAffectedUser(String action) {
        if (action == null) return false;
        if (action.startsWith("LEAVE_PLAN_ALLOCATION_")) return action.startsWith("LEAVE_PLAN_ALLOCATION_BULK_");
        return action.startsWith("LEAVE_TYPE_") || action.startsWith("LEAVE_PLAN_")
                || action.startsWith("LEAVE_YEAR_END_RUN_") || action.equals("OPTIONAL_HOLIDAY_SETTINGS_UPDATED")
                // The holiday itself, not a person.
                || action.startsWith("HOLIDAY_")
                // Hybrid roster office days and blackout dates: target_id is the rule or blackout, not a person.
                || action.startsWith("WFH_ANCHOR_RULE_") || action.startsWith("WFH_BLACKOUT_");
    }

    /**
     * Actions whose {@code target_id} is a domain-record id (a {@link PenalizationPolicyVersion})
     * standing in for a whole *set* of affected employees rather than one — {@link #resolve} and
     * {@link #resolveEmployeeCode} both fall back to a placeholder for these (there is no single
     * affected employee/code to show), and {@link #resolveAffectedUsers} is what actually backs
     * the frontend's clickable list for them.
     */
    private boolean isMultiEmployeeAction(String action) {
        return action != null
                && (action.equals("PENALIZATION_POLICY_CREATED") || action.equals("PENALIZATION_POLICY_UPDATED"));
    }

    /** After-state key holding the user ids of the employees a leave plan change affected, recorded when it was made. */
    public static final String AFFECTED_EMPLOYEE_IDS = "affectedEmployeeIds";
    /** The same for a bulk plan assign / remove (the employees it succeeded for). */
    private static final String SUCCEEDED_EMPLOYEE_IDS = "succeededEmployeeIds";

    /** Leave plan changes whose affected employees are recorded in the after-state. */
    private static final Set<String> RECORDED_SET_ACTIONS = Set.of(
            "LEAVE_PLAN_UPDATED", "LEAVE_PLAN_VERSION_SAVED", "LEAVE_PLAN_VERSION_DELETED", "LEAVE_PLAN_STATUS_CHANGED",
            "LEAVE_PLAN_SET_AS_DEFAULT", "LEAVE_PLAN_ALLOCATION_BULK_ASSIGNED", "LEAVE_PLAN_ALLOCATION_BULK_REMOVED");

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * The role a role-level entry is about (created, renamed, activated, deleted, permissions changed, restored,
     * high-risk change), read from its snapshots: those entries have no target user, so without this the
     * "Affected" column showed "—" and never named the role. The after-state wins (a rename shows the new name);
     * {@code name} is null on older entries that recorded only the code, which the caller then looks up.
     * Null for any entry that isn't about a role.
     */
    public record RoleRef(String name, String code, Integer roleId) {}

    public static RoleRef roleOf(String action, UUID targetId, String beforeState, String afterState) {
        if (targetId != null || action == null || !action.startsWith("ROLE_")) return null;
        String name = null, code = null;
        Integer roleId = null;
        for (String state : new String[]{afterState, beforeState}) {
            if (state == null || state.isBlank()) continue;
            try {
                JsonNode root = JSON.readTree(state);
                if (name == null && root.hasNonNull("name") && root.get("name").isTextual()) name = root.get("name").asText();
                if (code == null && root.hasNonNull("role") && root.get("role").isTextual()) code = root.get("role").asText();
                if (roleId == null && root.hasNonNull("roleId") && root.get("roleId").canConvertToInt()) roleId = root.get("roleId").asInt();
            } catch (Exception ignored) {
                // Unreadable snapshot: fall through to whatever the other one says.
            }
        }
        return name == null && code == null && roleId == null ? null : new RoleRef(name, code, roleId);
    }

    /** "Role: Sales Lead". */
    public static String roleLabel(String name) {
        return "Role: " + name;
    }

    /** "1 employee", "12 employees". */
    public static String countLabel(int count) {
        return count == 1 ? "1 employee" : count + " employees";
    }

    /**
     * The employees affected by a row whose "affected user" is a set of employees, sorted by name, each with their
     * employee number; null for any other row. A leave plan change lists the employees recorded when it was made
     * ({@link #AFFECTED_EMPLOYEE_IDS}); one logged before they were recorded is null too (it keeps its "—"). A
     * penalization policy change lists the policy's employees now ({@link #resolveAffectedUsers}). Never throws.
     */
    public List<AffectedUserDto> affectedUsers(String action, UUID targetId, String afterState) {
        if (isMultiEmployeeAction(action)) return resolveAffectedUsers(action, targetId);
        if (action == null || !RECORDED_SET_ACTIONS.contains(action)) return null;
        List<UUID> ids = recordedIds(afterState);
        if (ids == null) return null;
        try {
            Map<UUID, Employee> byId = ids.isEmpty() ? Map.of()
                    : employeeRepository.findAllById(ids).stream().collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
            List<AffectedUserDto> out = new ArrayList<>();
            for (UUID id : ids) {
                Employee e = byId.get(id);
                out.add(AffectedUserDto.builder().userId(id)
                        .fullName(e != null ? e.getFullName() : null)
                        .employeeCode(e != null ? e.getEmployeeCode() : null).build());
            }
            out.sort(BY_NAME);
            return out;
        } catch (Exception e) {
            log.warn("Failed to resolve recorded affected users for action={} targetId={}", action, targetId, e);
            return null;
        }
    }

    private static final Comparator<AffectedUserDto> BY_NAME =
            Comparator.comparing(AffectedUserDto::getFullName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER));

    /** The recorded employee ids of a leave plan change's after-state; null when none were recorded. */
    static List<UUID> recordedIds(String afterState) {
        if (afterState == null || afterState.isBlank()) return null;
        try {
            JsonNode root = JSON.readTree(afterState);
            JsonNode ids = root.has(AFFECTED_EMPLOYEE_IDS) ? root.get(AFFECTED_EMPLOYEE_IDS) : root.get(SUCCEEDED_EMPLOYEE_IDS);
            if (ids == null || !ids.isArray()) return null;
            List<UUID> out = new ArrayList<>();
            Set<UUID> seen = new HashSet<>();
            for (JsonNode n : ids) {
                UUID id = UUID.fromString(n.asText());
                if (seen.add(id)) out.add(id);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The after-state without the recorded id lists: the employees are sent as the row's affected users, so the raw
     * ids (hundreds of them for a plan everyone is on) need not travel twice, nor show up as "what changed".
     */
    public static String withoutRecordedIds(String afterState) {
        if (afterState == null || (!afterState.contains(AFFECTED_EMPLOYEE_IDS) && !afterState.contains(SUCCEEDED_EMPLOYEE_IDS))) {
            return afterState;
        }
        try {
            JsonNode root = JSON.readTree(afterState);
            if (!(root instanceof ObjectNode o)) return afterState;
            o.remove(AFFECTED_EMPLOYEE_IDS);
            o.remove(SUCCEEDED_EMPLOYEE_IDS);
            return JSON.writeValueAsString(o);
        } catch (Exception e) {
            return afterState;
        }
    }

    /** Best-effort human label for the affected user, given the action that produced the row. Never throws. */
    public String resolve(String action, UUID targetId) {
        if (targetId == null) return "—";
        if (isMultiEmployeeAction(action)) return countLabel(resolveAffectedUsers(action, targetId).size());
        if (hasNoAffectedUser(action)) return "—";
        try {
            UUID affectedUserId = resolveAffectedUserId(action, targetId);
            // Never show a database id: a target that cannot be traced to a person reads as "—".
            return employeeNameOrEmail(affectedUserId).orElse("—");
        } catch (Exception e) {
            log.warn("Failed to resolve audit target label for action={} targetId={}", action, targetId, e);
            return "—";
        }
    }

    /**
     * The full set of employees affected by a multi-employee action (see
     * {@link #isMultiEmployeeAction}) — every employee currently governed by the penalization
     * policy the given version belongs to, resolved via
     * {@link PenalizationPolicyService#resolveAffectedEmployees}. Empty (never null) for any other
     * action, or if the version/policy can no longer be found. Never throws.
     */
    public List<AffectedUserDto> resolveAffectedUsers(String action, UUID targetId) {
        if (targetId == null || !isMultiEmployeeAction(action)) return List.of();
        try {
            UUID policyId = penalizationPolicyVersionRepository.findById(targetId)
                    .map(PenalizationPolicyVersion::getPolicyId).orElse(null);
            if (policyId == null) return List.of();
            return penalizationPolicyService.resolveAffectedEmployees(policyId).stream()
                    .map(e -> AffectedUserDto.builder().userId(e.getUserId()).fullName(e.getFullName())
                            .employeeCode(e.getEmployeeCode()).build())
                    .sorted(BY_NAME)
                    .toList();
        } catch (Exception e) {
            log.warn("Failed to resolve affected users for action={} targetId={}", action, targetId, e);
            return List.of();
        }
    }

    /**
     * The employee code (business id, e.g. "NF-00001") of the affected user — for the Excel
     * export, which must never show a raw UUID. Empty string (never a UUID) when unresolvable.
     */
    public String resolveEmployeeCode(String action, UUID targetId) {
        if (targetId == null || hasNoAffectedUser(action)) return "";
        try {
            UUID affectedUserId = resolveAffectedUserId(action, targetId);
            return employeeRepository.findById(affectedUserId).map(Employee::getEmployeeCode).orElse("");
        } catch (Exception e) {
            log.warn("Failed to resolve audit target employee code for action={} targetId={}", action, targetId, e);
            return "";
        }
    }

    /**
     * The UUID of the employee/user actually affected by this action — the shared resolution
     * step behind both {@link #resolve} (display label) and {@link #resolveEmployeeCode} (Excel
     * export), so both stay consistent with a single dispatch instead of duplicating it.
     */
    private UUID resolveAffectedUserId(String action, UUID targetId) {
        if (action == null) return targetId;
        if (action.startsWith("LEAVE_REQUEST_")) {
            return leaveRequestRepository.findById(targetId)
                    .map(LeaveRequest::getEmployeeUserId).orElse(targetId);
        }
        // Leave actions whose target_id is a leave request, though not named LEAVE_REQUEST_*.
        if (action.startsWith("LEAVE_CANCELLATION_") || action.startsWith("LEAVE_APPROVAL_")) {
            return leaveRequestRepository.findById(targetId)
                    .map(LeaveRequest::getEmployeeUserId).orElse(targetId);
        }
        // target_id is the employee's leave balance (manual / bulk / opening-balance adjustments, expiries).
        if (action.equals("LEAVE_BALANCE_ADJUSTED") || action.equals("LEAVE_CARRY_FORWARD_EXPIRED")) {
            return leaveBalanceRepository.findById(targetId)
                    .map(LeaveBalance::getEmployeeUserId).orElse(targetId);
        }
        if (action.equals("LEAVE_CARRY_FORWARD_TOPPED_UP")) {
            return leaveCarryForwardTransferRepository.findById(targetId)
                    .map(LeaveCarryForwardTransfer::getEmployeeUserId).orElse(targetId);
        }
        if (action.equals("LEAVE_YEAR_END_LINE_ADJUSTED")) {
            return leaveYearEndRunLineRepository.findById(targetId)
                    .map(LeaveYearEndRunLine::getEmployeeUserId).orElse(targetId);
        }
        // The approver whose leave approvals were handed over.
        if (action.startsWith("APPROVAL_DELEGATION_")) {
            return approvalDelegationRepository.findById(targetId)
                    .map(ApprovalDelegation::getDelegatorUserId).orElse(targetId);
        }
        if (action.startsWith("EXPENSE_")) {
            return expenseClaimRepository.findById(targetId)
                    .map(ExpenseClaim::getEmployeeUserId).orElse(targetId);
        }
        // target_id is the dispute raised against a penalty; the affected person is the employee who raised it.
        if (action.startsWith("ATTENDANCE_PENALTY_DISPUTE_")) {
            return penaltyDisputeRepository.findById(targetId)
                    .map(AttendancePenaltyDispute::getEmployeeUserId).orElse(targetId);
        }
        if (action.startsWith("ATTENDANCE_")) {
            return attendanceRepository.findById(targetId)
                    .map(Attendance::getEmployeeUserId).orElse(targetId);
        }
        // EMPLOYEE_*, USER_*, PASSWORD_RESET, ASSET_* (approve/assign/reassign/return/fulfill —
        // ASSET_CREATED/ASSET_RETIRED correctly fall back to the actor's own id here too, since
        // there's no distinct affected employee for those), and REGULARIZATION_APPROVED/REJECTED:
        // target_id already IS the affected employee's own id — no domain-record lookup needed or
        // possible.
        return targetId;
    }

    /**
     * Resolves a free-text search fragment (name/email) to the set of target ids it could match,
     * for the "search by target" filter. Since most targets ultimately trace back to an employee,
     * this unions the direct employee/user id match with every domain-record id owned by a
     * matching employee.
     */
    public Set<UUID> resolveTargetIdsMatching(String query) {
        Set<UUID> matchingUsers = userRepository.findUserIdsByEmailOrFullNameContaining(query);
        if (matchingUsers.isEmpty()) return Set.of();

        Set<UUID> targetIds = new HashSet<>(matchingUsers);
        targetIds.addAll(leaveRequestRepository.findIdsByEmployeeUserIdIn(matchingUsers));
        targetIds.addAll(expenseClaimRepository.findIdsByEmployeeUserIdIn(matchingUsers));
        targetIds.addAll(attendanceRepository.findIdsByEmployeeUserIdIn(matchingUsers));
        targetIds.addAll(webClockInRequestRepository.findIdsByEmployeeUserIdIn(matchingUsers));
        targetIds.addAll(regularizationRequestRepository.findIdsByEmployeeUserIdIn(matchingUsers));
        return targetIds;
    }

    private Optional<String> employeeNameOrEmail(UUID userId) {
        if (userId == null) return Optional.empty();
        return employeeRepository.findById(userId)
                .map(e -> e.getFullName())
                .or(() -> userRepository.findById(userId).map(u -> u.getEmail()));
    }

}
