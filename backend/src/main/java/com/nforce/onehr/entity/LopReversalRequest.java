package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One request to reverse part of an employee's LOP deduction in an already processed payroll cycle.
 * The original LOP days stay on the {@link Payslip}; they are copied here so the request still reads
 * correctly if the payslip is ever regenerated. PENDING → APPROVED | REJECTED, APPROVED → PROCESSED.
 */
@Entity
@Table(name = "lop_reversal_requests")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LopReversalRequest {
    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String PROCESSED = "PROCESSED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "payslip_id", nullable = false)
    private UUID payslipId;

    @Column(name = "payroll_run_id", nullable = false)
    private UUID payrollRunId;

    @Column(name = "employee_id", nullable = false)
    private UUID employeeId;

    @Column(name = "payroll_month", nullable = false)
    private LocalDate payrollMonth;

    @Column(name = "original_lop_days", nullable = false)
    private BigDecimal originalLopDays;

    @Column(name = "reversal_days", nullable = false)
    private BigDecimal reversalDays;

    @Column(name = "per_day_amount", nullable = false)
    private BigDecimal perDayAmount;

    @Column(name = "reversal_amount", nullable = false)
    private BigDecimal reversalAmount;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = PENDING;

    @Column(name = "requested_by", nullable = false)
    private UUID requestedBy;

    @Column(name = "requested_at", nullable = false)
    private LocalDateTime requestedAt;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    @Column(name = "decision_comments", columnDefinition = "TEXT")
    private String decisionComments;

    @Column(name = "processed_by")
    private UUID processedBy;

    @Column(name = "processed_at")
    private LocalDateTime processedAt;

    @Column(name = "processing_comments", columnDefinition = "TEXT")
    private String processingComments;

    @PrePersist
    protected void onCreate() {
        if (requestedAt == null) requestedAt = LocalDateTime.now();
    }
}
