package com.nforce.onehr.dto.payroll;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** PRK-05 — payloads of the Statutory override step (PT, ESI, PF, TDS, LWF). */
public final class StatutoryStepDtos {

    private StatutoryStepDtos() {}

    /**
     * One override of the month. {@code grossSalary} is the employee's gross for the cycle. The calculated amounts are null
     * when there is no formula (TDS, LWF) or the rule does not apply; the employer fields are null for PT and TDS.
     */
    public record OverrideRow(UUID employeeId, String employeeCode, String employeeName, BigDecimal grossSalary,
                              BigDecimal employeeCalculated, BigDecimal employeeOverride,
                              BigDecimal employerCalculated, BigDecimal employerOverride,
                              LocalDate overrideMonth, String comment) {}

    public record OverridePage(List<OverrideRow> rows, long total, int page, int size) {}

    /** What the formula gives for one employee, shown next to the amounts being entered. */
    public record Preview(BigDecimal grossSalary, BigDecimal employeeCalculated, BigDecimal employerCalculated, String note) {}

    @Getter @Setter
    public static class SaveOverrideRequest {
        @NotNull
        private UUID employeeId;
        /** Null to leave the employee side calculated (only for types that have a formula). */
        private BigDecimal employeeAmount;
        /** PF, ESI and LWF only. */
        private BigDecimal employerAmount;
        @NotBlank
        private String comment;
    }
}
