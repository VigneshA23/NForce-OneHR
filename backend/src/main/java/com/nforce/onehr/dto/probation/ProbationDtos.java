package com.nforce.onehr.dto.probation;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Request / response shapes of the probation module (/api/probation). */
public final class ProbationDtos {
    private ProbationDtos() {}

    public record SettingsDto(boolean enabled, int defaultMonths, Integer fullTimeMonths, Integer partTimeMonths,
                              Integer contractMonths, Integer internMonths, int reminderDaysBefore, int maxExtensions,
                              boolean autoConfirm) {}

    public record UpdateSettingsRequest(
            boolean enabled,
            @Min(0) @Max(24) int defaultMonths,
            @Min(0) @Max(24) Integer fullTimeMonths,
            @Min(0) @Max(24) Integer partTimeMonths,
            @Min(0) @Max(24) Integer contractMonths,
            @Min(0) @Max(24) Integer internMonths,
            @Min(0) @Max(90) int reminderDaysBefore,
            @Min(0) @Max(10) int maxExtensions,
            boolean autoConfirm) {}

    /** The default end date for a new joiner; null when the policy gives no probation. */
    public record DefaultEndDate(LocalDate probationEndDate, int months, boolean enabled) {}

    /** One employee's probation as HR sees it. status: see ProbationService.Status. */
    public record ProbationRow(UUID userId, String employeeCode, String fullName, String departmentName,
                               String designationName, String employmentType, String managerName,
                               LocalDate joiningDate, LocalDate probationEndDate, LocalDate confirmationDate,
                               int extensionCount, String status, Integer daysRemaining) {}

    public record Stats(long onProbation, long endingSoon, long overdue, long confirmedLast30Days, long notSet) {}

    public record ListResponse(List<ProbationRow> rows, Stats stats) {}

    public record EventDto(UUID id, String event, LocalDate oldEndDate, LocalDate newEndDate,
                           LocalDate confirmationDate, String note, String actorName, LocalDateTime createdAt) {}

    public record Detail(ProbationRow probation, int maxExtensions, List<EventDto> history) {}

    /** Set or revise the end date; null probationEndDate removes probation (employee not on probation). */
    public record SetRequest(LocalDate probationEndDate, @Size(max = 500) String note) {}

    public record ExtendRequest(@NotNull LocalDate newEndDate, @NotNull @Size(min = 1, max = 500) String reason) {}

    public record ConfirmRequest(@NotNull LocalDate confirmationDate, @Size(max = 500) String note) {}
}
