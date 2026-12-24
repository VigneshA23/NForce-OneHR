package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.attendance.AttendanceRequestResponse;
import com.nforce.onehr.dto.attendance.CreateAttendanceRequest;
import com.nforce.onehr.entity.AttendanceRequest;
import com.nforce.onehr.dto.attendance.WfhPolicyForEmployeeResponse;
import com.nforce.onehr.dto.attendance.WfhRangeDtos;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.entity.WfhPolicy;
import com.nforce.onehr.repository.AttendanceRequestRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.ApprovalGuards;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Work From Home / Partial Day: a forward-looking self-declaration of work mode for a given
 * date — NOT a punch correction (contrast RegularizationService) and NOT an actual check-in
 * (contrast WebClockInService). Approval here only records a decision; it never writes to
 * attendance_records, since there's no shift-end (ONEHR-108) to reconcile worked hours against.
 *
 * Approver resolution intentionally reuses RegularizationService's two-argument, "assign to a
 * chosen approver else fall back to current manager" pattern (see resolveAssignedApprover)
 * rather than WebClockInService's simpler current-manager-only version — this is the explicit
 * product requirement to reuse the regularization approver-assignment pattern for this type.
 */
@Service
@RequiredArgsConstructor
public class AttendanceRequestService {

    // Seeded (V225) to Manager at TEAM and HR Admin/Super Admin at ALL, so ALL is exactly the old
    // HR_ADMIN/SUPER_ADMIN override and TEAM the old Manager check — a custom role granted
    // attendance_requests:APPROVE now gets the same treatment as those roles.
    private static final String APPROVE_ALL = "attendance_requests:APPROVE:ALL";
    private static final String APPROVE_TEAM = "attendance_requests:APPROVE:TEAM";
    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_APPROVED = "APPROVED";
    private static final String STATUS_REJECTED = "REJECTED";
    private static final String STATUS_WITHDRAWN = "WITHDRAWN";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String TYPE_WFH = "WFH";

    /** WFH-04: rejected, withdrawn and cancelled requests free their quota and their date. */
    private static boolean isLive(String status) {
        return WfhRequestRules.isLive(status);
    }
    private static final String TYPE_PARTIAL_DAY = "PARTIAL_DAY";
    private static final Set<String> PARTIAL_DAY_MODES = Set.of("LATE_ARRIVE", "INTERVENING_TIMEOFF", "LEAVING_EARLY");
    private static final Set<String> WFH_DAY_MODES = Set.of("FULL_DAY", "FIRST_HALF", "SECOND_HALF");
    private static final BigDecimal WFH_FULL_DAY = new BigDecimal("1.00");
    private static final BigDecimal WFH_HALF_DAY = new BigDecimal("0.50");

    // Partial Day's allowance per calendar month is now part of the WFH policy (WFH-07), resolved per employee and
    // date. It is a hard cap in submit(): a request that would push the month's total past it is rejected. The
    // employee also sees usage-vs-allowance via getPartialDayBalance before submitting.

    // WFH-01: WFH's limits, notice, durations, approval and restricted days are no longer fixed here.
    // They are the Work From Home policy HR configures (WfhPolicy), and the seeded default (V335)
    // carries what used to be WFH_MONTHLY_LIMIT_DAYS = 2 and WFH_PRIOR_NOTICE_DAYS = 2.

    private final AttendanceRequestRepository requestRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final AttendanceProperties attendanceProps;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final NotificationService notificationService;
    private final EffectivePermissionService effectivePermissionService;
    // PN-05: an approved Partial Day (leaving early) request clears an early-going penalty already raised.
    private final ExceptionService exceptionService;
    // WFH-01
    private final WfhPolicyService wfhPolicyService;
    private final WfhRequestRules wfhRequestRules;
    // HR Revert/Undo: decisions are journaled so approvals:REVERT can recall them to Pending.
    private final com.nforce.onehr.service.revert.RevertJournal revertJournal;
    private final com.nforce.onehr.service.revert.PenaltyReversalTracker penaltyReversals;
    // WFH-05
    private final WfhAnchorService wfhAnchorService;
    // WFH-06
    private final WfhBlackoutService wfhBlackoutService;

