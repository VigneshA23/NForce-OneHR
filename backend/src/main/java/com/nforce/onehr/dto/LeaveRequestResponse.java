package com.nforce.onehr.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Data @Builder
public class LeaveRequestResponse {
    private UUID id;
    private UUID employeeUserId;
    private String employeeName;
    private String employeeCode;
    private String leaveTypeCode;
    private String leaveTypeName;
    /** The request's type before every type was merged into Paid / Unpaid (V314), e.g. "Sick Leave"; null otherwise. */
    private String originalLeaveTypeName;
    private String leaveTypeClassification;
    private LocalDate startDate;
    private LocalDate endDate;
    private boolean halfDay;
    private String halfDaySession;
    /** A multi-day request that starts in the afternoon: SECOND_HALF; null = its first date is a full day. */
    private String startSession;
    /** A multi-day request that ends at midday: FIRST_HALF; null = its last date is a full day. */
    private String endSession;
    private BigDecimal totalDays;
    /** V354: days taken in advance (not covered by credited days when applied / approved); 0 = a normal request. */
    private BigDecimal advanceDays;
    /** LV-07: weekly offs / holidays included in totalDays by the sandwich rule (0 when none). */
    private BigDecimal sandwichedDays;
    /** FULL_DAY / HALF_DAY / HOURLY / QUARTER_DAY. */
    private String durationType;
    /** LV-02 / LV-13: hours of an hourly or quarter-day request (totalDays is their day equivalent); null otherwise. */
    private BigDecimal hours;
    /** LV-02: the attached file's name (download at /api/leave/requests/{id}/attachment); null = none. */
    private String attachmentName;
    /**
     * YE-03: leave year -> days, only for a request that spans two leave years (null otherwise). Each
     * portion is checked against and deducted from its own year's balance; the request stays one leave.
     */
    private Map<Integer, BigDecimal> daysByYear;
    private String status;
    /**
     * LV-08: what to show: {@code status}, or CANCEL_REQUESTED while a cancellation of this approved request waits
     * for the manager (the request itself stays APPROVED — it still counts as leave until then).
     */
    private String displayStatus;
    /** LV-08: this request's cancellations, oldest first (empty when none; null on team / organization lists). */
    private List<LeaveCancellationDto> cancellations;
    /** LV-09: the request was made after its start date. */
    private boolean backdated;
    /** LV-09: a pending request in a payroll cycle already processed — only HR can approve it; null otherwise. */
    private String payrollLockNote;
    /**
     * LV-12: the levels of a multi-level request (Workflow Studio LEAVE rule), in order; empty for a single-level
     * request (null on team / organization lists).
     */
    private List<LeaveApprovalStepDto> approvalSteps;
    /** LV-12: in an approver's queue, whose approval the viewer gives as their delegate (null = their own). */
    private String approvingForName;
    /** LV-14: the optional holiday an Optional Holiday request is for. */
    private String holidayName;
    private String employeeReason;
    private String decisionReason;
    private String decidedByName;
    private LocalDateTime decidedAt;
    private LocalDateTime createdAt;
    /** When the employee last edited the request while pending; null = unchanged since it was submitted. */
    private LocalDateTime editedAt;
}
