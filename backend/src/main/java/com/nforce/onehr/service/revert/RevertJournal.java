package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.repository.RevertableOperationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Records a revertible operation, with its exact prior and resulting state, inside the operation's own
 * transaction ({@link Propagation#MANDATORY}): if the operation rolls back so does its journal row, and an
 * operation that committed is always journaled. Only operations recorded here can be reverted.
 */
@Service
@RequiredArgsConstructor
public class RevertJournal {

    private final RevertableOperationRepository repository;

    @Transactional(propagation = Propagation.MANDATORY)
    public RevertableOperation record(Entry e) {
        return repository.save(RevertableOperation.builder()
                .module(e.module)
                .operationType(e.operationType)
                .targetType(e.targetType)
                .targetId(e.targetId)
                .subjectUserId(e.subjectUserId)
                .actorId(e.actorId)
                .performedAt(Instant.now())
                .summary(e.summary == null ? null : e.summary.length() > 300 ? e.summary.substring(0, 300) : e.summary)
                .beforeState(RevertStates.write(e.before))
                .afterState(RevertStates.write(e.after))
                .sideEffects(RevertStates.write(e.sideEffects))
                .redoable(e.redoable)
                .status(RevertableOperation.ACTIVE)
                .build());
    }

    public static Entry entry(String module, String operationType, String targetType, Object targetId) {
        return new Entry(module, operationType, targetType, String.valueOf(targetId));
    }

    /** What to record; build with {@link #entry} and the fluent setters. */
    public static final class Entry {
        private final String module;
        private final String operationType;
        private final String targetType;
        private final String targetId;
        private UUID subjectUserId;
        private UUID actorId;
        private String summary;
        private Map<String, ?> before;
        private Map<String, ?> after;
        private Map<String, ?> sideEffects;
        private boolean redoable;

        private Entry(String module, String operationType, String targetType, String targetId) {
            this.module = module;
            this.operationType = operationType;
            this.targetType = targetType;
            this.targetId = targetId;
        }

        public Entry subject(UUID v) { this.subjectUserId = v; return this; }
        public Entry actor(UUID v) { this.actorId = v; return this; }
        public Entry summary(String v) { this.summary = v; return this; }
        public Entry before(Map<String, ?> v) { this.before = v; return this; }
        public Entry after(Map<String, ?> v) { this.after = v; return this; }
        public Entry sideEffects(Map<String, ?> v) { this.sideEffects = v; return this; }
        public Entry redoable(boolean v) { this.redoable = v; return this; }

        public String module() { return module; }
        public String operationType() { return operationType; }
        public String targetType() { return targetType; }
        public String targetId() { return targetId; }
        public UUID subjectUserId() { return subjectUserId; }
        public Map<String, ?> before() { return before; }
        public Map<String, ?> after() { return after; }
        public Map<String, ?> sideEffects() { return sideEffects; }
        public boolean redoable() { return redoable; }
    }
}
