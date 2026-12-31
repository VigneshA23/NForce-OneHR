package com.nforce.onehr.dto.payroll;

import jakarta.validation.constraints.NotEmpty;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** PRK-06 (Pay Register) and PRK-07 (Payroll Outcome) payloads. */
public final class PayrollOutcomeDtos {

    private PayrollOutcomeDtos() {}

    // ------------------------------------------------------------------ PRK-06 — Pay Register

    /** Filters of the Pay Register. status = PROCESSED, ON_HOLD or NEEDS_ATTENTION. Any may be null. */
    public record RegisterFilter(String workerType, String status, UUID businessUnitId, UUID departmentId, UUID locationId) {}

    public record NamedId(UUID id, String name) {}

    public record RegisterOptions(List<String> workerTypes, List<NamedId> businessUnits, List<NamedId> departments, List<NamedId> locations) {}

    /** A component column: group is EARNING or DEDUCTION. */
    public record RegisterColumn(String name, String group) {}

    public record RegisterRow(UUID employeeId, String status, List<String> reasons, String employeeCode, String employeeName, String jobTitle,
                              LocalDate dateOfJoining, LocalDate dateOfBirth, String department, String workerType, String businessUnit,
                              String location, BigDecimal payableDays, BigDecimal lopDays, BigDecimal gross,
                              Map<String, BigDecimal> amounts, BigDecimal netPay) {}

    /** Employee Deposit + Total Deductions + Total Contributions = Total Payroll Cost, for the rows shown. */
    public record RegisterTotals(int employees, BigDecimal employeeDeposit, BigDecimal totalDeductions, BigDecimal totalContributions, BigDecimal totalPayrollCost) {}

    public record PayRegister(String monthLabel, LocalDate cycleStart, LocalDate cycleEnd, String runStatus, List<RegisterColumn> columns,
                              List<RegisterRow> rows, RegisterTotals totals, RegisterOptions options) {}

    /** One line of View Calculation. category: SALARY, STATUTORY, AD_HOC, ARREARS or OTHER; group: EARNING, DEDUCTION or CONTRIBUTION. */
    public record CalcLine(String name, String group, String category, BigDecimal structureAmount, BigDecimal amount, boolean prorated, boolean overridden) {}

    public record Calculation(UUID employeeId, UUID payGroupId, String employeeName, String employeeCode, LocalDate cycleStart, LocalDate cycleEnd,
                              String runStatus, boolean editable, int cycleDays, int employedDays, BigDecimal lopDays, BigDecimal payableDays,
                              BigDecimal prorationFactor, BigDecimal ctc, BigDecimal statutoryBaseBasic, BigDecimal statutoryBaseGross,
                              List<CalcLine> lines, BigDecimal gross, BigDecimal totalDeductions, BigDecimal netPay) {}

    // ------------------------------------------------------------------ PRK-07 — Payroll Outcome

    public record PayslipCard(int employees, int released, int onHold) {}
    public record PayablesCard(int toBePaid, int bankTransfer, int cheque, int cash, int paid) {}
    public record TdsCard(int employees, BigDecimal incomeTax, BigDecimal surcharge, BigDecimal cess) {}
    public record ShareCard(int employees, BigDecimal employeeShare, BigDecimal employerShare) {}
    public record TaxCard(int employees, BigDecimal taxPayable) {}

    /** esi and lwf are null when they have no amount, so the card is not shown. */
    public record Outcome(UUID runId, LocalDate cycleStart, LocalDate cycleEnd, PayslipCard payslips, PayablesCard payables, TdsCard tds,
                          ShareCard pf, TaxCard professionalTax, ShareCard esi, ShareCard lwf) {}

    /** Filters of the Payslip List. */
    public record EmployeeFilter(String workerType, String jobTitle, UUID businessUnitId, UUID departmentId, UUID locationId, String q) {}

    public record PayslipListOptions(List<String> workerTypes, List<String> jobTitles, List<NamedId> businessUnits, List<NamedId> departments, List<NamedId> locations) {}

    public record PayslipListRow(UUID employeeId, String employeeCode, String employeeName, String businessUnit, String department, String subDepartment,
                                 String location, String month, String payrollType, boolean released, LocalDateTime releasedAt, LocalDateTime emailSentAt) {}

    public record PayslipList(List<PayslipListRow> rows, PayslipListOptions options) {}

    public record FnfRow(UUID caseId, UUID employeeId, String employeeCode, String employeeName, String businessUnit, String department, String location,
                         LocalDate lastWorkingDay, BigDecimal settlementAmount, LocalDateTime emailSentAt) {}

    public record BulkDownloadRow(UUID id, String requestedBy, LocalDateTime requestedAt, int fileCount, String fileName) {}

    /** {@code paidAmount}: what was paid, when known; differs from {@code netPay} if the payroll was recalculated afterwards. */
    public record PaymentRow(UUID employeeId, String employeeCode, String employeeName, BigDecimal netPay, String mode, boolean modeFromBankDetails,
                             String bankName, String accountLast4, boolean paid, LocalDateTime paidAt, BigDecimal paidAmount) {}

    /** Employees to be paid (payout holds left out), plus how many are on hold. */
    public record Payments(List<PaymentRow> rows, int onHold) {}

    public record ActionResult(int done, int skipped, String message) {}

    @Getter @Setter
    public static class EmployeeSelection {
        @NotEmpty
        private List<UUID> employeeIds;
    }

    @Getter @Setter
    public static class CaseSelection {
        @NotEmpty
        private List<UUID> caseIds;
    }

    @Getter @Setter
    public static class PaymentModeRequest {
        @NotEmpty
        private List<UUID> employeeIds;
        /** BANK_TRANSFER, CHEQUE or CASH. */
        private String mode;
    }
}
