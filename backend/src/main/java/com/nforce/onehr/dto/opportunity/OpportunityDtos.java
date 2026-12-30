package com.nforce.onehr.dto.opportunity;

import com.nforce.onehr.entity.OpportunityStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** US-A10/A11/A12 shapes: internal opportunities, interest and assigning. */
public final class OpportunityDtos {

    private OpportunityDtos() {}

    public record OpportunityRequest(@NotBlank String title, @NotNull @Min(1) Integer durationWeeks,
                                     @NotEmpty Set<UUID> requiredSkillIds,
                                     @NotNull @Min(1) @Max(100) Integer positions) {}

    public record OpportunityResponse(UUID id, String title, int durationWeeks, OpportunityStatus status,
                                      List<String> requiredSkills, String postedBy, Instant createdAt,
                                      long interestCount, boolean interested,
                                      int positions, List<String> assignedEmployees, boolean postedByMe,
                                      /* the same skills in the skill master list, for those that are linked to it */
                                      List<UUID> requiredSkillMasterIds,
                                      /* set when assigning would take the employee over 100%: nothing was saved, resubmit with confirm */
                                      String warning) {}

    public record InterestResponse(UUID employeeId, String employeeName, Instant expressedAt) {}

    /** A benched employee who can be assigned, whether or not they asked to be. */
    public record CandidateResponse(UUID employeeId, String employeeName, boolean interested) {}

    public record AssignOpportunityRequest(@NotNull UUID employeeId, @NotNull UUID projectId,
                                          @NotNull @Min(1) @Max(100) Integer capacityPercent,
                                          @NotNull LocalDate startDate, @NotNull LocalDate endDate,
                                          /* true to assign even though it takes the employee over 100% */
                                          boolean confirm) {}
}
