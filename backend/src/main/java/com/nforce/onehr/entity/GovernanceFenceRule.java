package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * One fenced (module, action) and how far a Super Admin may still exercise it: {@code saMaxScope} is
 * OWN / TEAM / ALL, or null for "not at all". A permission belongs to at most one fence.
 */
@Entity
@Table(name = "governance_fence_rules")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class GovernanceFenceRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fence_id", nullable = false)
    private GovernanceFence fence;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "permission_id", nullable = false, unique = true)
    private Permission permission;

    @Column(name = "sa_max_scope", length = 10)
    private String saMaxScope;
}