    @Transactional
    public AttendanceRequestResponse submit(CreateAttendanceRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        String type = normalizeType(req.getRequestType());
        BigDecimal partialDayHours = resolvePartialDayHours(type, req.getPartialDayHours());
        String partialDayMode = resolvePartialDayMode(type, req.getPartialDayMode());
        BigDecimal wfhDayFraction = resolveWfhDayFraction(type, partialDayMode);
        UUID notifyUserId = resolveNotifyUser(req.getNotifyUserId());

        WfhPolicy wfhPolicy = null;
        WfhRequestRules.Result wfhResult = null;
        String overLimitJustification = null;
        boolean anchorDay = false;
        String anchorReason = null;
        if (TYPE_WFH.equals(type)) {
            LocalDate today = LocalDate.now(ZoneId.of(attendanceProps.getZone()));
            // One WFH request per date, full day or half day alike — unlike Partial Day (below),
            // which allows several same-day requests as long as their combined minutes stay
            // within the monthly cap. A REJECTED prior request for the same date doesn't count;
            // it never happened as far as the employee's standing requests go.
            boolean alreadyRequestedThisDate = requestRepository
                    .findByEmployeeUserIdAndRequestTypeAndRequestDate(actor.getId(), TYPE_WFH, req.getRequestDate())
                    .stream()
                    .anyMatch(r -> isLive(r.getStatus()));
            if (alreadyRequestedThisDate) {
                throw new IllegalArgumentException("You already have a Work From Home request for this date.");
            }
            // Duration, notice, back-dating, restricted days and the limits all come from the policy.
            wfhPolicy = wfhPolicyService.effectivePolicyFor(actor.getId(), req.getRequestDate());
            Employee requesterEmployee = employeeRepository.findById(actor.getId()).orElse(null);
            // WFH-06: HR can block Work From Home on a date (audit week, a client visit).
            rejectBlackoutDates(requesterEmployee, List.of(req.getRequestDate()));
            wfhResult = wfhRequestRules.check(requesterEmployee, wfhPolicy, actor.getId(), req.getRequestDate(),
                    partialDayMode, wfhDayFraction, today);
            if (wfhResult.overLimit()) {
                // The policy lets an over-limit request through only with a reason, and flags it to HR.
                overLimitJustification = req.getOverLimitJustification() == null ? "" : req.getOverLimitJustification().trim();
                if (overLimitJustification.isEmpty()) {
                    throw new IllegalArgumentException("This request goes over your Work From Home limit ("
                            + String.join("; ", wfhResult.overLimitReasons())
                            + "). Add a justification to submit it; HR will be notified.");
                }
            }
            // WFH-05: on an office (anchor) day WFH is an exception: it needs a reason and is flagged to the approver.
            anchorDay = requesterEmployee != null && wfhAnchorService.isAnchorDay(requesterEmployee, req.getRequestDate());
            if (anchorDay) {
                anchorReason = req.getAnchorExceptionReason() == null ? "" : req.getAnchorExceptionReason().trim();
                if (anchorReason.isEmpty()) {
                    throw new IllegalArgumentException(anchorMessage(wfhAnchorService.anchorDayNames(requesterEmployee)));
                }
            }
        }
        if (TYPE_PARTIAL_DAY.equals(type)) {
            // Same date + same mode + same duration = the same slot. A PENDING or APPROVED
            // request already occupies it; a REJECTED one doesn't — the employee is free to
            // resubmit for that exact slot once it's been turned down.
            boolean slotOccupied = requestRepository
                    .findByEmployeeUserIdAndRequestTypeAndRequestDate(actor.getId(), TYPE_PARTIAL_DAY, req.getRequestDate())
                    .stream()
                    .anyMatch(r -> isLive(r.getStatus())
                            && partialDayMode.equals(r.getPartialDayMode())
                            && partialDayHours.compareTo(r.getPartialDayHours()) == 0);
            if (slotOccupied) {
                throw new IllegalArgumentException(
                        "You already have a pending or approved Partial Day request for this date, mode, and duration.");
            }

            // WFH-07: the mode, notice and monthly minutes all come from the policy that applies to this employee.
            WfhPolicy pdPolicy = wfhPolicyService.effectivePolicyFor(actor.getId(), req.getRequestDate());
            if (!pdPolicy.partialDayModes().contains(partialDayMode)) {
                throw new IllegalArgumentException("Your policy does not allow a " + partialDayModeLabel(partialDayMode)
                        + " Partial Day request. Allowed: " + partialDayModeLabels(pdPolicy) + ".");
            }
            if (pdPolicy.getPartialDayNoticeDays() > 0) {
                LocalDate pdToday = LocalDate.now(ZoneId.of(attendanceProps.getZone()));
                LocalDate earliest = pdToday.plusDays(pdPolicy.getPartialDayNoticeDays());
                if (req.getRequestDate().isBefore(earliest)) {
                    throw new IllegalArgumentException("Partial Day needs " + pdPolicy.getPartialDayNoticeDays()
                            + (pdPolicy.getPartialDayNoticeDays() == 1 ? " day" : " days") + " notice. The earliest date you can pick is "
                            + earliest + ".");
                }
            }
            Integer limitMinutes = pdPolicy.getPartialDayMonthlyMinutes();
            if (limitMinutes != null) {
                long usedMinutes = toMinutes(partialDayHoursUsedInMonth(actor.getId(), req.getRequestDate()));
                long askMinutes = toMinutes(partialDayHours);
                if (usedMinutes + askMinutes > limitMinutes) {
                    // "You have used your N minutes" only holds when the allowance is actually already exhausted:
                    // a fresh request larger than the cap is just too big for one request.
                    boolean allowanceExhausted = usedMinutes >= limitMinutes;
                    throw new IllegalArgumentException(allowanceExhausted
                            ? "You have used your " + limitMinutes + " minutes. You are not allowed to raise a request for more than "
                                    + limitMinutes + " minutes."
                            : "You are not allowed to raise a request for more than " + limitMinutes + " minutes.");
                }
            }
        }

        AttendanceRequest entity = AttendanceRequest.builder()
                .employeeUserId(actor.getId())
                .assignedApproverId(resolveAssignedApprover(actor.getId(), req.getManagerUserId()))
                .requestType(type)
                .requestDate(req.getRequestDate())
                .partialDayHours(partialDayHours)
                .partialDayMode(partialDayMode)
                .wfhDayFraction(wfhDayFraction)
                .notifyUserId(notifyUserId)
                .reason(req.getReason().trim())
                .status(STATUS_PENDING)
                .build();
        boolean overLimit = wfhResult != null && wfhResult.overLimit();
        // An office-day exception always goes to the approver, whatever the policy's approval mode says.
        boolean autoApproved = wfhPolicy != null && !anchorDay && (WfhPolicy.APPROVAL_AUTO.equals(wfhPolicy.getApprovalMode())
                || (WfhPolicy.APPROVAL_AUTO_WITHIN_LIMITS.equals(wfhPolicy.getApprovalMode()) && !overLimit));
        if (anchorDay) {
            entity.setAnchorDay(true);
            entity.setAnchorExceptionReason(anchorReason);
        }
        if (overLimit) {
            entity.setWfhOverLimit(true);
            entity.setWfhOverLimitJustification(overLimitJustification);
        }
        if (autoApproved) {
            entity.setStatus(STATUS_APPROVED);
            entity.setAutoApproved(true);
            entity.setReviewedAt(LocalDateTime.now());
            entity.setReviewComment("Approved automatically by the Work From Home policy");
        }
        entity = requestRepository.save(entity);

        auditService.log(actor.getId(), "ATTENDANCE_REQUEST_SUBMITTED", entity.getId());

        Employee requester = employeeRepository.findById(actor.getId()).orElse(null);
        String requesterName = requester != null ? requester.getFullName() : "A colleague";
        String typeLabel = TYPE_WFH.equals(type) ? "Work From Home" : "Partial Day";

        // Action-needed notification to whoever can actually approve this: the resolved approver
        // (reporting manager, or a manually-picked eligible approver) plus every active HR Admin
        // — mirrors RegularizationService.submit's notifyRecipients pattern. Deliberately
        // HR_ADMIN only, not findAdminUserIds — Super Admin already has blanket queue visibility
        // (see listPendingForApprover) so isn't separately paged on every submission.
        Set<UUID> approvalRecipients = new LinkedHashSet<>();
        if (entity.getAssignedApproverId() != null) approvalRecipients.add(entity.getAssignedApproverId());
        Set<UUID> hrAdminIds = new LinkedHashSet<>(userRepository.findActiveHrAdminUserIds());
        approvalRecipients.addAll(hrAdminIds);
        for (UUID recipientId : approvalRecipients) {
            if (overLimit && hrAdminIds.contains(recipientId)) {
                // WFH-01: an over-limit request is flagged to HR, with the employee's reason.
                notificationService.send(recipientId, "ATTENDANCE",
                        "Work From Home over limit",
                        requesterName + " requested Work From Home for " + req.getRequestDate() + " over the policy limit. Reason: "
                                + overLimitJustification + (autoApproved ? " (approved automatically)." : "."),
                        "/approvals?type=" + type);
            } else if (anchorDay) {
                notificationService.send(recipientId, "ATTENDANCE",
                        "Work From Home on an office day",
                        requesterName + " asked for Work From Home on " + req.getRequestDate() + ", an office day for their team. Reason: "
                                + anchorReason + ".",
                        "/approvals?type=" + type);
            } else if (autoApproved) {
                notificationService.send(recipientId, "ATTENDANCE_REQUEST_AUTO_APPROVED",
                        "Work From Home approved automatically",
                        requesterName + "'s Work From Home request for " + req.getRequestDate() + " was approved by the policy.",
                        "/approvals?type=" + type);
            } else {
                notificationService.send(recipientId, "ATTENDANCE",
                        "Attendance Request Submitted",
                        requesterName + " has submitted a " + typeLabel + " request for " + req.getRequestDate() + ".",
                        "/approvals?type=" + type);
            }
        }
        if (autoApproved) {
            notificationService.send(actor.getId(), "ATTENDANCE_REQUEST_APPROVED",
                    "Attendance Request Approved",
                    "Your Work From Home request for " + req.getRequestDate() + " was approved automatically.",
                    "/my-requests?type=" + type);
        }

        // Separate, purely informational "FYI" to whichever colleague the employee optionally
        // chose to notify — distinct from the approval-recipients block above, and independent
        // of whether that colleague has any role in reviewing the request.
        if (notifyUserId != null) {
            notificationService.send(notifyUserId, "ATTENDANCE",
                    "Attendance request submitted",
                    requesterName + " submitted a " + typeLabel
                            + " request for " + req.getRequestDate() + " and wanted you to know.",
                    "/attendance");
        }
        return toResponse(entity);
    }

