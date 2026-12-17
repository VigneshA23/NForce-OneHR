package com.nforce.onehr.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** LV-01: request/response shapes of the Leave Plan endpoints (Organization Masters > Leave). */
public final class LeavePlanDtos {

    private LeavePlanDtos() {}

    // ── Plans ──

    /** {@code employeeCount}: employees on the plan today (allocation, rule or default). */
    public record PlanSummary(UUID id, String name, String description, int leaveYearStartMonth, String status,
                              boolean orgDefault, Integer currentVersion, LocalDate currentVersionFrom,
                              int leaveTypeCount, long employeeCount, LocalDateTime updatedAt,
                              Proration proration, boolean cancellationAutoApprove) {}

    /**
     * LV-04: how the plan prorates a part-year entitlement. {@code method} MONTHS (whole months; with
     * {@code cutoffDay}, joining after it skips the joining month and leaving before it skips the exit month) or
     * CALENDAR_DAYS (the days served in those months); {@code rounding} NEAREST_HALF, DOWN_HALF, UP_HALF or NONE.
     * Null fields = the defaults (MONTHS, no cut-off, NEAREST_HALF).
     */
    public record Proration(
            @Pattern(regexp = "MONTHS|CALENDAR_DAYS") String method,
            @Min(1) @Max(31) Integer cutoffDay,
            @Pattern(regexp = "NEAREST_HALF|DOWN_HALF|UP_HALF|NONE") String rounding) {}

    /** PAST, CURRENT or SCHEDULED relative to today. */
    public record VersionSummary(UUID id, int version, LocalDate effectiveFrom, LocalDate effectiveTo, String status,
                                 String createdByName, LocalDateTime createdAt) {}

    public record PlanDetail(PlanSummary plan, List<VersionSummary> versions) {}

    /** One leave type inside a plan version. */
    public record TypeRuleDto(UUID leaveTypeId, String leaveTypeCode, String leaveTypeName, String classification,
                              String entitlementBasis, boolean leaveTypeActive, BigDecimal days, String creditFrequency,
                              boolean carryForwardEnabled, BigDecimal carryForwardMaxDays, Integer carryForwardExpiryMonths,
                              String carryForwardPriority, LeaveConfigDtos.EligibilityConfig eligibility, RuleLimits limits,
                              AccrualSettings accrual, YearEndSettings yearEnd) {}

    /**
     * LV-05: year-end settings of a regular paid type. {@code carryForwardMaxPercent}: carry at most this % of the
     * unused days (with the max days, the lower of both). {@code carryForwardExpiryMonth}/{@code Day}: carried days
     * expire on that date of the next year, instead of after N months. Encashment: days beyond the carry-forward are
     * paid, up to {@code encashMaxDays} (null = all), at days × monthly {@code encashBasis} (BASIC or BASIC_DA) ÷
     * {@code encashDivisor} (26 or 30); the rest lapses.
     */
    public record YearEndSettings(
            @DecimalMin("0") @DecimalMax("100") BigDecimal carryForwardMaxPercent,
            @Min(1) @Max(12) Integer carryForwardExpiryMonth,
            @Min(1) @Max(31) Integer carryForwardExpiryDay,
            boolean encashEnabled,
            @DecimalMin("0") @DecimalMax("999") BigDecimal encashMaxDays,
            @Pattern(regexp = "BASIC|BASIC_DA") String encashBasis,
            @Min(26) @Max(30) Integer encashDivisor) {

        /** No percent cap, no fixed expiry date, no encashment. */
        public static final YearEndSettings DEFAULTS = new YearEndSettings(null, null, null, false, null, "BASIC", 30);
    }

