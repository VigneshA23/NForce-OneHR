package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A named group of fenced permissions (V346): PAYROLL, POLICY_CONFIG, HR_REVERSALS. */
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

    @PrePersist
    @PreUpdate
    protected void touch() {
        updatedAt = Instant.now();
    }
}
