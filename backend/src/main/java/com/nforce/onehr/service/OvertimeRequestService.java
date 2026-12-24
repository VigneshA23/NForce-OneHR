package com.nforce.onehr.service;

import com.nforce.onehr.dto.attendance.CreateOvertimeRequest;
import com.nforce.onehr.dto.attendance.OvertimeRequestResponse;
import com.nforce.onehr.dto.attendance.OvertimeWindowResponse;
import com.nforce.onehr.entity.CompOffClaim;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.OtSettings;
import com.nforce.onehr.entity.OvertimeRequest;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.CompOffClaimRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.OvertimeRequestRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.ApprovalGuards;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.util.RoleUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Employee-submitted overtime requests. Tracked/visible only — approval never adjusts
 * Attendance.workedMinutes, since there's no shift-end (ONEHR-108 not built) to reconcile
 * overtime against yet.
 *
 * TODO: once ONEHR-108 shift assignment exists, consider surfacing approved overtime minutes
 * in worked-hours reporting.
 *
 * Approver resolution mirrors RegularizationService's two-argument "assign to a chosen approver
 * else fall back to current manager" pattern (see AttendanceRequestService for the same reuse).
 */
@Service
@RequiredArgsConstructor
public class OvertimeRequestService {

    // Seeded (V225) to Manager at TEAM and HR Admin/Super Admin at ALL, so ALL is exactly the old
    // HR_ADMIN/SUPER_ADMIN override and TEAM the old Manager check — a custom role granted
    // overtime:APPROVE now gets the same treatment as those roles.
    private static final String APPROVE_ALL = "overtime:APPROVE:ALL";
    private static final String APPROVE_TEAM = "overtime:APPROVE:TEAM";
    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_APPROVED = "APPROVED";
    private static final String STATUS_REJECTED = "REJECTED";
    private static final DateTimeFormatter NOTIFICATION_DATE_FMT = DateTimeFormatter.ofPattern("d MMM yyyy");

    private final OvertimeRequestRepository requestRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final AuditService auditService;
    // HR Revert/Undo: decisions are journaled so approvals:REVERT can recall them to Pending.
    private final com.nforce.onehr.service.revert.RevertJournal revertJournal;
    private final AuditSnapshotSerializer auditSnapshot;
    private final NotificationService notificationService;
    private final EffectivePermissionService effectivePermissionService;
    private final OtConfigService otConfigService;
    private final CompOffPolicyService compOffPolicyService;
    private final CompOffClaimRepository compOffClaimRepository;
    private final OvertimeWindowService overtimeWindowService;

    @Transactional
    public OvertimeRequestResponse submit(CreateOvertimeRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);

        if (!req.getRequestedEnd().isAfter(req.getRequestedStart())) {
            throw new IllegalArgumentException("Requested end time must be after the requested start time");
        }
        if (!req.getRequestedStart().toLocalDate().equals(req.getWorkDate())
                && !req.getRequestedEnd().toLocalDate().equals(req.getWorkDate())) {
            throw new IllegalArgumentException("Requested start/end must fall on the work date");
        }
        assertNotBeforeJoiningDate(actor.getId(), req.getWorkDate());
        assertPolicyAllowsOvertime(actor.getId(), req.getWorkDate());
        overtimeWindowService.assertOpen(actor.getId(), req.getWorkDate());
        assertValidDurationAndNoDuplicate(actor.getId(), req);
        UUID notifyUserId = resolveNotifyUser(req.getNotifyUserId());

        OvertimeRequest entity = OvertimeRequest.builder()
                .employeeUserId(actor.getId())
                .assignedApproverId(resolveAssignedApprover(actor.getId(), req.getManagerUserId()))
                .workDate(req.getWorkDate())
                .requestedStart(req.getRequestedStart())
                .requestedEnd(req.getRequestedEnd())
                .notifyUserId(notifyUserId)
                .reason(req.getReason().trim())
                .status(STATUS_PENDING)
                .build();
        entity = requestRepository.save(entity);

