package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/** PRK-02 — progress of one of a run's six input steps (one row per run and step, created on first change). */
@Entity
@Table(name = "payroll_run_steps")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PayrollRunStep {

    public static final String NOT_STARTED = "NOT_STARTED";
    public static final String IN_PROGRESS = "IN_PROGRESS";
    public static final String COMPLETED = "COMPLETED";

    public static final String LEAVE_ATTENDANCE = "LEAVE_ATTENDANCE";
    public static final String JOINERS_EXITS = "JOINERS_EXITS";
    public static final String BONUS_REVISIONS_OT = "BONUS_REVISIONS_OT";
    public static final String REIMBURSEMENT_ADHOC = "REIMBURSEMENT_ADHOC";
    public static final String HOLDS_ARREARS = "HOLDS_ARREARS";
    public static final String OVERRIDE = "OVERRIDE";

    /** The steps in the order the Run Payroll panel shows them. */
    public static final java.util.List<String> KEYS = java.util.List.of(
            LEAVE_ATTENDANCE, JOINERS_EXITS, BONUS_REVISIONS_OT, REIMBURSEMENT_ADHOC, HOLDS_ARREARS, OVERRIDE);

    public static final java.util.Map<String, String> LABELS = java.util.Map.of(
            LEAVE_ATTENDANCE, "Leave, Attendance & Payable Units",
            JOINERS_EXITS, "New Joinees & Exits",
            BONUS_REVISIONS_OT, "Bonus, Salary Revisions & Overtime",
            REIMBURSEMENT_ADHOC, "Reimbursement, Adhoc Payment, Deduction",
            HOLDS_ARREARS, "Salaries on Hold & Arrears",
            OVERRIDE, "Override (PT, ESI, PF, TDS, LWF)");

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "payroll_run_id", nullable = false)
    private UUID payrollRunId;

    @Column(name = "step_key", nullable = false, length = 30)
    private String stepKey;

    @Column(nullable = false, length = 15)
    @Builder.Default
    private String status = NOT_STARTED;

    @Column(name = "last_changed_at")
    private LocalDateTime lastChangedAt;

    @Column(name = "last_changed_by")
    private UUID lastChangedBy;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "completed_by")
    private UUID completedBy;
}
