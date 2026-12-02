package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** One line of an exit's clearance checklist (US-E08): owner, due date, status and remarks. */
@Entity
@Table(name = "exit_clearance_tasks")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitClearanceTask {
    public static final String PENDING = "PENDING";
    public static final String CLEARED = "CLEARED";
    public static final String DUES_FOUND = "DUES_FOUND";
    public static final String CANCELLED = "CANCELLED";

    /** Auto-completed when the employee submits the exit interview (US-E10). */
    public static final String KEY_EXIT_INTERVIEW = "EXIT_INTERVIEW";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "case_id", nullable = false)
    private UUID caseId;

    @Column(nullable = false, length = 40)
    private String department;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = PENDING;

    /** The person the task was assigned to when it was created; any owner of the department can act on it. */
    @Column(name = "owner_user_id")
    private UUID ownerUserId;

    @Column(name = "due_date")
    private LocalDate dueDate;

    private String remarks;

    @Column(name = "dues_amount")
    private BigDecimal duesAmount;

    /** IT / Admin tasks that cannot be cleared while an asset of the employee is still pending (US-E09). */
    @Column(name = "tracks_assets", nullable = false)
    private boolean tracksAssets;

    @Column(name = "auto_key", length = 30)
    private String autoKey;

    @Column(name = "last_reminded_on")
    private LocalDate lastRemindedOn;

    @Column(name = "cleared_by")
    private UUID clearedBy;

    @Column(name = "cleared_at")
    private LocalDateTime clearedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
