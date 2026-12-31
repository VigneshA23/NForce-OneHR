package com.nforce.onehr.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** LV-14: how many optional holidays an employee of a location may take per year, and whether they need approval. */
@Entity
@Table(name = "location_optional_holiday_settings")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LocationOptionalHolidaySettings {

    @Id
    @Column(name = "location_id")
    private UUID locationId;

    @Column(name = "per_year", nullable = false)
    private int perYear;

    @Column(name = "needs_approval", nullable = false)
    @Builder.Default
    private boolean needsApproval = true;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
