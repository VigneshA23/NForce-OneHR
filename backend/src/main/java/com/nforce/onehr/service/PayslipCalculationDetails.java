package com.nforce.onehr.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * How one payslip's salary and loss of pay were reached, stored as JSON on {@code payslips.calculation_details}
 * (V375). Dates are ISO strings and ids are UUID strings so the JSON reads the same whatever the mapper settings.
 *
 * @param salaryParts      the salary paid for each part of the cycle; more than one when it changed inside the cycle
 * @param lossOfPayByDate  loss of pay days that belong to one known date
 * @param unpaidLeaveDays  unpaid leave days charged in this cycle, per leave request. A later cycle reads it so that a
 *                         day already charged here is never charged again. A payslip without these details (older
 *                         ones) charged every request in full in the cycle it started in.
 */
public record PayslipCalculationDetails(List<SalaryPart> salaryParts, Map<String, BigDecimal> lossOfPayByDate,
                                        Map<String, BigDecimal> unpaidLeaveDays) {

    public record SalaryPart(String from, String to, BigDecimal ctc, String structureName, int days, BigDecimal lopDays) {}

    private static final ObjectMapper JSON = new ObjectMapper();

    public PayslipCalculationDetails {
        salaryParts = salaryParts == null ? List.of() : salaryParts;
        lossOfPayByDate = lossOfPayByDate == null ? Map.of() : lossOfPayByDate;
        unpaidLeaveDays = unpaidLeaveDays == null ? Map.of() : unpaidLeaveDays;
    }

    public String toJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Null for null / blank: a payslip calculated before the details were stored. */
    public static PayslipCalculationDetails parse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return JSON.readValue(json, PayslipCalculationDetails.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unreadable payslip calculation details: " + json, e);
        }
    }
}
