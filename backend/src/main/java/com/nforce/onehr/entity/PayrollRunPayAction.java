package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * PRK-04 — how one joiner / leaver is paid in a run. No row means the default, {@link #PAY}. Applied at the next
 * Process Payroll: {@link #HOLD} places a payout hold, {@link #ARREARS_NEXT} pays nothing this month and creates arrears
 * for the next run.
 */
@Entity
@Table(name = "payroll_run_pay_actions")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PayrollRunPayAction {

    public static final String PAY = "PAY";
    public static final String HOLD = "HOLD";
    public static final String ARREARS_NEXT = "ARREARS_NEXT";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "payroll_run_id", nullable = false)
    private UUID payrollRunId;

    @Column(name = "employee_id", nullable = false)
    private UUID employeeId;

    @Column(name = "pay_action", nullable = false, length = 20)
    private String payAction;

    @Column(columnDefinition = "TEXT")
    private String comment;

    @Column(name = "salary_hold_id")
    private UUID salaryHoldId;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist @PreUpdate
    protected void touch() {
        updatedAt = LocalDateTime.now();
    }
}
