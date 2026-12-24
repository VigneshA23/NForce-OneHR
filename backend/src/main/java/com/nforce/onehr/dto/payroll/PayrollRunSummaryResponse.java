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
    /** Employed in the cycle but not paid by this run, with the reason: shown so nobody is missed. */
    private java.util.List<com.nforce.onehr.service.PayrollRunEligibilityService.NotCovered> notCovered;
    /** Other pay groups with people employed in the cycle; each needs its own run. */
    private java.util.List<com.nforce.onehr.service.PayrollRunEligibilityService.OtherPayGroup> otherPayGroups;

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
