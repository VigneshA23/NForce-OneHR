package com.nforce.onehr.dto.payroll;

import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Builder
public class PayrollRunReviewItemResponse {
    private UUID id;
    private UUID payrollRunId;
    private UUID employeeId;
    private String employeeName;
    private String stepType;
    private String sourceType;
    private UUID sourceId;
    private LocalDate itemDate;
    private BigDecimal days;
    private String leaveTypeName;
    private String decision;
    private UUID selectedLeaveTypeId;
    private String comment;
    private String decidedByName;
    private LocalDateTime decidedAt;
    /** PN-02: for a PENALTY item whose penalty the employee disputed - PENDING_MANAGER/PENDING_HR/UPHELD/REVERSED; else null. */
    private String disputeStatus;

    /** True when the decision changes loss of pay but the payslip was calculated without it: the payroll must be processed again. */
    private boolean notInPayslip;
}
