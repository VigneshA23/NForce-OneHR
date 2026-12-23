package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * LV-12: an approver hands their leave approvals to a named user from {@code startDate} to {@code endDate}
 * (inclusive) — e.g. while they are on leave themselves (V332). The delegate may then decide the requests that are
 * waiting for the approver (their direct reports' leave and the chain levels naming them); one hop only.
 */
@Entity
@Table(name = "approval_delegations")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ApprovalDelegation {

    public static final String LEAVE = "LEAVE";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "delegator_user_id", nullable = false)
    private UUID delegatorUserId;

    @Column(name = "delegate_user_id", nullable = false)
    private UUID delegateUserId;

    @Column(name = "request_type", nullable = false, length = 30)
    @Builder.Default
    private String requestType = LEAVE;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @Column(length = 300)
    private String reason;

    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "revoked_by")
    private UUID revokedBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }

    /** Not revoked, and {@code date} within the range. */
    public boolean coversDate(LocalDate date) {
        return revokedAt == null && !date.isBefore(startDate) && !date.isAfter(endDate);
    }
}
