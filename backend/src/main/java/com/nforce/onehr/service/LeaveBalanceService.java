package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.LeaveBalanceResponse;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveLedgerEntry;
import com.nforce.onehr.entity.LeaveOccurrence;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveOccurrenceRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static java.math.BigDecimal.ZERO;

/**
 * The single source of truth for leave balances (V310). Every paid leave type keeps its OWN balance
 * — the old Annual/Sick/Casual consolidation is gone — and every reader/writer of a balance
 * (LeaveService, attendance penalties, payroll, payslips, the admin screens) goes through here.
 *
 * <ul>
 *   <li><b>ANNUAL</b> paid types: one {@link LeaveBalance} per employee, type and leave year, with a
 *       current-year bucket (credited by {@link LeaveAccrualService} from the employee's leave plan) and a carried-forward
 *       bucket that can only cover leave dated on/before its expiry date. Rows are created lazily.</li>
 *   <li><b>PER_OCCURRENCE</b> paid types (Maternity): a {@link LeaveOccurrence}, not a yearly balance.</li>
 *   <li><b>UNPAID</b> types: unlimited — nothing is ever created, read or deducted.</li>
 * </ul>
 * Pending requests reserve days in each leave-year bucket they touch; approval deducts.
 *
 * <p>V314: {@code total_days} is what has been <b>credited</b> so far ({@link LeaveAccrualService}).
 * Requests and approvals may also take credits still to come this year in advance, up to the plan's "below zero up
 * to" days ({@link #advanceAllowance}), so {@code used_days} can exceed {@code total_days}; later credits recover it.
 * The year's total can never pass its quota, because only credits still to come can be taken in advance. What is
 * shown as the balance, the "use paid leave before unpaid" rule and penalty debits use credited days only.
 * Types an employee isn't eligible for ({@link LeaveEligibilityService}) get no new balance rows.
 */
@Service
@RequiredArgsConstructor
public class LeaveBalanceService {

    private static final LocalDate FAR_PAST = LocalDate.of(1900, 1, 1);
    private static final LocalDate FAR_FUTURE = LocalDate.of(9999, 12, 31);

    private final LeaveTypeRepository leaveTypeRepository;
    private final LeaveBalanceRepository leaveBalanceRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final LeavePlanRuleService planRuleService;
    private final LeaveOccurrenceRepository occurrenceRepository;
    private final AttendanceProperties attendanceProperties;
    private final LeaveAccrualService accrualService;
    private final LeaveEligibilityService eligibilityService;
    // LV-11: every change to a balance row is also a ledger entry.
    private final LeaveLedger ledger;

    // ── Leave year ──────────────────────────────────────────────────────────────────────────────
    // YE-06: the leave year follows the organisation's start month (LeaveYear, FiscalYear.containing); January-December
    // by default. A leave year is identified by its start year. Every leave-year calculation goes through these.

    public static int leaveYearOf(LocalDate date) {
        return LeaveYear.of(date);
    }

    public static LocalDate yearStart(int year) {
        return LeaveYear.start(year);
    }

    public static LocalDate yearEnd(int year) {
        return LeaveYear.end(year);
    }

    /** "2026", or "FY 2026-27" for a leave year that doesn't start in January. */
    public static String yearLabel(int year) {
        return LeaveYear.label(year);
    }

    /** "Today" in the business timezone, not the JVM's. */
    public LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    /** {@link #daysByYear(LocalDate, LocalDate, BigDecimal)} from the request's charged dates when it has them (LV-07). */
    public static Map<Integer, BigDecimal> daysByYear(LocalDate start, LocalDate end, BigDecimal totalDays, LeaveDayCounts counts) {
        return counts != null ? counts.byYear() : daysByYear(start, end, totalDays);
    }

    /** The days of [start, end] that fall in each leave year (a half day is always a single date). */
    public static Map<Integer, BigDecimal> daysByYear(LocalDate start, LocalDate end, BigDecimal totalDays) {
        Map<Integer, BigDecimal> out = new TreeMap<>();
        if (leaveYearOf(start) == leaveYearOf(end)) {
            out.put(leaveYearOf(start), totalDays);
            return out;
        }
        for (int y = leaveYearOf(start); y <= leaveYearOf(end); y++) {
            LocalDate from = start.isAfter(yearStart(y)) ? start : yearStart(y);
            LocalDate to = end.isBefore(yearEnd(y)) ? end : yearEnd(y);
            out.put(y, BigDecimal.valueOf(ChronoUnit.DAYS.between(from, to) + 1));
        }
        return out;
    }

    /** {@link #daysOnOrBefore(LocalDate, LocalDate, BigDecimal, int, LocalDate)} from the charged dates when known (LV-07). */
    static BigDecimal daysOnOrBefore(LocalDate start, LocalDate end, BigDecimal totalDays, int year, LocalDate cutoff,
                                     LeaveDayCounts counts) {
        return counts != null ? counts.onOrBefore(year, cutoff) : daysOnOrBefore(start, end, totalDays, year, cutoff);
    }

    /** The days of the request in {@code year} dated on/before {@code cutoff} (null = all of them). */
    static BigDecimal daysOnOrBefore(LocalDate start, LocalDate end, BigDecimal totalDays, int year, LocalDate cutoff) {
        BigDecimal inYear = daysByYear(start, end, totalDays).getOrDefault(year, ZERO);
        if (cutoff == null) return inYear;
        LocalDate from = start.isAfter(yearStart(year)) ? start : yearStart(year);
        LocalDate to = end.isBefore(yearEnd(year)) ? end : yearEnd(year);
        if (cutoff.isBefore(to)) to = cutoff;
        if (to.isBefore(from)) return ZERO;
        if (start.equals(end)) return inYear;
        return BigDecimal.valueOf(ChronoUnit.DAYS.between(from, to) + 1);
    }

    // ── Entitlement ─────────────────────────────────────────────────────────────────────────────