    private String normalizeType(String requestType) {
        String type = requestType == null ? "" : requestType.trim().toUpperCase();
        if (!TYPE_WFH.equals(type) && !TYPE_PARTIAL_DAY.equals(type)) {
            throw new IllegalArgumentException("requestType must be WFH or PARTIAL_DAY");
        }
        return type;
    }

    /**
     * PARTIAL_DAY: LATE_ARRIVE | INTERVENING_TIMEOFF | LEAVING_EARLY, required. WFH: FULL_DAY |
     * FIRST_HALF | SECOND_HALF, defaulting to FULL_DAY when omitted (a plain single/multi-day
     * request with no half-day split).
     */
    private String resolvePartialDayMode(String type, String partialDayMode) {
        String mode = partialDayMode == null ? "" : partialDayMode.trim().toUpperCase();
        if (TYPE_WFH.equals(type)) {
            if (mode.isEmpty()) return "FULL_DAY";
            if (!WFH_DAY_MODES.contains(mode)) {
                throw new IllegalArgumentException("partialDayMode must be one of " + WFH_DAY_MODES + " for WFH");
            }
            return mode;
        }
        if (!PARTIAL_DAY_MODES.contains(mode)) {
            throw new IllegalArgumentException("partialDayMode must be one of " + PARTIAL_DAY_MODES);
        }
        return mode;
    }

    /** FULL_DAY -> 1.00, FIRST_HALF/SECOND_HALF -> 0.50 — null for PARTIAL_DAY (uses partialDayHours instead). */
    private BigDecimal resolveWfhDayFraction(String type, String wfhMode) {
        if (!TYPE_WFH.equals(type)) return null;
        return "FULL_DAY".equals(wfhMode) ? WFH_FULL_DAY : WFH_HALF_DAY;
    }

    private UUID resolveNotifyUser(UUID notifyUserId) {
        if (notifyUserId == null) return null;
        if (!userRepository.existsById(notifyUserId)) {
            throw new IllegalArgumentException("Selected employee to notify was not found");
        }
        return notifyUserId;
    }

    /** For the "View Available Balance" line: hours already committed this month vs. the cap. */
    @Transactional(readOnly = true)
    public PartialDayBalance getPartialDayBalance(String actorEmail, LocalDate forDate) {
        User actor = requireActor(actorEmail);
        BigDecimal used = partialDayHoursUsedInMonth(actor.getId(), forDate);
        WfhPolicy policy = wfhPolicyService.effectivePolicyFor(actor.getId(), forDate);
        Integer limitMinutes = policy.getPartialDayMonthlyMinutes();
        // A null limit is unlimited: no limit and no remaining figure.
        BigDecimal limit = limitMinutes == null ? null : BigDecimal.valueOf(limitMinutes).divide(BigDecimal.valueOf(60), 4, java.math.RoundingMode.HALF_UP);
        BigDecimal remaining = limit == null ? null : limit.subtract(used).max(BigDecimal.ZERO);
        return new PartialDayBalance(used, limit, remaining, List.copyOf(policy.partialDayModes()), policy.getPartialDayNoticeDays());
    }

    /** limitHours and remainingHours are null when the policy has no monthly cap. */
    public record PartialDayBalance(BigDecimal usedHours, BigDecimal limitHours, BigDecimal remainingHours,
                                    List<String> allowedModes, int noticeDays) {
        public PartialDayBalance(BigDecimal usedHours, BigDecimal limitHours, BigDecimal remainingHours) {
            this(usedHours, limitHours, remainingHours, List.of("LATE_ARRIVE", "INTERVENING_TIMEOFF", "LEAVING_EARLY"), 0);
        }
    }

    private static long toMinutes(BigDecimal hours) {
        return hours.multiply(BigDecimal.valueOf(60)).setScale(0, java.math.RoundingMode.HALF_UP).longValue();
    }

    private static String partialDayModeLabel(String mode) {
        return switch (mode) {
            case "LATE_ARRIVE" -> "Late Arrival";
            case "INTERVENING_TIMEOFF" -> "Intervening Time-off";
            case "LEAVING_EARLY" -> "Leaving Early";
            default -> mode;
        };
    }

    private static String partialDayModeLabels(WfhPolicy policy) {
        return policy.partialDayModes().stream().map(AttendanceRequestService::partialDayModeLabel)
                .collect(java.util.stream.Collectors.joining(", "));
    }

    /** WFH's remaining-balance line — days used this month vs. the enforced monthly cap. */
    @Transactional(readOnly = true)
    public WfhBalance getWfhBalance(String actorEmail, LocalDate forDate) {
        User actor = requireActor(actorEmail);
        BigDecimal used = wfhDaysUsedInMonth(actor.getId(), forDate);
        BigDecimal limit = wfhPolicyService.effectivePolicyFor(actor.getId(), forDate).getLimitPerMonth();
        return new WfhBalance(used, limit, remaining(limit, used));
    }

    /** limitDays and remainingDays are null when the policy leaves the monthly limit blank (unlimited). */
    public record WfhBalance(BigDecimal usedDays, BigDecimal limitDays, BigDecimal remainingDays) {}

    private static BigDecimal remaining(BigDecimal limit, BigDecimal used) {
        return limit == null ? null : limit.subtract(used).max(BigDecimal.ZERO);
    }

