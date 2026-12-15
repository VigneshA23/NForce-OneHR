package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** Append-only audit row for a {@link LopReversalRequest}; the database rejects any update or delete. */
@Entity
@Table(name = "lop_reversal_events")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LopReversalEvent {
    public static final String INITIATED = "INITIATED";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String PROCESSED = "PROCESSED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false)
    private UUID id;

    @Column(name = "request_id", nullable = false, updatable = false)
    private UUID requestId;

    @Column(name = "event_type", nullable = false, length = 20, updatable = false)
    private String eventType;

    @Column(name = "actor_id", nullable = false, updatable = false)
    private UUID actorId;

    @Column(columnDefinition = "TEXT", updatable = false)
    private String reason;

    @Column(columnDefinition = "TEXT", updatable = false)
    private String comments;

    @Column(name = "reversal_days", updatable = false)
    private BigDecimal reversalDays;

    @Column(name = "adjustment_amount", updatable = false)
    private BigDecimal adjustmentAmount;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
    }
}
