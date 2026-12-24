package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * LV-12: one level of a leave request's approval chain (V332) — copied from the matching Workflow Studio rule when
 * the request is made, so later rule edits never change a request in flight.
 * <p>
 * WAITING (a later level) → PENDING (the level whose turn it is; due by {@code dueAt} when it has an SLA) →
 * APPROVED / REJECTED, ESCALATED (its SLA passed: the next level took over), SKIPPED (nobody to ask at that level,
 * e.g. no skip-level manager) or CLOSED (the request was withdrawn or rejected at another level).
 */
@Entity
@Table(name = "leave_request_approvals")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LeaveRequestApproval {

    public static final String WAITING = "WAITING";
    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String ESCALATED = "ESCALATED";
    public static final String SKIPPED = "SKIPPED";
    public static final String CLOSED = "CLOSED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "leave_request_id", nullable = false)
    private UUID leaveRequestId;

    @Column(name = "level_no", nullable = false)
    private int levelNo;

    @Column(name = "approver_type", nullable = false, length = 20)
    private String approverType;

    @Column(name = "approver_user_id")
    private UUID approverUserId;

    @Column(name = "sla_hours")
    private Integer slaHours;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "activated_at")
    private Instant activatedAt;

    @Column(name = "due_at")
    private Instant dueAt;

    @Column(name = "acted_by")
    private UUID actedBy;

    @Column(name = "acted_at")
    private Instant actedAt;

    @Column(name = "on_behalf_of")
    private UUID onBehalfOf;

    @Column(length = 300)
    private String note;
}