    /**
     * LV-03: when a period's days are credited — {@code timing} START (its first day) or END (once the period is
     * over) — and when they are withheld: more than {@code pauseLopOverDays} of loss of pay or more than
     * {@code pauseUnpaidOverDays} of approved unpaid leave in the period the credit depends on (the period itself
     * at END, the one before it at START). Null = never paused.
     */
    public record AccrualSettings(
            @Pattern(regexp = "START|END") String timing,
            @DecimalMin("0") @DecimalMax("366") BigDecimal pauseLopOverDays,
            @DecimalMin("0") @DecimalMax("366") BigDecimal pauseUnpaidOverDays) {

        /** Credited at the start of each period, never paused (how crediting worked before LV-03). */
        public static final AccrualSettings DEFAULTS = new AccrualSettings("START", null, null);
    }

    /**
     * LV-02: how a type may be requested under the plan. Null numbers = no limit. {@code entitlementMode}: QUOTA
     * (the days above), UNLIMITED (paid, nothing deducted) or EARNED_ONLY (nothing credited automatically).
     * {@code attachmentAllowedTypes}: file extensions out of pdf, doc, docx, jpg, jpeg, png, xls, xlsx, e.g. "pdf,jpg";
     * blank = any. {@code maxRequestsPerYear} and {@code attachmentMaxMb} are ignored (no yearly request cap; attachments
     * are always limited to 10 MB) and returned as null; they stay in the shape for older clients. {@code notNextToTypeIds}: leave
     * types that may not be taken directly before or after this one (only weekly offs/holidays in between).
     * LV-07 sandwich: {@code sandwichEnabled} counts weekly offs / holidays between leave days;
     * {@code sandwichAppliesTo} HOLIDAYS, WEEK_OFFS or BOTH; {@code sandwichMinDays} only when the leave covers at
     * least that many working days; {@code sandwichAcrossRequests} also between adjacent requests of the type.
     * LV-09 {@code backdateWindowDays}: leave may start up to this many days before it is applied for (null / 0 = not
     * back-dated). {@code negativeBalanceLimitDays} ("below zero up to"): the balance may go this far below zero by taking
     * the year's credits still to come in advance, so never past the year's quota (null / 0 = not at all; regular paid
     * quota types not credited all at once; at most the type's days).
     */
    public record RuleLimits(
            @Pattern(regexp = "QUOTA|UNLIMITED|EARNED_ONLY") String entitlementMode,
            @DecimalMin("0.5") @DecimalMax("366") BigDecimal minDaysPerRequest,
            @DecimalMin("0.5") @DecimalMax("366") BigDecimal maxDaysPerRequest,
            @Min(1) @Max(31) Integer maxRequestsPerMonth,
            @Min(1) @Max(366) Integer maxRequestsPerYear,
            @DecimalMin("0.5") @DecimalMax("366") BigDecimal maxConsecutiveDays,
            @Min(1) @Max(365) Integer noticeDays,
            @DecimalMin("0") @DecimalMax("366") BigDecimal noticeAppliesOverDays,
            Boolean allowHalfDay,
            boolean allowHourly,
            @DecimalMin("0.5") @DecimalMax("23.5") BigDecimal minHours,
            @DecimalMin("0") @DecimalMax("366") BigDecimal attachmentRequiredOverDays,
            @Size(max = 200) String attachmentAllowedTypes,
            @Min(1) @Max(10) Integer attachmentMaxMb,
            @Size(max = 100) List<UUID> notNextToTypeIds,
            boolean sandwichEnabled,
            @Pattern(regexp = "HOLIDAYS|WEEK_OFFS|BOTH") String sandwichAppliesTo,
            @DecimalMin("0.5") @DecimalMax("366") BigDecimal sandwichMinDays,
            boolean sandwichAcrossRequests,
            @Min(0) @Max(365) Integer backdateWindowDays,
            @DecimalMin("0") @DecimalMax("365") BigDecimal negativeBalanceLimitDays) {

        /** No limits: quota, half days allowed, no sandwich, nothing else. */
        public static final RuleLimits DEFAULTS = new RuleLimits("QUOTA", null, null, null, null, null, null, null,
                true, false, null, null, null, null, List.of());

        /** Without a sandwich rule (LV-02 shape). */
        public RuleLimits(String entitlementMode, BigDecimal minDaysPerRequest, BigDecimal maxDaysPerRequest,
                          Integer maxRequestsPerMonth, Integer maxRequestsPerYear, BigDecimal maxConsecutiveDays,
                          Integer noticeDays, BigDecimal noticeAppliesOverDays, Boolean allowHalfDay, boolean allowHourly,
                          BigDecimal minHours, BigDecimal attachmentRequiredOverDays, String attachmentAllowedTypes,
                          Integer attachmentMaxMb, List<UUID> notNextToTypeIds) {
            this(entitlementMode, minDaysPerRequest, maxDaysPerRequest, maxRequestsPerMonth, maxRequestsPerYear,
                    maxConsecutiveDays, noticeDays, noticeAppliesOverDays, allowHalfDay, allowHourly, minHours,
                    attachmentRequiredOverDays, attachmentAllowedTypes, attachmentMaxMb, notNextToTypeIds,
                    false, "BOTH", null, false, null);
        }

        /** Without a back-dated window (LV-07 shape). */
        public RuleLimits(String entitlementMode, BigDecimal minDaysPerRequest, BigDecimal maxDaysPerRequest,
                          Integer maxRequestsPerMonth, Integer maxRequestsPerYear, BigDecimal maxConsecutiveDays,
                          Integer noticeDays, BigDecimal noticeAppliesOverDays, Boolean allowHalfDay, boolean allowHourly,
                          BigDecimal minHours, BigDecimal attachmentRequiredOverDays, String attachmentAllowedTypes,
                          Integer attachmentMaxMb, List<UUID> notNextToTypeIds, boolean sandwichEnabled,
                          String sandwichAppliesTo, BigDecimal sandwichMinDays, boolean sandwichAcrossRequests) {
            this(entitlementMode, minDaysPerRequest, maxDaysPerRequest, maxRequestsPerMonth, maxRequestsPerYear,
                    maxConsecutiveDays, noticeDays, noticeAppliesOverDays, allowHalfDay, allowHourly, minHours,
                    attachmentRequiredOverDays, attachmentAllowedTypes, attachmentMaxMb, notNextToTypeIds,
                    sandwichEnabled, sandwichAppliesTo, sandwichMinDays, sandwichAcrossRequests, (Integer) null);
        }

        /** Without a negative balance limit (LV-09 shape). */
        public RuleLimits(String entitlementMode, BigDecimal minDaysPerRequest, BigDecimal maxDaysPerRequest,
                          Integer maxRequestsPerMonth, Integer maxRequestsPerYear, BigDecimal maxConsecutiveDays,
                          Integer noticeDays, BigDecimal noticeAppliesOverDays, Boolean allowHalfDay, boolean allowHourly,
                          BigDecimal minHours, BigDecimal attachmentRequiredOverDays, String attachmentAllowedTypes,
                          Integer attachmentMaxMb, List<UUID> notNextToTypeIds, boolean sandwichEnabled,
                          String sandwichAppliesTo, BigDecimal sandwichMinDays, boolean sandwichAcrossRequests,
                          Integer backdateWindowDays) {
            this(entitlementMode, minDaysPerRequest, maxDaysPerRequest, maxRequestsPerMonth, maxRequestsPerYear,
                    maxConsecutiveDays, noticeDays, noticeAppliesOverDays, allowHalfDay, allowHourly, minHours,
                    attachmentRequiredOverDays, attachmentAllowedTypes, attachmentMaxMb, notNextToTypeIds,
                    sandwichEnabled, sandwichAppliesTo, sandwichMinDays, sandwichAcrossRequests, backdateWindowDays, null);
        }
    }

