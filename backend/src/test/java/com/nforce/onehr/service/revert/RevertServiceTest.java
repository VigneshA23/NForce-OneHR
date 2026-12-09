package com.nforce.onehr.service.revert;

import com.nforce.onehr.dto.revert.RevertDtos.PreviewView;
import com.nforce.onehr.dto.revert.RevertDtos.ResultView;
import com.nforce.onehr.entity.RevertTransaction;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.exception.RevertBlockedException;
import com.nforce.onehr.exception.RevertRefusedException;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.RevertTransactionRepository;
import com.nforce.onehr.repository.RevertableOperationRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The shared revert workflow, with an in-memory module handler. */
class RevertServiceTest {

    private static final String AUTH = "leave:REVERT:ALL";

    private final RevertableOperationRepository operations = mock(RevertableOperationRepository.class);
    private final RevertTransactionRepository transactions = mock(RevertTransactionRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final EffectivePermissionService permissions = mock(EffectivePermissionService.class);
    private final AuditService audit = mock(AuditService.class);
    private final NotificationService notifications = mock(NotificationService.class);

    private final User hr = user("hr@x.test");
    private final User employee = user("emp@x.test");
    private final User manager = user("mgr@x.test");

    private final List<RevertableOperation> journal = new ArrayList<>();
    private final List<RevertTransaction> txs = new ArrayList<>();
    private FakeHandler handler;
    private RevertService service;

    /** A record with two fields, changed by "TEST_OP" from PENDING/0 to APPROVED/2. */
    static final class FakeHandler implements RevertHandler {
        final Map<String, Object> record = new LinkedHashMap<>(Map.of("status", "APPROVED", "days", 2));
        final Set<UUID> recipients = new LinkedHashSet<>();
        final List<String> domainBlockers = new ArrayList<>();
        int locks;

        @Override public String module() { return "leave"; }
        @Override public Set<String> operationTypes() { return Set.of("TEST_OP"); }
        @Override public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
            if (lock) locks++;
            return new LinkedHashMap<>(record);
        }
        @Override public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
            Map<String, Object> target = RevertStates.read(kind == RevertKind.REVERT ? op.getBeforeState() : op.getAfterState());
            return new RevertAssessment(List.copyOf(domainBlockers), List.of("a note"), target);
        }
        @Override public void revert(RevertableOperation op, RevertContext ctx) { record.putAll(RevertStates.read(op.getBeforeState())); }
        @Override public void redo(RevertableOperation op, RevertContext ctx) { record.putAll(RevertStates.read(op.getAfterState())); }
        @Override public Set<UUID> recipients(RevertableOperation op, RevertKind kind) { return recipients; }
        @Override public String label(String field) { return "days".equals(field) ? "Days" : RevertStates.humanize(field); }
    }

    @BeforeEach
    void setUp() {
        handler = new FakeHandler();
        handler.recipients.addAll(List.of(employee.getId(), manager.getId(), hr.getId()));
        service = new RevertService(List.of(handler), operations, transactions, users, employees, permissions, audit, notifications);

        when(users.findByEmail(anyString())).thenAnswer(i -> Optional.ofNullable(
                Map.of(hr.getEmail(), hr, employee.getEmail(), employee, manager.getEmail(), manager).get(i.<String>getArgument(0))));
        when(users.findAllById(any())).thenReturn(List.of());
        when(employees.findAllById(any())).thenReturn(List.of());
        when(permissions.hasAuthority(hr, AUTH)).thenReturn(true);
        when(permissions.hasAuthority(employee, AUTH)).thenReturn(true);

        when(operations.findById(any())).thenAnswer(i -> journal.stream().filter(o -> o.getId().equals(i.getArgument(0))).findFirst());
        when(operations.findLockedById(any())).thenAnswer(i -> journal.stream().filter(o -> o.getId().equals(i.getArgument(0))).findFirst());
        when(operations.findByModuleAndTargetTypeAndTargetIdOrderByPerformedAtDesc(any(), any(), any()))
                .thenAnswer(i -> journal.stream().filter(o -> o.getTargetId().equals(i.getArgument(2))).toList());
        when(operations.save(any())).thenAnswer(i -> {
            RevertableOperation o = i.getArgument(0);
            o.setVersion(o.getVersion() == null ? 1 : o.getVersion() + 1);
            return o;
        });
        when(transactions.save(any())).thenAnswer(i -> {
            RevertTransaction t = i.getArgument(0);
            t.setId(UUID.randomUUID());
            txs.add(t);
            return t;
        });
        when(transactions.findByOperationIdOrderByCreatedAtAsc(any()))
                .thenAnswer(i -> txs.stream().filter(t -> t.getOperationId().equals(i.getArgument(0))).toList());
        when(transactions.existsByOperationIdAndKind(any(), any()))
                .thenAnswer(i -> txs.stream().anyMatch(t -> t.getOperationId().equals(i.getArgument(0)) && t.getKind().equals(i.getArgument(1))));
    }

    private RevertableOperation op(boolean redoable) {
        RevertableOperation op = RevertableOperation.builder()
                .id(UUID.randomUUID()).module("leave").operationType("TEST_OP").targetType("LEAVE_REQUEST").targetId("42")
                .subjectUserId(employee.getId()).actorId(manager.getId()).performedAt(Instant.now().minusSeconds(60))
                .summary("Leave approved")
                .beforeState(RevertStates.write(Map.of("status", "PENDING", "days", 0)))
                .afterState(RevertStates.write(Map.of("status", "APPROVED", "days", 2)))
                .redoable(redoable).status(RevertableOperation.ACTIVE).version(0L).build();
        journal.add(op);
        return op;
    }

    private String hash(RevertableOperation op, RevertKind kind) {
        return service.preview("leave", op.getId(), kind, hr.getEmail()).stateHash();
    }

    private static User user(String email) {
        User u = new User();
        u.setId(UUID.randomUUID());
        u.setEmail(email);
        return u;
    }

    // ── Approval Center "Recall a decision" ──────────────────────────────────────────────────────

    private static RevertHandler handlerFor(String module, String type) {
        RevertHandler h = mock(RevertHandler.class);
        when(h.module()).thenReturn(module);
        when(h.operationTypes()).thenReturn(Set.of(type));
        return h;
    }

    private static RevertableOperation decision(String module, String type, UUID subject, int minutesAgo) {
        return RevertableOperation.builder().id(UUID.randomUUID()).module(module).operationType(type).targetType("X")
                .targetId(UUID.randomUUID().toString()).subjectUserId(subject).performedAt(Instant.now().minusSeconds(60L * minutesAgo))
                .status(RevertableOperation.ACTIVE).version(0L).build();
    }

    @Test
    void decided_listsEveryApprovalCenterDecision_eachToHoldersOfItsOwnModulesRevert() {
        RevertService svc = new RevertService(List.of(handlerFor("approvals", "ASSET_REQUEST_DECISION"),
                handlerFor("expenses", ExpenseRevertHandler.EXPENSE_DECISION),
                handlerFor("attendance", RegularizationRevertHandler.REGULARIZATION_APPROVED)),
                operations, transactions, users, employees, permissions, audit, notifications);
        RevertableOperation asset = decision("approvals", "ASSET_REQUEST_DECISION", employee.getId(), 30);
        RevertableOperation expense = decision("expenses", ExpenseRevertHandler.EXPENSE_DECISION, employee.getId(), 5);
        RevertableOperation own = decision("expenses", ExpenseRevertHandler.EXPENSE_DECISION, hr.getId(), 1);
        when(operations.findByModuleAndOperationTypeInAndStatusAndPerformedAtAfterOrderByPerformedAtDesc(eq("approvals"), any(), any(), any()))
                .thenReturn(List.of(asset));
        when(operations.findByModuleAndOperationTypeInAndStatusAndPerformedAtAfterOrderByPerformedAtDesc(eq("expenses"), any(), any(), any()))
                .thenReturn(List.of(own, expense));
        when(permissions.hasAuthority(hr, "approvals:REVERT:ALL")).thenReturn(true);
        when(permissions.hasAuthority(hr, "expenses:REVERT:ALL")).thenReturn(true);

        var out = svc.decided(30, hr.getEmail());

        // Newest first across modules; the caller's own claim is left out; no attendance:REVERT, so no regularizations.
        assertThat(out).extracting(o -> o.operationType()).containsExactly(ExpenseRevertHandler.EXPENSE_DECISION, "ASSET_REQUEST_DECISION");
        assertThat(out).extracting(o -> o.module()).containsExactly("expenses", "approvals");
        verify(operations, never()).findByModuleAndOperationTypeInAndStatusAndPerformedAtAfterOrderByPerformedAtDesc(eq("attendance"), any(), any(), any());
        verify(operations).findByModuleAndOperationTypeInAndStatusAndPerformedAtAfterOrderByPerformedAtDesc(
                eq("expenses"), eq(Set.of(ExpenseRevertHandler.EXPENSE_DECISION)), eq(RevertableOperation.ACTIVE), any());

        assertThatThrownBy(() -> svc.decided(30, manager.getEmail())).isInstanceOf(RevertRefusedException.class);
    }

    // ── Happy path ───────────────────────────────────────────────────────────────────────────────

    @Test
    void preview_showsAPersonsIdAsTheirName() {
        RevertableOperation op = op(false);
        op.setBeforeState(RevertStates.write(Map.of("status", "PENDING", "days", 2, "decidedBy", manager.getId())));
        op.setAfterState(RevertStates.write(Map.of("status", "APPROVED", "days", 2, "decidedBy", hr.getId())));
        handler.record.put("decidedBy", hr.getId().toString());
        when(employees.findAllById(any())).thenReturn(List.of(
                com.nforce.onehr.entity.Employee.builder().userId(manager.getId()).fullName("Maya Manager").build()));
        PreviewView p = service.preview("leave", op.getId(), RevertKind.REVERT, hr.getEmail());
        assertThat(p.changes()).anyMatch(c -> c.field().equals("decidedBy") && "Maya Manager".equals(c.restored())
                && hr.getId().toString().equals(c.current()));
    }

    @Test
    void recent_listsTheModulesOperations_andNeedsTheRevertPermission() {
        RevertableOperation op = op(true);
        when(operations.findTop200ByModuleAndPerformedAtAfterOrderByPerformedAtDesc(eq("leave"), any())).thenReturn(List.of(op));
        assertThat(service.recent("leave", 30, hr.getEmail())).extracting(o -> o.id()).containsExactly(op.getId());
        assertThatThrownBy(() -> service.recent("leave", 30, manager.getEmail()))
                .isInstanceOf(RevertRefusedException.class);
        assertThatThrownBy(() -> service.recent("payroll", 30, hr.getEmail())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void preview_showsWhatWillBeRestored_andWhoIsTold() {
        RevertableOperation op = op(false);
        PreviewView p = service.preview("leave", op.getId(), RevertKind.REVERT, hr.getEmail());

        assertThat(p.eligible()).isTrue();
        assertThat(p.blockers()).isEmpty();
        assertThat(p.changes()).extracting(c -> c.label() + ": " + c.current() + " -> " + c.restored())
                .containsExactlyInAnyOrder("Status: APPROVED -> PENDING", "Days: 2 -> 0");
        assertThat(p.notes()).containsExactly("a note");
        assertThat(p.notifies()).hasSize(2);   // employee + manager; never the person reverting
        assertThat(p.stateHash()).isNotBlank();
        assertThat(p.redoAvailableAfter()).isFalse();
    }

    @Test
    void revert_restoresTheRecord_recordsTheTransaction_thenAuditsAndNotifies() {
        RevertableOperation op = op(true);
        ResultView r = service.revert("leave", op.getId(), "Approved by mistake, wrong dates", hash(op, RevertKind.REVERT), hr.getEmail());

        assertThat(handler.record).containsEntry("status", "PENDING").containsEntry("days", 0);
        assertThat(handler.locks).isEqualTo(1);
        assertThat(op.getStatus()).isEqualTo(RevertableOperation.REVERTED);
        assertThat(r.operationStatus()).isEqualTo("REVERTED");
        assertThat(r.redoAvailable()).isTrue();
        assertThat(txs).singleElement().satisfies(t -> {
            assertThat(t.getKind()).isEqualTo("REVERT");
            assertThat(t.getActorId()).isEqualTo(hr.getId());
            assertThat(t.getReason()).isEqualTo("Approved by mistake, wrong dates");
            assertThat(RevertStates.read(t.getStateBeforeAction())).containsEntry("status", "APPROVED");
            assertThat(RevertStates.read(t.getStateAfterAction())).containsEntry("status", "PENDING");
        });
        verify(audit).log(eq(hr.getId()), eq("RECORD_REVERTED"), eq(employee.getId()), anyString(),
                argThat((String s) -> s.contains("\"transactionId\"") && s.contains("Approved by mistake")));
        verify(notifications).send(eq(employee.getId()), eq("REVERT"), anyString(), contains("Approved by mistake"), any());
        verify(notifications).send(eq(manager.getId()), eq("REVERT"), anyString(), anyString(), any());
        verify(notifications, never()).send(eq(hr.getId()), any(), any(), any(), any());
    }

    @Test
    void redo_isAllowedOnce_whenTheOperationIsRedoable() {
        RevertableOperation op = op(true);
        service.revert("leave", op.getId(), "Approved by mistake, wrong dates", hash(op, RevertKind.REVERT), hr.getEmail());
        ResultView r = service.redo("leave", op.getId(), "The original approval was right after all", hash(op, RevertKind.REDO), hr.getEmail());

        assertThat(r.operationStatus()).isEqualTo("REDONE");
        assertThat(r.redoAvailable()).isFalse();
        assertThat(handler.record).containsEntry("status", "APPROVED");
        verify(audit).log(eq(hr.getId()), eq("RECORD_REDONE"), any(), any(), any());

        String again = hash(op, RevertKind.REDO);
        assertThatThrownBy(() -> service.redo("leave", op.getId(), "Trying to redo a second time", again, hr.getEmail()))
                .isInstanceOf(RevertBlockedException.class)
                .satisfies(e -> assertThat(((RevertBlockedException) e).getBlockers()).anyMatch(b -> b.contains("one-time")));
        assertThatThrownBy(() -> service.revert("leave", op.getId(), "Reverting after a redo now", hash(op, RevertKind.REVERT), hr.getEmail()))
                .isInstanceOf(RevertBlockedException.class);
    }

    @Test
    void redo_isRefused_forANonRedoableOperation() {
        RevertableOperation op = op(false);
        service.revert("leave", op.getId(), "Approved by mistake, wrong dates", hash(op, RevertKind.REVERT), hr.getEmail());
        assertThatThrownBy(() -> service.redo("leave", op.getId(), "Please put it back again", hash(op, RevertKind.REDO), hr.getEmail()))
                .isInstanceOf(RevertBlockedException.class)
                .satisfies(e -> assertThat(((RevertBlockedException) e).getBlockers()).contains("This operation can't be redone."));
    }

    // ── Refusals ─────────────────────────────────────────────────────────────────────────────────

    @Test
    void withoutTheRevertPermission_itIsRefused_auditedAsRejected_andNothingChanges() {
        RevertableOperation op = op(false);
        String h = hash(op, RevertKind.REVERT);
        when(permissions.hasAuthority(hr, AUTH)).thenReturn(false);   // e.g. a fenced Super Admin, or EDIT-only HR

        assertThatThrownBy(() -> service.revert("leave", op.getId(), "Approved by mistake, wrong dates", h, hr.getEmail()))
                .isInstanceOf(RevertRefusedException.class).hasMessageContaining(AUTH);
        assertThat(handler.record).containsEntry("status", "APPROVED");
        assertThat(op.getStatus()).isEqualTo(RevertableOperation.ACTIVE);
        assertThat(txs).isEmpty();
        verify(audit).log(eq(hr.getId()), eq("RECORD_REVERT_REJECTED"), eq(employee.getId()), isNull(), contains(AUTH));
        verifyNoInteractions(notifications);
    }

    @Test
    void preview_itselfNeedsThePermission() {
        RevertableOperation op = op(false);
        when(permissions.hasAuthority(hr, AUTH)).thenReturn(false);
        assertThatThrownBy(() -> service.preview("leave", op.getId(), RevertKind.REVERT, hr.getEmail()))
                .isInstanceOf(RevertRefusedException.class);
    }

    @Test
    void aReasonIsRequired_10To500Characters() {
        RevertableOperation op = op(false);
        String h = hash(op, RevertKind.REVERT);
        assertThatThrownBy(() -> service.revert("leave", op.getId(), "   oops   ", h, hr.getEmail()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at least 10");
        assertThatThrownBy(() -> service.revert("leave", op.getId(), null, h, hr.getEmail()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.revert("leave", op.getId(), "x".repeat(501), h, hr.getEmail()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("500");
        assertThat(op.getStatus()).isEqualTo(RevertableOperation.ACTIVE);
    }

    @Test
    void yourOwnRecord_cantBeReverted_andThePreviewSaysSo() {
        RevertableOperation op = op(false);
        PreviewView p = service.preview("leave", op.getId(), RevertKind.REVERT, employee.getEmail());
        assertThat(p.eligible()).isFalse();
        assertThat(p.blockers().get(0)).contains("your own record");

        assertThatThrownBy(() -> service.revert("leave", op.getId(), "Reverting my own approval", p.stateHash(), employee.getEmail()))
                .isInstanceOf(RevertRefusedException.class).hasMessageContaining("your own record");
        assertThat(handler.record).containsEntry("status", "APPROVED");
        verify(audit).log(eq(employee.getId()), eq("RECORD_REVERT_REJECTED"), any(), any(), any());
    }

    @Test
    void anAlreadyRevertedOperation_isRefusedWith409() {
        RevertableOperation op = op(false);
        service.revert("leave", op.getId(), "Approved by mistake, wrong dates", hash(op, RevertKind.REVERT), hr.getEmail());
        String h = hash(op, RevertKind.REVERT);
        assertThatThrownBy(() -> service.revert("leave", op.getId(), "Second attempt at the same", h, hr.getEmail()))
                .isInstanceOf(RevertBlockedException.class)
                .satisfies(e -> assertThat(((RevertBlockedException) e).getBlockers()).contains("This operation has already been reverted."));
        assertThat(txs).hasSize(1);
    }

    @Test
    void aLaterChangeToARecordedField_isNeverOverwritten() {
        RevertableOperation op = op(false);
        handler.record.put("days", 1);   // someone partially cancelled since

        PreviewView p = service.preview("leave", op.getId(), RevertKind.REVERT, hr.getEmail());
        assertThat(p.eligible()).isFalse();
        assertThat(p.blockers()).anyMatch(b -> b.startsWith("Changed since the original operation: Days"));
        assertThatThrownBy(() -> service.revert("leave", op.getId(), "Approved by mistake, wrong dates", p.stateHash(), hr.getEmail()))
                .isInstanceOf(RevertBlockedException.class);
        assertThat(handler.record).containsEntry("days", 1).containsEntry("status", "APPROVED");
    }

    @Test
    void numbersCompareByValue_soAnUnchangedRecordIsNotAConflict() {
        RevertableOperation op = op(false);
        handler.record.put("days", new java.math.BigDecimal("2.00"));
        assertThat(service.preview("leave", op.getId(), RevertKind.REVERT, hr.getEmail()).eligible()).isTrue();
    }

    @Test
    void aStalePreview_isRefused() {
        RevertableOperation op = op(false);
        String h = hash(op, RevertKind.REVERT);
        op.setVersion(7L);   // the operation row changed after the preview was opened
        assertThatThrownBy(() -> service.revert("leave", op.getId(), "Approved by mistake, wrong dates", h, hr.getEmail()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("changed since you opened the preview");
        assertThatThrownBy(() -> service.revert("leave", op.getId(), "Approved by mistake, wrong dates", " ", hr.getEmail()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("preview");
        assertThat(handler.record).containsEntry("status", "APPROVED");
    }

    @Test
    void aModuleBlocker_stopsTheRevert() {
        RevertableOperation op = op(false);
        handler.domainBlockers.add("A payroll run covering these dates is submitted.");
        PreviewView p = service.preview("leave", op.getId(), RevertKind.REVERT, hr.getEmail());
        assertThat(p.blockers()).contains("A payroll run covering these dates is submitted.");
        assertThatThrownBy(() -> service.revert("leave", op.getId(), "Approved by mistake, wrong dates", p.stateHash(), hr.getEmail()))
                .isInstanceOf(RevertBlockedException.class);
    }

    @Test
    void aLaterOperationOnTheSameRecord_mustBeRevertedFirst() {
        RevertableOperation first = op(false);
        RevertableOperation later = op(false);
        later.setPerformedAt(Instant.now());
        PreviewView p = service.preview("leave", first.getId(), RevertKind.REVERT, hr.getEmail());
        assertThat(p.blockers()).anyMatch(b -> b.startsWith("A later operation on this record"));
        assertThat(service.preview("leave", later.getId(), RevertKind.REVERT, hr.getEmail()).eligible()).isTrue();
    }

    @Test
    void theModuleInThePath_mustMatchTheOperation() {
        RevertableOperation op = op(false);
        when(permissions.hasAuthority(hr, "expenses:REVERT:ALL")).thenReturn(true);
        assertThatThrownBy(() -> service.preview("expenses", op.getId(), RevertKind.REVERT, hr.getEmail()))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.preview("payroll", op.getId(), RevertKind.REVERT, hr.getEmail()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void operationsList_marksWhatCanBeRevertedOrRedone() {
        RevertableOperation op = op(true);
        assertThat(service.operations("leave", "LEAVE_REQUEST", "42", hr.getEmail()))
                .singleElement().satisfies(v -> {
                    assertThat(v.revertable()).isTrue();
                    assertThat(v.redoable()).isFalse();
                });
        service.revert("leave", op.getId(), "Approved by mistake, wrong dates", hash(op, RevertKind.REVERT), hr.getEmail());
        when(transactions.findByOperationIdInOrderByCreatedAtAsc(any())).thenReturn(txs);
        assertThat(service.operations("leave", "LEAVE_REQUEST", "42", hr.getEmail()))
                .singleElement().satisfies(v -> {
                    assertThat(v.revertable()).isFalse();
                    assertThat(v.redoable()).isTrue();
                    assertThat(v.unavailableReason()).contains("redone once");
                });
    }

    @Test
    void handlersMustBelongToARevertModule_andNotOverlap() {
        RevertHandler stray = mock(RevertHandler.class);
        when(stray.module()).thenReturn("payroll");
        when(stray.operationTypes()).thenReturn(Set.of("X"));
        assertThatThrownBy(() -> new RevertService(List.of(stray), operations, transactions, users, employees, permissions, audit, notifications))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RevertService(List.of(handler, new FakeHandler()), operations, transactions, users, employees, permissions, audit, notifications))
                .isInstanceOf(IllegalStateException.class);
    }
}
