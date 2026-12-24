package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.attendance.PolicyDecision;
import com.nforce.onehr.dto.attendance.PolicyDecisionType;
import com.nforce.onehr.dto.attendance.PolicyEvaluationContext;
import com.nforce.onehr.dto.attendance.WorkingDaySchedule;
import com.nforce.onehr.dto.exceptions.ExceptionResponse;
import com.nforce.onehr.entity.*;
import java.math.BigDecimal;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.util.WorkHoursCalculator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class ExceptionService {

    private static final Set<String> PENDING_REGULARIZATION_STATUSES = Set.of("PENDING", "PARTIALLY_APPROVED");
    // The one allowed-late privilege: ShiftVersion.lateGraceMinutes, already folded into this by
    // AttendanceInterpretationService/AttendanceService/RegularizationService when they compute
    // Attendance.status. Never re-derive "genuinely late" from the raw, no-forgiveness
    // lateByMinutes figure here — see detectExceptions' own comment on why.
    private static final String STATUS_LATE = "LATE";

    // Still detected and evaluated against the Penalization Policy exactly as before (see
    // detectExceptions/runScheduledPenaltyEvaluation) — these just no longer surface as
    // rows on the Exception Dashboard itself, per explicit request. Removing an entry here only
    // changes what getExceptionsForCaller returns, never what gets detected or penalized.
    private static final Set<String> HIDDEN_FROM_EXCEPTION_DASHBOARD = Set.of(
            ExceptionType.NO_ATTENDANCE, ExceptionType.LEAVE_ATTENDANCE_CONFLICT,
            // Surfaced on Regularize & Cancel Penalties instead (see AttendancePenaltyService#list).
            ExceptionType.EARLY_DEPARTURE, ExceptionType.EXCESS_BREAK);

    // Every exception type emailed exclusively by the scheduled job (notifyUnnotifiedExceptions),
    // never immediately on detection — see that method's own javadoc. LEAVE_ATTENDANCE_CONFLICT
    // used to be a deliberate exception, emailed synchronously the moment an HR Admin/Manager
    // opened the Exceptions dashboard and first detected it — which meant an employee could be
    // emailed same-day, and once per admin who happened to view the dashboard before the row
    // existed yet, instead of exactly once the following day like every other exception type.
    // Folded in here to get the same once-per-row, notifiedAt-gated guarantee.
    // How far back notifyUnnotifiedExceptions looks for rows still waiting on an email — i.e. how
    // long a failed send keeps being retried (once per nightly run) before it's given up on.
    private static final int NOTIFY_RETRY_WINDOW_DAYS = 7;
    /** Pause after each scheduled email so the job stays under Resend's 10 requests/second limit. */
    private static final long EMAIL_SEND_GAP_MS = 120;

    private static final Set<String> SCHEDULED_EMAIL_TYPES = Set.of(
            ExceptionType.LATE_ARRIVAL, ExceptionType.MISSING_PUNCH,
            ExceptionType.NO_ATTENDANCE, ExceptionType.WORK_HOURS_SHORTAGE,
            ExceptionType.LEAVE_ATTENDANCE_CONFLICT);

    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final AttendanceExceptionRepository attendanceExceptionRepository;
    private final AttendanceRepository attendanceRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final RegularizationRequestRepository regularizationRequestRepository;
    private final AttendanceProperties attendanceProperties;
    private final EmailService emailService;
    private final AttendancePenaltyEvaluationService attendancePenaltyEvaluationService;
    private final WorkingDayService workingDayService;
    private final HolidayRepository holidayRepository;
    private final PenalizationPolicyResolutionService penalizationPolicyResolutionService;
    private final ExpectedWorkHoursService expectedWorkHoursService;
    private final WorkHoursShortageCalculationService workHoursShortageCalculationService;
    private final AttendancePolicyEngine attendancePolicyEngine;
    private final AttendancePenaltyRepository attendancePenaltyRepository;
    private final AttendancePenaltyService attendancePenaltyService;
    // Resolves a Shift's timing for a SPECIFIC date (Shift Versioning) — see its own Javadoc.
    private final ShiftVersionResolver shiftVersionResolver;
    // Only for resolveSnapshotShift's historical Attendance.shiftId lookup below — never for
    // resolving an employee's current/live Shift.
    private final ShiftRepository shiftRepository;
    private final EffectivePermissionService effectivePermissionService;
    private final PlatformTransactionManager transactionManager;
    // PN-05: Partial Day (leaving early) exemption and the Excess Break rule's daily total.
    private final AttendanceRequestRepository attendanceRequestRepository;
    private final AttendanceBreakCalculator attendanceBreakCalculator;
    private final EarlyWarningService earlyWarningService;

    /**
     * Gap-033/034: every discrepancy type a corrected Attendance record could invalidate — a
     * regularization approval rewrites checkInAt/checkOutAt/lateByMinutes/workedMinutes/status for
     * the whole day, so any of these four could no longer hold. Deliberately excludes
     * LEAVE_ATTENDANCE_CONFLICT (a punch *during* approved leave is a fact regularization can never
     * retract — see detectExceptions' own javadoc on why that type is never gated the same way as
     * the other four).
     */
    public static final Set<String> REGULARIZATION_REEVALUATION_TYPES = Set.of(
            ExceptionType.LATE_ARRIVAL, ExceptionType.MISSING_PUNCH,
            ExceptionType.WORK_HOURS_SHORTAGE, ExceptionType.NO_ATTENDANCE,
            // PN-05: a corrected check-out / punch set can also clear an early-going or excess-break day.
            ExceptionType.EARLY_DEPARTURE, ExceptionType.EXCESS_BREAK);

    /** PN-05: approving a Partial Day (leaving early) request exempts that day from the Early Going rule. */
    public static final Set<String> PARTIAL_DAY_REEVALUATION_TYPES = Set.of(ExceptionType.EARLY_DEPARTURE);

    /**
     * Gap-034: leave approval only ever changes what an employee was *expected* to work (via
     * {@link ExpectedWorkHoursService#adjustedExpectedMinutes}) or whether the day counts as a
     * working day at all — it never touches what was actually punched, so LATE_ARRIVAL/MISSING_PUNCH
     * are deliberately excluded here even though they're in {@link #REGULARIZATION_REEVALUATION_TYPES}.
     */
    static final Set<String> LEAVE_REEVALUATION_TYPES = Set.of(
            ExceptionType.WORK_HOURS_SHORTAGE, ExceptionType.NO_ATTENDANCE);

    /**
     * HR Admin + Super Admin see company-wide exceptions; Manager sees only current
     * direct reports (via EmployeeManagerHistory). Scope is resolved from the caller's
     * exceptions:VIEW permissions only — never client-supplied. ALL takes precedence over TEAM
     * for any user holding both roles.
     *
     * This dashboard is an individual-contributor view only: an exception subject must
     * be an ordinary employee: none of MANAGER/HR_ADMIN/SUPER_ADMIN and no current direct
     * reports (see UserRepository.findAttendancePolicySubjectIds(); no EMPLOYEE role row is
     * required). Admin/HR/Manager accounts never appear as exception subjects, company-wide or as
     * a direct report, even though they punch in/out like everyone else or their own attendance
     * would otherwise qualify.
     */
    @Transactional
    public List<ExceptionResponse> getExceptionsForCaller(String actorEmail, LocalDate from, LocalDate to) {
        List<UUID> scopeIds = resolveCallerScopeIds(actorEmail, "exceptions");

        detectExceptions(scopeIds, from, to);

        List<AttendanceException> exceptions = attendanceExceptionRepository
                .findByEmployeeUserIdInAndExceptionDateBetweenOrderByExceptionDateDescCreatedAtDesc(scopeIds, from, to);

        List<ExceptionResponse> responses = exceptions.stream()
                .filter(e -> !HIDDEN_FROM_EXCEPTION_DASHBOARD.contains(e.getExceptionType()))
                .map(this::toResponse)
                .collect(Collectors.toCollection(java.util.ArrayList::new));
        responses.sort(Comparator.comparing(ExceptionResponse::getExceptionDate)
                .thenComparing(ExceptionResponse::getDetectedAt)
                .reversed());
        return responses;
    }

    /**
     * Runs the same detection/evaluation pass {@link #getExceptionsForCaller} runs on every
     * Exceptions dashboard load, for the same caller scope, without building the dashboard's
     * response — used by Regularize &amp; Cancel Penalties so its list reflects the latest late
     * arrivals / early departures / missing punches even when nobody has opened the Exceptions
     * dashboard since they happened and the nightly job hasn't run yet.
     */
    public void detectForCaller(String actorEmail, LocalDate from, LocalDate to) {
        TransactionTemplate resolveTx = new TransactionTemplate(transactionManager);
        List<UUID> scopeIds = resolveTx.execute(s -> resolveCallerScopeIds(actorEmail, "attendance"));
        if (scopeIds == null || scopeIds.isEmpty()) return;
        // For HR this is every employee. Doing them all in one transaction ran into the 30s transaction timeout, so
        // the Regularize & Cancel Penalties page never loaded ("unexpected error"). So: a small batch per
        // transaction, one failed batch costs only itself, and the pass stops once the time budget is spent; the
        // nightly evaluation picks up whatever was left, so the page still opens fast.
        TransactionTemplate batchTx = new TransactionTemplate(transactionManager);
        batchTx.setTimeout(120);
        long deadline = System.nanoTime() + DETECT_TIME_BUDGET_NANOS;
        for (int i = 0; i < scopeIds.size(); i += DETECT_BATCH_SIZE) {
            if (System.nanoTime() > deadline) {
                log.warn("Penalty detection for {} stopped at {} of {} employees (time budget); the nightly run covers the rest",
                        actorEmail, i, scopeIds.size());
                break;
            }
            List<UUID> batch = scopeIds.subList(i, Math.min(i + DETECT_BATCH_SIZE, scopeIds.size()));
            try {
                batchTx.executeWithoutResult(s -> detectExceptions(batch, from, to));
            } catch (RuntimeException e) {
                log.error("Penalty detection failed for a batch of {} employees ({} to {}); skipped for this view", batch.size(), from, to, e);
            }
        }
    }

    private static final int DETECT_BATCH_SIZE = 25;
    private static final long DETECT_TIME_BUDGET_NANOS = 20_000_000_000L;

    /**
     * {@code module}:VIEW:ALL (seeded: HR_ADMIN, SUPER_ADMIN) is company-wide; :TEAM (adds MANAGER)
     * is current direct reports; neither is denied. The Exceptions dashboard checks the exceptions
     * module, the Penalties screen's detection pass ({@link #detectForCaller}) the attendance module
     * its endpoint is gated on — both seeded identically, so system roles behave exactly as before.
     */
    private List<UUID> resolveCallerScopeIds(String actorEmail, String module) {
        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
        Set<UUID> employeeRoleIds = userRepository.findAttendancePolicySubjectIds();

        if (effectivePermissionService.hasAuthority(actor, module + ":VIEW:ALL")) {
            return new java.util.ArrayList<>(employeeRoleIds);
        } else if (effectivePermissionService.hasAuthority(actor, module + ":VIEW:TEAM")) {
            return historyRepository.findByManagerUserIdAndEffectiveToIsNull(actor.getId()).stream()
                    .map(EmployeeManagerHistory::getEmployeeUserId)
                    .filter(employeeRoleIds::contains)
                    .collect(Collectors.toList());
        }
        throw new AccessDeniedException("Not authorized to view exceptions");
    }

    /**
     * Section 45's background-processing entry point: the same detection/evaluation pipeline
     * {@link #getExceptionsForCaller} already runs on every dashboard load, but company-wide and
     * on a schedule (see {@code PenaltyEvaluationScheduler}) — so a Penalization Policy match is
     * never missed just because nobody opened the Exceptions/Penalties dashboard that day. Looks
     * back {@code lookbackDays} calendar days from yesterday (never "today", an in-progress day),
     * which must comfortably cover the longest configured buffer period + exemption cycle for any
     * policy still evaluating pending occurrences.
     *
     * <p>Scope is every non-deleted account of any role (so Managers/HR/Super Admins are emailed
     * too), whereas the dashboard and penalties stay EMPLOYEE-only — see {@link #evaluatePolicy}.
     * Section 8: deliberately NOT narrowed to {@code User.active},
     * which cannot reliably distinguish a genuine termination from any other reason an admin might
     * deactivate someone (see {@link #isPastEmploymentTermination}'s javadoc). "No new penalty
     * after a genuine termination" is enforced precisely, per-date, at {@link #evaluatePolicy}
     * instead — the correct place, since it's the one signal (Employee#lastWorkingDay) actually
     * meant to record employment end, and it applies uniformly to this scheduled path and the
     * dashboard-triggered one.
     *
     * <p>One transaction per employee, deliberately NOT one for the whole run: the app-wide
     * spring.transaction.default-timeout (30s) cut the single company-wide transaction off
     * mid-detection every night, rolling back every exception and penalty it had found — nobody
     * was penalized from mid-October on. Per employee, one slow or failing employee costs only
     * their own evaluation, and everyone else's commits.
     */
    public void runScheduledPenaltyEvaluation(int lookbackDays) {
        LocalDate today = LocalDateTime.now(ZoneId.of(attendanceProperties.getZone())).toLocalDate();
        LocalDate to = today.minusDays(1);
        LocalDate from = to.minusDays(Math.max(lookbackDays, 1) - 1L);
        if (to.isBefore(from)) {
            return;
        }
        // Every role, not just EMPLOYEE-only accounts: this run is what emails the employee (and CCs
        // their manager) about a missing check-out etc., and Managers/HR/Super Admins punch in too.
        // Penalties stay EMPLOYEE-only — see evaluatePolicy.
        Set<UUID> scopeIds = userRepository.findAllNonDeletedUserIds();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        // ponytail: 5 min per employee is generous for a 60-day window; raise if a backlog after downtime needs more.
        tx.setTimeout(300);
        int failed = 0;
        for (UUID employeeId : scopeIds) {
            try {
                tx.executeWithoutResult(s -> {
                    detectExceptions(List.of(employeeId), from, to);
                    applyPenaltiesPastBuffer(employeeId, today);
                });
            } catch (RuntimeException e) {
                failed++;
                log.error("Scheduled penalty evaluation failed for employee {} ({} to {}) — retried on the next run",
                        employeeId, from, to, e);
            }
        }
        if (failed > 0) {
            log.warn("Scheduled penalty evaluation: {} of {} account(s) failed", failed, scopeIds.size());
        }
    }

    /**
     * Reads real attendance_records for the scope/date range and upserts all exception
     * types into attendance_exceptions:
     *  - LATE_ARRIVAL: the check-in was already flagged late by AttendanceService against
     *    the same shift-start/grace configuration — reused here rather than re-derived.
     *  - MISSING_PUNCH: a past day (never today, which may still legitimately be open) has
     *    a check-in but no check-out.
     *  - LEAVE_ATTENDANCE_CONFLICT: an approved leave request covers the same day a
     *    check-in was also recorded.
     *
     * <p>The moment a discrepancy is first detected, {@code upsertException} also evaluates it
     * against the configured Penalization Policy (see {@link #evaluatePolicy}) — this dashboard
     * load (HR/Super Admin viewing company-wide exceptions, or a Manager viewing their team's) is
     * the existing, already-invoked production trigger; no scheduler is introduced.
     *
     * <p>LATE_ARRIVAL and MISSING_PUNCH are both gated against {@link WorkingDayService}'s
     * "was this employee actually expected to work this date" set — the same non-working-day
     * exclusion (holiday, weekly off, approved full-day leave) {@link #detectNoAttendanceAndShortage}
     * already applies for its own two exception types. Without it, a punch on an optional/overtime
     * work day that happens to read as "late" against normal shift-start, or a forgotten checkout
     * on a day nobody was expected to work, would incorrectly become a penalty candidate — nothing
     * upstream in {@code AttendanceService}'s {@code lateByMinutes}/{@code isMissingCheckOut}
     * computation is itself aware of holidays/week-offs. LEAVE_ATTENDANCE_CONFLICT is a different
     * concern (a punch *during* approved leave) and is deliberately not gated the same way.
     */
    private void detectExceptions(Collection<UUID> scopeIds, LocalDate from, LocalDate to) {
        List<UUID> scopeIdList = new java.util.ArrayList<>(scopeIds);
        List<Attendance> records = attendanceRepository.findByEmployeeUserIdInAndWorkDateBetween(scopeIdList, from, to);

        LocalDate today = LocalDateTime.now(ZoneId.of(attendanceProperties.getZone())).toLocalDate();

        List<LeaveRequest> approvedLeave = leaveRequestRepository
                .findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        scopeIdList, "APPROVED", to, from);

        Set<String> leaveCoveredDays = approvedLeave.stream()
                .flatMap(leave -> leave.getStartDate().datesUntil(leave.getEndDate().plusDays(1))
                        .map(date -> leave.getEmployeeUserId() + "|" + date))
                .collect(Collectors.toSet());

        List<Employee> employees = employeeRepository.findAllByIdWithScheduleDetails(scopeIdList);

        // Unclamped [from, to] — deliberately not reusing detectNoAttendanceAndShortage's own
        // yesterday-clamped range below, since a late arrival can legitimately be for *today*.
        Map<UUID, WorkingDaySchedule> workingDaySchedules = workingDayService.computeExpectedWorkingDaysBulk(employees, from, to);

        Map<UUID, Employee> employeeById = employees.stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e, (a, b) -> a));

        for (Attendance record : records) {
            WorkingDaySchedule schedule = workingDaySchedules.get(record.getEmployeeUserId());
            boolean isWorkingDay = schedule != null && schedule.getWorkingDates().contains(record.getWorkDate());

            // Gated on Attendance.status == LATE, NOT `lateByMinutes > 0`. There is exactly one
            // allowed-late privilege — ShiftVersion.lateGraceMinutes — and it is already folded
            // into `status` by AttendanceInterpretationService's isLate formula (shiftStart +
            // grace). `lateByMinutes` is deliberately left as the raw, no-forgiveness minutes
            // (an employee-facing display/audit figure only — see its own Javadoc); gating on it
            // directly would create a LATE_ARRIVAL incident, and count it toward the "every 3rd
            // late arrival" threshold, for an arrival still within the employee's allowed-late
            // privilege, contradicting that privilege's whole purpose.
            if (isWorkingDay && STATUS_LATE.equals(record.getStatus())) {
                // Resolved from THIS record's own snapshotted shiftId (never the employee's
                // current/live Shift) — an employee reassigned since this historical date must
                // never change what "expected start" this already-decided LATE_ARRIVAL displays.
                // Null (legacy row, no snapshot) means "cannot be evaluated" — the exception is
                // still raised (the LATE decision itself is independent and already final), just
                // without a resolvable expected-start figure, same as MISSING_PUNCH/
                // LEAVE_ATTENDANCE_CONFLICT below already pass null for fields they can't supply.
                LocalTime expectedShiftStart = resolveSnapshotShift(record)
                        .map(shift -> shiftVersionResolver.resolve(shift, record.getWorkDate()).getStartTime())
                        .orElse(null);
                upsertException(record, ExceptionType.LATE_ARRIVAL,
                        expectedShiftStart, record.getCheckInAt().toLocalTime(),
                        record.getLateByMinutes());
            }
            if (isWorkingDay && record.isMissingCheckOut() && record.getWorkDate().isBefore(today)) {
                upsertException(record, ExceptionType.MISSING_PUNCH,
                        null, record.getCheckInAt().toLocalTime(), null);
            }
            // Past days only, same as MISSING_PUNCH: today's check-out may still be followed by
            // another session. Measured against THIS record's snapshotted shift, never the
            // employee's current one; a legacy row with no snapshot can't be evaluated and is
            // skipped rather than guessed at.
            if (isWorkingDay && record.getCheckOutAt() != null && record.getWorkDate().isBefore(today)) {
                resolveSnapshotShift(record)
                        .map(shift -> shiftVersionResolver.resolve(shift, record.getWorkDate()))
                        .ifPresent(version -> {
                            // Overnight-aware, same rule as ShiftDayPolicy#shiftEndAt: an end not
                            // after the start rolls into the next calendar day.
                            LocalDate endDate = !version.getEndTime().isAfter(version.getStartTime())
                                    ? record.getWorkDate().plusDays(1) : record.getWorkDate();
                            LocalDateTime shiftEnd = LocalDateTime.of(endDate, version.getEndTime());
                            if (record.getCheckOutAt().isBefore(shiftEnd)) {
                                // PN-05: minutesLate holds the minutes left before the shift end for this
                                // type - the Early Going rule's grace and exempt count are measured on it.
                                upsertException(record, ExceptionType.EARLY_DEPARTURE,
                                        version.getEndTime(), record.getCheckOutAt().toLocalTime(),
                                        (int) java.time.Duration.between(record.getCheckOutAt(), shiftEnd).toMinutes());
                            }
                        });
            }
            // PN-05 Excess Break: only for employees whose effective policy has the rule on, past
            // days with a closed day (a still-open day may yet gain more punches).
            if (isWorkingDay && record.getCheckOutAt() != null && record.getWorkDate().isBefore(today)) {
                Employee breakEmployee = employeeById.get(record.getEmployeeUserId());
                PenalizationPolicyVersion breakPolicy = breakEmployee == null ? null
                        : penalizationPolicyResolutionService.resolveEffectiveVersionForEmployee(breakEmployee, record.getWorkDate());
                if (breakPolicy != null && breakPolicy.isExcessBreakEnabled() && breakPolicy.getEbMaxBreakMinutes() != null) {
                    int breakMinutes = attendanceBreakCalculator.breakMinutes(
                            record.getEmployeeUserId(), record.getId(), record.getWorkDate());
                    if (breakMinutes > breakPolicy.getEbMaxBreakMinutes()) {
                        // minutesLate holds the minutes over the limit for this type.
                        upsertException(record, ExceptionType.EXCESS_BREAK, null, null,
                                breakMinutes - breakPolicy.getEbMaxBreakMinutes());
                    }
                }
            }
            if (record.getCheckInAt() != null && leaveCoveredDays.contains(record.getEmployeeUserId() + "|" + record.getWorkDate())) {
                upsertException(record, ExceptionType.LEAVE_ATTENDANCE_CONFLICT,
                        null, record.getCheckInAt().toLocalTime(), null);
            }
        }

        detectNoAttendanceAndShortage(scopeIdList, records, from, to, today);
    }

    /**
     * NO_ATTENDANCE (Section 10) and WORK_HOURS_SHORTAGE (Section 18) both require comparing an
     * expected working day against what actually happened — the loop above can never produce
     * either one since it only ever iterates {@code Attendance} rows that already exist (see
     * {@code ExceptionType}'s "reserved" javadoc). Reuses {@link WorkingDayService} — the existing
     * "how many days was this employee expected to work" source of truth already used by Team
     * Effort/Punctuality — instead of inventing a second expected-working-day calculation.
     *
     * <p>Never evaluated for "today" (an in-progress day isn't a discrepancy yet, matching the
     * existing MISSING_PUNCH convention).
     */
    private void detectNoAttendanceAndShortage(List<UUID> scopeIdList, List<Attendance> records,
                                                LocalDate from, LocalDate to, LocalDate today) {
        LocalDate rangeEnd = to.isBefore(today) ? to : today.minusDays(1);
        if (rangeEnd.isBefore(from)) {
            return;
        }
        List<Employee> employees = employeeRepository.findAllByIdWithScheduleDetails(scopeIdList);
        Map<UUID, WorkingDaySchedule> schedules = workingDayService.computeExpectedWorkingDaysBulk(employees, from, rangeEnd);
        Map<String, LeaveRequest> partialHourLeaveByEmployeeDate =
                expectedWorkHoursService.loadPartialHourLeaveByEmployeeDate(scopeIdList, from, rangeEnd);

        Map<String, Attendance> byEmployeeDate = records.stream()
                .collect(Collectors.toMap(r -> r.getEmployeeUserId() + "|" + r.getWorkDate(), r -> r, (a, b) -> a));

        for (Employee employee : employees) {
            WorkingDaySchedule schedule = schedules.get(employee.getUserId());
            if (schedule == null) {
                continue;
            }
            // Resolved once per employee (matching detectAdjoiningPenalties' own convention) —
            // decides which detection MODE runs for this whole pass; evaluatePolicy still resolves
            // the precise per-date version for the actual penalty math regardless.
            PenalizationPolicyVersion version = penalizationPolicyResolutionService.resolveEffectiveVersionForEmployee(employee, rangeEnd);
            boolean cyclicFrequency = version != null
                    && ("WEEK".equals(version.getWhsDeductionPeriod()) || "MONTH".equals(version.getWhsDeductionPeriod()));
            boolean missingLogShortageEnabled = version != null && version.isWhsPenalizeShortageCausedByMissingLogsEnabled();

            for (LocalDate date : schedule.getWorkingDates()) {
                Attendance existing = byEmployeeDate.get(employee.getUserId() + "|" + date);
                if (existing == null) {
                    // No punch at all — build a transient (never persisted) Attendance carrying
                    // just enough for upsertException/evaluatePolicy to work from; workedMinutes
                    // is 0, matching "1h30m against a threshold" style facts elsewhere.
                    Attendance noAttendance = Attendance.builder()
                            .employeeUserId(employee.getUserId()).workDate(date).workedMinutes(0).build();
                    upsertException(noAttendance, ExceptionType.NO_ATTENDANCE, null, null, null);
                } else if (cyclicFrequency) {
                    // WEEK/MONTH frequency is evaluated once per cycle, not per day — see
                    // detectCyclicWorkHoursShortage below.
                } else if (existing.getCheckOutAt() != null && existing.getWorkedMinutes() != null) {
                    // Expected minutes are reduced (not removed — see WorkingDayService) by any
                    // approved hourly/quarter-day leave on this date, so a shortage is only flagged
                    // against what the employee was actually still expected to work.
                    Long expectedMinutes = expectedWorkHoursService.adjustedExpectedMinutes(
                            employee, date, partialHourLeaveByEmployeeDate.get(employee.getUserId() + "|" + date));
                    if (expectedMinutes != null && existing.getWorkedMinutes() < expectedMinutes) {
                        // Resolved from THIS record's own snapshotted shiftId (never the
                        // employee's current/live Shift) — an employee reassigned since this
                        // historical date must never change what "expected end" an
                        // already-decided shortage displays. Null (legacy row) means "cannot be
                        // evaluated" for display only; the shortage itself was already decided
                        // above from expectedMinutes, which is independently date-correct (see
                        // ExpectedWorkHoursService#shiftMinutes).
                        LocalTime expectedShiftEnd = resolveSnapshotShift(existing)
                                .map(shift -> shiftVersionResolver.resolve(shift, date).getEndTime())
                                .orElse(null);
                        upsertException(existing, ExceptionType.WORK_HOURS_SHORTAGE,
                                expectedShiftEnd, existing.getCheckOutAt().toLocalTime(), null);
                    }
                } else if (missingLogShortageEnabled && existing.isMissingCheckOut()) {
                    // Section 10 (Phase 3): a missing check-out is a candidate shortage day only
                    // when explicitly opted in — evaluatePolicy treats it as 0 worked minutes.
                    Long expectedMinutes = expectedWorkHoursService.adjustedExpectedMinutes(
                            employee, date, partialHourLeaveByEmployeeDate.get(employee.getUserId() + "|" + date));
                    if (expectedMinutes != null && expectedMinutes > 0) {
                        upsertException(existing, ExceptionType.WORK_HOURS_SHORTAGE, null, null, null);
                    }
                }
            }

            // A day only partly on leave (a half day, quarter day or hours) with no punch at all is still No
            // Attendance for the rest of it; the engine charges only that share (noAttendanceDayShare). Nothing
            // else is looked for on these days. Skipped when partial leaves together cover the whole day.
            for (LocalDate date : schedule.getPartialLeaveDates()) {
                if (byEmployeeDate.containsKey(employee.getUserId() + "|" + date)
                        || expectedWorkHoursService.unaccountedDayShare(employee, date).signum() <= 0) {
                    continue;
                }
                upsertException(syntheticNoAttendanceRecord(employee, date), ExceptionType.NO_ATTENDANCE, null, null, null);
            }
        }

        detectCyclicWorkHoursShortage(employees, from, rangeEnd);
        detectAdjoiningPenalties(employees, schedules, byEmployeeDate, from, rangeEnd);
    }

    /**
     * Section 5 (Phase 3): WEEK/MONTH Work Hours Shortage frequency — evaluated once on the
     * cycle's own last calendar day (not necessarily a working day itself; the aggregate inside
     * {@link WorkHoursShortageCalculationService} only counts the cycle's actual working days),
     * so exactly one {@code AttendanceException} row (and one penalty evaluation) results per
     * cycle rather than one per day.
     */
    private void detectCyclicWorkHoursShortage(List<Employee> employees, LocalDate from, LocalDate to) {
        for (Employee employee : employees) {
            PenalizationPolicyVersion version = penalizationPolicyResolutionService.resolveEffectiveVersionForEmployee(employee, to);
            if (version == null || !version.isWorkHoursShortageEnabled()) {
                continue;
            }
            String period = version.getWhsDeductionPeriod();
            if (!"WEEK".equals(period) && !"MONTH".equals(period)) {
                continue;
            }
            for (LocalDate date : from.datesUntil(to.plusDays(1)).toList()) {
                LocalDate[] cycle = cyclePeriod(date, period);
                if (!date.equals(cycle[1])) {
                    continue; // only the cycle's last calendar day triggers evaluation
                }
                Double percent = workHoursShortageCalculationService.computeShortagePercent(employee, date, version);
                // Cheap pre-filter mirroring the DAY-mode gate ("worked < expected") — avoids an
                // exception row (and a full policy evaluation) for a cycle with no shortfall at all.
                if (percent == null || percent >= 100.0) {
                    continue;
                }
                Attendance synthetic = Attendance.builder()
                        .employeeUserId(employee.getUserId()).workDate(date).build();
                upsertException(synthetic, ExceptionType.WORK_HOURS_SHORTAGE, null, null, null);
            }
        }
    }

    /**
     * Section 12/13: No Attendance's adjoining-holiday/adjoining-week-off "sandwich" rules —
     * explicitly called out as NOT implemented in Phase 1 (no multi-day look-around detection
     * existed anywhere in this codebase). When enabled and the configured condition is met, the
     * holiday/week-off date itself becomes an ADDITIONAL {@code NO_ATTENDANCE} occurrence — the
     * same evaluation path {@link #detectNoAttendanceAndShortage} already uses, not a second one.
     *
     * <p>Scoped to the requested {@code [from, to]} window only — a holiday/week-off whose
     * adjoining no-attendance day(s) fall outside that window is not evaluated this call (the
     * scheduled background job's wide rolling lookback window means this is not a practical gap
     * for anything but a boundary date).
     *
     * <p>Simplification, disclosed: a multi-day holiday block (consecutive {@code Holiday} rows)
     * is evaluated per individual date, not as one merged block.
     */
    private void detectAdjoiningPenalties(List<Employee> employees, Map<UUID, WorkingDaySchedule> schedules,
                                           Map<String, Attendance> byEmployeeDate, LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            return;
        }
        Map<UUID, Set<LocalDate>> holidaysByLocation = loadHolidayDatesByLocation(employees, from, to);
        Map<String, Boolean> halfDayByEmployeeDate = loadHalfDayLeaveByEmployeeDate(employees, from, to);
        // Phase 3: the SAME batch-resolved, effective-dated weekly-off path schedules (above) was
        // built from — resolved per date below, never once for the whole range, so a policy
        // reassignment or definition edit partway through [from, to] is reflected exactly where it
        // takes effect. See WorkingDayService#weeklyOffDaysResolver's own Javadoc.
        WorkingDayService.WeeklyOffBatchResolver offDaysResolver = workingDayService.weeklyOffDaysResolver(
                employees.stream().map(Employee::getUserId).collect(Collectors.toSet()));

        for (Employee employee : employees) {
            WorkingDaySchedule schedule = schedules.get(employee.getUserId());
            if (schedule == null) {
                continue;
            }
            PenalizationPolicyVersion version = penalizationPolicyResolutionService.resolveEffectiveVersionForEmployee(employee, to);
            if (version == null || (!version.isNaAdjoiningHolidayEnabled() && !version.isNaAdjoiningWeekoffEnabled())) {
                continue;
            }
            Set<LocalDate> holidayDates = employee.getLocation() != null
                    ? holidaysByLocation.getOrDefault(employee.getLocation().getId(), Set.of()) : Set.of();

            for (LocalDate date : from.datesUntil(to.plusDays(1)).toList()) {
                Set<DayOfWeek> offDaysOnDate = offDaysResolver.offDaysOn(employee.getUserId(), date);
                if (version.isNaAdjoiningHolidayEnabled() && holidayDates.contains(date)) {
                    evaluateAdjoiningDay(employee, version, date, version.getNaAdjoiningHolidayCondition(),
                            version.getNaAdjoiningHolidayCalendarDayThreshold(), version.isNaAdjoiningHolidayIgnoreHalfDayLeave(),
                            byEmployeeDate, holidayDates, offDaysResolver, halfDayByEmployeeDate);
                }
                if (version.isNaAdjoiningWeekoffEnabled() && offDaysOnDate.contains(date.getDayOfWeek()) && !holidayDates.contains(date)) {
                    evaluateAdjoiningDay(employee, version, date, version.getNaAdjoiningWeekoffCondition(),
                            version.getNaAdjoiningWeekoffCalendarDayThreshold(), version.isNaAdjoiningWeekoffIgnoreHalfDayLeave(),
                            byEmployeeDate, holidayDates, offDaysResolver, halfDayByEmployeeDate);
                }
            }
        }
    }

    private void evaluateAdjoiningDay(Employee employee, PenalizationPolicyVersion version, LocalDate specialDate,
                                       String condition, Integer thresholdConfig, boolean ignoreHalfDayLeave,
                                       Map<String, Attendance> byEmployeeDate, Set<LocalDate> holidayDates,
                                       WorkingDayService.WeeklyOffBatchResolver offDaysResolver, Map<String, Boolean> halfDayByEmployeeDate) {
        int threshold = thresholdConfig != null && thresholdConfig > 0 ? thresholdConfig : 1;
        boolean beforeSatisfied = isConsecutiveNoAttendanceRun(employee, specialDate.minusDays(1), -1, threshold,
                byEmployeeDate, holidayDates, offDaysResolver, halfDayByEmployeeDate, ignoreHalfDayLeave);
        boolean afterSatisfied = isConsecutiveNoAttendanceRun(employee, specialDate.plusDays(1), 1, threshold,
                byEmployeeDate, holidayDates, offDaysResolver, halfDayByEmployeeDate, ignoreHalfDayLeave);

        boolean triggered = switch (condition == null ? "ANY" : condition) {
            case "SANDWICHED" -> beforeSatisfied && afterSatisfied;
            case "BEFORE" -> beforeSatisfied;
            case "AFTER" -> afterSatisfied;
            default -> beforeSatisfied || afterSatisfied;
        };
        if (!triggered) {
            return;
        }
        // The holiday/week-off date itself becomes an additional no-attendance occurrence —
        // "sandwiching" a holiday/week-off between absences now also costs the holiday/week-off.
        Attendance synthetic = Attendance.builder()
                .employeeUserId(employee.getUserId()).workDate(specialDate).workedMinutes(0).build();
        upsertException(synthetic, ExceptionType.NO_ATTENDANCE, null, null, null);
    }

    /**
     * {@code count} consecutive calendar days starting at {@code start}, stepping by {@code
     * direction}, that all qualify as "no attendance" for adjoining-rule purposes. Each day's own
     * weekly-off status is resolved independently via {@code offDaysResolver} (Phase 3) — a policy
     * reassignment within this short run window is honored exactly where it takes effect, never
     * assumed constant across the whole run.
     */
    private boolean isConsecutiveNoAttendanceRun(Employee employee, LocalDate start, int direction, int count,
                                                  Map<String, Attendance> byEmployeeDate, Set<LocalDate> holidayDates,
                                                  WorkingDayService.WeeklyOffBatchResolver offDaysResolver, Map<String, Boolean> halfDayByEmployeeDate,
                                                  boolean ignoreHalfDayLeave) {
        LocalDate date = start;
        for (int i = 0; i < count; i++) {
            if (employee.getJoiningDate() != null && date.isBefore(employee.getJoiningDate())) {
                return false;
            }
            if (holidayDates.contains(date) || offDaysResolver.offDaysOn(employee.getUserId(), date).contains(date.getDayOfWeek())) {
                return false; // another holiday/week-off breaks the run, not a no-attendance day itself
            }
            String key = employee.getUserId() + "|" + date;
            Boolean halfDay = halfDayByEmployeeDate.get(key);
            if (halfDay != null) {
                if (Boolean.TRUE.equals(halfDay)) {
                    if (ignoreHalfDayLeave) {
                        return false; // a half-day leave breaks the run when configured to be ignored
                    }
                    // else: treated as a no-attendance day for this purpose — continue the run.
                } else {
                    return false; // a full-day leave is a legitimate absence, not a no-attendance day
                }
            } else if (byEmployeeDate.containsKey(key)) {
                return false; // attendance was recorded — not a no-attendance day
            }
            date = date.plusDays(direction);
        }
        return true;
    }

    private Map<UUID, Set<LocalDate>> loadHolidayDatesByLocation(List<Employee> employees, LocalDate from, LocalDate to) {
        Set<UUID> locationIds = employees.stream()
                .map(e -> e.getLocation() != null ? e.getLocation().getId() : null)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        if (locationIds.isEmpty()) {
            return Map.of();
        }
        return holidayRepository.findByLocation_IdInAndActiveTrue(locationIds).stream()
                .filter(h -> !h.isOptional()) // LV-14: an optional holiday is a working day unless taken (approved leave)
                .filter(h -> !h.getHolidayDate().isBefore(from.minusDays(7)) && !h.getHolidayDate().isAfter(to.plusDays(7)))
                .collect(Collectors.groupingBy(h -> h.getLocation().getId(),
                        Collectors.mapping(com.nforce.onehr.entity.Holiday::getHolidayDate, Collectors.toSet())));
    }

    /** {@code true} = half-day leave, {@code false} = full-day leave, absent = no leave that date. */
    private Map<String, Boolean> loadHalfDayLeaveByEmployeeDate(List<Employee> employees, LocalDate from, LocalDate to) {
        List<UUID> employeeIds = employees.stream().map(Employee::getUserId).toList();
        if (employeeIds.isEmpty()) {
            return Map.of();
        }
        List<LeaveRequest> approvedLeave = leaveRequestRepository
                .findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        employeeIds, "APPROVED", to.plusDays(7), from.minusDays(7));
        // Every approved leave on each employee-date: a date can hold two half-day requests (e.g. Paid Leave in the
        // morning and Unpaid Leave from the afternoon, raised when the balance ran short), which make a full day.
        Map<String, List<LeaveRequest>> byEmployeeDate = new java.util.HashMap<>();
        for (LeaveRequest leave : approvedLeave) {
            LocalDate start = leave.getStartDate().isBefore(from.minusDays(7)) ? from.minusDays(7) : leave.getStartDate();
            LocalDate end = leave.getEndDate().isAfter(to.plusDays(7)) ? to.plusDays(7) : leave.getEndDate();
            if (start.isAfter(end)) {
                continue;
            }
            start.datesUntil(end.plusDays(1)).forEach(date ->
                    byEmployeeDate.computeIfAbsent(leave.getEmployeeUserId() + "|" + date, k -> new ArrayList<>()).add(leave));
        }
        Map<String, Boolean> result = new java.util.HashMap<>();
        byEmployeeDate.forEach((key, leaves) ->
                result.put(key, LeaveOverlap.onlyHalfOn(leaves, LocalDate.parse(key.substring(key.indexOf('|') + 1)))));
        return result;
    }

    // weeklyOffDaysOf was removed (Phase 3) — detectAdjoiningPenalties now resolves weekly-off
    // exclusively through WorkingDayService#weeklyOffDaysResolver, the single shared effective-
    // dated path, instead of a second, independently-duplicated implementation reading
    // Employee.weeklyOffPolicy (a non-authoritative display cache) directly.

    /**
     * Resolves the Shift referenced by {@code record}'s own snapshotted {@code shiftId} — never
     * the employee's current/live assignment — for a historical display or calculation tied to
     * this specific record. Empty for a legacy row with no snapshot (see {@code Attendance
     * .shiftId}'s own Javadoc); callers must treat that as "cannot be evaluated," never fall back
     * to the employee's current Shift. Mirrors {@code AttendanceInterpretationService
     * .resolveShiftContextOrNull}'s identical reasoning/error message for the same class of
     * "references a shift that no longer exists" data-corruption signal.
     */
    private Optional<Shift> resolveSnapshotShift(Attendance record) {
        if (record.getShiftId() == null) {
            return Optional.empty();
        }
        return Optional.of(shiftRepository.findById(record.getShiftId())
                .orElseThrow(() -> new IllegalStateException(
                        "Attendance " + record.getId() + " references shift " + record.getShiftId()
                                + " which no longer exists — Shift deletion should be blocked once any "
                                + "Attendance references it (see OrgService#deleteShift); this indicates "
                                + "data corruption, not a case to fall back from.")));
    }

    private void upsertException(Attendance record, String exceptionType,
                                  LocalTime expectedTime, LocalTime actualTime, Integer minutesLate) {
        UUID employeeUserId = record.getEmployeeUserId();
        LocalDate exceptionDate = record.getWorkDate();
        Optional<AttendanceException> existing = attendanceExceptionRepository
                .findByEmployeeUserIdAndExceptionDateAndExceptionType(employeeUserId, exceptionDate, exceptionType);
        boolean isNew = existing.isEmpty();

        AttendanceException exception = existing.orElseGet(() -> AttendanceException.builder()
                .employeeUserId(employeeUserId)
                .exceptionDate(exceptionDate)
                .exceptionType(exceptionType)
                .build());
        exception.setExpectedTime(expectedTime);
        exception.setActualTime(actualTime);
        exception.setMinutesLate(minutesLate);
        attendanceExceptionRepository.save(exception);

        // Evaluate the configured Penalization Policy once, the moment an exception is first
        // detected — never on later re-detection of the same row (every dashboard load re-runs
        // detectExceptions). AttendancePenaltyEvaluationService has its own defensive duplicate
        // guard regardless (see its class javadoc).
        //
        // Email is handled separately, and deliberately NOT here: detection (this method,
        // reachable from the dashboard-load path) and notification are independent by design; see
        // notifyUnnotifiedExceptions, the scheduled job's own step, which is the only path that
        // ever emails the employee about any exception type, so the email time is never influenced
        // by whether/when anyone opened the dashboard.
        if (isNew) {
            evaluatePolicy(record, exception);
        }
    }

    /** Completes {@code true} when the email was accepted by the provider — or when there is nobody to
     * email at all (retrying that can never succeed) — and {@code false} when the send failed and
     * should be retried. */
    private CompletableFuture<Boolean> notifyEmployee(UUID employeeUserId, String exceptionType, LocalDate exceptionDate,
                                                      LocalTime expectedTime, LocalTime actualTime, Integer minutesLate) {
        Employee employee = employeeRepository.findById(employeeUserId).orElse(null);
        if (employee == null || employee.getUser() == null || employee.getUser().getEmail() == null) {
            return CompletableFuture.completedFuture(true);
        }
        String email = employee.getUser().getEmail();
        String name = employee.getFullName();
        String managerEmail = currentManagerEmail(employeeUserId);
        if (ExceptionType.LATE_ARRIVAL.equals(exceptionType)) {
            return emailService.sendLateArrivalEmail(email, managerEmail, name, exceptionDate, expectedTime, actualTime, minutesLate);
        } else if (ExceptionType.MISSING_PUNCH.equals(exceptionType)) {
            return emailService.sendMissingPunchEmail(email, managerEmail, name, exceptionDate, actualTime);
        } else if (ExceptionType.LEAVE_ATTENDANCE_CONFLICT.equals(exceptionType)) {
            return emailService.sendLeaveAttendanceConflictEmail(email, managerEmail, name, exceptionDate, actualTime);
        } else if (ExceptionType.NO_ATTENDANCE.equals(exceptionType)) {
            return emailService.sendNoAttendanceEmail(email, managerEmail, name, exceptionDate);
        } else if (ExceptionType.WORK_HOURS_SHORTAGE.equals(exceptionType)) {
            return emailService.sendWorkHoursShortageEmail(email, managerEmail, name, exceptionDate, expectedTime, actualTime);
        }
        return CompletableFuture.completedFuture(true);
    }

    /**
     * The one production entry point for emailing an employee about a LATE_ARRIVAL, MISSING_PUNCH,
     * NO_ATTENDANCE, or WORK_HOURS_SHORTAGE occurrence — called exclusively by
     * {@code PenaltyEvaluationScheduler}'s nightly run, never by the dashboard-load path (see
     * {@link #upsertException}). This is what guarantees these four emails go out on a fixed daily
     * schedule with zero manual intervention: whether an occurrence's {@code AttendanceException}
     * row was created just now by this same scheduled run, or hours/days earlier by an HR Admin or
     * Manager opening the Exceptions dashboard, it sits with {@code notifiedAt == null} until this
     * method runs and emails it — detection and notification are intentionally decoupled.
     */
    @Transactional
    public void notifyUnnotifiedExceptions() {
        LocalDate notBefore = LocalDate.now(ZoneId.of(attendanceProperties.getZone())).minusDays(NOTIFY_RETRY_WINDOW_DAYS);
        List<AttendanceException> pending = attendanceExceptionRepository
                .findByExceptionTypeInAndNotifiedAtIsNullAndExceptionDateGreaterThanEqual(
                        new java.util.ArrayList<>(SCHEDULED_EMAIL_TYPES), notBefore);
        LocalDateTime now = LocalDateTime.now();
        int failed = 0;
        for (AttendanceException exception : pending) {
            // Stamped only once the provider accepted the send: a failed one stays un-notified and is
            // retried by the next nightly run, instead of being silently written off. One bad row
            // never stops the rest of the batch.
            try {
                boolean sent = notifyEmployee(exception.getEmployeeUserId(), exception.getExceptionType(),
                        exception.getExceptionDate(), exception.getExpectedTime(), exception.getActualTime(),
                        exception.getMinutesLate()).join();
                if (sent) {
                    exception.setNotifiedAt(now);
                    attendanceExceptionRepository.save(exception);
                } else {
                    failed++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.error("Notification for exception {} ({} on {}) failed — will retry on the next run",
                        exception.getId(), exception.getExceptionType(), exception.getExceptionDate(), e);
            }
            // Resend allows 10 requests/s. Sends are sequential at ~40 ms each, so without a gap this ran
            // ~20/s and was 429'd. 120 ms + send time keeps it near 6/s.
            // ponytail: fixed gap is fine up to ~1,000 emails a night; beyond that, drain in small chunks on a short schedule.
            try {
                Thread.sleep(EMAIL_SEND_GAP_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break; // the rest stay un-notified and retry on the next run
            }
        }
        if (failed > 0) {
            log.warn("{} of {} attendance exception email(s) were not sent — they stay pending and retry on the next nightly run (for {} days)",
                    failed, pending.size(), NOTIFY_RETRY_WINDOW_DAYS);
        }
    }

    /**
     * The one production entry point into the Penalization Policy seam: builds a
     * {@link PolicyEvaluationContext} entirely from facts {@code AttendanceService} already
     * computed (never re-derived here) and hands it to
     * {@link AttendancePenaltyEvaluationService#evaluate}, which calls the configured
     * {@link AttendancePolicyEngine} and persists an {@link AttendancePenalty} only on
     * {@code APPLY_PENALTY}. Every discrepancy type reaches here uniformly — the engine itself,
     * not this method, decides which (if any) configured section applies.
     */
    private void evaluatePolicy(Attendance record, AttendanceException exception) {
        String exceptionType = exception.getExceptionType();
        // The nightly run now detects (and emails) every role, but the Penalization Policy has only
        // ever applied to EMPLOYEE-only accounts — keep it that way.
        // ponytail: one findAttendancePolicySubjectIds() per newly-detected row; cache per run if a big backlog makes it slow.
        if (!userRepository.findAttendancePolicySubjectIds().contains(record.getEmployeeUserId())) {
            return;
        }
        if (isPastEmploymentTermination(record.getEmployeeUserId(), record.getWorkDate())) {
            return;
        }
        PolicyDecision decision = attendancePenaltyEvaluationService
                .evaluateWithDecision(buildContext(record, exceptionType)).decision();
        // Held back only for the buffer period: remember when it is due, so the nightly job applies it
        // then (applyPenaltiesPastBuffer). Detection only ever evaluates an occurrence once.
        LocalDate dueOn = decision.getType() == PolicyDecisionType.BUFFER_PENDING ? decision.getPenaltyDueOn() : null;
        if (!java.util.Objects.equals(dueOn, exception.getPenaltyDueOn())) {
            exception.setPenaltyDueOn(dueOn);
            attendanceExceptionRepository.save(exception);
        }
        if (dueOn != null) {
            // De-duplicated per occurrence, so being re-held on a later run sends nothing new.
            earlyWarningService.warnPenaltyPending(record.getEmployeeUserId(), record.getWorkDate(), exceptionType, dueOn);
        }
    }

    /**
     * The nightly job's second pass for one employee: occurrences whose penalty the policy held back
     * for its buffer period and that are now due. Re-checked like a reversal would be (still a working
     * day, the discrepancy still stands) and then evaluated again, which applies the penalty now that
     * the buffer is over. Only buffer-held occurrences come back here, never ones the policy decided
     * not to penalise, so a later change elsewhere can't turn those into penalties.
     */
    private void applyPenaltiesPastBuffer(UUID employeeUserId, LocalDate today) {
        List<AttendanceException> due = attendanceExceptionRepository
                .findByEmployeeUserIdAndPenaltyDueOnLessThanEqual(employeeUserId, today);
        if (due.isEmpty()) {
            return;
        }
        Employee employee = employeeRepository.findById(employeeUserId).orElse(null);
        for (AttendanceException exception : due) {
            exception.setPenaltyDueOn(null); // evaluatePolicy sets it again if the buffer still runs
            attendanceExceptionRepository.save(exception);
            if (employee == null) {
                continue;
            }
            LocalDate date = exception.getExceptionDate();
            PenalizationPolicyVersion version = penalizationPolicyResolutionService.resolveEffectiveVersionForEmployee(employee, date);
            if (ExceptionType.WORK_HOURS_SHORTAGE.equals(exception.getExceptionType()) && version != null
                    && ("WEEK".equals(version.getWhsDeductionPeriod()) || "MONTH".equals(version.getWhsDeductionPeriod()))) {
                // A weekly/monthly shortage sits on the cycle's last calendar day (a working day or not),
                // as detectCyclicWorkHoursShortage raises it; the engine re-aggregates the whole cycle.
                evaluatePolicy(Attendance.builder().employeeUserId(employeeUserId).workDate(date).build(), exception);
                continue;
            }
            WorkingDaySchedule schedule = workingDayService.computeExpectedWorkingDays(employee, date, date);
            if (!isPenaltyDay(schedule, date, exception.getExceptionType())) {
                continue;
            }
            Attendance record = attendanceRepository.findByEmployeeUserIdAndWorkDate(employeeUserId, date).orElse(null);
            activeDiscrepancyRecord(exception.getExceptionType(), employee, date, record, version, today)
                    .ifPresent(r -> evaluatePolicy(r, exception));
        }
    }

    /**
     * Section 8: {@link Employee#getLastWorkingDay()} — already the domain's one existing,
     * HR-authored "employment ended on X" fact (previously consumed only by
     * {@link #isUnderNoticePeriod} for notice-period exemption) — also means no NEW penalty
     * should ever be evaluated for a date after it. Deliberately NOT based on {@code User.active}:
     * that boolean is shared with unrelated deactivation reasons (see
     * {@code UserManagementService#assertNotSelfOrLastActiveSuperAdmin}'s shared guard for both
     * {@code setActiveStatus(false)} and {@code softDeleteUser}) and cannot reliably distinguish
     * "this person left the company" from "temporarily disabled for another reason" — unlike
     * {@code lastWorkingDay}, which nothing in this codebase sets except a deliberate HR action.
     *
     * <p>Only gates NEW penalty creation ({@link #evaluatePolicy}) — never
     * {@link #reevaluateAndReverseIfInvalid}'s reversal path, which must still be able to reverse
     * an already-applied penalty regardless of the employee's current employment status, and never
     * historical rows, allocations, or the exception/notification recording above this call, none
     * of which this method touches.
     */
    private boolean isPastEmploymentTermination(UUID employeeUserId, LocalDate date) {
        return employeeRepository.findById(employeeUserId)
                .map(Employee::getLastWorkingDay)
                .filter(date::isAfter)
                .isPresent();
    }

    /**
     * Extracted from {@link #evaluatePolicy} so {@link #reevaluateAndReverseIfInvalid} (Gap-033/034)
     * can build the exact same {@link PolicyEvaluationContext} against corrected attendance/leave
     * data and hand it straight to {@link AttendancePolicyEngine#evaluate} for a read-only decision
     * check, without persisting a new penalty the way {@link AttendancePenaltyEvaluationService}
     * would.
     */
    private PolicyEvaluationContext buildContext(Attendance record, String exceptionType) {
        UUID employeeUserId = record.getEmployeeUserId();
        LocalDate exceptionDate = record.getWorkDate();
        LocalDate today = LocalDateTime.now(ZoneId.of(attendanceProperties.getZone())).toLocalDate();

        Employee employee = employeeRepository.findById(employeeUserId).orElse(null);
        UUID assignedPolicyId = penalizationPolicyResolutionService.resolveAssignedOrDefaultPolicyId(employee, exceptionDate);
        PenalizationPolicyVersion version = penalizationPolicyResolutionService.resolveEffectiveVersion(assignedPolicyId, exceptionDate);

        List<RegularizationRequest> regularizations = regularizationRequestRepository
                .findByEmployeeUserIdInAndAttendanceDateBetween(List.of(employeeUserId), exceptionDate, exceptionDate);
        boolean hasPending = regularizations.stream().anyMatch(r -> PENDING_REGULARIZATION_STATUSES.contains(r.getStatus()));
        boolean hasApproved = regularizations.stream().anyMatch(r -> "APPROVED".equals(r.getStatus()));

        // Section 27/34: exempt-count windows follow whichever cycle (WEEK/MONTH) the effective
        // policy configured for that section — never mixed, and never retroactively reinterpreted
        // for a cycle change (the window is derived from exceptionDate itself, not "now").
        // Running counts: from the cycle start up to and including this occurrence, never later ones.
        // The occurrence is often evaluated days later (after its buffer period, or in a catch-up), and
        // counting later occurrences then would make e.g. the 1st late arrival look like the 3rd.
        LocalDate[] laPeriod = upToDate(cyclePeriod(exceptionDate, version != null ? version.getLaExemptPeriod() : null), exceptionDate);
        LocalDate[] mlPeriod = upToDate(cyclePeriod(exceptionDate, version != null ? version.getMlExemptPeriod() : null), exceptionDate);
        // Counted straight off Attendance.status == LATE (live), NOT off the AttendanceException
        // snapshot rows upsertException wrote — the same query LatePenaltyService has always used
        // for its own "every 3rd late this month" count (see AttendanceRepository's Javadoc on
        // this method). AttendanceException rows are an append-only, never-deleted detection
        // audit trail (see upsertException) — counting them directly would keep a date counted
        // forever even after a regularization corrects that day's Attendance back to PRESENT.
        // Attendance.status, by contrast, IS corrected in place by RegularizationService.approve
        // (see its own applyInterpretation), so counting it here means a regularized late arrival
        // stops contributing to this and every later occurrence's threshold automatically, with
        // no second, independently-maintained "is this incident still valid" flag to keep in sync.
        int lateArrivalCount = (int) attendanceRepository.countByEmployeeUserIdAndWorkDateBetweenAndStatus(
                employeeUserId, laPeriod[0], laPeriod[1], STATUS_LATE);
        int missingLogCount = (int) attendanceExceptionRepository.countByEmployeeUserIdAndExceptionTypeAndExceptionDateBetween(
                employeeUserId, ExceptionType.MISSING_PUNCH, mlPeriod[0], mlPeriod[1]);

        boolean lateArrivalSameDay = !ExceptionType.LATE_ARRIVAL.equals(exceptionType)
                && attendanceExceptionRepository.existsByEmployeeUserIdAndExceptionDateAndExceptionType(
                        employeeUserId, exceptionDate, ExceptionType.LATE_ARRIVAL);
        boolean workHoursShortageSameDay = !ExceptionType.WORK_HOURS_SHORTAGE.equals(exceptionType)
                && attendanceExceptionRepository.existsByEmployeeUserIdAndExceptionDateAndExceptionType(
                        employeeUserId, exceptionDate, ExceptionType.WORK_HOURS_SHORTAGE);

        // Section 33: a late arrival that coincides with an unresolved missing log on the
        // immediately preceding working day is treated as "caused by" it — the cheapest fact
        // derivable from Attendance without inventing a richer causal signal that doesn't exist.
        boolean lateArrivalCausedByMissingLog = attendanceExceptionRepository
                .existsByEmployeeUserIdAndExceptionDateAndExceptionType(
                        employeeUserId, exceptionDate.minusDays(1), ExceptionType.MISSING_PUNCH);

        // NOT unified with the NUMBER_OF_INCIDENTS basis above: the "Total Late Hours in Shift"
        // basis (Section 25/29/31) is a distinct, separately-configured Penalization Policy mode —
        // an org running THIS basis instead is choosing to measure cumulative lateness minutes
        // against its own configured allowed-hours/tiers, not "every Nth incident" at all, so
        // laGracePeriodMinutes here is this mode's own threshold input, not a second copy of the
        // shift's allowed-late privilege. Left unchanged by this fix (which targets the
        // NUMBER_OF_INCIDENTS basis exercised by every acceptance scenario in this change).
        Integer lateMinutesTotalInPeriod = null;
        if (version != null && "TOTAL_HOURS".equals(version.getLaBasis())) {
            int grace = version.getLaGracePeriodMinutes() != null ? version.getLaGracePeriodMinutes() : 0;
            lateMinutesTotalInPeriod = attendanceExceptionRepository
                    .findByEmployeeUserIdAndExceptionTypeAndExceptionDateBetween(
                            employeeUserId, ExceptionType.LATE_ARRIVAL, laPeriod[0], laPeriod[1])
                    .stream()
                    .mapToInt(e -> Math.max(0, (e.getMinutesLate() != null ? e.getMinutesLate() : 0) - grace))
                    .sum();
        }

        // PN-05 facts, only gathered for the two new types so every other evaluation costs nothing extra.
        Integer earlyMinutes = null;
        Integer earlyGoingCount = null;
        boolean leavingEarlyApproved = false;
        Integer breakMinutes = null;
        Integer excessBreakCount = null;
        if (ExceptionType.EARLY_DEPARTURE.equals(exceptionType)) {
            earlyMinutes = earlyMinutesFor(record);
            leavingEarlyApproved = approvedLeavingEarlyDates(employeeUserId, exceptionDate, exceptionDate).contains(exceptionDate);
            if (version != null) {
                LocalDate[] egPeriod = upToDate(cyclePeriod(exceptionDate, version.getEgExemptPeriod()), exceptionDate);
                int grace = version.getEgGracePeriodMinutes() != null ? version.getEgGracePeriodMinutes() : 0;
                Set<LocalDate> excused = approvedLeavingEarlyDates(employeeUserId, egPeriod[0], egPeriod[1]);
                excused.addAll(approvedRegularizationDates(employeeUserId, egPeriod[0], egPeriod[1]));
                earlyGoingCount = (int) attendanceExceptionRepository
                        .findByEmployeeUserIdAndExceptionTypeAndExceptionDateBetween(
                                employeeUserId, ExceptionType.EARLY_DEPARTURE, egPeriod[0], egPeriod[1])
                        .stream()
                        .filter(e -> e.getMinutesLate() != null && e.getMinutesLate() > grace)
                        .filter(e -> !excused.contains(e.getExceptionDate()))
                        .count();
            }
        } else if (ExceptionType.EXCESS_BREAK.equals(exceptionType)) {
            breakMinutes = attendanceBreakCalculator.breakMinutes(employeeUserId, record.getId(), exceptionDate);
            if (version != null) {
                LocalDate[] ebPeriod = upToDate(cyclePeriod(exceptionDate, version.getEbExemptPeriod()), exceptionDate);
                Set<LocalDate> excused = approvedRegularizationDates(employeeUserId, ebPeriod[0], ebPeriod[1]);
                excessBreakCount = (int) attendanceExceptionRepository
                        .findByEmployeeUserIdAndExceptionTypeAndExceptionDateBetween(
                                employeeUserId, ExceptionType.EXCESS_BREAK, ebPeriod[0], ebPeriod[1])
                        .stream()
                        .filter(e -> !excused.contains(e.getExceptionDate()))
                        .count();
            }
        }

        return PolicyEvaluationContext.builder()
                .employeeUserId(employeeUserId)
                .attendanceDate(exceptionDate)
                .discrepancyType(exceptionType)
                .assignedPolicyId(assignedPolicyId)
                .evaluationDate(today)
                .underNoticePeriod(isUnderNoticePeriod(employee, exceptionDate))
                .hasPendingRegularization(hasPending)
                .hasApprovedRegularization(hasApproved)
                .lateMinutes(record.getLateByMinutes())
                .workedMinutes(record.getWorkedMinutes())
                .effectiveHoursPercent(computeEffectiveHoursPercent(record, employee))
                .workHoursShortagePercent(employee != null
                        ? workHoursShortageCalculationService.computeShortagePercent(employee, exceptionDate, version) : null)
                .lateArrivalCountInPeriod(lateArrivalCount)
                .missingLogCountInPeriod(missingLogCount)
                .lateArrivalAlsoOccurredSameDay(lateArrivalSameDay)
                .workHoursShortageAlsoOccurredSameDay(workHoursShortageSameDay)
                .lateArrivalCausedByMissingLog(lateArrivalCausedByMissingLog)
                .lateMinutesTotalInPeriod(lateMinutesTotalInPeriod)
                .earlyMinutes(earlyMinutes)
                .earlyGoingCountInPeriod(earlyGoingCount)
                .hasApprovedLeavingEarlyRequest(leavingEarlyApproved)
                .breakMinutes(breakMinutes)
                .excessBreakCountInPeriod(excessBreakCount)
                .noAttendanceDayShare(ExceptionType.NO_ATTENDANCE.equals(exceptionType) && employee != null
                        ? expectedWorkHoursService.unaccountedDayShare(employee, exceptionDate) : null)
                .build();
    }

    /** Minutes between this record's check-out and its snapshotted shift's scheduled end; null if it cannot be worked out. */
    private Integer earlyMinutesFor(Attendance record) {
        if (record.getCheckOutAt() == null) {
            return null;
        }
        return resolveSnapshotShift(record)
                .map(shift -> shiftVersionResolver.resolve(shift, record.getWorkDate()))
                .map(version -> {
                    // Overnight-aware, same rule as the detection loop and ShiftDayPolicy#shiftEndAt.
                    LocalDate endDate = !version.getEndTime().isAfter(version.getStartTime())
                            ? record.getWorkDate().plusDays(1) : record.getWorkDate();
                    LocalDateTime shiftEnd = LocalDateTime.of(endDate, version.getEndTime());
                    return (int) Math.max(0, java.time.Duration.between(record.getCheckOutAt(), shiftEnd).toMinutes());
                })
                .orElse(null);
    }

    /** Dates in the range covered by an APPROVED Partial Day request whose mode is LEAVING_EARLY (a mutable set). */
    private Set<LocalDate> approvedLeavingEarlyDates(UUID employeeUserId, LocalDate from, LocalDate to) {
        return attendanceRequestRepository
                .findByEmployeeUserIdInAndRequestTypeAndRequestDateBetween(List.of(employeeUserId), "PARTIAL_DAY", from, to)
                .stream()
                .filter(r -> "APPROVED".equals(r.getStatus()) && "LEAVING_EARLY".equals(r.getPartialDayMode()))
                .map(AttendanceRequest::getRequestDate)
                .collect(Collectors.toCollection(java.util.HashSet::new));
    }

    /** Dates in the range with an APPROVED regularization (a mutable set). */
    private Set<LocalDate> approvedRegularizationDates(UUID employeeUserId, LocalDate from, LocalDate to) {
        return regularizationRequestRepository
                .findByEmployeeUserIdInAndAttendanceDateBetween(List.of(employeeUserId), from, to)
                .stream()
                .filter(r -> "APPROVED".equals(r.getStatus()))
                .map(RegularizationRequest::getAttendanceDate)
                .collect(Collectors.toCollection(java.util.HashSet::new));
    }

    /**
     * Gap-033/034: the shared re-evaluation engine both regularization approval and leave approval
     * call once they've changed the facts an existing penalty was based on — {@code
     * RegularizationService#approve} after correcting the day's Attendance record, {@code
     * LeaveService#approve} after approving leave that changes what a day's expected work hours
     * are. Re-derives, for each still-active penalty of a CANDIDATE discrepancy type on this
     * employee/date, whether that discrepancy still holds against CURRENT data — reusing the exact
     * same working-day gate {@link #detectExceptions} applies, the same per-type detection
     * predicate {@link #detectNoAttendanceAndShortage} uses, and the same {@link AttendancePolicyEngine}
     * decision {@link #evaluatePolicy} uses — and reverses only the ones that no longer do. A
     * penalty whose type isn't in {@code candidateDiscrepancyTypes}, or that's already
     * CANCELLED/REVERSED, is left untouched. Never creates a new penalty and never mutates
     * {@code Attendance}/{@code AttendanceException} rows — this is read-then-reverse only.
     */
    @Transactional
    public void reevaluateAndReverseIfInvalid(UUID employeeUserId, LocalDate date, Set<String> candidateDiscrepancyTypes,
                                               UUID actorId, String reason, String auditAction) {
        List<AttendancePenalty> candidates = attendancePenaltyRepository
                .findByEmployeeUserIdAndIncidentDate(employeeUserId, date).stream()
                .filter(p -> candidateDiscrepancyTypes.contains(p.getDiscrepancyType()))
                .toList();
        if (candidates.isEmpty()) {
            return;
        }
        Employee employee = employeeRepository.findById(employeeUserId).orElse(null);
        if (employee == null) {
            return;
        }
        LocalDate today = LocalDateTime.now(ZoneId.of(attendanceProperties.getZone())).toLocalDate();
        WorkingDaySchedule schedule = workingDayService.computeExpectedWorkingDays(employee, date, date);
        Attendance record = attendanceRepository.findByEmployeeUserIdAndWorkDate(employeeUserId, date).orElse(null);
        PenalizationPolicyVersion version = penalizationPolicyResolutionService.resolveEffectiveVersionForEmployee(employee, date);

        for (AttendancePenalty penalty : candidates) {
            String type = penalty.getDiscrepancyType();
            if (ExceptionType.NO_ATTENDANCE.equals(type) && record == null
                    && schedule != null && schedule.getPartialLeaveDates().contains(date)) {
                // The day is now partly on leave (e.g. a half day approved after the penalty): the engine says what
                // the rest of the day costs, and a penalty above that is cut down to it rather than dropped.
                PolicyDecision decision = attendancePolicyEngine.evaluate(
                        buildContext(syntheticNoAttendanceRecord(employee, date), type));
                if (decision.getType() != PolicyDecisionType.APPLY_PENALTY || decision.getDeductionDays() == null) {
                    attendancePenaltyService.reverseIfActive(penalty.getId(), actorId, reason, auditAction);
                } else {
                    attendancePenaltyService.reduceIfActive(penalty.getId(), decision.getDeductionDays(), actorId, reason);
                }
                continue;
            }
            boolean stillValid = isPenaltyDay(schedule, date, type)
                    && isDiscrepancyStillActive(type, employee, date, record, version, today);
            if (!stillValid) {
                attendancePenaltyService.reverseIfActive(penalty.getId(), actorId, reason, auditAction);
            }
        }
    }

    /**
     * The re-check after approved leave on {@code date} changed — approved, cancelled, cut short, recalled, or reverted
     * by HR ({@code LeaveService#reevaluatePenalties}). Works both ways for {@link #LEAVE_REEVALUATION_TYPES}:
     * <ul>
     *   <li>leave added: a penalty the day no longer justifies is reversed, and a No Attendance one on a day now only
     *       partly on leave is cut down to the rest of the day — both remembering their amount;</li>
     *   <li>leave removed: a penalty leave had reduced or reversed goes back up to what the day now costs, never above
     *       what it was before ({@link AttendancePenaltyService#restoreAfterLeave}).</li>
     * </ul>
     * A penalty something else reversed (manager, regularization, dispute, HR) is never brought back; one the facts
     * no longer support (e.g. the day was regularized meanwhile) isn't either, since the engine is asked again.
     */
    @Transactional
    public void reevaluateForLeaveChange(UUID employeeUserId, LocalDate date, UUID actorId, String reason) {
        List<AttendancePenalty> candidates = attendancePenaltyRepository
                .findByEmployeeUserIdAndIncidentDate(employeeUserId, date).stream()
                .filter(p -> LEAVE_REEVALUATION_TYPES.contains(p.getDiscrepancyType()))
                .toList();
        if (candidates.isEmpty()) {
            return;
        }
        Employee employee = employeeRepository.findById(employeeUserId).orElse(null);
        if (employee == null) {
            return;
        }
        LocalDate today = LocalDateTime.now(ZoneId.of(attendanceProperties.getZone())).toLocalDate();
        WorkingDaySchedule schedule = workingDayService.computeExpectedWorkingDays(employee, date, date);
        Attendance record = attendanceRepository.findByEmployeeUserIdAndWorkDate(employeeUserId, date).orElse(null);
        PenalizationPolicyVersion version = penalizationPolicyResolutionService.resolveEffectiveVersionForEmployee(employee, date);

        for (AttendancePenalty penalty : candidates) {
            String type = penalty.getDiscrepancyType();
            BigDecimal dueNow = null; // what the day costs now; null = nothing
            if (isPenaltyDay(schedule, date, type)) {
                if (ExceptionType.NO_ATTENDANCE.equals(type)) {
                    if (record == null) {
                        // The engine scales No Attendance by the part of the day not on leave.
                        PolicyDecision decision = attendancePolicyEngine.evaluate(
                                buildContext(syntheticNoAttendanceRecord(employee, date), type));
                        if (decision.getType() == PolicyDecisionType.APPLY_PENALTY) dueNow = decision.getDeductionDays();
                    }
                } else if (isDiscrepancyStillActive(type, employee, date, record, version, today)) {
                    // Other types are never scaled: it holds in full, up to what it was before leave changed it.
                    dueNow = penalty.getDeductionDaysBeforeLeave() != null ? penalty.getDeductionDaysBeforeLeave()
                            : penalty.getDeductionDays();
                }
            }
            boolean inForce = AttendancePenaltyStatus.PENDING_REVIEW.equals(penalty.getStatus());
            BigDecimal current = inForce && penalty.getDeductionDays() != null ? penalty.getDeductionDays() : BigDecimal.ZERO;
            if (dueNow == null || dueNow.signum() <= 0) {
                if (inForce) attendancePenaltyService.reverseForLeave(penalty.getId(), actorId, reason);
            } else if (inForce && dueNow.compareTo(current) < 0) {
                attendancePenaltyService.reduceIfActive(penalty.getId(), dueNow, actorId, reason);
            } else if (dueNow.compareTo(current) > 0) {
                attendancePenaltyService.restoreAfterLeave(penalty.getId(), dueNow, actorId, reason);
            }
        }
    }

    /**
     * Whether {@code discrepancyType} is looked for on {@code date}: a working day, or, for No Attendance only, a day
     * approved leave covers only part of (see {@link WorkingDaySchedule#getPartialLeaveDates}).
     */
    private static boolean isPenaltyDay(WorkingDaySchedule schedule, LocalDate date, String discrepancyType) {
        if (schedule == null) return false;
        return schedule.getWorkingDates().contains(date)
                || (ExceptionType.NO_ATTENDANCE.equals(discrepancyType) && schedule.getPartialLeaveDates().contains(date));
    }

    /**
     * Mirrors the exact upstream gate each discrepancy type already has to pass before it can even
     * reach {@link AttendancePolicyEngine#evaluate} in {@link #detectExceptions}/
     * {@link #detectNoAttendanceAndShortage} — a discrepancy whose own fact no longer holds is
     * immediately invalid without needing an engine call; one whose fact still holds still needs
     * the engine's own gate/tier decision (Scenario A: a regularization that only fixes lateness
     * must not silently invalidate a still-legitimate shortage penalty by fact-check alone).
     */
    private boolean isDiscrepancyStillActive(String discrepancyType, Employee employee, LocalDate date,
                                              Attendance record, PenalizationPolicyVersion version, LocalDate today) {
        if (!RECHECKABLE_TYPES.contains(discrepancyType)) {
            return true; // unknown/unhandled type — never touch what this method doesn't understand
        }
        return activeDiscrepancyRecord(discrepancyType, employee, date, record, version, today)
                .map(r -> engineStillAppliesPenalty(discrepancyType, r))
                .orElse(false);
    }

    private static final Set<String> RECHECKABLE_TYPES = Set.of(ExceptionType.LATE_ARRIVAL, ExceptionType.MISSING_PUNCH,
            ExceptionType.NO_ATTENDANCE, ExceptionType.WORK_HOURS_SHORTAGE, ExceptionType.EARLY_DEPARTURE,
            ExceptionType.EXCESS_BREAK);

    /**
     * The record to evaluate this discrepancy against if its own fact still holds, else empty: the
     * exact upstream gate each type has to pass in {@link #detectExceptions}/
     * {@link #detectNoAttendanceAndShortage} before it can reach the engine. A discrepancy whose fact
     * no longer holds is invalid without an engine call; one whose fact holds still needs the
     * engine's own gate/tier decision (Scenario A: a regularization that only fixes lateness must not
     * silently invalidate a still-legitimate shortage penalty by fact-check alone).
     */
    private Optional<Attendance> activeDiscrepancyRecord(String discrepancyType, Employee employee, LocalDate date,
                                                         Attendance record, PenalizationPolicyVersion version, LocalDate today) {
        boolean holds = switch (discrepancyType) {
            // Same STATUS_LATE gate detectExceptions itself uses, not a bare lateByMinutes check —
            // a regularization that corrects this record's status away from LATE (see
            // RegularizationService#applyInterpretation) must make this discrepancy inactive here
            // too, for exactly the same reason it must never have been counted in the first place.
            case ExceptionType.LATE_ARRIVAL -> record != null && STATUS_LATE.equals(record.getStatus());
            case ExceptionType.MISSING_PUNCH -> record != null && record.isMissingCheckOut() && date.isBefore(today);
            case ExceptionType.NO_ATTENDANCE -> record == null;
            case ExceptionType.WORK_HOURS_SHORTAGE -> stillHasShortageFact(employee, date, record, version);
            // PN-05: both are decided purely by the engine against current punches / requests.
            case ExceptionType.EARLY_DEPARTURE, ExceptionType.EXCESS_BREAK -> record != null;
            default -> false;
        };
        if (!holds) {
            return Optional.empty();
        }
        return Optional.of(record != null ? record : syntheticNoAttendanceRecord(employee, date));
    }

    /** Same predicate {@link #detectNoAttendanceAndShortage}'s DAY-mode branch uses, minus the cyclic-frequency case. */
    private boolean stillHasShortageFact(Employee employee, LocalDate date, Attendance record, PenalizationPolicyVersion version) {
        if (record != null && record.getCheckOutAt() != null && record.getWorkedMinutes() != null) {
            Long expectedMinutes = expectedWorkHoursService.adjustedExpectedMinutes(employee, date);
            return expectedMinutes != null && record.getWorkedMinutes() < expectedMinutes;
        }
        boolean missingLogShortageEnabled = version != null && version.isWhsPenalizeShortageCausedByMissingLogsEnabled();
        if (record != null && missingLogShortageEnabled && record.isMissingCheckOut()) {
            Long expectedMinutes = expectedWorkHoursService.adjustedExpectedMinutes(employee, date);
            return expectedMinutes != null && expectedMinutes > 0;
        }
        return false;
    }

    /** Same transient-record pattern {@link #detectNoAttendanceAndShortage} builds for a day with no punch at all. */
    private Attendance syntheticNoAttendanceRecord(Employee employee, LocalDate date) {
        return Attendance.builder().employeeUserId(employee.getUserId()).workDate(date).workedMinutes(0).build();
    }

    /** Read-only: builds the same context {@link #evaluatePolicy} would, but only asks the engine — never persists. */
    private boolean engineStillAppliesPenalty(String discrepancyType, Attendance record) {
        PolicyEvaluationContext context = buildContext(record, discrepancyType);
        return attendancePolicyEngine.evaluate(context).getType() == PolicyDecisionType.APPLY_PENALTY;
    }

    /**
     * Monday-Sunday for {@code WEEK} (Section 34); calendar month for {@code MONTH} or unset. The
     * one definition of "the policy's cycle boundaries" — also reused by
     * {@link WorkHoursShortageCalculationService} for weekly/monthly Work Hours Shortage
     * aggregation, so a "week"/"month" never means something subtly different there.
     */
    /** {@code period} cut off at {@code date}: the part of the cycle up to and including it. */
    private static LocalDate[] upToDate(LocalDate[] period, LocalDate date) {
        return new LocalDate[]{period[0], period[1].isAfter(date) ? date : period[1]};
    }

    static LocalDate[] cyclePeriod(LocalDate date, String periodUnit) {
        if ("WEEK".equals(periodUnit)) {
            LocalDate start = date.minusDays(date.getDayOfWeek().getValue() - 1L);
            return new LocalDate[]{start, start.plusDays(6)};
        }
        return new LocalDate[]{date.withDayOfMonth(1), date.withDayOfMonth(date.lengthOfMonth())};
    }

    /** True when {@code date} falls within the employee's notice period, per Employee's fields. */
    private boolean isUnderNoticePeriod(Employee employee, LocalDate date) {
        if (employee == null || employee.getLastWorkingDay() == null || date.isAfter(employee.getLastWorkingDay())) {
            return false;
        }
        return employee.getNoticePeriodStartDate() == null || !date.isBefore(employee.getNoticePeriodStartDate());
    }

    /**
     * {@code workedMinutes} as a percentage of the employee's expected minutes for that date —
     * the assigned shift duration, reduced by any approved hourly/quarter-day leave on that date
     * (see ExpectedWorkHoursService) — null (not 0%) when a required fact is unavailable, so the
     * engine can tell "no data" apart from "worked nothing".
     */
    private Double computeEffectiveHoursPercent(Attendance record, Employee employee) {
        if (record.getWorkedMinutes() == null || employee == null) {
            return null;
        }
        Long expectedMinutes = expectedWorkHoursService.adjustedExpectedMinutes(employee, record.getWorkDate());
        return WorkHoursCalculator.minutesToPercent(record.getWorkedMinutes(), expectedMinutes);
    }

    /** Null if the employee has no current manager on file — the email is simply sent without a cc. */
    private String currentManagerEmail(UUID employeeUserId) {
        return historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeUserId)
                .map(EmployeeManagerHistory::getManagerUserId)
                .flatMap(userRepository::findById)
                .map(User::getEmail)
                .orElse(null);
    }

    private ExceptionResponse toResponse(AttendanceException exception) {
        Optional<Employee> employee = employeeRepository.findById(exception.getEmployeeUserId());
        return ExceptionResponse.builder()
                .id(exception.getId())
                .employeeUserId(exception.getEmployeeUserId())
                .employeeCode(employee.map(Employee::getEmployeeCode).orElse(null))
                .employeeFullName(employee.map(Employee::getFullName).orElse(null))
                .exceptionDate(exception.getExceptionDate())
                .exceptionType(exception.getExceptionType())
                .expectedTime(exception.getExpectedTime())
                .actualTime(exception.getActualTime())
                .minutesLate(exception.getMinutesLate())
                .status(exception.getStatus())
                .detectedAt(exception.getDetectedAt())
                .build();
    }
}