    /**
     * Days of {@code type} in the employee's leave plan on {@code date} (per year, or per occurrence);
     * empty for unpaid (unlimited). A paid type not in the plan has 0.
     */
    public Optional<BigDecimal> entitlementDays(UUID employeeUserId, LeaveType type, LocalDate date) {
        if (!type.isPaid()) return Optional.empty();
        return Optional.of(planRuleService.ruleFor(employeeUserId, type.getId(), date)
                .map(LeavePlanCatalog.TypeRule::creditedQuota).orElse(ZERO)); // LV-02: 0 for earned-only / unlimited
    }

    /**
     * The (employee, type, year) balance, created (0 credited) if it doesn't exist yet and brought up
     * to date with every credit due by today, so new hires and new types are credited immediately.
     */
    @Transactional
    public LeaveBalance ensureBalance(UUID employeeUserId, LeaveType type, int year) {
        if (!type.isAnnualBalance()) {
            throw new IllegalArgumentException(type.getName() + " does not keep a yearly balance");
        }
        if (leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(employeeUserId, type.getId(), year).isEmpty()) {
            leaveBalanceRepository.insertIfAbsent(employeeUserId, type.getId(), year, ZERO);
        }
        accrualService.accrue(employeeUserId, type, year);
        return leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(employeeUserId, type.getId(), year)
                .orElseThrow();
    }

    /** Opening balances for every active regular paid type the employee is eligible for (new hires, new types). Idempotent. */
    @Transactional
    public void ensureBalances(UUID employeeUserId, int year) {
        for (LeaveType type : eligibleAnnualTypes(employeeUserId)) ensureBalance(employeeUserId, type, year);
    }

    private List<LeaveType> eligibleAnnualTypes(UUID employeeUserId) {
        return eligibilityService.eligibleTypes(employeeUserId, leaveTypeRepository.findByActiveTrueOrderByNameAsc().stream()
                .filter(LeaveType::isAnnualBalance).toList());
    }

    // ── Position (what's left) ──────────────────────────────────────────────────────────────────

    /** One balance row with its pending reservations, as of today. */
    public record AnnualPosition(LeaveBalance balance, BigDecimal currentAvailable, BigDecimal carriedForwardAvailable,
                                 BigDecimal pendingDays, BigDecimal pendingCarryForwardEligible, boolean carryForwardOpen,
                                 LeaveAccrualService.Projection projection) {
        /** Carried-forward days still usable: all of them before expiry; afterwards only what pending leave dated before expiry claims. */
        public BigDecimal usableCarryForward() {
            return carryForwardOpen ? carriedForwardAvailable : carriedForwardAvailable.min(pendingCarryForwardEligible);
        }

        /** From credited days only; negative when leave was taken in advance. */
        public BigDecimal remaining() {
            return currentAvailable.add(usableCarryForward()).subtract(pendingDays);
        }

        /** Credits still to come this year. */
        public BigDecimal upcomingCredits() {
            return projection.upcomingDays();
        }

        /** What a new request may use: what is left, plus credits still to come up to {@code advanceLimit} days. */
        public BigDecimal availableToApply(BigDecimal advanceLimit) {
            return remaining().add(advanceAllowance(upcomingCredits(), advanceLimit));
        }
    }

    /**
     * Days of credits still to come a request may take in advance: the plan's "below zero up to" days, never more than
     * what is still to come this year, so the year's total stays within its quota.
     */
    static BigDecimal advanceAllowance(BigDecimal upcoming, BigDecimal advanceLimit) {
        return upcoming.min(advanceLimit).max(ZERO);
    }

    public AnnualPosition position(LeaveBalance b, UUID excludeRequestId) {
        int year = b.getYear();
        List<LeaveRequest> pendings = leaveRequestRepository.findPendingOverlapping(
                b.getEmployeeUserId(), b.getLeaveType().getId(), yearStart(year), yearEnd(year));
        return position(b, pendings, excludeRequestId, accrualService.project(b.getEmployeeUserId(), b.getLeaveType(), year));
    }

    /**
     * {@link #position(LeaveBalance, UUID)} from already loaded facts: {@code pendings} the balance's PENDING requests
     * (any that don't overlap its leave year count 0), {@code projection} its credits still to come.
     */
    AnnualPosition position(LeaveBalance b, Collection<LeaveRequest> pendings, UUID excludeRequestId,
                            LeaveAccrualService.Projection projection) {
        int year = b.getYear();
        LocalDate cutoff = b.getCarriedForwardExpiresOn();
        BigDecimal pending = ZERO;
        BigDecimal pendingEligible = ZERO;
        for (LeaveRequest r : pendings) {
            if (r.getId().equals(excludeRequestId)) continue;
            LeaveDayCounts counts = LeaveDayCounts.parse(r.getDayCounts());
            pending = pending.add(daysByYear(r.getStartDate(), r.getEndDate(), r.getTotalDays(), counts).getOrDefault(year, ZERO));
            pendingEligible = pendingEligible.add(daysOnOrBefore(r.getStartDate(), r.getEndDate(), r.getTotalDays(), year, cutoff, counts));
        }
        return new AnnualPosition(b,
                b.getTotalDays().subtract(b.getUsedDays()),
                carriedForwardAvailable(b),
                pending,
                pendingEligible,
                cutoff == null || !today().isAfter(cutoff),
                projection);
    }

    static BigDecimal carriedForwardAvailable(LeaveBalance b) {
        return b.getCarriedForwardDays().subtract(b.getCarriedForwardUsedDays())
                .subtract(b.getCarriedForwardExpiredDays()).max(ZERO);
    }

    /** Remaining entitlement of the occurrence a request starting on {@code date} would draw from. */
    public record OccurrencePosition(LeaveOccurrence occurrence, BigDecimal entitlement, BigDecimal used, BigDecimal pending) {
        public BigDecimal remaining() {
            return entitlement.subtract(used).subtract(pending);
        }
    }

