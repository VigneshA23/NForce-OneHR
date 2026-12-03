package com.nforce.onehr.dto.wfh;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** WFH-06: blackout dates. */
public final class WfhBlackoutDtos {

    private WfhBlackoutDtos() {}

    /** One blackout as HR sees it. {@code flaggedCount} is the approved or pending future WFH days it affects. */
    public record Blackout(UUID id, LocalDate startDate, LocalDate endDate, String reason, String scopeType, UUID scopeId,
                           String scopeName, int flaggedCount, LocalDateTime updatedAt) {}

    public record Save(@NotNull LocalDate startDate, @NotNull LocalDate endDate, @NotBlank @Size(max = 500) String reason,
                       @NotBlank String scopeType, UUID scopeId) {}

    /** A blackout that applies to the caller, for the request form. */
    public record Window(UUID id, LocalDate startDate, LocalDate endDate, String reason, String scopeType, String scopeName) {}

    /** A request that was approved (or is pending) for a date that later became a blackout. */
    public record Flagged(UUID requestId, UUID employeeUserId, String employeeName, LocalDate date, String mode, String status,
                          UUID blackoutId, String reason, String scopeName) {}
}
