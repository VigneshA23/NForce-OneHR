package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * LV-01: one leave type inside one {@link LeavePlanVersion}, with its rules. A type is available to an
 * employee only if their plan's version in effect contains it (and its "applies to" rules match).
 */
@Entity
@Table(name = "leave_plan_type_rules")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder(toBuilder = true)
public class LeavePlanTypeRule {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "version_id", nullable = false)
    private UUID versionId;

    @Column(name = "leave_type_id", nullable = false)
    private UUID leaveTypeId;

    /** Days per leave year (ANNUAL) or per occurrence (PER_OCCURRENCE); null for unpaid (unlimited). */
    @Column(name = "days")
    private BigDecimal days;

    /** {@link LeaveEntitlementPolicy#YEARLY} or {@link LeaveEntitlementPolicy#MONTHLY}. */
    @Column(name = "credit_frequency", nullable = false, length = 12)
    @Builder.Default
    private String creditFrequency = LeaveEntitlementPolicy.YEARLY;

    @Column(name = "carry_forward_enabled", nullable = false)
    @Builder.Default
    private boolean carryForwardEnabled = false;

    /** Null = no cap. */
    @Column(name = "carry_forward_max_days")
    private BigDecimal carryForwardMaxDays;

    /** Null = never expires; otherwise N months into the new leave year. */
    @Column(name = "carry_forward_expiry_months")
    private Integer carryForwardExpiryMonths;

    @Column(name = "carry_forward_priority", nullable = false, length = 30)
    @Builder.Default
    private String carryForwardPriority = LeaveType.CF_FIRST;

    // ── LV-02: limits enforced on submit and approve (null = no limit) ──

    public static final String MODE_QUOTA = "QUOTA";
    public static final String MODE_UNLIMITED = "UNLIMITED";
    public static final String MODE_EARNED_ONLY = "EARNED_ONLY";

    /** QUOTA (days), UNLIMITED (nothing checked or deducted) or EARNED_ONLY (no automatic credits). */
    @Column(name = "entitlement_mode", nullable = false, length = 12)
    @Builder.Default
    private String entitlementMode = MODE_QUOTA;

    @Column(name = "min_days_per_request")
    private BigDecimal minDaysPerRequest;

    @Column(name = "max_days_per_request")
    private BigDecimal maxDaysPerRequest;

    @Column(name = "max_requests_per_month")
    private Integer maxRequestsPerMonth;

    @Column(name = "max_requests_per_year")
    private Integer maxRequestsPerYear;

    @Column(name = "max_consecutive_days")
    private BigDecimal maxConsecutiveDays;

    @Column(name = "notice_days")
    private Integer noticeDays;

    /** Notice applies only to requests longer than this; null = always. */
    @Column(name = "notice_applies_over_days")
    private BigDecimal noticeAppliesOverDays;

    @Column(name = "allow_half_day", nullable = false)
    @Builder.Default
    private boolean allowHalfDay = true;

    @Column(name = "allow_hourly", nullable = false)
    @Builder.Default
    private boolean allowHourly = false;

    @Column(name = "min_hours")
    private BigDecimal minHours;

    /** An attachment is required for requests longer than this (0 = always); null = never. */
    @Column(name = "attachment_required_over_days")
    private BigDecimal attachmentRequiredOverDays;

    /** CSV of lower-case extensions, e.g. "pdf,jpg,png"; null = any. */
    @Column(name = "attachment_allowed_types", length = 200)
    private String attachmentAllowedTypes;

    @Column(name = "attachment_max_mb")
    private Integer attachmentMaxMb;

    /** LV-09: leave may start up to this many days before the day it is applied for; null / 0 = not back-dated. */
    @Column(name = "backdate_window_days")
    private Integer backdateWindowDays;

    /**
     * LV-15: how far below zero the balance may go once the year's whole entitlement is used (0 = not at all). The
     * debt carries into the next year and is paid off by its credits; at exit it is recovered.
     */
    @Column(name = "negative_balance_limit_days", nullable = false)
    @Builder.Default
    private BigDecimal negativeBalanceLimitDays = BigDecimal.ZERO;

    // ── LV-06: dated "applies to" conditions, checked on the leave's start date ──

    /** Months of service since joining before the type can be taken; null = none. */
    @Column(name = "min_tenure_months")
    private Integer minTenureMonths;

    /** False = not available (and credits held) while the employee is on probation. */
    @Column(name = "allowed_during_probation", nullable = false)
    @Builder.Default
    private boolean allowedDuringProbation = true;

    // ── LV-07: sandwich rule ──

    public static final String SANDWICH_HOLIDAYS = "HOLIDAYS";
    public static final String SANDWICH_WEEK_OFFS = "WEEK_OFFS";
    public static final String SANDWICH_BOTH = "BOTH";

    /** Weekly offs / holidays between two leave days count as leave. */
    @Column(name = "sandwich_enabled", nullable = false)
    @Builder.Default
    private boolean sandwichEnabled = false;

    @Column(name = "sandwich_applies_to", nullable = false, length = 10)
    @Builder.Default
    private String sandwichAppliesTo = SANDWICH_BOTH;

    /** Only when the leave covers at least this many working days; null = always. */
    @Column(name = "sandwich_min_days")
    private BigDecimal sandwichMinDays;

    /** Also between this request and an adjacent request of the same type. */
    @Column(name = "sandwich_across_requests", nullable = false)
    @Builder.Default
    private boolean sandwichAcrossRequests = false;

    // ── LV-03: accrual period timing and pausing ──

    public static final String TIMING_START = "START";
    public static final String TIMING_END = "END";

    /** START: a period's days are credited on its first day; END: once the period is over. */
    @Column(name = "credit_timing", nullable = false, length = 5)
    @Builder.Default
    private String creditTiming = TIMING_START;

    /** A period's credit is withheld when loss of pay in the period it depends on exceeds this; null = never. */
    @Column(name = "accrual_pause_lop_over_days")
    private BigDecimal accrualPauseLopOverDays;

    /** A period's credit is withheld when approved unpaid leave in the period it depends on exceeds this; null = never. */
    @Column(name = "accrual_pause_unpaid_over_days")
    private BigDecimal accrualPauseUnpaidOverDays;

    // ── LV-05: year-end carry-forward cap by percent, fixed-date expiry, encashment ──

    public static final String ENCASH_BASIC = "BASIC";
    public static final String ENCASH_BASIC_DA = "BASIC_DA";

    /** Carry at most this % of the unused days (with a max days, the lower of both); null = no percent cap. */
    @Column(name = "carry_forward_max_percent")
    private BigDecimal carryForwardMaxPercent;

    /** Carried days expire on this month/day of the next year (e.g. 3/31); null = no fixed date. */
    @Column(name = "carry_forward_expiry_month")
    private Integer carryForwardExpiryMonth;

    @Column(name = "carry_forward_expiry_day")
    private Integer carryForwardExpiryDay;

    @Column(name = "encash_enabled", nullable = false)
    @Builder.Default
    private boolean encashEnabled = false;

    /** Encash at most this many days; null = all days beyond the carry-forward. */
    @Column(name = "encash_max_days")
    private BigDecimal encashMaxDays;

    @Column(name = "encash_basis", nullable = false, length = 8)
    @Builder.Default
    private String encashBasis = ENCASH_BASIC;

    /** 26 or 30: amount = days × monthly basis ÷ divisor. */
    @Column(name = "encash_divisor", nullable = false)
    @Builder.Default
    private Integer encashDivisor = 30;
}
