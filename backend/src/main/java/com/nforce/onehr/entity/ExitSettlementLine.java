package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A line an exit hands to Final Settlement. US-E06 writes the {@link #NOTICE_RECOVERY} deduction (notice buyout /
 * shortfall recovery); at most one per case and type.
 */
@Entity
@Table(name = "exit_settlement_lines")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitSettlementLine {
    public static final String NOTICE_RECOVERY = "NOTICE_RECOVERY";
    public static final String CLEARANCE_DUES = "CLEARANCE_DUES";
    public static final String ASSET_RECOVERY = "ASSET_RECOVERY";
    public static final String DEDUCTION = "DEDUCTION";
    public static final String EARNING = "EARNING";
    // US-E11 lines. SALARY..BONUS are earnings; PF, PT, TDS, LOAN are deductions; MANUAL_* are added by HR.
    public static final String SALARY = "SALARY";
    public static final String LEAVE_ENCASHMENT = "LEAVE_ENCASHMENT";
    /** V365: a deduction for leave taken beyond the entitlement (a negative leave balance at exit). */
    public static final String LEAVE_RECOVERY = "LEAVE_RECOVERY";
    public static final String GRATUITY = "GRATUITY";
    public static final String REIMBURSEMENT = "REIMBURSEMENT";
    public static final String BONUS = "BONUS";
    public static final String STATUTORY = "STATUTORY";
    public static final String TDS = "TDS";
    public static final String LOAN = "LOAN";
    public static final String MANUAL = "MANUAL";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "case_id", nullable = false)
    private UUID caseId;

    @Column(name = "line_type", nullable = false, length = 30)
    private String lineType;

    /** Distinguishes several lines of one type (one per clearance task or asset); null for single-line types. */
    @Column(name = "ref_id", length = 64)
    private String refId;

    @Column(nullable = false, length = 10)
    @Builder.Default
    private String direction = DEDUCTION;

    @Column(nullable = false, length = 300)
    private String description;

    @Column(nullable = false)
    private BigDecimal amount;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() { createdAt = updatedAt = LocalDateTime.now(); }

    @PreUpdate
    protected void onUpdate() { updatedAt = LocalDateTime.now(); }
}
