package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * One revert or redo of a {@link RevertableOperation} (V348). Append-only: a database trigger refuses
 * UPDATE and DELETE, and a partial unique index allows at most one REDO per operation.
 */
@Entity
@Table(name = "revert_transactions")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RevertTransaction {

    public static final String REVERT = "REVERT";
    public static final String REDO = "REDO";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "operation_id", nullable = false)
    private UUID operationId;

    @Column(nullable = false, length = 10)
    private String kind;

    @Column(name = "actor_id", nullable = false)
    private UUID actorId;

    @Column(nullable = false, length = 500)
    private String reason;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "state_before_action", columnDefinition = "jsonb")
    private String stateBeforeAction;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "state_after_action", columnDefinition = "jsonb")
    private String stateAfterAction;

    @Column(name = "redo_available", nullable = false)
    private boolean redoAvailable;

    @Builder.Default
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
