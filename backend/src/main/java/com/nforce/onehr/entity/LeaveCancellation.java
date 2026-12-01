package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * LV-08: the cancellation of an approved leave request, all of it or the days at its start or end (V329).
 * PENDING while the manager decides (the request stays APPROVED meanwhile), then APPROVED (applied: the days are
 * given back and the request shortened or CANCELLED), REJECTED, or WITHDRAWN by the employee.
 */
@Entity
@Table(name = "leave_cancellations")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LeaveCancellation {

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String WITHDRAWN = "WITHDRAWN";

    /** Unpaid leave in an approved / disbursed payroll run: arrears raised for the next run. */
    public static final String PAYROLL_ARREARS = "ARREARS";
    /** The payroll run covering the dates is submitted: roll it back and regenerate. */
    public static final String PAYROLL_REVIEW = "REVIEW";
    /** Paid leave in a locked run: the balance is restored, pay was not affected. */
    public static final String PAYROLL_NO_PAY_CHANGE = "NO_PAY_CHANGE";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "leave_request_id", nullable = false)
    private UUID leaveRequestId;

    @Column(name = "cancel_from", nullable = false)
    private LocalDate cancelFrom;

    @Column(name = "cancel_to", nullable = false)
    private LocalDate cancelTo;

    /** Days given back once applied; the days the cancelled dates hold while PENDING. */
    @Column(nullable = false)
    @Builder.Default
    private BigDecimal days = BigDecimal.ZERO;

    @Column(nullable = false, length = 10)
    @Builder.Default
    private String status = PENDING;

    @Column(name = "auto_approved", nullable = false)
    @Builder.Default
    private boolean autoApproved = false;

    @Column(name = "by_hr", nullable = false)
    @Builder.Default
    private boolean byHr = false;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Column(name = "requested_by", nullable = false)
    private UUID requestedBy;

    @Column(name = "requested_at", nullable = false)
    private LocalDateTime requestedAt;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    @Column(name = "decision_reason", columnDefinition = "TEXT")
    private String decisionReason;

    /** ARREARS, REVIEW or NO_PAY_CHANGE when the dates fall in a payroll run that is no longer a draft; null otherwise. */
    @Column(name = "payroll_flag", length = 14)
    private String payrollFlag;

    @Column(name = "payroll_note", columnDefinition = "TEXT")
    private String payrollNote;

    @Column(name = "arrears_id")
    private UUID arrearsId;

    @PrePersist
    protected void onCreate() {
        if (requestedAt == null) requestedAt = LocalDateTime.now();
    }
}
