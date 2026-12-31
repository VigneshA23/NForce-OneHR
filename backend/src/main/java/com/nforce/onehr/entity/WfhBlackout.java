package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * WFH-06: a date range on which Work From Home is not allowed, for the whole organisation, one location or one
 * department. Several blackouts may overlap; a request is refused if any one of them covers the employee and the date.
 */
@Entity
@Table(name = "wfh_blackouts")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class WfhBlackout {

    public static final String ORGANISATION = "ORGANISATION";
    public static final String LOCATION = "LOCATION";
    public static final String DEPARTMENT = "DEPARTMENT";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @Column(nullable = false, length = 500)
    private String reason;

    @Column(name = "scope_type", nullable = false)
    private String scopeType;

    /** Null for the whole organisation. */
    @Column(name = "scope_id")
    private UUID scopeId;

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

    public boolean covers(LocalDate date) {
        return !date.isBefore(startDate) && !date.isAfter(endDate);
    }

    /** Whether this blackout applies to someone in the given department and location. */
    public boolean appliesTo(UUID departmentId, UUID locationId) {
        return switch (scopeType) {
            case DEPARTMENT -> scopeId != null && scopeId.equals(departmentId);
            case LOCATION -> scopeId != null && scopeId.equals(locationId);
            default -> true;
        };
    }
}
