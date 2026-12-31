package com.nforce.onehr.dto;

import java.time.Instant;

/**
 * LV-12: one level of a leave request's approval chain, as shown to the employee and approvers.
 *
 * @param approverLabel "Reporting manager", "Skip-level manager", "HR" or "Named user"
 * @param approverName  who that is (null for HR, or when nobody fits — then {@code note} says why)
 * @param status        WAITING, PENDING (its turn), APPROVED, REJECTED, ESCALATED, SKIPPED or CLOSED
 * @param dueAt         when a PENDING level's SLA runs out (null = no SLA)
 * @param onBehalfOfName set when a delegate acted: whose approval it was
 */
public record LeaveApprovalStepDto(int level, String approverType, String approverLabel, String approverName,
                                   String status, Integer slaHours, Instant activatedAt, Instant dueAt,
                                   String actedByName, Instant actedAt, String onBehalfOfName, String note) {}
