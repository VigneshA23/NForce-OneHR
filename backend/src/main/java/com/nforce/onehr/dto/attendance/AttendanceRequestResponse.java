package com.nforce.onehr.dto.attendance;

import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class AttendanceRequestResponse {

    private UUID id;
    private UUID employeeUserId;
    private String employeeName;
    private String employeeEmail;
    private String departmentName;
    private String requestType;
    private LocalDate requestDate;
    private BigDecimal partialDayHours;
    private String partialDayMode;
    private BigDecimal wfhDayFraction;
    private String reason;
    private String status;
    private UUID assignedApproverId;
    private String assignedApproverName;
    private UUID notifyUserId;
    private String notifyUserName;
    private String reviewedByName;
    private LocalDateTime reviewedAt;
    private String reviewComment;
    private LocalDateTime createdAt;
    /** WFH-01: the request went over a policy limit and was allowed with a justification, flagged to HR. */
    private boolean overLimit;
    private String overLimitJustification;
    /** WFH-05: the date is an office (anchor) day for the employee; the exception reason is shown to the approver. */
    private boolean anchorDay;
    private String anchorExceptionReason;
    /** WFH-01: approved by the policy itself rather than by a person. */
    private boolean autoApproved;
    /** WFH-03: the other days of the same multi-day request share this id. */
    private java.util.UUID requestGroupId;
    /** WFH-04: set when the request was withdrawn (it was pending) or cancelled (it was approved). */
    private String cancelledByName;
    private LocalDateTime cancelledAt;
    private String cancelReason;
    private String statusBeforeCancel;
    /** WFH-04: what the employee can do with it now: WITHDRAW (pending), CANCEL (approved, date not passed), HR_ONLY (date passed), or null. */
    private String cancelAction;
}