    public record VersionDetail(UUID planId, String planName, VersionSummary version, List<TypeRuleDto> rules) {}

    /** One leave type's rules in a plan. {@code days} required for paid types, ignored for unpaid (unlimited). */
    public record TypeRuleRequest(
            @NotNull UUID leaveTypeId,
            @DecimalMin("0") @DecimalMax("999") BigDecimal days,
            @Pattern(regexp = "YEARLY|HALF_YEARLY|QUARTERLY|MONTHLY") String creditFrequency,
            boolean carryForwardEnabled,
            @DecimalMin("0") @DecimalMax("999") BigDecimal carryForwardMaxDays,
            @Min(1) @Max(24) Integer carryForwardExpiryMonths,
            @Pattern(regexp = "CARRY_FORWARD_FIRST|CURRENT_FIRST") String carryForwardPriority,
            @Valid LeaveConfigDtos.EligibilityConfig eligibility,
            @Valid RuleLimits limits,
            @Valid AccrualSettings accrual,
            @Valid YearEndSettings yearEnd) {

        /** Without LV-05 year-end settings (= {@link YearEndSettings#DEFAULTS}). */
        public TypeRuleRequest(UUID leaveTypeId, BigDecimal days, String creditFrequency, boolean carryForwardEnabled,
                               BigDecimal carryForwardMaxDays, Integer carryForwardExpiryMonths, String carryForwardPriority,
                               LeaveConfigDtos.EligibilityConfig eligibility, RuleLimits limits, AccrualSettings accrual) {
            this(leaveTypeId, days, creditFrequency, carryForwardEnabled, carryForwardMaxDays, carryForwardExpiryMonths,
                    carryForwardPriority, eligibility, limits, accrual, null);
        }

        /** Without LV-03 accrual settings (= {@link AccrualSettings#DEFAULTS}). */
        public TypeRuleRequest(UUID leaveTypeId, BigDecimal days, String creditFrequency, boolean carryForwardEnabled,
                               BigDecimal carryForwardMaxDays, Integer carryForwardExpiryMonths, String carryForwardPriority,
                               LeaveConfigDtos.EligibilityConfig eligibility, RuleLimits limits) {
            this(leaveTypeId, days, creditFrequency, carryForwardEnabled, carryForwardMaxDays, carryForwardExpiryMonths,
                    carryForwardPriority, eligibility, limits, null);
        }

        /** Without LV-02 limits (= {@link RuleLimits#DEFAULTS}). */
        public TypeRuleRequest(UUID leaveTypeId, BigDecimal days, String creditFrequency, boolean carryForwardEnabled,
                               BigDecimal carryForwardMaxDays, Integer carryForwardExpiryMonths, String carryForwardPriority,
                               LeaveConfigDtos.EligibilityConfig eligibility) {
            this(leaveTypeId, days, creditFrequency, carryForwardEnabled, carryForwardMaxDays, carryForwardExpiryMonths,
                    carryForwardPriority, eligibility, null);
        }
    }

