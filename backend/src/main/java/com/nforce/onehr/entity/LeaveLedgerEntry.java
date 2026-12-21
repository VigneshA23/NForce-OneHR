package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * LV-11: one movement of a yearly paid-leave balance (V331), append-only. The entries of a balance row sum to what
 * it holds (credited − used + carried forward left), less the days that left a closed year.
 */
@Entity
@Table(name = "leave_ledger_entries")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LeaveLedgerEntry {

    public static final String OPENING = "OPENING";
    public static final String ACCRUAL = "ACCRUAL";
    public static final String AVAILED = "AVAILED";
    public static final String CANCELLED = "CANCELLED";
    public static final String PENALTY = "PENALTY";
    public static final String CARRY_FORWARD = "CARRY_FORWARD";
    public static final String LAPSE = "LAPSE";
    public static final String ENCASHMENT = "ENCASHMENT";
    public static final String ADJUSTMENT = "ADJUSTMENT";
    /** V365: a leave debt settled in a locked payroll run (loss of pay or waived): the days come back to the balance. */
    public static final String DEBT_SETTLED = "DEBT_SETTLED";
    /** V371: approved leave whose dates moved to another leave year when the leave year changed (out of one, into the other). */
    public static final String YEAR_CHANGE = "YEAR_CHANGE";

    public static final String CURRENT = "CURRENT";
    public static final String CARRIED = "CARRIED_FORWARD";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "employee_user_id", nullable = false)
    private UUID employeeUserId;

    @Column(name = "leave_type_id", nullable = false)
    private UUID leaveTypeId;

    @Column(nullable = false)
    private Integer year;

    @Column(name = "entry_date", nullable = false)
    private LocalDate entryDate;

    @Column(name = "entry_type", nullable = false, length = 14)
    private String entryType;

    @Column(nullable = false, length = 15)
    @Builder.Default
    private String bucket = CURRENT;

    /** Signed: positive adds to the balance. */
    @Column(nullable = false)
    private BigDecimal days;

    @Column(name = "source_type", length = 20)
    private String sourceType;

    @Column(name = "source_id")
    private UUID sourceId;

    @Column(columnDefinition = "TEXT")
    private String note;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
