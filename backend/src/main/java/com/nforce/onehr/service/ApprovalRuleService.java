package com.nforce.onehr.service;

import com.nforce.onehr.dto.workflow.*;
import com.nforce.onehr.entity.ApprovalRule;
import com.nforce.onehr.entity.ApprovalRuleLevel;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.ApprovalRuleLevelRepository;
import com.nforce.onehr.repository.ApprovalRuleRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.RoleRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Workflow Studio: CRUD, validation, activation lifecycle and preview for {@link ApprovalRule}.
 * Authorization (SUPER_ADMIN only) is enforced at the controller via {@code @PreAuthorize} — same
 * convention as every other admin-only controller in this codebase (e.g.
 * PenalisationPolicyManagementController) — this service assumes the caller is already authorized
 * and only needs the actor's identity for the createdBy/updatedBy audit trail.
 *
 * <p>Extensibility seam for a new request type: add it to {@link #SUPPORTED_REQUEST_TYPES}, its
 * allowed condition fields to {@link #CONDITION_FIELDS_BY_REQUEST_TYPE}, and (if its stage-one
 * role or allowed stage roles differ from EXPENSE's MANAGER-first/any-role defaults — see
 * US-C09's PAYROLL_RUN entry below) to {@link #REQUIRED_FIRST_STAGE_BY_REQUEST_TYPE} and
 * {@link #ALLOWED_STAGE_ROLES_BY_REQUEST_TYPE} — every validation/metadata/preview path already
 * reads from these maps, nothing else in this class is EXPENSE-specific except the evaluation
 * engine itself ({@link ApprovalRuleEvaluationService#evaluateExpense}/{@code evaluatePayrollRun},
 * which a new request type would need its own equivalent method for).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ApprovalRuleService {

    public static final Set<String> SUPPORTED_REQUEST_TYPES = Set.of(
            ApprovalRuleEvaluationService.REQUEST_TYPE_EXPENSE,
            ApprovalRuleEvaluationService.REQUEST_TYPE_PAYROLL_RUN,
            ApprovalRuleEvaluationService.REQUEST_TYPE_LEAVE
    );

    public static final Map<String, Set<String>> CONDITION_FIELDS_BY_REQUEST_TYPE = Map.of(
            ApprovalRuleEvaluationService.REQUEST_TYPE_EXPENSE, Set.of(ApprovalRuleEvaluationService.CONDITION_FIELD_AMOUNT),
            ApprovalRuleEvaluationService.REQUEST_TYPE_PAYROLL_RUN, Set.of(ApprovalRuleEvaluationService.CONDITION_FIELD_TOTAL_NET),
            ApprovalRuleEvaluationService.REQUEST_TYPE_LEAVE, Set.of(ApprovalRuleEvaluationService.CONDITION_FIELD_DAYS)
    );

    /** LV-12: what a LEAVE rule level may be, in picker order, with its label. */
    public static final Map<String, String> LEAVE_LEVEL_TYPES = leaveLevelTypes();
    public static final int MAX_LEAVE_LEVELS = 5;
    public static final int MAX_SLA_HOURS = 720;
    public static final int DEFAULT_LEAVE_PRIORITY = 100;
    private static final String LEAVE_APPROVER_AUTHORITY = "leave:APPROVE:TEAM";

    private static Map<String, String> leaveLevelTypes() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(ApprovalRuleLevel.REPORTING_MANAGER, "Reporting manager");
        m.put(ApprovalRuleLevel.SKIP_LEVEL_MANAGER, "Skip-level manager");
        m.put(ApprovalRuleLevel.HR, "HR");
        m.put(ApprovalRuleLevel.USER, "Named user");
        return java.util.Collections.unmodifiableMap(m);
    }

    public static final Set<String> SUPPORTED_OPERATORS = Set.of(">", ">=", "<", "<=", "=");

    /** The system stage values. Since V236 a stage may also name any ACTIVE custom role — see
     * {@link #approvalStageLabels()}, the full list of what a stage may hold right now. */
    public static final List<String> SUPPORTED_APPROVAL_ROLES = List.of("MANAGER", "HR_ADMIN", "SUPER_ADMIN");

    // US-C09: a payroll run has no per-employee manager to anchor a MANAGER stage on, so its
    // stage one is HR_ADMIN (whoever has payroll:CONFIGURE:ALL) instead of MANAGER — see
    // ApprovalRuleEvaluationService's class Javadoc for why (Decision #19/Q-07 still unconfirmed).
    // EXPENSE keeps its existing MANAGER-first requirement unchanged.
    private static final Map<String, String> REQUIRED_FIRST_STAGE_BY_REQUEST_TYPE = Map.of(
            ApprovalRuleEvaluationService.REQUEST_TYPE_EXPENSE, ApprovalRuleEvaluationService.ROLE_MANAGER,
            ApprovalRuleEvaluationService.REQUEST_TYPE_PAYROLL_RUN, ApprovalRuleEvaluationService.ROLE_HR_ADMIN
    );

    // MANAGER is structurally invalid for PAYROLL_RUN (see above); EXPENSE is unrestricted (any of
    // the three roles, as before). A request type absent from this map falls back to
    // SUPPORTED_APPROVAL_ROLES in validateCore.
    private static final Map<String, Set<String>> ALLOWED_STAGE_ROLES_BY_REQUEST_TYPE = Map.of(
            ApprovalRuleEvaluationService.REQUEST_TYPE_PAYROLL_RUN, Set.of("HR_ADMIN", "SUPER_ADMIN")
    );

    private final ApprovalRuleRepository ruleRepository;
    private final ApprovalRuleEvaluationService evaluationService;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final RoleRepository roleRepository;
    // LV-12: LEAVE rules - their levels, the leave type they may be limited to, and who may be named at a level.
    private final ApprovalRuleLevelRepository levelRepository;
    private final LeaveTypeRepository leaveTypeRepository;
    private final EffectivePermissionService effectivePermissionService;

    // ── Metadata (drives the rule-builder form's dropdowns) ──

    @Transactional(readOnly = true)
    public ApprovalRuleMetadataResponse metadata() {
        Map<String, String> stageLabels = approvalStageLabels();
        return ApprovalRuleMetadataResponse.builder()
                .requestTypes(List.copyOf(SUPPORTED_REQUEST_TYPES))
                .conditionFieldsByRequestType(CONDITION_FIELDS_BY_REQUEST_TYPE.entrySet().stream()
                        .collect(Collectors.toMap(Map.Entry::getKey, e -> List.copyOf(e.getValue()))))
                .operators(List.copyOf(SUPPORTED_OPERATORS))
                .approvalRoles(List.copyOf(stageLabels.keySet()))
                .approvalRoleLabels(stageLabels)
                .leaveTypes(leaveTypeRepository.findAll().stream().filter(LeaveType::isActive)
                        .sorted(Comparator.comparing(LeaveType::getName, String.CASE_INSENSITIVE_ORDER))
                        .map(t -> new ApprovalRuleMetadataResponse.Option(t.getId().toString(), t.getName())).toList())
                .leaveLevelTypes(LEAVE_LEVEL_TYPES.entrySet().stream()
                        .map(e -> new ApprovalRuleMetadataResponse.Option(e.getKey(), e.getValue())).toList())
                .leaveApprovers(leaveApproverOptions())
                .build();
    }

    // ── CRUD ──

    @Transactional(readOnly = true)
    public List<ApprovalRuleResponse> listAll() {
        return ruleRepository.findAll().stream()
                .sorted((a, b) -> b.getCreatedAt().compareTo(a.getCreatedAt()))
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public ApprovalRuleResponse getById(UUID id) {
        return toResponse(requireRule(id));
    }

    @Transactional
    public ApprovalRuleResponse create(ApprovalRuleRequest req, String actorEmail) {
        User actor = requireUser(actorEmail);
        validate(req, null);
        if (isLeave(req.getRequestType())) {
            ApprovalRule rule = ApprovalRule.builder()
                    .ruleName(req.getRuleName().trim())
                    .requestType(req.getRequestType())
                    .active(false)
                    .createdBy(actor.getId())
                    .build();
            rule = saveLeave(rule, req);
            log.info("Approval rule created: id={} requestType=LEAVE levels={} by={}", rule.getId(), req.getLevels().size(), actor.getId());
            return toResponse(rule);
        }

        ApprovalRule rule = ApprovalRule.builder()
                .ruleName(req.getRuleName().trim())
                .requestType(req.getRequestType())
                .conditionField(req.getConditionField())
                .operator(req.getOperator())
                .conditionValue(req.getConditionValue().trim())
                .approvalStages(ApprovalRuleEvaluationService.toCsv(normalizeStages(req.getApprovalStages())))
                .active(false)
                .createdBy(actor.getId())
                .build();
        rule = ruleRepository.save(rule);
        log.info("Approval rule created: id={} requestType={} by={}", rule.getId(), rule.getRequestType(), actor.getId());
        return toResponse(rule);
    }

    @Transactional
    public ApprovalRuleResponse update(UUID id, ApprovalRuleRequest req, String actorEmail) {
        User actor = requireUser(actorEmail);
        ApprovalRule rule = requireRule(id);
        validate(req, id);

        // An active rule can't change request type: activation differs (one active EXPENSE / PAYROLL_RUN rule,
        // several LEAVE rules), so the switch would bypass it.
        if (rule.isActive() && !rule.getRequestType().equals(req.getRequestType())) {
            throw new IllegalStateException("Deactivate the rule before changing its request type");
        }
        if (isLeave(req.getRequestType())) {
            rule.setRuleName(req.getRuleName().trim());
            rule.setRequestType(req.getRequestType());
            rule.setUpdatedBy(actor.getId());
            rule = saveLeave(rule, req);
            log.info("Approval rule updated: id={} requestType=LEAVE by={}", rule.getId(), actor.getId());
            return toResponse(rule);
        }
        if (isLeave(rule.getRequestType())) {
            levelRepository.deleteByRuleId(rule.getId());
            rule.setLeaveTypeId(null);
            rule.setPriority(null);
        }

        // Editing an ACTIVE rule is allowed and takes effect immediately for any request
        // submitted from this point on — ExpenseService#submit always reads the live active rule
        // at submission time. Anything already in flight snapshotted its own decision already
        // (see ExpenseClaim.requiresSecondApproval) and is unaffected by this update.
        rule.setRuleName(req.getRuleName().trim());
        rule.setRequestType(req.getRequestType());
        rule.setConditionField(req.getConditionField());
        rule.setOperator(req.getOperator());
        rule.setConditionValue(req.getConditionValue().trim());
        rule.setApprovalStages(ApprovalRuleEvaluationService.toCsv(normalizeStages(req.getApprovalStages())));
        rule.setUpdatedBy(actor.getId());
        rule = ruleRepository.save(rule);
        log.info("Approval rule updated: id={} by={}", rule.getId(), actor.getId());
        return toResponse(rule);
    }

    @Transactional
    public void delete(UUID id) {
        ApprovalRule rule = requireRule(id);
        if (rule.isActive()) {
            throw new IllegalStateException("Cannot delete an active rule — deactivate it first");
        }
        levelRepository.deleteByRuleId(rule.getId());
        ruleRepository.delete(rule);
        log.info("Approval rule deleted: id={}", id);
    }

    // ── Activation lifecycle ──

    /**
     * Activates {@code id} and, if another rule for the same requestType is currently active,
     * deactivates it in the same transaction — this (not a rejection) is the documented resolution
     * for "multiple active rules": the newly-activated rule always wins, and there is never a
     * moment where two rules are simultaneously active for one requestType (V184's unique index
     * would reject that anyway; this swap is what makes activation a one-click action instead of
     * requiring "deactivate the old one first" as a separate manual step).
     */
    @Transactional
    public ApprovalRuleResponse activate(UUID id, String actorEmail) {
        User actor = requireUser(actorEmail);
        ApprovalRule rule = requireRule(id);
        String requestType = rule.getRequestType();
        if (isLeave(requestType)) {
            // LV-12: several LEAVE rules may be active together - the first match by priority routes a request.
            rule.setActive(true);
            rule.setUpdatedBy(actor.getId());
            rule = ruleRepository.save(rule);
            log.info("Approval rule activated: id={} requestType=LEAVE by={}", rule.getId(), actor.getId());
            return toResponse(rule);
        }

        ruleRepository.findByRequestTypeAndActiveTrue(requestType)
                .filter(other -> !other.getId().equals(id))
                .ifPresent(other -> {
                    other.setActive(false);
                    other.setUpdatedBy(actor.getId());
                    // Flush now: Hibernate orders UPDATEs by load order, and `rule` was loaded
                    // first — without this, its active=true write would hit the DB before this
                    // active=false one and violate idx_approval_rules_one_active_per_type.
                    ruleRepository.saveAndFlush(other);
                    log.info("Approval rule {} auto-deactivated: superseded by newly-activated rule {} for requestType={}",
                            other.getId(), id, requestType);
                });

        rule.setActive(true);
        rule.setUpdatedBy(actor.getId());
        rule = ruleRepository.save(rule);
        log.info("Approval rule activated: id={} requestType={} by={}", rule.getId(), rule.getRequestType(), actor.getId());
        return toResponse(rule);
    }

    @Transactional
    public ApprovalRuleResponse deactivate(UUID id, String actorEmail) {
        User actor = requireUser(actorEmail);
        ApprovalRule rule = requireRule(id);
        rule.setActive(false);
        rule.setUpdatedBy(actor.getId());
        rule = ruleRepository.save(rule);
        log.info("Approval rule deactivated: id={} requestType={} by={} — requests of this type now fall back to the legacy default routing",
                rule.getId(), rule.getRequestType(), actor.getId());
        return toResponse(rule);
    }

    // ── Preview (read-only, never persists) ──

    @Transactional(readOnly = true)
    public ApprovalRulePreviewResponse preview(ApprovalRulePreviewRequest req) {
        if (isLeave(req.getRequestType())) return previewLeave(req);
        validateCore(req.getRequestType(), req.getConditionField(), req.getOperator(), req.getConditionValue(), req.getApprovalStages());
        List<String> stages = normalizeStages(req.getApprovalStages());
        BigDecimal conditionValue = new BigDecimal(req.getConditionValue().trim());
        BigDecimal sampleValue = req.getSampleValue() != null ? req.getSampleValue() : conditionValue;

        boolean conditionResult = ApprovalRuleEvaluationService.evaluateCondition(sampleValue, req.getOperator(), conditionValue);
        List<String> newRouting = conditionResult ? stages : defaultSingleStage(req.getRequestType());

        List<String> currentRouting;
        if (ApprovalRuleEvaluationService.REQUEST_TYPE_EXPENSE.equals(req.getRequestType())) {
            currentRouting = currentExpenseRouting(sampleValue);
        } else if (ApprovalRuleEvaluationService.REQUEST_TYPE_PAYROLL_RUN.equals(req.getRequestType())) {
            currentRouting = currentPayrollRunRouting(sampleValue);
        } else {
            currentRouting = defaultSingleStage(req.getRequestType());
        }

        return ApprovalRulePreviewResponse.builder()
                .conditionField(req.getConditionField())
                .operator(req.getOperator())
                .conditionValue(conditionValue.toPlainString())
                .sampleValue(sampleValue)
                .conditionExpression(sampleValue.toPlainString() + " " + req.getOperator() + " " + conditionValue.toPlainString())
                .conditionResult(conditionResult)
                .currentRouting(currentRouting)
                .newRouting(newRouting)
                .build();
    }

    /** Reuses the exact same production evaluation logic — preview can never drift from reality. */
    private List<String> currentExpenseRouting(BigDecimal sampleValue) {
        return evaluationService.evaluateExpense(sampleValue).requiredStages();
    }

    /** Reuses the exact same production evaluation logic — preview can never drift from reality. */
    private List<String> currentPayrollRunRouting(BigDecimal sampleValue) {
        return evaluationService.evaluatePayrollRun(sampleValue).requiredStages();
    }

    /** The single-stage routing a non-matching condition falls back to, per request type — EXPENSE
     * keeps its historical Manager-only fallback; PAYROLL_RUN falls back to HR_ADMIN-only (MANAGER
     * is not a valid payroll stage — see ALLOWED_STAGE_ROLES_BY_REQUEST_TYPE). */
    private List<String> defaultSingleStage(String requestType) {
        return ApprovalRuleEvaluationService.REQUEST_TYPE_PAYROLL_RUN.equals(requestType)
                ? List.of(ApprovalRuleEvaluationService.ROLE_HR_ADMIN)
                : List.of(ApprovalRuleEvaluationService.ROLE_MANAGER);
    }

    // ── Validation ──

    private void validate(ApprovalRuleRequest req, UUID excludeId) {
        if (isLeave(req.getRequestType())) {
            validateLeave(req.getConditionField(), req.getOperator(), req.getConditionValue(), req.getLeaveTypeId(),
                    req.getPriority(), req.getLevels());
            UUID self = excludeId != null ? excludeId : new UUID(0, 0);
            BigDecimal days = new BigDecimal(req.getConditionValue().trim());
            boolean duplicate = ruleRepository.findByRequestTypeOrderByCreatedAtDesc(req.getRequestType()).stream()
                    .anyMatch(r -> !r.getId().equals(self) && java.util.Objects.equals(r.getLeaveTypeId(), req.getLeaveTypeId())
                            && r.getOperator().equals(req.getOperator())
                            && new BigDecimal(r.getConditionValue()).compareTo(days) == 0);
            if (duplicate) {
                throw new IllegalArgumentException(
                        "A leave rule with the same leave type, operator and number of days already exists");
            }
            return;
        }
        validateCore(req.getRequestType(), req.getConditionField(), req.getOperator(), req.getConditionValue(), req.getApprovalStages());

        boolean duplicate = ruleRepository.existsByRequestTypeAndConditionFieldAndOperatorAndConditionValueAndIdNot(
                req.getRequestType(), req.getConditionField(), req.getOperator(), req.getConditionValue().trim(),
                excludeId != null ? excludeId : new UUID(0, 0));
        if (duplicate) {
            throw new IllegalArgumentException(
                    "A rule with the same request type, condition field, operator and value already exists");
        }
    }

    private void validateCore(String requestType, String conditionField, String operator, String conditionValue,
                               List<String> approvalStages) {
        if (!SUPPORTED_REQUEST_TYPES.contains(requestType)) {
            throw new IllegalArgumentException("Unsupported request type: " + requestType);
        }
        Set<String> allowedFields = CONDITION_FIELDS_BY_REQUEST_TYPE.getOrDefault(requestType, Set.of());
        if (!allowedFields.contains(conditionField)) {
            throw new IllegalArgumentException("Invalid condition field '" + conditionField + "' for request type " + requestType);
        }
        if (!SUPPORTED_OPERATORS.contains(operator)) {
            throw new IllegalArgumentException("Invalid operator: " + operator);
        }
        if (conditionValue == null || conditionValue.isBlank()) {
            throw new IllegalArgumentException("Condition value is required");
        }
        // Phase 1: AMOUNT is the only condition field, and it's always numeric — this branch is
        // structural (not an if-this-field-then check), matching CONDITION_FIELDS_BY_REQUEST_TYPE
        // having exactly one entry per request type today.
        BigDecimal parsedValue;
        try {
            parsedValue = new BigDecimal(conditionValue.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Condition value must be a valid number: " + conditionValue);
        }
        if (parsedValue.signum() < 0) {
            throw new IllegalArgumentException("Condition value cannot be negative");
        }

        List<String> stages = normalizeStages(approvalStages);
        if (stages.isEmpty()) {
            throw new IllegalArgumentException("At least one approval stage is required");
        }
        // ExpenseService#nextFinalStage looks a stage up by indexOf, so a repeated stage would send
        // finalApprove round the same stage forever.
        if (new HashSet<>(stages).size() != stages.size()) {
            throw new IllegalArgumentException("Each approval stage can appear only once");
        }
        Set<String> allowedStages = approvalStageLabels().keySet();
        // US-C09: PAYROLL_RUN additionally restricts which of those real stage values are valid for
        // it (no MANAGER, no custom role — see ApprovalRuleEvaluationService's class Javadoc,
        // Decision #19/Q-07). A request type absent from this map (EXPENSE) has no extra
        // restriction beyond "a real stage value" — custom roles remain usable there.
        Set<String> allowedStageRoles = ALLOWED_STAGE_ROLES_BY_REQUEST_TYPE.getOrDefault(requestType, allowedStages);
        for (String stage : stages) {
            if (!allowedStages.contains(stage)) {
                throw new IllegalArgumentException("Invalid approval role: " + stage);
            }
            if (!allowedStageRoles.contains(stage)) {
                throw new IllegalArgumentException(stage + " is not a valid approval stage for request type " + requestType);
            }
        }
        String requiredFirstStage = REQUIRED_FIRST_STAGE_BY_REQUEST_TYPE.get(requestType);
        if (requiredFirstStage != null && !stages.get(0).equals(requiredFirstStage)) {
            throw new IllegalArgumentException(roleLabel(requiredFirstStage) + " approval is always the first stage for "
                    + requestType + " and must be included");
        }
        // Manager is always stage one regardless (see ApprovalRuleEvaluationService), so a rule
        // with no HR_ADMIN/SUPER_ADMIN/custom-role stage decides nothing except to skip HR final
        // clearance for every claim — whether or not its condition matches. A no-op for
        // PAYROLL_RUN: MANAGER is never an allowed payroll stage, so this can never trigger there,
        // and a single HR_ADMIN-only payroll rule is fully valid (just means "never escalate").
        if (stages.stream().allMatch(ApprovalRuleEvaluationService.ROLE_MANAGER::equals)) {
            throw new IllegalArgumentException("At least one second-approval role (HR Admin, Super Admin or a custom role) is required");
        }
    }

    /**
     * Every value a stage may hold right now -> its display name, in picker order: the system
     * stages, then each ACTIVE custom role (V236) by name. A custom-role stage is acted on by that
     * role's holders (see ExpenseService#canActAtFinalStage); an inactive one can't be newly picked.
     */
    private Map<String, String> approvalStageLabels() {
        List<Role> roles = roleRepository.findAll();
        Map<String, String> labels = new LinkedHashMap<>();
        for (String code : SUPPORTED_APPROVAL_ROLES) {
            labels.put(code, roles.stream().filter(r -> code.equals(r.getCode()))
                    .map(Role::getDisplayName).findFirst().orElse(code));
        }
        roles.stream().filter(r -> !r.isSystem() && r.isActive())
                .sorted(Comparator.comparing(Role::getDisplayName, String.CASE_INSENSITIVE_ORDER))
                .forEach(r -> labels.put(r.getCode(), r.getDisplayName()));
        return labels;
    }

    private static String roleLabel(String roleCode) {
        return switch (roleCode) {
            case "MANAGER" -> "Manager";
            case "HR_ADMIN" -> "HR Admin";
            case "SUPER_ADMIN" -> "Super Admin";
            default -> roleCode;
        };
    }

    private List<String> normalizeStages(List<String> stages) {
        return stages.stream().map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toList());
    }

    // ── LV-12: LEAVE rules ──

    private static boolean isLeave(String requestType) {
        return ApprovalRuleEvaluationService.REQUEST_TYPE_LEAVE.equals(requestType);
    }

    /**
     * A LEAVE rule: DAYS compared with a number of days, optionally one leave type, a priority (1-999), and 1-5
     * levels - each a reporting manager, skip-level manager, HR, or a named active user who can approve leave
     * (leave:APPROVE:TEAM), with an optional SLA of 1-720 hours. The same approver can't appear twice.
     */
    private void validateLeave(String conditionField, String operator, String conditionValue, UUID leaveTypeId,
                               Integer priority, List<ApprovalRuleLevelDto> levels) {
        if (!ApprovalRuleEvaluationService.CONDITION_FIELD_DAYS.equals(conditionField)) {
            throw new IllegalArgumentException("Invalid condition field '" + conditionField + "' for request type LEAVE");
        }
        if (!SUPPORTED_OPERATORS.contains(operator)) {
            throw new IllegalArgumentException("Invalid operator: " + operator);
        }
        if (conditionValue == null || conditionValue.isBlank()) {
            throw new IllegalArgumentException("Number of days is required");
        }
        BigDecimal days;
        try {
            days = new BigDecimal(conditionValue.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Number of days must be a number: " + conditionValue);
        }
        if (days.signum() < 0 || days.compareTo(new BigDecimal("366")) > 0) {
            throw new IllegalArgumentException("Number of days must be between 0 and 366");
        }
        if (leaveTypeId != null && leaveTypeRepository.findById(leaveTypeId).isEmpty()) {
            throw new IllegalArgumentException("Unknown leave type");
        }
        if (priority != null && (priority < 1 || priority > 999)) {
            throw new IllegalArgumentException("Priority must be between 1 and 999");
        }
        if (levels == null || levels.isEmpty()) {
            throw new IllegalArgumentException("Add at least one approval level");
        }
        if (levels.size() > MAX_LEAVE_LEVELS) {
            throw new IllegalArgumentException("A leave rule can have at most " + MAX_LEAVE_LEVELS + " levels");
        }
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < levels.size(); i++) {
            ApprovalRuleLevelDto level = levels.get(i);
            String at = "Level " + (i + 1) + ": ";
            String type = level.getApproverType();
            if (type == null || !LEAVE_LEVEL_TYPES.containsKey(type)) {
                throw new IllegalArgumentException(at + "choose who approves");
            }
            if (ApprovalRuleLevel.USER.equals(type)) {
                if (level.getApproverUserId() == null) {
                    throw new IllegalArgumentException(at + "choose the user who approves");
                }
                User user = userRepository.findById(level.getApproverUserId())
                        .filter(u -> u.isActive() && u.getDeletedAt() == null)
                        .orElseThrow(() -> new IllegalArgumentException(at + "the user is not an active user"));
                if (!effectivePermissionService.hasAuthority(user, LEAVE_APPROVER_AUTHORITY)) {
                    throw new IllegalArgumentException(at + userDisplayName(user.getId())
                            + " can't approve leave (they need the leave approval permission)");
                }
            } else if (level.getApproverUserId() != null) {
                throw new IllegalArgumentException(at + "only a named-user level takes a user");
            }
            if (level.getSlaHours() != null && (level.getSlaHours() < 1 || level.getSlaHours() > MAX_SLA_HOURS)) {
                throw new IllegalArgumentException(at + "the SLA must be between 1 and " + MAX_SLA_HOURS + " hours");
            }
            if (!seen.add(type + ":" + level.getApproverUserId())) {
                throw new IllegalArgumentException(at + "the same approver is already a level of this rule");
            }
        }
    }

    /** Saves a validated LEAVE rule and replaces its levels. */
    private ApprovalRule saveLeave(ApprovalRule rule, ApprovalRuleRequest req) {
        rule.setConditionField(ApprovalRuleEvaluationService.CONDITION_FIELD_DAYS);
        rule.setOperator(req.getOperator());
        rule.setConditionValue(new BigDecimal(req.getConditionValue().trim()).stripTrailingZeros().toPlainString());
        rule.setLeaveTypeId(req.getLeaveTypeId());
        rule.setPriority(req.getPriority() != null ? req.getPriority() : DEFAULT_LEAVE_PRIORITY);
        rule.setApprovalStages(ApprovalRuleEvaluationService.toCsv(
                req.getLevels().stream().map(ApprovalRuleLevelDto::getApproverType).toList()));
        rule = ruleRepository.save(rule);
        levelRepository.deleteByRuleId(rule.getId());
        List<ApprovalRuleLevel> levels = new ArrayList<>();
        for (int i = 0; i < req.getLevels().size(); i++) {
            ApprovalRuleLevelDto l = req.getLevels().get(i);
            levels.add(ApprovalRuleLevel.builder().ruleId(rule.getId()).levelNo(i + 1).approverType(l.getApproverType())
                    .approverUserId(ApprovalRuleLevel.USER.equals(l.getApproverType()) ? l.getApproverUserId() : null)
                    .slaHours(l.getSlaHours()).build());
        }
        levelRepository.saveAll(levels);
        return rule;
    }

    /**
     * Preview of a draft LEAVE rule against a sample request (days, and a leave type - the rule's own when not
     * given): does it match, which levels it would route through, and what the active rules route it to today.
     */
    private ApprovalRulePreviewResponse previewLeave(ApprovalRulePreviewRequest req) {
        validateLeave(req.getConditionField(), req.getOperator(), req.getConditionValue(), req.getLeaveTypeId(), null,
                req.getLevels());
        BigDecimal conditionValue = new BigDecimal(req.getConditionValue().trim());
        BigDecimal sampleDays = req.getSampleValue() != null ? req.getSampleValue() : conditionValue;
        UUID sampleType = req.getSampleLeaveTypeId() != null ? req.getSampleLeaveTypeId() : req.getLeaveTypeId();
        ApprovalRule draft = ApprovalRule.builder().leaveTypeId(req.getLeaveTypeId()).operator(req.getOperator())
                .conditionValue(conditionValue.toPlainString()).build();
        boolean matches = ApprovalRuleEvaluationService.leaveRuleMatches(draft, sampleType, sampleDays);

        List<String> current = evaluationService.evaluateLeave(sampleType, sampleDays)
                .map(r -> levelLabels(levelsOf(r.getId())))
                .orElse(List.of(LEAVE_LEVEL_TYPES.get(ApprovalRuleLevel.REPORTING_MANAGER)));
        List<String> draftRouting = levelLabels(req.getLevels().stream().map(l -> ApprovalRuleLevel.builder()
                .approverType(l.getApproverType()).approverUserId(l.getApproverUserId()).slaHours(l.getSlaHours()).build()).toList());

        String typeName = sampleType == null ? "Any leave type"
                : leaveTypeRepository.findById(sampleType).map(LeaveType::getName).orElse("Leave");
        boolean typeMatches = req.getLeaveTypeId() == null || req.getLeaveTypeId().equals(sampleType);
        return ApprovalRulePreviewResponse.builder()
                .conditionField(req.getConditionField())
                .operator(req.getOperator())
                .conditionValue(conditionValue.toPlainString())
                .sampleValue(sampleDays)
                .conditionExpression(typeName + (typeMatches ? "" : " (the rule is for another type)") + ", "
                        + sampleDays.stripTrailingZeros().toPlainString() + " days " + req.getOperator() + " "
                        + conditionValue.toPlainString())
                .conditionResult(matches)
                .currentRouting(current)
                .newRouting(matches ? draftRouting : current)
                .build();
    }

    private List<ApprovalRuleLevel> levelsOf(UUID ruleId) {
        return levelRepository.findByRuleIdOrderByLevelNoAsc(ruleId);
    }

    /** "Reporting manager (48h)", "HR", "Ravi Kumar (24h)". */
    private List<String> levelLabels(List<ApprovalRuleLevel> levels) {
        return levels.stream().map(l -> levelLabel(l.getApproverType(), l.getApproverUserId())
                + (l.getSlaHours() != null ? " (" + l.getSlaHours() + "h)" : "")).toList();
    }

    private String levelLabel(String type, UUID userId) {
        if (ApprovalRuleLevel.USER.equals(type)) return userId == null ? "Named user" : userDisplayName(userId);
        return LEAVE_LEVEL_TYPES.getOrDefault(type, type);
    }

    /** Active users who can approve leave (leave:APPROVE:TEAM or above), by name - who a level may name. */
    private List<ApprovalRuleMetadataResponse.Option> leaveApproverOptions() {
        Set<UUID> ids = effectivePermissionService.activeUserIdsWithAuthority("leave", "APPROVE", "TEAM");
        if (ids == null || ids.isEmpty()) return List.of();
        Map<UUID, String> names = employeeRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Employee::getUserId, Employee::getFullName, (a, b) -> a));
        return userRepository.findAllById(ids).stream()
                .map(u -> new ApprovalRuleMetadataResponse.Option(u.getId().toString(), names.getOrDefault(u.getId(), u.getEmail())))
                .sorted(Comparator.comparing(ApprovalRuleMetadataResponse.Option::label, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    // ── Helpers ──

    private ApprovalRule requireRule(UUID id) {
        return ruleRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Approval rule not found: " + id));
    }

    private User requireUser(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private ApprovalRuleResponse toResponse(ApprovalRule rule) {
        boolean leave = isLeave(rule.getRequestType());
        List<ApprovalRuleLevelDto> levels = !leave || rule.getId() == null ? List.of() : levelsOf(rule.getId()).stream()
                .map(l -> ApprovalRuleLevelDto.builder().approverType(l.getApproverType()).approverUserId(l.getApproverUserId())
                        .slaHours(l.getSlaHours())
                        .approverName(l.getApproverUserId() != null ? userDisplayName(l.getApproverUserId()) : null)
                        .label(levelLabel(l.getApproverType(), l.getApproverUserId())).build())
                .toList();
        return ApprovalRuleResponse.builder()
                .leaveTypeId(rule.getLeaveTypeId())
                .leaveTypeName(rule.getLeaveTypeId() == null ? null
                        : leaveTypeRepository.findById(rule.getLeaveTypeId()).map(LeaveType::getName).orElse(null))
                .priority(rule.getPriority())
                .levels(levels)
                .id(rule.getId())
                .ruleName(rule.getRuleName())
                .requestType(rule.getRequestType())
                .conditionField(rule.getConditionField())
                .operator(rule.getOperator())
                .conditionValue(rule.getConditionValue())
                .approvalStages(ApprovalRuleEvaluationService.parseStages(rule.getApprovalStages()))
                .active(rule.isActive())
                .createdByName(userDisplayName(rule.getCreatedBy()))
                .createdAt(rule.getCreatedAt())
                .updatedByName(rule.getUpdatedBy() != null ? userDisplayName(rule.getUpdatedBy()) : null)
                .updatedAt(rule.getUpdatedAt())
                .build();
    }

    private String userDisplayName(UUID userId) {
        if (userId == null) return null;
        return employeeRepository.findById(userId).map(Employee::getFullName)
                .orElseGet(() -> userRepository.findById(userId).map(User::getEmail).orElse("Unknown"));
    }
}
