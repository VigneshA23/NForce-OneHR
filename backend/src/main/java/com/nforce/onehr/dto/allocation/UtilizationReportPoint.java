package com.nforce.onehr.dto.allocation;

import lombok.*;

import java.time.LocalDate;

/** One point in the org utilization time series: total committed capacity across every
 *  non-bench employee, as of {@code periodEnd}, for allocations against currently-ACTIVE
 *  projects — the same snapshot {@link com.nforce.onehr.service.ProjectAllocationService#capacityView}
 *  takes for "today", generalized to one snapshot per reporting period. */
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class UtilizationReportPoint {
    private LocalDate periodStart;
    private LocalDate periodEnd;
    private String periodLabel;
    private int totalAllocationPercent;
    private int employeeCount;
    private double averageUtilizationPercent;
}
