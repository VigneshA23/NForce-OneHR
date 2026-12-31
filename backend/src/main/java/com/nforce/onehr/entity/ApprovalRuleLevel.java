package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

/**
 * LV-12: one level of a Workflow Studio LEAVE rule (V332): who approves at that level and how long they have
 * before the request moves on to the next level (no SLA = no escalation).
 */
@Entity
@Table(name = "approval_rule_levels")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ApprovalRuleLevel {

    /** The requester's reporting manager when the request is made. */
    public static final String REPORTING_MANAGER = "REPORTING_MANAGER";
    /** The reporting manager's own reporting manager. */
    public static final String SKIP_LEVEL_MANAGER = "SKIP_LEVEL_MANAGER";
    /** Anyone holding leave:APPROVE:ALL. */
    public static final String HR = "HR";
    /** A named user (who must hold leave:APPROVE:TEAM). */
    public static final String USER = "USER";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "rule_id", nullable = false)
    private UUID ruleId;

    @Column(name = "level_no", nullable = false)
    private int levelNo;

    @Column(name = "approver_type", nullable = false, length = 20)
    private String approverType;

    @Column(name = "approver_user_id")
    private UUID approverUserId;

    @Column(name = "sla_hours")
    private Integer slaHours;
}
