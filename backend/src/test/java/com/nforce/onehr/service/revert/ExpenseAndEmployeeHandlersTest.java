package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.UserManagementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The Expense and Employee revert handlers, with their services mocked. */
class ExpenseAndEmployeeHandlersTest {

    private final ExpenseClaimRepository claims = mock(ExpenseClaimRepository.class);
    private final EmployeeManagerHistoryRepository managers = mock(EmployeeManagerHistoryRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final UserManagementService users = mock(UserManagementService.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final EmployeeRepository employeeRepository = mock(EmployeeRepository.class);

    private final ExpenseRevertHandler expense = new ExpenseRevertHandler(claims, managers, audit);
    private final EmployeeRevertHandler employee = new EmployeeRevertHandler(users, userRepository, employeeRepository, managers);

    private final UUID emp = UUID.randomUUID();
    private final UUID manager = UUID.randomUUID();
    private final UUID decider = UUID.randomUUID();
    private final User hr = User.builder().id(UUID.randomUUID()).email("hr@x.test").build();

    @BeforeEach
    void setUp() {
        when(managers.findByEmployeeUserIdAndEffectiveToIsNull(any())).thenReturn(Optional.empty());
    }

    private RevertContext ctx(RevertKind kind) {
        return new RevertContext(hr, "Decision recorded on the wrong claim", kind, Instant.now());
    }

    private RevertableOperation op(String module, String type, Object target, Map<String, ?> before, Map<String, ?> after) {
        return RevertableOperation.builder().id(UUID.randomUUID()).module(module).operationType(type)
                .targetType("X").targetId(target.toString()).subjectUserId(emp).actorId(decider)
                .performedAt(Instant.now()).beforeState(RevertStates.write(before)).afterState(RevertStates.write(after))
                .redoable(true).status(RevertableOperation.ACTIVE).version(0L).build();
    }

    // ── Expenses ─────────────────────────────────────────────────────────────────────────────────

    private ExpenseClaim claim(String status) {
        ExpenseClaim c = ExpenseClaim.builder().id(UUID.randomUUID()).employeeUserId(emp).categoryId(1)
                .amount(new BigDecimal("1200")).status(status).build();
        when(claims.findById(c.getId())).thenReturn(Optional.of(c));
        when(claims.findLockedById(c.getId())).thenReturn(Optional.of(c));
        return c;
    }

    @Test
    void expenseRevert_putsAManagerApprovedClaimBackToSubmitted_andRedoAppliesTheDecisionAgain() {
        ExpenseClaim c = claim("SUBMITTED");
        Map<String, Object> before = ExpenseRevertHandler.state(c);
        c.setStatus("MANAGER_APPROVED");
        c.setManagerDecidedBy(decider);
        c.setManagerDecidedAt(Instant.parse("2026-12-04T10:15:30.123456Z"));
        c.setManagerApprovedByRole("MANAGER");
        c.setPendingFinalStage("HR_ADMIN");
        RevertableOperation op = op("expenses", ExpenseRevertHandler.EXPENSE_DECISION, c.getId(), before, ExpenseRevertHandler.state(c));

        Map<String, Object> current = RevertStates.normalize(expense.currentState(op, true));
        assertThat(RevertStates.differingFields(RevertStates.read(op.getAfterState()), current)).isEmpty();
        RevertAssessment a = expense.assess(op, RevertKind.REVERT, current);
        assertThat(a.blockers()).isEmpty();
        assertThat(a.target()).containsEntry("status", "SUBMITTED");
        assertThat(a.notes()).anyMatch(n -> n.contains("manager"));

        expense.revert(op, ctx(RevertKind.REVERT));
        assertThat(c.getStatus()).isEqualTo("SUBMITTED");
        assertThat(c.getManagerDecidedBy()).isNull();
        assertThat(c.getPendingFinalStage()).isNull();
        verify(claims).save(c);
        verify(audit).log(eq(hr.getId()), eq("EXPENSE_DECISION_REVERTED"), eq(c.getId()), any(), contains("wrong claim"));

        expense.redo(op, ctx(RevertKind.REDO));
        assertThat(c.getStatus()).isEqualTo("MANAGER_APPROVED");
        assertThat(c.getManagerDecidedBy()).isEqualTo(decider); // still the original decider
        assertThat(c.getManagerDecidedAt()).isEqualTo(Instant.parse("2026-12-04T10:15:30.123Z"));
        assertThat(c.getPendingFinalStage()).isEqualTo("HR_ADMIN");
    }

    @Test
    void expenseRevert_ofAFinalDecision_returnsToThatStage_andAPaidClaimBlocks() {
        ExpenseClaim c = claim("MANAGER_APPROVED");
        c.setPendingFinalStage("HR_ADMIN");
        Map<String, Object> before = ExpenseRevertHandler.state(c);
        c.setStatus("CLEARED_FOR_PAYROLL");
        c.setPendingFinalStage(null);
        c.setFinalDecidedBy(decider);
        RevertableOperation op = op("expenses", ExpenseRevertHandler.EXPENSE_DECISION, c.getId(), before, ExpenseRevertHandler.state(c));
        assertThat(expense.assess(op, RevertKind.REVERT, expense.currentState(op, false)).notes())
                .anyMatch(n -> n.contains("HR Admin approval queue"));

        c.setStatus("PAID");
        assertThat(expense.assess(op, RevertKind.REVERT, expense.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("paid"));
    }

    @Test
    void expenseRecipients_includeTheManager_onlyWhenTheClaimIsBackAtTheManagerStage() {
        ExpenseClaim c = claim("SUBMITTED");
        when(managers.findByEmployeeUserIdAndEffectiveToIsNull(emp))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(emp).managerUserId(manager).build()));
        RevertableOperation op = op("expenses", ExpenseRevertHandler.EXPENSE_DECISION, c.getId(), Map.of(), Map.of());
        assertThat(expense.recipients(op, RevertKind.REVERT)).containsExactly(emp, decider, manager);
        c.setStatus("MANAGER_APPROVED");
        assertThat(expense.recipients(op, RevertKind.REDO)).containsExactly(emp, decider);
    }

    // ── Employees ────────────────────────────────────────────────────────────────────────────────

    private User account() {
        User u = User.builder().id(emp).email("e@x.test").active(true).build();
        when(userRepository.findById(emp)).thenReturn(Optional.of(u));
        when(userRepository.findLockedById(emp)).thenReturn(Optional.of(u));
        return u;
    }

    @Test
    void changedFields_keepOnlyWhatDiffers() {
        Map<String, Object> before = RevertStates.state("fullName", "A", "departmentId", UUID.fromString("00000000-0000-0000-0000-000000000001"), "managerUserId", null);
        Map<String, Object> after = RevertStates.state("fullName", "B", "departmentId", UUID.fromString("00000000-0000-0000-0000-000000000001"), "managerUserId", manager);
        List<Map<String, Object>> diff = EmployeeRevertHandler.changed(before, after);
        assertThat(diff.get(0)).containsOnlyKeys("fullName", "managerUserId");
        assertThat(diff.get(1)).containsEntry("fullName", "B").containsEntry("managerUserId", manager);
    }

    @Test
    void fieldRevert_readsOnlyTheRecordedFields_passesValidationThrough_andRestoresThroughUserManagement() {
        User u = account();
        Employee e = Employee.builder().userId(emp).user(u).fullName("New Name").employmentType("CONTRACT").build();
        when(employeeRepository.findById(emp)).thenReturn(Optional.of(e));
        RevertableOperation op = op("employees", EmployeeRevertHandler.FIELDS_UPDATED, emp,
                Map.of("fullName", "Old Name"), Map.of("fullName", "New Name"));

        assertThat(employee.currentState(op, true)).containsOnlyKeys("fullName").containsEntry("fullName", "New Name");
        when(users.restoreFieldBlockers(eq(emp), any())).thenReturn(List.of("The previous department is inactive."));
        RevertAssessment a = employee.assess(op, RevertKind.REVERT, employee.currentState(op, false));
        assertThat(a.blockers()).containsExactly("The previous department is inactive.");
        assertThat(a.target()).containsEntry("fullName", "Old Name");

        employee.revert(op, ctx(RevertKind.REVERT));
        verify(users).restoreFieldsForRevert(eq(emp), eq(Map.of("fullName", "Old Name")), eq(hr), any());
        employee.redo(op, ctx(RevertKind.REDO));
        verify(users).restoreFieldsForRevert(eq(emp), eq(Map.of("fullName", "New Name")), eq(hr), any());

        employee.authorize(op, hr);
        verify(users).assertCanManageForRevert(hr, emp);
    }

    @Test
    void deactivationRevert_reactivates_andRedoDeactivatesAgain() {
        User u = account();
        u.setActive(false);
        RevertableOperation op = op("employees", EmployeeRevertHandler.DEACTIVATED, emp, Map.of("active", true), Map.of("active", false));
        when(users.reactivateBlockers(emp)).thenReturn(List.of());
        assertThat(employee.assess(op, RevertKind.REVERT, employee.currentState(op, false)).target()).containsEntry("active", true);
        employee.revert(op, ctx(RevertKind.REVERT));
        verify(users).setActiveForRevert(eq(emp), eq(true), eq(hr), any());
        employee.redo(op, ctx(RevertKind.REDO));
        verify(users).setActiveForRevert(eq(emp), eq(false), eq(hr), any());
    }

    @Test
    void deleteRevert_undeletes_andSaysWhenThePreviousManagerCanNoLongerBeLinked() {
        User u = account();
        u.setActive(false);
        u.setDeletedAt(Instant.now());
        Map<String, Object> before = RevertStates.state("deleted", false, "active", true, "managerUserId", manager);
        Map<String, Object> after = RevertStates.state("deleted", true, "active", false, "managerUserId", null);
        RevertableOperation op = op("employees", EmployeeRevertHandler.DELETED, emp, before, after);
        assertThat(RevertStates.differingFields(after, employee.currentState(op, false))).isEmpty();
        when(users.undeleteBlockers(emp)).thenReturn(List.of());
        when(users.managerProblem(emp, manager)).thenReturn("that account is inactive.");

        RevertAssessment a = employee.assess(op, RevertKind.REVERT, employee.currentState(op, false));
        assertThat(a.blockers()).isEmpty();
        assertThat(a.notes()).anyMatch(n -> n.contains("not linked again"));
        assertThat(a.target()).containsEntry("managerUserId", null).containsEntry("deleted", false);

        employee.revert(op, ctx(RevertKind.REVERT));
        verify(users).undeleteForRevert(eq(emp), eq(true), eq(manager), eq(hr), any());
        employee.redo(op, ctx(RevertKind.REDO));
        verify(users).softDeleteForRevert(eq(emp), eq(hr), any());
        assertThat(employee.recipients(op, RevertKind.REVERT)).containsExactly(emp, decider, manager);
    }
}
