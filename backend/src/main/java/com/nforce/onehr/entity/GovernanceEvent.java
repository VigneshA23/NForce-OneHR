package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * One entry of the Account Owner governance history (V346). Append-only: a database trigger refuses
 * UPDATE and DELETE. {@code outcome} is APPLIED for a change that was made, REJECTED for an attempt
 * that was refused for exceeding the configured security boundary.
 */
@Entity
@Table(name = "governance_events")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class GovernanceEvent {

    public static final String APPLIED = "APPLIED";
    public static final String REJECTED = "REJECTED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "event_type", nullable = false, length = 60)
    private String eventType;

    @Column(nullable = false, length = 10)
    private String outcome;

    /** Null for the bootstrap owner (performed by the system at start-up). */
    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "target_user_id")
    private UUID targetUserId;

    @Column(name = "target_role_id")
    private Integer targetRoleId;

    @Column(name = "fence_code", length = 40)
    private String fenceCode;

    /** "module:ACTION" or "module:ACTION:SCOPE" when the event concerns one permission. */
    @Column(length = 80)
    private String permission;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_state", columnDefinition = "jsonb")
    private String beforeState;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_state", columnDefinition = "jsonb")
    private String afterState;

    @Column(length = 500)
    private String reason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }
}
