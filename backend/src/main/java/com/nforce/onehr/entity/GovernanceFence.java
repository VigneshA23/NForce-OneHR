package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** A named group of fenced permissions (V346; owner-defined since V366). Seeded: PAYROLL, POLICY_CONFIG, HR_REVERSALS. */
@Entity
@Table(name = "governance_fences")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class GovernanceFence {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(nullable = false, unique = true, length = 40)
    private String code;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(length = 500)
    private String description;

    /** Optimistic lock for the owner's fence editor. */
    @Version
    @Column(nullable = false)
    private int version;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @OneToMany(mappedBy = "fence", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<GovernanceFenceRule> rules = new ArrayList<>();

    /** Catalogue node codes this fence covers (V366); empty = every area. See FenceCoverage. */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "governance_fence_areas", joinColumns = @JoinColumn(name = "fence_id"))
    @Column(name = "node_code", length = 60)
    @Builder.Default
    private Set<String> areas = new HashSet<>();

    /** Action types this fence covers (V366); empty = every action. */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "governance_fence_actions", joinColumns = @JoinColumn(name = "fence_id"))
    @Column(name = "action", length = 20)
    @Builder.Default
    private Set<String> actions = new HashSet<>();

    @PrePersist
    @PreUpdate
    protected void touch() {
        updatedAt = Instant.now();
    }
}
