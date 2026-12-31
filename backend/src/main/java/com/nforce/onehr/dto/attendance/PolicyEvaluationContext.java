package com.nforce.onehr.dto.attendance;

import lombok.*;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Everything an {@link com.nforce.onehr.service.AttendancePolicyEngine} needs to decide one
 * employee/date/discrepancy combination. {@code discrepancyType} is one of the constants on
 * {@link com.nforce.onehr.entity.ExceptionType} — a discrepancy/anomaly classification, not a
 * penalty rule by itself.
 *
 * <p>The fields below this point are per-incident attendance <em>facts</em> — already computed
 * by {@code AttendanceService}/{@code ExceptionService}, never re-derived by the policy engine
 * itself (see {@link com.nforce.onehr.service.ConfiguredAttendancePolicyEngine}). Whoever builds
 * this context (currently: tests only — see the class javadoc on
 * {@code AttendancePenaltyEvaluationService} for why there is no production caller) is
 * responsible for sourcing them:
 * <ul>
 *   <li>{@code lateMinutes} — {@code Attendance.lateByMinutes} for this date (same value already
 *       copied onto {@code AttendanceException.minutesLate} by {@code ExceptionService}).</li>
 *   <li>{@code workedMinutes} — {@code Attendance.workedMinutes} for this date.</li>
 *   <li>{@code effectiveHoursPercent} — {@code workedMinutes} as a percentage of the employee's
 *       assigned {@code Shift} duration for this date; {@code null} when the employee has no
 *       assigned shift or no attendance row for the date.</li>
 *   <li>{@code lateArrivalCountInPeriod} / {@code missingLogCountInPeriod} — count of
 *       {@code AttendanceException} rows of the matching type for this employee within the
 *       policy's configured exemption period (the calendar month containing {@code attendanceDate}
 *       — the only cycle the approved screenshots demonstrate).</li>
 *   <li>{@code lateArrivalAlsoOccurredSameDay} / {@code workHoursShortageAlsoOccurredSameDay} —
 *       whether a sibling {@code AttendanceException} of the other type exists for the same
 *       employee+date, backing the Work Hours Shortage section's "when both occur on the same
 *       day" same-day-interaction settings.</li>
 * </ul>
 */
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PolicyEvaluationContext {

    private UUID employeeUserId;
    private LocalDate attendanceDate;
    private String discrepancyType;

    // The employee's assigned PenalisationPolicy.id (Employee.penalisationPolicy) — lets the
    // engine scope its effective-version lookup to this specific policy instead of "whichever
    // version is effective anywhere" (see ConfiguredAttendancePolicyEngine). Null falls back to
    // the legacy global lookup, so existing single-policy callers/tests are unaffected.
    private UUID assignedPolicyId;

    // "Today" per the caller's configured timezone — needed to evaluate the buffer period
    // (Section 8) against attendanceDate without the engine re-deriving "now" itself.
    private LocalDate evaluationDate;

    // True when the employee's lastWorkingDay is on/after attendanceDate — backs the
    // notice-period override (Section 9).
    private boolean underNoticePeriod;

    // A pending/approved regularization for this employee+date is grounds for EXEMPT under a
    // real policy — carried here so a future policy engine doesn't need to re-query for it.
    private boolean hasPendingRegularization;
    private boolean hasApprovedRegularization;

    // ── Attendance facts — see class javadoc for exactly where each comes from ──
    private Integer lateMinutes;
    private Integer workedMinutes;
    private Double effectiveHoursPercent;
    private Integer lateArrivalCountInPeriod;
    private Integer missingLogCountInPeriod;
    private boolean lateArrivalAlsoOccurredSameDay;
    private boolean workHoursShortageAlsoOccurredSameDay;

    // ── Phase 2 ──
    // Sum of grace-excluded late minutes across every LATE_ARRIVAL occurrence in the policy's
    // configured cycle, inclusive of this occurrence — backs Late Arrival's Total Hours basis
    // (Section 25/29). Null when the fact wasn't computed (e.g. basis is NUMBER_OF_INCIDENTS).
    private Integer lateMinutesTotalInPeriod;

    // True when this late arrival coincides with an unresolved missing-log occurrence for the
    // employee (Section 33) — set by the caller, never re-derived by the engine.
    private boolean lateArrivalCausedByMissingLog;

    // ── Phase 3 ──
    // The Work Hours Shortage tier-matching fact — distinct from effectiveHoursPercent above,
    // which stays Effective-Hours-only and keeps backing No Attendance's no-show rule, Missing
    // Logs' ignore-rule, and Late Arrival's ignore-when-effective-hours-met exactly as before.
    // This one honors the effective version's basis (Effective/Gross), shift-exclusion, and
    // daily/weekly/monthly frequency (see WorkHoursShortageCalculationService) — the ONLY fact
    // ConfiguredAttendancePolicyEngine#evaluateWorkHoursShortage's tier matching reads.
    private Double workHoursShortagePercent;

    // ── PN-05 ──
    // Minutes between the check-out and the snapshotted shift's scheduled end (EARLY_DEPARTURE).
    private Integer earlyMinutes;
    // Occurrences in the policy's Early Going cycle beyond its grace, inclusive of this one, not
    // counting days an approved Partial Day (leaving early) request or regularization covers.
    private Integer earlyGoingCountInPeriod;
    // An approved Partial Day request with mode LEAVING_EARLY exists for this date: the day is
    // exempt from the Early Going rule.
    private boolean hasApprovedLeavingEarlyRequest;
    // Total break minutes for the day (EXCESS_BREAK) and the running count of over-limit days in
    // the cycle, inclusive of this one.
    private Integer breakMinutes;
    private Integer excessBreakCountInPeriod;

    // NO_ATTENDANCE only: the share of the day (0 to 1) approved leave doesn't cover — 0.5 on a half-day leave. The
    // No Attendance deduction is scaled by it; 0 means leave covers the whole day. Null = the whole day (no leave).
    private java.math.BigDecimal noAttendanceDayShare;
}
