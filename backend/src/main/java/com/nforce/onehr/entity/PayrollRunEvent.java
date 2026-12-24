package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/** PRK-01 — one entry in a payroll run's Activity panel (open, process, step-complete, lock, unlock). */
@Entity
@Table(name = "payroll_run_events")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PayrollRunEvent {

    public static final String OPENED = "OPENED";
    public static final String PROCESSED = "PROCESSED";
    public static final String STEP_COMPLETED = "STEP_COMPLETED";
    public static final String LOCKED = "LOCKED";
    public static final String UNLOCKED = "UNLOCKED";
    public static final String PAYSLIP_RECALCULATED = "PAYSLIP_RECALCULATED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "payroll_run_id", nullable = false)
    private UUID payrollRunId;

    @Column(name = "event_type", nullable = false, length = 20)
    private String eventType;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(columnDefinition = "TEXT")
    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
    }
}
