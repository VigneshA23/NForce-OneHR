package com.nforce.onehr.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.dto.EmployeeResponse;
import com.nforce.onehr.dto.attendance.AttendancePenaltyResponse;
import com.nforce.onehr.dto.attendance.PenaltyCancelResultResponse;
import com.nforce.onehr.entity.AttendanceException;
import com.nforce.onehr.entity.AttendancePenalty;
import com.nforce.onehr.entity.AttendancePenaltyStatus;
import com.nforce.onehr.entity.AttendanceRequest;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ExceptionType;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.repository.AttendanceExceptionRepository;
import com.nforce.onehr.repository.AttendancePenaltyRepository;
import com.nforce.onehr.repository.AttendancePenaltySpecifications;
import com.nforce.onehr.repository.AttendanceRequestRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.RegularizationRequestRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Manager: Regularize & Cancel Penalties. {@link #list} returns whatever {@code ExceptionService}
 * has produced via {@link AttendancePenaltyEvaluationService}, plus every detected late arrival,
 * early departure and missing punch that no penalty was created for (status
 * {@link #NOT_PENALIZED}) — so those filters show the actual incidents, not only the ones a
 * configured Penalization Policy section happened to penalize.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AttendancePenaltyService {

    // Statuses a regularization request being in blocks the corresponding penalty from view/action.
    private static final Set<String> ACTIVE_REGULARIZATION_STATUSES = Set.of("PENDING", "PARTIALLY_APPROVED", "APPROVED");
    // An approved Partial Day request or an approved Leave overlapping the incident date also
    // legitimately covers/explains the discrepancy — same "hide the penalty" treatment as an
    // active regularization, just sourced from a different request type.
    private static final String STATUS_APPROVED = "APPROVED";
    private static final String PARTIAL_DAY_REQUEST_TYPE = "PARTIAL_DAY";
    private static final Set<String> CANCELLABLE_STATUSES = Set.of(AttendancePenaltyStatus.PENDING_REVIEW);
    // Holders of these (seeded: HR_ADMIN, SUPER_ADMIN) get organization-wide scope, never the
    // "direct reports" restriction a plain Manager is subject to — same convention as
    // ExceptionService's VIEW:ALL. Before this, list()/cancelBulk() unconditionally scoped to
    // managerHistoryRepository.findCurrentDirectReportIds, so an HR_ADMIN/SUPER_ADMIN with no direct
    // reports of their own — the common case — silently saw an empty penalty list and could cancel
    // nothing, despite being authorized at the controller.
    private static final String ORG_WIDE_VIEW_AUTHORITY = "attendance:VIEW:ALL";
    private static final String ORG_WIDE_CANCEL_AUTHORITY = "attendance:EDIT:ALL";
    private static final DateTimeFormatter NOTIFICATION_DATE_FMT = DateTimeFormatter.ofPattern("d MMM yyyy");
    // Row status for a detected incident with no penalty behind it (see #notPenalizedIncidents) —
    // a list/filter value only, never stored on AttendancePenalty.
    static final String NOT_PENALIZED = "NOT_PENALIZED";
    private static final Set<String> NOT_PENALIZED_INCIDENT_TYPES = Set.of(
            ExceptionType.LATE_ARRIVAL, ExceptionType.EARLY_DEPARTURE, ExceptionType.MISSING_PUNCH,
            ExceptionType.EXCESS_BREAK);

    private final AttendancePenaltyRepository attendancePenaltyRepository;
    private final AttendanceExceptionRepository attendanceExceptionRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository managerHistoryRepository;
    private final RegularizationRequestRepository regularizationRequestRepository;
    private final AttendanceRequestRepository attendanceRequestRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final LeaveBalanceService leaveBalanceService;
    private final LeaveTypeRepository leaveTypeRepository;
    private final NotificationService notificationService;
    private final EmployeeService employeeService;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final EffectivePermissionService effectivePermissionService;
    private final PenaltyDeductionService penaltyDeductionService;
    private final com.nforce.onehr.service.revert.RevertJournal revertJournal;

    @Transactional(readOnly = true)
    public List<AttendancePenaltyResponse> list(String actorEmail, LocalDate from, LocalDate to, String status,
                                                 String discrepancyType, String department, String location, String search) {
        Employee actor = resolveEmployee(actorEmail);
        return list(new ArrayList<>(resolveScopeIds(actor, ORG_WIDE_VIEW_AUTHORITY)), from, to, status, discrepancyType, department, location, search);
    }

    /**
     * Active and resolved penalties for the caller's own current direct reports, whatever role they
     * hold - unlike {@link #list}, never widened to the whole organisation for HR_ADMIN/SUPER_ADMIN.
     * Backs the assistant's team-penalty question for an admin who is also somebody's reporting
     * manager ({@code TeamDataProviders.TeamPenalties}); {@link #list} still backs the org-wide view.
     */
    @Transactional(readOnly = true)
    public List<AttendancePenaltyResponse> listForDirectReports(String actorEmail, LocalDate from, LocalDate to) {
        Employee actor = resolveEmployee(actorEmail);
        List<UUID> reportIds = managerHistoryRepository.findCurrentDirectReportIds(actor.getUserId());
        return list(new ArrayList<>(reportIds), from, to, null, null, null, null, null);
    }

    private List<AttendancePenaltyResponse> list(List<UUID> reportIds, LocalDate from, LocalDate to, String status,
                                                  String discrepancyType, String department, String location, String search) {
        if (reportIds.isEmpty()) {
            return List.of();
        }

        Map<UUID, Employee> employeesById = employeeRepository.findAllByIdWithScheduleDetails(reportIds).stream()
                .collect(Collectors.toMap(Employee::getUserId, Function.identity()));

        // department/location/search narrow the scoped id set in Java first — team-sized for a
        // Manager, org-sized for HR_ADMIN/SUPER_ADMIN, same pattern as
        // EmployeeAssignmentService.listTeamAssignments — before the mandatory scope Specification
        // enforces it at the DB layer.
        String q = search != null ? search.trim().toLowerCase() : null;
        List<UUID> scopedIds = employeesById.values().stream()
                .filter(e -> department == null || department.isBlank()
                        || (e.getDepartment() != null && department.equalsIgnoreCase(e.getDepartment().getName())))
                .filter(e -> location == null || location.isBlank()
                        || (e.getLocation() != null && location.equalsIgnoreCase(e.getLocation().getName())))
                .filter(e -> q == null || q.isBlank()
                        || e.getFullName().toLowerCase().contains(q) || e.getEmployeeCode().toLowerCase().contains(q))
                .map(Employee::getUserId)
                .toList();
        if (scopedIds.isEmpty()) {
            return List.of();
        }

        Specification<AttendancePenalty> spec = Specification
                .where(AttendancePenaltySpecifications.employeeUserIdIn(scopedIds))
                .and(AttendancePenaltySpecifications.incidentDateBetween(from, to))
                .and(AttendancePenaltySpecifications.statusEquals(status))
                .and(AttendancePenaltySpecifications.discrepancyTypeEquals(discrepancyType));
        List<AttendancePenaltyResponse> rows = new ArrayList<>();
        attendancePenaltyRepository.findAll(spec).forEach(p -> rows.add(toResponse(p, employeesById.get(p.getEmployeeUserId()))));
        if (isNotPenalizedIncidentWanted(status, discrepancyType)) {
            rows.addAll(notPenalizedIncidents(scopedIds, from, to, discrepancyType, employeesById));
        }
        if (rows.isEmpty()) {
            return List.of();
        }

        // Bulk cross-reference against active regularizations, approved Partial Day requests and
        // approved Leave — one query each for the whole scoped range, not one lookup per penalty
        // row. A row is only a genuine, unresolved discrepancy when none of the three cover
        // its employee+incidentDate.
        Set<String> activeRegularizationKeys = activeRegularizationKeys(reportIds, from, to);
        Set<String> approvedPartialDayKeys = approvedPartialDayKeys(reportIds, from, to);
        Set<String> approvedLeaveKeys = approvedLeaveKeys(reportIds, from, to);

        return rows.stream()
                .filter(r -> !activeRegularizationKeys.contains(dayKey(r.getEmployeeUserId(), r.getIncidentDate())))
                .filter(r -> !approvedPartialDayKeys.contains(dayKey(r.getEmployeeUserId(), r.getIncidentDate())))
                .filter(r -> !approvedLeaveKeys.contains(dayKey(r.getEmployeeUserId(), r.getIncidentDate())))
                .sorted(Comparator.comparing(AttendancePenaltyResponse::getIncidentDate).reversed())
                .toList();
    }

    private boolean isNotPenalizedIncidentWanted(String status, String discrepancyType) {
        boolean statusMatches = status == null || status.isBlank() || NOT_PENALIZED.equals(status);
        boolean typeMatches = discrepancyType == null || discrepancyType.isBlank()
                || NOT_PENALIZED_INCIDENT_TYPES.contains(discrepancyType);
        return statusMatches && typeMatches;
    }

    /**
     * Late arrivals, early departures and missing punches that {@code ExceptionService} detected
     * but that never became an {@link AttendancePenalty} of the same type — e.g. still within the
     * policy's exempt count, the section is disabled, or an approved Partial Day request exempts it. Listed so the manager sees every such incident, not only penalized ones;
     * never cancellable, since there's no penalty to cancel.
     */
    private List<AttendancePenaltyResponse> notPenalizedIncidents(List<UUID> scopedIds, LocalDate from, LocalDate to,
                                                                  String discrepancyType, Map<UUID, Employee> employeesById) {
        Set<String> penalizedKeys = attendancePenaltyRepository.findAll(Specification
                        .where(AttendancePenaltySpecifications.employeeUserIdIn(scopedIds))
                        .and(AttendancePenaltySpecifications.incidentDateBetween(from, to)))
                .stream()
                .map(p -> dayKey(p.getEmployeeUserId(), p.getIncidentDate()) + "|" + p.getDiscrepancyType())
                .collect(Collectors.toSet());
        return attendanceExceptionRepository
                .findByEmployeeUserIdInAndExceptionDateBetweenOrderByExceptionDateDescCreatedAtDesc(scopedIds, from, to)
                .stream()
                .filter(e -> NOT_PENALIZED_INCIDENT_TYPES.contains(e.getExceptionType()))
                .filter(e -> discrepancyType == null || discrepancyType.isBlank() || discrepancyType.equals(e.getExceptionType()))
                .filter(e -> !penalizedKeys.contains(dayKey(e.getEmployeeUserId(), e.getExceptionDate()) + "|" + e.getExceptionType()))
                .map(e -> toResponse(e, employeesById.get(e.getEmployeeUserId())))
                .toList();
    }

    /** PN-06: who the caller may view penalties for - the same scope the penalties list uses. */
    @Transactional(readOnly = true)
    public Set<UUID> viewScopeIds(String actorEmail) {
        return resolveScopeIds(resolveEmployee(actorEmail), ORG_WIDE_VIEW_AUTHORITY);
    }

    /** PN-06: true when the caller sees the whole organisation rather than only their team. */
    @Transactional(readOnly = true)
    public boolean hasOrganisationViewScope(String actorEmail) {
        return effectivePermissionService.hasAuthority(resolveEmployee(actorEmail).getUser(), ORG_WIDE_VIEW_AUTHORITY);
    }

    /**
     * Holders of {@code orgWideAuthority} (HR_ADMIN/SUPER_ADMIN) see every employee ever eligible to
     * be penalized (the same population {@code ExceptionService}/the scheduled evaluator actually
     * evaluates — see {@code UserRepository#findAttendancePolicySubjectIds}); everyone else is restricted to
     * {@code findCurrentDirectReportIds}. Resolved from the caller's permissions only, never client input.
     */
    private Set<UUID> resolveScopeIds(Employee actor, String orgWideAuthority) {
        if (effectivePermissionService.hasAuthority(actor.getUser(), orgWideAuthority)) {
            return userRepository.findAttendancePolicySubjectIds();
        }
        return new HashSet<>(managerHistoryRepository.findCurrentDirectReportIds(actor.getUserId()));
    }

    @Transactional
    public PenaltyCancelResultResponse cancelBulk(String actorEmail, List<UUID> penaltyIds, String reason) {
        Employee actor = resolveEmployee(actorEmail);
        // Snapshot the actor's scope once for the whole batch — org-wide for attendance:EDIT:ALL
        // (HR_ADMIN/SUPER_ADMIN), current direct reports otherwise. Each item still gets its own
        // exists/status/regularization re-check below.
        Set<UUID> scopeIds = resolveScopeIds(actor, ORG_WIDE_CANCEL_AUTHORITY);

        List<UUID> succeeded = new ArrayList<>();
        List<PenaltyCancelResultResponse.BulkFailureDto> failed = new ArrayList<>();
        for (UUID penaltyId : penaltyIds) {
            try {
                cancelOne(penaltyId, scopeIds, actor.getUserId(), reason);
                succeeded.add(penaltyId);
            } catch (Exception e) {
                failed.add(PenaltyCancelResultResponse.BulkFailureDto.builder()
                        .id(penaltyId).reason(e.getMessage()).build());
            }
        }
        return PenaltyCancelResultResponse.builder().succeededIds(succeeded).failed(failed).build();
    }

    /**
     * Every eligibility rule is re-checked here against current data, never against whatever the
     * frontend displayed — the frontend's "cancellable" flag is a UI convenience only.
     */
    private void cancelOne(UUID penaltyId, Set<UUID> scopeIds, UUID actorId, String reason) {
        AttendancePenalty penalty = attendancePenaltyRepository.findById(penaltyId)
                .orElseThrow(() -> new IllegalArgumentException("Penalty not found"));
        if (!scopeIds.contains(penalty.getEmployeeUserId())) {
            throw new AccessDeniedException("Employee is no longer your direct report");
        }
        if (!CANCELLABLE_STATUSES.contains(penalty.getStatus())) {
            throw new IllegalStateException("Only a pending-review penalty can be cancelled");
        }
        boolean hasActiveRegularization = regularizationRequestRepository
                .findByEmployeeUserIdInAndAttendanceDateBetween(
                        List.of(penalty.getEmployeeUserId()), penalty.getIncidentDate(), penalty.getIncidentDate())
                .stream()
                .anyMatch(r -> ACTIVE_REGULARIZATION_STATUSES.contains(r.getStatus()));
        if (hasActiveRegularization) {
            throw new IllegalStateException("A pending or approved regularization exists for this date");
        }

        Map<String, Object> revertBefore = com.nforce.onehr.service.revert.PenaltyRevertHandler.state(penalty);
        finalizeReversal(penalty, AttendancePenaltyStatus.CANCELLED, actorId, reason, "ATTENDANCE_PENALTY_CANCELLED");
        if (AttendancePenaltyStatus.CANCELLED.equals(penalty.getStatus())) {
            // HR Revert (penalization:REVERT): a wrongly cancelled penalty can be put back in force.
            revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("penalization",
                            com.nforce.onehr.service.revert.PenaltyRevertHandler.PENALTY_CANCELLED, "PENALTY", penalty.getId().toString())
                    .subject(penalty.getEmployeeUserId()).actor(actorId)
                    .summary("Penalty for " + penalty.getIncidentDate().format(NOTIFICATION_DATE_FMT) + " cancelled")
                    .before(revertBefore)
                    .after(com.nforce.onehr.service.revert.PenaltyRevertHandler.state(penalty))
                    .redoable(true));
        }
    }

    /**
     * Gap-033/034: the reversal building block {@code ExceptionService}'s shared re-evaluation
     * engine calls once it has determined a specific penalty is no longer justified by corrected
     * attendance/leave data — the automatic counterpart to the manager's manual {@link #cancelOne}
     * action. Takes a single penalty id rather than an employee+date so the caller controls
     * exactly which penalties get reversed (e.g. only the discrepancy types a regularization or
     * leave approval actually invalidated), never "every penalty for this date" as the old
     * date-scoped {@code reverseForApprovedRegularization} did. A penalty that's already
     * CANCELLED/REVERSED, or not found, is silently a no-op — the caller doesn't need to
     * distinguish "already handled" from "handled by us."
     */
    @Transactional
    public void reverseIfActive(UUID penaltyId, UUID actorId, String reason, String auditAction) {
        attendancePenaltyRepository.findById(penaltyId).ifPresent(penalty -> {
            if (CANCELLABLE_STATUSES.contains(penalty.getStatus())) {
                finalizeReversal(penalty, AttendancePenaltyStatus.REVERSED, actorId, reason, auditAction);
            }
        });
    }

    /**
     * Cuts a penalty in force down to {@code newDeductionDays} on the same row (the V156 unique index means it is never
     * re-created) — when approved leave later covers part of the penalized day, e.g. a half-day leave on a No
     * Attendance day. The leave the penalty took is credited back and the smaller amount is deducted again exactly as
     * the evaluator does ({@link PenaltyDeductionService#apply}), drawing on the same leave types in the same order;
     * anything not covered becomes Loss of Pay. Never raises a penalty: an amount at or above the current one is a
     * no-op, and zero or less reverses it. Audited as ATTENDANCE_PENALTY_REDUCED; the employee is notified.
     */
    @Transactional
    public void reduceIfActive(UUID penaltyId, BigDecimal newDeductionDays, UUID actorId, String reason) {
        AttendancePenalty penalty = attendancePenaltyRepository.findLockedById(penaltyId).orElse(null);
        if (penalty == null || !CANCELLABLE_STATUSES.contains(penalty.getStatus())) {
            return;
        }
        BigDecimal current = penalty.getDeductionDays() != null ? penalty.getDeductionDays() : BigDecimal.ZERO;
        if (newDeductionDays.compareTo(current) >= 0) {
            return;
        }
        // Only leave reduces a penalty: remember what it was first, so cancelling the leave can put it back.
        BigDecimal beforeLeave = penalty.getDeductionDaysBeforeLeave() != null ? penalty.getDeductionDaysBeforeLeave() : current;
        if (newDeductionDays.signum() <= 0) {
            finalizeReversal(penalty, AttendancePenaltyStatus.REVERSED, actorId, reason, "ATTENDANCE_PENALTY_REVERSED", beforeLeave);
            return;
        }
        penalty.setDeductionDaysBeforeLeave(beforeLeave);
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("deductionDays", current);
        before.put("leaveDeductionDays", penalty.getLeaveDeductionDays());
        before.put("lopDays", penalty.getLopDays());
        if (penalty.getLeaveBreakdown() != null) before.put("leaveBreakdown", penalty.getLeaveBreakdown());
        String priorityOrder = String.join(",", leaveBreakdownOf(penalty).keySet());

        restoreLeaveBalance(penalty, actorId);
        penalty.setDeductionDays(newDeductionDays);
        penalty.setLeaveBreakdown(null);
        penaltyDeductionService.apply(penalty, penalty.getDeductionMethod(), priorityOrder);
        attendancePenaltyRepository.save(penalty);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("deductionDays", penalty.getDeductionDays());
        after.put("leaveDeductionDays", penalty.getLeaveDeductionDays());
        after.put("lopDays", penalty.getLopDays());
        if (penalty.getLeaveBreakdown() != null) after.put("leaveBreakdown", penalty.getLeaveBreakdown());
        after.put("reason", reason);
        auditService.log(actorId, "ATTENDANCE_PENALTY_REDUCED", penalty.getId(),
                auditSnapshot.toJson(before), auditSnapshot.toJson(after));

        StringBuilder message = new StringBuilder("Your attendance penalty for ")
                .append(penalty.getIncidentDate().format(NOTIFICATION_DATE_FMT))
                .append(" has been reduced from ").append(current.stripTrailingZeros().toPlainString())
                .append(" to ").append(newDeductionDays.stripTrailingZeros().toPlainString()).append(" day(s).");
        if (reason != null && !reason.isBlank()) message.append(" Reason: ").append(reason.trim()).append('.');
        if (penalty.getLeaveDeductionDays() != null && penalty.getLeaveDeductionDays().signum() > 0) {
            message.append(" ").append(penalty.getLeaveDeductionDays().stripTrailingZeros().toPlainString())
                    .append(" day(s) of leave balance now deducted.");
        }
        if (penalty.getLopDays() != null && penalty.getLopDays().signum() > 0) {
            message.append(" ").append(penalty.getLopDays().stripTrailingZeros().toPlainString()).append(" day(s) Loss of Pay.");
        }
        notificationService.send(penalty.getEmployeeUserId(), "ATTENDANCE_PENALTY_REDUCED",
                "Attendance Penalty Reduced", message.toString(), "/attendance");
    }

    /**
     * {@link #reverseIfActive} for a reversal caused by approved leave (the day is now fully on leave): the penalty
     * remembers its amount, so cancelling that leave can put it back ({@link #restoreAfterLeave}).
     */
    @Transactional
    public void reverseForLeave(UUID penaltyId, UUID actorId, String reason) {
        attendancePenaltyRepository.findById(penaltyId).ifPresent(penalty -> {
            if (!CANCELLABLE_STATUSES.contains(penalty.getStatus())) return;
            BigDecimal beforeLeave = penalty.getDeductionDaysBeforeLeave() != null
                    ? penalty.getDeductionDaysBeforeLeave() : penalty.getDeductionDays();
            finalizeReversal(penalty, AttendancePenaltyStatus.REVERSED, actorId, reason, "ATTENDANCE_PENALTY_REVERSED", beforeLeave);
        });
    }

    /**
     * The undo of {@link #reduceIfActive} / {@link #reverseForLeave}: the leave that reduced or reversed this penalty
     * was cancelled (or cut short), so it goes back up to {@code targetDays} — what the day costs with the leave still
     * on it — but never above the amount it had before leave changed it. A reversed penalty is put back in force
     * (PENDING_REVIEW). Same row, and the deduction is applied again exactly as the evaluator does, drawing on the same
     * leave types in the same order; anything not covered becomes Loss of Pay. A no-op for a penalty leave never
     * changed (or that something else — a manager, a regularization, a dispute, HR — reversed since), a CANCELLED one,
     * or a target at or below what is in force. Audited as ATTENDANCE_PENALTY_RESTORED; the employee is notified.
     */
    @Transactional
    public void restoreAfterLeave(UUID penaltyId, BigDecimal targetDays, UUID actorId, String reason) {
        AttendancePenalty penalty = attendancePenaltyRepository.findLockedById(penaltyId).orElse(null);
        if (penalty == null || penalty.getDeductionDaysBeforeLeave() == null || targetDays == null) {
            return;
        }
        boolean inForce = CANCELLABLE_STATUSES.contains(penalty.getStatus());
        if (!inForce && !AttendancePenaltyStatus.REVERSED.equals(penalty.getStatus())) {
            return;
        }
        BigDecimal ceiling = penalty.getDeductionDaysBeforeLeave();
        BigDecimal target = targetDays.min(ceiling);
        BigDecimal current = inForce && penalty.getDeductionDays() != null ? penalty.getDeductionDays() : BigDecimal.ZERO;
        if (target.compareTo(current) <= 0) {
            return;
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", penalty.getStatus());
        before.put("deductionDays", current);
        before.put("leaveDeductionDays", inForce ? penalty.getLeaveDeductionDays() : BigDecimal.ZERO);
        before.put("lopDays", inForce ? penalty.getLopDays() : BigDecimal.ZERO);
        String priorityOrder = String.join(",", leaveBreakdownOf(penalty).keySet());

        // In force: give back what it holds now before deducting the larger amount. A reversed one already gave it back.
        if (inForce) restoreLeaveBalance(penalty, actorId);
        penalty.setStatus(AttendancePenaltyStatus.PENDING_REVIEW);
        penalty.setCancelledBy(null);
        penalty.setCancelledAt(null);
        penalty.setCancellationReason(null);
        penalty.setDeductionDays(target);
        penalty.setLeaveBreakdown(null);
        penaltyDeductionService.apply(penalty, penalty.getDeductionMethod(), priorityOrder);
        // Fully back: leave no longer has any part in it. Partly back (other leave still on the day): keep the ceiling.
        penalty.setDeductionDaysBeforeLeave(target.compareTo(ceiling) >= 0 ? null : ceiling);
        attendancePenaltyRepository.save(penalty);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", penalty.getStatus());
        after.put("deductionDays", penalty.getDeductionDays());
        after.put("leaveDeductionDays", penalty.getLeaveDeductionDays());
        after.put("lopDays", penalty.getLopDays());
        if (penalty.getLeaveBreakdown() != null) after.put("leaveBreakdown", penalty.getLeaveBreakdown());
        after.put("reason", reason);
        auditService.log(actorId, "ATTENDANCE_PENALTY_RESTORED", penalty.getId(),
                auditSnapshot.toJson(before), auditSnapshot.toJson(after));

        StringBuilder message = new StringBuilder("Your attendance penalty for ")
                .append(penalty.getIncidentDate().format(NOTIFICATION_DATE_FMT))
                .append(inForce ? " has gone back from " + current.stripTrailingZeros().toPlainString() + " to "
                        : " is back in force at ")
                .append(target.stripTrailingZeros().toPlainString()).append(" day(s), as the leave that covered it was cancelled.");
        if (reason != null && !reason.isBlank()) message.append(" Reason: ").append(reason.trim()).append('.');
        if (penalty.getLeaveDeductionDays() != null && penalty.getLeaveDeductionDays().signum() > 0) {
            message.append(" ").append(penalty.getLeaveDeductionDays().stripTrailingZeros().toPlainString())
                    .append(" day(s) of leave balance now deducted.");
        }
        if (penalty.getLopDays() != null && penalty.getLopDays().signum() > 0) {
            message.append(" ").append(penalty.getLopDays().stripTrailingZeros().toPlainString()).append(" day(s) Loss of Pay.");
        }
        notificationService.send(penalty.getEmployeeUserId(), "ATTENDANCE_PENALTY_RESTORED",
                "Attendance Penalty Restored", message.toString(), "/attendance");
    }

    /**
     * HR Revert (penalization:REVERT): waives a penalty that is in force — the same reversal as the automatic path
     * (status REVERSED, the leave it took is credited back, employee and manager notified). Runs inside the revert's
     * transaction; refuses a penalty that is no longer in force rather than silently doing nothing.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public AttendancePenalty waiveForRevert(UUID penaltyId, UUID actorId, String reason) {
        return waiveForRevert(penaltyId, AttendancePenaltyStatus.REVERSED, actorId, reason);
    }

    /** As above, ending in {@code newStatus} (CANCELLED when a manager's cancellation is redone). */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public AttendancePenalty waiveForRevert(UUID penaltyId, String newStatus, UUID actorId, String reason) {
        AttendancePenalty penalty = attendancePenaltyRepository.findLockedById(penaltyId)
                .orElseThrow(() -> new java.util.NoSuchElementException("The penalty no longer exists."));
        if (!CANCELLABLE_STATUSES.contains(penalty.getStatus())) {
            throw new IllegalStateException("The penalty is no longer in force.");
        }
        finalizeReversal(penalty, newStatus, actorId, reason, "ATTENDANCE_PENALTY_" + newStatus);
        return penalty;
    }

    /**
     * HR Revert: puts a CANCELLED or REVERSED penalty back in force (PENDING_REVIEW) on the same row — the V156
     * unique index means it is never re-created. The deduction is applied again exactly as the evaluator does it
     * ({@link PenaltyDeductionService#apply}): for a paid-leave penalty, the leave types it drew on before are drawn on
     * again in the same order, up to what is available now; anything not covered becomes Loss of Pay. Audited as
     * ATTENDANCE_PENALTY_REINSTATED; the employee is notified.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public AttendancePenalty reinstateForRevert(UUID penaltyId, Set<String> fromStatuses, UUID actorId, String reason) {
        AttendancePenalty penalty = attendancePenaltyRepository.findLockedById(penaltyId)
                .orElseThrow(() -> new java.util.NoSuchElementException("The penalty no longer exists."));
        if (!fromStatuses.contains(penalty.getStatus())) {
            throw new IllegalStateException("The penalty is " + penalty.getStatus().toLowerCase().replace('_', ' ')
                    + ", so it can't be put back in force.");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", penalty.getStatus());
        before.put("leaveDeductionDays", penalty.getLeaveDeductionDays());
        before.put("lopDays", penalty.getLopDays());
        String priorityOrder = String.join(",", leaveBreakdownOf(penalty).keySet());

        penalty.setStatus(AttendancePenaltyStatus.PENDING_REVIEW);
        penalty.setCancelledBy(null);
        penalty.setCancelledAt(null);
        penalty.setCancellationReason(null);
        penalty.setLeaveBreakdown(null);
        penalty.setDeductionDaysBeforeLeave(null); // HR put it back as it was: no leave adjustment left to undo
        penaltyDeductionService.apply(penalty, penalty.getDeductionMethod(), priorityOrder);
        attendancePenaltyRepository.save(penalty);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", penalty.getStatus());
        after.put("reason", reason);
        after.put("leaveDeductionDays", penalty.getLeaveDeductionDays());
        after.put("lopDays", penalty.getLopDays());
        if (penalty.getLeaveBreakdown() != null) after.put("leaveBreakdown", penalty.getLeaveBreakdown());
        // After commit: a revert that rolls back must not leave a "reinstated" row behind.
        String auditBefore = auditSnapshot.toJson(before);
        String auditAfter = auditSnapshot.toJson(after);
        AuditService.afterCommit(() -> auditService.log(actorId, "ATTENDANCE_PENALTY_REINSTATED", penalty.getId(), auditBefore, auditAfter));

        StringBuilder message = new StringBuilder("Your attendance penalty of ")
                .append(penalty.getDeductionDays() != null ? penalty.getDeductionDays() : BigDecimal.ZERO)
                .append(" day(s) for ").append(penalty.getIncidentDate().format(NOTIFICATION_DATE_FMT))
                .append(" has been put back in force by HR.");
        if (reason != null && !reason.isBlank()) message.append(" Reason: ").append(reason.trim());
        if (penalty.getLeaveDeductionDays() != null && penalty.getLeaveDeductionDays().signum() > 0) {
            message.append(" ").append(penalty.getLeaveDeductionDays()).append(" day(s) of leave balance deducted.");
        }
        if (penalty.getLopDays() != null && penalty.getLopDays().signum() > 0) {
            message.append(" ").append(penalty.getLopDays()).append(" day(s) Loss of Pay.");
        }
        notificationService.send(penalty.getEmployeeUserId(), "ATTENDANCE_PENALTY_REINSTATED",
                "Attendance Penalty Reinstated", message.toString(), "/attendance");
        return penalty;
    }

    /** The leave types (in order) and days a paid-leave penalty took; empty when none or unreadable. */
    public Map<String, BigDecimal> leaveBreakdownOf(AttendancePenalty penalty) {
        if (penalty.getLeaveBreakdown() == null || penalty.getLeaveBreakdown().isBlank()) return Map.of();
        try {
            return objectMapper.readValue(penalty.getLeaveBreakdown(), new TypeReference<LinkedHashMap<String, BigDecimal>>() {});
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }

    /**
     * Section 17/18: the one place a penalty's leave/LOP impact is undone, shared by both the
     * manual CANCELLED path and the automatic REVERSED path above — the two differ only in status
     * value and audit action, never in what "undo this penalty" actually does.
     *
     * <p>Race-safe by construction, not just by convention: the status transition itself is a
     * single conditional {@code UPDATE ... WHERE status IN (...)} ({@link AttendancePenaltyRepository#transitionStatus}),
     * so two concurrent calls on the same penalty (one manual cancel racing one automatic
     * regularization-reversal, or two of either) can never both succeed — whichever commits
     * second affects zero rows and returns early before ever touching the leave balance, audit
     * log, or notifications a second time. This replaces relying on {@code @Transactional} alone,
     * which does not by itself prevent two transactions from each reading the same
     * pre-transition status before either commits.
     */
    private void finalizeReversal(AttendancePenalty penalty, String newStatus, UUID actorId, String reason, String auditAction) {
        finalizeReversal(penalty, newStatus, actorId, reason, auditAction, null);
    }

    /**
     * As above. {@code beforeLeave}: the amount to remember when approved leave is what reversed it (so cancelling the
     * leave can restore it); null for every other reversal, which also forgets any amount an earlier leave left.
     */
    private void finalizeReversal(AttendancePenalty penalty, String newStatus, UUID actorId, String reason, String auditAction,
                                  BigDecimal beforeLeave) {
        String before = penalty.getStatus();
        LocalDateTime now = LocalDateTime.now();
        int updated = attendancePenaltyRepository.transitionStatus(penalty.getId(), newStatus, actorId, now, reason, CANCELLABLE_STATUSES);
        if (updated == 0) {
            log.debug("Penalty {} was already transitioned out of {} by a concurrent call — skipping duplicate reversal.",
                    penalty.getId(), CANCELLABLE_STATUSES);
            return;
        }
        // Keep the in-memory entity consistent with what the conditional UPDATE above just
        // committed — the JPQL bulk update bypasses the persistence context, so these fields
        // would otherwise still read their pre-transition values for the rest of this method
        // (and for any caller — e.g. cancelBulk's per-item response — that inspects `penalty` afterward).
        penalty.setStatus(newStatus);
        penalty.setCancelledBy(actorId);
        penalty.setCancelledAt(now);
        penalty.setCancellationReason(reason);
        if (!java.util.Objects.equals(penalty.getDeductionDaysBeforeLeave(), beforeLeave)) {
            penalty.setDeductionDaysBeforeLeave(beforeLeave);
            attendancePenaltyRepository.save(penalty);
        }

        Map<String, BigDecimal> restoredLeave = restoreLeaveBalance(penalty);

        // Gap-038: before/after now carries what actually happened, not just the status strings —
        // which leave types/amounts (if any) were credited back, and the LOP originally reversed,
        // so "why was this restored, and by how much" is answerable from the audit log alone.
        Map<String, Object> afterSnapshot = new LinkedHashMap<>();
        afterSnapshot.put("status", newStatus);
        afterSnapshot.put("reason", reason);
        if (restoredLeave != null && !restoredLeave.isEmpty()) {
            afterSnapshot.put("leaveRestored", restoredLeave);
        }
        if (penalty.getLopDays() != null && penalty.getLopDays().signum() > 0) {
            afterSnapshot.put("lopReversed", penalty.getLopDays());
        }
        // before_state is a jsonb column: a bare status string is not valid JSON and failed the audit insert at commit,
        // which rolled back the caller's transaction (e.g. a leave approval that reverses a penalty).
        auditService.log(actorId, auditAction, penalty.getId(), auditSnapshot.toJson(Map.of("status", before)),
                auditSnapshot.toJson(afterSnapshot));
        notifyPenaltyReversed(penalty, newStatus, reason);
    }

    /**
     * The exact inverse of {@code PenaltyDeductionService#apply}'s PAID_LEAVE branch: restores
     * each leave type's {@code usedDays} by exactly the amount recorded in {@code leaveBreakdown}
     * at the time this penalty was applied — never more, regardless of what the balance's current
     * used-days happens to be. A LOSS_OF_PAY penalty (no breakdown) or one predating this column
     * is a no-op. {@code max(ZERO)} is a defensive floor only — it should never actually trigger,
     * since a balance can never have been debited by more than it can now be credited back.
     *
     * @return exactly what was credited back, by leave type code — Gap-038's audit detail reads
     * this same map rather than re-deriving it, so the audit trail can never disagree with what
     * was actually restored. Empty (never null) when there was nothing to restore.
     */
    private Map<String, BigDecimal> restoreLeaveBalance(AttendancePenalty penalty) {
        return restoreLeaveBalance(penalty, penalty.getCancelledBy());
    }

    /** As above, with {@code actorId} on the ledger entries (a reduction leaves the penalty uncancelled). */
    private Map<String, BigDecimal> restoreLeaveBalance(AttendancePenalty penalty, UUID actorId) {
        if (penalty.getLeaveBreakdown() == null || penalty.getLeaveBreakdown().isBlank()) {
            return Map.of();
        }
        Map<String, BigDecimal> breakdown;
        try {
            breakdown = objectMapper.readValue(penalty.getLeaveBreakdown(), new TypeReference<Map<String, BigDecimal>>() {});
        } catch (JsonProcessingException e) {
            log.warn("Failed to parse leaveBreakdown for penalty {} — leave balance not restored: {}",
                    penalty.getId(), e.getMessage());
            return Map.of();
        }
        int year = LeaveBalanceService.leaveYearOf(penalty.getIncidentDate());
        Map<String, BigDecimal> restored = new LinkedHashMap<>();
        for (Map.Entry<String, BigDecimal> entry : breakdown.entrySet()) {
            LeaveType type = leaveTypeRepository.findByCode(entry.getKey()).orElse(null);
            if (type == null) {
                continue;
            }
            // V310: bucket-aware credit (carried-forward first, mirroring how the debit drew on it).
            if (leaveBalanceService.credit(penalty.getEmployeeUserId(), type, year, entry.getValue(), penalty.getId(), actorId)) {
                restored.put(entry.getKey(), entry.getValue());
            }
        }
        return restored;
    }

    private void notifyPenaltyReversed(AttendancePenalty penalty, String newStatus, String reason) {
        boolean cancelled = AttendancePenaltyStatus.CANCELLED.equals(newStatus);
        String title = "Attendance Penalty " + (cancelled ? "Cancelled" : "Reversed");
        StringBuilder message = new StringBuilder("Your attendance penalty of ")
                .append(penalty.getDeductionDays() != null ? penalty.getDeductionDays() : BigDecimal.ZERO)
                .append(" day(s) for ").append(penalty.getIncidentDate().format(NOTIFICATION_DATE_FMT))
                .append(" has been ").append(cancelled ? "cancelled" : "reversed").append('.');
        if (reason != null && !reason.isBlank()) {
            message.append(" Reason: ").append(reason.trim());
        }
        if (penalty.getLeaveDeductionDays() != null && penalty.getLeaveDeductionDays().signum() > 0) {
            message.append(" ").append(penalty.getLeaveDeductionDays()).append(" day(s) of leave balance previously deducted has been restored.");
        }
        notificationService.send(penalty.getEmployeeUserId(), "ATTENDANCE_PENALTY_" + newStatus, title, message.toString(), "/attendance");

        EmployeeResponse.ManagerRef manager = employeeService.findCurrentManagersBulk(List.of(penalty.getEmployeeUserId()))
                .get(penalty.getEmployeeUserId());
        if (manager != null) {
            notificationService.send(UUID.fromString(manager.getUserId()), "ATTENDANCE_PENALTY_" + newStatus, title,
                    "A team member's attendance penalty for " + penalty.getIncidentDate().format(NOTIFICATION_DATE_FMT)
                            + " has been " + (cancelled ? "cancelled" : "reversed") + ".",
                    "/my-team");
        }
    }

    private Set<String> activeRegularizationKeys(List<UUID> employeeIds, LocalDate from, LocalDate to) {
        return regularizationRequestRepository.findByEmployeeUserIdInAndAttendanceDateBetween(employeeIds, from, to).stream()
                .filter(r -> ACTIVE_REGULARIZATION_STATUSES.contains(r.getStatus()))
                .map(r -> dayKey(r.getEmployeeUserId(), r.getAttendanceDate()))
                .collect(Collectors.toSet());
    }

    /** Partial Day requests only carry a single {@code requestDate}, so this is a direct match, no range expansion needed. */
    private Set<String> approvedPartialDayKeys(List<UUID> employeeIds, LocalDate from, LocalDate to) {
        return attendanceRequestRepository
                .findByEmployeeUserIdInAndRequestTypeAndRequestDateBetween(employeeIds, PARTIAL_DAY_REQUEST_TYPE, from, to).stream()
                .filter(r -> STATUS_APPROVED.equals(r.getStatus()))
                .map(r -> dayKey(r.getEmployeeUserId(), r.getRequestDate()))
                .collect(Collectors.toSet());
    }

    /**
     * Leave spans a date range, so each covered day is expanded individually — same
     * {@code startDate.datesUntil(endDate.plusDays(1))} idiom {@code ExceptionService#detectExceptions}
     * already uses to build its own leave-covered-days set. Only days leave covers whole: a day partly on leave can
     * still carry a No Attendance penalty for the rest of it, which must stay visible.
     */
    private Set<String> approvedLeaveKeys(List<UUID> employeeIds, LocalDate from, LocalDate to) {
        return leaveRequestRepository
                .findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(employeeIds, STATUS_APPROVED, to, from)
                .stream()
                .flatMap(leave -> leave.getStartDate().datesUntil(leave.getEndDate().plusDays(1))
                        .filter(date -> WorkingDayService.coversWholeDay(leave, date))
                        .map(date -> dayKey(leave.getEmployeeUserId(), date)))
                .collect(Collectors.toSet());
    }

    private String dayKey(UUID employeeUserId, LocalDate date) {
        return employeeUserId + "|" + date;
    }

    private AttendancePenaltyResponse toResponse(AttendancePenalty penalty, Employee employee) {
        return AttendancePenaltyResponse.builder()
                .id(penalty.getId())
                .employeeUserId(penalty.getEmployeeUserId())
                .fullName(employee != null ? employee.getFullName() : null)
                .employeeCode(employee != null ? employee.getEmployeeCode() : null)
                .incidentDate(penalty.getIncidentDate())
                .penalizedOn(penalty.getPenalizedOn())
                .status(penalty.getStatus())
                .locationName(employee != null && employee.getLocation() != null ? employee.getLocation().getName() : null)
                .departmentName(employee != null && employee.getDepartment() != null ? employee.getDepartment().getName() : null)
                .discrepancyType(penalty.getDiscrepancyType())
                .deductionDays(penalty.getDeductionDays())
                .cancellable(CANCELLABLE_STATUSES.contains(penalty.getStatus()))
                .build();
    }

    private AttendancePenaltyResponse toResponse(AttendanceException incident, Employee employee) {
        return AttendancePenaltyResponse.builder()
                .id(incident.getId())
                .employeeUserId(incident.getEmployeeUserId())
                .fullName(employee != null ? employee.getFullName() : null)
                .employeeCode(employee != null ? employee.getEmployeeCode() : null)
                .incidentDate(incident.getExceptionDate())
                .status(NOT_PENALIZED)
                .locationName(employee != null && employee.getLocation() != null ? employee.getLocation().getName() : null)
                .departmentName(employee != null && employee.getDepartment() != null ? employee.getDepartment().getName() : null)
                .discrepancyType(incident.getExceptionType())
                .cancellable(false)
                .build();
    }

    private Employee resolveEmployee(String actorEmail) {
        return employeeRepository.findByUser_Email(actorEmail)
                .orElseThrow(() -> new IllegalArgumentException(
                        "No employee profile found for this account. Contact HR to complete your profile."));
    }
}
