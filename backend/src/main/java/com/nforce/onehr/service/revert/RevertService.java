package com.nforce.onehr.service.revert;

import com.nforce.onehr.dto.revert.RevertDtos.*;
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
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The shared HR Revert/Undo workflow. Every revert and redo, whatever the module, goes through here:
 * <ol>
 *   <li>a reason of 10–500 characters;</li>
 *   <li>{@code <module>:REVERT:ALL} in the actor's (fenced) permissions — EDIT, DELETE or Super Admin alone
 *       never suffice — plus any handler-specific authorization;</li>
 *   <li>no reverting an operation on your own record;</li>
 *   <li>the operation row is locked and must be ACTIVE (revert) or REVERTED with a redo still available;</li>
 *   <li>the record's current state must still equal the state the operation left (or the revert left, for
 *       a redo) and match the preview the person confirmed ({@code stateHash}); otherwise it is refused
 *       rather than overwriting someone's later change;</li>
 *   <li>the module handler restores the record using the module's own services;</li>
 *   <li>an immutable revert transaction is written and the people concerned are notified in the same transaction;
 *       the audit row is written once it has committed.</li>
 * </ol>
 * Refused attempts are audited as {@code RECORD_REVERT_REJECTED} (in their own transaction, so the record
 * survives the rollback). Notifications are written in the revert's own transaction (so a failed revert sends none);
 * the success audit is written once it has committed.
 */
@Slf4j
@Service
public class RevertService {

    /** Permission modules that support REVERT (V347). */
    public static final Set<String> MODULES = Set.of(
            "leave", "attendance", "penalization", "expenses", "employees", "documents", "policies", "approvals");
    public static final int MIN_REASON = 10;
    public static final int MAX_REASON = 500;

    public static final String AUDIT_REVERTED = "RECORD_REVERTED";
    public static final String AUDIT_REDONE = "RECORD_REDONE";
    public static final String AUDIT_REJECTED = "RECORD_REVERT_REJECTED";
    public static final String NOTIFICATION_TYPE = "REVERT";

    private final Map<String, RevertHandler> handlers;
    private final RevertableOperationRepository operations;
    private final RevertTransactionRepository transactions;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final EffectivePermissionService permissions;
    private final AuditService auditService;
    private final NotificationService notificationService;

    public RevertService(List<RevertHandler> handlers, RevertableOperationRepository operations,
                         RevertTransactionRepository transactions, UserRepository userRepository,
                         EmployeeRepository employeeRepository, EffectivePermissionService permissions,
                         AuditService auditService, NotificationService notificationService) {
        Map<String, RevertHandler> byKey = new HashMap<>();
        for (RevertHandler h : handlers) {
            if (!MODULES.contains(h.module())) throw new IllegalStateException("Revert handler for unknown module " + h.module());
            for (String type : h.operationTypes()) {
                RevertHandler clash = byKey.put(key(h.module(), type), h);
                if (clash != null) throw new IllegalStateException("Two revert handlers for " + h.module() + "/" + type);
            }
        }
        this.handlers = byKey;
        this.operations = operations;
        this.transactions = transactions;
        this.userRepository = userRepository;
        this.employeeRepository = employeeRepository;
        this.permissions = permissions;
        this.auditService = auditService;
        this.notificationService = notificationService;
    }

    // ── Reads ────────────────────────────────────────────────────────────────────────────────────

    /** The journaled operations on one record, newest first, with whether each can be reverted or redone now. */
    @Transactional(readOnly = true)
    public List<OperationView> operations(String module, String targetType, String targetId, String actorEmail) {
        requireModule(module);
        requirePermission(actor(actorEmail), module);
        return views(operations.findByModuleAndTargetTypeAndTargetIdOrderByPerformedAtDesc(module, targetType, targetId));
    }

    /** The same for several records at once (a list page marking which rows have a revertible operation). */
    @Transactional(readOnly = true)
    public List<OperationView> operations(String module, String targetType, Collection<String> targetIds, String actorEmail) {
        requireModule(module);
        requirePermission(actor(actorEmail), module);
        if (targetIds == null || targetIds.isEmpty()) return List.of();
        return views(operations.findByModuleAndTargetTypeAndTargetIdInOrderByPerformedAtDesc(module, targetType, targetIds));
    }

