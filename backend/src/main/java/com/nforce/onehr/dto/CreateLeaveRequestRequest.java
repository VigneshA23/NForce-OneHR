package com.nforce.onehr.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class CreateLeaveRequestRequest {
    @NotBlank
    private String leaveTypeCode;

    @NotNull
    private LocalDate startDate;

    @NotNull
    private LocalDate endDate;

    private boolean halfDay = false;

    /** Required when halfDay is true — FIRST_HALF or SECOND_HALF (see LeaveHalfDaySession). Null otherwise. */
    private String halfDaySession;

    /**
     * A multi-day request's first date: SECOND_HALF = leave starts in the afternoon (that date counts half a day);
     * FIRST_HALF or null = a full day. Not used with halfDay / hours / quarterDay.
     */
    private String startSession;

    /**
     * A multi-day request's last date: FIRST_HALF = back at work after the morning (that date counts half a day);
     * SECOND_HALF or null = a full day.
     */
    private String endSession;

    /** LV-02: hours of leave on a single day (hourly leave, when the plan allows it); null = a full or half day. */
    private BigDecimal hours;

    /** LV-13: a quarter of a day on a single date (0.25 day; offered where the type allows hourly leave). */
    private boolean quarterDay = false;

    @NotBlank
    private String reason;

    /**
     * Only for POST /requests/split (not enough balance of {@code leaveTypeCode}): the leave type of the second request,
     * which takes the days the balance doesn't cover (usually Unpaid Leave). Ignored elsewhere.
     */
    private String splitLeaveTypeCode;
}
