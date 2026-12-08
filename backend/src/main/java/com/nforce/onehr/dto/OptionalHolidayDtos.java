package com.nforce.onehr.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** LV-14: optional (restricted) holidays. */
public final class OptionalHolidayDtos {

    private OptionalHolidayDtos() {}

    /** A location's allowance: up to {@code perYear} optional holidays per employee per year, with or without approval. */
    public record Settings(UUID locationId, String locationName, int perYear, boolean needsApproval, int upcomingOptionalHolidays) {}

    public record SettingsRequest(
            @NotNull(message = "The number of optional holidays per year is required")
            @Min(value = 0, message = "Optional holidays per year can't be negative")
            @Max(value = 366, message = "Optional holidays per year can be at most 366") Integer perYear,
            @NotNull(message = "Say whether optional holidays need manager approval") Boolean needsApproval) {}

    /** One employee's optional holidays: their location's allowance, how much of it each year is used, and the choices. */
    public record Options(UUID locationId, String locationName, int perYear, boolean needsApproval,
                          List<YearUse> years, List<Choice> holidays) {}

    /** {@code taken}: approved; {@code pending}: waiting for approval. Both count against {@code allowed}. */
    /** {@code year}: the leave year (its start year); {@code label}: "2026" or "FY 2026-27" (YE-06). */
    public record YearUse(int year, int allowed, int taken, int pending, String label) {
        public YearUse(int year, int allowed, int taken, int pending) {
            this(year, allowed, taken, pending, String.valueOf(year));
        }

        @com.fasterxml.jackson.annotation.JsonProperty("left")
        public int left() {
            return Math.max(0, allowed - taken - pending);
        }
    }

    /**
     * An optional holiday and where the employee stands with it: AVAILABLE, PENDING, TAKEN, PAST (gone without being
     * taken), WEEKLY_OFF (falls on their weekly off) or ALLOWANCE_USED (none of that year's allowance left).
     */
    /** {@code leaveYear}: the leave year the holiday's date falls in (whose allowance it uses). */
    public record Choice(UUID holidayId, String name, LocalDate date, String status, UUID requestId, Integer leaveYear) {
        public Choice(UUID holidayId, String name, LocalDate date, String status, UUID requestId) {
            this(holidayId, name, date, status, requestId, date == null ? null : date.getYear());
        }
    }

    public static final String AVAILABLE = "AVAILABLE";
    public static final String PENDING = "PENDING";
    public static final String TAKEN = "TAKEN";
    public static final String PAST = "PAST";
    public static final String WEEKLY_OFF = "WEEKLY_OFF";
    public static final String ALLOWANCE_USED = "ALLOWANCE_USED";
}