    public OccurrencePosition occurrencePosition(UUID employeeUserId, LeaveType type, LocalDate date, UUID excludeRequestId) {
        List<LeaveRequest> pendings = leaveRequestRepository.findPendingOverlapping(employeeUserId, type.getId(), FAR_PAST, FAR_FUTURE)
                .stream().filter(r -> !r.getId().equals(excludeRequestId)).toList();
        Optional<LeaveOccurrence> covering = occurrenceRepository.findCovering(employeeUserId, type.getId(), date);
        if (covering.isPresent()) {
            LeaveOccurrence o = covering.get();
            BigDecimal pending = sum(pendings.stream()
                    .filter(r -> !r.getStartDate().isBefore(o.getStartDate()) && !r.getStartDate().isAfter(o.getWindowEndDate())));
            return new OccurrencePosition(o, o.getEntitlementDays(), o.getUsedDays(), pending);
        }
        // No occurrence yet: a new one would open at `date`. Pending requests not inside an existing
        // occurrence and within one window of `date` would share it, so they are reserved against it.
        int months = windowMonths(type);
        BigDecimal pending = sum(pendings.stream()
                .filter(r -> occurrenceRepository.findCovering(employeeUserId, type.getId(), r.getStartDate()).isEmpty())
                .filter(r -> r.getStartDate().isAfter(date.minusMonths(months)) && r.getStartDate().isBefore(date.plusMonths(months))));
        return new OccurrencePosition(null, entitlementDays(employeeUserId, type, date).orElse(ZERO), ZERO, pending);
    }

    private static BigDecimal sum(java.util.stream.Stream<LeaveRequest> requests) {
        return requests.map(LeaveRequest::getTotalDays).reduce(ZERO, BigDecimal::add);
    }

    private static int windowMonths(LeaveType type) {
        if (type.getOccurrenceWindowMonths() == null) {
            throw new IllegalStateException(type.getName() + " has no occurrence window configured");
        }
        return type.getOccurrenceWindowMonths();
    }

    // ── Request validation and approval ─────────────────────────────────────────────────────────

    /**
     * Submission/edit check: can [start, end] still be covered? Each leave year a request touches is
     * checked against that year's own balance; carried-forward days count only for dates on/before
     * their expiry. {@code excludeRequestId} keeps an edited request from reserving against itself.
     */
    @Transactional
    public void requireAvailable(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate end,
                                 BigDecimal totalDays, UUID excludeRequestId) {
        requireAvailable(employeeUserId, type, start, end, totalDays, excludeRequestId, null);
    }

    /** {@code counts}: the request's charged dates (LV-07), so a range with uncounted days splits per year correctly. */
    @Transactional
    public void requireAvailable(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate end,
                                 BigDecimal totalDays, UUID excludeRequestId, LeaveDayCounts counts) {
        shortfall(employeeUserId, type, start, end, totalDays, excludeRequestId, counts)
                .ifPresent(message -> { throw new IllegalArgumentException(message); });
    }

    /**
     * {@link #requireAvailable}'s check without throwing: why the balance can't cover [start, end], or empty when it
     * can. For callers that try several date ranges inside one transaction (not enough balance → two requests), where a
     * thrown exception would mark the whole transaction rollback-only.
     */
    @Transactional
    public Optional<String> shortfall(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate end,
                                      BigDecimal totalDays, UUID excludeRequestId, LeaveDayCounts counts) {
        if (!type.isPaid() || type.isOptionalHoliday() || unlimitedInPlan(employeeUserId, type, start)) return Optional.empty();
        if (type.isPerOccurrence()) {
            OccurrencePosition p = occurrencePosition(employeeUserId, type, start, excludeRequestId);
            if (p.remaining().compareTo(totalDays) < 0) {
                return Optional.of("Leave request exceeds your available " + type.getName()
                        + " entitlement of " + formatDays(p.remaining().max(ZERO)) + " days for this occurrence.");
            }
            return Optional.empty();
        }
        Map<Integer, BigDecimal> segments = daysByYear(start, end, totalDays, counts);
        for (Map.Entry<Integer, BigDecimal> seg : segments.entrySet()) {
            int year = seg.getKey();
            LeaveBalance b = ensureBalance(employeeUserId, type, year);
            AnnualPosition p = position(b, excludeRequestId);
            BigDecimal eligible = daysOnOrBefore(start, end, totalDays, year, b.getCarriedForwardExpiresOn(), counts);
            BigDecimal demand = p.pendingDays().add(seg.getValue());
            BigDecimal supply = p.currentAvailable()
                    .add(p.carriedForwardAvailable().min(p.pendingCarryForwardEligible().add(eligible)))
                    // Credits still to come this year, up to the plan's "below zero up to" days.
                    .add(advanceAllowance(p.upcomingCredits(), negativeLimit(employeeUserId, type, segmentStart(start, year))));
            if (supply.compareTo(demand) < 0) {
                // YE-03: name the leave year that is short — a cross-year request is checked per year.
                BigDecimal left = supply.subtract(p.pendingDays()).max(ZERO);
                return Optional.of("Not enough " + yearLabel(year) + " " + type.getName() + ": " + formatDays(left)
                        + (left.compareTo(BigDecimal.ONE) == 0 ? " day" : " days") + " available, "
                        + formatDays(seg.getValue()) + " requested.");
            }
        }
        return Optional.empty();
    }

    /**
     * V354: the days of a (new or edited) request that its balance doesn't cover yet — what is left of credited and
     * carried-forward days after the employee's other pending requests — so they are taken in advance. 0 for types
     * without a yearly balance (unpaid, per-occurrence, optional holiday, unlimited in the plan).
     */
    @Transactional
    public BigDecimal advanceDays(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate end,
                                  BigDecimal totalDays, UUID excludeRequestId, LeaveDayCounts counts) {
        if (!type.isAnnualBalance() || type.isOptionalHoliday() || unlimitedInPlan(employeeUserId, type, start)) return ZERO;
        BigDecimal advance = ZERO;
        for (Map.Entry<Integer, BigDecimal> seg : daysByYear(start, end, totalDays, counts).entrySet()) {
            BigDecimal remaining = position(ensureBalance(employeeUserId, type, seg.getKey()), excludeRequestId).remaining();
            advance = advance.add(seg.getValue().subtract(remaining.max(ZERO)).max(ZERO));
        }
        return advance;
    }