    /**
     * A module's journaled operations of the last {@code days} days (1–365, at most 200), newest first, with what can be
     * done with each now — also records no longer in the module's own lists (a deleted employee, an archived policy).
     */
    @Transactional(readOnly = true)
    public List<OperationView> recent(String module, int days, String actorEmail) {
        requireModule(module);
        requirePermission(actor(actorEmail), module);
        Instant since = Instant.now().minus(Math.min(Math.max(days, 1), 365), ChronoUnit.DAYS);
        return views(operations.findTop200ByModuleAndPerformedAtAfterOrderByPerformedAtDesc(module, since));
    }

    /**
     * Approval Center decisions journaled under their own module (with that module's revert rules) rather than under
     * approvals: an approved regularization (attendance) and every expense-claim decision (expenses).
     */
    public static final Map<String, Set<String>> APPROVAL_CENTER_DECISIONS = Map.of(
            "attendance", Set.of(RegularizationRevertHandler.REGULARIZATION_APPROVED),
            "expenses", Set.of(ExpenseRevertHandler.EXPENSE_DECISION));

    /** The modules whose REVERT permission opens the Approval Center's "Recall a decision" list. */
    public static final Set<String> DECIDED_MODULES = Set.of("approvals", "attendance", "expenses");

    /**
     * The Approval Center's "Recall a decision" list: every Approval Center decision journaled in the last {@code days}
     * days (1–365) that can still be reverted, newest first — each type listed only to holders of its module's REVERT
     * (approvals:REVERT:ALL for those recalled to Pending; attendance / expenses REVERT for the decisions above). Needs
     * at least one of them; the caller's own requests are left out.
     */
    @Transactional(readOnly = true)
    public List<OperationView> decided(int days, String actorEmail) {
        User actor = actor(actorEmail);
        Map<String, Set<String>> wanted = new LinkedHashMap<>();
        if (permissions.hasAuthority(actor, authority("approvals"))) {
            Set<String> types = handlers.keySet().stream().filter(k -> k.startsWith("approvals/"))
                    .map(k -> k.substring("approvals/".length())).collect(Collectors.toSet());
            if (!types.isEmpty()) wanted.put("approvals", types);
        }
        APPROVAL_CENTER_DECISIONS.forEach((module, types) -> {
            if (permissions.hasAuthority(actor, authority(module))) wanted.put(module, types);
        });
        if (wanted.isEmpty() && DECIDED_MODULES.stream().noneMatch(m -> permissions.hasAuthority(actor, authority(m))))
            throw new RevertRefusedException("You don't have permission to revert Approval Center decisions (approvals:REVERT:ALL).");
        Instant since = Instant.now().minus(Math.min(Math.max(days, 1), 365), ChronoUnit.DAYS);
        List<RevertableOperation> found = new ArrayList<>();
        wanted.forEach((module, types) -> found.addAll(operations.findByModuleAndOperationTypeInAndStatusAndPerformedAtAfterOrderByPerformedAtDesc(
                module, types, RevertableOperation.ACTIVE, since)));
        return views(found.stream()
                .filter(o -> !actor.getId().equals(o.getSubjectUserId()))
                .sorted(Comparator.comparing(RevertableOperation::getPerformedAt).reversed())
                .toList());
    }

    /** What a revert (or redo) would do right now: changes, blockers, notes, who is told, and the state hash to confirm with. */
    @Transactional(readOnly = true)
    public PreviewView preview(String module, UUID operationId, RevertKind kind, String actorEmail) {
        requireModule(module);
        User actor = actor(actorEmail);
        requirePermission(actor, module);
        RevertableOperation op = operation(module, operationId);
        RevertHandler handler = handler(op);
        Map<String, Object> current = RevertStates.normalize(handler.currentState(op, false));
        RevertAssessment assessment = assess(op, handler, kind, current);
        List<String> blockers = new ArrayList<>(assessment.blockers());
        if (actor.getId().equals(op.getSubjectUserId())) blockers.add(0, selfMessage());
        try {
            handler.authorize(op, actor);
        } catch (RevertRefusedException | AccessDeniedException e) {
            blockers.add(0, e.getMessage());
        }
        Set<UUID> recipients = recipients(op, handler, kind, actor);
        Map<UUID, String> names = names(recipients);
        return new PreviewView(op.getId(), kind.name(), op.getSummary(), blockers.isEmpty(), List.copyOf(blockers),
                changes(handler, current, assessment.target()), assessment.notes(),
                kind == RevertKind.REVERT && op.isRedoable(),
                recipients.stream().map(id -> names.getOrDefault(id, "Unknown user")).sorted().toList(),
                stateHash(op, current));
    }

