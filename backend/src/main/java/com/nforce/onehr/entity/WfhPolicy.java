package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * WFH-01: a Work From Home policy. HR edits it in Organization Masters; AttendanceRequestService
 * enforces it on every WFH request. The seeded default (V329) reproduces the rules that used to be
 * Java constants, so a fresh database behaves exactly as before.
 */
@Entity
@Table(name = "wfh_policies")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class WfhPolicy {

    public static final String MODE_FULL_DAY = "FULL_DAY";
    public static final String MODE_FIRST_HALF = "FIRST_HALF";
    public static final String MODE_SECOND_HALF = "SECOND_HALF";
    public static final String NOTICE_CALENDAR = "CALENDAR";
    public static final String NOTICE_WORKING = "WORKING";
    public static final String APPROVAL_MANAGER = "MANAGER_APPROVAL";
    public static final String APPROVAL_AUTO = "AUTO_APPROVE";
    public static final String APPROVAL_AUTO_WITHIN_LIMITS = "AUTO_APPROVE_WITHIN_LIMITS";
    public static final String OVER_LIMIT_BLOCK = "BLOCK";
    public static final String OVER_LIMIT_ALLOW_WITH_JUSTIFICATION = "ALLOW_WITH_JUSTIFICATION";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private String name;

    @Column(name = "is_default", nullable = false)
    private boolean defaultPolicy;

    // Days; null = unlimited.
    @Column(name = "limit_per_week")
    private BigDecimal limitPerWeek;
    @Column(name = "limit_per_month")
    private BigDecimal limitPerMonth;
    @Column(name = "limit_per_year")
    private BigDecimal limitPerYear;

    @Column(name = "notice_days", nullable = false)
    private int noticeDays;
    @Column(name = "notice_day_type", nullable = false)
    @Builder.Default
    private String noticeDayType = NOTICE_CALENDAR;
    @Column(name = "back_dated_days", nullable = false)
    private int backDatedDays;

    @Column(name = "allow_full_day", nullable = false)
    @Builder.Default
    private boolean allowFullDay = true;
    @Column(name = "allow_first_half", nullable = false)
    @Builder.Default
    private boolean allowFirstHalf = true;
    @Column(name = "allow_second_half", nullable = false)
    @Builder.Default
    private boolean allowSecondHalf = true;

    @Column(name = "approval_mode", nullable = false)
    @Builder.Default
    private String approvalMode = APPROVAL_MANAGER;

    @Column(name = "restricted_weekdays", nullable = false)
    @Builder.Default
    private String restrictedWeekdays = "";
    @Column(name = "restrict_day_before_holiday", nullable = false)
    private boolean restrictDayBeforeHoliday;
    @Column(name = "restrict_day_after_holiday", nullable = false)
    private boolean restrictDayAfterHoliday;

    @Column(name = "over_limit_behaviour", nullable = false)
    @Builder.Default
    private String overLimitBehaviour = OVER_LIMIT_BLOCK;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
    @Column(name = "updated_by")
    private UUID updatedBy;

    @PrePersist
    protected void onCreate() {
        createdAt = updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

    /** The weekdays on which WFH may not be requested. */
    public Set<DayOfWeek> restrictedWeekdaySet() {
        if (restrictedWeekdays == null || restrictedWeekdays.isBlank()) return EnumSet.noneOf(DayOfWeek.class);
        return Arrays.stream(restrictedWeekdays.split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .map(DayOfWeek::valueOf)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(DayOfWeek.class)));
    }

    public void setRestrictedWeekdaySet(Set<DayOfWeek> days) {
        this.restrictedWeekdays = days == null ? "" : days.stream().sorted().map(Enum::name).collect(Collectors.joining(","));
    }

    /** The durations an employee may request, in display order. */
    public Set<String> allowedModes() {
        Set<String> modes = new LinkedHashSet<>();
        if (allowFullDay) modes.add(MODE_FULL_DAY);
        if (allowFirstHalf) modes.add(MODE_FIRST_HALF);
        if (allowSecondHalf) modes.add(MODE_SECOND_HALF);
        return modes;
    }

    /** What the Java constants used to say; the seeded default (V329) is the same, and tests use this. */
    public static WfhPolicy legacyDefault() {
        return WfhPolicy.builder().name("Default WFH policy").defaultPolicy(true)
                .limitPerMonth(new BigDecimal("2")).noticeDays(2).noticeDayType(NOTICE_CALENDAR).backDatedDays(0).build();
    }
}
