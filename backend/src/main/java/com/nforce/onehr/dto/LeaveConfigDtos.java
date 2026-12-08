package com.nforce.onehr.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Request/response shapes of the Leave Configuration endpoints (Organization Masters > Leave). */
public final class LeaveConfigDtos {

    private LeaveConfigDtos() {}

    public record EntitlementPolicyResponse(UUID id, Integer effectiveYear, BigDecimal days, String creditFrequency,
                                            String createdByName, LocalDateTime createdAt) {}

    /** A new entitlement from {@code effectiveYear}; existing balances change only if {@code applyToExistingBalances}. */
    public record EntitlementChangeRequest(
            @NotNull @Min(2000) @Max(2100) Integer effectiveYear,
            @NotNull @DecimalMin("0") @DecimalMax("999") BigDecimal days,
            /** YEARLY (all at once) or MONTHLY; null keeps the frequency in force for that year. */
            @Pattern(regexp = "YEARLY|MONTHLY") String creditFrequency,
            boolean applyToExistingBalances) {}

    public record CarryForwardSettingsRequest(
            boolean enabled,
            @DecimalMin("0") @DecimalMax("999") BigDecimal maxDays,
            @Min(1) @Max(24) Integer expiryMonths,
            @Pattern(regexp = "CARRY_FORWARD_FIRST|CURRENT_FIRST") String priority) {}

    /** Manual adjustment of one balance row; the reason is mandatory and audited with before/after. */
    public record BalanceAdjustmentRequest(
            @NotNull @DecimalMin("0") @DecimalMax("999") BigDecimal entitlementDays,
            @NotNull @DecimalMin("0") @DecimalMax("999") BigDecimal carriedForwardDays,
            @NotBlank @Size(max = 500) String reason) {}

    public record CarryForwardTransferResponse(UUID id, UUID employeeUserId, String employeeName, String employeeCode,
                                               String leaveTypeCode, String leaveTypeName, Integer fromYear,
                                               BigDecimal unusedDays, BigDecimal carriedDays, BigDecimal lapsedDays,
                                               LocalDate expiresOn, LocalDateTime processedAt, LocalDateTime updatedAt,
                                               BigDecimal encashedDays) {}

    // ── LV-05: year-end wizard ──

    public record StartYearEndRequest(@NotNull @Min(2000) @Max(2100) Integer fromYear) {}

    /** HR's split of one line's closing days: carry + encash ≤ closing, the rest lapses. */
    public record AdjustYearEndLineRequest(@NotNull @DecimalMin("0") @DecimalMax("999") BigDecimal carryDays,
                                           @NotNull @DecimalMin("0") @DecimalMax("999") BigDecimal encashDays) {}

    /**
     * A year-end run and its totals. {@code rollbackUntil}: the last moment a confirmed run can be rolled back
     * ({@code canRollback} also needs nothing to have been used or paid since).
     */
    public record YearEndRunSummary(UUID id, int fromYear, String status, String createdByName, LocalDateTime createdAt,
                                    String confirmedByName, LocalDateTime confirmedAt, LocalDateTime rollbackUntil,
                                    String rolledBackByName, LocalDateTime rolledBackAt, int lines, int adjustedLines,
                                    BigDecimal closingDays, BigDecimal carryDays, BigDecimal encashDays, BigDecimal lapseDays,
                                    BigDecimal encashAmount) {}

    /** {@code encashmentStatus}: PENDING / ADDED / CANCELLED once confirmed (null before, or nothing to pay). */
    public record YearEndRunLineDto(UUID id, UUID employeeUserId, String employeeName, String employeeCode, UUID leaveTypeId,
                                    String leaveTypeName, BigDecimal closingDays, BigDecimal suggestedCarry,
                                    BigDecimal suggestedEncash, BigDecimal carryDays, BigDecimal encashDays, BigDecimal lapseDays,
                                    LocalDate expiresOn, String encashBasis, Integer encashDivisor, BigDecimal monthlyBase,
                                    BigDecimal encashAmount, String note, boolean adjusted, String encashmentStatus,
                                    BigDecimal advanceDays) {}

    /** {@code alreadyClosed}: balances of the year closed before LV-05 (by the nightly job), not part of the run. */
    public record YearEndRunDetail(YearEndRunSummary run, List<YearEndRunLineDto> lines, int alreadyClosed, int leaversSkipped) {}

    /** Who a leave type applies to (V314). Empty lists = no restriction of that kind. */
    /**
     * Who a type in a plan applies to. LV-06: {@code maritalStatuses}, {@code grades} (designation grade); and,
     * checked on the leave's start date, {@code minTenureMonths} of service and {@code allowedDuringProbation}
     * (null = true). Hand-picked includes bypass every condition; excludes always win.
     */
    public record EligibilityConfig(
            @Size(max = 10) List<String> genders,
            @Size(max = 500) List<String> departmentIds,
            @Size(max = 500) List<String> locationIds,
            @Size(max = 20) List<String> employmentTypes,
            @Size(max = 5000) List<UUID> includeEmployeeIds,
            @Size(max = 5000) List<UUID> excludeEmployeeIds,
            @Size(max = 10) List<String> maritalStatuses,
            @Size(max = 100) List<String> grades,
            @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(600) Integer minTenureMonths,
            Boolean allowedDuringProbation) {

        /** Without the LV-06 criteria. */
        public EligibilityConfig(List<String> genders, List<String> departmentIds, List<String> locationIds,
                                 List<String> employmentTypes, List<UUID> includeEmployeeIds, List<UUID> excludeEmployeeIds) {
            this(genders, departmentIds, locationIds, employmentTypes, includeEmployeeIds, excludeEmployeeIds,
                    null, null, null, null);
        }
    }