    public record CreatePlanRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 500) String description,
            @Min(1) @Max(12) Integer leaveYearStartMonth,
            @NotNull @Size(max = 100) @Valid List<TypeRuleRequest> rules,
            @Valid Proration proration,
            Boolean cancellationAutoApprove) {

        public CreatePlanRequest(String name, String description, Integer leaveYearStartMonth, List<TypeRuleRequest> rules) {
            this(name, description, leaveYearStartMonth, rules, null, null);
        }

        public CreatePlanRequest(String name, String description, Integer leaveYearStartMonth, List<TypeRuleRequest> rules,
                                 Proration proration) {
            this(name, description, leaveYearStartMonth, rules, proration, null);
        }
    }

    /**
     * {@code proration} null = leave it as it is. LV-08 {@code cancellationAutoApprove}: employees' cancellations of
     * future approved leave are approved at once instead of going to the manager; null = leave it as it is.
     */
    public record UpdatePlanRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 500) String description,
            @Min(1) @Max(12) Integer leaveYearStartMonth,
            @Valid Proration proration,
            Boolean cancellationAutoApprove) {

        public UpdatePlanRequest(String name, String description, Integer leaveYearStartMonth) {
            this(name, description, leaveYearStartMonth, null, null);
        }

        public UpdatePlanRequest(String name, String description, Integer leaveYearStartMonth, Proration proration) {
            this(name, description, leaveYearStartMonth, proration, null);
        }
    }

    // ── Exit settlements (LV-04) ──

    /** One leave type's position for a leaver; {@code recoveryDays} > 0 = leave taken beyond the entitlement. */
    public record ExitSettlementDto(UUID employeeUserId, String employeeName, String employeeCode, LocalDate lastWorkingDay,
                                    UUID leaveTypeId, String leaveTypeName, int year, BigDecimal entitledDays,
                                    BigDecimal carriedForwardDays, BigDecimal usedDays, BigDecimal encashableDays,
                                    BigDecimal recoveryDays, LocalDateTime computedAt) {}

    /**
     * New rules from {@code effectiveFrom}; replaces the version starting that day if there is one.
     * {@code recreditCredited}: months already credited are re-credited at the new rules (otherwise only
     * months not credited yet follow them).
     */
    /**
     * Saving a plan's rules. {@code mode} UPDATE: the rules of {@code baseVersionId} are changed in place (its dates stay;
     * not for a past version). CREATE (or null): a new version from {@code effectiveFrom}, splitting the version it
     * starts in. {@code baseVersionId}: the version the rules on screen came from; what changed since it is carried into
     * later versions that still have its values. Null (older callers) = the version {@code effectiveFrom} falls in.
     */
    public record SaveVersionRequest(
            LocalDate effectiveFrom,
            @NotNull @Size(max = 100) @Valid List<TypeRuleRequest> rules,
            boolean recreditCredited,
            @Pattern(regexp = "UPDATE|CREATE") String mode,
            UUID baseVersionId) {

        /** A new version from {@code effectiveFrom} (no explicit base). */
        public SaveVersionRequest(LocalDate effectiveFrom, List<TypeRuleRequest> rules, boolean recreditCredited) {
            this(effectiveFrom, rules, recreditCredited, null, null);
        }
    }

    /**
     * What saving a version would do, shown before it is saved. {@code action} UPDATE / CREATE; {@code version}: the
     * version updated (null for a new one); [{@code effectiveFrom}, {@code effectiveTo}] the dates its rules govern.
     * {@code laterVersions}: what the change does to each later version. {@code employees}: on this plan in those dates;
     * {@code pendingLeave} / {@code approvedLeave}: their requests of a changed type starting then (never recounted).
     * {@code affectsPast}: the dates start today or earlier, so months already credited may differ (re-credit).
     */
    public record VersionImpact(String action, Integer version, LocalDate effectiveFrom, LocalDate effectiveTo,
                                boolean nothingChanged, List<RuleChange> changes, List<LaterVersionChange> laterVersions,
                                long employees, long pendingLeave, long approvedLeave, boolean affectsPast) {}

    /** One changed setting of one leave type ("Paid Leave", "Days per year", "15", "18"). */
    public record RuleChange(String leaveTypeName, String setting, String before, String after) {}

    /**
     * A later version and the change: {@code applied} settings get it too; {@code kept} ones keep the version's own
     * value; {@code problem}: why nothing could be applied (its rules would no longer be valid).
     */
    public record LaterVersionChange(int version, LocalDate effectiveFrom, LocalDate effectiveTo, List<String> applied,
                                     List<String> kept, String problem) {}

    public record ClonePlanRequest(@NotBlank @Size(max = 100) String name) {}

    // ── Allocation ──

    /** {@code status}: CURRENT, FUTURE or HISTORICAL relative to today. */
    public record AllocationDto(UUID id, UUID employeeUserId, UUID planId, String planName, LocalDate effectiveFrom,
                                LocalDate effectiveTo, String status, LocalDateTime createdAt) {}

    /** {@code source}: ALLOCATION, RULE or DEFAULT (or null when nothing applies). */
    public record EmployeePlanRow(UUID employeeUserId, String employeeCode, String fullName, boolean active,
                                  UUID departmentId, String departmentName, UUID locationId, String locationName,
                                  UUID planId, String planName, String source, String ruleName,
                                  AllocationDto currentAllocation, AllocationDto upcomingAllocation) {}

    public record EmployeePlanDetail(EmployeePlanRow row, List<AllocationDto> history) {}

    public record AllocateRequest(@NotNull UUID employeeUserId, @NotNull UUID planId, @NotNull LocalDate effectiveFrom,
                                  LocalDate effectiveTo) {}

    public record UpdateAllocationRequest(@NotNull UUID planId, @NotNull LocalDate effectiveFrom, LocalDate effectiveTo) {}

    public record BulkAllocateRequest(@NotEmpty @Size(max = 5000) List<UUID> employeeUserIds, @NotNull UUID planId,
                                      @NotNull LocalDate effectiveFrom, LocalDate effectiveTo) {}

    public record BulkRemoveRequest(@NotEmpty @Size(max = 5000) List<UUID> employeeUserIds) {}

    public record ConflictCheckRequest(@NotEmpty @Size(max = 5000) List<UUID> employeeUserIds, @NotNull LocalDate effectiveFrom,
                                       LocalDate effectiveTo, UUID excludeAllocationId) {}

    /** What assigning {@code planId} from {@code effectiveFrom} would do to the employees' balances; nothing is saved. */
    public record AllocationPreviewRequest(@NotEmpty @Size(max = 5000) List<UUID> employeeUserIds, @NotNull UUID planId,
                                           @NotNull LocalDate effectiveFrom, LocalDate effectiveTo) {}

    /**
     * The assignment preview. {@code firstMonth}: the first month credited under the new plan (a month goes by the plan
     * on its 1st); {@code keptMonth}: the month "From" falls in when it isn't the 1st, which stays on the current plan
     * (null otherwise). {@code endsInPast}: "Until" is before today, so the assignment is history once saved and can't be
     * edited or removed. {@code employeesSkipped}: already assigned for these dates (the assign skips them);
     * {@code employeesNotPreviewed}: beyond the {@code previewLimit} employees worked out.
     */
    public record AllocationPreview(String planName, LocalDate effectiveFrom, boolean pastDate, String firstMonth, String keptMonth,
                                    boolean endsInPast, int previewLimit, int employeesPreviewed, int employeesSkipped,
                                    int employeesNotPreviewed, List<EmployeeBalancePreview> employees) {}

    /** One employee's balance changes; only employees with at least one change are listed. */
    public record EmployeeBalancePreview(UUID employeeUserId, String fullName, String employeeCode, List<BalanceChangeLine> lines) {}

    /**
     * One leave type and leave year. {@code kind} RECREDIT: months already credited are re-credited now —
     * {@code creditedBefore/After} the year's credited days, {@code leftBefore/After} credited minus used (carried-forward
     * days not included), {@code months} the months whose share changes. NEXT_RUN: credits not given yet, which the next
     * crediting run adds — {@code nextRunBefore} under the current plan, {@code nextRunAfter} under the new one.
     */
    public record BalanceChangeLine(String kind, UUID leaveTypeId, String leaveTypeName, String yearLabel,
                                    BigDecimal creditedBefore, BigDecimal creditedAfter, BigDecimal leftBefore, BigDecimal leftAfter,
                                    List<MonthChange> months, BigDecimal nextRunBefore, BigDecimal nextRunAfter) {}

    public record MonthChange(String month, BigDecimal before, BigDecimal after) {}
}
