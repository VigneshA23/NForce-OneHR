package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * WFH-05: the days a team, department or location is expected in the office. One rule per scope; for an
 * employee the most specific rule wins (team, then department, then location).
 */
@Entity
@Table(name = "wfh_anchor_rules")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class WfhAnchorRule {

    public static final String TEAM = "TEAM";
    public static final String DEPARTMENT = "DEPARTMENT";
    public static final String LOCATION = "LOCATION";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "scope_type", nullable = false)
    private String scopeType;

    @Column(name = "scope_id", nullable = false)
    private UUID scopeId;

    @Column(name = "anchor_days", nullable = false)
    private String anchorDays;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() { updatedAt = LocalDateTime.now(); }

    public Set<DayOfWeek> days() {
        if (anchorDays == null || anchorDays.isBlank()) return EnumSet.noneOf(DayOfWeek.class);
        return Arrays.stream(anchorDays.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .map(DayOfWeek::valueOf).collect(Collectors.toCollection(() -> EnumSet.noneOf(DayOfWeek.class)));
    }

    public static String join(Set<DayOfWeek> days) {
        return days.stream().sorted().map(DayOfWeek::name).collect(Collectors.joining(","));
    }
}
