package com.nforce.onehr.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * LV-08: one cancellation of an approved leave request. {@code status} PENDING / APPROVED / REJECTED / WITHDRAWN;
 * {@code payrollFlag} ARREARS / REVIEW / NO_PAY_CHANGE when the dates were in a payroll run past draft.
 */
public record LeaveCancellationDto(UUID id, UUID leaveRequestId, LocalDate cancelFrom, LocalDate cancelTo, BigDecimal days,
                                   String status, boolean autoApproved, boolean byHr, String reason,
                                   String requestedByName, LocalDateTime requestedAt, String decidedByName,
                                   LocalDateTime decidedAt, String decisionReason, String payrollFlag, String payrollNote) {}
