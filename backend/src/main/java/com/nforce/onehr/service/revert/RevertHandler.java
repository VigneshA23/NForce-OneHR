package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.entity.User;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Module-specific half of HR Revert/Undo. {@link RevertService} owns the shared workflow (permission, reason,
 * self-revert block, locking, conflict detection, the transaction record, audit and notifications); a handler
 * only knows how to read, judge and restore its own records — reusing the module's existing services for the
 * business effects (balances, penalties, payroll flags), never writing payroll rows directly.
 */
public interface RevertHandler {

    /** The permission module this handler serves; reverting needs {@code <module>:REVERT:ALL}. */
    String module();

    /** The journal operation types this handler can revert. */
    Set<String> operationTypes();

    /**
     * The record's current values for exactly the fields the operation recorded (the keys of its after-state).
     * With {@code lock}, the target row is locked for the rest of the transaction.
     */
    Map<String, Object> currentState(RevertableOperation op, boolean lock);

    /**
     * What a revert or redo would do now. {@link RevertService} has already compared {@code current} with the
     * expected state (refusing on any difference); the handler adds domain blockers (payroll locks, a newer
     * version, an ineligible manager, ...), notes and the target state.
     */
    RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current);

    /** Restores the prior state. Called only when {@link #assess} found no blocker, inside the revert transaction. */
    void revert(RevertableOperation op, RevertContext ctx);

    /** Re-applies the operation once after a revert. Only called for operations recorded as redoable. */
    default void redo(RevertableOperation op, RevertContext ctx) {
        throw new IllegalStateException("This operation can't be redone.");
    }

    /** Extra authorization beyond {@code <module>:REVERT:ALL} (e.g. the right to manage that employee account). */
    default void authorize(RevertableOperation op, User actor) {}

    /** Who to tell (the actor is never notified of their own revert). */
    Set<UUID> recipients(RevertableOperation op, RevertKind kind);

    /** Where the notification links to. */
    default String link(RevertableOperation op) { return null; }

    /**
     * How a recorded value reads in the "what will change" list (e.g. a department id as its name). Values left as an
     * id that belongs to a person are shown as that person's name by {@link RevertService}.
     */
    default Object display(String field, Object value) { return value; }

    /** A label for a recorded field in the "what will change" list. */
    default String label(String field) { return RevertStates.humanize(field); }
}
