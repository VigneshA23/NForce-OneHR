package com.nforce.onehr.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** LV-11: leave ledger views, HR adjustments and bulk upload. */
public final class LeaveLedgerDtos {

    private LeaveLedgerDtos() {}

    /** One movement; {@code balanceAfter}: the type's running total for the year after it. */
    public record Entry(UUID id, LocalDate date, String type, String bucket, BigDecimal days, BigDecimal balanceAfter,
                        String note, String byName, LocalDateTime recordedAt) {}

    /**
     * One leave type's ledger for a year. {@code ledgerTotal} = sum of the entries; {@code balanceTotal} = what the
     * balance row holds by the reconciliation rule; {@code reconciled} when they match.
     */
    public record TypeLedger(UUID leaveTypeId, String leaveTypeName, UUID balanceId, List<Entry> entries,
                             BigDecimal ledgerTotal, BigDecimal balanceTotal, boolean reconciled) {}

    public record LedgerView(UUID employeeUserId, String employeeName, String employeeCode, int year, List<TypeLedger> types) {}

    /** A manual credit (positive days) or debit (negative) of one balance. {@code bucket} CURRENT or CARRIED_FORWARD. */
    public record AdjustmentRequest(
            @NotNull UUID employeeUserId,
            @NotNull UUID leaveTypeId,
            @NotNull Integer year,
            @NotNull @DecimalMin("-366") @DecimalMax("366") BigDecimal days,
            @Pattern(regexp = "CURRENT|CARRIED_FORWARD") String bucket,
            @NotBlank @Size(max = 500) String reason) {}

    /** One row of a bulk adjustment file, as typed (validated server-side). */
    public record UploadRow(Integer rowNumber, String employeeCode, String leaveType, String year, String days,
                            String bucket, String reason) {}

    public record RowResult(Integer rowNumber, String employeeCode, String employeeName, String leaveType, Integer year,
                            BigDecimal days, String bucket, BigDecimal balanceBefore, BigDecimal balanceAfter,
                            List<String> errors) {}

    public record UploadValidation(int rows, int errorRows, List<RowResult> results) {}

    public record UploadResult(int applied) {}

    /** A balance whose ledger doesn't add up to it. */
    public record Mismatch(UUID employeeUserId, String employeeName, String employeeCode, String leaveTypeName, int year,
                           BigDecimal ledgerTotal, BigDecimal balanceTotal, BigDecimal difference) {}
}
