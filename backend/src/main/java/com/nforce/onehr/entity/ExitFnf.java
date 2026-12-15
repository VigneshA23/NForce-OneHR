package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** US-E11: the totals of one exit's Full and Final settlement. The lines live in {@link ExitSettlementLine}. */
@Entity
@Table(name = "exit_fnf")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitFnf {
    public static final String DRAFT = "DRAFT";
    public static final String FINALIZED = "FINALIZED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "case_id", nullable = false, unique = true)
    private UUID caseId;

    @Column(nullable = false, length = 12)
    @Builder.Default
    private String status = DRAFT;

    @Column(name = "total_earnings", nullable = false, precision = 14, scale = 2)
    @Builder.Default
    private BigDecimal totalEarnings = BigDecimal.ZERO;

    @Column(name = "total_deductions", nullable = false, precision = 14, scale = 2)
    @Builder.Default
    private BigDecimal totalDeductions = BigDecimal.ZERO;

    @Column(name = "net_amount", nullable = false, precision = 14, scale = 2)
    @Builder.Default
    private BigDecimal netAmount = BigDecimal.ZERO;

    @Column(name = "payment_date")
    private LocalDate paymentDate;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @Column(name = "calculated_at")
    private LocalDateTime calculatedAt;

    @Column(name = "finalized_by")
    private UUID finalizedBy;

    @Column(name = "finalized_at")
    private LocalDateTime finalizedAt;

    /** PRK-04: the payroll run this finalised settlement was added to; null until a Process Payroll picks it up. */
    @Column(name = "payroll_run_id")
    private UUID payrollRunId;

    @Column(name = "reopen_count", nullable = false)
    private int reopenCount;

    @Column(name = "reopen_reason", columnDefinition = "TEXT")
    private String reopenReason;

    @Column(name = "reopened_by")
    private UUID reopenedBy;

    @Column(name = "reopened_at")
    private LocalDateTime reopenedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public boolean isFinalized() {
        return FINALIZED.equals(status);
    }

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
