package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** One employee's exit: resignation (or HR-initiated exit), its approvals, last working day and withdrawal. */
@Entity
@Table(name = "exit_cases")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitCase {
    public static final String PENDING_MANAGER = "PENDING_MANAGER";
    public static final String UNDER_DISCUSSION = "UNDER_DISCUSSION";
    public static final String PENDING_HR = "PENDING_HR";
    public static final String APPROVED = "APPROVED";
    /** Approved, and every department has cleared its tasks (US-E08). Still serving notice until the LWD. */
    public static final String CLEARANCE_COMPLETED = "CLEARANCE_COMPLETED";
    public static final String REJECTED = "REJECTED";
    public static final String WITHDRAWN = "WITHDRAWN";
    public static final String COMPLETED = "COMPLETED";

    public static final String WD_NONE = "NONE";
    public static final String WD_PENDING_MANAGER = "PENDING_MANAGER";
    public static final String WD_PENDING_HR = "PENDING_HR";
    public static final String WD_REJECTED = "REJECTED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "employee_user_id", nullable = false, updatable = false)
    private UUID employeeUserId;

    /** The reporting manager who reviews this case (null when the employee has no manager). */
    @Column(name = "approver_user_id")
    private UUID approverUserId;

    @Column(nullable = false, length = 30)
    private String status;

    @Column(name = "exit_type", nullable = false, length = 30)
    @Builder.Default
    private String exitType = "RESIGNATION";

    @Column(name = "reason_category", nullable = false, length = 30)
    private String reasonCategory;

    @Column(name = "reason_detail")
    private String reasonDetail;

    @Column(name = "reason_code", length = 60)
    private String reasonCode;

    @Column(name = "resignation_date", nullable = false)
    private LocalDate resignationDate;

    @Column(nullable = false)
    private boolean probation;

    @Column(name = "notice_days", nullable = false)
    private int noticeDays;

    @Column(name = "calculated_lwd", nullable = false)
    private LocalDate calculatedLwd;

    @Column(name = "requested_lwd")
    private LocalDate requestedLwd;

    @Column(name = "manager_lwd")
    private LocalDate managerLwd;

    @Column(name = "final_lwd")
    private LocalDate finalLwd;

    @Column(name = "lwd_locked", nullable = false)
    private boolean lwdLocked;

    @Column(name = "personal_email")
    private String personalEmail;

    @Column(name = "personal_phone", length = 30)
    private String personalPhone;

    @Column(name = "letter_name")
    private String letterName;

    @Column(name = "letter_type", length = 100)
    private String letterType;

    @Basic(fetch = FetchType.LAZY)
    @Column(name = "letter_content", columnDefinition = "BYTEA")
    private byte[] letterContent;

    @Column(name = "manager_decision", length = 20)
    private String managerDecision;

    @Column(name = "manager_comment")
    private String managerComment;

    @Column(name = "manager_decided_at")
    private LocalDateTime managerDecidedAt;

    @Column(name = "rehire_eligible")
    private Boolean rehireEligible;

    @Column(name = "shortfall_recommendation", length = 20)
    private String shortfallRecommendation;

    @Column(name = "hr_decided_by")
    private UUID hrDecidedBy;

    @Column(name = "hr_decided_at")
    private LocalDateTime hrDecidedAt;

    @Column(name = "hr_comment")
    private String hrComment;

    @Column(name = "shortfall_decision", length = 20)
    private String shortfallDecision;

    // ---- US-E07: HR-initiated exits
    @Column(name = "initiated_by_hr", nullable = false)
    private boolean initiatedByHr;

    /** Approved with a last working day of today ("Approved - Immediate"). */
    @Column(nullable = false)
    private boolean immediate;

    /** Termination with immediate effect: system access is revoked on the last working day. */
    @Column(name = "immediate_effect", nullable = false)
    private boolean immediateEffect;

    @Column(name = "absent_since")
    private LocalDate absentSince;

    /** Comma-separated ISO dates on which absconding notices were sent. */
    @Column(name = "notices_sent_dates", length = 500)
    private String noticesSentDates;

    /** Full and final settlement is on hold (absconding) until HR releases it. */
    @Column(name = "fnf_hold", nullable = false)
    private boolean fnfHold;

    @Column(name = "fnf_hold_reason")
    private String fnfHoldReason;

    @Column(name = "fnf_released_by")
    private UUID fnfReleasedBy;

    @Column(name = "fnf_released_at")
    private LocalDateTime fnfReleasedAt;

    @Column(name = "fnf_release_comment")
    private String fnfReleaseComment;

    @Column(name = "access_revoke_on")
    private LocalDate accessRevokeOn;

    @Column(name = "clearance_completed_at")
    private LocalDateTime clearanceCompletedAt;

    // ---- US-E06: notice served, shortfall and recovery
    @Column(name = "notice_served_days")
    private Integer noticeServedDays;

    @Column(name = "shortfall_days")
    private Integer shortfallDays;

    @Column(name = "leave_adjusted_days", nullable = false)
    @Builder.Default
    private BigDecimal leaveAdjustedDays = BigDecimal.ZERO;

    @Column(name = "leave_adjust_type_id")
    private UUID leaveAdjustTypeId;

    @Column(name = "leave_adjust_year")
    private Integer leaveAdjustYear;

    @Column(name = "net_shortfall_days")
    private BigDecimal netShortfallDays;

    @Column(name = "buyout_basis", length = 10)
    private String buyoutBasis;

    @Column(name = "per_day_pay")
    private BigDecimal perDayPay;

    @Column(name = "recovery_amount", nullable = false)
    @Builder.Default
    private BigDecimal recoveryAmount = BigDecimal.ZERO;

    @Column(name = "shortfall_waived", nullable = false)
    private boolean shortfallWaived;

    @Column(name = "waiver_reason")
    private String waiverReason;

    @Column(name = "waived_by")
    private UUID waivedBy;

    @Column(name = "waived_at")
    private LocalDateTime waivedAt;

    @Column(name = "pay_missing", nullable = false)
    private boolean payMissing;

    @Column(name = "notice_calculated_at")
    private LocalDateTime noticeCalculatedAt;

    @Column(name = "escalated_at")
    private LocalDateTime escalatedAt;

    @Column(name = "withdrawal_status", nullable = false, length = 20)
    @Builder.Default
    private String withdrawalStatus = WD_NONE;

    @Column(name = "withdrawal_reason")
    private String withdrawalReason;

    @Column(name = "withdrawal_requested_at")
    private LocalDateTime withdrawalRequestedAt;

    @Column(name = "withdrawal_manager_comment")
    private String withdrawalManagerComment;

    @Column(name = "withdrawal_hr_comment")
    private String withdrawalHrComment;

    @Column(name = "closed_at")
    private LocalDateTime closedAt;

    @Column(name = "exited_at")
    private LocalDateTime exitedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Version
    private long version;

    /** True while the case still occupies the employee's single live-exit slot. */
    public boolean isActive() {
        return PENDING_MANAGER.equals(status) || UNDER_DISCUSSION.equals(status)
                || PENDING_HR.equals(status) || isApprovedPhase();
    }

    /** Approved by HR: serving notice, with or without clearance finished. */
    public boolean isApprovedPhase() {
        return APPROVED.equals(status) || CLEARANCE_COMPLETED.equals(status);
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