    /**
     * Approval: deducts the request. Per leave year, carried-forward days (only for dates on/before
     * expiry) and current-year days are used in the type's configured priority. Throws
     * IllegalStateException when the days no longer fit (the caller's transaction rolls back).
     */
    @Transactional
    public void consume(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate end, BigDecimal totalDays) {
        consume(employeeUserId, type, start, end, totalDays, null);
    }

    /** {@code counts}: the request's charged dates (LV-07); null for a request made before V323. */
    @Transactional
    public void consume(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate end, BigDecimal totalDays,
                        LeaveDayCounts counts) {
        consume(employeeUserId, type, start, end, totalDays, counts, null, null);
    }

    /**
     * LV-11: as above, with the approved request and the approver for its AVAILED ledger entries. Returns the days
     * taken in advance: those not covered by the current year's credited days (or carried-forward days), V354.
     */
    @Transactional
    public BigDecimal consume(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate end, BigDecimal totalDays,
                              LeaveDayCounts counts, UUID requestId, UUID actorId) {
        if (!type.isPaid() || type.isOptionalHoliday() || unlimitedInPlan(employeeUserId, type, start)) return ZERO;
        if (type.isPerOccurrence()) {
            LeaveOccurrence o = occurrenceRepository.findCovering(employeeUserId, type.getId(), start)
                    .orElseGet(() -> openOccurrence(employeeUserId, type, start));
            if (o.getEntitlementDays().subtract(o.getUsedDays()).compareTo(totalDays) < 0) {
                throw insufficient();
            }
            o.setUsedDays(o.getUsedDays().add(totalDays));
            occurrenceRepository.save(o);
            return ZERO;
        }
        BigDecimal advance = ZERO;
        for (Map.Entry<Integer, BigDecimal> seg : daysByYear(start, end, totalDays, counts).entrySet()) {
            LeaveBalance b = ensureBalance(employeeUserId, type, seg.getKey());
            BigDecimal days = seg.getValue();
            BigDecimal eligible = daysOnOrBefore(start, end, totalDays, seg.getKey(), b.getCarriedForwardExpiresOn(), counts).min(days);
            BigDecimal cfAvailable = carriedForwardAvailable(b);
            BigDecimal current = b.getTotalDays().subtract(b.getUsedDays());
            BigDecimal fromCf;
            LocalDate segmentStart = start.isAfter(yearStart(seg.getKey())) ? start : yearStart(seg.getKey());
            String priority = planRuleService.ruleFor(employeeUserId, type.getId(), segmentStart)
                    .map(LeavePlanCatalog.TypeRule::carryForwardPriority).orElse(LeaveType.CF_FIRST);
            if (LeaveType.CURRENT_FIRST.equals(priority)) {
                // Days after expiry can only come from the current year; whatever current is left covers
                // the eligible days next, and only the rest falls back to carried-forward.
                BigDecimal currentLeftForEligible = current.subtract(days.subtract(eligible)).max(ZERO);
                fromCf = cfAvailable.min(eligible.subtract(currentLeftForEligible).max(ZERO));
            } else {
                fromCf = cfAvailable.min(eligible);
            }
            BigDecimal fromCurrent = days.subtract(fromCf);
            // Credits still to come this year may be used in advance (used_days then exceeds total_days), up to the plan's
            // "below zero up to" days.
            BigDecimal upcoming = accrualService.project(employeeUserId, type, seg.getKey()).upcomingDays();
            if (fromCurrent.compareTo(current.add(advanceAllowance(upcoming, negativeLimit(employeeUserId, type, segmentStart)))) > 0) {
                throw insufficient();
            }
            advance = advance.add(fromCurrent.subtract(current.max(ZERO)).max(ZERO));
            b.setCarriedForwardUsedDays(b.getCarriedForwardUsedDays().add(fromCf));
            b.setUsedDays(b.getUsedDays().add(fromCurrent));
            leaveBalanceRepository.save(b);
            String note = "Leave " + start + (end.equals(start) ? "" : " to " + end);
            LocalDate date = start.isAfter(yearStart(seg.getKey())) ? start : yearStart(seg.getKey());
            ledger.record(employeeUserId, type, seg.getKey(), date, LeaveLedgerEntry.AVAILED, LeaveLedgerEntry.CARRIED,
                    fromCf.negate(), "LEAVE_REQUEST", requestId, note, actorId);
            ledger.record(employeeUserId, type, seg.getKey(), date, LeaveLedgerEntry.AVAILED, LeaveLedgerEntry.CURRENT,
                    fromCurrent.negate(), "LEAVE_REQUEST", requestId, note, actorId);
        }
        return advance;
    }

    /**
     * LV-08: gives back days a cancelled (or partly cancelled) approved request had deducted — {@code perYear}
     * leave year -> days. {@code start}: the request's original start, which decided the plan rule at approval.
     * Annual types get the days back via {@link #credit} (carried-forward first, then the current year);
     * per-occurrence types reduce the occurrence's used days. Unpaid and unlimited types deducted nothing.
     */
    @Transactional
    public void release(UUID employeeUserId, LeaveType type, LocalDate start, Map<Integer, BigDecimal> perYear) {
        release(employeeUserId, type, start, perYear, null, null);
    }

