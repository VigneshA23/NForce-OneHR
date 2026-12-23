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

    /** Leave encashment: pay basis (BASIC or BASIC_DA), per-day divisor (26 or 30) and an optional policy maximum. */
    @Column(name = "encash_basis", nullable = false, length = 10)
    @Builder.Default
    private String encashBasis = "BASIC";

    @Column(name = "encash_divisor", nullable = false)
    @Builder.Default
    private int encashDivisor = 30;

    @Column(name = "encash_max_days", precision = 6, scale = 1)
    private java.math.BigDecimal encashMaxDays;

    /** Gratuity: eligibility (years of service), round-up threshold in days, the 15/26 factor and the statutory cap. */
    @Column(name = "gratuity_enabled", nullable = false)
    @Builder.Default
    private boolean gratuityEnabled = true;

    @Column(name = "gratuity_min_years", nullable = false)
    @Builder.Default
    private int gratuityMinYears = 5;

    /** Days into the next year of service that count as a completed year (240 = 4 yrs 240 days is treated as 5). */
    @Column(name = "gratuity_round_up_days", nullable = false)
    @Builder.Default
    private int gratuityRoundUpDays = 240;

    @Column(name = "gratuity_divisor", nullable = false)
    @Builder.Default
    private int gratuityDivisor = 26;

    @Column(name = "gratuity_days", nullable = false)
    @Builder.Default
    private int gratuityDays = 15;

    @Column(name = "gratuity_cap", nullable = false, precision = 14, scale = 2)
    @Builder.Default
    private java.math.BigDecimal gratuityCap = new java.math.BigDecimal("2000000");

    /** F&F is due this many days after the last working day (the Labour Codes shorten this; confirm with HR / legal). */
    @Column(name = "fnf_payment_days", nullable = false)
    @Builder.Default
    private int fnfPaymentDays = 2;

    /** How long an ex-employee can still sign in for payslips, tax forms and exit documents. */
    @Column(name = "ex_access_days", nullable = false)
    @Builder.Default
    private int exAccessDays = 365;

    /** Comma-separated reason codes offered when approving an exit. */
    @Column(name = "reason_codes", nullable = false, length = 2000)
    @Builder.Default
    private String reasonCodes = "";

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
