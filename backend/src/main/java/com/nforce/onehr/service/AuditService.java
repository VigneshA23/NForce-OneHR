package com.nforce.onehr.service;

import com.nforce.onehr.entity.AuditLog;
import com.nforce.onehr.repository.AuditLogRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuditService {

    private final AuditLogRepository auditLogRepository;
    private final JdbcTemplate jdbcTemplate;

    /** One row of {@link #logAll}: whose record it is about, and what to put in after_state. */
    public record Target(UUID targetId, String afterState) {}

    private static final int BATCH = 500;

    // Must carry its own REQUIRES_NEW, not just delegate to the 5-arg overload: a plain internal
    // call to another method on this same bean is a self-invocation that bypasses Spring's AOP
    // proxy, so the 5-arg overload's @Transactional would silently never apply and this write
    // would run inside the caller's own transaction instead of an isolated one.
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = Exception.class)
    public void log(UUID actorId, String action, UUID targetId) {
        log(actorId, action, targetId, null, null);
    }

    // REQUIRES_NEW + noRollbackFor: audit must never roll back the caller's transaction.
    // noRollbackFor prevents Spring from marking the inner TX rollback-only on any exception.
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = Exception.class)
    public void log(UUID actorId, String action, UUID targetId, String beforeState, String afterState) {
        try {
            AuditLog entry = AuditLog.builder()
                    .actorId(actorId)
                    .action(action)
                    .targetId(targetId)
                    .beforeState(beforeState)
                    .afterState(afterState)
                    .build();
            auditLogRepository.save(entry);
        } catch (Exception e) {
            log.error("Failed to write audit log: action={} actor={}", action, actorId, e);
        }
    }

    /**
     * Writes one entry per target, same as calling {@link #log(UUID, String, UUID, String, String)} for
     * each, but as JDBC batches: a bulk read over every employee (~780 on staging) would otherwise make
     * one round trip to Neon per row and run past the 30s transaction timeout. Like log(), it never
     * throws: an audit failure must not fail the caller. occurred_at is the database's own clock, not a
     * bound java.sql.Timestamp, which would go through the JVM zone (see AuditLog#occurredAt).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = Exception.class)
    public void logAll(UUID actorId, String action, List<Target> targets) {
        if (targets == null || targets.isEmpty()) return;
        try {
            for (int i = 0; i < targets.size(); i += BATCH) {
                List<Target> chunk = targets.subList(i, Math.min(i + BATCH, targets.size()));
                jdbcTemplate.batchUpdate(
                        "INSERT INTO audit_log (actor_id, action, target_id, before_state, after_state, occurred_at) "
                                + "VALUES (?, ?, ?, NULL, CAST(? AS jsonb), CURRENT_TIMESTAMP)",
                        chunk, chunk.size(), (ps, t) -> {
                            ps.setObject(1, actorId);
                            ps.setString(2, action);
                            ps.setObject(3, t.targetId());
                            ps.setString(4, t.afterState());
                        });
            }
        } catch (Exception e) {
            log.error("Failed to write audit log batch: action={} actor={} rows={}", action, actorId, targets.size(), e);
        }
    }

    /**
     * Runs {@code audit} only once the surrounding transaction has committed (immediately when there
     * is none). The log() methods above deliberately commit on their own so an audit failure never
     * rolls the caller back, but the flip side is that an audit written inside a transaction that
     * later rolls back would record an action that never happened. Compound, all-or-nothing
     * operations (bench end + allocation + opportunity close) use this so the trail only ever
     * contains what actually took effect.
     */
    public static void afterCommit(Runnable audit) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    audit.run();
                }
            });
        } else {
            audit.run();
        }
    }
}