    /**
     * WFH-01: the employee's effective Work From Home policy, with how much of each limit they have used
     * around the date, and the earliest dates the notice and back-dating rules allow.
     */
    @Transactional(readOnly = true)
    public WfhPolicyForEmployeeResponse getWfhPolicyForEmployee(String actorEmail, LocalDate forDate) {
        User actor = requireActor(actorEmail);
        // WFH-02: the policy in effect on the date asked about, not whichever is current today.
        WfhPolicyResolver.Resolution resolution = wfhPolicyService.resolutionFor(actor.getId(), forDate);
        WfhPolicy policy = resolution.policy();
        WfhRequestRules.Usage used = wfhRequestRules.usage(actor.getId(), forDate);
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProps.getZone()));
        Employee employee = employeeRepository.findById(actor.getId()).orElse(null);
        return WfhPolicyForEmployeeResponse.builder()
                .policy(WfhPolicyService.toDto(policy))
                .source(resolution.source())
                .ruleName(resolution.ruleName())
                .earliestDate(wfhRequestRules.earliestDate(employee, policy, today))
                .earliestBackDate(policy.getBackDatedDays() > 0 ? today.minusDays(policy.getBackDatedDays()) : null)
                .usedThisWeek(used.week()).usedThisMonth(used.month()).usedThisYear(used.year())
                .remainingThisWeek(remaining(policy.getLimitPerWeek(), used.week()))
                .remainingThisMonth(remaining(policy.getLimitPerMonth(), used.month()))
                .remainingThisYear(remaining(policy.getLimitPerYear(), used.year()))
                .build();
    }

    /**
     * Sum of wfhDayFraction across every non-rejected WFH request the employee has for the
     * calendar month requestDate falls in — PENDING counts too, same reasoning as
     * partialDayHoursUsedInMonth (and this one backs a hard cap, so it must never undercount).
     */
    private BigDecimal wfhDaysUsedInMonth(UUID employeeUserId, LocalDate requestDate) {
        LocalDate monthStart = requestDate.withDayOfMonth(1);
        LocalDate monthEnd = requestDate.withDayOfMonth(requestDate.lengthOfMonth());
        return requestRepository
                .findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(employeeUserId, TYPE_WFH, monthStart, monthEnd)
                .stream()
                .filter(r -> isLive(r.getStatus()))
                .map(AttendanceRequest::getWfhDayFraction)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * Validates the structural shape only (must be present and positive) — the monthly cap
     * (PARTIAL_DAY_MONTHLY_LIMIT_HOURS) is a separate hard check in submit(), since it needs the
     * employee's other requests this month to evaluate, not just this one field.
     */
    private BigDecimal resolvePartialDayHours(String type, BigDecimal partialDayHours) {
        if (TYPE_WFH.equals(type)) {
            return null;
        }
        if (partialDayHours == null || partialDayHours.signum() <= 0) {
            throw new IllegalArgumentException("Partial day hours must be greater than zero");
        }
        return partialDayHours;
    }

    /**
     * Sum of partialDayHours across every non-rejected Partial Day request the employee has for
     * the calendar month requestDate falls in — PENDING requests count too (not just APPROVED),
     * since otherwise several simultaneously-pending requests could individually pass this check
     * and later all be approved past the monthly cap.
     */
    private BigDecimal partialDayHoursUsedInMonth(UUID employeeUserId, LocalDate requestDate) {
        LocalDate monthStart = requestDate.withDayOfMonth(1);
        LocalDate monthEnd = requestDate.withDayOfMonth(requestDate.lengthOfMonth());
        return requestRepository
                .findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(employeeUserId, TYPE_PARTIAL_DAY, monthStart, monthEnd)
                .stream()
                .filter(r -> isLive(r.getStatus()))
                .map(AttendanceRequest::getPartialDayHours)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Transactional(readOnly = true)
    public List<AttendanceRequestResponse> listMine(String actorEmail) {
        User actor = requireActor(actorEmail);
        return toResponseList(requestRepository.findByEmployeeUserIdOrderByCreatedAtDesc(actor.getId()));
    }

    /**
     * Approved WFH requests in [from, to] for the caller's current direct reports — backs My
     * Team's "WFH / On duty" card and calendar, which must reflect actual approved requests
     * rather than the employee's profile work mode (a HYBRID employee who came in is not WFH).
     */
    @Transactional(readOnly = true)
    public List<AttendanceRequestResponse> listTeamApprovedWfh(String actorEmail, LocalDate from, LocalDate to) {
        User actor = requireActor(actorEmail);
        return approvedWfhFor(historyRepository.findCurrentDirectReportIds(actor.getId()), from, to);
    }

    /** Same as {@link #listTeamApprovedWfh}, scoped to the caller's peers (same manager, caller
     * included) — My Team: Peers view. Empty if the caller has no manager. */
    @Transactional(readOnly = true)
    public List<AttendanceRequestResponse> listPeerApprovedWfh(String actorEmail, LocalDate from, LocalDate to) {
        User actor = requireActor(actorEmail);
        if (historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(actor.getId()).isEmpty()) {
            return List.of();
        }
        return approvedWfhFor(historyRepository.findCurrentPeerIds(actor.getId()), from, to);
    }

    /** Approved WFH requests in [from, to] across the whole organisation. Unscoped - callers gate it to HR/Super Admin. */
    @Transactional(readOnly = true)
    public List<AttendanceRequestResponse> listOrgApprovedWfh(LocalDate from, LocalDate to) {
        return toResponseList(requestRepository.findByRequestTypeAndStatusAndRequestDateBetween(
                TYPE_WFH, STATUS_APPROVED, from, to));
    }

    private List<AttendanceRequestResponse> approvedWfhFor(List<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return List.of();
        return toResponseList(requestRepository.findByEmployeeUserIdInAndRequestTypeAndStatusAndRequestDateBetween(
                employeeIds, TYPE_WFH, STATUS_APPROVED, from, to));
    }

    /** Manager sees only requests assigned to them; APPROVE_ALL holders (HR/Super Admin) see all pending requests. */
    @Transactional(readOnly = true)
    public List<AttendanceRequestResponse> listPendingForApprover(String actorEmail) {
        User actor = requireActor(actorEmail);
        List<AttendanceRequest> pending = requestRepository.findByStatus(STATUS_PENDING);

        if (effectivePermissionService.hasAuthority(actor, APPROVE_ALL)) {
            return toResponseList(pending);
        }
        return toResponseList(pending.stream()
                .filter(r -> actor.getId().equals(r.getAssignedApproverId()))
                .toList());
    }

    @Transactional
    public AttendanceRequestResponse approve(UUID requestId, String comment, String actorEmail) {
        User actor = requireActor(actorEmail);
        AttendanceRequest req = requirePending(requestId);
        assertCanReview(req, actor);
        java.util.Map<String, Object> revertBefore = com.nforce.onehr.service.revert.RevertSnapshots.decision(req);

        req.setStatus(STATUS_APPROVED);
        req.setReviewedBy(actor.getId());
        req.setReviewedAt(LocalDateTime.now());
        req.setReviewComment(comment);
        requestRepository.save(req);

        List<String> reversedPenaltyIds = List.of();
        if ("PARTIAL_DAY".equals(req.getRequestType()) && "LEAVING_EARLY".equals(req.getPartialDayMode())) {
            java.util.Set<UUID> activePenalties = penaltyReversals.active(req.getEmployeeUserId(), req.getRequestDate(), req.getRequestDate());
            // PN-05 AC4: this day is now exempt from the Early Going rule. The engine re-decides from
            // current data (it sees the approved request), so only a penalty that no longer holds is reversed.
            exceptionService.reevaluateAndReverseIfInvalid(req.getEmployeeUserId(), req.getRequestDate(),
                    ExceptionService.PARTIAL_DAY_REEVALUATION_TYPES, actor.getId(),
                    "Partial Day (leaving early) request approved", "ATTENDANCE_PENALTY_REVERSED");
            reversedPenaltyIds = penaltyReversals.reversedSince(activePenalties);
        }
        journalDecision(req, actor, revertBefore, reversedPenaltyIds);

        auditService.log(actor.getId(), "ATTENDANCE_REQUEST_APPROVED", req.getEmployeeUserId());
        notificationService.send(req.getEmployeeUserId(), "ATTENDANCE_REQUEST_APPROVED",
                "Attendance Request Approved",
                "Your " + (TYPE_WFH.equals(req.getRequestType()) ? "Work From Home" : "Partial Day")
                        + " request for " + req.getRequestDate() + " has been approved by " + employeeName(actor.getId()) + ".",
                "/my-requests?type=" + req.getRequestType());
        return toResponse(req);
    }

    @Transactional
    public AttendanceRequestResponse reject(UUID requestId, String comment, String actorEmail) {
        User actor = requireActor(actorEmail);
        AttendanceRequest req = requirePending(requestId);
        assertCanReview(req, actor);
        java.util.Map<String, Object> revertBefore = com.nforce.onehr.service.revert.RevertSnapshots.decision(req);

        req.setStatus(STATUS_REJECTED);
        req.setReviewedBy(actor.getId());
        req.setReviewedAt(LocalDateTime.now());
        req.setReviewComment(comment);
        requestRepository.save(req);

        String after = auditSnapshot.toJson(Map.of("status", STATUS_REJECTED, "reviewComment", comment != null ? comment : ""));
        auditService.log(actor.getId(), "ATTENDANCE_REQUEST_REJECTED", req.getEmployeeUserId(), null, after);
        journalDecision(req, actor, revertBefore, List.of());
        notificationService.send(req.getEmployeeUserId(), "ATTENDANCE_REQUEST_REJECTED",
                "Attendance Request Rejected",
                "Your " + (TYPE_WFH.equals(req.getRequestType()) ? "Work From Home" : "Partial Day")
                        + " request for " + req.getRequestDate() + " has been rejected by " + employeeName(actor.getId())
                        + (comment != null && !comment.isBlank() ? ". Reason: " + comment.trim() : "."),
                "/my-requests?type=" + req.getRequestType());
        return toResponse(req);
    }

    // ---------------------------------------------------------------- WFH-04: withdraw / cancel

    /**
     * Takes a WFH or Partial Day request back.
     * <ul>
     *   <li>Pending, owner: withdrawn at once (WITHDRAWN), the approver is told.</li>
     *   <li>Approved and the date is today or later, owner: cancelled (CANCELLED), the manager is told.</li>
     *   <li>The date has passed: only HR ({@code attendance_requests:APPROVE:ALL}), with a reason.</li>
     *   <li>HR can also cancel someone else's request before its date, with a reason.</li>
     * </ul>
     * A withdrawn or cancelled request no longer counts in the quota ({@link #isLive}), so the balance is restored.
     */
    @Transactional
    public AttendanceRequestResponse cancel(UUID requestId, String reason, String actorEmail) {
        User actor = requireActor(actorEmail);
        AttendanceRequest req = requestRepository.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
        if (!STATUS_PENDING.equals(req.getStatus()) && !STATUS_APPROVED.equals(req.getStatus())) {
            throw new IllegalArgumentException("Only a pending or approved request can be withdrawn or cancelled. This one is "
                    + req.getStatus().toLowerCase(java.util.Locale.ROOT) + ".");
        }
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProps.getZone()));
        boolean owner = actor.getId().equals(req.getEmployeeUserId());
        boolean hr = effectivePermissionService.hasAuthority(actor, APPROVE_ALL);
        boolean past = req.getRequestDate().isBefore(today);
        String cleanReason = reason == null ? "" : reason.trim();

        if (past) {
            if (!hr) {
                throw new IllegalArgumentException(
                        "This request is for a date that has passed. Only HR can cancel it; please contact HR.");
            }
            if (cleanReason.isEmpty()) {
                throw new IllegalArgumentException("Add a reason to cancel a request for a past date.");
            }
        } else if (!owner) {
            if (!hr) {
                throw new IllegalArgumentException("You can only withdraw or cancel your own request.");
            }
            if (cleanReason.isEmpty()) {
                throw new IllegalArgumentException("Add a reason to cancel someone else's request.");
            }
        }

        boolean wasPending = STATUS_PENDING.equals(req.getStatus());
        req.setStatusBeforeCancel(req.getStatus());
        req.setStatus(wasPending ? STATUS_WITHDRAWN : STATUS_CANCELLED);
        req.setCancelledBy(actor.getId());
        req.setCancelledAt(LocalDateTime.now());
        req.setCancelReason(cleanReason.isEmpty() ? null : cleanReason);
        requestRepository.save(req);

        String action = wasPending ? "ATTENDANCE_REQUEST_WITHDRAWN" : "ATTENDANCE_REQUEST_CANCELLED";
        String before = auditSnapshot.toJson(Map.of("status", req.getStatusBeforeCancel(), "requestDate", req.getRequestDate().toString(),
                "requestType", req.getRequestType()));
        String after = auditSnapshot.toJson(Map.of("status", req.getStatus(), "cancelReason", cleanReason,
                "cancelledByHr", !owner));
        auditService.log(actor.getId(), action, req.getEmployeeUserId(), before, after);
        notifyCancelled(actor, req, owner, wasPending, cleanReason);
        return toResponse(req);
    }

    /** The approver (the manager for an approved one) hears about it; so does the person asked to be told; HR's act reaches the employee. */
    private void notifyCancelled(User actor, AttendanceRequest req, boolean byOwner, boolean wasPending, String reason) {
        String typeLabel = TYPE_WFH.equals(req.getRequestType()) ? "Work From Home" : "Partial Day";
        String verb = wasPending ? "withdrawn" : "cancelled";
        String who = byOwner ? employeeName(req.getEmployeeUserId()) : employeeName(actor.getId()) + " (HR)";
        String type = wasPending ? "ATTENDANCE_REQUEST_WITHDRAWN" : "ATTENDANCE_REQUEST_CANCELLED";
        String title = "Attendance Request " + (wasPending ? "Withdrawn" : "Cancelled");
        String suffix = reason.isEmpty() ? "." : ". Reason: " + reason;

        Set<UUID> recipients = new LinkedHashSet<>();
        UUID manager = req.getAssignedApproverId() != null ? req.getAssignedApproverId()
                : historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(req.getEmployeeUserId())
                        .map(EmployeeManagerHistory::getManagerUserId).orElse(null);
        if (manager != null) recipients.add(manager);
        if (!wasPending && req.getNotifyUserId() != null) recipients.add(req.getNotifyUserId());
        recipients.remove(actor.getId());
        for (UUID to : recipients) {
            notificationService.send(to, type, title,
                    typeLabel + " request of " + employeeName(req.getEmployeeUserId()) + " for " + req.getRequestDate()
                            + " was " + verb + " by " + who + suffix,
                    "/approvals");
        }
        if (!byOwner) {
            notificationService.send(req.getEmployeeUserId(), type, title,
                    "Your " + typeLabel + " request for " + req.getRequestDate() + " was cancelled by HR" + suffix,
                    "/my-requests?type=" + req.getRequestType());
        }
    }

    /**
     * Withdrawn and cancelled requests the caller can see in the Approval Center (last 60 days): an approver sees the ones
     * assigned to them, HR sees all. HR also gets the approved requests that can still be cancelled (a past date needs HR).
     */
    @Transactional(readOnly = true)
    public WfhCancelActivity cancelActivity(String actorEmail) {
        User actor = requireActor(actorEmail);
        boolean hr = effectivePermissionService.hasAuthority(actor, APPROVE_ALL);
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProps.getZone()));
        LocalDateTime since = LocalDateTime.now().minusDays(60);
        List<AttendanceRequest> cancelled = new ArrayList<>();
        cancelled.addAll(requestRepository.findByStatusAndCancelledAtAfter(STATUS_WITHDRAWN, since));
        cancelled.addAll(requestRepository.findByStatusAndCancelledAtAfter(STATUS_CANCELLED, since));
        cancelled = cancelled.stream()
                .filter(r -> hr || actor.getId().equals(r.getAssignedApproverId()))
                .sorted(java.util.Comparator.comparing(AttendanceRequest::getCancelledAt).reversed())
                .toList();
        List<AttendanceRequest> cancellable = hr
                ? requestRepository.findByRequestDateGreaterThanEqualAndStatus(today.minusDays(60), STATUS_APPROVED).stream()
                        .sorted(java.util.Comparator.comparing(AttendanceRequest::getRequestDate).reversed()).toList()
                : List.<AttendanceRequest>of();
        return new WfhCancelActivity(toResponseList(cancelled), toResponseList(cancellable), hr);
    }

    /** WFH-05: what the employee is told when a WFH request lands on an office day and has no reason. */
    private static String anchorMessage(String dayNames) {
        return (dayNames == null ? "This date is an office day for your team" : "Your team is in the office on " + dayNames)
                + ". Add a reason to request Work From Home on it; your approver will see it flagged.";
    }

    private static String cancelActionFor(AttendanceRequest req, LocalDate today) {
        boolean pending = STATUS_PENDING.equals(req.getStatus());
        if (!pending && !STATUS_APPROVED.equals(req.getStatus())) return null;
        if (req.getRequestDate().isBefore(today)) return "HR_ONLY";
        return pending ? "WITHDRAW" : "CANCEL";
    }

    public record WfhCancelActivity(List<AttendanceRequestResponse> cancelled, List<AttendanceRequestResponse> cancellable, boolean canCancelPast) {}

    // ---------------------------------------------------------------- WFH-03: a date range as one request

    private static final DateTimeFormatter RANGE_DAY = DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH);

    /** What a range would do, without saving anything: the working days, the skipped dates, and any rule it would break. */
    @Transactional(readOnly = true)
    public WfhRangeDtos.Preview previewWfhRange(WfhRangeDtos.RangeRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        try {
            WfhRequestRules.RangePlan plan = planRange(actor, req);
            Employee me = employeeRepository.findById(actor.getId()).orElse(null);
            List<LocalDate> anchors = wfhAnchorService.anchorDatesOf(me, plan.days().stream().map(WfhRequestRules.PlannedDay::date).toList());
            return new WfhRangeDtos.Preview(
                    plan.days().stream().map(d -> new WfhRangeDtos.Day(d.date(), d.mode(), d.fraction())).toList(),
                    plan.skipped(), plan.totalDays(), null, plan.overLimit(), plan.overLimitReasons(), plan.overLimit(),
                    plan.autoApproved() && anchors.isEmpty(), anchors, anchors.isEmpty() ? null : wfhAnchorService.anchorDayNames(me));
        } catch (IllegalArgumentException e) {
            return new WfhRangeDtos.Preview(List.of(), List.of(), BigDecimal.ZERO, e.getMessage(), false, List.of(), false, false);
        }
    }

    /**
     * One Work From Home request for a date range. The working days are worked out, the policy is checked across
     * all of them, and then every day is saved together (one row per date, sharing a group id) or none is: a
     * request that would break a limit never leaves half its days behind.
     */
    @Transactional
    public WfhRangeDtos.Result submitWfhRange(WfhRangeDtos.RangeRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        WfhRequestRules.RangePlan plan = planRange(actor, req);
        String justification = null;
        if (plan.overLimit()) {
            // The policy lets an over-limit request through only with a reason, and flags it to HR.
            justification = req.overLimitJustification() == null ? "" : req.overLimitJustification().trim();
            if (justification.isEmpty()) {
                throw new IllegalArgumentException("This request goes over your Work From Home limit ("
                        + String.join("; ", plan.overLimitReasons()) + "). Add a justification to submit it; HR will be notified.");
            }
        }
        // WFH-05: office (anchor) days in the range need a reason and are flagged to the approver.
        Employee me = employeeRepository.findById(actor.getId()).orElse(null);
        Set<LocalDate> anchors = new java.util.HashSet<>(wfhAnchorService.anchorDatesOf(me,
                plan.days().stream().map(WfhRequestRules.PlannedDay::date).toList()));
        String anchorReason = null;
        if (!anchors.isEmpty()) {
            anchorReason = req.anchorExceptionReason() == null ? "" : req.anchorExceptionReason().trim();
            if (anchorReason.isEmpty()) {
                throw new IllegalArgumentException(anchorMessage(wfhAnchorService.anchorDayNames(me)));
            }
        }
        UUID notifyUserId = resolveNotifyUser(req.notifyUserId());
        UUID approverId = resolveAssignedApprover(actor.getId(), req.managerUserId());
        UUID groupId = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now();

        List<AttendanceRequest> saved = new ArrayList<>();
        for (WfhRequestRules.PlannedDay day : plan.days()) {
            AttendanceRequest entity = AttendanceRequest.builder()
                    .employeeUserId(actor.getId()).assignedApproverId(approverId)
                    .requestType(TYPE_WFH).requestDate(day.date()).partialDayMode(day.mode()).wfhDayFraction(day.fraction())
                    .notifyUserId(notifyUserId).reason(req.reason().trim()).status(STATUS_PENDING)
                    .requestGroupId(groupId).build();
            if (plan.overLimit()) {
                entity.setWfhOverLimit(true);
                entity.setWfhOverLimitJustification(justification);
            }
            if (anchors.contains(day.date())) {
                entity.setAnchorDay(true);
                entity.setAnchorExceptionReason(anchorReason);
            }
            if (plan.autoApproved() && !anchors.contains(day.date())) {
                entity.setStatus(STATUS_APPROVED);
                entity.setAutoApproved(true);
                entity.setReviewedAt(now);
                entity.setReviewComment("Approved automatically by the Work From Home policy");
            }
            saved.add(requestRepository.save(entity));
            auditService.log(actor.getId(), "ATTENDANCE_REQUEST_SUBMITTED", entity.getId());
        }
        notifyRangeSubmitted(actor, saved, plan, approverId, notifyUserId, justification, anchorReason);
        return new WfhRangeDtos.Result(groupId, toResponseList(saved), plan.skipped(), plan.autoApproved() && anchors.isEmpty());
    }

    /**
     * The manager's decision on a range: the days listed are approved and the other pending days rejected, so a
     * manager can approve all of a week or only some of it. Every day keeps its own row and status, so the team
     * calendar shows exactly the approved dates.
     */
    @Transactional
    public WfhRangeDtos.DecisionResult decideWfhRange(UUID groupId, WfhRangeDtos.Decision decision, String actorEmail) {
        User actor = requireActor(actorEmail);
        List<AttendanceRequest> pending = requestRepository.findByRequestGroupId(groupId).stream()
                .filter(r -> STATUS_PENDING.equals(r.getStatus()))
                .sorted(java.util.Comparator.comparing(AttendanceRequest::getRequestDate))
                .toList();
        if (pending.isEmpty()) {
            throw new IllegalArgumentException("There are no pending days left on this request");
        }
        assertCanReview(pending.get(0), actor);

        Set<UUID> approvedIds = new java.util.HashSet<>(decision.approvedRequestIds());
        Set<UUID> pendingIds = pending.stream().map(AttendanceRequest::getId).collect(Collectors.toSet());
        if (!pendingIds.containsAll(approvedIds)) {
            throw new IllegalArgumentException("Some of the chosen days are not pending on this request");
        }
        List<AttendanceRequest> approved = pending.stream().filter(r -> approvedIds.contains(r.getId())).toList();
        List<AttendanceRequest> rejected = pending.stream().filter(r -> !approvedIds.contains(r.getId())).toList();
        String comment = decision.comment() == null ? null : decision.comment().trim();
        if (!rejected.isEmpty() && (comment == null || comment.isEmpty())) {
            throw new IllegalArgumentException("Add a reason for the days that are not approved");
        }

        LocalDateTime now = LocalDateTime.now();
        for (AttendanceRequest r : approved) {
            r.setStatus(STATUS_APPROVED);
            r.setReviewedBy(actor.getId());
            r.setReviewedAt(now);
            r.setReviewComment(comment);
            requestRepository.save(r);
            auditService.log(actor.getId(), "ATTENDANCE_REQUEST_APPROVED", r.getEmployeeUserId());
        }
        for (AttendanceRequest r : rejected) {
            r.setStatus(STATUS_REJECTED);
            r.setReviewedBy(actor.getId());
            r.setReviewedAt(now);
            r.setReviewComment(comment);
            requestRepository.save(r);
            auditService.log(actor.getId(), "ATTENDANCE_REQUEST_REJECTED", r.getEmployeeUserId(), null,
                    auditSnapshot.toJson(Map.of("status", STATUS_REJECTED, "reviewComment", comment)));
        }
        notifyRangeDecided(actor, pending.get(0).getEmployeeUserId(), approved, rejected, comment);
        List<AttendanceRequest> all = new ArrayList<>(approved);
        all.addAll(rejected);
        all.sort(java.util.Comparator.comparing(AttendanceRequest::getRequestDate));
        return new WfhRangeDtos.DecisionResult(groupId, approved.size(), rejected.size(), toResponseList(all));
    }

    private WfhRequestRules.RangePlan planRange(User actor, WfhRangeDtos.RangeRequest req) {
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProps.getZone()));
        Employee employee = employeeRepository.findById(actor.getId()).orElse(null);
        WfhRequestRules.RangePlan plan = wfhRequestRules.planRange(employee, actor.getId(), req.fromDate(), req.toDate(), req.mode(), req.firstDayMode(),
                req.lastDayMode(), today, date -> wfhPolicyService.effectivePolicyFor(actor.getId(), date));
        // WFH-06: a range that touches a blackout date is refused as a whole, naming the dates and the reason.
        rejectBlackoutDates(employee, plan.days().stream().map(WfhRequestRules.PlannedDay::date).toList());
        return plan;
    }

    /** WFH-06: throws when any of the dates is a blackout for the employee. */
    private void rejectBlackoutDates(Employee employee, List<LocalDate> dates) {
        java.util.Map<LocalDate, String> blocked = wfhBlackoutService.blockedDates(employee, dates);
        if (blocked.isEmpty()) return;
        String list = blocked.entrySet().stream().map(e -> e.getKey().format(RANGE_DAY) + " (" + e.getValue() + ")")
                .collect(java.util.stream.Collectors.joining(", "));
        throw new IllegalArgumentException("Work From Home is not allowed on " + list + ". Everyone is expected in the office then.");
    }

    /** "7 Dec 2026", or "7 Dec 2026 to 11 Dec 2026 (5 days)" for several. */
    private static String describeDays(List<LocalDate> dates) {
        if (dates.size() == 1) return dates.get(0).format(RANGE_DAY);
        return dates.get(0).format(RANGE_DAY) + " to " + dates.get(dates.size() - 1).format(RANGE_DAY) + " (" + dates.size() + " days)";
    }

    private void notifyRangeSubmitted(User actor, List<AttendanceRequest> saved, WfhRequestRules.RangePlan plan, UUID approverId,
                                      UUID notifyUserId, String justification, String anchorReason) {
        Employee requester = employeeRepository.findById(actor.getId()).orElse(null);
        String name = requester != null ? requester.getFullName() : "A colleague";
        String when = describeDays(saved.stream().map(AttendanceRequest::getRequestDate).sorted().toList());
        boolean overLimit = plan.overLimit();
        boolean anchor = anchorReason != null;
        boolean auto = plan.autoApproved() && !anchor;
        Set<UUID> recipients = new LinkedHashSet<>();
        if (approverId != null) recipients.add(approverId);
        Set<UUID> hrAdminIds = new LinkedHashSet<>(userRepository.findActiveHrAdminUserIds());
        recipients.addAll(hrAdminIds);
        for (UUID recipient : recipients) {
            if (overLimit && hrAdminIds.contains(recipient)) {
                notificationService.send(recipient, "ATTENDANCE", "Work From Home over limit",
                        name + " requested Work From Home for " + when + " over the policy limit. Reason: " + justification
                                + (auto ? " (approved automatically)." : "."), "/approvals?type=" + TYPE_WFH);
            } else if (anchor) {
                notificationService.send(recipient, "ATTENDANCE", "Work From Home on an office day",
                        name + " asked for Work From Home for " + when + ", which includes an office day for their team. Reason: "
                                + anchorReason + ".", "/approvals?type=" + TYPE_WFH);
            } else if (auto) {
                notificationService.send(recipient, "ATTENDANCE_REQUEST_AUTO_APPROVED", "Work From Home approved automatically",
                        name + "'s Work From Home request for " + when + " was approved by the policy.", "/approvals?type=" + TYPE_WFH);
            } else {
                notificationService.send(recipient, "ATTENDANCE", "Attendance Request Submitted",
                        name + " has submitted a Work From Home request for " + when + ".", "/approvals?type=" + TYPE_WFH);
            }
        }
        if (auto) {
            notificationService.send(actor.getId(), "ATTENDANCE_REQUEST_APPROVED", "Attendance Request Approved",
                    "Your Work From Home request for " + when + " was approved automatically.", "/my-requests?type=" + TYPE_WFH);
        }
        if (notifyUserId != null) {
            notificationService.send(notifyUserId, "ATTENDANCE", "Attendance request submitted",
                    name + " submitted a Work From Home request for " + when + " and wanted you to know.", "/attendance");
        }
    }

    private void notifyRangeDecided(User actor, UUID employeeUserId, List<AttendanceRequest> approved, List<AttendanceRequest> rejected, String comment) {
        List<LocalDate> approvedDates = approved.stream().map(AttendanceRequest::getRequestDate).sorted().toList();
        List<LocalDate> rejectedDates = rejected.stream().map(AttendanceRequest::getRequestDate).sorted().toList();
        String by = employeeName(actor.getId());
        String reason = comment != null && !comment.isBlank() ? " Reason: " + comment + "." : "";
        if (rejected.isEmpty()) {
            notificationService.send(employeeUserId, "ATTENDANCE_REQUEST_APPROVED", "Attendance Request Approved",
                    "Your Work From Home request for " + describeDays(approvedDates) + " has been approved by " + by + ".",
                    "/my-requests?type=" + TYPE_WFH);
        } else if (approved.isEmpty()) {
            notificationService.send(employeeUserId, "ATTENDANCE_REQUEST_REJECTED", "Attendance Request Rejected",
                    "Your Work From Home request for " + describeDays(rejectedDates) + " has been rejected by " + by + "." + reason,
                    "/my-requests?type=" + TYPE_WFH);
        } else {
            notificationService.send(employeeUserId, "ATTENDANCE_REQUEST_APPROVED", "Attendance Request Partly Approved",
                    by + " approved " + approved.size() + " of " + (approved.size() + rejected.size()) + " days of your Work From Home request. Approved: "
                            + approvedDates.stream().map(d -> d.format(RANGE_DAY)).collect(Collectors.joining(", "))
                            + ". Not approved: " + rejectedDates.stream().map(d -> d.format(RANGE_DAY)).collect(Collectors.joining(", ")) + "." + reason,
                    "/my-requests?type=" + TYPE_WFH);
        }
    }

    // ---------------------------------------------------------------- internals

    /** Selected approver (validated as an eligible approver) else the employee's current manager. */
    private UUID resolveAssignedApprover(UUID employeeId, UUID managerUserId) {
        if (managerUserId != null) {
            if (managerUserId.equals(employeeId)) {
                throw new IllegalArgumentException("You cannot select yourself as your approver");
            }
            User candidate = userRepository.findById(managerUserId)
                    .orElseThrow(() -> new IllegalArgumentException("Selected manager not found"));
            // Super Admin's own grant deliberately doesn't count (same as RegularizationService's
            // ELIGIBLE_APPROVER_ROLES) — they already review everything via APPROVE_ALL, so aren't
            // offered as an explicit "Assign To" target. Any other role granting TEAM is: Manager
            // and HR Admin exactly as before, plus custom roles.
            List<Role> nonSuperAdminRoles = candidate.getRoles().stream()
                    .filter(r -> !"SUPER_ADMIN".equals(r.getCode()))
                    .toList();
            boolean eligible = effectivePermissionService.coverage(nonSuperAdminRoles).contains(APPROVE_TEAM);
            if (!eligible) {
                throw new IllegalArgumentException("Selected user is not an eligible approver");
            }
            return candidate.getId();
        }
        return historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)
                .map(EmployeeManagerHistory::getManagerUserId)
                .orElse(null);
    }

    private AttendanceRequest requirePending(UUID requestId) {
        AttendanceRequest req = requestRepository.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
        if (!STATUS_PENDING.equals(req.getStatus())) {
            throw new IllegalArgumentException("Only pending requests can be reviewed");
        }
        return req;
    }

    private void assertCanReview(AttendanceRequest req, User actor) {
        ApprovalGuards.assertCanDecide(actor, effectivePermissionService.coverageOf(actor), "attendance_requests",
                req.getEmployeeUserId(), req.getAssignedApproverId(),
                () -> isCurrentManagerOf(actor.getId(), req.getEmployeeUserId()),
                "attendance request", "You are not authorized to review this request");
    }

    private boolean isCurrentManagerOf(UUID managerCandidateId, UUID employeeUserId) {
        return historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeUserId)
                .map(EmployeeManagerHistory::getManagerUserId)
                .map(managerCandidateId::equals)
                .orElse(false);
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    /** HR Revert: a WFH / Partial Day decision can be recalled to Pending (approvals:REVERT); not redoable. */
    private void journalDecision(AttendanceRequest req, User actor, java.util.Map<String, Object> before, List<String> reversedPenaltyIds) {
        String kind = TYPE_WFH.equals(req.getRequestType()) ? "Work From Home" : "Partial Day";
        revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("approvals", "ATTENDANCE_REQUEST_DECISION", "ATTENDANCE_REQUEST", req.getId())
                .subject(req.getEmployeeUserId()).actor(actor.getId())
                .summary(kind + " request for " + req.getRequestDate() + " " + req.getStatus().toLowerCase(java.util.Locale.ROOT)
                        + " for " + employeeName(req.getEmployeeUserId()))
                .before(before).after(com.nforce.onehr.service.revert.RevertSnapshots.decision(req))
                .sideEffects(reversedPenaltyIds.isEmpty() ? null : java.util.Map.of("reversedPenaltyIds", reversedPenaltyIds)));
    }

    private String employeeName(UUID userId) {
        return employeeRepository.findById(userId).map(Employee::getFullName).orElse("Unknown");
    }

    private AttendanceRequestResponse toResponse(AttendanceRequest req) {
        return toResponseList(List.of(req)).get(0);
    }

    /**
     * Batched equivalent of the old per-row toResponse: collects every distinct user id referenced
     * anywhere in the list (employee, reviewer, assigned approver, notify user) up front, then
     * resolves names/department/email in a handful of bulk queries instead of ~5 findById calls
     * per row. Output fields/values are unchanged.
     */
    private List<AttendanceRequestResponse> toResponseList(List<AttendanceRequest> requests) {
        if (requests.isEmpty()) return List.of();
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProps.getZone()));

        Set<UUID> employeeIds = new LinkedHashSet<>();
        Set<UUID> nameIds = new LinkedHashSet<>();
        for (AttendanceRequest r : requests) {
            employeeIds.add(r.getEmployeeUserId());
            nameIds.add(r.getEmployeeUserId());
            if (r.getReviewedBy() != null) nameIds.add(r.getReviewedBy());
            if (r.getCancelledBy() != null) nameIds.add(r.getCancelledBy());
            if (r.getAssignedApproverId() != null) nameIds.add(r.getAssignedApproverId());
            if (r.getNotifyUserId() != null) nameIds.add(r.getNotifyUserId());
        }

        Map<UUID, String> nameById = employeeRepository.findNamesByUserIds(nameIds).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> (String) row[1]));
        Map<UUID, Employee> employeeById = employeeRepository.findAllByIdWithDepartment(employeeIds).stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e));
        Map<UUID, String> emailById = userRepository.findAllById(employeeIds).stream()
                .collect(Collectors.toMap(User::getId, User::getEmail));

        return requests.stream().map(req -> {
            String employeeName = nameById.getOrDefault(req.getEmployeeUserId(), "Unknown");
            Employee employee = employeeById.get(req.getEmployeeUserId());
            String departmentName = employee != null && employee.getDepartment() != null
                    ? employee.getDepartment().getName() : null;
            String employeeEmail = emailById.getOrDefault(req.getEmployeeUserId(), "");
            String reviewerName = req.getReviewedBy() == null ? null : nameById.get(req.getReviewedBy());
            String assignedApproverName = req.getAssignedApproverId() == null ? null
                    : nameById.get(req.getAssignedApproverId());
            String notifyUserName = req.getNotifyUserId() == null ? null : nameById.get(req.getNotifyUserId());

            return AttendanceRequestResponse.builder()
                    .id(req.getId())
                    .employeeUserId(req.getEmployeeUserId())
                    .employeeName(employeeName)
                    .employeeEmail(employeeEmail)
                    .departmentName(departmentName)
                    .requestType(req.getRequestType())
                    .requestDate(req.getRequestDate())
                    .partialDayHours(req.getPartialDayHours())
                    .partialDayMode(req.getPartialDayMode())
                    .wfhDayFraction(req.getWfhDayFraction())
                    .reason(req.getReason())
                    .status(req.getStatus())
                    .assignedApproverId(req.getAssignedApproverId())
                    .assignedApproverName(assignedApproverName)
                    .notifyUserId(req.getNotifyUserId())
                    .notifyUserName(notifyUserName)
                    .reviewedByName(reviewerName)
                    .reviewedAt(req.getReviewedAt())
                    .reviewComment(req.getReviewComment())
                    .createdAt(req.getCreatedAt())
                    .overLimit(req.isWfhOverLimit())
                    .overLimitJustification(req.getWfhOverLimitJustification())
                    .anchorDay(req.isAnchorDay())
                    .anchorExceptionReason(req.getAnchorExceptionReason())
                    .autoApproved(req.isAutoApproved())
                    .requestGroupId(req.getRequestGroupId())
                    .cancelledByName(req.getCancelledBy() == null ? null : nameById.get(req.getCancelledBy()))
                    .cancelledAt(req.getCancelledAt())
                    .cancelReason(req.getCancelReason())
                    .statusBeforeCancel(req.getStatusBeforeCancel())
                    .cancelAction(cancelActionFor(req, today))
                    .build();
        }).toList();
    }
}