    /** LV-11: as above, with the cancelled request and the actor for its CANCELLED ledger entries. */
    @Transactional
    public void release(UUID employeeUserId, LeaveType type, LocalDate start, Map<Integer, BigDecimal> perYear,
                        UUID requestId, UUID actorId) {
        if (!type.isPaid() || type.isOptionalHoliday() || unlimitedInPlan(employeeUserId, type, start)) return;
        if (type.isPerOccurrence()) {
            BigDecimal total = perYear.values().stream().reduce(ZERO, BigDecimal::add);
            occurrenceRepository.findCovering(employeeUserId, type.getId(), start).ifPresent(o -> {
                o.setUsedDays(o.getUsedDays().subtract(total).max(ZERO));
                occurrenceRepository.save(o);
            });
            return;
        }
        perYear.forEach((year, days) -> {
            if (days.signum() > 0) {
                creditBack(employeeUserId, type, year, days, LeaveLedgerEntry.CANCELLED, "LEAVE_REQUEST", requestId,
                        "Leave cancelled, days given back", actorId);
            }
        });
    }

    /**
     * The plan's "below zero up to" days for the type on {@code date}: how much of the credits still to come this year
     * may be taken in advance. 0 when the type is credited all at once.
     */
    public BigDecimal negativeLimit(UUID employeeUserId, LeaveType type, LocalDate date) {
        if (!type.isAnnualBalance()) return ZERO;
        return planRuleService.ruleFor(employeeUserId, type.getId(), date)
                .map(LeavePlanCatalog.TypeRule::advanceLimit).orElse(ZERO);
    }

    private static LocalDate segmentStart(LocalDate start, int year) {
        return start.isAfter(yearStart(year)) ? start : yearStart(year);
    }

    /** LV-02: the employee's plan gives this paid type without limit — nothing is checked or deducted. */
    private boolean unlimitedInPlan(UUID employeeUserId, LeaveType type, LocalDate date) {
        return planRuleService.ruleFor(employeeUserId, type.getId(), date).map(LeavePlanCatalog.TypeRule::unlimited).orElse(false);
    }

    private static IllegalStateException insufficient() {
        return new IllegalStateException("Employee no longer has sufficient balance to approve this request");
    }

    // ponytail: two first-ever approvals for the same employee racing could open two occurrences;
    // approvals are human-paced. Add a per-employee advisory lock if that ever matters.
    private LeaveOccurrence openOccurrence(UUID employeeUserId, LeaveType type, LocalDate start) {
        return occurrenceRepository.save(LeaveOccurrence.builder()
                .employeeUserId(employeeUserId)
                .leaveType(type)
                .startDate(start)
                .windowEndDate(start.plusMonths(windowMonths(type)).minusDays(1))
                .entitlementDays(entitlementDays(employeeUserId, type, start).orElse(ZERO))
                .build());
    }

    /**
     * Paid days still available across every active regular paid type for {@code year} (the "use paid leave first"
     * rule). Deliberately not a net total: a type taken below zero counts as 0 and never offsets the days another
     * type still has, so unpaid leave stays closed until every paid type is at or below zero.
     */
    @Transactional
    public BigDecimal availablePaidDays(UUID employeeUserId, int year, UUID excludeRequestId) {
        return availablePaidDaysByType(employeeUserId, year, excludeRequestId).values().stream().reduce(ZERO, BigDecimal::add);
    }

    /** {@link #availablePaidDays} per type (types with nothing left included, as 0), in the order types are listed. */
    @Transactional
    public Map<LeaveType, BigDecimal> availablePaidDaysByType(UUID employeeUserId, int year, UUID excludeRequestId) {
        Map<LeaveType, BigDecimal> out = new java.util.LinkedHashMap<>();
        for (LeaveType type : eligibleAnnualTypes(employeeUserId)) {
            out.put(type, position(ensureBalance(employeeUserId, type, year), excludeRequestId).remaining().max(ZERO));
        }
        return out;
    }

    // ── Attendance penalties ────────────────────────────────────────────────────────────────────

    /**
     * Penalty debit of up to {@code max} days from this type's balance for the incident's leave year,
     * carried-forward first while it still covers the incident date. Like before V310, pending
     * reservations are not considered. Returns the days actually debited.
     */
    @Transactional
    public BigDecimal debitUpTo(UUID employeeUserId, LeaveType type, LocalDate date, BigDecimal max) {
        return debitUpTo(employeeUserId, type, date, max, null);
    }

    /** LV-11: as above, with the penalty for its PENALTY ledger entries. */
    @Transactional
    public BigDecimal debitUpTo(UUID employeeUserId, LeaveType type, LocalDate date, BigDecimal max, UUID penaltyId) {
        if (!type.isAnnualBalance() || max == null || max.signum() <= 0) return ZERO;
        if (!eligibilityService.isEligible(employeeUserId, type)) return ZERO; // falls through to the next type or LOP
        LeaveBalance b = ensureBalance(employeeUserId, type, leaveYearOf(date));
        LocalDate cutoff = b.getCarriedForwardExpiresOn();
        BigDecimal cfAvailable = cutoff == null || !date.isAfter(cutoff) ? carriedForwardAvailable(b) : ZERO;
        BigDecimal fromCf = cfAvailable.min(max);
        BigDecimal fromCurrent = b.getTotalDays().subtract(b.getUsedDays()).max(ZERO).min(max.subtract(fromCf));
        // Paid leave covers a penalty only in full units: a whole day while a day or more is asked for, or the
        // whole remaining part (e.g. a half day). A fraction short of that is not taken (the rest of the penalty
        // becomes Loss of Pay), so 0.5 left against a 1-day penalty stays untouched and the whole day is LOP.
        BigDecimal covered = fromCf.add(fromCurrent);
        BigDecimal usable = max.compareTo(BigDecimal.ONE) >= 0
                ? covered.setScale(0, java.math.RoundingMode.FLOOR)
                : (covered.compareTo(max) >= 0 ? max : ZERO);
        if (usable.compareTo(covered) < 0) {
            fromCf = fromCf.min(usable);
            fromCurrent = usable.subtract(fromCf);
        }
        if (fromCf.signum() == 0 && fromCurrent.signum() == 0) return ZERO;
        b.setCarriedForwardUsedDays(b.getCarriedForwardUsedDays().add(fromCf));
        b.setUsedDays(b.getUsedDays().add(fromCurrent));
        leaveBalanceRepository.save(b);
        String note = "Attendance penalty on " + date;
        ledger.record(employeeUserId, type, leaveYearOf(date), date, LeaveLedgerEntry.PENALTY, LeaveLedgerEntry.CARRIED,
                fromCf.negate(), "PENALTY", penaltyId, note, null);
        ledger.record(employeeUserId, type, leaveYearOf(date), date, LeaveLedgerEntry.PENALTY, LeaveLedgerEntry.CURRENT,
                fromCurrent.negate(), "PENALTY", penaltyId, note, null);
        return fromCf.add(fromCurrent);
    }

