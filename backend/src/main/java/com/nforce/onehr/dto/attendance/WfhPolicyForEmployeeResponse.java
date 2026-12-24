package com.nforce.onehr.dto.attendance;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * WFH-01: what the request form needs - the employee's effective policy plus how much of each limit
 * they have already used around the chosen date. A null limit is unlimited, and a null remaining
 * figure goes with it.
 */
@Data
@Builder
public class WfhPolicyForEmployeeResponse {

    private WfhPolicyDto policy;
    /** WFH-02: why this policy applies on the date: ALLOCATION (assigned to them), RULE or DEFAULT. */
    private String source;
    private String ruleName;
    /** The earliest date a request can be made for, given the notice rule (or null if none). */
    private LocalDate earliestDate;
    /** The earliest back-dated date allowed, or null when back-dating is off. */
    private LocalDate earliestBackDate;

    private BigDecimal usedThisWeek;
    private BigDecimal usedThisMonth;
    private BigDecimal usedThisYear;
    private BigDecimal remainingThisWeek;
    private BigDecimal remainingThisMonth;
    private BigDecimal remainingThisYear;
}
