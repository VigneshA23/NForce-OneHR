package com.nforce.onehr.dto.attendance;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * WFH-03: one Work From Home request for a date range. The server works out the working days in the
 * range (week-offs and holidays are skipped), checks the policy across all of them, and records one
 * row per day so each date still shows individually on the team calendar.
 */
public final class WfhRangeDtos {

    private WfhRangeDtos() {}

    /**
     * {@code mode} applies to every day; {@code firstDayMode} / {@code lastDayMode} override it for the first
     * and last date of the range (a half day at either end). All are FULL_DAY, FIRST_HALF or SECOND_HALF.
     */
    public record RangeRequest(@NotNull LocalDate fromDate, @NotNull LocalDate toDate, String mode, String firstDayMode,
                               String lastDayMode, @NotBlank @Size(max = 2000) String reason, UUID managerUserId,
                               UUID notifyUserId, @Size(max = 1000) String overLimitJustification) {}

    /** One working day of the request and how much of it counts (1 for a full day, 0.5 for a half). */
    public record Day(LocalDate date, String mode, BigDecimal fraction) {}

    /** A date in the range that was left out, and why (HOLIDAY or NON_WORKING for a week-off or leave). */
    public record Skipped(LocalDate date, String reason) {}

    /**
     * What a request would do, without saving it. {@code error} is set when the request cannot be made
     * (it would break a rule), so a form can show the reason as the dates change; when it is null the
     * request can be submitted, with a justification if {@code requiresJustification}.
     */
    public record Preview(List<Day> days, List<Skipped> skipped, BigDecimal totalDays, String error, boolean overLimit,
                          List<String> overLimitReasons, boolean requiresJustification, boolean autoApproved) {}

    /** The saved request: one row per working day, sharing {@code groupId}. */
    public record Result(UUID groupId, List<AttendanceRequestResponse> requests, List<Skipped> skipped, boolean autoApproved) {}

    /**
     * The manager's decision on a range: the days in {@code approvedRequestIds} are approved and every other
     * pending day is rejected, so all days, some days or none can be approved. A reason is required when any
     * day is rejected.
     */
    public record Decision(@NotNull List<UUID> approvedRequestIds, @Size(max = 1000) String comment) {}

    /** What the decision did: how many days were approved and rejected, and the days as they now stand. */
    public record DecisionResult(UUID groupId, int approved, int rejected, List<AttendanceRequestResponse> requests) {}
}