    /**
     * Reverses a penalty debit. Debits draw on carried-forward first, so the credit goes back there
     * first, then to the current year. Returns false when there is no balance row to credit.
     */
    // ponytail: a debit's exact bucket split isn't recorded, so a later approval in between can shift
    // which bucket gets the credit back; the total is always exact. Store the split if expiry disputes arise.
    @Transactional
    public boolean credit(UUID employeeUserId, LeaveType type, int year, BigDecimal days) {
        return credit(employeeUserId, type, year, days, null, null);
    }

    /** LV-11: a penalty reversal with the penalty and actor for its PENALTY (positive) ledger entries. */
    @Transactional
    public boolean credit(UUID employeeUserId, LeaveType type, int year, BigDecimal days, UUID penaltyId, UUID actorId) {
        return creditBack(employeeUserId, type, year, days, LeaveLedgerEntry.PENALTY, "PENALTY", penaltyId,
                "Attendance penalty reversed", actorId);
    }

    // ── Leave-year change ───────────────────────────────────────────────────────────────────────

    /** Ledger source of the entries a leave-year change writes (the change is the source id). */
    public static final String SOURCE_YEAR_CHANGE = "LEAVE_YEAR_CHANGE";

    /**
     * Leave-year change (V371): an approved request's days now dated in another leave year leave {@code year}'s
     * balance — carried-forward first, as a cancellation gives them back. False when there is no balance row.
     */
    @Transactional
    public boolean moveOut(UUID employeeUserId, LeaveType type, int year, BigDecimal days, UUID changeId, String note, UUID actorId) {
        return creditBack(employeeUserId, type, year, days, LeaveLedgerEntry.YEAR_CHANGE, SOURCE_YEAR_CHANGE, changeId, note, actorId);
    }

    /**
     * Leave-year change (V371): the same days arrive in {@code year}'s balance as current-year days used. Never refused:
     * the leave stays approved; days beyond the year's credits are advance leave, and beyond its credits still to come a
     * leave debt settled in payroll ({@link LeaveDebtService}).
     */
    @Transactional
    public void moveIn(UUID employeeUserId, LeaveType type, int year, BigDecimal days, UUID changeId, String note, UUID actorId) {
        if (days.signum() <= 0) return;
        leaveBalanceRepository.insertIfAbsent(employeeUserId, type.getId(), year, ZERO);
        LeaveBalance b = leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(employeeUserId, type.getId(), year).orElseThrow();
        b.setUsedDays(b.getUsedDays().add(days));
        leaveBalanceRepository.save(b);
        ledger.record(employeeUserId, type, year, today(), LeaveLedgerEntry.YEAR_CHANGE, LeaveLedgerEntry.CURRENT, days.negate(),
                SOURCE_YEAR_CHANGE, changeId, note, actorId);
    }

    /** Whether the employee's plan gives {@code type} without limit on {@code date} (nothing was deducted for it). */
    public boolean unlimitedOn(UUID employeeUserId, LeaveType type, LocalDate date) {
        return unlimitedInPlan(employeeUserId, type, date);
    }

    /** Puts days back, carried-forward first, then the current year, and records them (see {@link #credit}). */
    private boolean creditBack(UUID employeeUserId, LeaveType type, int year, BigDecimal days, String entryType,
                               String sourceType, UUID sourceId, String note, UUID actorId) {
        Optional<LeaveBalance> row = leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(employeeUserId, type.getId(), year);
        row.ifPresent(b -> {
            BigDecimal toCf = b.getCarriedForwardUsedDays().min(days);
            BigDecimal usedBefore = b.getUsedDays();
            b.setCarriedForwardUsedDays(b.getCarriedForwardUsedDays().subtract(toCf));
            b.setUsedDays(b.getUsedDays().subtract(days.subtract(toCf)).max(ZERO));
            leaveBalanceRepository.save(b);
            LocalDate date = today();
            ledger.record(employeeUserId, type, year, date, entryType, LeaveLedgerEntry.CARRIED, toCf, sourceType, sourceId, note, actorId);
            ledger.record(employeeUserId, type, year, date, entryType, LeaveLedgerEntry.CURRENT,
                    usedBefore.subtract(b.getUsedDays()), sourceType, sourceId, note, actorId);
        });
        return row.isPresent();
    }

    // ── Crediting dry run ───────────────────────────────────────────────────────────────────────

