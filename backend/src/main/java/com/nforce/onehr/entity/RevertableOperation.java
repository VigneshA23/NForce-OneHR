package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * A completed HR operation that can be reverted (V348). Written by the operation's own service in the
 * same transaction ({@code RevertJournal.record}), with the exact prior and resulting state, so a revert
 * restores only what this operation changed and refuses when any of it has changed since.
 * Status moves ACTIVE -> REVERTED -> (optionally, once) REDONE, which is terminal.
 */
@Entity
@Table(name = "revertable_operations")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RevertableOperation {

    public static final String ACTIVE = "ACTIVE";
    public static final String REVERTED = "REVERTED";
    public static final String REDONE = "REDONE";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** The permission module that governs the revert ("leave", "attendance", ...): authority {@code <module>:REVERT:ALL}. */
    @Column(nullable = false, length = 30)
    private String module;

    @Column(name = "operation_type", nullable = false, length = 60)
    private String operationType;

    @Column(name = "target_type", nullable = false, length = 60)
    private String targetType;

    @Column(name = "target_id", nullable = false, length = 64)
    private String targetId;

    /** The employee the record concerns; a revert by that same person is refused. */
    @Column(name = "subject_user_id")
    private UUID subjectUserId;

    @Column(name = "actor_id")
    private UUID actorId;

    @Builder.Default
    @Column(name = "performed_at", nullable = false)
    private Instant performedAt = Instant.now();

    @Column(length = 300)
    private String summary;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_state", columnDefinition = "jsonb")
    private String beforeState;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_state", columnDefinition = "jsonb")
    private String afterState;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "side_effects", columnDefinition = "jsonb")
    private String sideEffects;

    @Builder.Default
    @Column(nullable = false)
    private boolean redoable = false;

    @Builder.Default
    @Column(nullable = false, length = 10)
    private String status = ACTIVE;

    @Version
    private Long version;
}
