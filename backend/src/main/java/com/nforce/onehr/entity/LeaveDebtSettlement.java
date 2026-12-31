package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * V365: HR's decision on a leave debt in one payroll run — days of one leave type and leave year taken in advance whose
 * credits will never arrive (a paused credit, a smaller plan, a removed type). {@link #MARK_LOP}: the days become loss of
 * pay in that run; {@link #WAIVE}: the organisation absorbs them. Either way the balance gets the days back when the run
 * is locked ({@code appliedAt}) and loses them again if it is unlocked. Kept apart from the run's review items, which
 * Process Payroll rebuilds.
 */
@Entity
@Table(name = "leave_debt_settlements")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LeaveDebtSettlement {

    public static final String MARK_LOP = "MARK_LOP";
    public static final String WAIVE = "WAIVE";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "payroll_run_id", nullable = false)
    private UUID payrollRunId;

    @Column(name = "employee_user_id", nullable = false)
    private UUID employeeUserId;

    @Column(name = "leave_type_id", nullable = false)
    private UUID leaveTypeId;

    @Column(nullable = false)
    private Integer year;

    @Column(nullable = false)
    private BigDecimal days;

    @Column(nullable = false, length = 10)
    private String decision;

    @Column(columnDefinition = "TEXT")
    private String comment;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_at", nullable = false)
    private LocalDateTime decidedAt;

    @Column(name = "applied_at")
    private LocalDateTime appliedAt;
}