    /**
     * The crediting dry run ({@link LeaveAccrualService#preview}) with each line's balance today and after the credit:
     * the balance the employee's Leave page shows for that type and leave year (credited − used + usable carried
     * forward − pending), plus the days the period would credit. A leave year with no balance row yet starts at 0
     * (less any leave already requested in it). Nothing is written.
     *
     * <p>The balances and pending requests of every line are loaded in two queries, not per line: a preview covers every
     * employee for every type (two types and 760 employees on a hosted database ran past the 30-second transaction
     * limit when each line looked its own up).
     */
    @Transactional(readOnly = true)
    public com.nforce.onehr.dto.LeaveConfigDtos.AccrualPreview creditingPreview(LocalDate asOf) {
        com.nforce.onehr.dto.LeaveConfigDtos.AccrualPreview p = accrualService.preview(asOf);
        if (p.lines().isEmpty()) return p;
        Map<UUID, LeaveType> types = leaveTypeRepository.findAll().stream()
                .collect(Collectors.toMap(LeaveType::getId, Function.identity(), (a, b) -> a));
        int minYear = p.lines().stream().mapToInt(com.nforce.onehr.dto.LeaveConfigDtos.AccrualPreviewLine::year).min().orElseThrow();
        int maxYear = p.lines().stream().mapToInt(com.nforce.onehr.dto.LeaveConfigDtos.AccrualPreviewLine::year).max().orElseThrow();
        Map<String, LeaveBalance> balances = new java.util.HashMap<>();
        for (LeaveBalance b : leaveBalanceRepository.findByYearGreaterThanEqual(minYear)) {
            if (b.getYear() <= maxYear) balances.put(balanceKey(b.getEmployeeUserId(), b.getLeaveType().getId(), b.getYear()), b);
        }
        Map<String, List<LeaveRequest>> pendings = new java.util.HashMap<>();
        for (LeaveRequest r : leaveRequestRepository.findAllPendingOverlapping(yearStart(minYear), yearEnd(maxYear))) {
            if (r.getLeaveType() == null) continue;
            pendings.computeIfAbsent(r.getEmployeeUserId() + "|" + r.getLeaveType().getId(), k -> new ArrayList<>()).add(r);
        }
        List<com.nforce.onehr.dto.LeaveConfigDtos.AccrualPreviewLine> lines = p.lines().stream()
                .map(l -> {
                    LeaveType type = types.get(l.leaveTypeId());
                    if (type == null) return l;
                    LeaveBalance b = balances.get(balanceKey(l.employeeUserId(), type.getId(), l.year()));
                    if (b == null) {
                        b = LeaveBalance.builder().employeeUserId(l.employeeUserId()).leaveType(type).year(l.year())
                                .totalDays(ZERO).usedDays(ZERO).carriedForwardDays(ZERO).carriedForwardUsedDays(ZERO)
                                .carriedForwardExpiredDays(ZERO).build();
                    }
                    LocalDate from = yearStart(l.year()), to = yearEnd(l.year());
                    List<LeaveRequest> inYear = pendings.getOrDefault(l.employeeUserId() + "|" + type.getId(), List.of()).stream()
                            .filter(r -> !r.getStartDate().isAfter(to) && !r.getEndDate().isBefore(from)).toList();
                    // the balance shown is what is left of credited days; credits still to come don't enter it
                    return l.withBalance(position(b, inYear, null, LeaveAccrualService.Projection.NONE).remaining());
                })
                .toList();
        return new com.nforce.onehr.dto.LeaveConfigDtos.AccrualPreview(p.asOf(), p.employees(), p.creditDays(), p.paused(), lines, p.period());
    }

    private static String balanceKey(UUID employeeUserId, UUID leaveTypeId, int year) {
        return employeeUserId + "|" + leaveTypeId + "|" + year;
    }

    // ── Display ─────────────────────────────────────────────────────────────────────────────────

    /**
     * An employee's balances for {@code year}: every regular paid type (rows created on first view),
     * every active per-occurrence type, and every active unpaid type as "unlimited". Inactive types
     * still show if the employee already has a balance row for them.
     */
    @Transactional
    public List<LeaveBalanceResponse> balancesFor(UUID employeeUserId, int year) {
        return balancesFor(employeeUserId, year, false);
    }

    /**
     * {@code includeInactive}: the admin view also lists balances the employee still holds on
     * deactivated types (flagged {@code leaveTypeActive = false}) so HR can correct them; the
     * employee's own view never shows a deactivated type.
     */
    @Transactional
    public List<LeaveBalanceResponse> balancesFor(UUID employeeUserId, int year, boolean includeInactive) {
        Map<UUID, LeaveBalance> rows = leaveBalanceRepository.findByEmployeeUserIdAndYear(employeeUserId, year).stream()
                .collect(Collectors.toMap(b -> b.getLeaveType().getId(), Function.identity(), (a, b) -> a));
        List<LeaveType> all = leaveTypeRepository.findAllByOrderByNameAsc();
        Set<UUID> eligible = eligibilityService.eligibleTypes(employeeUserId, all).stream().map(LeaveType::getId)
                .collect(Collectors.toSet());
        List<LeaveBalanceResponse> out = new ArrayList<>();
        LocalDate asOf = year == leaveYearOf(today()) ? today() : yearStart(year);
        for (LeaveType type : all) {
            boolean canUse = type.isActive() && eligible.contains(type.getId());
            if (canUse && type.isPaid() && unlimitedInPlan(employeeUserId, type, asOf)) {
                out.add(unlimitedResponse(type, year)); // LV-02: unlimited in the employee's plan
                continue;
            }
            if (type.isAnnualBalance()) {
                LeaveBalance b = rows.get(type.getId());
                if (canUse) {
                    b = ensureBalance(employeeUserId, type, year); // also catches up any credit due
                } else if (b == null || isEmpty(b) || (!type.isActive() && !includeInactive)) {
                    // A balance kept after losing eligibility stays visible unless empty; a deactivated
                    // type is hidden from the employee and only listed for HR.
                    continue;
                }
                out.add(toResponse(b));
            } else if (canUse) {
                out.add(type.isPerOccurrence() ? occurrenceResponse(employeeUserId, type) : unlimitedResponse(type, year));
            }
        }
        return out;
    }