    /** The operation, its recorded before/after, and every revert and redo since. */
    @Transactional(readOnly = true)
    public HistoryView history(String module, UUID operationId, String actorEmail) {
        requireModule(module);
        requirePermission(actor(actorEmail), module);
        RevertableOperation op = operation(module, operationId);
        List<RevertTransaction> txs = transactions.findByOperationIdOrderByCreatedAtAsc(op.getId());
        Set<UUID> ids = new HashSet<>();
        txs.forEach(t -> ids.add(t.getActorId()));
        Map<UUID, String> names = names(ids);
        Map<UUID, RevertableOperation> ops = Map.of(op.getId(), op);
        return new HistoryView(views(List.of(op)).get(0), RevertStates.read(op.getBeforeState()), RevertStates.read(op.getAfterState()),
                txs.stream().map(t -> transactionView(t, ops, names)).toList());
    }

    /** Organisation-wide revert history (Audit & Security → Reversals), newest first. */
    @Transactional(readOnly = true)
    public Page<TransactionView> search(String module, UUID actorId, Instant from, Instant to, int page, int size) {
        if (module != null && !module.isBlank()) requireModule(module);
        String m = module == null || module.isBlank() ? "" : module;
        Instant start = from == null ? Instant.EPOCH : from;
        Instant end = to == null ? Instant.now().plus(1, ChronoUnit.DAYS) : to;
        var result = transactions.search(m, actorId == null, actorId == null ? new UUID(0, 0) : actorId, start, end, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)));
        Map<UUID, RevertableOperation> ops = operations.findAllById(result.getContent().stream().map(RevertTransaction::getOperationId).toList())
                .stream().collect(Collectors.toMap(RevertableOperation::getId, Function.identity()));
        Set<UUID> ids = new HashSet<>();
        result.getContent().forEach(t -> ids.add(t.getActorId()));
        ops.values().forEach(o -> { if (o.getSubjectUserId() != null) ids.add(o.getSubjectUserId()); });
        Map<UUID, String> names = names(ids);
        return new Page<>(result.getContent().stream().map(t -> transactionView(t, ops, names)).toList(),
                result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }

    // ── Writes ───────────────────────────────────────────────────────────────────────────────────

    @Transactional
    public ResultView revert(String module, UUID operationId, String reason, String stateHash, String actorEmail) {
        return execute(module, operationId, RevertKind.REVERT, reason, stateHash, actorEmail);
    }

    @Transactional
    public ResultView redo(String module, UUID operationId, String reason, String stateHash, String actorEmail) {
        return execute(module, operationId, RevertKind.REDO, reason, stateHash, actorEmail);
    }

    private ResultView execute(String module, UUID operationId, RevertKind kind, String reason, String stateHash, String actorEmail) {
        requireModule(module);
        User actor = actor(actorEmail);
        String why = validReason(reason);
        if (stateHash == null || stateHash.isBlank())
            throw new IllegalArgumentException("Open the revert preview first: its state check (stateHash) is required.");
        // Lock before reading anything else about the operation, so a concurrent revert waits and then sees the new status.
        RevertableOperation op = operations.findLockedById(operationId)
                .filter(o -> o.getModule().equals(module))
                .orElseThrow(() -> new NoSuchElementException("Operation not found"));
        try {
            RevertHandler handler = handler(op);
            requirePermission(actor, module);
            if (actor.getId().equals(op.getSubjectUserId())) throw new RevertRefusedException(selfMessage());
            handler.authorize(op, actor);

            Map<String, Object> current = RevertStates.normalize(handler.currentState(op, true));
            RevertAssessment assessment = assess(op, handler, kind, current);
            if (!assessment.blockers().isEmpty())
                throw new RevertBlockedException(kind == RevertKind.REVERT ? "This operation can't be reverted." : "This operation can't be redone.",
                        assessment.blockers());
            if (!stateHash.equals(stateHash(op, current)))
                throw new IllegalStateException("The record changed since you opened the preview. Review the updated preview and try again.");

            RevertContext ctx = new RevertContext(actor, why, kind, Instant.now());
            if (kind == RevertKind.REVERT) handler.revert(op, ctx);
            else handler.redo(op, ctx);
            Map<String, Object> after = RevertStates.normalize(handler.currentState(op, false));

            op.setStatus(kind == RevertKind.REVERT ? RevertableOperation.REVERTED : RevertableOperation.REDONE);
            operations.save(op);
            boolean redoAvailable = kind == RevertKind.REVERT && op.isRedoable();
            RevertTransaction tx = transactions.save(RevertTransaction.builder()
                    .operationId(op.getId())
                    .kind(kind.name())
                    .actorId(actor.getId())
                    .reason(why)
                    .stateBeforeAction(RevertStates.write(current))
                    .stateAfterAction(RevertStates.write(after))
                    .redoAvailable(redoAvailable)
                    .createdAt(ctx.at())
                    .build());

            // Notifications are rows in this same transaction: a revert that rolls back sends nothing. (A save inside an
            // afterCommit callback would join the finished transaction and be silently lost, so they are not deferred.)
            notify(recipients(op, handler, kind, actor), op, kind, why, handler.link(op), actor);
            AuditService.afterCommit(() -> {
                auditService.log(actor.getId(), kind == RevertKind.REVERT ? AUDIT_REVERTED : AUDIT_REDONE, op.getSubjectUserId(),
                        RevertStates.write(RevertStates.state("operationId", op.getId(), "module", op.getModule(),
                                "operationType", op.getOperationType(), "originalActorId", op.getActorId(),
                                "originalAt", op.getPerformedAt(), "state", current)),
                        RevertStates.write(RevertStates.state("operationId", op.getId(), "transactionId", tx.getId(),
                                "module", op.getModule(), "operationType", op.getOperationType(), "kind", kind.name(),
                                "state", after, "reason", why, "redoAvailable", redoAvailable)));
            });
            return new ResultView(tx.getId(), op.getId(), op.getStatus(), redoAvailable);
        } catch (RevertRefusedException | AccessDeniedException | IllegalStateException e) {
            rejected(actor, op, kind, why, e.getMessage());
            throw e;
        }
    }

    // ── Assessment ───────────────────────────────────────────────────────────────────────────────

    private RevertAssessment assess(RevertableOperation op, RevertHandler handler, RevertKind kind, Map<String, Object> current) {
        List<String> blockers = new ArrayList<>();
        Map<String, Object> expected;
        if (kind == RevertKind.REVERT) {
            if (!RevertableOperation.ACTIVE.equals(op.getStatus()))
                blockers.add(RevertableOperation.REVERTED.equals(op.getStatus()) ? "This operation has already been reverted."
                        : "This operation was reverted and redone; it can't be reverted again.");
            expected = RevertStates.read(op.getAfterState());
            for (RevertableOperation later : operations.findByModuleAndTargetTypeAndTargetIdOrderByPerformedAtDesc(op.getModule(), op.getTargetType(), op.getTargetId())) {
                if (later.getId().equals(op.getId()) || !later.getPerformedAt().isAfter(op.getPerformedAt())) continue;
                if (!RevertableOperation.REVERTED.equals(later.getStatus())) {
                    blockers.add("A later operation on this record (" + describe(later) + ") must be reverted first.");
                    break;
                }
            }
        } else {
            if (!op.isRedoable()) blockers.add("This operation can't be redone.");
            else if (RevertableOperation.REDONE.equals(op.getStatus()) || transactions.existsByOperationIdAndKind(op.getId(), RevertTransaction.REDO))
                blockers.add("This operation has already been redone once; redo is one-time only.");
            else if (!RevertableOperation.REVERTED.equals(op.getStatus())) blockers.add("Only a reverted operation can be redone.");
            expected = lastRevert(op).map(t -> RevertStates.read(t.getStateAfterAction())).orElse(Map.of());
        }
        if (blockers.isEmpty()) {
            List<String> changed = RevertStates.differingFields(expected, current);
            if (!changed.isEmpty())
                blockers.add((kind == RevertKind.REVERT ? "Changed since the original operation: " : "Changed since it was reverted: ")
                        + changed.stream().map(handler::label).collect(Collectors.joining(", "))
                        + ". " + (kind == RevertKind.REVERT ? "Reverting" : "Redoing") + " would overwrite that later change, so it is refused.");
        }
        RevertAssessment a = handler.assess(op, kind, current);
        return new RevertAssessment(blockers, a.notes(), a.target()).withBlockers(a.blockers());
    }

    private List<Change> changes(RevertHandler handler, Map<String, Object> current, Map<String, Object> target) {
        if (target == null) return List.of();
        Map<String, Object> t = RevertStates.normalize(target);
        List<String[]> raw = new ArrayList<>();
        List<Change> out = new ArrayList<>();
        t.forEach((field, restored) -> {
            Object now = current.get(field);
            if (!RevertStates.same(now, restored))
                out.add(new Change(field, handler.label(field), handler.display(field, now), handler.display(field, restored)));
        });
        // Ids of people (deciders, managers) read as names.
        Set<UUID> ids = new HashSet<>();
        out.forEach(c -> { addUuid(ids, c.current()); addUuid(ids, c.restored()); });
        if (ids.isEmpty()) return out;
        Map<UUID, String> names = names(ids);
        return out.stream().map(c -> new Change(c.field(), c.label(), person(c.current(), names), person(c.restored(), names))).toList();
    }

    private static void addUuid(Set<UUID> ids, Object v) {
        UUID id = asUuid(v);
        if (id != null) ids.add(id);
    }

    private static Object person(Object v, Map<UUID, String> names) {
        UUID id = asUuid(v);
        return id != null && names.containsKey(id) ? names.get(id) : v;
    }

    private static UUID asUuid(Object v) {
        if (!(v instanceof String s) || s.length() != 36) return null;
        try { return UUID.fromString(s); } catch (IllegalArgumentException e) { return null; }
    }

    /** Covers the operation's status and version as well as the record, so any concurrent change invalidates the preview. */
    private static String stateHash(RevertableOperation op, Map<String, Object> current) {
        return RevertStates.hash(op.getId(), op.getStatus(), op.getVersion(), current);
    }

    private Optional<RevertTransaction> lastRevert(RevertableOperation op) {
        List<RevertTransaction> txs = transactions.findByOperationIdOrderByCreatedAtAsc(op.getId());
        for (int i = txs.size() - 1; i >= 0; i--) if (RevertTransaction.REVERT.equals(txs.get(i).getKind())) return Optional.of(txs.get(i));
        return Optional.empty();
    }

    // ── Guards ───────────────────────────────────────────────────────────────────────────────────

    private void requireModule(String module) {
        if (module == null || !MODULES.contains(module)) throw new IllegalArgumentException("Unknown revert module: " + module);
    }

    private void requirePermission(User actor, String module) {
        if (!permissions.hasAuthority(actor, authority(module)))
            throw new RevertRefusedException("You don't have permission to revert " + module + " records (" + authority(module) + ").");
    }

    public static String authority(String module) {
        return module + ":REVERT:ALL";
    }

    static String validReason(String reason) {
        String r = reason == null ? "" : reason.trim();
        if (r.length() < MIN_REASON) throw new IllegalArgumentException("A reason of at least " + MIN_REASON + " characters is required.");
        if (r.length() > MAX_REASON) throw new IllegalArgumentException("The reason can be at most " + MAX_REASON + " characters.");
        return r;
    }

    private static String selfMessage() {
        return "This operation concerns your own record. Someone else with revert permission must revert it.";
    }

    private RevertHandler handler(RevertableOperation op) {
        RevertHandler h = handlers.get(key(op.getModule(), op.getOperationType()));
        if (h == null) throw new RevertBlockedException("This operation can't be reverted.", List.of("Not revertible: no reversal is supported for this kind of operation."));
        return h;
    }

    private RevertableOperation operation(String module, UUID id) {
        return operations.findById(id).filter(o -> o.getModule().equals(module))
                .orElseThrow(() -> new NoSuchElementException("Operation not found"));
    }

    private User actor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new AccessDeniedException("Unknown user"));
    }

    private void rejected(User actor, RevertableOperation op, RevertKind kind, String reason, String refusal) {
        try {
            auditService.log(actor.getId(), AUDIT_REJECTED, op.getSubjectUserId(), null,
                    RevertStates.write(RevertStates.state("operationId", op.getId(), "module", op.getModule(),
                            "operationType", op.getOperationType(), "kind", kind.name(), "reason", reason, "refusal", refusal)));
        } catch (RuntimeException e) {
            log.warn("Could not audit a refused {} of operation {}: {}", kind, op.getId(), e.getMessage());
        }
    }

    // ── Notifications & views ────────────────────────────────────────────────────────────────────

    private Set<UUID> recipients(RevertableOperation op, RevertHandler handler, RevertKind kind, User actor) {
        Set<UUID> out = new LinkedHashSet<>();
        Set<UUID> fromHandler = handler.recipients(op, kind);
        if (fromHandler != null) fromHandler.stream().filter(Objects::nonNull).forEach(out::add);
        out.remove(actor.getId());
        return out;
    }

    private void notify(Set<UUID> recipients, RevertableOperation op, RevertKind kind, String reason, String link, User actor) {
        String who = names(Set.of(actor.getId())).getOrDefault(actor.getId(), "HR");
        String what = op.getSummary() == null ? describe(op) : op.getSummary();
        String title = kind == RevertKind.REVERT ? "A completed HR action was reverted" : "A reverted HR action was re-applied";
        String message = who + (kind == RevertKind.REVERT ? " reverted: " : " re-applied: ") + what + ". Reason: " + reason;
        for (UUID id : recipients) notificationService.send(id, NOTIFICATION_TYPE, title, message, link);
    }

    private List<OperationView> views(List<RevertableOperation> ops) {
        Set<UUID> ids = new HashSet<>();
        ops.forEach(o -> { if (o.getActorId() != null) ids.add(o.getActorId()); if (o.getSubjectUserId() != null) ids.add(o.getSubjectUserId()); });
        Map<UUID, String> names = names(ids);
        Set<UUID> redone = new HashSet<>();
        List<UUID> reverted = ops.stream().filter(o -> RevertableOperation.REVERTED.equals(o.getStatus())).map(RevertableOperation::getId).toList();
        if (!reverted.isEmpty())
            transactions.findByOperationIdInOrderByCreatedAtAsc(reverted).stream()
                    .filter(t -> RevertTransaction.REDO.equals(t.getKind())).forEach(t -> redone.add(t.getOperationId()));
        return ops.stream().map(o -> {
            boolean supported = handlers.containsKey(key(o.getModule(), o.getOperationType()));
            boolean revertable = supported && RevertableOperation.ACTIVE.equals(o.getStatus());
            boolean redoable = supported && o.isRedoable() && RevertableOperation.REVERTED.equals(o.getStatus()) && !redone.contains(o.getId());
            String unavailable = !supported ? "Not revertible: no reversal is supported for this kind of operation."
                    : RevertableOperation.REDONE.equals(o.getStatus()) ? "Reverted and redone; no further reversal."
                    : RevertableOperation.REVERTED.equals(o.getStatus()) ? (redoable ? "Reverted; can be redone once." : "Already reverted.")
                    : null;
            return new OperationView(o.getId(), o.getModule(), o.getOperationType(), o.getTargetType(), o.getTargetId(), o.getSummary(),
                    o.getPerformedAt(), o.getActorId(), names.get(o.getActorId()), o.getSubjectUserId(), names.get(o.getSubjectUserId()),
                    o.getStatus(), revertable, redoable, unavailable);
        }).toList();
    }

    private TransactionView transactionView(RevertTransaction t, Map<UUID, RevertableOperation> ops, Map<UUID, String> names) {
        RevertableOperation o = ops.get(t.getOperationId());
        return new TransactionView(t.getId(), t.getOperationId(), o == null ? null : o.getModule(), o == null ? null : o.getOperationType(),
                o == null ? null : o.getSummary(), t.getKind(), t.getActorId(), names.get(t.getActorId()), t.getReason(), t.getCreatedAt(),
                o == null ? null : o.getSubjectUserId(), o == null ? null : names.get(o.getSubjectUserId()),
                RevertStates.read(t.getStateBeforeAction()), RevertStates.read(t.getStateAfterAction()), t.isRedoAvailable());
    }

    private Map<UUID, String> names(Collection<UUID> ids) {
        Map<UUID, String> out = new HashMap<>();
        List<UUID> wanted = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (wanted.isEmpty()) return out;
        employeeRepository.findAllById(wanted).forEach(e -> {
            if (e.getFullName() != null && !e.getFullName().isBlank()) out.put(e.getUserId(), e.getFullName());
        });
        userRepository.findAllById(wanted).forEach(u -> out.putIfAbsent(u.getId(), u.getEmail()));
        return out;
    }

    private static String describe(RevertableOperation op) {
        return RevertStates.humanize(op.getOperationType().toLowerCase(Locale.ROOT).replace('_', ' '));
    }

    private static String key(String module, String type) {
        return module + "/" + type;
    }
}
