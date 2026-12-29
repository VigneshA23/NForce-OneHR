package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.CreateLeaveRequestRequest;
import com.nforce.onehr.dto.LeaveCancellationDto;
import com.nforce.onehr.entity.LeaveCancellation;
import com.nforce.onehr.dto.LeaveBalanceResponse;
import com.nforce.onehr.dto.LeavePreviewResponse;
import com.nforce.onehr.dto.LeaveRequestResponse;
import com.nforce.onehr.dto.LeaveRuleSummary;
import com.nforce.onehr.dto.LeaveTypeResponse;
import com.nforce.onehr.dto.OptionalHolidayDtos;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.entity.AttendancePenalty;
import com.nforce.onehr.entity.AttendancePenaltyStatus;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.LeaveDurationType;
import com.nforce.onehr.entity.LeaveHalfDaySession;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveRequestAttachment;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AttendancePenaltyRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveCancellationRepository;
import com.nforce.onehr.repository.LeaveRequestAttachmentRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import org.springframework.beans.factory.ObjectProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Locale;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LeaveService {

    // Holders of leave:APPROVE:ALL (seeded: HR_ADMIN, SUPER_ADMIN) may decide any leave request
    // regardless of the literal manager relationship — same override convention as
    // RegularizationService/AssetService/OvertimeRequestService/AttendanceRequestService/
    // WebClockInService (ONEHR-140 follow-up: this service was the one workflow missing it,
    // causing HR Admin "Access Denied").
    private static final String APPROVER_OVERRIDE_AUTHORITY = "leave:APPROVE:ALL";
    // Required of every non-override approver, on top of being the request's reporting manager.
    private static final String APPROVER_TEAM_AUTHORITY = "leave:APPROVE:TEAM";

    // A REJECTED request never blocks a new overlapping submission — only these two statuses do.
    private static final Set<String> OVERLAP_BLOCKING_STATUSES = Set.of("PENDING", "APPROVED");

    // Matches RegularizationService's NOTIFICATION_DATE_FMT — same "d MMM yyyy" convention used
    // app-wide for dates embedded in notification text.
    private static final DateTimeFormatter NOTIFICATION_DATE_FMT = DateTimeFormatter.ofPattern("d MMM yyyy");
    private static final String APPROVALS_LINK = "/approvals?type=LEAVE";
    private static final String EMPLOYEE_LEAVE_LINK = "/my-requests?type=LEAVE";
    private static final String TEAM_LEAVE_LINK = "/my-team";
    /** LV-08: shown (never stored) for an approved request whose cancellation waits for the manager. */
    public static final String CANCEL_REQUESTED = "CANCEL_REQUESTED";
    /** LV-08: the employee withdrew the request while it was pending. */
    public static final String WITHDRAWN = "WITHDRAWN";
    /** LV-08: every day of the approved request was cancelled (days given back). */
    public static final String CANCELLED = "CANCELLED";

    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final LeaveTypeRepository leaveTypeRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    // V310: every balance read/write (per-type balances, carried-forward, occurrences) goes through here.
    private final LeaveBalanceService leaveBalanceService;
    private final CompOffService compOffService;
    private final LeaveEligibilityService leaveEligibilityService;
    private final LeaveYearEndService leaveYearEndService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final NotificationService notificationService;
    private final AttendanceProperties attendanceProperties;
    // LV-07: how many days a request takes — working days, plus weekly offs / holidays under the plan's
    // sandwich rule (weekly offs from the Weekly Off Policy governing each date, holidays from the Location).
    private final LeaveDayCalculator dayCalculator;
    private final EffectivePermissionService effectivePermissionService;
    private final AttendancePenaltyRepository attendancePenaltyRepository;
    // LV-02: the employee's plan rules (limits, notice, clubbing, attachments) and the attached files.
    private final LeaveRuleValidator ruleValidator;
    private final LeavePlanRuleService planRuleService;
    private final LeaveRequestAttachmentRepository attachmentRepository;
    // LV-08: cancellations shown on each request (the cancelling itself lives in LeaveCancellationService).
    private final LeaveCancellationRepository cancellationRepository;
    // LV-09: a request whose days fall in a payroll run past draft needs HR to approve it.
    private final LeavePayrollLocks payrollLocks;
    // LV-12: multi-level approval (Workflow Studio LEAVE rules) and approvers' delegations.
    private final LeaveApprovalChainService approvalChain;
    private final ApprovalDelegationService delegationService;
    // LV-13: hours of leave convert to days at the employee's shift length on the leave date.
    private final LeaveShiftHours shiftHours;
    // LV-14: optional holidays are taken with the built-in Optional Holiday type, outside leave plans.
    private final OptionalHolidayService optionalHolidays;
    // HR Revert/Undo: approvals and rejections are journaled with their exact prior state.
    private final com.nforce.onehr.service.revert.RevertJournal revertJournal;
    private static final ObjectMapper PENALTY_JSON = new ObjectMapper();
    // Looked up when used, which breaks the loop LeaveService -> ExceptionService ->
    // AttendancePenaltyEvaluationService -> EmployeeService -> LeaveService. Not @Lazy: that relies on the
    // compiler copying the annotation onto Lombok's constructor, which the editor's build does not always do.
    private final ObjectProvider<ExceptionService> exceptionService;

    /** Active leave types only: an inactive type can't be chosen for a new request (history keeps its own name). */
    @Transactional(readOnly = true)
    public List<LeaveTypeResponse> listTypes() {
        // Comp-Off is a leave type only while the company policy has Comp-Off switched on.
        boolean compOffOn = compOffService.policyEnabled();
        return leaveTypeRepository.findByActiveTrueOrderByNameAsc().stream()
                .filter(t -> compOffOn || !CompOffService.isCompOffType(t))
                .map(t -> LeaveTypeResponse.builder().id(t.getId()).code(t.getCode()).name(t.getName())
                        .classification(t.getClassification()).entitlementBasis(t.getEntitlementBasis())
                        .active(true).build())
                .collect(Collectors.toList());
    }

    /** Active types the caller may apply for: {@link #listTypes()} narrowed by each type's "applies to" rules. */
    @Transactional(readOnly = true)
    public List<LeaveTypeResponse> listMyTypes(String actorEmail) {
        User actor = requireActor(actorEmail);
        boolean compOffOn = compOffService.policyEnabled();
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        LeavePlanCatalog catalog = planRuleService.catalog(List.of(actor.getId()));
        Map<UUID, String> typeNames = new HashMap<>();
        leaveTypeRepository.findAll().forEach(t -> typeNames.put(t.getId(), t.getName()));
        BigDecimal myHoursPerDay = shiftHours.hoursPerDay(actor.getId(), today);
        // No leave before the joining date: the apply form starts its calendar there.
        LocalDate joining = joiningDateOf(actor.getId());
        // LV-06: a type held back today by tenure or probation is still listed, with when it becomes available
        // (leave starting on/after that date can already be applied for).
        List<LeaveTypeResponse> out = leaveEligibilityService.typesForEmployee(actor.getId(), leaveTypeRepository.findByActiveTrueOrderByNameAsc())
                .entrySet().stream()
                .filter(e -> compOffOn || !CompOffService.isCompOffType(e.getKey()))
                .filter(e -> !e.getKey().isOptionalHoliday())
                .map(e -> {
                    LeaveType t = e.getKey();
                    LeaveEligibilityService.Availability a = e.getValue();
                    return LeaveTypeResponse.builder().id(t.getId()).code(t.getCode()).name(t.getName())
                            .classification(t.getClassification()).entitlementBasis(t.getEntitlementBasis())
                            .systemKey(t.getSystemKey()).active(true)
                            .rules(catalog.ruleFor(actor.getId(), t.getId(), today)
                                    .map(r -> ruleSummary(r.limits(), typeNames, myHoursPerDay, CompOffService.isCompOffType(t))).orElse(null))
                            .availableFrom(a.available() ? null : a.availableFrom())
                            .availabilityNote(a.available() ? null : a.reason())
                            .joiningDate(joining)
                            .build();
                })
                .collect(Collectors.toCollection(ArrayList::new));
        // LV-14: offered while the employee's location has optional holidays they could still take.
        optionalHolidays.type().ifPresent(t -> optionalHolidays.optionsFor(actor.getId())
                .filter(o -> o.holidays().stream().anyMatch(c -> OptionalHolidayDtos.AVAILABLE.equals(c.status())))
                .ifPresent(o -> out.add(LeaveTypeResponse.builder().id(t.getId()).code(t.getCode()).name(t.getName())
                        .classification(t.getClassification()).entitlementBasis(t.getEntitlementBasis())
                        .systemKey(t.getSystemKey()).active(true).optionalHolidays(o).joiningDate(joining).build())));
        return out;
    }

    /** LV-02: the apply form's view of a type's rules. */
    private LeaveRuleSummary ruleSummary(LeavePlanCatalog.Limits l, Map<UUID, String> typeNames, BigDecimal hoursPerDay, boolean compOff) {
        return new LeaveRuleSummary(l.entitlementMode(), l.minDaysPerRequest(), l.maxDaysPerRequest(),
                l.maxRequestsPerMonth(), l.maxRequestsPerYear(), l.maxConsecutiveDays(), l.noticeDays(),
                l.noticeAppliesOverDays(), l.allowHalfDay(), l.allowHourly() || compOff, l.minHours(), l.attachmentRequiredOverDays(),
                LeaveRuleValidator.allowedExtensions(l), l.attachmentMaxMb(),
                l.clubbingBlocked().stream().map(id -> typeNames.getOrDefault(id, "another leave type")).sorted().toList(),
                hoursPerDay, l.sandwich().enabled(), l.sandwich().appliesTo(), l.sandwich().minDays(), l.sandwich().acrossRequests(),
                l.backdateDays());
    }

    /**
     * The caller's balances for the current leave year: one independent balance per paid type
     * (created on first view from the entitlement policy), Maternity-style types with their current
     * occurrence, and unpaid types as unlimited. Not read-only: missing balance rows are created.
     */
    @Transactional
    public List<LeaveBalanceResponse> listMyBalances(String actorEmail) {
        return listMyBalances(actorEmail, null);
    }

    /**
     * YE-04: the caller's balances for {@code year} — the current leave year (null = current) or the
     * next one, so an employee applying in December for January sees the balance those dates draw on.
     * The next year is a read-only "expected" view; no balance row is created by looking at it.
     */
    @Transactional
    public List<LeaveBalanceResponse> listMyBalances(String actorEmail, Integer year) {
        User actor = requireActor(actorEmail);
        LocalDate today = leaveBalanceService.today();
        int current = LeaveBalanceService.leaveYearOf(today);
        int y = requireViewableYear(year, today);
        return y == current
                ? leaveBalanceService.balancesFor(actor.getId(), y)
                : leaveBalanceService.expectedBalancesFor(actor.getId(), y);
    }

    /**
     * Balances can be viewed for the current leave year, and the next one only from the start of the current year's
     * last two months (1 November for a January leave year), the same rule as the year switcher ({@link LeaveYear#viewable}).
     * Enforced here so the next year's expected balance can't be read earlier by calling the API directly.
     */
    static int requireViewableYear(Integer year, LocalDate today) {
        int current = LeaveYear.of(today);
        if (year == null || year == current) return current;
        LocalDate nextFrom = LeaveYear.nextYearViewableFrom(current);
        if (year == current + 1) {
            if (today.isBefore(nextFrom)) {
                throw new IllegalArgumentException("Leave balances for " + LeaveBalanceService.yearLabel(year) + " can be viewed from "
                        + nextFrom.format(DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.ENGLISH)) + ".");
            }
            return year;
        }
        throw new IllegalArgumentException(today.isBefore(nextFrom)
                ? "Leave balances can be viewed for " + LeaveBalanceService.yearLabel(current) + " only."
                : "Leave balances can be viewed for " + LeaveBalanceService.yearLabel(current) + " or "
                        + LeaveBalanceService.yearLabel(current + 1) + " only.");
    }

    /**
     * Current-year leave balances for the caller's current direct reports — backs My Team's
     * per-report "Leave balance" column. Existing regular paid balance rows only, each tagged by
     * employeeUserId so the frontend can group them per report.
     */
    @Transactional(readOnly = true)
    public List<LeaveBalanceResponse> listTeamBalances(String actorEmail) {
        return listTeamBalances(actorEmail, null);
    }

    /** {@link #listTeamBalances(String)} for the current or next leave year (YE-04); the next year is the expected view. */
    @Transactional(readOnly = true)
    public List<LeaveBalanceResponse> listTeamBalances(String actorEmail, Integer year) {
        User actor = requireActor(actorEmail);
        LocalDate today = leaveBalanceService.today();
        int current = LeaveBalanceService.leaveYearOf(today);
        int y = requireViewableYear(year, today);
        List<UUID> reportIds = historyRepository.findCurrentDirectReportIds(actor.getId());
        if (reportIds.isEmpty()) {
            return List.of();
        }
        if (y == current) {
            return leaveBalanceService.existingBalances(reportIds, y);
        }
        List<LeaveBalanceResponse> out = new ArrayList<>();
        for (UUID reportId : reportIds) {
            for (LeaveBalanceResponse r : leaveBalanceService.expectedBalancesFor(reportId, y)) {
                if (!LeaveType.BASIS_ANNUAL.equals(r.getEntitlementBasis())) continue; // same rows as the current-year view
                r.setEmployeeUserId(reportId);
                out.add(r);
            }
        }
        return out;
    }

    /**
     * Opening balances for the current leave year — one per active regular paid leave type, with
     * the entitlement from that type's policy (never a hardcoded figure). Idempotent. Called on
     * employee creation (see UserManagementService and EmployeeService); anything missed later is
     * created on demand by {@link LeaveBalanceService#ensureBalance}.
     */
    @Transactional
    public void initializeDefaultBalances(UUID employeeUserId) {
        leaveBalanceService.ensureBalances(employeeUserId, LeaveBalanceService.leaveYearOf(leaveBalanceService.today()));
    }

    @Transactional
    public LeaveRequestResponse submitRequest(CreateLeaveRequestRequest req, String actorEmail) {
        return submitRequest(req, null, actorEmail);
    }

    /** Submit with an optional attachment (LV-02: some types need one over a number of days). */
    @Transactional
    public LeaveRequestResponse submitRequest(CreateLeaveRequestRequest req, MultipartFile attachment, String actorEmail) {
        return submitOne(req, attachment, requireActor(actorEmail), null);
    }

    /**
     * One new request. {@code splitFrom}: this is the second of two requests raised because {@code splitFrom}'s balance
     * ran short ({@link #submitSplit}); the "use paid leave first" rule then leaves that type out, since the first
     * request already took what it can cover.
     */
    private LeaveRequestResponse submitOne(CreateLeaveRequestRequest req, MultipartFile attachment, User actor, LeaveType splitFrom) {
        LeaveType type = leaveTypeRepository.findByCode(req.getLeaveTypeCode())
                .orElseThrow(() -> new IllegalArgumentException("Unknown leave type: " + req.getLeaveTypeCode()));
        if (!type.isActive()) {
            throw new IllegalArgumentException(type.getName() + " is no longer available for new requests.");
        }
        // LV-14: an optional holiday is checked against the employee's location below, not a leave plan.
        if (!type.isOptionalHoliday()) requireAvailable(actor.getId(), type, req.getStartDate(), true);

        if (req.getEndDate().isBefore(req.getStartDate())) {
            throw new IllegalArgumentException("End date cannot be before start date");
        }
        if (req.isHalfDay() && !req.getEndDate().isEqual(req.getStartDate())) {
            throw new IllegalArgumentException("A half-day request must use the same start and end date");
        }
        if (req.isHalfDay() && !(LeaveHalfDaySession.FIRST_HALF.equals(req.getHalfDaySession())
                || LeaveHalfDaySession.SECOND_HALF.equals(req.getHalfDaySession()))) {
            throw new IllegalArgumentException("A half-day request must specify First Half or Second Half");
        }
        requireValidHours(req, actor.getId());
        requireWithinEmployment(actor.getId(), req.getEndDate());
        LeaveDayCalculator.Edges edges = edgesOf(req);
        if (type.isOptionalHoliday()) requireWholeSingleDay(req);

        // "Today" is resolved in the business timezone (same convention as AttendanceProperties'
        // other consumers), not the JVM default, so a server running in UTC doesn't roll the day
        // over hours early/late relative to the employee's actual calendar day.
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        requireWithinBackdateWindow(actor.getId(), type, req.getStartDate(), today);
        // LV-07: the range may cross weekly offs and holidays; only working days count unless the sandwich
        // rule counts the ones in between. A range with no working day is refused. Maternity: calendar days.
        LeaveDayCalculator.Result count = dayCalculator.calculate(actor.getId(), type, req.getStartDate(), req.getEndDate(),
                fractionOf(req, actor.getId()), edges, null, null);
        // Any existing PENDING/APPROVED request whose date range overlaps this new one blocks the
        // submission, regardless of whether the new request starts today, in the future, or spans
        // multiple days; REJECTED never blocks — unless the two only take opposite halves of their shared date.
        if (overlapsExisting(actor.getId(), req, null)) {
            throw new IllegalArgumentException("You already have a pending or approved leave request that overlaps these dates.");
        }

        BigDecimal totalDays = count.total();
        boolean hasFile = attachment != null && !attachment.isEmpty();
        if (hasFile) checkAttachment(actor.getId(), type, req.getStartDate(), attachment);
        ruleValidator.validate(new LeaveRuleValidator.Candidate(actor.getId(), type, req.getStartDate(), req.getEndDate(),
                totalDays, req.isHalfDay() || edges.any(), partialHours(req, actor.getId()), hasFile, null), today, false);

        validateEntitlement(actor.getId(), type, req.getStartDate(), req.getEndDate(), totalDays, null, count.counts(), splitFrom);
        BigDecimal advanceDays = leaveBalanceService.advanceDays(actor.getId(), type, req.getStartDate(), req.getEndDate(),
                totalDays, null, count.counts());
        // LV-14: which optional holiday this is, and whether the location lets it through without approval.
        UUID holidayId = type.isOptionalHoliday()
                ? optionalHolidays.requireTakeable(actor.getId(), req.getStartDate(), null, null).getId() : null;
        boolean approvedOnSubmit = type.isOptionalHoliday() && !optionalHolidays.needsApproval(actor.getId());

        LeaveRequest request = LeaveRequest.builder()
                .employeeUserId(actor.getId())
                .leaveType(type)
                .startDate(req.getStartDate())
                .endDate(req.getEndDate())
                .halfDay(req.isHalfDay())
                .halfDaySession(req.isHalfDay() ? req.getHalfDaySession() : null)
                .startSession(edges.startHalf() ? LeaveHalfDaySession.SECOND_HALF : null)
                .endSession(edges.endHalf() ? LeaveHalfDaySession.FIRST_HALF : null)
                .totalDays(totalDays)
                .advanceDays(advanceDays)
                .status("PENDING")
                .employeeReason(req.getReason().trim())
                // is_half_day stays authoritative for half days; HOURLY (LV-02) keeps its hours in leave_hours.
                .durationType(durationTypeOf(req))
                .leaveHours(partialHours(req, actor.getId()))
                .dayCounts(count.counts().toJson())
                .holidayId(holidayId)
                .build();
        // A Super Admin's own leave must never be self-approvable: fail the submission up front
        // (rather than leave a request nobody may decide) when neither an eligible manager nor
        // another active Super Admin exists to route it to.
        Optional<SuperAdminRouting> routing = superAdminRouting(actor.getId());
        if (!approvedOnSubmit && routing.isPresent() && routing.get().approverId() == null && otherActiveSuperAdminIds(actor.getId()).isEmpty()) {
            throw new IllegalArgumentException(
                    "No eligible approver is available for your leave request. Contact your administrator.");
        }
        request = leaveRequestRepository.save(request);
        if (hasFile) storeAttachment(request.getId(), attachment, actor.getId());

        auditService.log(actor.getId(), "LEAVE_REQUEST_SUBMITTED", request.getId());
        if (approvedOnSubmit) return toRequestResponse(approveOptionalHolidayOnSubmit(request, actor));
        // LV-12: a matching Workflow Studio LEAVE rule routes the request through its levels (and notifies level 1);
        // otherwise — and always for a Super Admin's own leave — the single-level routing below.
        boolean chained = routing.isEmpty() && approvalChain.route(request, actor, false);
        if (!chained) notifySubmission(request, type, actor);
        return toRequestResponse(request);
    }

    /**
     * Edit a still-pending leave request. Only the submitting employee may edit, and only while
     * status is PENDING — approved/rejected requests are immutable history (mirrors
     * RegularizationService#update's precedent). Re-runs every validation {@link #submitRequest}
     * enforces (working days, overlap, balance, unpaid-vs-paid rule), excluding this request's own
     * reservation from each check — see {@link LeaveBalanceService#requireAvailable} — so editing
     * a request never counts its own pre-edit reservation against itself. The approver is told once when
     * something actually changed: by the approval chain when the request has levels, else here.
     */
    @Transactional
    public LeaveRequestResponse update(UUID requestId, CreateLeaveRequestRequest req, String actorEmail) {
        return update(requestId, req, null, actorEmail);
    }

    /** {@link #update(UUID, CreateLeaveRequestRequest, String)} that may also replace the attachment (LV-02). */
    @Transactional
    public LeaveRequestResponse update(UUID requestId, CreateLeaveRequestRequest req, MultipartFile attachment, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeaveRequest existing = leaveRequestRepository.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Leave request not found"));
        if (!existing.getEmployeeUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You can only edit your own requests");
        }
        if (!"PENDING".equals(existing.getStatus())) {
            throw new IllegalStateException("Only pending requests can be edited");
        }
        // Captured once, before `existing` is reassigned by save() below — reassignment means
        // existing.getId() itself isn't effectively final and can't be referenced from the lambda
        // further down (the balance-sum stream).
        final UUID existingId = existing.getId();

        LeaveType type = leaveTypeRepository.findByCode(req.getLeaveTypeCode())
                .orElseThrow(() -> new IllegalArgumentException("Unknown leave type: " + req.getLeaveTypeCode()));
        // LV-14: an optional holiday request is for one holiday; choosing another is a new request.
        if (existing.getLeaveType().isOptionalHoliday() || type.isOptionalHoliday()) {
            throw new IllegalArgumentException("An optional holiday request can't be edited. Withdraw it and choose the holiday again.");
        }
        // A request already on a since-deactivated type may still be edited; switching TO one may not.
        boolean typeChanged = !type.getId().equals(existing.getLeaveType().getId());
        if (!type.isActive() && typeChanged) {
            throw new IllegalArgumentException(type.getName() + " is no longer available for new requests.");
        }
        // A request already on a type the employee is no longer covered by may still be edited; switching to one
        // may not. Tenure / probation (LV-06) are checked on the (new) start date either way.
        requireAvailable(actor.getId(), type, req.getStartDate(), typeChanged);

        if (req.getEndDate().isBefore(req.getStartDate())) {
            throw new IllegalArgumentException("End date cannot be before start date");
        }
        if (req.isHalfDay() && !req.getEndDate().isEqual(req.getStartDate())) {
            throw new IllegalArgumentException("A half-day request must use the same start and end date");
        }
        if (req.isHalfDay() && !(LeaveHalfDaySession.FIRST_HALF.equals(req.getHalfDaySession())
                || LeaveHalfDaySession.SECOND_HALF.equals(req.getHalfDaySession()))) {
            throw new IllegalArgumentException("A half-day request must specify First Half or Second Half");
        }
        requireValidHours(req, actor.getId());
        requireWithinEmployment(actor.getId(), req.getEndDate());
        LeaveDayCalculator.Edges edges = edgesOf(req);

        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        // LV-09: a back-dated request keeps the window it was made in (counted from the day it was first applied for).
        LocalDate appliedOn = existing.getCreatedAt() == null ? today : existing.getCreatedAt().toLocalDate();
        requireWithinBackdateWindow(actor.getId(), type, req.getStartDate(), appliedOn.isBefore(today) ? appliedOn : today);
        LeaveDayCalculator.Result count = dayCalculator.calculate(actor.getId(), type, req.getStartDate(), req.getEndDate(),
                fractionOf(req, actor.getId()), edges, existingId, existing.getCreatedAt());

        if (overlapsExisting(actor.getId(), req, existingId)) {
            throw new IllegalArgumentException("You already have a pending or approved leave request that overlaps these dates.");
        }

        BigDecimal totalDays = count.total();
        boolean newFile = attachment != null && !attachment.isEmpty();
        if (newFile) checkAttachment(actor.getId(), type, req.getStartDate(), attachment);
        boolean hasFile = newFile || attachmentRepository.existsByLeaveRequestId(existingId);
        ruleValidator.validate(new LeaveRuleValidator.Candidate(actor.getId(), type, req.getStartDate(), req.getEndDate(),
                totalDays, req.isHalfDay() || edges.any(), partialHours(req, actor.getId()), hasFile, existingId), today, false);

        validateEntitlement(actor.getId(), type, req.getStartDate(), req.getEndDate(), totalDays, existingId, count.counts());
        BigDecimal advanceDays = leaveBalanceService.advanceDays(actor.getId(), type, req.getStartDate(), req.getEndDate(),
                totalDays, existingId, count.counts());

        String before = auditSnapshot.toJson(Map.of(
                "leaveTypeCode", existing.getLeaveType().getCode(),
                "startDate", existing.getStartDate().toString(),
                "endDate", existing.getEndDate().toString(),
                "halfDay", existing.isHalfDay(),
                "halfDayEdges", edgesLabel(existing),
                "totalDays", existing.getTotalDays(),
                "reason", existing.getEmployeeReason()));

        // Saving without changing anything isn't an edit: the lists keep showing the date it was submitted.
        boolean edited = newFile || typeChanged
                || !req.getStartDate().equals(existing.getStartDate()) || !req.getEndDate().equals(existing.getEndDate())
                || req.isHalfDay() != existing.isHalfDay()
                || !Objects.equals(req.isHalfDay() ? req.getHalfDaySession() : null, existing.getHalfDaySession())
                || !Objects.equals(edges.startHalf() ? LeaveHalfDaySession.SECOND_HALF : null, existing.getStartSession())
                || !Objects.equals(edges.endHalf() ? LeaveHalfDaySession.FIRST_HALF : null, existing.getEndSession())
                || !Objects.equals(durationTypeOf(req), existing.getDurationType())
                || !sameAmount(partialHours(req, actor.getId()), existing.getLeaveHours())
                || !req.getReason().trim().equals(existing.getEmployeeReason());

        if (typeChanged) {
            existing.setOriginalLeaveTypeName(null); // the pre-merge label no longer describes this request
        }
        existing.setLeaveType(type);
        existing.setStartDate(req.getStartDate());
        existing.setEndDate(req.getEndDate());
        existing.setHalfDay(req.isHalfDay());
        existing.setHalfDaySession(req.isHalfDay() ? req.getHalfDaySession() : null);
        existing.setStartSession(edges.startHalf() ? LeaveHalfDaySession.SECOND_HALF : null);
        existing.setEndSession(edges.endHalf() ? LeaveHalfDaySession.FIRST_HALF : null);
        existing.setTotalDays(totalDays);
        existing.setAdvanceDays(advanceDays);
        existing.setEmployeeReason(req.getReason().trim());
        existing.setDurationType(durationTypeOf(req));
        existing.setLeaveHours(partialHours(req, actor.getId()));
        existing.setDayCounts(count.counts().toJson());
        String after = auditSnapshot.toJson(Map.of(
                "leaveTypeCode", existing.getLeaveType().getCode(),
                "startDate", existing.getStartDate().toString(),
                "endDate", existing.getEndDate().toString(),
                "halfDay", existing.isHalfDay(),
                "halfDayEdges", edgesLabel(existing),
                "totalDays", existing.getTotalDays(),
                "reason", existing.getEmployeeReason()));
        if (edited) existing.setEditedAt(LocalDateTime.now());
        existing = leaveRequestRepository.save(existing);
        if (newFile) storeAttachment(existing.getId(), attachment, actor.getId());
        auditService.log(actor.getId(), "LEAVE_REQUEST_UPDATED", existing.getId(), before, after);
        // LV-12: the changed request is routed again from level 1 (the levels' approvals were for the old details).
        boolean chained = superAdminRouting(actor.getId()).isEmpty() && approvalChain.route(existing, actor, true);
        if (edited && !chained) {
            String message = employeeName(actor.getId()) + " has updated their " + describe(existing) + " request. Please review the new details.";
            for (UUID recipient : approverRecipients(actor.getId())) {
                notificationService.send(recipient, "LEAVE_REQUEST_UPDATED", "Leave Request Updated", message, APPROVALS_LINK);
            }
        }
        return toRequestResponse(existing);
    }

    private static boolean sameAmount(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    /**
     * LV-06: refuses leave starting on {@code start} when the type is held back by tenure or probation, with the
     * date it becomes available; with {@code requireForEmployee} also when the type isn't for the employee at all.
     */
    private void requireAvailable(UUID employeeUserId, LeaveType type, LocalDate start, boolean requireForEmployee) {
        LeaveEligibilityService.Availability a = leaveEligibilityService.availability(employeeUserId, type, start);
        if (a.available() || (!a.forEmployee() && !requireForEmployee)) return;
        throw new IllegalArgumentException(a.reason());
    }

    /** No leave after the last working day: the employee will no longer be with the company. */
    private void requireWithinEmployment(UUID employeeUserId, LocalDate end) {
        LocalDate lastDay = employeeRepository.findById(employeeUserId).map(Employee::getLastWorkingDay).orElse(null);
        if (lastDay != null && end.isAfter(lastDay)) {
            throw new IllegalArgumentException("Your last working day is "
                    + lastDay.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))
                    + ", so you can't apply for leave after it.");
        }
    }

    /** LV-14: an optional holiday is taken as one whole day. */
    private static void requireWholeSingleDay(CreateLeaveRequestRequest req) {
        if (req.isHalfDay() || req.isQuarterDay() || req.getHours() != null || !req.getEndDate().isEqual(req.getStartDate())) {
            throw new IllegalArgumentException("An optional holiday is taken as one whole day, on the holiday's date.");
        }
    }

    /**
     * LV-14: the employee's location lets optional holidays through without approval, so the request is approved as it
     * is submitted (no balance to deduct; the day is approved leave from now on). The manager is told.
     */
    private LeaveRequest approveOptionalHolidayOnSubmit(LeaveRequest request, User actor) {
        request.setStatus("APPROVED");
        request.setDecidedAt(LocalDateTime.now(ZoneId.of(attendanceProperties.getZone())));
        request = leaveRequestRepository.save(request);
        auditService.log(null, "LEAVE_REQUEST_APPROVED", request.getId(), auditSnapshot.toJson(Map.of("status", "PENDING")),
                auditSnapshot.toJson(Map.of("status", "APPROVED", "automatic", true,
                        "reason", "Optional holidays at this location don't need approval")));
        String holiday = optionalHolidays.names(List.of(request.getHolidayId())).getOrDefault(request.getHolidayId(), "an optional holiday");
        String message = employeeName(actor.getId()) + " is taking " + holiday + " (optional holiday) on "
                + request.getStartDate().format(NOTIFICATION_DATE_FMT) + ".";
        for (UUID recipient : approverRecipients(actor.getId())) {
            notificationService.send(recipient, "LEAVE_OPTIONAL_HOLIDAY_TAKEN", "Optional Holiday Taken", message, TEAM_LEAVE_LINK);
        }
        return request;
    }

    /**
     * LV-09: leave may start before {@code appliedOn} only within the type's back-dated window in the employee's plan
     * (e.g. Sick 7 days); with no window, not before today at all (the behaviour before LV-09).
     */
    private void requireWithinBackdateWindow(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate appliedOn) {
        // Whatever the window, there is no leave before the employee joined (also for a future joining date).
        LocalDate joining = joiningDateOf(employeeUserId);
        if (joining != null && start.isBefore(joining)) {
            throw new IllegalArgumentException("Leave can't start before your joining date, " + joining.format(NOTIFICATION_DATE_FMT) + ".");
        }
        if (!start.isBefore(appliedOn)) return;
        // How far back is a rule about applying, so the plan in force on the day the request is made decides it, not
        // the (older) version covering the leave date: raising the window then reaches back straight away. Only when
        // the type isn't in that day's plan does the leave date's rule answer.
        int window = planRuleService.ruleFor(employeeUserId, type.getId(), appliedOn)
                .or(() -> planRuleService.ruleFor(employeeUserId, type.getId(), start))
                .map(r -> r.limits().backdateDays()).orElse(0);
        if (window <= 0) {
            throw new IllegalArgumentException("Leave cannot be requested for a date before today");
        }
        LocalDate earliest = appliedOn.minusDays(window);
        if (start.isBefore(earliest)) {
            throw new IllegalArgumentException(type.getName() + " can be applied for up to " + window + " day"
                    + (window == 1 ? "" : "s") + " back: the earliest start is " + earliest.format(NOTIFICATION_DATE_FMT) + ".");
        }
    }

    /** The employee's joining date (null when unknown: no employee record or no date on file). */
    private LocalDate joiningDateOf(UUID employeeUserId) {
        return employeeRepository.findById(employeeUserId).map(Employee::getJoiningDate).orElse(null);
    }

    /** LV-09: the request was made after it started (back-dated). */
    static boolean isBackdated(LeaveRequest r) {
        return r.getCreatedAt() != null && r.getStartDate() != null && r.getStartDate().isBefore(r.getCreatedAt().toLocalDate());
    }

    /** LV-09: locked payroll cycles a still-pending request falls in (approving it then needs HR); empty otherwise. */
    private List<String> lockedCyclesOf(LeaveRequest r) {
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        if (!"PENDING".equals(r.getStatus()) || r.getStartDate() == null || !r.getStartDate().isBefore(today)) return List.of();
        return payrollLocks.lockedCycles(r.getEmployeeUserId(), r.getStartDate(), r.getEndDate());
    }

    /**
     * LV-02 / LV-13: hourly leave and a quarter day are one date and exclude each other and a half day; hours are
     * more than 0 and less than the employee's shift length that day (their day of leave).
     */
    private void requireValidHours(CreateLeaveRequestRequest req, UUID employeeUserId) {
        if (req.getHours() == null && !req.isQuarterDay()) return;
        if (req.getHours() != null && req.isQuarterDay()) {
            throw new IllegalArgumentException("A request is either a quarter day or by the hour, not both.");
        }
        if (req.isHalfDay()) {
            throw new IllegalArgumentException("A request is either a half day or " + (req.isQuarterDay() ? "a quarter day" : "by the hour")
                    + ", not both.");
        }
        if (!req.getEndDate().isEqual(req.getStartDate())) {
            throw new IllegalArgumentException((req.isQuarterDay() ? "A quarter day" : "Leave by the hour")
                    + " must use the same start and end date");
        }
        if (req.getHours() == null) return;
        // A quarter day is a quarter of the shift (e.g. 2.25 h); hours asked for directly go in 0.5-hour steps.
        if (req.getHours().signum() > 0 && !LeavePlanService.isHalfHourStep(req.getHours())) {
            throw new IllegalArgumentException("Leave by the hour is in steps of 0.5 hour (e.g. 1, 1.5, 2).");
        }
        BigDecimal day = shiftHours.hoursPerDay(employeeUserId, req.getStartDate());
        if (req.getHours().signum() <= 0 || req.getHours().compareTo(day) >= 0) {
            throw new IllegalArgumentException("Leave by the hour must be more than 0 and less than "
                    + formatDays(day) + " hours (your shift that day); take a full day instead.");
        }
    }

    /**
     * A multi-day request's half-day first / last date: the start date's session SECOND_HALF (leave from the
     * afternoon) and the end date's session FIRST_HALF (back after the morning) each make that date half a day;
     * FIRST_HALF / SECOND_HALF the other way round, or none, is a full day. Not combined with a single-date half
     * day, quarter day or hours, and only for a range of more than one date.
     */
    static LeaveDayCalculator.Edges edgesOf(CreateLeaveRequestRequest req) {
        String start = blankToNull(req.getStartSession());
        String end = blankToNull(req.getEndSession());
        for (String s : new String[] {start, end}) {
            if (s != null && !LeaveHalfDaySession.FIRST_HALF.equals(s) && !LeaveHalfDaySession.SECOND_HALF.equals(s)) {
                throw new IllegalArgumentException("A start or end session must be First Half or Second Half.");
            }
        }
        LeaveDayCalculator.Edges edges = new LeaveDayCalculator.Edges(
                LeaveHalfDaySession.SECOND_HALF.equals(start), LeaveHalfDaySession.FIRST_HALF.equals(end));
        if (!edges.any()) return edges;
        if (req.isHalfDay() || req.isQuarterDay() || req.getHours() != null) {
            throw new IllegalArgumentException("Choose either a half day, quarter day or hours on one date, "
                    + "or a range that starts or ends with a half day, not both.");
        }
        if (req.getEndDate() == null || req.getStartDate() == null || !req.getEndDate().isAfter(req.getStartDate())) {
            throw new IllegalArgumentException("Starting or ending with a half day needs a request of more than one date. "
                    + "For one date, choose Half day.");
        }
        return edges;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** "starts second half, ends first half", or "" (for the audit trail). */
    static String edgesLabel(LeaveRequest r) {
        List<String> parts = new ArrayList<>();
        if (LeaveHalfDaySession.SECOND_HALF.equals(r.getStartSession())) parts.add("starts second half");
        if (LeaveHalfDaySession.FIRST_HALF.equals(r.getEndSession())) parts.add("ends first half");
        return String.join(", ", parts);
    }

    /**
     * The days of a single-date request: 0.5 for a half day, 0.25 for a quarter day, hours / the employee's shift
     * length that day for hourly leave; null = full days.
     */
    private BigDecimal fractionOf(CreateLeaveRequestRequest req, UUID employeeUserId) {
        if (req.getHours() != null) {
            return LeaveShiftHours.toDays(req.getHours(), shiftHours.hoursPerDay(employeeUserId, req.getStartDate()));
        }
        if (req.isQuarterDay()) return new BigDecimal("0.25");
        return req.isHalfDay() ? new BigDecimal("0.5") : null;
    }

    /** LV-13: the hours a partial-day request takes — the hours asked for, or a quarter of the shift; null otherwise. */
    private BigDecimal partialHours(CreateLeaveRequestRequest req, UUID employeeUserId) {
        if (req.getHours() != null) return req.getHours();
        if (req.isQuarterDay()) return LeaveShiftHours.quarterHours(shiftHours.hoursPerDay(employeeUserId, req.getStartDate()));
        return null;
    }

    /** HOURLY and QUARTER_DAY requests: their hours (in leave_hours), else null. */
    static BigDecimal hoursOf(LeaveRequest r) {
        return LeaveDurationType.HOURLY.equals(r.getDurationType()) || LeaveDurationType.QUARTER_DAY.equals(r.getDurationType())
                ? r.getLeaveHours() : null;
    }

    /**
     * LV-07: what the request would take and the first reason it would be refused, without saving anything —
     * the apply form's day count ("4 days: 2 working + 2 sandwiched"). {@code editingRequestId}: the caller's own
     * pending request being edited, left out of the overlap/balance checks. The attachment rule is left to the
     * form (no file is sent here). Deliberately not transactional: each check runs (and may fail) on its own.
     */
    public LeavePreviewResponse preview(CreateLeaveRequestRequest req, UUID editingRequestId, String actorEmail) {
        User actor = requireActor(actorEmail);
        if (req.getLeaveTypeCode() == null || req.getStartDate() == null || req.getEndDate() == null) {
            return LeavePreviewResponse.refused("Choose a leave type and the dates.");
        }
        LeaveRequest editing = editingRequestId == null ? null : leaveRequestRepository.findById(editingRequestId)
                .filter(r -> r.getEmployeeUserId().equals(actor.getId()))
                .orElseThrow(() -> new IllegalArgumentException("Leave request not found"));
        LeaveType type = leaveTypeRepository.findByCode(req.getLeaveTypeCode())
                .orElseThrow(() -> new IllegalArgumentException("Unknown leave type: " + req.getLeaveTypeCode()));
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        UUID excludeId = editing == null ? null : editing.getId();
        LeaveDayCalculator.Result count;
        LeaveDayCalculator.Edges edges;
        try {
            if (req.getEndDate().isBefore(req.getStartDate())) throw new IllegalArgumentException("End date cannot be before start date");
            if ((req.isHalfDay() || req.getHours() != null || req.isQuarterDay()) && !req.getEndDate().isEqual(req.getStartDate())) {
                throw new IllegalArgumentException("A half-day, quarter-day or hourly request must use the same start and end date");
            }
            requireValidHours(req, actor.getId());
            edges = edgesOf(req);
            count = dayCalculator.calculate(actor.getId(), type, req.getStartDate(), req.getEndDate(), fractionOf(req, actor.getId()),
                    edges, excludeId, editing == null ? null : editing.getCreatedAt());
        } catch (IllegalArgumentException e) {
            return LeavePreviewResponse.refused(e.getMessage());
        }
        String problem = null;
        boolean shortBalance = false;
        try {
            requireWithinEmployment(actor.getId(), req.getEndDate());
            LocalDate appliedOn = editing == null || editing.getCreatedAt() == null ? today : editing.getCreatedAt().toLocalDate();
            requireWithinBackdateWindow(actor.getId(), type, req.getStartDate(), appliedOn.isBefore(today) ? appliedOn : today);
            if (type.isOptionalHoliday()) {
                requireWholeSingleDay(req);
            } else {
                requireAvailable(actor.getId(), type, req.getStartDate(), editing == null || !editing.getLeaveType().getId().equals(type.getId()));
            }
            if (overlapsExisting(actor.getId(), req, excludeId)) {
                throw new IllegalArgumentException("You already have a pending or approved leave request that overlaps these dates.");
            }
            ruleValidator.validate(new LeaveRuleValidator.Candidate(actor.getId(), type, req.getStartDate(), req.getEndDate(),
                    count.total(), req.isHalfDay() || edges.any(), partialHours(req, actor.getId()), true, excludeId), today, false);
            // Every other check passed: only the balance is left. A new request it can't cover may be raised as two.
            shortBalance = editing == null && splittable(type, req);
            validateEntitlement(actor.getId(), type, req.getStartDate(), req.getEndDate(), count.total(), excludeId, count.counts());
            shortBalance = false;
        } catch (IllegalArgumentException | IllegalStateException e) {
            problem = e.getMessage();
        }
        LeavePreviewResponse.Split split = shortBalance
                ? planSplit(actor.getId(), type, req, count).map(p -> splitView(actor, type, p, today)).orElse(null)
                : null;
        return new LeavePreviewResponse(count.total(), count.workingDays(), count.sandwichedDays(), count.summary(),
                count.counts().byYear(),
                count.days().stream().map(d -> new LeavePreviewResponse.Day(d.date(), d.kind(), d.days(), d.note())).toList(),
                problem, split);
    }

    private static String durationTypeOf(CreateLeaveRequestRequest req) {
        if (req.getHours() != null) return LeaveDurationType.HOURLY;
        if (req.isQuarterDay()) return LeaveDurationType.QUARTER_DAY;
        return req.isHalfDay() ? LeaveDurationType.HALF_DAY : LeaveDurationType.FULL_DAY;
    }

    /** LV-02: the file must match the type's allowed extensions and size limit (10 MB when the plan sets none). */
    private void checkAttachment(UUID employeeUserId, LeaveType type, LocalDate start, MultipartFile file) {
        LeavePlanCatalog.Limits limits = planRuleService.ruleFor(employeeUserId, type.getId(), start)
                .map(LeavePlanCatalog.TypeRule::limits).orElse(LeavePlanCatalog.Limits.NONE);
        String problem = LeaveRuleValidator.checkFile(limits, type.getName(), file.getOriginalFilename(), file.getSize());
        if (problem != null) throw new IllegalArgumentException(problem);
    }

    /** One attachment per request; a new upload replaces the old one. */
    private void storeAttachment(UUID requestId, MultipartFile file, UUID actorId) {
        LeaveRequestAttachment a = attachmentRepository.findByLeaveRequestId(requestId)
                .orElseGet(() -> LeaveRequestAttachment.builder().leaveRequestId(requestId).build());
        String name = file.getOriginalFilename() == null || file.getOriginalFilename().isBlank()
                ? "attachment" : file.getOriginalFilename();
        a.setFileName(name.length() > 255 ? name.substring(name.length() - 255) : name);
        a.setContentType(file.getContentType() == null || file.getContentType().isBlank()
                ? "application/octet-stream" : file.getContentType());
        a.setSizeBytes(file.getSize());
        try {
            a.setData(file.getBytes());
        } catch (IOException e) {
            throw new IllegalArgumentException("The attachment could not be read. Please try again.");
        }
        a.setUploadedBy(actorId);
        attachmentRepository.save(a);
    }

    /** LV-02: a request's attachment — for the employee who made the request, or whoever may decide it. */
    @Transactional(readOnly = true)
    public LeaveRequestAttachment getAttachment(UUID requestId, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeaveRequest request = leaveRequestRepository.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Leave request not found"));
        if (!request.getEmployeeUserId().equals(actor.getId())) {
            // LV-12: on a multi-level request, anyone at one of its levels (or approving for the current one) too.
            try {
                requireAuthorizedApprover(actor, request.getEmployeeUserId());
            } catch (AccessDeniedException e) {
                if (!approvalChain.isParticipant(request.getId(), actor.getId())) throw e;
            }
        }
        return attachmentRepository.findByLeaveRequestId(requestId)
                .orElseThrow(() -> new IllegalArgumentException("This leave request has no attachment"));
    }

    /** Fills {@code attachmentName} on list rows with one query. */
    private List<LeaveRequestResponse> withAttachmentNames(List<LeaveRequestResponse> rows) {
        if (rows.isEmpty()) return rows;
        Map<UUID, String> names = new HashMap<>();
        for (Object[] row : attachmentRepository.findNamesByRequestIds(rows.stream().map(LeaveRequestResponse::getId).toList())) {
            names.put((UUID) row[0], (String) row[1]);
        }
        rows.forEach(r -> r.setAttachmentName(names.get(r.getId())));
        return rows;
    }

    /**
     * LV-08: fills {@code cancellations} (oldest first) with one query, and shows a request whose cancellation is
     * waiting for the manager as CANCEL_REQUESTED. Synthesized rows (penalty deductions) get none.
     */
    List<LeaveRequestResponse> withCancellations(List<LeaveRequestResponse> rows) {
        if (rows.isEmpty()) return rows;
        // LV-09: a pending back-dated request in a locked payroll cycle needs HR to approve it.
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        for (LeaveRequestResponse r : rows) {
            if (!"PENDING".equals(r.getStatus()) || r.getStartDate() == null || !r.getStartDate().isBefore(today)) continue;
            List<String> locked = payrollLocks.lockedCycles(r.getEmployeeUserId(), r.getStartDate(), r.getEndDate());
            if (!locked.isEmpty()) r.setPayrollLockNote(LeavePayrollLocks.describe(locked) + ", so HR must approve this leave.");
        }
        Map<UUID, List<LeaveCancellation>> byRequest = new HashMap<>();
        for (LeaveCancellation c : cancellationRepository.findByLeaveRequestIdInOrderByRequestedAtAsc(
                rows.stream().map(LeaveRequestResponse::getId).toList())) {
            byRequest.computeIfAbsent(c.getLeaveRequestId(), k -> new ArrayList<>()).add(c);
        }
        Set<UUID> people = new HashSet<>();
        byRequest.values().forEach(list -> list.forEach(c -> {
            people.add(c.getRequestedBy());
            if (c.getDecidedBy() != null) people.add(c.getDecidedBy());
        }));
        Map<UUID, String> names = namesByUserIds(people);
        // LV-12: each multi-level request's levels.
        Map<UUID, List<com.nforce.onehr.dto.LeaveApprovalStepDto>> steps = approvalChain.stepsFor(
                rows.stream().map(LeaveRequestResponse::getId).toList());
        for (LeaveRequestResponse r : rows) {
            if (steps != null) r.setApprovalSteps(steps.getOrDefault(r.getId(), List.of()));
            List<LeaveCancellation> list = byRequest.getOrDefault(r.getId(), List.of());
            r.setCancellations(list.stream().map(c -> toCancellationDto(c, names)).toList());
            if (r.getDisplayStatus() == null) r.setDisplayStatus(r.getStatus());
            if (list.stream().anyMatch(c -> LeaveCancellation.PENDING.equals(c.getStatus()))) {
                r.setDisplayStatus(CANCEL_REQUESTED);
            }
        }
        return rows;
    }

    static LeaveCancellationDto toCancellationDto(LeaveCancellation c, Map<UUID, String> names) {
        return new LeaveCancellationDto(c.getId(), c.getLeaveRequestId(), c.getCancelFrom(), c.getCancelTo(), c.getDays(),
                c.getStatus(), c.isAutoApproved(), c.isByHr(), c.getReason(),
                names.getOrDefault(c.getRequestedBy(), "Unknown"), c.getRequestedAt(),
                c.getDecidedBy() == null ? null : names.getOrDefault(c.getDecidedBy(), "Unknown"), c.getDecidedAt(),
                c.getDecisionReason(), c.getPayrollFlag(), c.getPayrollNote());
    }

    /**
     * LV-08: one employee's requests that touch leave year {@code year} (null = current), newest first, with their
     * cancellations — HR's view (Leave configuration > Balances) for cancelling leave already started or past.
     */
    @Transactional(readOnly = true)
    public List<LeaveRequestResponse> listEmployeeRequests(UUID employeeUserId, Integer year) {
        int y = year == null ? LeaveBalanceService.leaveYearOf(leaveBalanceService.today()) : year;
        List<LeaveRequest> requests = leaveRequestRepository.findByEmployeeUserIdOrderByCreatedAtDesc(employeeUserId).stream()
                .filter(r -> !r.getStartDate().isAfter(LeaveBalanceService.yearEnd(y))
                        && !r.getEndDate().isBefore(LeaveBalanceService.yearStart(y)))
                .toList();
        Map<UUID, String> namesById = namesByUserIds(collectNameIds(requests));
        Map<UUID, String> codesById = codesByUserIds(Set.of(employeeUserId));
        return withCancellations(withAttachmentNames(requests.stream()
                .map(r -> toRequestResponse(r, namesById, codesById)).collect(Collectors.toList())));
    }

    /**
     * Entitlement check shared by {@link #submitRequest} and {@link #update}. Unpaid types are
     * unlimited and never touch a paid balance, but an employee with paid leave still available
     * (any regular paid type, current request's leave year) must use that first — a business rule,
     * applied to every Unpaid type. Paid types are checked against their OWN balance (or occurrence),
     * split across leave years — see {@link LeaveBalanceService#requireAvailable}.
     */
    private void validateEntitlement(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate end,
                                     BigDecimal totalDays, UUID excludeRequestId, LeaveDayCounts counts) {
        validateEntitlement(employeeUserId, type, start, end, totalDays, excludeRequestId, counts, null);
    }

    /**
     * {@code splitFrom}: the request is the second of two raised because {@code splitFrom}'s balance ran short; the
     * "use paid leave first" rule then counts only the other paid types (the first request took what
     * {@code splitFrom} can cover; a leftover such as a quarter day can't be booked for these dates).
     */
    private void validateEntitlement(UUID employeeUserId, LeaveType type, LocalDate start, LocalDate end,
                                     BigDecimal totalDays, UUID excludeRequestId, LeaveDayCounts counts, LeaveType splitFrom) {
        if (splitFrom != null && !type.isPaid() && !type.isOptionalHoliday() && !CompOffService.isCompOffType(type)) {
            String blocker = paidLeftFirst(employeeUserId, LeaveBalanceService.leaveYearOf(start), excludeRequestId, splitFrom);
            if (blocker != null) throw new IllegalArgumentException(blocker);
            return;
        }
        if (type.isOptionalHoliday()) {
            // LV-14: one of the location's optional holidays, within the year's allowance; no leave balance.
            optionalHolidays.requireTakeable(employeeUserId, start, null, excludeRequestId);
            return;
        }
        if (CompOffService.isCompOffType(type)) {
            // Comp-Off draws from earned credits in the comp-off ledger, not from a leave balance.
            boolean halfDay = totalDays.remainder(BigDecimal.ONE).signum() != 0;
            compOffService.validateLeaveRequest(employeeUserId, start, totalDays, halfDay, excludeRequestId);
            return;
        }
        if (!type.isPaid()) {
            List<String> left = paidLeft(employeeUserId, LeaveBalanceService.leaveYearOf(start), excludeRequestId, null);
            if (!left.isEmpty()) {
                throw new IllegalArgumentException(unpaidBlockedMessage(left));
            }
            return;
        }
        leaveBalanceService.requireAvailable(employeeUserId, type, start, end, totalDays, excludeRequestId, counts);
    }

    /**
     * "You cannot apply for unpaid leave because you still have paid leave available: 1.25 days of Casual Leave.
     * Use your paid leave first." Mirrored by the Request Leave form (frontend utils/leaveSplit#unpaidBlockedMessage).
     */
    static String unpaidBlockedMessage(List<String> left) {
        return "You cannot apply for unpaid leave because you still have paid leave available: "
                + String.join(", ", left) + ". Use your paid leave first.";
    }

    /** "Use your remaining paid leave first: 3 days of Study Leave." for the paid types other than {@code except}, or null. */
    private String paidLeftFirst(UUID employeeUserId, int year, UUID excludeRequestId, LeaveType except) {
        List<String> left = paidLeft(employeeUserId, year, excludeRequestId, except);
        return left.isEmpty() ? null : "Use your remaining paid leave first: " + String.join(", ", left) + ".";
    }

    /** "3 days of Study Leave" for each paid type with days left in {@code year}, other than {@code except} (null: none left out). */
    private List<String> paidLeft(UUID employeeUserId, int year, UUID excludeRequestId, LeaveType except) {
        List<String> left = new ArrayList<>();
        leaveBalanceService.availablePaidDaysByType(employeeUserId, year, excludeRequestId).forEach((t, days) -> {
            if ((except == null || !t.getId().equals(except.getId())) && days.signum() > 0) {
                left.add(formatDays(days) + (days.compareTo(BigDecimal.ONE) == 0 ? " day" : " days") + " of " + t.getName());
            }
        });
        return left;
    }

    /**
     * Whether the employee already has a PENDING/APPROVED request taking the same part of any of these dates. The
     * date-range query decides first; only when it finds something are those requests loaded, so that two requests
     * taking opposite halves of a shared date (e.g. the two raised when the balance runs short) don't clash.
     */
    private boolean overlapsExisting(UUID employeeUserId, CreateLeaveRequestRequest req, UUID excludeRequestId) {
        boolean any = excludeRequestId == null
                ? leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        employeeUserId, OVERLAP_BLOCKING_STATUSES, req.getEndDate(), req.getStartDate())
                : leaveRequestRepository.existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqualAndIdNot(
                        employeeUserId, OVERLAP_BLOCKING_STATUSES, req.getEndDate(), req.getStartDate(), excludeRequestId);
        if (!any) return false;
        List<LeaveRequest> found = leaveRequestRepository.findActiveInRange(employeeUserId, OVERLAP_BLOCKING_STATUSES,
                        req.getStartDate(), req.getEndDate()).stream()
                .filter(r -> !r.getId().equals(excludeRequestId)).toList();
        // Found by the check above but not loaded now (withdrawn in between): stay on the safe side.
        return found.isEmpty() || LeaveOverlap.conflictsWithAny(LeaveOverlap.Span.of(req), found);
    }

    // ── Not enough balance: two separate requests ───────────────────────────────────────────────

    /** Working dates a split scans at most (a request this long is far beyond any balance shortfall). */
    private static final int MAX_SPLIT_WORKING_DAYS = 62;

    /**
     * Whether a new request of {@code type} its balance can't cover may be raised as two requests instead: a regular
     * paid type with a yearly balance, taken in whole or half days over a range (not one half day, hours or a quarter day).
     */
    static boolean splittable(LeaveType type, CreateLeaveRequestRequest req) {
        return type.isPaid() && type.isAnnualBalance() && !type.isOptionalHoliday() && !type.isPerOccurrence()
                && !CompOffService.isCompOffType(type) && !req.isHalfDay() && !req.isQuarterDay() && req.getHours() == null;
    }

    /** The cut chosen for a split and its first request's count (the second's depends on the type picked for it). */
    private record SplitPlan(LeaveSplit.Cut cut, LeaveDayCalculator.Result firstCount) {}

    /**
     * The latest cut whose first request (of {@code type}) the balance still covers; empty when not even half a day is
     * covered. A first request's count only grows as it gets longer (sandwiched days, leave years filling in order),
     * so the scan stops at the first cut the balance can't cover. Never throws on a short balance (see
     * {@link LeaveBalanceService#shortfall}), so it is safe inside {@link #submitSplit}'s transaction.
     */
    private Optional<SplitPlan> planSplit(UUID employeeUserId, LeaveType type, CreateLeaveRequestRequest req,
                                          LeaveDayCalculator.Result whole) {
        if (!splittable(type, req)) return Optional.empty();
        List<LocalDate> working = whole.days().stream()
                .filter(d -> LeaveDayCalculator.WORKING.equals(d.kind()) && d.days().signum() > 0)
                .map(LeaveDayCalculator.Day::date).limit(MAX_SPLIT_WORKING_DAYS).toList();
        boolean halfDays = planRuleService.ruleFor(employeeUserId, type.getId(), req.getStartDate())
                .map(r -> r.limits().allowHalfDay()).orElse(true);
        SplitPlan best = null;
        for (LeaveSplit.Cut cut : LeaveSplit.cuts(req, working, halfDays)) {
            CreateLeaveRequestRequest first = cut.first();
            LeaveDayCalculator.Result c;
            try {
                c = dayCalculator.calculate(employeeUserId, type, first.getStartDate(), first.getEndDate(),
                        fractionOf(first, employeeUserId), edgesOf(first), null, null);
            } catch (IllegalArgumentException e) {
                continue;
            }
            if (leaveBalanceService.shortfall(employeeUserId, type, first.getStartDate(), first.getEndDate(), c.total(),
                    null, c.counts()).isPresent()) break;
            best = new SplitPlan(cut, c);
        }
        return Optional.ofNullable(best);
    }

    /**
     * Not enough balance of the type applied for: raise it as two separate, independent requests instead, chosen on
     * the apply form's confirmation screen. The first (of {@code req}'s type) takes the earliest days the balance
     * covers; the second ({@code req.splitLeaveTypeCode}, usually Unpaid Leave) the rest. The split is worked out here
     * again (never taken from the form). Each request goes through every check of {@link #submitRequest} and is
     * approved, withdrawn or cancelled on its own; if either is refused, neither is saved.
     */
    @Transactional
    public List<LeaveRequestResponse> submitSplit(CreateLeaveRequestRequest req, MultipartFile attachment, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeaveType type = leaveTypeRepository.findByCode(req.getLeaveTypeCode())
                .orElseThrow(() -> new IllegalArgumentException("Unknown leave type: " + req.getLeaveTypeCode()));
        if (req.getSplitLeaveTypeCode() == null || req.getSplitLeaveTypeCode().isBlank()) {
            throw new IllegalArgumentException("Choose the leave type for the remaining days.");
        }
        LeaveType secondType = leaveTypeRepository.findByCode(req.getSplitLeaveTypeCode())
                .orElseThrow(() -> new IllegalArgumentException("Unknown leave type: " + req.getSplitLeaveTypeCode()));
        if (secondType.getId().equals(type.getId())) {
            throw new IllegalArgumentException("Choose a leave type other than " + type.getName() + " for the remaining days.");
        }
        if (!splittable(type, req)) {
            throw new IllegalArgumentException(type.getName() + " requests of a half day, quarter day or hours can't be split.");
        }
        if (req.getEndDate().isBefore(req.getStartDate())) throw new IllegalArgumentException("End date cannot be before start date");
        LeaveDayCalculator.Result whole = dayCalculator.calculate(actor.getId(), type, req.getStartDate(), req.getEndDate(),
                null, edgesOf(req), null, null);
        if (leaveBalanceService.shortfall(actor.getId(), type, req.getStartDate(), req.getEndDate(), whole.total(), null,
                whole.counts()).isEmpty()) {
            throw new IllegalArgumentException("Your " + type.getName() + " balance covers this request: submit it as one request.");
        }
        SplitPlan plan = planSplit(actor.getId(), type, req, whole)
                .orElseThrow(() -> new IllegalArgumentException("Not even half a day of " + type.getName() + " is left for these dates."));
        LeaveRequestResponse first = submitOne(plan.cut().first(), attachment, actor, null);
        CreateLeaveRequestRequest rest = LeaveSplit.copy(plan.cut().second());
        rest.setLeaveTypeCode(secondType.getCode());
        LeaveRequestResponse second = submitOne(rest, attachment, actor, type);
        return List.of(first, second);
    }

    /** The preview's split: both requests' dates, the first's count, and each type the second can be (Unpaid first). */
    private LeavePreviewResponse.Split splitView(User actor, LeaveType type, SplitPlan plan, LocalDate today) {
        CreateLeaveRequestRequest first = plan.cut().first();
        CreateLeaveRequestRequest second = plan.cut().second();
        BigDecimal firstDays = plan.firstCount().total();
        String firstProblem = null;
        try {
            // The balance covers it; its own plan rules (minimum days, notice, ...) might not.
            ruleValidator.validate(new LeaveRuleValidator.Candidate(actor.getId(), type, first.getStartDate(), first.getEndDate(),
                    firstDays, first.isHalfDay() || edgesOf(first).any(), null, true, null), today, false);
        } catch (IllegalArgumentException | IllegalStateException e) {
            firstProblem = e.getMessage();
        }
        LeaveRequest firstUnsaved = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(actor.getId()).leaveType(type)
                .startDate(first.getStartDate()).endDate(first.getEndDate())
                .halfDay(first.isHalfDay()).halfDaySession(first.getHalfDaySession())
                .startSession(first.getStartSession()).endSession(first.getEndSession())
                .totalDays(firstDays).status("PENDING").durationType(durationTypeOf(first)).employeeReason("").build();
        List<LeavePreviewResponse.Option> options = secondTypes(actor.getId(), type).stream()
                .map(t -> secondOption(actor.getId(), type, t, second, firstUnsaved, today)).toList();
        return new LeavePreviewResponse.Split(type.getCode(), type.getName(), splitPart(first, firstDays, firstProblem),
                splitPart(second, null, null), options);
    }

    private static LeavePreviewResponse.Part splitPart(CreateLeaveRequestRequest p, BigDecimal days, String problem) {
        return new LeavePreviewResponse.Part(p.getStartDate(), p.getEndDate(), p.isHalfDay(), p.getHalfDaySession(),
                p.getStartSession(), p.getEndSession(), days, problem);
    }

    /** The types the employee may apply for that the second request can be: Unpaid Leave first, then the others by name. */
    private List<LeaveType> secondTypes(UUID employeeUserId, LeaveType original) {
        boolean compOffOn = compOffService.policyEnabled();
        return leaveEligibilityService.typesForEmployee(employeeUserId, leaveTypeRepository.findByActiveTrueOrderByNameAsc())
                .keySet().stream()
                .filter(t -> !t.getId().equals(original.getId()))
                .filter(t -> !t.isOptionalHoliday() && !t.isPerOccurrence())
                .filter(t -> compOffOn || !CompOffService.isCompOffType(t))
                .sorted(Comparator.comparing((LeaveType t) -> t.isPaid() ? 1 : 0)
                        .thenComparing(t -> LeaveType.SYSTEM_UNPAID.equals(t.getSystemKey()) ? 0 : 1)
                        .thenComparing(LeaveType::getName))
                .toList();
    }

    /**
     * Whether {@code t} can take the second request, as if the first were already requested: the same checks as a
     * submission (availability, back-dating, the day count, plan rules incl. clubbing next to the first request,
     * balance / the "use paid leave first" rule). Its day count, and the reason it can't, else null.
     */
    private LeavePreviewResponse.Option secondOption(UUID employeeUserId, LeaveType original, LeaveType t,
                                                     CreateLeaveRequestRequest second, LeaveRequest firstUnsaved, LocalDate today) {
        BigDecimal days = null;
        try {
            requireAvailable(employeeUserId, t, second.getStartDate(), true);
            requireWithinBackdateWindow(employeeUserId, t, second.getStartDate(), today);
            LeaveDayCalculator.Edges edges = edgesOf(second);
            LeaveDayCalculator.Result c = dayCalculator.calculate(employeeUserId, t, second.getStartDate(), second.getEndDate(),
                    fractionOf(second, employeeUserId), edges, null, null);
            days = c.total();
            ruleValidator.validate(new LeaveRuleValidator.Candidate(employeeUserId, t, second.getStartDate(), second.getEndDate(),
                    days, second.isHalfDay() || edges.any(), null, true, null), today, false, List.of(firstUnsaved));
            validateEntitlement(employeeUserId, t, second.getStartDate(), second.getEndDate(), days, null, c.counts(), original);
            return new LeavePreviewResponse.Option(t.getCode(), t.getName(), t.getClassification(), days, null);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return new LeavePreviewResponse.Option(t.getCode(), t.getName(), t.getClassification(), days, e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public List<LeaveRequestResponse> listMyRequests(String actorEmail) {
        User actor = requireActor(actorEmail);
        List<LeaveRequest> requests = leaveRequestRepository.findByEmployeeUserIdOrderByCreatedAtDesc(actor.getId());
        Map<UUID, String> namesById = namesByUserIds(collectNameIds(requests));
        Map<UUID, String> codesById = codesByUserIds(Set.of(actor.getId()));
        List<LeaveRequestResponse> rows = requests.stream()
                .map(r -> toRequestResponse(r, namesById, codesById))
                .collect(Collectors.toList());
        rows.addAll(penaltyDeductionRows(actor.getId(), employeeName(actor.getId()), codesById.get(actor.getId())));
        rows.sort(Comparator.comparing(LeaveRequestResponse::getCreatedAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        return withCancellations(withAttachmentNames(rows));
    }

    /**
     * ONEHR-645: a PAID_LEAVE attendance penalty debits {@code LeaveBalance.usedDays} directly
     * (PenaltyDeductionService) without any LeaveRequest, so the deduction was invisible in Leave
     * history, My Requests and My Attendance (whose Leave day-tag reads this same list). Surfaces
     * each still-active penalty as a read-only row per debited leave type, status PENALIZED (not
     * APPROVED — so it reads as a penalty, not as leave the employee took, and APPROVED-only
     * consumers like the AI leave summary don't double-count it) — synthesized, never persisted,
     * so the balance isn't debited twice and no leave-approval side
     * effects (penalty re-evaluation/reversal) fire. A cancelled/reversed penalty drops out
     * automatically, matching AttendancePenaltyService#restoreLeaveBalance crediting it back.
     */
    private List<LeaveRequestResponse> penaltyDeductionRows(UUID employeeUserId, String employeeName, String employeeCode) {
        List<LeaveRequestResponse> rows = new ArrayList<>();
        for (AttendancePenalty p : attendancePenaltyRepository.findByEmployeeUserIdAndStatusAndLeaveDeductionDaysGreaterThan(
                employeeUserId, AttendancePenaltyStatus.PENDING_REVIEW, BigDecimal.ZERO)) {
            Map<String, BigDecimal> breakdown;
            try {
                breakdown = p.getLeaveBreakdown() == null ? Map.of()
                        : PENALTY_JSON.readValue(p.getLeaveBreakdown(), new TypeReference<Map<String, BigDecimal>>() {});
            } catch (JsonProcessingException e) {
                continue;
            }
            String reason = "Attendance penalty: " + AttendancePenaltyEvaluationService.humanizeDiscrepancyType(p.getDiscrepancyType());
            breakdown.forEach((code, days) -> leaveTypeRepository.findByCode(code).ifPresent(type -> rows.add(
                    LeaveRequestResponse.builder()
                            // Stable and unique per (penalty, leave type) — a cascade across types yields several rows.
                            .id(UUID.nameUUIDFromBytes((p.getId() + ":" + code).getBytes()))
                            .employeeUserId(employeeUserId)
                            .employeeName(employeeName)
                            .employeeCode(employeeCode)
                            .leaveTypeCode(type.getCode())
                            .leaveTypeName(type.getName())
                            .leaveTypeClassification(type.getClassification())
                            .startDate(p.getIncidentDate())
                            .endDate(p.getIncidentDate())
                            .totalDays(days)
                            .status("PENALIZED")
                            .employeeReason(reason)
                            .decisionReason("Deducted automatically by attendance penalty")
                            .decidedByName("System")
                            .decidedAt(p.getCreatedAt())
                            .createdAt(p.getCreatedAt())
                            .build())));
        }
        return rows;
    }

    /**
     * Reporting manager sees only own reports' pending requests; HR Admin/Super Admin see all —
     * EXCEPT a Super Admin's own leave request, which is deliberately excluded from this blanket
     * override view unless the caller is that request's routed approver (see
     * {@link #superAdminRouting}). Without that exclusion, every HR Admin and every other
     * Super Admin in the org would see (and, per {@link #requireAuthorizedApprover}, still not be
     * able to decide on) a Super Admin's leave purely by holding an override role — this is the
     * "HR_ADMIN must never receive a SUPER_ADMIN's Leave Request merely because the requester has
     * the SUPER_ADMIN role" rule. A manager who is NOT also HR Admin/Super Admin still sees a
     * Super Admin direct report's request via the branch below exactly as before — that branch is
     * already scoped to actual direct reports, which is precisely who this routing routes to.
     * Anyone else needs leave:APPROVE:TEAM to see a queue at all (a reporting line alone grants
     * nothing), and nobody's queue ever contains their own request.
     */
    @Transactional(readOnly = true)
    public List<LeaveRequestResponse> listPendingApprovals(String actorEmail) {
        User actor = requireActor(actorEmail);
        if (!hasOverrideRole(actor) && !effectivePermissionService.hasAuthority(actor, APPROVER_TEAM_AUTHORITY)) {
            throw new AccessDeniedException("Missing " + APPROVER_TEAM_AUTHORITY);
        }
        if (hasOverrideRole(actor)) {
            List<LeaveRequest> allPending = leaveRequestRepository.findByStatusOrderByCreatedAtAsc("PENDING");
            // Batched equivalent of superAdminRouting — which does
            // 2-3 DB round trips per employee, which turned this into an N+1 query storm against a
            // remote DB (took 40+ seconds with a modest pending-request count). Requesters who
            // hold SUPER_ADMIN are normally 0-1 out of the whole pending set, so resolving that
            // routing decision per unique requester once, up front, is equivalent but O(1) queries
            // for everyone else instead of O(N).
            Map<UUID, SuperAdminRouting> routingById = superAdminRoutingByEmployeeId(
                    allPending.stream().map(LeaveRequest::getEmployeeUserId).collect(Collectors.toSet()));
            boolean actorIsSuperAdmin = employeeHasRole(actor, "SUPER_ADMIN");
            List<LeaveRequest> requests = allPending.stream()
                    .filter(r -> !r.getEmployeeUserId().equals(actor.getId()))
                    .filter(r -> {
                        SuperAdminRouting routing = routingById.get(r.getEmployeeUserId());
                        if (routing == null) return true;
                        return routing.approverId() != null
                                ? routing.approverId().equals(actor.getId())
                                : actorIsSuperAdmin;
                    })
                    .collect(Collectors.toList());
            Map<UUID, String> namesById = namesByUserIds(collectNameIds(requests));
            Map<UUID, String> codesById = codesByUserIds(collectEmployeeIds(requests));
            return withCancellations(withAttachmentNames(requests.stream()
                    .map(r -> toRequestResponse(r, namesById, codesById))
                    .collect(Collectors.toList())));
        }
        // LV-12: single-level requests of the caller's direct reports — and of the reports of anyone who handed the
        // caller their approvals today — plus multi-level requests whose current level is the caller's (or that
        // delegator's). A report's multi-level request waiting at another level isn't the caller's to decide.
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        Set<UUID> delegators = delegationService.delegatorsFor(actor.getId(), today);
        Map<UUID, UUID> managerOf = new HashMap<>();
        for (UUID manager : concat(actor.getId(), delegators)) {
            for (EmployeeManagerHistory h : historyRepository.findByManagerUserIdAndEffectiveToIsNull(manager)) {
                if (manager.equals(actor.getId()) || !managerOf.containsKey(h.getEmployeeUserId())) {
                    managerOf.put(h.getEmployeeUserId(), manager);
                }
            }
        }
        List<LeaveRequest> direct = managerOf.isEmpty() ? List.of()
                : leaveRequestRepository.findByEmployeeUserIdInAndStatusOrderByCreatedAtAsc(new ArrayList<>(managerOf.keySet()), "PENDING");
        Set<UUID> chained = approvalChain.chainedIds(direct.stream().map(LeaveRequest::getId).toList());
        Map<UUID, UUID> approvingFor = new HashMap<>();
        Map<UUID, LeaveRequest> byId = new java.util.LinkedHashMap<>();
        for (LeaveRequest r : direct) {
            if (chained.contains(r.getId()) || r.getEmployeeUserId().equals(actor.getId())) continue;
            byId.put(r.getId(), r);
            UUID manager = managerOf.get(r.getEmployeeUserId());
            if (!manager.equals(actor.getId())) approvingFor.put(r.getId(), manager);
        }
        Map<UUID, Optional<UUID>> awaiting = approvalChain.awaiting(actor.getId(), today);
        if (!awaiting.isEmpty()) {
            for (LeaveRequest r : leaveRequestRepository.findAllById(awaiting.keySet())) {
                if (!"PENDING".equals(r.getStatus()) || r.getEmployeeUserId().equals(actor.getId())) continue;
                byId.put(r.getId(), r);
                awaiting.get(r.getId()).ifPresent(d -> approvingFor.put(r.getId(), d));
            }
        }
        if (byId.isEmpty()) {
            return List.of();
        }
        List<LeaveRequest> requests = byId.values().stream()
                .sorted(Comparator.comparing(LeaveRequest::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        Map<UUID, String> namesById = namesByUserIds(collectNameIds(requests));
        Map<UUID, String> delegatorNames = namesByUserIds(new HashSet<>(approvingFor.values()));
        Map<UUID, String> codesById = codesByUserIds(collectEmployeeIds(requests));
        List<LeaveRequestResponse> rows = withCancellations(withAttachmentNames(requests.stream()
                .map(r -> toRequestResponse(r, namesById, codesById))
                .collect(Collectors.toList())));
        for (LeaveRequestResponse row : rows) {
            UUID d = approvingFor.get(row.getId());
            if (d != null) row.setApprovingForName(delegatorNames.get(d));
        }
        return rows;
    }

    private static List<UUID> concat(UUID first, Collection<UUID> rest) {
        List<UUID> out = new ArrayList<>();
        out.add(first);
        out.addAll(rest);
        return out;
    }

    /**
     * Approved leave for the caller's current direct reports overlapping [from, to] — backs
     * My Team's "who's on leave today," "out this week," and calendar leave-coloring.
     */
    @Transactional(readOnly = true)
    public List<LeaveRequestResponse> listTeamLeave(String actorEmail, LocalDate from, LocalDate to) {
        User actor = requireActor(actorEmail);
        List<UUID> reportIds = historyRepository.findByManagerUserIdAndEffectiveToIsNull(actor.getId()).stream()
                .map(EmployeeManagerHistory::getEmployeeUserId)
                .collect(Collectors.toList());
        if (reportIds.isEmpty()) {
            return List.of();
        }
        List<LeaveRequest> requests = leaveRequestRepository
                .findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(reportIds, "APPROVED", to, from);
        Map<UUID, String> namesById = namesByUserIds(collectNameIds(requests));
        Map<UUID, String> codesById = codesByUserIds(collectEmployeeIds(requests));
        return requests.stream()
                .map(r -> toRequestResponse(r, namesById, codesById))
                .collect(Collectors.toList());
    }

    /**
     * Approved leave overlapping [from, to], organization-wide — HR's "On Leave" KPI, the
     * org-scoped equivalent of {@link #listTeamLeave} (which is confined to the caller's direct
     * reports). Access is restricted to HR Admin/Super Admin at the controller.
     */
    @Transactional(readOnly = true)
    public List<LeaveRequestResponse> listOrgLeave(LocalDate from, LocalDate to) {
        List<LeaveRequest> requests = leaveRequestRepository
                .findByStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual("APPROVED", to, from);
        Map<UUID, String> namesById = namesByUserIds(collectNameIds(requests));
        Map<UUID, String> codesById = codesByUserIds(collectEmployeeIds(requests));
        return requests.stream()
                .map(r -> toRequestResponse(r, namesById, codesById))
                .collect(Collectors.toList());
    }

    /**
     * Approved leave for the caller's "Project Team" — every employee (including the caller
     * themselves) who currently reports to the same manager — overlapping [from, to]. Backs the
     * Peers view's "who's on leave today" panel and calendar (ONEHR-73). Mirrors
     * {@link #listTeamLeave} exactly, swapping direct-report resolution for same-manager
     * resolution. Empty if the caller has no manager assigned at all — there's no "team" to
     * belong to in that case.
     */
    @Transactional(readOnly = true)
    public List<LeaveRequestResponse> listPeerLeave(String actorEmail, LocalDate from, LocalDate to) {
        User actor = requireActor(actorEmail);
        if (historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(actor.getId()).isEmpty()) {
            return List.of();
        }
        // findCurrentPeerIds already includes the caller themself (see its own doc comment) — no
        // need to add actor.getId() again here.
        List<UUID> teamIds = historyRepository.findCurrentPeerIds(actor.getId());

        List<LeaveRequest> requests = leaveRequestRepository
                .findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(teamIds, "APPROVED", to, from);
        Map<UUID, String> namesById = namesByUserIds(collectNameIds(requests));
        Map<UUID, String> codesById = codesByUserIds(collectEmployeeIds(requests));
        return requests.stream()
                .map(r -> toRequestResponse(r, namesById, codesById))
                .collect(Collectors.toList());
    }

    @Transactional
    public LeaveRequestResponse approve(UUID requestId, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeaveRequest request = leaveRequestRepository.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Leave request not found"));
        LeaveApprovalChainService.Decider decider = requireDecider(actor, request);
        if (!"PENDING".equals(request.getStatus())) {
            throw new IllegalStateException("Leave request has already been decided");
        }
        // No leave before joining: a request raised before submission checked this, or whose joining date has since
        // moved later, can't be approved at any level; the approver rejects it instead.
        LocalDate joining = joiningDateOf(request.getEmployeeUserId());
        if (joining != null && request.getStartDate().isBefore(joining)) {
            throw new IllegalStateException("This leave starts before the employee's joining date, "
                    + joining.format(NOTIFICATION_DATE_FMT) + ", so it can't be approved. Reject it instead.");
        }
        Map<String, Object> revertBefore = revertState(request);
        // LV-12: in a multi-level chain this approves the current level; the leave itself is approved below only
        // when no level is left.
        if (decider != null && !approvalChain.approve(request, actor, decider)) {
            return toRequestResponse(request);
        }

        // LV-09: days in a payroll run past draft — only HR may approve, so payroll can be corrected.
        List<String> lockedCycles = lockedCyclesOf(request);
        if (!lockedCycles.isEmpty() && !hasOverrideRole(actor)) {
            throw new IllegalStateException(LeavePayrollLocks.describe(lockedCycles) + ", so HR must approve this leave.");
        }

        if (request.getLeaveType().isOptionalHoliday()) {
            // LV-14: still one of the location's optional holidays (HR may have changed it) and within the allowance.
            optionalHolidays.requireTakeable(request.getEmployeeUserId(), request.getStartDate(), request.getHolidayId(), request.getId());
        } else {
            // LV-06: tenure / probation on the leave's start date (the employee's dates may have changed since).
            requireAvailable(request.getEmployeeUserId(), request.getLeaveType(), request.getStartDate(), false);
            // LV-02: the plan's rules are checked again (everything except notice) — they may have changed,
            // or another request may since have been approved next to this one.
            ruleValidator.validate(new LeaveRuleValidator.Candidate(request.getEmployeeUserId(), request.getLeaveType(),
                    request.getStartDate(), request.getEndDate(), request.getTotalDays(), request.isHalfDay(),
                    hoursOf(request),
                    attachmentRepository.existsByLeaveRequestId(request.getId()), request.getId()),
                    LocalDate.now(ZoneId.of(attendanceProperties.getZone())), true);
        }

        // Paid leave deducts from the type's OWN balance (split across leave years, carried-forward
        // days used in the type's configured priority) or, for Maternity-style types, from the
        // occurrence; unpaid leave deducts nothing. Classification is honoured as of NOW (no snapshot
        // on the request). Throws if the balance no longer covers it — the transaction rolls back.
        if (CompOffService.isCompOffType(request.getLeaveType())) {
            // Comp-Off credits are spent only now, on approval, soonest expiry first.
            compOffService.consumeForApprovedLeave(request, actor.getId());
        } else {
            // V354: what this approval actually took in advance (other requests may have been decided since it was made).
            BigDecimal advance = leaveBalanceService.consume(request.getEmployeeUserId(), request.getLeaveType(),
                    request.getStartDate(), request.getEndDate(), request.getTotalDays(),
                    LeaveDayCounts.parse(request.getDayCounts()), request.getId(), actor.getId());
            request.setAdvanceDays(advance == null ? BigDecimal.ZERO : advance);
        }

        String before = auditSnapshot.toJson(Map.of("status", "PENDING"));
        request.setStatus("APPROVED");
        request.setDecidedBy(actor.getId());
        request.setDecidedAt(LocalDateTime.now(ZoneId.of(attendanceProperties.getZone())));
        request = leaveRequestRepository.save(request);

        Map<String, Object> afterMap = new java.util.LinkedHashMap<>(Map.of("status", "APPROVED", "decidedBy", actor.getId().toString()));
        if (isBackdated(request)) afterMap.put("backdated", true);
        if (!lockedCycles.isEmpty()) afterMap.put("lockedPayrollCycles", lockedCycles);
        String after = auditSnapshot.toJson(afterMap);
        auditService.log(actor.getId(), "LEAVE_REQUEST_APPROVED", request.getId(), before, after);
        journalDecision(request, actor, revertBefore, true);

        notifyDecision(request, "LEAVE_APPROVED", "Leave Request Approved", "approved", null, actor);
        reevaluatePenaltiesForApprovedLeave(request, actor);
        return toRequestResponse(request);
    }

    // ── HR Revert / Undo ─────────────────────────────────────────────────────────────────────────

    /** The fields a decision changes, as the revert journal records them (and the revert handlers read them back). */
    public static Map<String, Object> revertState(LeaveRequest r) {
        return com.nforce.onehr.service.revert.RevertStates.state("status", r.getStatus(), "startDate", r.getStartDate(),
                "endDate", r.getEndDate(), "totalDays", r.getTotalDays(), "decidedBy", r.getDecidedBy(),
                "decisionReason", r.getDecisionReason());
    }

    /**
     * Journals a final decision: an approval can be reverted by HR (leave:REVERT — the leave is cancelled) or recalled
     * (approvals:REVERT — back to Pending); a rejection can be recalled. Neither is redoable (the decision is made again).
     */
    private void journalDecision(LeaveRequest request, User actor, Map<String, Object> before, boolean approved) {
        Map<String, Object> after = revertState(request);
        String summary = describe(request) + (approved ? " approved" : " rejected") + " for " + employeeName(request.getEmployeeUserId());
        if (approved) {
            revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("leave", "LEAVE_APPROVED", "LEAVE_REQUEST", request.getId())
                    .subject(request.getEmployeeUserId()).actor(actor.getId()).summary(summary).before(before).after(after));
        }
        revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("approvals", "LEAVE_DECISION", "LEAVE_REQUEST", request.getId())
                .subject(request.getEmployeeUserId()).actor(actor.getId()).summary(summary).before(before).after(after));
    }

    /**
     * HR Revert (approvals:REVERT): a decided request goes back to Pending and its approval workflow runs again —
     * an approved request's days go back to the balance (or comp-off credits) first, the levels are routed again
     * (multi-level rules notify the first level), and a closed year's carry-forward is refreshed. Runs inside the
     * revert transaction; the caller has checked payroll locks and conflicts.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void recallDecision(LeaveRequest r, User actor, String reason) {
        String before = auditSnapshot.toJson(Map.of("status", r.getStatus()));
        if ("APPROVED".equals(r.getStatus())) {
            if (CompOffService.isCompOffType(r.getLeaveType())) {
                compOffService.releaseForCancelledLeave(r, r.getTotalDays(), actor.getId());
            } else {
                LeaveDayCounts counts = LeaveDayCounts.parse(r.getDayCounts());
                if (counts == null) throw new IllegalStateException("This leave has no recorded day counts, so its balance can't be restored.");
                leaveBalanceService.release(r.getEmployeeUserId(), r.getLeaveType(), r.getStartDate(), counts.byYear(), r.getId(), actor.getId());
            }
        }
        r.setStatus("PENDING");
        r.setDecidedBy(null);
        r.setDecidedAt(null);
        r.setDecisionReason(null);
        leaveRequestRepository.save(r);
        leaveYearEndService.refreshTransfers(r.getEmployeeUserId(), r.getLeaveType(), r.getStartDate(), r.getEndDate());
        if (superAdminRouting(r.getEmployeeUserId()).isEmpty()) approvalChain.route(r, actor, true);
        auditService.log(actor.getId(), "LEAVE_REQUEST_RECALLED", r.getId(), before,
                auditSnapshot.toJson(Map.of("status", "PENDING", "reason", reason)));
    }

    /** Whether a pending request is routed through multi-level approval (whose first level route() already notified). */
    public boolean isChained(UUID requestId) {
        return approvalChain.isChained(requestId);
    }

    /** LV-09: locked payroll cycles overlapping the request's dates, whatever its status. */
    public List<String> lockedPayrollCycles(LeaveRequest r) {
        return payrollLocks.lockedCycles(r.getEmployeeUserId(), r.getStartDate(), r.getEndDate());
    }

    /**
     * Gap-034: the leave-approval half of the shared re-evaluation engine {@link RegularizationService#approve}
     * already uses — this request's now-approved days may have lowered expected work minutes (or,
     * for a full day, removed the working-day expectation entirely) below what a WORK_HOURS_SHORTAGE
     * or NO_ATTENDANCE penalty on that date assumed when it was applied. Runs once per covered
     * calendar day — a multi-day request can invalidate a different subset of days than others —
     * and reverses only the two discrepancy types leave approval can actually affect
     * ({@link ExceptionService#LEAVE_REEVALUATION_TYPES}), never LATE_ARRIVAL/MISSING_PUNCH, which
     * a leave approval has no bearing on. Covers both full-day and half-day requests identically:
     * the engine re-derives "is this still a shortage" from current data, not from this method
     * knowing which kind of leave was approved.
     */
    private void reevaluatePenaltiesForApprovedLeave(LeaveRequest request, User actor) {
        reevaluatePenalties(request.getEmployeeUserId(), request.getStartDate(), request.getEndDate(), "Leave approved for ", actor);
    }

    /**
     * The same per-day re-evaluation for [from, to]; LV-08 runs it over cancelled days (penalties on those days are
     * re-checked against the attendance and leave now on record). {@code reasonPrefix} + the date is the reason.
     * Both ways: leave approved / recalled reduces or reverses penalties, leave cancelled / reverted puts back the
     * ones it had reduced or reversed ({@link ExceptionService#reevaluateForLeaveChange}).
     */
    void reevaluatePenalties(UUID employeeUserId, LocalDate from, LocalDate to, String reasonPrefix, User actor) {
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            exceptionService.getObject().reevaluateForLeaveChange(employeeUserId, date, actor.getId(),
                    reasonPrefix + date.format(NOTIFICATION_DATE_FMT));
        }
    }

    @Transactional
    public LeaveRequestResponse reject(UUID requestId, String reason, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeaveRequest request = leaveRequestRepository.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Leave request not found"));
        LeaveApprovalChainService.Decider decider = requireDecider(actor, request);
        if (!"PENDING".equals(request.getStatus())) {
            throw new IllegalStateException("Leave request has already been decided");
        }
        Map<String, Object> revertBefore = revertState(request);
        // LV-12: a rejection at any level rejects the request; the levels still to come are closed.
        if (decider != null) approvalChain.reject(request, actor, decider, reason.trim());

        String before = auditSnapshot.toJson(Map.of("status", "PENDING"));
        request.setStatus("REJECTED");
        request.setDecisionReason(reason.trim());
        request.setDecidedBy(actor.getId());
        request.setDecidedAt(LocalDateTime.now(ZoneId.of(attendanceProperties.getZone())));
        request = leaveRequestRepository.save(request);

        // Days this request reserved in an already-closed leave year are free again: carry them forward too.
        leaveYearEndService.refreshTransfers(request.getEmployeeUserId(), request.getLeaveType(),
                request.getStartDate(), request.getEndDate());

        String after = auditSnapshot.toJson(Map.of("status", "REJECTED", "decisionReason", request.getDecisionReason()));
        auditService.log(actor.getId(), "LEAVE_REQUEST_REJECTED", request.getId(), before, after);
        journalDecision(request, actor, revertBefore, false);
        recountSandwichedNeighbours(request, actor);

        notifyDecision(request, "LEAVE_REJECTED", "Leave Request Rejected", "rejected", request.getDecisionReason(), actor);
        return toRequestResponse(request);
    }

    /**
     * LV-07: a pending request of the same type that counted the weekly offs / holidays between itself and the
     * request just rejected ("sandwich across requests") no longer has that neighbour, so its days are counted
     * again. Approved requests are left as they are (their days are already deducted).
     */
    void recountSandwichedNeighbours(LeaveRequest rejected, User actor) {
        for (LeaveRequest r : leaveRequestRepository.findActiveInRange(rejected.getEmployeeUserId(), Set.of("PENDING"),
                rejected.getStartDate().minusDays(31), rejected.getEndDate().plusDays(31))) {
            if (r.getId().equals(rejected.getId()) || !r.getLeaveType().getId().equals(rejected.getLeaveType().getId())) continue;
            LeaveDayCounts counts = LeaveDayCounts.parse(r.getDayCounts());
            boolean chargedAGap = counts != null && counts.sandwiched().keySet().stream()
                    .anyMatch(d -> d.isBefore(r.getStartDate()) || d.isAfter(r.getEndDate()));
            if (!chargedAGap) continue;
            LeaveDayCalculator.Result recount;
            try {
                recount = dayCalculator.calculate(r.getEmployeeUserId(), r.getLeaveType(), r.getStartDate(), r.getEndDate(),
                        null, r.getId(), r.getCreatedAt());
            } catch (IllegalArgumentException e) {
                continue; // the dates can no longer be counted at all (e.g. a holiday was added); left for the approver
            }
            if (recount.total().compareTo(r.getTotalDays()) == 0) continue;
            String before = auditSnapshot.toJson(Map.of("totalDays", r.getTotalDays(), "reason", "adjacent request rejected"));
            r.setTotalDays(recount.total());
            r.setDayCounts(recount.counts().toJson());
            leaveRequestRepository.save(r);
            auditService.log(actor.getId(), "LEAVE_REQUEST_RECALCULATED", r.getId(), before,
                    auditSnapshot.toJson(Map.of("totalDays", r.getTotalDays(), "rejectedRequestId", rejected.getId().toString())));
        }
    }

    /**
     * Notifies whoever this request actually routes to — mirrors RegularizationService's and
     * AssetService's submission notifications, which deliberately notify just the resolved
     * approver rather than broadcasting to every HR Admin/Super Admin: those roles already have
     * blanket queue visibility (see {@link #listPendingApprovals}), so a per-request notification
     * to every admin in the org would be exactly the "blindly notify every user" pattern the
     * project avoids elsewhere.
     * <p>
     * For a Super Admin's own request, routing is fully overridden by
     * {@link #superAdminRouting} — their eligible reporting manager if they have one, else every
     * OTHER active Super Admin (never the requester). Everyone else keeps the pre-existing behavior: notify
     * the current reporting manager, no-op if there is none. Reuses {@link NotificationService#send}
     * as-is — no new notification model/queue/delivery mechanism.
     */
    private void notifySubmission(LeaveRequest request, LeaveType type, User actor) {
        List<UUID> recipients = approverRecipients(actor.getId());
        String message = employeeName(actor.getId()) + " has submitted a " + type.getName() + " request from "
                + request.getStartDate().format(NOTIFICATION_DATE_FMT) + " to "
                + request.getEndDate().format(NOTIFICATION_DATE_FMT) + " (" + dayLabel(request.getTotalDays()) + ").";
        List<String> locked = lockedCyclesOf(request);
        if (!locked.isEmpty()) message += " " + LeavePayrollLocks.describe(locked) + ", so HR must approve it.";
        for (UUID recipient : recipients) {
            notificationService.send(recipient, "LEAVE_REQUEST_SUBMITTED", "New Leave Request", message, APPROVALS_LINK);
        }
    }

    /**
     * Notifies the employee of the decision — same single recipient as the pre-existing behavior
     * this method replaces (only the message content is richer: leave type, formatted dates, and
     * total days are now included alongside the approver/rejecter name and reason). HR Admin/Super
     * Admin are not separately notified here, matching {@link #notifySubmission}'s reasoning —
     * their blanket approval visibility already covers this. Reuses the existing
     * {@code LEAVE_APPROVED}/{@code LEAVE_REJECTED} notification types rather than introducing new
     * ones, per the project's "reuse the equivalent event" convention.
     */
    private void notifyDecision(LeaveRequest request, String type, String title, String verb, String reason, User actor) {
        String employeeOf = request.getLeaveType().getName() + " request from "
                + request.getStartDate().format(NOTIFICATION_DATE_FMT) + " to "
                + request.getEndDate().format(NOTIFICATION_DATE_FMT) + " (" + dayLabel(request.getTotalDays()) + ")";
        String reasonSuffix = reason != null && !reason.isBlank() ? " Reason: " + reason : "";

        notificationService.send(request.getEmployeeUserId(), type, title,
                "Your " + employeeOf + " has been " + verb + " by " + employeeName(actor.getId()) + "." + reasonSuffix,
                EMPLOYEE_LEAVE_LINK);
    }

    /**
     * Who an employee's leave requests route to: a Super Admin's eligible manager or every other active Super
     * Admin (see {@link #superAdminRouting}); otherwise the current reporting manager (none = nobody).
     */
    public List<UUID> approverRecipients(UUID employeeUserId) {
        Optional<SuperAdminRouting> routing = superAdminRouting(employeeUserId);
        if (routing.isPresent()) {
            UUID routed = routing.get().approverId();
            return routed != null ? withDelegates(List.of(routed), employeeUserId) : otherActiveSuperAdminIds(employeeUserId);
        }
        return historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeUserId)
                .map(EmployeeManagerHistory::getManagerUserId)
                .map(m -> withDelegates(List.of(m), employeeUserId))
                .orElse(List.of());
    }

    /** LV-12: the approvers plus whoever approves for them today (never the employee themself). */
    private List<UUID> withDelegates(List<UUID> approvers, UUID employeeUserId) {
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        java.util.LinkedHashSet<UUID> out = new java.util.LinkedHashSet<>(approvers);
        Map<UUID, UUID> delegates = delegationService.activeDelegates(approvers, today);
        if (delegates != null) out.addAll(delegates.values());
        out.remove(employeeUserId);
        return List.copyOf(out);
    }

    /** LV-12: who a pending request waits for now — its current level (multi-level), else {@link #approverRecipients}. */
    public List<UUID> currentApproverRecipients(LeaveRequest r) {
        return approvalChain.isChained(r.getId()) ? approvalChain.currentRecipients(r) : approverRecipients(r.getEmployeeUserId());
    }

    /** LV-12: a withdrawn request's open levels are closed. */
    void closeApprovalChain(UUID requestId, String note) {
        approvalChain.close(requestId, note);
    }

    /** "Paid Leave from 3 Dec 2026 to 5 Dec 2026 (3 days)" — the request as notifications describe it. */
    public static String describe(LeaveRequest r) {
        return r.getLeaveType().getName() + " from " + r.getStartDate().format(NOTIFICATION_DATE_FMT) + " to "
                + r.getEndDate().format(NOTIFICATION_DATE_FMT) + " (" + dayLabel(r.getTotalDays()) + ")";
    }

    static String date(LocalDate d) {
        return d.format(NOTIFICATION_DATE_FMT);
    }

    static String dayLabel(BigDecimal days) {
        return formatDays(days) + " day" + (days.compareTo(BigDecimal.ONE) == 0 ? "" : "s");
    }

    /**
     * Approve/reject authorization gate — BOTH conditions must hold, in this order:
     * <ol>
     *   <li>nobody decides their own leave request;</li>
     *   <li>an explicit permission: {@code leave:APPROVE:TEAM} (cascaded, so {@code ALL} satisfies it);</li>
     *   <li>business eligibility for THIS request — the employee's current reporting manager, or an
     *       {@code leave:APPROVE:ALL} holder (org-wide override).</li>
     * </ol>
     * A reporting relationship alone never authorizes a decision. A Super Admin's OWN leave is
     * routed by {@link #superAdminRouting} instead — the override does not apply to it.
     */
    void requireAuthorizedApprover(User actor, UUID employeeId) {
        if (actor.getId().equals(employeeId)) {
            throw new AccessDeniedException("You cannot decide on your own leave request");
        }
        Optional<SuperAdminRouting> routing = superAdminRouting(employeeId);
        if (routing.isPresent()) {
            UUID routed = routing.get().approverId();
            boolean allowed = routed != null
                    ? routed.equals(actor.getId()) || isDelegateToday(routed, actor)
                    : employeeHasRole(actor, "SUPER_ADMIN") && hasOverrideRole(actor);
            if (!allowed) {
                throw new AccessDeniedException("You are not authorized to decide on this leave request");
            }
            return;
        }
        requireCurrentManagerOf(actor, employeeId);
    }

    /**
     * Permission AND eligibility: holders of leave:APPROVE:ALL (HR Admin/Super Admin, or a custom
     * role granted it) may decide on any employee's leave; everyone else needs leave:APPROVE:TEAM
     * (Manager, or any custom role granted it — no built-in role required) AND must be the
     * employee's current reporting manager.
     */
    private void requireCurrentManagerOf(User actor, UUID employeeId) {
        if (hasOverrideRole(actor)) return;
        if (!effectivePermissionService.hasAuthority(actor, APPROVER_TEAM_AUTHORITY)) {
            throw new AccessDeniedException("Missing " + APPROVER_TEAM_AUTHORITY);
        }
        EmployeeManagerHistory current = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)
                .orElseThrow(() -> new AccessDeniedException("This employee has no assigned manager"));
        // LV-12: or the manager handed the caller their leave approvals for today.
        if (!current.getManagerUserId().equals(actor.getId()) && !isDelegateToday(current.getManagerUserId(), actor)) {
            throw new AccessDeniedException("You are not the current manager of this employee");
        }
    }

    private boolean isDelegateToday(UUID approverId, User actor) {
        return delegationService.isDelegate(approverId, actor.getId(), LocalDate.now(ZoneId.of(attendanceProperties.getZone())));
    }

    /**
     * LV-12: the approve / reject gate. A multi-level request: whoever may act at its current level (see
     * {@link LeaveApprovalChainService#requireDecider}) — returned; otherwise {@link #requireAuthorizedApprover}
     * (returns null). Nobody decides their own request either way.
     */
    LeaveApprovalChainService.Decider requireDecider(User actor, LeaveRequest request) {
        if (actor.getId().equals(request.getEmployeeUserId())) {
            throw new AccessDeniedException("You cannot decide on your own leave request");
        }
        if (approvalChain.isChained(request.getId())) {
            if (!"PENDING".equals(request.getStatus())) {
                throw new IllegalStateException("Leave request has already been decided");
            }
            if (!hasOverrideRole(actor) && !effectivePermissionService.hasAuthority(actor, APPROVER_TEAM_AUTHORITY)) {
                throw new AccessDeniedException("Missing " + APPROVER_TEAM_AUTHORITY);
            }
            return approvalChain.requireDecider(actor, request, hasOverrideRole(actor));
        }
        requireAuthorizedApprover(actor, request.getEmployeeUserId());
        return null;
    }

    boolean hasOverrideRole(User actor) {
        return effectivePermissionService.hasAuthority(actor, APPROVER_OVERRIDE_AUTHORITY);
    }

    /**
     * Routing of a Super Admin's OWN leave, shared by the approval queue, the authorization gate
     * and the submission notification so they can never disagree. {@code approverId} is the
     * employee's current reporting manager — but only if that manager actually holds
     * leave:APPROVE:TEAM (a reporting line alone grants no approval right); {@code null} means "any
     * OTHER active Super Admin". It is never the requester, and never an HR Admin ("HR_ADMIN must
     * never receive a SUPER_ADMIN's Leave Request merely because the requester has the SUPER_ADMIN
     * role").
     */
    private record SuperAdminRouting(UUID approverId) {}

    /** Empty unless {@code employeeId} holds SUPER_ADMIN (then the normal manager/override rules apply). */
    private Optional<SuperAdminRouting> superAdminRouting(UUID employeeId) {
        User employee = userRepository.findById(employeeId).orElse(null);
        if (employee == null || !employeeHasRole(employee, "SUPER_ADMIN")) return Optional.empty();
        return Optional.of(new SuperAdminRouting(eligibleRoutedManagerId(employeeId)));
    }

    /** Batched {@link #superAdminRouting}: one findAllById; history/permission lookups only for actual Super Admins. */
    private Map<UUID, SuperAdminRouting> superAdminRoutingByEmployeeId(Set<UUID> employeeIds) {
        if (employeeIds.isEmpty()) return Map.of();
        Map<UUID, SuperAdminRouting> routingById = new HashMap<>();
        for (User u : userRepository.findAllById(employeeIds)) {
            if (employeeHasRole(u, "SUPER_ADMIN")) {
                routingById.put(u.getId(), new SuperAdminRouting(eligibleRoutedManagerId(u.getId())));
            }
        }
        return routingById;
    }

    private UUID eligibleRoutedManagerId(UUID employeeId) {
        return historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)
                .map(EmployeeManagerHistory::getManagerUserId)
                .filter(managerId -> userRepository.findById(managerId)
                        .map(m -> effectivePermissionService.hasAuthority(m, APPROVER_TEAM_AUTHORITY))
                        .orElse(false))
                .orElse(null);
    }

    private List<UUID> otherActiveSuperAdminIds(UUID requesterId) {
        return userRepository.findActiveSuperAdmins().stream()
                .map(User::getId)
                .filter(id -> !id.equals(requesterId))
                .toList();
    }

    // Deliberately the literal role, not a permission: this is routing for a Super Admin's OWN
    // leave (who decides it), not a check on what the actor was granted — see V234's header.
    private boolean employeeHasRole(User user, String roleCode) {
        return user.getRoles().stream().anyMatch(r -> roleCode.equals(r.getCode()));
    }

    User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    public String employeeName(UUID userId) {
        return employeeRepository.findById(userId)
                .map(Employee::getFullName)
                .orElseGet(() -> userRepository.findById(userId).map(User::getEmail).orElse("Unknown"));
    }

    /** Employee code for the single-record {@link #toRequestResponse(LeaveRequest)} path — null
     * for a User with no Employee row (auth-only account), same as the batched variant below. */
    private String employeeCode(UUID userId) {
        return employeeRepository.findById(userId).map(Employee::getEmployeeCode).orElse(null);
    }

    /**
     * Batch counterpart of {@link #employeeName(UUID)} for list-mapping call sites
     * (listMyRequests/listPendingApprovals/listTeamLeave/listOrgLeave/listPeerLeave): resolves
     * every id in one {@link EmployeeRepository#findNamesByUserIds} call instead of one query per
     * row, falling back to a single batch {@code userRepository.findAllById} (email) for any ids
     * Employee doesn't cover — same two-tier fallback as {@link #employeeName(UUID)}, just batched.
     */
    Map<UUID, String> namesByUserIds(Set<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<UUID, String> namesById = new HashMap<>();
        for (Object[] row : employeeRepository.findNamesByUserIds(ids)) {
            namesById.put((UUID) row[0], (String) row[1]);
        }
        Set<UUID> missing = new HashSet<>(ids);
        missing.removeAll(namesById.keySet());
        if (!missing.isEmpty()) {
            for (User u : userRepository.findAllById(missing)) {
                namesById.put(u.getId(), u.getEmail());
            }
        }
        return namesById;
    }

    /** Collects the distinct ids {@link #toRequestResponse(LeaveRequest, Map, Map)} needs a name for. */
    private Set<UUID> collectNameIds(Collection<LeaveRequest> requests) {
        Set<UUID> ids = new HashSet<>();
        for (LeaveRequest r : requests) {
            ids.add(r.getEmployeeUserId());
            if (r.getDecidedBy() != null) ids.add(r.getDecidedBy());
        }
        return ids;
    }

    /** Distinct requester ids only — the input {@link #codesByUserIds} needs, narrower than
     * {@link #collectNameIds} since decidedBy has no code to resolve. */
    private Set<UUID> collectEmployeeIds(Collection<LeaveRequest> requests) {
        return requests.stream().map(LeaveRequest::getEmployeeUserId).collect(Collectors.toSet());
    }

    /**
     * Batch counterpart of {@link #employeeCode(UUID)} — only ever needed for the requester
     * (unlike {@link #collectNameIds}, decidedBy has no code to resolve), so this takes the plain
     * employeeUserId set rather than duplicating collectNameIds' broader id collection.
     */
    private Map<UUID, String> codesByUserIds(Set<UUID> employeeIds) {
        if (employeeIds.isEmpty()) return Map.of();
        Map<UUID, String> codesById = new HashMap<>();
        for (Object[] row : employeeRepository.findCodesByUserIds(employeeIds)) {
            codesById.put((UUID) row[0], (String) row[1]);
        }
        return codesById;
    }

    /** LV-07: the sandwiched days included in the request's total (0 for requests made before V323). */
    private static BigDecimal sandwichedOf(LeaveRequest r) {
        LeaveDayCounts counts = LeaveDayCounts.parse(r.getDayCounts());
        return counts == null ? BigDecimal.ZERO : counts.sandwichedTotal();
    }

    private static String formatDays(BigDecimal days) {
        return days.stripTrailingZeros().toPlainString();
    }

    /** Per-leave-year days of a request spanning two leave years (YE-03); null for the usual single-year request. */
    static Map<Integer, BigDecimal> yearBreakdown(LeaveRequest r) {
        LeaveDayCounts counts = LeaveDayCounts.parse(r.getDayCounts());
        if (counts != null) { // LV-07: the dates actually charged (a sandwiched gap may lie outside the range)
            Map<Integer, BigDecimal> byYear = counts.byYear();
            return byYear.size() > 1 ? byYear : null;
        }
        if (r.getStartDate() == null || r.getEndDate() == null
                || LeaveBalanceService.leaveYearOf(r.getStartDate()) == LeaveBalanceService.leaveYearOf(r.getEndDate())) {
            return null;
        }
        return LeaveBalanceService.daysByYear(r.getStartDate(), r.getEndDate(), r.getTotalDays());
    }

    /** LV-14: the optional holiday an Optional Holiday request is for. */
    private String holidayNameOf(LeaveRequest r) {
        return r.getHolidayId() == null ? null : optionalHolidays.names(List.of(r.getHolidayId())).get(r.getHolidayId());
    }

    LeaveRequestResponse toRequestResponse(LeaveRequest r) {
        LeaveRequestResponse out = toRequestResponseOnly(r);
        return r.getId() == null ? out : withCancellations(new ArrayList<>(List.of(out))).get(0);
    }

    private LeaveRequestResponse toRequestResponseOnly(LeaveRequest r) {
        return LeaveRequestResponse.builder()
                .id(r.getId())
                .employeeUserId(r.getEmployeeUserId())
                .employeeName(employeeName(r.getEmployeeUserId()))
                .employeeCode(employeeCode(r.getEmployeeUserId()))
                .leaveTypeCode(r.getLeaveType().getCode())
                .leaveTypeName(r.getLeaveType().getName())
                .originalLeaveTypeName(r.getOriginalLeaveTypeName())
                .leaveTypeClassification(r.getLeaveType().getClassification())
                .startDate(r.getStartDate())
                .endDate(r.getEndDate())
                .halfDay(r.isHalfDay())
                .halfDaySession(r.getHalfDaySession())
                .startSession(r.getStartSession())
                .endSession(r.getEndSession())
                .totalDays(r.getTotalDays())
                .advanceDays(r.getAdvanceDays())
                .sandwichedDays(sandwichedOf(r))
                .durationType(r.getDurationType())
                .hours(hoursOf(r))
                .holidayName(holidayNameOf(r))
                .attachmentName(r.getId() == null ? null
                        : attachmentRepository.findNamesByRequestIds(List.of(r.getId())).stream()
                                .map(row -> (String) row[1]).findFirst().orElse(null))
                .daysByYear(yearBreakdown(r))
                .status(r.getStatus())
                .displayStatus(r.getStatus())
                .backdated(isBackdated(r))
                .employeeReason(r.getEmployeeReason())
                .decisionReason(r.getDecisionReason())
                .decidedByName(r.getDecidedBy() != null ? employeeName(r.getDecidedBy()) : null)
                .decidedAt(r.getDecidedAt())
                .createdAt(r.getCreatedAt())
                .editedAt(r.getEditedAt())
                .build();
    }

    /**
     * List-mapping variant of {@link #toRequestResponse(LeaveRequest)}: looks employeeName/
     * decidedByName up in a pre-built map (from {@link #namesByUserIds}) instead of issuing a
     * query per row. Falls back to "Unknown" for an id absent from the map, matching
     * {@link #employeeName(UUID)}'s own fallback. employeeCode comes from a second pre-built map
     * ({@link #codesByUserIds}) — null (not "Unknown") for a missing id, matching
     * {@link #employeeCode(UUID)}'s own fallback, since it's a secondary display detail rather
     * than the primary identity label.
     */
    private LeaveRequestResponse toRequestResponse(LeaveRequest r, Map<UUID, String> namesById, Map<UUID, String> codesById) {
        return LeaveRequestResponse.builder()
                .id(r.getId())
                .employeeUserId(r.getEmployeeUserId())
                .employeeName(namesById.getOrDefault(r.getEmployeeUserId(), "Unknown"))
                .employeeCode(codesById.get(r.getEmployeeUserId()))
                .leaveTypeCode(r.getLeaveType().getCode())
                .leaveTypeName(r.getLeaveType().getName())
                .originalLeaveTypeName(r.getOriginalLeaveTypeName())
                .leaveTypeClassification(r.getLeaveType().getClassification())
                .startDate(r.getStartDate())
                .endDate(r.getEndDate())
                .halfDay(r.isHalfDay())
                .halfDaySession(r.getHalfDaySession())
                .startSession(r.getStartSession())
                .endSession(r.getEndSession())
                .totalDays(r.getTotalDays())
                .advanceDays(r.getAdvanceDays())
                .sandwichedDays(sandwichedOf(r))
                .durationType(r.getDurationType())
                .hours(hoursOf(r))
                .holidayName(holidayNameOf(r))
                .daysByYear(yearBreakdown(r))
                .status(r.getStatus())
                .displayStatus(r.getStatus())
                .backdated(isBackdated(r))
                .employeeReason(r.getEmployeeReason())
                .decisionReason(r.getDecisionReason())
                .decidedByName(r.getDecidedBy() != null ? namesById.getOrDefault(r.getDecidedBy(), "Unknown") : null)
                .decidedAt(r.getDecidedAt())
                .createdAt(r.getCreatedAt())
                .editedAt(r.getEditedAt())
                .build();
    }
}