    /**
     * Read-only view of a leave year that hasn't started (YE-04): existing rows as they are, and for a
     * type with no row yet the expected opening position — 0 credited, the year's quota still to come,
     * less pending leave already requested in that year. Nothing is created or credited.
     */
    @Transactional(readOnly = true)
    public List<LeaveBalanceResponse> expectedBalancesFor(UUID employeeUserId, int year) {
        Map<UUID, LeaveBalance> rows = leaveBalanceRepository.findByEmployeeUserIdAndYear(employeeUserId, year).stream()
                .collect(Collectors.toMap(b -> b.getLeaveType().getId(), Function.identity(), (a, b) -> a));
        List<LeaveType> all = leaveTypeRepository.findByActiveTrueOrderByNameAsc();
        Set<UUID> eligible = eligibilityService.eligibleTypes(employeeUserId, all).stream().map(LeaveType::getId)
                .collect(Collectors.toSet());
        List<LeaveBalanceResponse> out = new ArrayList<>();
        for (LeaveType type : all) {
            if (!eligible.contains(type.getId())) continue;
            if (type.isAnnualBalance()) {
                LeaveBalance b = rows.getOrDefault(type.getId(), LeaveBalance.builder()
                        .employeeUserId(employeeUserId).leaveType(type).year(year)
                        .totalDays(ZERO).usedDays(ZERO).carriedForwardDays(ZERO).carriedForwardUsedDays(ZERO)
                        .carriedForwardExpiredDays(ZERO).build());
                LeaveBalanceResponse r = toResponse(b);
                r.setExpected(true);
                out.add(r);
            } else {
                out.add(type.isPerOccurrence() ? occurrenceResponse(employeeUserId, type) : unlimitedResponse(type, year));
            }
        }
        return out;
    }

    private static boolean isEmpty(LeaveBalance b) {
        return b.getTotalDays().signum() == 0 && b.getUsedDays().signum() == 0 && b.getCarriedForwardDays().signum() == 0;
    }

    /** Existing regular-paid balance rows of several employees (My Team) — read-only, nothing created. */
    @Transactional(readOnly = true)
    public List<LeaveBalanceResponse> existingBalances(Collection<UUID> employeeUserIds, int year) {
        return leaveBalanceRepository.findByEmployeeUserIdInAndYear(employeeUserIds, year).stream()
                .filter(b -> b.getLeaveType().isAnnualBalance() && b.getLeaveType().isActive())
                .map(b -> {
                    LeaveBalanceResponse r = toResponse(b);
                    r.setEmployeeUserId(b.getEmployeeUserId());
                    return r;
                })
                .toList();
    }

    public LeaveBalanceResponse toResponse(LeaveBalance b) {
        AnnualPosition p = position(b, null);
        LeaveType t = b.getLeaveType();
        // The plan's "below zero up to" days (rule on today / the year's first day): how much may be taken in advance.
        LocalDate asOf = b.getYear() == leaveYearOf(today()) ? today() : yearStart(b.getYear());
        BigDecimal negativeLimit = b.getEmployeeUserId() == null ? ZERO : negativeLimit(b.getEmployeeUserId(), t, asOf);
        return LeaveBalanceResponse.builder()
                .balanceId(b.getId())
                .leaveTypeId(t.getId())
                .leaveTypeCode(t.getCode())
                .leaveTypeName(t.getName())
                .leaveTypeActive(t.isActive())
                .classification(t.getClassification())
                .entitlementBasis(LeaveType.BASIS_ANNUAL)
                .year(b.getYear())
                .yearLabel(yearLabel(b.getYear()))
                .totalDays(b.getTotalDays())
                .usedDays(b.getUsedDays().add(b.getCarriedForwardUsedDays()))
                .pendingDays(p.pendingDays())
                .remainingDays(p.remaining())
                .carriedForwardDays(b.getCarriedForwardDays())
                .carriedForwardUsedDays(b.getCarriedForwardUsedDays())
                .carriedForwardExpiredDays(b.getCarriedForwardExpiredDays())
                .carriedForwardRemainingDays(p.usableCarryForward())
                .carriedForwardExpiresOn(b.getCarriedForwardExpiresOn())
                .creditFrequency(p.projection().frequency())
                .annualQuotaDays(b.getTotalDays().add(p.upcomingCredits()))
                .upcomingCreditDays(p.upcomingCredits())
                .availableToApplyDays(p.availableToApply(negativeLimit))
                .negativeLimitDays(negativeLimit)
                .nextCreditDate(p.projection().nextCreditDate())
                .nextCreditDays(p.projection().nextCreditDays())
                .build();
    }

    private LeaveBalanceResponse occurrenceResponse(UUID employeeUserId, LeaveType type) {
        LocalDate today = today();
        // The occurrence still open today (it may have started in the past or be scheduled to start soon).
        LeaveOccurrence current = occurrenceRepository.findByEmployeeUserIdAndLeaveTypeIdOrderByStartDateDesc(employeeUserId, type.getId())
                .stream().filter(o -> !o.getWindowEndDate().isBefore(today)).findFirst().orElse(null);
        OccurrencePosition p = occurrencePosition(employeeUserId, type, current != null ? current.getStartDate() : today, null);
        return LeaveBalanceResponse.builder()
                .leaveTypeId(type.getId())
                .leaveTypeCode(type.getCode())
                .leaveTypeName(type.getName())
                .classification(type.getClassification())
                .entitlementBasis(LeaveType.BASIS_PER_OCCURRENCE)
                .year(leaveYearOf(today)).yearLabel(yearLabel(leaveYearOf(today)))
                .totalDays(p.entitlement())
                .usedDays(p.used())
                .pendingDays(p.pending())
                .remainingDays(p.remaining())
                .occurrenceStartDate(current != null ? current.getStartDate() : null)
                .occurrenceWindowEndDate(current != null ? current.getWindowEndDate() : null)
                .build();
    }

    private static LeaveBalanceResponse unlimitedResponse(LeaveType type, int year) {
        return LeaveBalanceResponse.builder()
                .leaveTypeId(type.getId())
                .leaveTypeCode(type.getCode())
                .leaveTypeName(type.getName())
                .classification(type.getClassification())
                .entitlementBasis("UNLIMITED")
                .unlimited(true)
                .year(year).yearLabel(yearLabel(year))
                .build();
    }

    public static String formatDays(BigDecimal days) {
        return days.stripTrailingZeros().toPlainString();
    }
}
