package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * One Account Owner (V346). At most two are active at a time: {@code slot} is 1 or 2 and unique among
 * active rows. Removal sets {@code revokedAt}; rows are never deleted, so the table is also the history.
 * Being an owner is deliberately NOT a role or a permission row — see AccountOwnerService.
 */
@Entity
@Table(name = "account_owners")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class AccountOwner {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(nullable = false)
    private short slot;

    /** Null for the bootstrap owner (created by AccountOwnerBootstrapRunner). */
    @Column(name = "nominated_by")
    private UUID nominatedBy;

    @Column(name = "nominated_at", nullable = false)
    private Instant nominatedAt;

    @Column(name = "nomination_reason", length = 500)
    private String nominationReason;

    @Column(name = "revoked_by")
    private UUID revokedBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revoke_reason", length = 500)
    private String revokeReason;

    @PrePersist
    protected void onCreate() {
        if (nominatedAt == null) nominatedAt = Instant.now();
    }

    public boolean isActive() {
        return revokedAt == null;
    }
}
