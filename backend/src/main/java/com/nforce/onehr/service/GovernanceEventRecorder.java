package com.nforce.onehr.service;

import com.nforce.onehr.entity.GovernanceEvent;
import com.nforce.onehr.repository.GovernanceEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Writes the Account Owner governance history (governance_events, V346) and mirrors each entry into the
 * general audit log (an ACCESS_CONTROL "GOVERNANCE_*" action) so the existing access-changes view shows it too.
 *
 * <ul>
 *   <li>{@link #applied}: the event row is written in the caller's transaction (it rolls back with a failed
 *       change, so history never claims a change that didn't happen); the audit mirror is written only after
 *       commit.</li>
 *   <li>{@link #rejected}: written in its own transaction, because the refused change itself rolls back and the
 *       attempt must still be on record.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class GovernanceEventRecorder {

    private final GovernanceEventRepository eventRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    /** What one governance event is about. Any field may be null. */
    public record Change(String eventType, UUID actorId, UUID targetUserId, Integer targetRoleId, String fenceCode,
                         String permission, Map<String, Object> before, Map<String, Object> after, String reason) {
        public static Change of(String eventType, UUID actorId) {
            return new Change(eventType, actorId, null, null, null, null, null, null, null);
        }
        public Change target(UUID userId) { return new Change(eventType, actorId, userId, targetRoleId, fenceCode, permission, before, after, reason); }
        public Change role(Integer roleId) { return new Change(eventType, actorId, targetUserId, roleId, fenceCode, permission, before, after, reason); }
        public Change fence(String code) { return new Change(eventType, actorId, targetUserId, targetRoleId, code, permission, before, after, reason); }
        public Change permission(String p) { return new Change(eventType, actorId, targetUserId, targetRoleId, fenceCode, p, before, after, reason); }
        public Change before(Map<String, Object> b) { return new Change(eventType, actorId, targetUserId, targetRoleId, fenceCode, permission, b, after, reason); }
        public Change after(Map<String, Object> a) { return new Change(eventType, actorId, targetUserId, targetRoleId, fenceCode, permission, before, a, reason); }
        public Change reason(String r) { return new Change(eventType, actorId, targetUserId, targetRoleId, fenceCode, permission, before, after, r); }
    }

    /** A change that is being made: history in this transaction, audit mirror after commit. */
    public GovernanceEvent applied(Change change) {
        GovernanceEvent saved = eventRepository.save(toEvent(change, GovernanceEvent.APPLIED));
        AuditService.afterCommit(() -> mirror(change, GovernanceEvent.APPLIED));
        return saved;
    }

    /** An attempt refused for crossing the security boundary: recorded even though the caller rolls back. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = Exception.class)
    public void rejected(Change change) {
        eventRepository.save(toEvent(change, GovernanceEvent.REJECTED));
        mirror(change, GovernanceEvent.REJECTED);
    }

    private GovernanceEvent toEvent(Change c, String outcome) {
        return GovernanceEvent.builder()
                .eventType(c.eventType())
                .outcome(outcome)
                .actorId(c.actorId())
                .targetUserId(c.targetUserId())
                .targetRoleId(c.targetRoleId())
                .fenceCode(c.fenceCode())
                .permission(c.permission())
                .beforeState(c.before() == null ? null : auditSnapshot.toJson(c.before()))
                .afterState(c.after() == null ? null : auditSnapshot.toJson(c.after()))
                .reason(c.reason())
                .build();
    }

    private void mirror(Change c, String outcome) {
        Map<String, Object> after = new LinkedHashMap<>(c.after() == null ? Map.of() : c.after());
        after.put("outcome", outcome);
        if (c.reason() != null) after.put("reason", c.reason());
        if (c.fenceCode() != null) after.put("fence", c.fenceCode());
        if (c.permission() != null) after.put("permission", c.permission());
        if (c.targetRoleId() != null) after.put("roleId", c.targetRoleId());
        after.put("highRisk", true);
        auditService.log(c.actorId(), c.eventType(), c.targetUserId(),
                c.before() == null ? null : auditSnapshot.toJson(c.before()), auditSnapshot.toJson(after));
    }
}
