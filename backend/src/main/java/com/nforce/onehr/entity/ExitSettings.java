package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/** Singleton (id = 1): notice periods and the manager SLA. */
@Entity
@Table(name = "exit_settings")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitSettings {
    public static final short SINGLETON_ID = 1;

    @Id
    @Builder.Default
    private short id = SINGLETON_ID;

    @Column(name = "notice_days_confirmed", nullable = false)
    @Builder.Default
    private int noticeDaysConfirmed = 60;

    @Column(name = "notice_days_probation", nullable = false)
    @Builder.Default
    private int noticeDaysProbation = 30;

    @Column(name = "manager_sla_days", nullable = false)
    @Builder.Default
    private int managerSlaDays = 3;

    /** Pay component the per-day buyout / recovery rate is based on: BASIC or GROSS. */
    @Column(name = "buyout_basis", nullable = false, length = 10)
    @Builder.Default
    private String buyoutBasis = "BASIC";

    /** When true, available leave of the configured type is used first to reduce a notice shortfall. */
    @Column(name = "allow_leave_adjustment", nullable = false)
    private boolean allowLeaveAdjustment;

    @Column(name = "leave_adjust_type_id")
    private UUID leaveAdjustTypeId;

    /** Retirement age used to default the last working day of a retirement (date of birth + this many years). */
    @Column(name = "retirement_age", nullable = false)
    @Builder.Default
    private int retirementAge = 60;

    /** The exit interview opens this many days before the last working day. */
    @Column(name = "interview_window_days", nullable = false)
    @Builder.Default
    private int interviewWindowDays = 7;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    protected void touch() {
        updatedAt = LocalDateTime.now();
    }
}
