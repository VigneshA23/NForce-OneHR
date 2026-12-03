package com.nforce.onehr.dto.attendance;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * WFH-01: the Work From Home policy as HR edits it. A blank (null) limit means unlimited; limits
 * are in days and a half day counts 0.5, so they must be a multiple of 0.5.
 */
@Data
public class WfhPolicyDto {

    private UUID id;

    @NotBlank(message = "Policy name is required")
    @Size(max = 150, message = "Policy name is too long")
    private String name;

    @DecimalMin(value = "0", message = "Weekly limit cannot be negative")
    private BigDecimal limitPerWeek;
    @DecimalMin(value = "0", message = "Monthly limit cannot be negative")
    private BigDecimal limitPerMonth;
    @DecimalMin(value = "0", message = "Yearly limit cannot be negative")
    private BigDecimal limitPerYear;

    @Min(value = 0, message = "Notice days cannot be negative")
    @Max(value = 365, message = "Notice cannot exceed 365 days")
    private int noticeDays;

    @Pattern(regexp = "CALENDAR|WORKING", message = "Notice days must be CALENDAR or WORKING")
    private String noticeDayType = "CALENDAR";

    @Min(value = 0, message = "Back-dated window cannot be negative")
    @Max(value = 365, message = "Back-dated window cannot exceed 365 days")
    private int backDatedDays;

    /** Any of FULL_DAY, FIRST_HALF, SECOND_HALF; at least one. */
    private List<String> allowedModes = List.of("FULL_DAY", "FIRST_HALF", "SECOND_HALF");

    @Pattern(regexp = "MANAGER_APPROVAL|AUTO_APPROVE|AUTO_APPROVE_WITHIN_LIMITS", message = "Unknown approval mode")
    private String approvalMode = "MANAGER_APPROVAL";

    /** MONDAY ... SUNDAY. */
    private List<String> restrictedWeekdays = List.of();
    private boolean restrictDayBeforeHoliday;
    private boolean restrictDayAfterHoliday;

    @Pattern(regexp = "BLOCK|ALLOW_WITH_JUSTIFICATION", message = "Unknown over-limit behaviour")
    private String overLimitBehaviour = "BLOCK";

    /** WFH-07: Partial Day minutes per month. Blank (null) means unlimited. */
    @Min(value = 0, message = "Partial Day minutes cannot be negative")
    @Max(value = 44640, message = "Partial Day minutes cannot exceed a month")
    private Integer partialDayMonthlyMinutes = 120;

    /** Any of LATE_ARRIVE, INTERVENING_TIMEOFF, LEAVING_EARLY; at least one. */
    private List<String> partialDayAllowedModes = List.of("LATE_ARRIVE", "INTERVENING_TIMEOFF", "LEAVING_EARLY");

    @Min(value = 0, message = "Partial Day notice cannot be negative")
    @Max(value = 365, message = "Partial Day notice cannot exceed 365 days")
    private int partialDayNoticeDays;

    private boolean defaultPolicy;
    private LocalDateTime updatedAt;
    /** WFH-02: how many employees are on this policy today. Read-only: ignored when saving. */
    private Long employeeCount;
}
