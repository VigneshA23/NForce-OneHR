package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "leave_requests")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LeaveRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "employee_user_id", nullable = false)
    private UUID employeeUserId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "leave_type_id", nullable = false)
    private LeaveType leaveType;

    /** The type's name before V314 merged every type into Paid / Unpaid (e.g. "Sick Leave"); null otherwise. */
    @Column(name = "original_leave_type_name", length = 50)
    private String originalLeaveTypeName;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @Column(name = "is_half_day", nullable = false)
    @Builder.Default
    private boolean halfDay = false;

    // Which half of the day, when halfDay is true; null otherwise. See LeaveHalfDaySession.
    @Column(name = "half_day_session", length = 20)
    private String halfDaySession;

    /**
     * A multi-day request that starts in the afternoon: SECOND_HALF (its first date counts half a day); null = the
     * first date is a full day. Only SECOND_HALF is stored (V342).
     */
    @Column(name = "start_session", length = 20)
    private String startSession;

    /**
     * A multi-day request that ends at midday: FIRST_HALF (its last date counts half a day); null = the last date is
     * a full day. Only FIRST_HALF is stored (V342).
     */
    @Column(name = "end_session", length = 20)
    private String endSession;

    @Column(name = "total_days", nullable = false)
    private BigDecimal totalDays;

    /** V354: days of this request not covered by credited (or carried-forward) days — taken in advance; 0 = none. */
    @Column(name = "advance_days", nullable = false)
    @Builder.Default
    private BigDecimal advanceDays = BigDecimal.ZERO;

    // Backfilled from is_half_day (see V140__add_leave_duration_type.sql); is_half_day remains
    // authoritative for every pre-existing consumer. Only ExpectedWorkHoursService reads this, to
    // know how much to shrink (rather than zero out) a day's expected work hours for approved
    // HOURLY/QUARTER_DAY leave — FULL_DAY/HALF_DAY submissions still zero the day out exactly as
    // before, via WorkingDayService, unrelated to this field.
    @Column(name = "duration_type", nullable = false, length = 20)
    @Builder.Default
    private String durationType = LeaveDurationType.FULL_DAY;

    // Hours requested for HOURLY leave only; null for every other duration type.
    @Column(name = "leave_hours")
    private BigDecimal leaveHours;

    /**
     * LV-07: the dates this request is charged for, {"working": {date: days}, "sandwiched": {date: days}}
     * (see {@code LeaveDayCounts}); null for requests made before V323, which held only working days.
     */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name = "day_counts", columnDefinition = "jsonb")
    private String dayCounts;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "employee_reason", nullable = false)
    private String employeeReason;

    @Column(name = "decision_reason")
    private String decisionReason;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    /** LV-12: the Workflow Studio LEAVE rule that routed this request through levels; null = single-level routing. */
    @Column(name = "approval_rule_id")
    private UUID approvalRuleId;

    /** LV-14: the optional holiday an Optional Holiday request takes; null for every other request. */
    @Column(name = "holiday_id")
    private UUID holidayId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    /** When the employee last changed this request while it was pending; null = never edited since it was submitted. */
    @Column(name = "edited_at")
    private LocalDateTime editedAt;

    /** Whether only half of {@code date} is leave: a single half day, or the half-day first / last date of a range. */
    public boolean isHalfOn(LocalDate date) {
        if (halfDay) return date.equals(startDate);
        return (LeaveHalfDaySession.SECOND_HALF.equals(startSession) && date.equals(startDate))
                || (LeaveHalfDaySession.FIRST_HALF.equals(endSession) && date.equals(endDate));
    }

    @PrePersist
    protected void onCreate() {
        createdAt = updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
