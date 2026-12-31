package com.nforce.onehr.service;

import com.nforce.onehr.dto.workflow.ApprovalRulePreviewRequest;
import com.nforce.onehr.dto.workflow.ApprovalRulePreviewResponse;
import com.nforce.onehr.dto.workflow.ApprovalRuleRequest;
import com.nforce.onehr.dto.workflow.ApprovalRuleResponse;
import com.nforce.onehr.entity.ApprovalRule;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.ApprovalRuleRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.RoleRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ApprovalRuleServiceTest {

    @Mock private ApprovalRuleRepository ruleRepository;
    @Mock private ApprovalRuleEvaluationService evaluationService;
    @Mock private UserRepository userRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private com.nforce.onehr.repository.ApprovalRuleLevelRepository levelRepository;
    @Mock private com.nforce.onehr.repository.LeaveTypeRepository leaveTypeRepository;
    @Mock private com.nforce.onehr.security.EffectivePermissionService effectivePermissionService;

    @InjectMocks
    private ApprovalRuleService service;

    private final String actorEmail = "superadmin@test.com";
    private User actor;

    @BeforeEach
    void setUp() {
        actor = User.builder().id(UUID.randomUUID()).email(actorEmail).build();
    }

    private ApprovalRuleRequest validExpenseRuleRequest() {
        ApprovalRuleRequest req = new ApprovalRuleRequest();
        req.setRuleName("Second approval above $500");
        req.setRequestType("EXPENSE");
        req.setConditionField("AMOUNT");
        req.setOperator(">");
        req.setConditionValue("500");
        req.setApprovalStages(List.of("MANAGER", "HR_ADMIN"));
        return req;
    }

    // ── Rule creation ─────────

    @Test
    void create_validRequest_savesInactiveRule() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        when(ruleRepository.existsByRequestTypeAndConditionFieldAndOperatorAndConditionValueAndIdNot(
                any(), any(), any(), any(), any())).thenReturn(false);
        when(ruleRepository.save(any(ApprovalRule.class))).thenAnswer(inv -> {
            ApprovalRule r = inv.getArgument(0);
            r.setId(UUID.randomUUID());
            return r;
        });
        lenient().when(employeeRepository.findById(actor.getId())).thenReturn(Optional.empty());

        ApprovalRuleResponse res = service.create(validExpenseRuleRequest(), actorEmail);

        assertNotNull(res.getId());
        assertFalse(res.isActive(), "a newly created rule must start inactive (Save Draft, not Activate)");
        assertEquals(List.of("MANAGER", "HR_ADMIN"), res.getApprovalStages());
        verify(ruleRepository).save(any(ApprovalRule.class));
    }

    // ── Rule validation — invalid configurations must be rejected, never silently saved ─────────

    // "Missing rule name" is rejected by @NotBlank on ApprovalRuleRequest.ruleName at the
    // controller boundary (jakarta validation -> MethodArgumentNotValidException -> 400, same as
    // every other @Valid-annotated request DTO in this codebase) — a service-layer unit test
    // would only be exercising Mockito, not real validation, so that case belongs to a
    // controller-level/@WebMvcTest, not here.

    /** Exactly what the Workflow Studio form sends for a payroll rule: HR Admin first, optionally Super Admin. */
    @Test
    void payrollRule_canBeCreatedAndPreviewed_andNeverStartsWithTheManager() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        when(ruleRepository.save(any(ApprovalRule.class))).thenAnswer(inv -> inv.getArgument(0));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setRequestType("PAYROLL_RUN");
        req.setConditionField("TOTAL_NET");
        req.setConditionValue("5000000");
        req.setApprovalStages(List.of("HR_ADMIN", "SUPER_ADMIN"));
        assertEquals(List.of("HR_ADMIN", "SUPER_ADMIN"), service.create(req, actorEmail).getApprovalStages());

        when(evaluationService.evaluatePayrollRun(any()))
                .thenReturn(new ApprovalRuleEvaluationService.Decision(false, List.of("HR_ADMIN"), null));
        ApprovalRulePreviewRequest preview = new ApprovalRulePreviewRequest();
        preview.setRequestType("PAYROLL_RUN");
        preview.setConditionField("TOTAL_NET");
        preview.setOperator(">");
        preview.setConditionValue("5000000");
        preview.setSampleValue(new BigDecimal("6000000"));
        preview.setApprovalStages(List.of("HR_ADMIN", "SUPER_ADMIN"));
        assertEquals(List.of("HR_ADMIN", "SUPER_ADMIN"), service.preview(preview).getNewRouting());

        req.setApprovalStages(List.of("MANAGER", "HR_ADMIN"));
        assertThrows(IllegalArgumentException.class, () -> service.create(req, actorEmail));
    }

    @Test
    void create_repeatedStage_rejected() {
        // A repeated stage made ExpenseService#finalApprove loop forever (nextFinalStage uses indexOf).
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setApprovalStages(List.of("MANAGER", "HR_ADMIN", "HR_ADMIN"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(req, actorEmail));
        assertTrue(ex.getMessage().contains("only once"));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void create_unsupportedRequestType_rejected() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setRequestType("ASSET");

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(req, actorEmail));
        assertTrue(ex.getMessage().contains("Unsupported request type"));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void create_invalidConditionField_rejected() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setConditionField("InvalidCategoryName");

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(req, actorEmail));
        assertTrue(ex.getMessage().contains("Invalid condition field"));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void create_invalidOperator_rejected() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setOperator("!=");

        assertThrows(IllegalArgumentException.class, () -> service.create(req, actorEmail));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void create_nonNumericConditionValue_rejected() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setConditionValue("not-a-number");

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(req, actorEmail));
        assertTrue(ex.getMessage().contains("valid number"));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void create_negativeConditionValue_rejected() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setConditionValue("-100");

        assertThrows(IllegalArgumentException.class, () -> service.create(req, actorEmail));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void create_invalidApprovalRole_rejected() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setApprovalStages(List.of("MANAGER", "FINANCE_DIRECTOR"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(req, actorEmail));
        assertTrue(ex.getMessage().contains("Invalid approval role"));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void create_approvalStagesMissingManagerFirst_rejected() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setApprovalStages(List.of("HR_ADMIN"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(req, actorEmail));
        assertTrue(ex.getMessage().contains("Manager approval is always the first stage"));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void create_managerOnlyStages_rejected_wouldSkipHrFinalClearanceForEveryClaim() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setApprovalStages(List.of("MANAGER"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(req, actorEmail));
        assertTrue(ex.getMessage().contains("second-approval role"));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void create_duplicateRule_rejected() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        when(ruleRepository.existsByRequestTypeAndConditionFieldAndOperatorAndConditionValueAndIdNot(
                eq("EXPENSE"), eq("AMOUNT"), eq(">"), eq("500"), any())).thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(validExpenseRuleRequest(), actorEmail));
        assertTrue(ex.getMessage().contains("already exists"));
        verify(ruleRepository, never()).save(any());
    }

    // ── Rule update ─────────

    @Test
    void update_existingRule_appliesChanges() {
        ApprovalRule existing = ApprovalRule.builder()
                .id(UUID.randomUUID()).ruleName("Old").requestType("EXPENSE").conditionField("AMOUNT")
                .operator(">").conditionValue("500").approvalStages("MANAGER,HR_ADMIN").active(true)
                .createdBy(actor.getId()).build();

        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        when(ruleRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(ruleRepository.existsByRequestTypeAndConditionFieldAndOperatorAndConditionValueAndIdNot(
                any(), any(), any(), any(), any())).thenReturn(false);
        when(ruleRepository.save(any(ApprovalRule.class))).thenAnswer(inv -> inv.getArgument(0));

        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setConditionValue("1000");

        ApprovalRuleResponse res = service.update(existing.getId(), req, actorEmail);

        assertEquals("1000", res.getConditionValue());
        assertTrue(res.isActive(), "editing an active rule must not implicitly deactivate it");
    }

    @Test
    void update_nonExistentRule_throwsNoSuchElement() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        UUID missingId = UUID.randomUUID();
        when(ruleRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThrows(java.util.NoSuchElementException.class,
                () -> service.update(missingId, validExpenseRuleRequest(), actorEmail));
    }

    // ── Activation / deactivation ─────────

    @Test
    void activate_noOtherActiveRule_activatesCleanly() {
        ApprovalRule rule = ApprovalRule.builder()
                .id(UUID.randomUUID()).requestType("EXPENSE").conditionField("AMOUNT")
                .operator(">").conditionValue("500").approvalStages("MANAGER,HR_ADMIN").active(false).build();

        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        when(ruleRepository.findById(rule.getId())).thenReturn(Optional.of(rule));
        when(ruleRepository.findByRequestTypeAndActiveTrue("EXPENSE")).thenReturn(Optional.empty());
        when(ruleRepository.save(any(ApprovalRule.class))).thenAnswer(inv -> inv.getArgument(0));

        ApprovalRuleResponse res = service.activate(rule.getId(), actorEmail);

        assertTrue(res.isActive());
        verify(ruleRepository, times(1)).save(any(ApprovalRule.class));
    }

    @Test
    void activate_anotherRuleAlreadyActiveForSameType_autoDeactivatesIt() {
        UUID otherId = UUID.randomUUID();
        ApprovalRule other = ApprovalRule.builder()
                .id(otherId).requestType("EXPENSE").conditionField("AMOUNT")
                .operator(">").conditionValue("200").approvalStages("MANAGER,HR_ADMIN").active(true).build();
        ApprovalRule toActivate = ApprovalRule.builder()
                .id(UUID.randomUUID()).requestType("EXPENSE").conditionField("AMOUNT")
                .operator(">").conditionValue("500").approvalStages("MANAGER,HR_ADMIN").active(false).build();

        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        when(ruleRepository.findById(toActivate.getId())).thenReturn(Optional.of(toActivate));
        when(ruleRepository.findByRequestTypeAndActiveTrue("EXPENSE")).thenReturn(Optional.of(other));
        when(ruleRepository.saveAndFlush(other)).thenReturn(other);
        when(ruleRepository.save(any(ApprovalRule.class))).thenAnswer(inv -> inv.getArgument(0));

        ApprovalRuleResponse res = service.activate(toActivate.getId(), actorEmail);

        assertTrue(res.isActive());
        assertFalse(other.isActive(), "the previously active rule for the same requestType must be auto-deactivated, never left active alongside the new one");
        // The deactivation must hit the DB before the activation, or the one-active-per-type
        // partial unique index rejects the activation.
        InOrder inOrder = inOrder(ruleRepository);
        inOrder.verify(ruleRepository).saveAndFlush(other);
        inOrder.verify(ruleRepository).save(toActivate);
    }

    @Test
    void deactivate_setsActiveFalse() {
        ApprovalRule rule = ApprovalRule.builder()
                .id(UUID.randomUUID()).requestType("EXPENSE").conditionField("AMOUNT")
                .operator(">").conditionValue("500").approvalStages("MANAGER,HR_ADMIN").active(true).build();

        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        when(ruleRepository.findById(rule.getId())).thenReturn(Optional.of(rule));
        when(ruleRepository.save(any(ApprovalRule.class))).thenAnswer(inv -> inv.getArgument(0));

        ApprovalRuleResponse res = service.deactivate(rule.getId(), actorEmail);

        assertFalse(res.isActive());
    }

    // ── Delete ─────────

    @Test
    void delete_activeRule_rejected() {
        ApprovalRule rule = ApprovalRule.builder().id(UUID.randomUUID()).active(true).build();
        when(ruleRepository.findById(rule.getId())).thenReturn(Optional.of(rule));

        assertThrows(IllegalStateException.class, () -> service.delete(rule.getId()));
        verify(ruleRepository, never()).delete(any());
    }

    @Test
    void delete_inactiveRule_succeeds() {
        ApprovalRule rule = ApprovalRule.builder().id(UUID.randomUUID()).active(false).build();
        when(ruleRepository.findById(rule.getId())).thenReturn(Optional.of(rule));

        service.delete(rule.getId());

        verify(ruleRepository).delete(rule);
    }

    // ── Preview — read-only, must never persist ─────────

    @Test
    void preview_conditionTrue_returnsBothStages_andNeverPersists() {
        when(evaluationService.evaluateExpense(any())).thenReturn(
                new ApprovalRuleEvaluationService.Decision(true, List.of("MANAGER", "HR_ADMIN"), null));

        ApprovalRulePreviewRequest req = new ApprovalRulePreviewRequest();
        req.setRequestType("EXPENSE");
        req.setConditionField("AMOUNT");
        req.setOperator(">");
        req.setConditionValue("500");
        req.setApprovalStages(List.of("MANAGER", "HR_ADMIN"));
        req.setSampleValue(new BigDecimal("750"));

        ApprovalRulePreviewResponse res = service.preview(req);

        assertTrue(res.isConditionResult());
        assertEquals(List.of("MANAGER", "HR_ADMIN"), res.getNewRouting());
        assertEquals("750 > 500", res.getConditionExpression());
        verify(ruleRepository, never()).save(any());
        verify(ruleRepository, never()).delete(any());
    }

    @Test
    void preview_conditionFalse_returnsManagerOnly() {
        when(evaluationService.evaluateExpense(any())).thenReturn(
                new ApprovalRuleEvaluationService.Decision(true, List.of("MANAGER", "HR_ADMIN"), null));

        ApprovalRulePreviewRequest req = new ApprovalRulePreviewRequest();
        req.setRequestType("EXPENSE");
        req.setConditionField("AMOUNT");
        req.setOperator(">");
        req.setConditionValue("500");
        req.setApprovalStages(List.of("MANAGER", "HR_ADMIN"));
        req.setSampleValue(new BigDecimal("300"));

        ApprovalRulePreviewResponse res = service.preview(req);

        assertFalse(res.isConditionResult());
        assertEquals(List.of("MANAGER"), res.getNewRouting());
    }

    @Test
    void preview_invalidDraft_rejectedJustLikeCreate() {
        ApprovalRulePreviewRequest req = new ApprovalRulePreviewRequest();
        req.setRequestType("EXPENSE");
        req.setConditionField("InvalidCategoryName");
        req.setOperator(">");
        req.setConditionValue("500");
        req.setApprovalStages(List.of("MANAGER"));

        assertThrows(IllegalArgumentException.class, () -> service.preview(req));
    }

    // ── Custom roles as stages (V236) ─────────

    private static Role customRole(String code, String name, boolean active) {
        return Role.builder().id(code.hashCode()).code(code).displayName(name).system(false).active(active).build();
    }

    private void stubCreateSucceeds() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        lenient().when(ruleRepository.existsByRequestTypeAndConditionFieldAndOperatorAndConditionValueAndIdNot(
                any(), any(), any(), any(), any())).thenReturn(false);
        lenient().when(ruleRepository.save(any(ApprovalRule.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void create_activeCustomRoleStage_accepted() {
        stubCreateSucceeds();
        when(roleRepository.findAll()).thenReturn(List.of(customRole("CUSTOM_FIN", "Finance", true)));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setApprovalStages(List.of("MANAGER", "CUSTOM_FIN"));

        assertEquals(List.of("MANAGER", "CUSTOM_FIN"), service.create(req, actorEmail).getApprovalStages());
    }

    @Test
    void create_inactiveCustomRoleStage_rejected() {
        stubCreateSucceeds();
        when(roleRepository.findAll()).thenReturn(List.of(customRole("CUSTOM_FIN", "Finance", false)));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setApprovalStages(List.of("MANAGER", "CUSTOM_FIN"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.create(req, actorEmail));
        assertTrue(ex.getMessage().contains("Invalid approval role"));
    }

    @Test
    void create_nonStageSystemRole_stillRejected() {
        stubCreateSucceeds();
        when(roleRepository.findAll()).thenReturn(List.of(
                Role.builder().id(1).code("EMPLOYEE").displayName("Employee").system(true).build()));
        ApprovalRuleRequest req = validExpenseRuleRequest();
        req.setApprovalStages(List.of("MANAGER", "EMPLOYEE"));

        assertThrows(IllegalArgumentException.class, () -> service.create(req, actorEmail));
    }

    @Test
    void metadata_listsSystemStagesThenActiveCustomRoles_withLabels() {
        when(roleRepository.findAll()).thenReturn(List.of(
                Role.builder().id(3).code("HR_ADMIN").displayName("HR Admin").system(true).build(),
                customRole("CUSTOM_FIN", "Finance", true),
                customRole("CUSTOM_OLD", "Old", false)));

        var md = service.metadata();

        assertEquals(List.of("MANAGER", "HR_ADMIN", "SUPER_ADMIN", "CUSTOM_FIN"), md.getApprovalRoles());
        assertEquals("HR Admin", md.getApprovalRoleLabels().get("HR_ADMIN"));
        assertEquals("Finance", md.getApprovalRoleLabels().get("CUSTOM_FIN"));
        assertEquals("SUPER_ADMIN", md.getApprovalRoleLabels().get("SUPER_ADMIN"), "falls back to the code");
    }

    // ── LV-12: LEAVE rules ──

    private com.nforce.onehr.dto.workflow.ApprovalRuleLevelDto lvl(String type, UUID user, Integer sla) {
        return com.nforce.onehr.dto.workflow.ApprovalRuleLevelDto.builder().approverType(type).approverUserId(user).slaHours(sla).build();
    }

    private ApprovalRuleRequest leaveRule(List<com.nforce.onehr.dto.workflow.ApprovalRuleLevelDto> levels) {
        ApprovalRuleRequest req = new ApprovalRuleRequest();
        req.setRuleName("Long leave");
        req.setRequestType("LEAVE");
        req.setConditionField("DAYS");
        req.setOperator(">");
        req.setConditionValue("5");
        req.setApprovalStages(List.of("REPORTING_MANAGER"));
        req.setLevels(levels);
        return req;
    }

    @Test
    void leave_create_savesTheLevelsInOrder_withTheirSla_andADefaultPriority() {
        stubCreateSucceeds();
        when(ruleRepository.save(any(ApprovalRule.class))).thenAnswer(inv -> {
            ApprovalRule r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });

        service.create(leaveRule(List.of(lvl("REPORTING_MANAGER", null, 48), lvl("HR", null, 24))), actorEmail);

        org.mockito.ArgumentCaptor<List<com.nforce.onehr.entity.ApprovalRuleLevel>> saved = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(levelRepository).saveAll(saved.capture());
        assertEquals(2, saved.getValue().size());
        assertEquals("HR", saved.getValue().get(1).getApproverType());
        assertEquals(2, saved.getValue().get(1).getLevelNo());
        assertEquals(48, saved.getValue().get(0).getSlaHours());
        org.mockito.ArgumentCaptor<ApprovalRule> rule = org.mockito.ArgumentCaptor.forClass(ApprovalRule.class);
        verify(ruleRepository).save(rule.capture());
        assertEquals(100, rule.getValue().getPriority());
        assertEquals("REPORTING_MANAGER,HR", rule.getValue().getApprovalStages());
        assertFalse(rule.getValue().isActive());
    }

    @Test
    void leave_aNamedUser_mustBeAnActiveUserWhoCanApproveLeave() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        User clerk = User.builder().id(UUID.randomUUID()).email("clerk@test.com").active(true).build();
        when(userRepository.findById(clerk.getId())).thenReturn(Optional.of(clerk));
        when(effectivePermissionService.hasAuthority(clerk, "leave:APPROVE:TEAM")).thenReturn(false);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(leaveRule(List.of(lvl("USER", clerk.getId(), null))), actorEmail));
        assertTrue(ex.getMessage().contains("can't approve leave"));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void leave_levelsAreChecked_count_sla_andRepeats() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        assertThrows(IllegalArgumentException.class, () -> service.create(leaveRule(List.of()), actorEmail));
        assertThrows(IllegalArgumentException.class, () -> service.create(leaveRule(List.of(
                lvl("REPORTING_MANAGER", null, null), lvl("SKIP_LEVEL_MANAGER", null, null), lvl("HR", null, null),
                lvl("REPORTING_MANAGER", null, 1), lvl("HR", null, 2), lvl("SKIP_LEVEL_MANAGER", null, 3))), actorEmail));
        IllegalArgumentException sla = assertThrows(IllegalArgumentException.class,
                () -> service.create(leaveRule(List.of(lvl("HR", null, 721))), actorEmail));
        assertTrue(sla.getMessage().contains("SLA"));
        IllegalArgumentException twice = assertThrows(IllegalArgumentException.class,
                () -> service.create(leaveRule(List.of(lvl("HR", null, null), lvl("HR", null, 24))), actorEmail));
        assertTrue(twice.getMessage().contains("already a level"));
        IllegalArgumentException field = assertThrows(IllegalArgumentException.class, () -> {
            ApprovalRuleRequest r = leaveRule(List.of(lvl("HR", null, null)));
            r.setConditionField("AMOUNT");
            service.create(r, actorEmail);
        });
        assertTrue(field.getMessage().contains("Invalid condition field"));
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void leave_activating_leavesTheOtherActiveLeaveRulesActive() {
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        ApprovalRule rule = ApprovalRule.builder().id(UUID.randomUUID()).ruleName("Long leave").requestType("LEAVE")
                .conditionField("DAYS").operator(">").conditionValue("5").approvalStages("HR").active(false)
                .createdBy(actor.getId()).createdAt(java.time.Instant.now()).updatedAt(java.time.Instant.now()).build();
        when(ruleRepository.findById(rule.getId())).thenReturn(Optional.of(rule));
        when(ruleRepository.save(any(ApprovalRule.class))).thenAnswer(inv -> inv.getArgument(0));

        assertTrue(service.activate(rule.getId(), actorEmail).isActive());
        verify(ruleRepository, never()).findByRequestTypeAndActiveTrue(any());
        verify(ruleRepository, never()).saveAndFlush(any());
    }

    @Test
    void leave_preview_matchesOnTheLeaveTypeAndTheDays() {
        UUID paid = UUID.randomUUID();
        UUID sick = UUID.randomUUID();
        when(leaveTypeRepository.findById(paid)).thenReturn(Optional.of(
                com.nforce.onehr.entity.LeaveType.builder().id(paid).code("PAID").name("Paid Leave").build()));
        when(leaveTypeRepository.findById(sick)).thenReturn(Optional.of(
                com.nforce.onehr.entity.LeaveType.builder().id(sick).code("SICK").name("Sick Leave").build()));
        when(evaluationService.evaluateLeave(any(), any())).thenReturn(Optional.empty());
        ApprovalRulePreviewRequest req = new ApprovalRulePreviewRequest();
        req.setRequestType("LEAVE");
        req.setConditionField("DAYS");
        req.setOperator(">");
        req.setConditionValue("5");
        req.setApprovalStages(List.of("REPORTING_MANAGER", "HR"));
        req.setLeaveTypeId(paid);
        req.setLevels(List.of(lvl("REPORTING_MANAGER", null, 48), lvl("HR", null, null)));
        req.setSampleValue(new java.math.BigDecimal("6"));

        ApprovalRulePreviewResponse match = service.preview(req);
        assertTrue(match.isConditionResult());
        assertEquals(List.of("Reporting manager (48h)", "HR"), match.getNewRouting());
        assertEquals(List.of("Reporting manager"), match.getCurrentRouting());

        req.setSampleLeaveTypeId(sick);
        ApprovalRulePreviewResponse otherType = service.preview(req);
        assertFalse(otherType.isConditionResult());
        assertEquals(List.of("Reporting manager"), otherType.getNewRouting());
    }
}
