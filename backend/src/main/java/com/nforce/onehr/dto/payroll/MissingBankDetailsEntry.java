package com.nforce.onehr.dto.payroll;

import java.util.List;
import java.util.UUID;

/** US-F03 — one employee on the "Missing bank details" list: who, and which bank fields are blank.
 * Deliberately carries no account, IFSC, PAN or UAN values (it used to reuse the full, unmasked
 * EmployeeFinancialDetailsResponse, which leaked them without an audit entry). */
public record MissingBankDetailsEntry(UUID employeeId, String employeeCode, String employeeName, List<String> missingFields) {}