    public record EligibilityPreview(int eligibleCount, int totalCount) {}

    /**
     * One employee an "applies to" rule covers today, with the facts the rule looks at, so HR can check it before saving.
     * {@code alwaysIncluded}: hand-picked under "Always include" (the other conditions don't apply to them).
     */
    public record EligibleEmployee(UUID userId, String name, String employeeCode, String gender, String maritalStatus,
                                   String grade, String employmentType, UUID departmentId, UUID locationId, LocalDate joiningDate,
                                   boolean alwaysIncluded) {}

    /**
     * One month's credit, for the balance's credit history. {@code month}: its position in the leave year (1 = first,
     * YE-06); {@code label}: the calendar month, "Apr 2026".
     */
    public record AccrualCreditResponse(Integer year, Integer month, BigDecimal days, String source, LocalDateTime creditedAt,
                                        String label) {

        public AccrualCreditResponse(Integer year, Integer month, BigDecimal days, String source, LocalDateTime creditedAt) {
            this(year, month, days, source, creditedAt, null);
        }
    }

    /** {@code failedEmployees}: codes of the employees whose crediting failed (retried on the next run). */
    public record AccrualRunResult(Integer year, int employeesChecked, int creditsAdded, int failures,
                                   List<String> failedEmployees, int creditsPaused) {

        public AccrualRunResult(Integer year, int employeesChecked, int creditsAdded, int failures, List<String> failedEmployees) {
            this(year, employeesChecked, creditsAdded, failures, failedEmployees, 0);
        }
    }

    /**
     * LV-03 dry run: what one employee would be credited for one leave type in one leave year, every credit due in the
     * period together. {@code months}: the leave-year months covered (1-12); {@code days}: the total credited (paused
     * months excluded); {@code firstCreditDate} / {@code creditDate}: the first and last credit dates; {@code status}
     * CREDIT, PAUSED (every credit withheld) or PARTLY_PAUSED, with the pause {@code reason}; {@code period}: the months
     * as a range, "Jan – Mar 2027" or "Dec 2026 – Feb 2027". {@code balanceNow}: the employee's balance of that type and
     * leave year today, as their Leave page shows it; {@code balanceAfter}: that plus {@code days}, the balance once the
     * period is credited (null when not worked out).
     */
    public record AccrualPreviewLine(UUID employeeUserId, String employeeName, String employeeCode, UUID leaveTypeId,
                                     String leaveTypeName, int year, List<Integer> months, BigDecimal days, LocalDate creditDate,
                                     String frequency, String status, String reason, String period, LocalDate firstCreditDate,
                                     BigDecimal balanceNow, BigDecimal balanceAfter) {

        /** Without the balances. */
        public AccrualPreviewLine(UUID employeeUserId, String employeeName, String employeeCode, UUID leaveTypeId,
                                  String leaveTypeName, int year, List<Integer> months, BigDecimal days, LocalDate creditDate,
                                  String frequency, String status, String reason, String period, LocalDate firstCreditDate) {
            this(employeeUserId, employeeName, employeeCode, leaveTypeId, leaveTypeName, year, months, days, creditDate,
                    frequency, status, reason, period, firstCreditDate, null, null);
        }

        /** This line with the balance today and after the credit. */
        public AccrualPreviewLine withBalance(BigDecimal now) {
            return new AccrualPreviewLine(employeeUserId, employeeName, employeeCode, leaveTypeId, leaveTypeName, year, months,
                    days, creditDate, frequency, status, reason, period, firstCreditDate, now, now.add(days));
        }

        public static final String CREDIT = "CREDIT";
        public static final String PAUSED = "PAUSED";
        public static final String PARTLY_PAUSED = "PARTLY_PAUSED";

        /** One credit date only. */
        public AccrualPreviewLine(UUID employeeUserId, String employeeName, String employeeCode, UUID leaveTypeId,
                                  String leaveTypeName, int year, List<Integer> months, BigDecimal days, LocalDate creditDate,
                                  String frequency, String status, String reason, String period) {
            this(employeeUserId, employeeName, employeeCode, leaveTypeId, leaveTypeName, year, months, days, creditDate,
                    frequency, status, reason, period, creditDate);
        }

        /** {@code period}: the calendar months credited, "Apr 2026" or "Apr 2026 – Jun 2026" (YE-06). */
        public AccrualPreviewLine(UUID employeeUserId, String employeeName, String employeeCode, UUID leaveTypeId,
                                  String leaveTypeName, int year, List<Integer> months, BigDecimal days, LocalDate creditDate,
                                  String frequency, String status, String reason) {
            this(employeeUserId, employeeName, employeeCode, leaveTypeId, leaveTypeName, year, months, days, creditDate,
                    frequency, status, reason, null);
        }
    }

    /**
     * {@code employees}: employees with something due; {@code creditDays}: days that would be credited (paused excluded);
     * {@code paused}: credits withheld; {@code period}: from the first month still due to the month of {@code asOf}, e.g.
     * "Dec 2026 – Feb 2027" (null when nothing is due).
     */
    public record AccrualPreview(LocalDate asOf, int employees, BigDecimal creditDays, int paused, List<AccrualPreviewLine> lines,
                                 String period) {

        public AccrualPreview(LocalDate asOf, int employees, BigDecimal creditDays, int paused, List<AccrualPreviewLine> lines) {
            this(asOf, employees, creditDays, paused, lines, null);
        }
    }

    /** {@code failedEmployees}: codes of the employees whose carry-forward or expiry failed (retried on the next run). */
    public record YearEndRunResult(Integer fromYear, int balancesChecked, int transfersCreated,
                                   int expiriesUpdated, int failures, List<String> failedEmployees) {}
}