        auditService.log(actor.getId(), "OVERTIME_REQUESTED", entity.getId());
        Employee requester = employeeRepository.findById(actor.getId()).orElse(null);
        String requesterName = requester != null ? requester.getFullName() : "A colleague";
        Set<UUID> approvers = approversToNotify(entity);
        for (UUID approver : approvers) {
            notificationService.send(approver, "OVERTIME_SUBMITTED",
                    "Overtime request to review",
                    requesterName + " has submitted an overtime request for " + req.getWorkDate() + ".",
                    "/approvals?type=OVERTIME");
        }
        // The optional colleague only gets the "for your information" note when they aren't already
        // being asked to act on it.
        if (notifyUserId != null && !approvers.contains(notifyUserId)) {
            notificationService.send(notifyUserId, "ATTENDANCE",
                    "Overtime request submitted",
                    requesterName + " submitted an overtime request for " + req.getWorkDate() + " and wanted you to know.",
                    "/attendance");
        }
        return toResponse(entity);
    }

    /**
     * Who is asked to act on a new request: the assigned approver plus every HR Admin able to approve
     * overtime for the whole organisation (the same people AttendanceRequestService tells). If that
     * leaves nobody, everyone who can approve it. Never the person who asked.
     */
    private Set<UUID> approversToNotify(OvertimeRequest request) {
        Set<UUID> organisationApprovers = effectivePermissionService.activeUserIdsWithAuthority("overtime", "APPROVE", "ALL");
        Set<UUID> recipients = new LinkedHashSet<>(organisationApprovers);
        recipients.retainAll(userRepository.findActiveHrAdminUserIds());
        if (request.getAssignedApproverId() != null) recipients.add(request.getAssignedApproverId());
        recipients.remove(request.getEmployeeUserId());
        if (recipients.isEmpty()) {
            recipients.addAll(organisationApprovers);
            recipients.remove(request.getEmployeeUserId());
        }
        return recipients;
    }

    /**
     * There's no work to claim overtime for on a date before the employee even joined. Mirrors
     * RegularizationService.assertNotBeforeJoiningDate — a data-integrity rule, not a business
     * policy, so it applies to every role with no override. Silently allows when the employee
     * record can't be resolved (never happens for a real actor, but fails open rather than
     * blocking on an unrelated lookup issue).
     */
    private void assertNotBeforeJoiningDate(UUID employeeUserId, LocalDate workDate) {
        LocalDate joiningDate = employeeRepository.findById(employeeUserId).map(Employee::getJoiningDate).orElse(null);
        if (joiningDate != null && workDate.isBefore(joiningDate)) {
            throw new IllegalArgumentException(
                    "Overtime requests cannot be made prior to your joining date (" + joiningDate.format(NOTIFICATION_DATE_FMT) + ").");
        }
    }

    /**
     * Company policy: OT requests need Overtime enabled, and hours already taken as Comp-Off for that
     * day cannot also be claimed as overtime.
     */
    private void assertPolicyAllowsOvertime(UUID employeeId, LocalDate workDate) {
        if (!compOffPolicyService.overtimeEnabled()) {
            throw new IllegalStateException("Overtime is not enabled by company policy");
        }
        compOffClaimRepository.findByEmployeeUserIdAndWorkDate(employeeId, workDate)
                .filter(c -> CompOffClaim.COMP_OFF.equals(c.getChoice()))
                .ifPresent(c -> { throw new IllegalArgumentException(
                        "The hours worked on " + workDate.format(NOTIFICATION_DATE_FMT) + " were taken as Comp-Off"); });
    }

    /**
     * Duration must not exceed the configured per-request maximum, and (unless the policy allows it)
     * the employee may not have another PENDING or APPROVED request for the same date.
     */
    private void assertValidDurationAndNoDuplicate(UUID employeeId, CreateOvertimeRequest req) {
        OtSettings settings = otConfigService.settings();
        long minutes = Duration.between(req.getRequestedStart(), req.getRequestedEnd()).toMinutes();
        if (minutes > settings.getMaxRequestMinutes()) {
            throw new IllegalArgumentException("Requested overtime cannot exceed "
                    + settings.getMaxRequestMinutes() / 60.0 + " hours in a single request");
        }
        if (!settings.isAllowDuplicateRequests()) {
            boolean duplicate = requestRepository.findByEmployeeUserIdOrderByCreatedAtDesc(employeeId).stream()
                    .anyMatch(r -> r.getWorkDate().equals(req.getWorkDate())
                            && (STATUS_PENDING.equals(r.getStatus()) || STATUS_APPROVED.equals(r.getStatus())));
            if (duplicate) {
                throw new IllegalArgumentException("An overtime request already exists for "
                        + req.getWorkDate().format(NOTIFICATION_DATE_FMT));
            }
        }
    }

    /** Which days the caller can request overtime for right now, so the form can say so before submitting. */
    @Transactional(readOnly = true)
    public OvertimeWindowResponse window(String actorEmail) {
        return overtimeWindowService.window(requireActor(actorEmail).getId());
    }

    /** Every request (any status) from the approver's reporting employees; APPROVE_ALL holders see everyone. */
    @Transactional(readOnly = true)
    public List<OvertimeRequestResponse> listForApprover(String actorEmail) {
        User actor = requireActor(actorEmail);
        boolean all = effectivePermissionService.hasAuthority(actor, APPROVE_ALL);
        return toResponseList(requestRepository.findAll().stream()
                .filter(r -> all || actor.getId().equals(r.getAssignedApproverId())
                        || isCurrentManagerOf(actor.getId(), r.getEmployeeUserId()))
                .sorted(java.util.Comparator.comparing(OvertimeRequest::getCreatedAt).reversed())
                .toList());
    }

    private UUID resolveNotifyUser(UUID notifyUserId) {
        if (notifyUserId == null) return null;
        if (!userRepository.existsById(notifyUserId)) {
            throw new IllegalArgumentException("Selected employee to notify was not found");
        }
        return notifyUserId;
    }

    @Transactional(readOnly = true)
    public List<OvertimeRequestResponse> listMine(String actorEmail) {
        User actor = requireActor(actorEmail);
        return toResponseList(requestRepository.findByEmployeeUserIdOrderByCreatedAtDesc(actor.getId()));
    }

    /** Manager sees only requests assigned to them; APPROVE_ALL holders (HR/Super Admin) see all pending requests. */
    @Transactional(readOnly = true)
    public List<OvertimeRequestResponse> listPendingForApprover(String actorEmail) {
        User actor = requireActor(actorEmail);
        List<OvertimeRequest> pending = requestRepository.findByStatus(STATUS_PENDING);

        if (effectivePermissionService.hasAuthority(actor, APPROVE_ALL)) {
            return toResponseList(pending);
        }
        return toResponseList(pending.stream()
                .filter(r -> actor.getId().equals(r.getAssignedApproverId()))
                .toList());
    }

    @Transactional
    public OvertimeRequestResponse approve(UUID requestId, String comment, String actorEmail) {
        User actor = requireActor(actorEmail);
        OvertimeRequest req = requirePending(requestId);
        assertCanReview(req, actor);
        java.util.Map<String, Object> revertBefore = com.nforce.onehr.service.revert.RevertSnapshots.decision(req);

        req.setStatus(STATUS_APPROVED);
        req.setReviewedBy(actor.getId());
        req.setReviewedAt(LocalDateTime.now());
        req.setReviewComment(comment);
        requestRepository.save(req);

        auditService.log(actor.getId(), "OVERTIME_APPROVED", req.getEmployeeUserId());
        journalDecision(req, actor, revertBefore);
        notificationService.send(req.getEmployeeUserId(), "OVERTIME_APPROVED",
                "Overtime Request Approved",
                "Your overtime request for " + req.getWorkDate() + " has been approved by " + employeeName(actor.getId()) + ".",
                "/my-requests?type=OVERTIME");
        return toResponse(req);
    }

    @Transactional
    public OvertimeRequestResponse reject(UUID requestId, String comment, String actorEmail) {
        User actor = requireActor(actorEmail);
        OvertimeRequest req = requirePending(requestId);
        assertCanReview(req, actor);
        java.util.Map<String, Object> revertBefore = com.nforce.onehr.service.revert.RevertSnapshots.decision(req);

        req.setStatus(STATUS_REJECTED);
        req.setReviewedBy(actor.getId());
        req.setReviewedAt(LocalDateTime.now());
        req.setReviewComment(comment);
        requestRepository.save(req);

        String after = auditSnapshot.toJson(Map.of("status", STATUS_REJECTED, "reviewComment", comment != null ? comment : ""));
        auditService.log(actor.getId(), "OVERTIME_REJECTED", req.getEmployeeUserId(), null, after);
        journalDecision(req, actor, revertBefore);
        notificationService.send(req.getEmployeeUserId(), "OVERTIME_REJECTED",
                "Overtime Request Rejected",
                "Your overtime request for " + req.getWorkDate() + " has been rejected by " + employeeName(actor.getId())
                        + (comment != null && !comment.isBlank() ? ". Reason: " + comment.trim() : "."),
                "/my-requests?type=OVERTIME");
        return toResponse(req);
    }

    // ---------------------------------------------------------------- internals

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

    private OvertimeRequest requirePending(UUID requestId) {
        OvertimeRequest req = requestRepository.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
        if (!STATUS_PENDING.equals(req.getStatus())) {
            throw new IllegalArgumentException("Only pending requests can be reviewed");
        }
        return req;
    }

    private void assertCanReview(OvertimeRequest req, User actor) {
        ApprovalGuards.assertCanDecide(actor, effectivePermissionService.coverageOf(actor), "overtime",
                req.getEmployeeUserId(), req.getAssignedApproverId(),
                () -> isCurrentManagerOf(actor.getId(), req.getEmployeeUserId()),
                "overtime request", "You are not authorized to review this request");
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

    /** HR Revert: an overtime decision can be recalled to Pending (approvals:REVERT); not redoable. */
    private void journalDecision(OvertimeRequest req, User actor, Map<String, Object> before) {
        revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("approvals", "OVERTIME_DECISION", "OVERTIME_REQUEST", req.getId())
                .subject(req.getEmployeeUserId()).actor(actor.getId())
                .summary("Overtime request for " + req.getWorkDate() + " " + req.getStatus().toLowerCase(java.util.Locale.ROOT)
                        + " for " + employeeName(req.getEmployeeUserId()))
                .before(before).after(com.nforce.onehr.service.revert.RevertSnapshots.decision(req)));
    }

    private String employeeName(UUID userId) {
        return employeeRepository.findById(userId).map(Employee::getFullName).orElse("Unknown");
    }

    private OvertimeRequestResponse toResponse(OvertimeRequest req) {
        return toResponseList(List.of(req)).get(0);
    }

    /**
     * Batched equivalent of the old per-row toResponse: collects every distinct user id referenced
     * anywhere in the list (employee, reviewer, assigned approver, notify user) up front, then
     * resolves names/department/email/role in a handful of bulk queries instead of ~6
     * findById-style calls per row. Output fields/values are unchanged.
     */
    private List<OvertimeRequestResponse> toResponseList(List<OvertimeRequest> requests) {
        if (requests.isEmpty()) return List.of();

        Set<UUID> employeeIds = new LinkedHashSet<>();
        Set<UUID> nameIds = new LinkedHashSet<>();
        Set<UUID> reviewerIds = new LinkedHashSet<>();
        for (OvertimeRequest r : requests) {
            employeeIds.add(r.getEmployeeUserId());
            nameIds.add(r.getEmployeeUserId());
            if (r.getReviewedBy() != null) {
                nameIds.add(r.getReviewedBy());
                reviewerIds.add(r.getReviewedBy());
            }
            if (r.getAssignedApproverId() != null) nameIds.add(r.getAssignedApproverId());
            if (r.getNotifyUserId() != null) nameIds.add(r.getNotifyUserId());
        }

        Map<UUID, String> nameById = employeeRepository.findNamesByUserIds(nameIds).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> (String) row[1]));
        Map<UUID, Employee> employeeById = employeeRepository.findAllByIdWithDepartment(employeeIds).stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e));
        Map<UUID, String> emailById = userRepository.findAllById(employeeIds).stream()
                .collect(Collectors.toMap(User::getId, User::getEmail));
        Map<UUID, String> reviewerRoleById = reviewerIds.isEmpty() ? Map.of()
                : userRepository.findAllByIdWithRoles(reviewerIds).stream()
                        .collect(Collectors.toMap(User::getId, u -> RoleUtils.primaryRoleCode(u.getRoles(), "EMPLOYEE")));

        return requests.stream().map(req -> {
            String employeeName = nameById.getOrDefault(req.getEmployeeUserId(), "Unknown");
            Employee employee = employeeById.get(req.getEmployeeUserId());
            String departmentName = employee != null && employee.getDepartment() != null
                    ? employee.getDepartment().getName() : null;
            String employeeEmail = emailById.getOrDefault(req.getEmployeeUserId(), "");
            String reviewerName = req.getReviewedBy() == null ? null : nameById.get(req.getReviewedBy());
            String reviewerRole = req.getReviewedBy() == null ? null : reviewerRoleById.get(req.getReviewedBy());
            String assignedApproverName = req.getAssignedApproverId() == null ? null
                    : nameById.get(req.getAssignedApproverId());
            String notifyUserName = req.getNotifyUserId() == null ? null : nameById.get(req.getNotifyUserId());
            Long requestedMinutes = Duration.between(req.getRequestedStart(), req.getRequestedEnd()).toMinutes();

            return OvertimeRequestResponse.builder()
                    .id(req.getId())
                    .employeeUserId(req.getEmployeeUserId())
                    .employeeName(employeeName)
                    .employeeEmail(employeeEmail)
                    .departmentName(departmentName)
                    .workDate(req.getWorkDate())
                    .requestedStart(req.getRequestedStart())
                    .requestedEnd(req.getRequestedEnd())
                    .requestedMinutes(requestedMinutes)
                    .reason(req.getReason())
                    .status(req.getStatus())
                    .assignedApproverId(req.getAssignedApproverId())
                    .assignedApproverName(assignedApproverName)
                    .notifyUserId(req.getNotifyUserId())
                    .notifyUserName(notifyUserName)
                    .reviewedByName(reviewerName)
                    .reviewedByRole(reviewerRole)
                    .reviewedAt(req.getReviewedAt())
                    .reviewComment(req.getReviewComment())
                    .createdAt(req.getCreatedAt())
                    .build();
        }).toList();
    }
}
