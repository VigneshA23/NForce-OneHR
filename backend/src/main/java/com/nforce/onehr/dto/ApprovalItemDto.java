package com.nforce.onehr.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Unified approval queue item returned by the Approval Center endpoint.
 * All approve/reject decisions for EVERY request type happen ONLY via Approval Center —
 * no other page may issue approval decisions.
 *
 * requestType discriminator: LEAVE | REGULARIZATION | WEB_CLOCK_IN | EXPENSE | ASSET_REQUEST |
 * WFH | PARTIAL_DAY | OVERTIME | HELP_CONTENT | PROFILE_CHANGE | COMP_OFF_CREDIT
 */
@Data
@Builder
public class ApprovalItemDto {

    private String id;          // String to cover UUID (Leave/Expense) and Long (Regularization/AssetRequest)
    private String requestType; // see class Javadoc for the full discriminator list
    private UUID employeeUserId;
    private String employeeName;
    private Instant createdAt;
    /** LEAVE only: when the employee last edited the request while pending (null = never); shown as "Updated". */
    private Instant editedAt;

    // ── Leave ────────────────────────────────────────────
    /** Leave type code (e.g. COMP_OFF) so the UI can group Comp-Off requests apart from other leave. */
    private String leaveTypeCode;
    private String leaveTypeName;
    private LocalDate leaveStartDate;
    private LocalDate leaveEndDate;
    private BigDecimal leaveTotalDays;
    /**
     * Days charged to each leave year when the request spans two (the working / sandwiched days actually charged,
     * not the calendar days in the range, so the parts sum to {@code leaveTotalDays}); null for a single-year request.
     */
    private java.util.Map<Integer, BigDecimal> leaveDaysByYear;
    private Boolean leaveHalfDay;
    /** Which half a single-day half-day leave covers: FIRST_HALF / SECOND_HALF; null otherwise. */
    private String leaveHalfDaySession;
    /** A multi-day leave starting in the afternoon: SECOND_HALF; null otherwise. */
    private String leaveStartSession;
    /** A multi-day leave ending at midday: FIRST_HALF; null otherwise. */
    private String leaveEndSession;
    private String leaveReason;
    /** LV-02: hours of an hourly leave request; null otherwise. */
    private BigDecimal leaveHours;
    /** LV-13: FULL_DAY / HALF_DAY / HOURLY / QUARTER_DAY. */
    private String leaveDurationType;
    /** LV-14: the optional holiday an Optional Holiday request is for. */
    private String leaveHolidayName;
    /** LV-02: the leave request's attachment (download at /api/leave/requests/{id}/attachment); null = none. */
    private String leaveAttachmentName;
    /**
     * LV-08: true = this LEAVE row is a request to cancel approved leave ({@code id} is the cancellation's; approve /
     * reject at /api/leave/cancellations/{id}); the leave fields describe the approved leave as it stands.
     */
    private Boolean leaveCancellation;
    private java.util.UUID leaveRequestId;
    private LocalDate leaveCancelFrom;
    private LocalDate leaveCancelTo;
    private BigDecimal leaveCancelDays;
    private String leaveCancelReason;
    /** LV-09: applied for after it started. */
    private Boolean leaveBackdated;
    /** LV-09: its days are in a payroll cycle already processed — only HR can approve it; null otherwise. */
    private String leavePayrollLockNote;
    /** LV-12: the levels of a multi-level leave request (empty for a single-level one). */
    private java.util.List<LeaveApprovalStepDto> leaveApprovalSteps;
    /** LV-12: whose approval the viewer gives here as their delegate (null = their own). */
    private String leaveApprovingFor;

    // ── Comp-Off credit (COMP_OFF_CREDIT; decided at /api/comp-off/credits/{id}/decision) ──
    /** The off-day worked; null for a credit without one. */
    private LocalDate compOffWorkDate;
    private BigDecimal compOffDays;
    private String compOffReason;

    // ── Attendance Regularization / Web Clock-In / WFH / Partial Day / Overtime (shared
    //    fields — WEB_CLOCK_IN has no requestedCheckOut; WFH/PARTIAL_DAY have neither;
    //    attendanceDate/requestedCheckIn/requestedCheckOut/regularizationReason double as
    //    requestDate-or-workDate/requestedCheckIn-or-requestedStart/requestedCheckOut-or-
    //    requestedEnd/reason respectively for the newer types) ──
    private LocalDate attendanceDate;
    private LocalDateTime requestedCheckIn;
    private LocalDateTime requestedCheckOut;
    private String regularizationReason;

    // ── WFH / Partial Day (PARTIAL_DAY only; null for WFH) ──
    private BigDecimal partialDayHours;
    // WFH-01 (WFH only): the requested duration, and an over-limit request's flag and reason for HR.
    private String wfhDayMode;
    private Boolean wfhOverLimit;
    private String wfhOverLimitJustification;
    // WFH-05: WFH asked for on an office (anchor) day, with the exception reason.
    private Boolean wfhAnchorDay;
    private String wfhAnchorReason;
    // WFH-03: the days of one multi-day request. When set, {@code id} is the group id and the manager
    // decides the days together or one by one (POST /attendance/requests/wfh-range/{id}/decide).
    private String wfhGroupId;
    private java.util.List<WfhDayItem> wfhDays;

    /** One day of a multi-day Work From Home request: {@code id} is that day's own request id. */
    public record WfhDayItem(String id, LocalDate date, String mode, BigDecimal fraction) {}

    // ── Expense ───────────────────────────────────────────
    private String expenseCategoryName;
    private BigDecimal expenseAmount;
    private LocalDate expenseDate;
    private String businessPurpose;
    private String receiptUrl;
    // "MANAGER" = first stage (manager approves); "FINAL" = second stage (HR/SA clears)
    private String approvalStage;

    // ── Asset Request ─────────────────────────────────────
    private String requestedCategoryName;
    private String assetRequestReason;
    private LocalDate requiredByDate; // optional; null when the employee left it blank
    private String assetRequestStatus; // PENDING | APPROVED — drives Approval Center button set

    // ── Profile change (employee bank / government-ID edit) — identifier-like values arrive masked;
    //    the Approval Center fetches raw values from the audited detail endpoint on demand ──
    private java.util.List<ProfileChangeFieldDto> profileChangeFields;

    // ── Help Content (FAQ/Guide) — id above is the *attempt* id (what Approve/Reject act on),
    //    not the content id, since a content row may accumulate several attempts over time ──
    private String helpContentId;
    private String helpContentType; // FAQ | QUICK_HELP | GUIDE | DOCUMENT
    private String helpContentTitle;
    private String helpContentDescription;
    private String helpContentBody;
    private String helpContentCategory;
    private int helpContentAttemptNumber;
    private boolean helpContentModifiedSincePrevious;
}
