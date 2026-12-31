package com.nforce.onehr.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.dto.payroll.OverrideLopRequest;
import com.nforce.onehr.dto.payroll.PayrollLopCalculationResponse;
import com.nforce.onehr.dto.payroll.RecomputeLopRequest;
import com.nforce.onehr.dto.attendance.WorkingDaySchedule;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * US-C04 (ONEHR-610) / US-C05 (ONEHR-611), Phase 2 — computes Loss-of-Pay days for one employee
 * over one {@link PayGroup#resolveCycle} window, and lets an HR Admin override the result.
 * {@code PayrollRunService#buildPayslip} consumes {@code effectiveLopDays} directly; this service
 * only computes and stores the number, same as before.
 *
 * <p><b>Formula source and its limits:</b> the divisor-is-the-pay-cycle's-own-day-count rule and
 * the per-component proration shape come from a Keka product walkthrough (2026-11-03/04), not a
 * confirmed BA spec — its own notes flag the exact daily-rate-vs-proportional-gross formula,
 * half-day "no attendance" support, and per-pay-group divisor variation as still open.
 *
 * <p><b>Four components, summed into {@code computedLopDays}:</b>
 * <ol>
 *   <li><b>Unpaid leave</b> — approved {@link LeaveRequest}s whose {@link LeaveType} is
 *       {@link LeaveTypeClassification#UNPAID}. A request running over a cycle boundary is split by
 *       its dates ({@link LeaveDayCounts}): each cycle is charged only the days inside it (and inside
 *       the employment). Until V375 the whole request was charged in the cycle it started in, so days
 *       an earlier processed cycle already charged are taken off here — see {@link #alreadyCharged}.
 *       US-C22: excludes any request a Payroll Admin has rejected for the given {@code runId} — see
 *       {@link RecomputeLopRequest#getRunId()}.</li>
 *   <li><b>Penalty-driven LOP</b> — {@link AttendancePenalty#getLopDays()} for still-active
 *       ({@code PENDING_REVIEW}) penalties with {@code incidentDate} in the cycle. US-C22's reject
 *       path calls {@code AttendancePenaltyService#cancelBulk} directly, so a rejected penalty
 *       simply stops matching this query — no separate exclusion logic needed here.</li>
 *   <li><b>No-attendance days</b> — {@link WorkingDayService} expected-working dates with no
 *       {@link Attendance} row, no penalty, no leave. Per the Keka walkthrough ("if an employee
 *       has no paid leave balance, the system automatically treats the absence as unpaid"): a date
 *       is auto-counted as LOP only when the employee's total available PAID leave balance (for
 *       the cycle start's year) is zero or less; otherwise it's left for a human to resolve
 *       (US-C23's "No Attendance" review step) and listed in {@code needsManualReviewDates}
 *       instead of being silently counted.</li>
 *   <li><b>US-C23 "mark LOP" decisions</b> — one extra day per {@code NO_ATTENDANCE} review item
 *       a Payroll Admin has explicitly marked {@link NoAttendanceReviewDecision#MARK_LOP} for the
 *       given {@code runId}, on top of the no-attendance shortcut above.</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
public class PayrollLopCalculationService {

    private static final String LEAVE_STATUS_APPROVED = "APPROVED";

    private final PayrollLopCalculationRepository payrollLopCalculationRepository;
    private final EmployeeRepository employeeRepository;
    private final PayGroupRepository payGroupRepository;
    private final AttendanceRepository attendanceRepository;
    private final AttendancePenaltyRepository attendancePenaltyRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final WorkingDayService workingDayService;
    private final LeaveBalanceAvailabilityService leaveBalanceAvailabilityService;
    private final PayrollRunReviewItemRepository payrollRunReviewItemRepository;
    private final LeaveDebtService leaveDebtService;
    private final PayslipRepository payslipRepository;
    private final ArrearsService arrearsService;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    @Transactional
    public PayrollLopCalculationResponse recompute(RecomputeLopRequest req, String actorEmail) {
        return recomputeWithDetails(req, actorEmail).response();
    }

    /**
     * US-C22/US-C23: {@code PayrollRunService#buildPayslip} needs the same unpaid-leave requests
     * and PENDING_REVIEW penalties this method already fetches, to generate review items right
     * after — calling it through {@link #recompute} and then re-querying both lists a second time
     * would double a per-employee round trip this app's Neon pooled endpoint is already tight on
     * (see {@code application.yml}'s {@code transaction.default-timeout} comment). Returns them
     * alongside the normal response instead, so {@code recompute} (the standalone admin-endpoint
     * entry point, which has no such caller) stays a one-line delegate with its public contract
     * unchanged.
     */
    @Transactional
    public RecomputeResult recomputeWithDetails(RecomputeLopRequest req, String actorEmail) {
        Employee employee = employeeRepository.findById(req.getEmployeeId())
                .orElseThrow(() -> new NoSuchElementException("Employee not found: " + req.getEmployeeId()));
        PayCycleWindow window = resolveCycle(req.getPayGroupId(), req.getReferenceDate());
        UUID runId = req.getRunId();

        List<LeaveRequest> unpaidLeaveRequests = findUnpaidLeaveRequests(employee.getUserId(), window);
        Map<LocalDate, BigDecimal> lopByDate = new TreeMap<>();
        Map<UUID, BigDecimal> unpaidDaysByRequest = chargeUnpaidLeave(unpaidLeaveRequests, employee, window, runId, lopByDate);
        BigDecimal unpaidLeaveDays = unpaidDaysByRequest.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        List<AttendancePenalty> penalties = attendancePenaltyRepository.findByEmployeeUserIdAndIncidentDateBetweenAndStatus(
                employee.getUserId(), window.start(), window.end(), AttendancePenaltyStatus.PENDING_REVIEW);
        BigDecimal penaltyLopDays = penalties.stream()
                .map(AttendancePenalty::getLopDays)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        penalties.stream().filter(p -> p.getLopDays() != null)
                .forEach(p -> lopByDate.merge(p.getIncidentDate(), p.getLopDays(), BigDecimal::add));
        Set<LocalDate> penalizedDates = penalties.stream().map(AttendancePenalty::getIncidentDate).collect(Collectors.toSet());

        List<LocalDate> noAttendanceDates = computeNoAttendanceDates(employee, window, penalizedDates);
        boolean hasAvailablePaidBalance = hasAvailablePaidLeaveBalance(employee.getUserId(), LeaveBalanceService.leaveYearOf(window.start()));
        // US-C23: what HR already decided about each date in this run's No Attendance step. A decided date keeps its
        // decision even if the paid balance runs out later; only undecided dates fall under the no-balance shortcut.
        Map<LocalDate, String> decisions = runId == null ? Map.of() : noAttendanceDecisions(runId, employee.getUserId());
        List<LocalDate> needsManualReviewDates = hasAvailablePaidBalance ? noAttendanceDates
                : noAttendanceDates.stream().filter(decisions::containsKey).toList();
        List<LocalDate> autoLopDates = hasAvailablePaidBalance ? List.of()
                : noAttendanceDates.stream().filter(d -> !decisions.containsKey(d)).toList();
        BigDecimal autoLopNoAttendanceDays = BigDecimal.valueOf(autoLopDates.size());
        // Each date marked LOP adds a day, as long as the date still has no attendance or leave.
        List<LocalDate> markedLopDates = needsManualReviewDates.stream()
                .filter(d -> NoAttendanceReviewDecision.MARK_LOP.equals(decisions.get(d))).toList();
        BigDecimal markLopDays = BigDecimal.valueOf(markedLopDates.size());
        Stream.concat(autoLopDates.stream(), markedLopDates.stream())
                .forEach(d -> lopByDate.merge(d, BigDecimal.ONE, BigDecimal::add));

        // V365: leave debts (leave taken beyond credits that never arrived) HR marked loss of pay in this run's review.
        BigDecimal leaveDebtLopDays = runId != null
                ? leaveDebtService.lopDays(runId, employee.getUserId(), window.end())
                : BigDecimal.ZERO;

        BigDecimal computedLopDays = unpaidLeaveDays.add(penaltyLopDays).add(autoLopNoAttendanceDays).add(markLopDays)
                .add(leaveDebtLopDays);

        Optional<PayrollLopCalculation> existing = payrollLopCalculationRepository
                .findByEmployeeIdAndCycleStartAndCycleEnd(employee.getUserId(), window.start(), window.end());
        String before = existing.map(c -> auditSnapshot.toJson(computedSnapshot(c))).orElse(null);

        PayrollLopCalculation calc = existing.orElseGet(() -> PayrollLopCalculation.builder()
                .employeeId(employee.getUserId())
                .cycleStart(window.start())
                .cycleEnd(window.end())
                .build());
        calc.setUnpaidLeaveDays(unpaidLeaveDays);
        calc.setPenaltyLopDays(penaltyLopDays);
        calc.setAutoLopNoAttendanceDays(autoLopNoAttendanceDays);
        calc.setComputedLopDays(computedLopDays);
        calc.setLeaveDebtLopDays(leaveDebtLopDays);
        calc.setNeedsManualReviewDates(writeDates(needsManualReviewDates));
        calc.setComputedAt(LocalDateTime.now());
        calc = payrollLopCalculationRepository.save(calc);

        User actor = requireActor(actorEmail);
        String after = auditSnapshot.toJson(computedSnapshot(calc));
        auditService.log(actor.getId(), "PAYROLL_LOP_COMPUTED", calc.getId(), before, after);

        return new RecomputeResult(toResponse(calc), unpaidLeaveRequests, penalties, lopByDate, unpaidDaysByRequest);
    }

    /**
     * {@link #recomputeWithDetails}'s result — see that method's own Javadoc for why it exists.
     *
     * @param lopByDate           the loss of pay that belongs to a known date (all of it except leave debts), before any override
     * @param unpaidDaysByRequest unpaid leave days charged in this cycle, per leave request
     */
    public record RecomputeResult(PayrollLopCalculationResponse response,
            List<LeaveRequest> unpaidLeaveRequests, List<AttendancePenalty> pendingPenalties,
            Map<LocalDate, BigDecimal> lopByDate, Map<UUID, BigDecimal> unpaidDaysByRequest) {
        public RecomputeResult(PayrollLopCalculationResponse response, List<LeaveRequest> unpaidLeaveRequests,
                List<AttendancePenalty> pendingPenalties) {
            this(response, unpaidLeaveRequests, pendingPenalties, Map.of(), Map.of());
        }
    }

    /** The loss of pay each employee's payslip should show for this cycle (override first), for the check at lock. */
    @Transactional(readOnly = true)
    public Map<UUID, BigDecimal> effectiveLopDays(Collection<UUID> employeeIds, LocalDate cycleStart, LocalDate cycleEnd) {
        if (employeeIds.isEmpty()) return Map.of();
        return payrollLopCalculationRepository.findByCycleStartAndCycleEndAndEmployeeIdIn(cycleStart, cycleEnd, employeeIds).stream()
                .collect(Collectors.toMap(PayrollLopCalculation::getEmployeeId,
                        c -> c.getOverrideLopDays() != null ? c.getOverrideLopDays() : c.getComputedLopDays(), (a, b) -> a));
    }

    @Transactional
    public PayrollLopCalculationResponse override(OverrideLopRequest req, String actorEmail) {
        PayCycleWindow window = resolveCycle(req.getPayGroupId(), req.getReferenceDate());
        PayrollLopCalculation calc = payrollLopCalculationRepository
                .findByEmployeeIdAndCycleStartAndCycleEnd(req.getEmployeeId(), window.start(), window.end())
                .orElseThrow(() -> new IllegalStateException(
                        "No LOP calculation for this employee/cycle yet — recompute before overriding"));

        String before = auditSnapshot.toJson(overrideSnapshot(calc));
        BigDecimal oldEffectiveLopDays = calc.getOverrideLopDays() != null ? calc.getOverrideLopDays() : calc.getComputedLopDays();
        Optional<Payslip> locked = lockedPayslip(calc);
        locked.ifPresent(p -> requireNotReversedAlready(p, oldEffectiveLopDays.subtract(req.getOverrideLopDays())));

        User actor = requireActor(actorEmail);
        calc.setOverrideLopDays(req.getOverrideLopDays());
        calc.setOverrideReason(req.getOverrideReason());
        calc.setOverriddenBy(actor.getId());
        calc.setOverriddenAt(LocalDateTime.now());
        calc = payrollLopCalculationRepository.save(calc);

        String after = auditSnapshot.toJson(overrideSnapshot(calc));
        auditService.log(actor.getId(), "PAYROLL_LOP_OVERRIDDEN", calc.getId(), before, after);

        if (locked.isPresent()) raiseArrearsForClosedCycle(locked.get(), calc, oldEffectiveLopDays, actorEmail);

        return toResponse(calc);
    }

    private Optional<Payslip> lockedPayslip(PayrollLopCalculation calc) {
        return payslipRepository.findVisibleForEmployeeBetween(calc.getEmployeeId(), calc.getCycleEnd(), calc.getCycleEnd(),
                Set.of(PayrollRunStatus.LOCKED)).stream().findFirst();
    }

    /**
     * A locked cycle's loss of pay can be given back by an override, by a LOP reversal request or by cancelling the
     * leave. {@code daysBack} may only cover days none of the others has given back.
     */
    private void requireNotReversedAlready(Payslip locked, BigDecimal daysBack) {
        if (daysBack.signum() <= 0) return;
        BigDecimal given = arrearsService.lopDaysGivenBack(List.of(locked)).getOrDefault(locked.getId(), BigDecimal.ZERO);
        BigDecimal left = locked.getLopDays().subtract(given).max(BigDecimal.ZERO);
        if (daysBack.compareTo(left) > 0) {
            throw new IllegalStateException("Only " + left.stripTrailingZeros().toPlainString() + " loss of pay day(s) are left to give back "
                    + "for this locked month; the rest was already given back by a LOP reversal, an earlier override or a cancelled leave");
        }
    }

    // Arrears trigger 1 ("LOP Reversal") — see Arrears' own doc comment. Only matters once the
    // cycle this override touches is locked: an editable run's own next regenerate will
    // simply read the new effectiveLopDays itself, no correction needed.
    private void raiseArrearsForClosedCycle(Payslip historical, PayrollLopCalculation calc, BigDecimal oldEffectiveLopDays, String actorEmail) {
        BigDecimal newEffectiveLopDays = calc.getOverrideLopDays() != null ? calc.getOverrideLopDays() : calc.getComputedLopDays();
        BigDecimal lopDaysDelta = oldEffectiveLopDays.subtract(newEffectiveLopDays); // fewer LOP days now => positive => owed
        if (lopDaysDelta.signum() == 0 || historical.getCycleDays() == 0) {
            return;
        }
        BigDecimal dailyRate = historical.getGrossPay().divide(BigDecimal.valueOf(historical.getCycleDays()), 10, RoundingMode.HALF_UP);
        BigDecimal amount = lopDaysDelta.multiply(dailyRate).setScale(2, RoundingMode.HALF_UP);
        arrearsService.createPending(calc.getEmployeeId(), historical.getPayrollRun().getPayGroupId(), amount,
                "LOP reversal on cycle " + calc.getCycleStart() + "-" + calc.getCycleEnd()
                        + " (effective LOP days " + oldEffectiveLopDays + " -> " + newEffectiveLopDays + ")",
                ArrearsSourceType.LOP_REVERSAL, calc.getCycleStart(), calc.getCycleEnd(), null, lopDaysDelta, actorEmail);
    }

    @Transactional(readOnly = true)
    public PayrollLopCalculationResponse get(UUID employeeId, UUID payGroupId, LocalDate referenceDate) {
        PayCycleWindow window = resolveCycle(payGroupId, referenceDate);
        PayrollLopCalculation calc = payrollLopCalculationRepository
                .findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, window.start(), window.end())
                .orElseThrow(() -> new NoSuchElementException(
                        "No LOP calculation for employee " + employeeId + " in cycle " + window.start() + "-" + window.end()));
        return toResponse(calc);
    }

    private PayCycleWindow resolveCycle(UUID payGroupId, LocalDate referenceDate) {
        PayGroup payGroup = payGroupRepository.findById(payGroupId)
                .orElseThrow(() -> new NoSuchElementException("Pay group not found: " + payGroupId));
        return payGroup.resolveCycle(referenceDate != null ? referenceDate : LocalDate.now());
    }

    private Map<LocalDate, String> noAttendanceDecisions(UUID runId, UUID employeeId) {
        return payrollRunReviewItemRepository.findByPayrollRunIdAndEmployeeId(runId, employeeId).stream()
                .filter(i -> PayrollRunReviewStepType.NO_ATTENDANCE.equals(i.getStepType()))
                .filter(i -> !NoAttendanceReviewDecision.PENDING.equals(i.getDecision()))
                .collect(Collectors.toMap(PayrollRunReviewItem::getItemDate, PayrollRunReviewItem::getDecision, (a, b) -> a));
    }

    /**
     * Unpaid leave days charged in {@code window} per request: the request's days dated inside the cycle and inside
     * the employment, less the days an earlier cycle already charged. The charged dates are added to {@code lopByDate}.
     */
    private Map<UUID, BigDecimal> chargeUnpaidLeave(List<LeaveRequest> requests, Employee employee, PayCycleWindow window,
            UUID runId, Map<LocalDate, BigDecimal> lopByDate) {
        // US-C22: a request a Payroll Admin has rejected for THIS run is excluded from the sum —
        // see PayrollRunReviewItem's own Javadoc for why this exclusion isn't durable across a
        // regenerate (unlike a rejected/cancelled penalty).
        Set<UUID> rejectedIds = runId != null
                ? payrollRunReviewItemRepository.findRejectedLeaveRequestIds(runId, employee.getUserId())
                : Set.of();
        LocalDate from = later(window.start(), employee.getJoiningDate());
        LocalDate to = employee.getLastWorkingDay() != null && employee.getLastWorkingDay().isBefore(window.end())
                ? employee.getLastWorkingDay() : window.end();
        List<LeaveRequest> counted = requests.stream().filter(r -> !rejectedIds.contains(r.getId())).toList();
        List<Payslip> earlier = earlierPayslips(counted, employee.getUserId(), window);

        Map<UUID, BigDecimal> out = new LinkedHashMap<>();
        for (LeaveRequest r : counted) {
            if (to.isBefore(from)) break;
            NavigableMap<LocalDate, BigDecimal> dated = datedDays(r);
            BigDecimal inside = daysWithin(r, dated, from, to);
            BigDecimal prepaid = r.getStartDate().isBefore(window.start())
                    ? alreadyCharged(r, dated, earlier).min(inside) : BigDecimal.ZERO;
            BigDecimal charged = inside.subtract(prepaid);
            if (charged.signum() <= 0) continue;
            out.put(r.getId(), charged);
            BigDecimal skip = prepaid;
            for (Map.Entry<LocalDate, BigDecimal> day : dated.subMap(from, true, to, true).entrySet()) {
                BigDecimal covered = day.getValue().min(skip);
                skip = skip.subtract(covered);
                if (day.getValue().compareTo(covered) > 0) {
                    lopByDate.merge(day.getKey(), day.getValue().subtract(covered), BigDecimal::add);
                }
            }
        }
        return out;
    }

    /** The employee's processed payslips a counted request may already have been charged in, oldest first. */
    private List<Payslip> earlierPayslips(List<LeaveRequest> requests, UUID employeeId, PayCycleWindow window) {
        LocalDate first = requests.stream().map(LeaveRequest::getStartDate).min(Comparator.naturalOrder()).orElse(null);
        if (first == null || !first.isBefore(window.start())) return List.of();
        Map<LocalDate, Payslip> byCycleEnd = new TreeMap<>();
        for (Payslip p : payslipRepository.findVisibleForEmployeeBetween(employeeId, first, window.start().minusDays(1),
                Set.of(PayrollRunStatus.PROCESSED, PayrollRunStatus.LOCKED))) {
            byCycleEnd.putIfAbsent(p.getPayrollRun().getCycleEnd(), p);
        }
        return new ArrayList<>(byCycleEnd.values());
    }

    /**
     * Days of {@code r} that earlier payslips charged beyond the days dated in their own cycle. Only payslips from
     * before the split (no calculation details) can have charged ahead: they took the whole request in the cycle it
     * started in. Payslips since then record what they charged, so what is left ahead is worked down by the days each
     * later cycle left uncharged. A cycle that charged too little (leave approved after it was locked) is not made up here.
     */
    private BigDecimal alreadyCharged(LeaveRequest r, NavigableMap<LocalDate, BigDecimal> dated, List<Payslip> earlier) {
        BigDecimal ahead = BigDecimal.ZERO;
        for (Payslip p : earlier) {
            LocalDate start = p.getPayrollRun().getCycleStart();
            LocalDate end = p.getPayrollRun().getCycleEnd();
            if (end.isBefore(r.getStartDate())) continue;
            BigDecimal own = daysWithin(r, dated, start, end);
            PayslipCalculationDetails details = PayslipCalculationDetails.parse(p.getCalculationDetails());
            if (details != null) {
                BigDecimal charged = details.unpaidLeaveDays().getOrDefault(String.valueOf(r.getId()), BigDecimal.ZERO);
                ahead = ahead.subtract(own.subtract(charged).max(BigDecimal.ZERO)).max(BigDecimal.ZERO);
            } else {
                BigDecimal charged = r.getStartDate().isBefore(start) ? BigDecimal.ZERO : chargedWhole(r, p);
                ahead = ahead.add(charged).subtract(own).max(BigDecimal.ZERO);
            }
        }
        return ahead;
    }

    /** What a payslip from before the split charged for a request that started in its cycle: all of it, unless less LOP was deducted. */
    private BigDecimal chargedWhole(LeaveRequest r, Payslip p) {
        BigDecimal charged = r.getTotalDays().min(p.getLopDays());
        return payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(p.getEmployeeId(),
                        p.getPayrollRun().getCycleStart(), p.getPayrollRun().getCycleEnd())
                .map(c -> charged.min(c.getUnpaidLeaveDays())).orElse(charged);
    }

    /** Every charged date of the request. Requests from before V323 have no dates stored: their days are spread over the range. */
    static NavigableMap<LocalDate, BigDecimal> datedDays(LeaveRequest r) {
        LeaveDayCounts counts = LeaveDayCounts.parse(r.getDayCounts());
        if (counts != null) return counts.all();
        NavigableMap<LocalDate, BigDecimal> out = new TreeMap<>();
        LocalDate end = r.getEndDate() == null ? r.getStartDate() : r.getEndDate();
        long dates = ChronoUnit.DAYS.between(r.getStartDate(), end) + 1;
        BigDecimal each = r.getTotalDays().divide(BigDecimal.valueOf(dates), 10, RoundingMode.HALF_UP);
        for (LocalDate d = r.getStartDate(); !d.isAfter(end); d = d.plusDays(1)) out.put(d, each);
        return out;
    }

    private static BigDecimal daysWithin(LeaveRequest r, NavigableMap<LocalDate, BigDecimal> dated, LocalDate from, LocalDate to) {
        LocalDate end = r.getEndDate() == null ? r.getStartDate() : r.getEndDate();
        if (!r.getStartDate().isBefore(from) && !end.isAfter(to)) return r.getTotalDays();
        return dated.subMap(from, true, to, true).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private static LocalDate later(LocalDate a, LocalDate b) {
        return b != null && b.isAfter(a) ? b : a;
    }

    /** Approved unpaid leave with at least one date in the cycle, including leave that started in an earlier one. */
    private List<LeaveRequest> findUnpaidLeaveRequests(UUID employeeId, PayCycleWindow window) {
        return leaveRequestRepository.findActiveInRange(employeeId, List.of(LEAVE_STATUS_APPROVED), window.start(), window.end())
                .stream().filter(r -> !r.getLeaveType().isPaid()).toList();
    }

    private List<LocalDate> computeNoAttendanceDates(Employee employee, PayCycleWindow window, Set<LocalDate> penalizedDates) {
        WorkingDaySchedule schedule = workingDayService.computeExpectedWorkingDays(employee, window.start(), window.end());
        // One batched query for the whole cycle rather than one round trip per candidate working
        // date — an employee with little or no attendance in the cycle (a new joiner, or this
        // story's own test fixture) used to mean a DB round trip per day, easily tipping this
        // app's 30s transaction timeout (see application.yml) on its own.
        Set<LocalDate> attendedDates = attendanceRepository
                .findByEmployeeUserIdAndWorkDateBetweenOrderByWorkDateDesc(employee.getUserId(), window.start(), window.end())
                .stream().map(Attendance::getWorkDate).collect(Collectors.toSet());
        return schedule.getWorkingDates().stream()
                .filter(date -> !penalizedDates.contains(date))
                .filter(date -> !attendedDates.contains(date))
                .sorted()
                .collect(Collectors.toList());
    }

    private boolean hasAvailablePaidLeaveBalance(UUID employeeId, int year) {
        return leaveBalanceAvailabilityService.availablePaidDays(employeeId, year).compareTo(BigDecimal.ZERO) > 0;
    }

    private String writeDates(List<LocalDate> dates) {
        try {
            return objectMapper.writeValueAsString(dates);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize needsManualReviewDates", e);
        }
    }

    private List<LocalDate> readDates(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<LocalDate>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize needsManualReviewDates", e);
        }
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private Map<String, Object> computedSnapshot(PayrollLopCalculation c) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("unpaidLeaveDays", c.getUnpaidLeaveDays());
        snapshot.put("penaltyLopDays", c.getPenaltyLopDays());
        snapshot.put("autoLopNoAttendanceDays", c.getAutoLopNoAttendanceDays());
        snapshot.put("computedLopDays", c.getComputedLopDays());
        return snapshot;
    }

    private Map<String, Object> overrideSnapshot(PayrollLopCalculation c) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("overrideLopDays", c.getOverrideLopDays());
        snapshot.put("overrideReason", c.getOverrideReason());
        return snapshot;
    }

    private PayrollLopCalculationResponse toResponse(PayrollLopCalculation c) {
        BigDecimal effective = c.getOverrideLopDays() != null ? c.getOverrideLopDays() : c.getComputedLopDays();
        return PayrollLopCalculationResponse.builder()
                .id(c.getId())
                .employeeId(c.getEmployeeId())
                .cycleStart(c.getCycleStart())
                .cycleEnd(c.getCycleEnd())
                .unpaidLeaveDays(c.getUnpaidLeaveDays())
                .penaltyLopDays(c.getPenaltyLopDays())
                .autoLopNoAttendanceDays(c.getAutoLopNoAttendanceDays())
                .computedLopDays(c.getComputedLopDays())
                .needsManualReviewDates(readDates(c.getNeedsManualReviewDates()))
                .computedAt(c.getComputedAt())
                .overrideLopDays(c.getOverrideLopDays())
                .overrideReason(c.getOverrideReason())
                .overriddenBy(c.getOverriddenBy())
                .overriddenAt(c.getOverriddenAt())
                .effectiveLopDays(effective)
                .build();
    }
}
