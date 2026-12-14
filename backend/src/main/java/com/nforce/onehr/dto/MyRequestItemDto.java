package com.nforce.onehr.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Unified "my own submissions" item returned by the My Requests endpoint.
 * Read-only tracking view — no approve/reject decisions happen here (those
 * belong exclusively to the Approval Center, see ApprovalItemDto).
 *
 * requestType discriminator: LEAVE | REGULARIZATION | WEB_CLOCK_IN | WFH | PARTIAL_DAY | OVERTIME
 */
@Data
@Builder
public class MyRequestItemDto {

    private String id;          // UUID.toString() for every type below
    private String requestType; // see class Javadoc for the full discriminator list
    private UUID employeeUserId;
    private String employeeName;
    private Instant createdAt;
    /** LEAVE only: when the employee last edited the request while pending (null = never); shown as "Updated". */
    private Instant editedAt;

    // ── Unified status/decision fields (verbatim per-type status; decision fields
    //    collapsed from each type's own naming — see MyRequestsController mappers) ──
    private String status;
    private String decisionReason;
    private String decidedByName;
    private Instant decidedAt;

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
    /** A multi-day leave starting in the afternoon: SECOND_HALF; null otherwise. */
    private String leaveStartSession;
    /** A multi-day leave ending at midday: FIRST_HALF; null otherwise. */
    private String leaveEndSession;
    private String leaveReason;
    /** LV-08: cancellations of this leave, oldest first (empty when none). */
    private java.util.List<LeaveCancellationDto> leaveCancellations;
    /** LV-13: hours of an hourly or quarter-day request (leaveTotalDays is the day equivalent), and the duration type. */
    private java.math.BigDecimal leaveHours;
    private String leaveDurationType;
    /** LV-14: the optional holiday an Optional Holiday request is for. */
    private String leaveHolidayName;
    /** LV-12: the levels of a multi-level leave request (empty for a single-level one). */
    private java.util.List<LeaveApprovalStepDto> leaveApprovalSteps;

    // ── Attendance Regularization / WFH / Partial Day / Overtime (shared fields — see
    //    ApprovalItemDto's equivalent comment for the same reuse across these types) ──
    private LocalDate attendanceDate;
    private LocalDateTime requestedCheckIn;
    private LocalDateTime requestedCheckOut;
    private String regularizationReason;

    // ── WFH / Partial Day (PARTIAL_DAY only; null for WFH) ──
    private BigDecimal partialDayHours;

    // ── WFH-04: WFH / Partial Day only. WITHDRAW | CANCEL | HR_ONLY | null (see AttendanceRequestResponse) ──
    private String cancelAction;
    private String statusBeforeCancel;
}
