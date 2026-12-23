package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Shared columns of the two per-user governance grants an Account Owner hands out (V346):
 * {@link GovernanceExemption} (a Super Admin may EXERCISE a fenced permission) and
 * {@link GovernanceDelegation} (a user may ASSIGN a fenced permission to others). Revoking sets
 * {@code revokedAt}; rows are never deleted.
 */
@MappedSuperclass
@Getter @Setter @NoArgsConstructor @AllArgsConstructor
public abstract class GovernanceGrant {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "permission_id", nullable = false)
    private Permission permission;

    @Column(name = "max_scope", nullable = false, length = 10)
    private String maxScope;

    @Column(nullable = false, length = 500)
    private String reason;

    @Column(name = "granted_by", nullable = false)
    private UUID grantedBy;

    @Column(name = "granted_at", nullable = false)
    private Instant grantedAt;

    @Column(name = "revoked_by")
    private UUID revokedBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revoke_reason", length = 500)
    private String revokeReason;

    @PrePersist
    protected void onCreate() {
        if (grantedAt == null) grantedAt = Instant.now();
    }

    public boolean isActive() {
        return revokedAt == null;
    }

    /** "module:ACTION". */
    public String permissionKey() {
        return permission.getModule().getCode() + ":" + permission.getAction();
    }
}
