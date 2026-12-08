package com.nforce.onehr.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** LV-12: handing leave approvals to someone else for a date range. */
public final class ApprovalDelegationDtos {

    private ApprovalDelegationDtos() {}

    /** Hand my leave approvals to {@code delegateUserId} from {@code startDate} to {@code endDate} (inclusive). */
    public record CreateDelegationRequest(
            @NotNull(message = "Choose who approves for you") UUID delegateUserId,
            @NotNull(message = "Start date is required") LocalDate startDate,
            @NotNull(message = "End date is required") LocalDate endDate,
            @Size(max = 300, message = "Reason must be 300 characters or fewer") String reason) {}

    /**
     * A delegation I gave ({@code given} = true) or received. {@code status}: ACTIVE (today is in the range) or
     * UPCOMING.
     */
    public record DelegationDto(UUID id, UUID delegatorUserId, String delegatorName, UUID delegateUserId,
                                String delegateName, LocalDate startDate, LocalDate endDate, String reason,
                                String status, boolean given, Instant createdAt) {}

    /** Current and upcoming delegations given and received, and who I may hand approvals to. */
    public record MyDelegations(List<DelegationDto> given, List<DelegationDto> received, List<Candidate> candidates) {}

    /** Someone who can approve leave (leave:APPROVE:TEAM) and so can be a delegate. */
    public record Candidate(UUID userId, String name, String employeeCode) {}
}
