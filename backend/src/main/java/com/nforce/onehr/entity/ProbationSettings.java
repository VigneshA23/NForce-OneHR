package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Singleton (id = 1): the organisation's probation policy. The default length applies to every
 * employment type without an override of its own; 0 months = no probation for that type.
 */
@Entity
@Table(name = "probation_settings")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ProbationSettings {
    public static final short SINGLETON_ID = 1;

    @Id
    @Builder.Default
    private short id = SINGLETON_ID;

    @Column(nullable = false)
    @Builder.Default
    private boolean enabled = true;

    @Column(name = "default_months", nullable = false)
    @Builder.Default
    private int defaultMonths = 6;

    @Column(name = "full_time_months")
    private Integer fullTimeMonths;

    @Column(name = "part_time_months")
    private Integer partTimeMonths;

    @Column(name = "contract_months")
    private Integer contractMonths;

    @Column(name = "intern_months")
    private Integer internMonths;

    /** Manager and HR are reminded this many days before the probation end date. */
    @Column(name = "reminder_days_before", nullable = false)
    @Builder.Default
    private int reminderDaysBefore = 15;

    @Column(name = "max_extensions", nullable = false)
    @Builder.Default
    private int maxExtensions = 2;

    /** When true, an employee whose probation ended with no decision is confirmed the day after the end date. */
    @Column(name = "auto_confirm", nullable = false)
    private boolean autoConfirm;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private LocalDateTime updatedAt = LocalDateTime.now();

    /** Probation length in months for an employment type (its override, else the default). */
    public int monthsFor(String employmentType) {
        Integer override = employmentType == null ? null : switch (employmentType) {
            case "FULL_TIME" -> fullTimeMonths;
            case "PART_TIME" -> partTimeMonths;
            case "CONTRACT" -> contractMonths;
            case "INTERN" -> internMonths;
            default -> null;
        };
        return override != null ? override : defaultMonths;
    }
}
