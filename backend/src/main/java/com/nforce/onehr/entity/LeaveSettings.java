package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/** YE-06: organisation-wide leave settings, a single row (id 1). */
@Entity
@Table(name = "leave_settings")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LeaveSettings {
    @Id
    private Short id;

    /** The month the leave year starts in: 1 = January–December (default), 4 = April–March. */
    @Column(name = "leave_year_start_month", nullable = false)
    private int leaveYearStartMonth;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
