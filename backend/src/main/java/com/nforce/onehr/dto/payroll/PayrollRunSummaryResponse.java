package com.nforce.onehr.dto.payroll;

import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;

/**
 * PRK-01 — the run header tiles: headcount with joinees/exits, calendar days, processed X/N, and the
 * cost equation {@code Total Payroll Cost = Employee Deposit (net) + Total Deductions + Total Contributions (employer)}
 * with last month's figure for each.
 */
@Getter
@Builder
public class PayrollRunSummaryResponse {
    private int totalEmployees;
    private int joinees;
    private int exits;
    private int calendarDays;
    private int processedCount;

    private BigDecimal employeeDeposit;
    private BigDecimal totalDeductions;
    private BigDecimal totalContributions;
    private BigDecimal totalPayrollCost;

    /** All null when no earlier locked run exists. */
    private BigDecimal previousEmployeeDeposit;
    private BigDecimal previousTotalDeductions;
    private BigDecimal previousTotalContributions;
    private BigDecimal previousTotalPayrollCost;
}
