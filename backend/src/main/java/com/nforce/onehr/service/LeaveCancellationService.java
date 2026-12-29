package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.CancelLeaveRequest;
import com.nforce.onehr.dto.LeaveCancellationDto;
import com.nforce.onehr.dto.LeaveRequestResponse;
import com.nforce.onehr.entity.Arrears;
import com.nforce.onehr.entity.ArrearsSourceType;
import com.nforce.onehr.entity.LeaveCancellation;
import com.nforce.onehr.entity.LeavePlan;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.Payslip;
import com.nforce.onehr.entity.PayrollRunStatus;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.LeaveCancellationRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.PayslipRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * LV-08: withdrawing a pending leave request and cancelling an approved one.
 * <ul>
 *   <li>Pending: the employee withdraws it at once (WITHDRAWN); the approver is told.</li>
 *   <li>Approved, starting after today: the employee asks to cancel all of it or the days at its start or end. The
 *       manager approves (the request stays APPROVED meanwhile, shown as CANCEL_REQUESTED), unless the employee's
 *       leave plan approves cancellations automatically.</li>
 *   <li>Approved, already started or past: only HR (leave:APPROVE:ALL) can cancel it, with a reason.</li>
 * </ul>
 * Applying a cancellation gives the days back (balance, occurrence or comp-off credits), re-checks attendance
 * penalties on those days, refreshes a closed year's carry-forward, and flags the change for payroll when the days
 * fall in a run that is no longer a draft (see {@link #flagPayroll}).
 */
@Service
@RequiredArgsConstructor
public class LeaveCancellationService {

    private static final String APPROVALS_LINK = "/approvals?type=LEAVE";
    private static final String EMPLOYEE_LEAVE_LINK = "/my-requests?type=LEAVE";
    private static final String TEAM_LEAVE_LINK = "/my-team";
    private static final String APPROVER_TEAM_AUTHORITY = "leave:APPROVE:TEAM";
    private static final Set<String> LOCKED_RUNS = Set.of(PayrollRunStatus.LOCKED);

    private final LeaveService leaveService;
    private final LeaveRequestRepository leaveRequestRepository;
    private final LeaveCancellationRepository cancellationRepository;
    private final LeaveBalanceService leaveBalanceService;
    private final CompOffService compOffService;
    private final LeaveYearEndService leaveYearEndService;
    private final LeaveDayCalculator dayCalculator;
    private final LeavePlanRuleService planRuleService;
    private final PayslipRepository payslipRepository;
    private final ArrearsService arrearsService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final NotificationService notificationService;
    private final AttendanceProperties attendanceProperties;
    private final EffectivePermissionService effectivePermissionService;
    private final com.nforce.onehr.service.revert.RevertJournal revertJournal;

    /** A pending cancellation in an approver's queue, with the request it would cancel. */
    public record PendingCancellation(LeaveCancellationDto cancellation, LeaveRequestResponse request) {}

    // ── Pending requests ─────────────────────────────────────────────────────────────────────────

    /** The employee withdraws their own pending request; nothing was deducted, so nothing is given back. */
    @Transactional
    public LeaveRequestResponse withdraw(UUID requestId, String actorEmail) {
        User actor = leaveService.requireActor(actorEmail);
        LeaveRequest r = requireRequest(requestId);
        if (!r.getEmployeeUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You can only withdraw your own requests");
        }
        if (!"PENDING".equals(r.getStatus())) {
            throw new IllegalStateException("APPROVED".equals(r.getStatus())
                    ? "This request is already approved; cancel it instead."
                    : "Only a pending request can be withdrawn.");
        }
        String before = auditSnapshot.toJson(Map.of("status", "PENDING"));
        // LV-12: whoever it waits for now (its current level when multi-level); then its open levels are closed.
        List<UUID> approvers = leaveService.currentApproverRecipients(r);
        leaveService.closeApprovalChain(r.getId(), "Withdrawn by the employee");
        r.setStatus(LeaveService.WITHDRAWN);
        r.setDecidedAt(now());
        r = leaveRequestRepository.save(r);
        // Days it reserved in an already-closed leave year are free again (as on rejection).
        leaveYearEndService.refreshTransfers(r.getEmployeeUserId(), r.getLeaveType(), r.getStartDate(), r.getEndDate());
        auditService.log(actor.getId(), "LEAVE_REQUEST_WITHDRAWN", r.getId(), before,
                auditSnapshot.toJson(Map.of("status", LeaveService.WITHDRAWN)));
        leaveService.recountSandwichedNeighbours(r, actor);
        String who = leaveService.employeeName(actor.getId());
        for (UUID approver : approvers) {
            notificationService.send(approver, "LEAVE_WITHDRAWN", "Leave Request Withdrawn",
                    who + " has withdrawn their " + LeaveService.describe(r) + " request.", APPROVALS_LINK);
        }
        return leaveService.toRequestResponse(r);
    }

    /** The employee has left: requests still pending for dates after their last working day can never be taken. */
    @Transactional
    public int cancelPendingAfterExit(UUID employeeUserId, LocalDate lastWorkingDay) {
        int n = 0;
        for (LeaveRequest r : leaveRequestRepository.findByEmployeeUserIdOrderByCreatedAtDesc(employeeUserId)) {
            if (!"PENDING".equals(r.getStatus()) || !r.getStartDate().isAfter(lastWorkingDay)) continue;
            leaveService.closeApprovalChain(r.getId(), "Cancelled: the employee has exited");
            r.setStatus(LeaveService.CANCELLED);
            r.setDecidedAt(now());
            r = leaveRequestRepository.save(r);
            leaveYearEndService.refreshTransfers(r.getEmployeeUserId(), r.getLeaveType(), r.getStartDate(), r.getEndDate());
            auditService.log(employeeUserId, "LEAVE_REQUEST_CANCELLED_ON_EXIT", r.getId(),
                    auditSnapshot.toJson(Map.of("status", "PENDING")),
                    auditSnapshot.toJson(Map.of("status", LeaveService.CANCELLED)));
            n++;
        }
        return n;
    }

    // ── Approved requests ────────────────────────────────────────────────────────────────────────

    /**
     * Cancel all or part of an approved request. The employee may do so for leave starting after today (the manager
     * approves, or the plan approves automatically); HR may do so for any approved leave, applied at once.
     */
    @Transactional
    public LeaveRequestResponse cancel(UUID requestId, CancelLeaveRequest req, String actorEmail) {
        User actor = leaveService.requireActor(actorEmail);
        LeaveRequest r = requireRequest(requestId);
        boolean own = r.getEmployeeUserId().equals(actor.getId());
        if (!own) {
            if (!leaveService.hasOverrideRole(actor)) {
                throw new AccessDeniedException("Only HR can cancel another employee's leave");
            }
            leaveService.requireAuthorizedApprover(actor, r.getEmployeeUserId());
        }
        if ("PENDING".equals(r.getStatus())) {
            throw new IllegalStateException("This request is still pending; withdraw it instead.");
        }
        if (!"APPROVED".equals(r.getStatus())) {
            throw new IllegalStateException("Only approved leave can be cancelled.");
        }
        if (cancellationRepository.findByLeaveRequestIdAndStatus(r.getId(), LeaveCancellation.PENDING).isPresent()) {
            throw new IllegalStateException("A cancellation of this leave is already waiting for approval.");
        }
        LocalDate from = req.from() == null ? r.getStartDate() : req.from();
        LocalDate to = req.to() == null ? r.getEndDate() : req.to();
        requireCancellableRange(r, from, to);
        if (own && !r.getStartDate().isAfter(today())) {
            throw new IllegalStateException("This leave has already started. Ask HR to cancel it.");
        }

        if (!own) {
            LeaveCancellation c = applyHrCancellation(r, from, to, req.reason().trim(), actor);
            notifyEmployee(c, r, actor, "LEAVE_CANCELLED", "Leave Cancelled", "cancelled by " + leaveService.employeeName(actor.getId())
                    + ". Reason: " + c.getReason());
            return leaveService.toRequestResponse(r);
        }
        LeaveCancellation c = cancellationRepository.save(LeaveCancellation.builder()
                .leaveRequestId(r.getId()).cancelFrom(from).cancelTo(to)
                .days(chargedWithin(r, from, to)).reason(req.reason().trim())
                .byHr(false).requestedBy(actor.getId()).requestedAt(now())
                .build());
        auditService.log(actor.getId(), "LEAVE_CANCELLATION_REQUESTED", r.getId(), null, auditSnapshot.toJson(snapshot(c)));
        String who = leaveService.employeeName(actor.getId());
        if (autoApproves(r)) {
            c.setAutoApproved(true);
            apply(c, r, actor, "Approved automatically by the leave plan");
            for (UUID approver : leaveService.approverRecipients(r.getEmployeeUserId())) {
                notificationService.send(approver, "LEAVE_CANCELLED", "Leave Cancelled",
                        who + " has cancelled " + what(c, r) + " of their approved leave (approved automatically).",
                        TEAM_LEAVE_LINK);
            }
        } else {
            for (UUID approver : leaveService.approverRecipients(r.getEmployeeUserId())) {
                notificationService.send(approver, "LEAVE_CANCELLATION_REQUESTED", "Leave Cancellation Request",
                        who + " has asked to cancel " + what(c, r) + " of their approved " + LeaveService.describe(r)
                                + ". Reason: " + c.getReason(), APPROVALS_LINK);
            }
        }
        return leaveService.toRequestResponse(r);
    }

    /** The employee takes back their own cancellation request while it is still pending; the leave stands. */
    @Transactional
    public LeaveRequestResponse withdrawCancellation(UUID cancellationId, String actorEmail) {
        User actor = leaveService.requireActor(actorEmail);
        LeaveCancellation c = requirePending(cancellationId);
        LeaveRequest r = requireRequest(c.getLeaveRequestId());
        if (!r.getEmployeeUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You can only withdraw your own cancellation requests");
        }
        c.setStatus(LeaveCancellation.WITHDRAWN);
        c.setDecidedAt(now());
        cancellationRepository.save(c);
        auditService.log(actor.getId(), "LEAVE_CANCELLATION_WITHDRAWN", r.getId(), null, auditSnapshot.toJson(snapshot(c)));
        // The same people who were asked to decide it, so nobody looks for a request that is gone.
        String message = leaveService.employeeName(actor.getId()) + " has taken back the request to cancel " + what(c, r)
                + " of their approved " + LeaveService.describe(r) + ". The leave stands; there is nothing to decide.";
        for (UUID approver : leaveService.approverRecipients(actor.getId())) {
            notificationService.send(approver, "LEAVE_CANCELLATION_WITHDRAWN", "Leave Cancellation Taken Back", message, APPROVALS_LINK);
        }
        return leaveService.toRequestResponse(r);
    }

    /** The approver (the employee's manager, or leave:APPROVE:ALL) approves a pending cancellation: it is applied. */
    @Transactional
    public LeaveRequestResponse approveCancellation(UUID cancellationId, String reason, String actorEmail) {
        User actor = leaveService.requireActor(actorEmail);
        LeaveCancellation c = requirePending(cancellationId);
        LeaveRequest r = requireRequest(c.getLeaveRequestId());
        leaveService.requireAuthorizedApprover(actor, r.getEmployeeUserId());
        if (!"APPROVED".equals(r.getStatus())) {
            throw new IllegalStateException("This leave is no longer approved.");
        }
        Map<String, Object> revertBefore = revertState(c, r);
        apply(c, r, actor, blankToNull(reason));
        journalDecision(c, r, actor, revertBefore, "approved");
        auditService.log(actor.getId(), "LEAVE_CANCELLATION_APPROVED", r.getId(), null, auditSnapshot.toJson(snapshot(c)));
        notifyEmployee(c, r, actor, "LEAVE_CANCELLED", "Leave Cancellation Approved",
                "cancellation approved by " + leaveService.employeeName(actor.getId()) + "."
                        + (c.getDecisionReason() == null ? "" : " Note: " + c.getDecisionReason()));
        return leaveService.toRequestResponse(r);
    }

    /** The approver refuses a pending cancellation (a reason is required): the leave stays approved. */
    @Transactional
    public LeaveRequestResponse rejectCancellation(UUID cancellationId, String reason, String actorEmail) {
        User actor = leaveService.requireActor(actorEmail);
        if (blankToNull(reason) == null) throw new IllegalArgumentException("Give a reason for keeping the leave.");
        LeaveCancellation c = requirePending(cancellationId);
        LeaveRequest r = requireRequest(c.getLeaveRequestId());
        leaveService.requireAuthorizedApprover(actor, r.getEmployeeUserId());
        Map<String, Object> revertBefore = revertState(c, r);
        c.setStatus(LeaveCancellation.REJECTED);
        c.setDecidedBy(actor.getId());
        c.setDecidedAt(now());
        c.setDecisionReason(reason.trim());
        cancellationRepository.save(c);
        journalDecision(c, r, actor, revertBefore, "rejected");
        auditService.log(actor.getId(), "LEAVE_CANCELLATION_REJECTED", r.getId(), null, auditSnapshot.toJson(snapshot(c)));
        notifyEmployee(c, r, actor, "LEAVE_CANCELLATION_REJECTED", "Leave Cancellation Rejected",
                "cancellation rejected by " + leaveService.employeeName(actor.getId()) + "; the leave stands. Reason: "
                        + c.getDecisionReason());
        return leaveService.toRequestResponse(r);
    }

    // ── HR Revert / Undo ─────────────────────────────────────────────────────────────────────────

    /**
     * The fields an approver's decision on a cancellation changes — the cancellation's own and the leave's — as the
     * revert journal records them (and LeaveCancellationRecallHandler reads them back).
     */
    public static Map<String, Object> revertState(LeaveCancellation c, LeaveRequest r) {
        return com.nforce.onehr.service.revert.RevertStates.state("status", c.getStatus(), "decidedBy", c.getDecidedBy(),
                "decidedAt", com.nforce.onehr.service.revert.RevertStates.time(c.getDecidedAt()),
                "decisionReason", c.getDecisionReason(), "days", c.getDays(), "payrollFlag", c.getPayrollFlag(),
                "leaveStatus", r.getStatus(), "startDate", r.getStartDate(), "endDate", r.getEndDate(),
                "totalDays", r.getTotalDays(), "startSession", r.getStartSession(), "endSession", r.getEndSession(),
                "dayCounts", dayCountsState(r.getDayCounts()));
    }

    /**
     * The charged days as structured data, not the stored text: day_counts is jsonb, which Postgres re-spaces, so the
     * text read back never equals the text written; compared as a structure (numbers by value) it does.
     */
    private static Object dayCountsState(String json) {
        LeaveDayCounts counts = LeaveDayCounts.parse(json);
        return counts == null ? null : com.nforce.onehr.service.revert.RevertStates.read(counts.toJson());
    }

    /** Reads back a recorded {@link #dayCountsState} (or, defensively, a recorded JSON string). */
    private static LeaveDayCounts dayCountsOf(Object state) {
        if (state == null) return null;
        return LeaveDayCounts.parse(state instanceof String s ? s : com.nforce.onehr.service.revert.RevertStates.write(state));
    }

    /** Journals an approver's decision on a cancellation request (approvals:REVERT recalls it to Pending). Not redoable. */
    private void journalDecision(LeaveCancellation c, LeaveRequest r, User actor, Map<String, Object> before, String what) {
        String range = LeaveService.date(c.getCancelFrom()) + (c.getCancelTo().equals(c.getCancelFrom()) ? "" : " to " + LeaveService.date(c.getCancelTo()));
        revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("approvals",
                        com.nforce.onehr.service.revert.LeaveCancellationRecallHandler.LEAVE_CANCELLATION_DECISION, "LEAVE_CANCELLATION", c.getId())
                .subject(r.getEmployeeUserId()).actor(actor.getId())
                .summary("Cancellation of " + r.getLeaveType().getName() + " on " + range + " " + what + " for " + leaveService.employeeName(r.getEmployeeUserId()))
                .before(before)
                .after(revertState(c, r)));
    }

    /**
     * HR Revert (approvals:REVERT): an approver's decision on a cancellation goes back to Pending. For an approved
     * cancellation the leave first gets back exactly the dates and day counts it had, and the cancelled days are
     * charged to the balance again (throws, rolling the revert back, when the balance no longer covers them); the
     * days' penalties are re-checked against the leave now on record. Runs inside the revert transaction; the caller
     * has checked payroll, Comp-Off, overlapping leave and conflicting changes. The caller audits.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void recallDecision(LeaveCancellation c, LeaveRequest r, Map<String, Object> before, User actor) {
        if (LeaveCancellation.APPROVED.equals(c.getStatus())) {
            LeaveDayCounts original = dayCountsOf(before.get("dayCounts"));
            if (original == null) {
                throw new IllegalStateException("This leave has no recorded day counts, so its cancelled days can't be charged again.");
            }
            LeaveDayCounts cancelled = cancelledPart(original, LeaveService.CANCELLED.equals(r.getStatus()) ? null : LeaveDayCounts.parse(r.getDayCounts()));
            r.setStatus(com.nforce.onehr.service.revert.RevertStates.string(before.get("leaveStatus")));
            r.setStartDate(LocalDate.parse(before.get("startDate").toString()));
            r.setEndDate(LocalDate.parse(before.get("endDate").toString()));
            r.setTotalDays(new BigDecimal(before.get("totalDays").toString()));
            r.setStartSession(com.nforce.onehr.service.revert.RevertStates.string(before.get("startSession")));
            r.setEndSession(com.nforce.onehr.service.revert.RevertStates.string(before.get("endSession")));
            r.setDayCounts(original.toJson());
            leaveRequestRepository.save(r);
            if (cancelled.total().signum() > 0) {
                leaveBalanceService.consume(r.getEmployeeUserId(), r.getLeaveType(), cancelled.all().firstKey(), cancelled.all().lastKey(),
                        cancelled.total(), cancelled, r.getId(), actor.getId());
            }
            leaveYearEndService.refreshTransfers(r.getEmployeeUserId(), r.getLeaveType(), c.getCancelFrom(), c.getCancelTo());
            LocalDate lastPast = c.getCancelTo().isBefore(today()) ? c.getCancelTo() : today().minusDays(1);
            if (!c.getCancelFrom().isAfter(lastPast)) {
                leaveService.reevaluatePenalties(r.getEmployeeUserId(), c.getCancelFrom(), lastPast, "Leave cancellation recalled for ", actor);
            }
        }
        c.setStatus(LeaveCancellation.PENDING);
        c.setDecidedBy(null);
        c.setDecidedAt(null);
        c.setDecisionReason(null);
        Object days = before.get("days");
        if (days != null) c.setDays(new BigDecimal(days.toString()));
        c.setPayrollFlag(null);
        c.setPayrollNote(null);
        c.setArrearsId(null);
        cancellationRepository.save(c);
    }

    /** The days {@code original} charged that {@code kept} no longer does (kept == null: the whole leave was cancelled). */
    static LeaveDayCounts cancelledPart(LeaveDayCounts original, LeaveDayCounts kept) {
        NavigableMap<LocalDate, BigDecimal> working = new TreeMap<>(original.working());
        NavigableMap<LocalDate, BigDecimal> sandwiched = new TreeMap<>(original.sandwiched());
        if (kept != null) {
            kept.working().keySet().forEach(working::remove);
            kept.sandwiched().keySet().forEach(sandwiched::remove);
        }
        return new LeaveDayCounts(working, sandwiched);
    }

    /**
     * Pending cancellations the caller may decide — the same people who may decide the employee's leave
     * requests (see {@link LeaveService#requireAuthorizedApprover}); never the caller's own.
     */
    @Transactional(readOnly = true)
    public List<PendingCancellation> listPendingApprovals(String actorEmail) {
        User actor = leaveService.requireActor(actorEmail);
        if (!leaveService.hasOverrideRole(actor) && !effectivePermissionService.hasAuthority(actor, APPROVER_TEAM_AUTHORITY)) {
            throw new AccessDeniedException("Missing " + APPROVER_TEAM_AUTHORITY);
        }
        List<PendingCancellation> out = new ArrayList<>();
        for (LeaveCancellation c : cancellationRepository.findByStatusOrderByRequestedAtAsc(LeaveCancellation.PENDING)) {
            LeaveRequest r = leaveRequestRepository.findById(c.getLeaveRequestId()).orElse(null);
            if (r == null || r.getEmployeeUserId().equals(actor.getId())) continue;
            try {
                leaveService.requireAuthorizedApprover(actor, r.getEmployeeUserId());
            } catch (AccessDeniedException e) {
                continue;
            }
            LeaveRequestResponse response = leaveService.toRequestResponse(r);
            LeaveCancellationDto dto = response.getCancellations().stream()
                    .filter(d -> d.id().equals(c.getId())).findFirst().orElseThrow();
            out.add(new PendingCancellation(dto, response));
        }
        return out;
    }

    // ── Applying a cancellation ──────────────────────────────────────────────────────────────────

    /**
     * An HR cancellation of [from, to], applied at once: the same path {@link #cancel} takes for HR, also used by
     * HR Revert (leave:REVERT) to cancel a wrongly approved leave as a whole. The caller notifies.
     */
    public LeaveCancellation applyHrCancellation(LeaveRequest r, LocalDate from, LocalDate to, String reason, User actor) {
        LeaveCancellation c = cancellationRepository.save(LeaveCancellation.builder()
                .leaveRequestId(r.getId()).cancelFrom(from).cancelTo(to)
                .days(chargedWithin(r, from, to)).reason(reason)
                .byHr(true).requestedBy(actor.getId()).requestedAt(now())
                .build());
        apply(c, r, actor, null);
        return c;
    }

    /** Payroll consequences of cancelling the whole of {@code r} now, for a revert preview. */
    public record PayrollImpact(List<String> blockers, List<String> notes) {}

    /**
     * What {@link #flagPayroll} would do for the whole request, without doing it: unpaid days in a submitted run block
     * (the run must be rolled back or approved first), unpaid days in an approved / disbursed run become arrears in the
     * next payroll (a compensating entry; the processed payroll is never edited), paid days never change pay.
     */
    public PayrollImpact payrollImpactOfCancelling(LeaveRequest r) {
        NavigableMap<LocalDate, BigDecimal> days = countsOf(r).all();
        if (days.isEmpty()) return new PayrollImpact(List.of(), List.of());
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Set<String> cycles = new HashSet<>();
        for (Payslip slip : payslipRepository.findVisibleForEmployeeBetween(r.getEmployeeUserId(), days.firstKey(),
                days.lastKey().plusDays(62), LOCKED_RUNS)) {
            LocalDate start = slip.getPayrollRun().getCycleStart();
            LocalDate end = slip.getPayrollRun().getCycleEnd();
            if (!cycles.add(start + "|" + end)) continue;
            BigDecimal n = days.subMap(start, true, end, true).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            if (n.signum() == 0) continue;
            String cycle = LeaveService.date(start) + " to " + LeaveService.date(end);
            if (r.getLeaveType().isPaid()) {
                notes.add(LeaveBalanceService.formatDays(n) + " paid day(s) fall in the processed " + cycle + " payroll: pay is not affected.");
            } else {
                notes.add(LeaveBalanceService.formatDays(n) + " unpaid day(s) fall in the processed " + cycle
                        + " payroll: the loss of pay will be returned as arrears in the next payroll.");
            }
        }
        return new PayrollImpact(blockers, notes);
    }

    /** Whether a cancellation of this leave is waiting for approval. */
    public boolean hasPendingCancellation(UUID leaveRequestId) {
        return cancellationRepository.findByLeaveRequestIdAndStatus(leaveRequestId, LeaveCancellation.PENDING).isPresent();
    }

    /**
     * Gives the cancelled days back and shortens the request (or marks it CANCELLED when no day is left). The days
     * kept are the request's own charged days outside the cancelled dates, so a plan rule changed since approval
     * never re-prices the leave that remains; a weekly off / holiday counted by the sandwich rule is kept only
     * while it is still between two days of leave.
     */
    void apply(LeaveCancellation c, LeaveRequest r, User actor, String decisionReason) {
        LocalDate originalStart = r.getStartDate();
        LocalDate originalEnd = r.getEndDate();
        BigDecimal oldTotal = r.getTotalDays();
        LeaveDayCounts old = countsOf(r);
        Map<Integer, BigDecimal> oldByYear = old.byYear();
        LeaveDayCounts kept = remaining(old, c.getCancelFrom(), c.getCancelTo());
        Map<String, Object> before = new LinkedHashMap<>(Map.of("status", r.getStatus(), "startDate", originalStart.toString(),
                "endDate", originalEnd.toString(), "totalDays", oldTotal));

        BigDecimal given;
        Map<Integer, BigDecimal> back = new TreeMap<>();
        if (kept.working().isEmpty()) {
            r.setStatus(LeaveService.CANCELLED);
            given = oldTotal;
            back.putAll(oldByYear);
        } else {
            Map<Integer, BigDecimal> keptByYear = kept.byYear();
            oldByYear.forEach((y, d) -> back.put(y, d.subtract(keptByYear.getOrDefault(y, BigDecimal.ZERO)).max(BigDecimal.ZERO)));
            given = oldTotal.subtract(kept.total()).max(BigDecimal.ZERO);
            if (given.signum() == 0) {
                throw new IllegalArgumentException("None of the days chosen are charged as leave, so there is nothing to cancel.");
            }
            r.setStartDate(kept.working().firstKey().isBefore(originalStart) ? originalStart : kept.working().firstKey());
            r.setEndDate(kept.working().lastKey().isAfter(originalEnd) ? originalEnd : kept.working().lastKey());
            // A half-day first / last date that was cancelled no longer bounds the leave.
            if (!r.getStartDate().equals(originalStart)) r.setStartSession(null);
            if (!r.getEndDate().equals(originalEnd)) r.setEndSession(null);
            r.setTotalDays(kept.total());
            r.setDayCounts(kept.toJson());
        }
        leaveRequestRepository.save(r);

        if (CompOffService.isCompOffType(r.getLeaveType())) {
            compOffService.releaseForCancelledLeave(r, given, actor.getId());
        } else {
            leaveBalanceService.release(r.getEmployeeUserId(), r.getLeaveType(), originalStart, back, r.getId(), actor.getId());
        }
        leaveYearEndService.refreshTransfers(r.getEmployeeUserId(), r.getLeaveType(), c.getCancelFrom(), c.getCancelTo());
        // Penalties exist only for past days; the re-check sees the leave as it now stands.
        LocalDate lastPast = c.getCancelTo().isBefore(today()) ? c.getCancelTo() : today().minusDays(1);
        if (!c.getCancelFrom().isAfter(lastPast)) {
            leaveService.reevaluatePenalties(r.getEmployeeUserId(), c.getCancelFrom(), lastPast, "Leave cancelled for ", actor);
        }

        c.setDays(given);
        c.setStatus(LeaveCancellation.APPROVED);
        c.setDecidedBy(actor.getId());
        c.setDecidedAt(now());
        c.setDecisionReason(decisionReason);
        flagPayroll(c, r, new TreeMap<>(old.all().subMap(c.getCancelFrom(), true, c.getCancelTo(), true)), actor);
        cancellationRepository.save(c);
        leaveService.recountSandwichedNeighbours(r, actor);

        Map<String, Object> after = new LinkedHashMap<>(Map.of("status", r.getStatus(), "startDate", r.getStartDate().toString(),
                "endDate", r.getEndDate().toString(), "totalDays", r.getTotalDays()));
        after.put("cancelledFrom", c.getCancelFrom().toString());
        after.put("cancelledTo", c.getCancelTo().toString());
        after.put("daysGivenBack", given);
        if (c.getPayrollFlag() != null) after.put("payrollFlag", c.getPayrollFlag());
        auditService.log(actor.getId(), "LEAVE_REQUEST_CANCELLED", r.getId(), auditSnapshot.toJson(before), auditSnapshot.toJson(after));
    }

    /**
     * The charged days left after cancelling [from, to]: working days outside it, and sandwiched weekly offs /
     * holidays outside it that are still between leave days (or on the side of the request not touched).
     */
    static LeaveDayCounts remaining(LeaveDayCounts old, LocalDate from, LocalDate to) {
        NavigableMap<LocalDate, BigDecimal> working = new TreeMap<>();
        old.working().forEach((d, v) -> {
            if (d.isBefore(from) || d.isAfter(to)) working.put(d, v);
        });
        NavigableMap<LocalDate, BigDecimal> sandwiched = new TreeMap<>();
        if (!working.isEmpty()) {
            LocalDate first = working.firstKey();
            LocalDate last = working.lastKey();
            old.sandwiched().forEach((d, v) -> {
                if (!d.isBefore(from) && !d.isAfter(to)) return;
                boolean cancelledAfter = to.isAfter(last); // the end was cancelled: nothing after `last` stays
                boolean cancelledBefore = from.isBefore(first);
                if (cancelledAfter && d.isAfter(last)) return;
                if (cancelledBefore && d.isBefore(first)) return;
                sandwiched.put(d, v);
            });
        }
        return new LeaveDayCounts(working, sandwiched);
    }

    /** The request's charged days; a request from before V323 (no stored counts) is counted again as it stands. */
    private LeaveDayCounts countsOf(LeaveRequest r) {
        LeaveDayCounts counts = LeaveDayCounts.parse(r.getDayCounts());
        if (counts != null) return counts;
        BigDecimal fraction = r.isHalfDay() ? new BigDecimal("0.5") : null;
        if (fraction != null) {
            return new LeaveDayCounts(new TreeMap<>(Map.of(r.getStartDate(), fraction)), new TreeMap<>());
        }
        try {
            return dayCalculator.calculate(r.getEmployeeUserId(), r.getLeaveType(), r.getStartDate(), r.getEndDate(),
                    null, r.getId(), r.getCreatedAt()).counts();
        } catch (IllegalArgumentException e) {
            // The dates can no longer be counted (e.g. now all holidays): spread the total over the range.
            NavigableMap<LocalDate, BigDecimal> spread = new TreeMap<>();
            long n = r.getEndDate().toEpochDay() - r.getStartDate().toEpochDay() + 1;
            BigDecimal each = r.getTotalDays().divide(BigDecimal.valueOf(n), 4, RoundingMode.HALF_UP);
            for (LocalDate d = r.getStartDate(); !d.isAfter(r.getEndDate()); d = d.plusDays(1)) spread.put(d, each);
            return new LeaveDayCounts(spread, new TreeMap<>());
        }
    }

    private BigDecimal chargedWithin(LeaveRequest r, LocalDate from, LocalDate to) {
        return countsOf(r).all().subMap(from, true, to, true).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** The cancelled days must lie in the leave and start on its first day or end on its last (so one leave remains). */
    private static void requireCancellableRange(LeaveRequest r, LocalDate from, LocalDate to) {
        if (to.isBefore(from)) throw new IllegalArgumentException("The last day to cancel can't be before the first.");
        if (from.isBefore(r.getStartDate()) || to.isAfter(r.getEndDate())) {
            throw new IllegalArgumentException("The days to cancel must be within the leave (" + LeaveService.date(r.getStartDate())
                    + " to " + LeaveService.date(r.getEndDate()) + ").");
        }
        boolean whole = from.equals(r.getStartDate()) && to.equals(r.getEndDate());
        if (!whole && !from.equals(r.getStartDate()) && !to.equals(r.getEndDate())) {
            throw new IllegalArgumentException("Cancel days at the start or the end of the leave; to drop days in the middle, "
                    + "cancel from that day to the end and apply again for the days you still need.");
        }
        if (!whole && (r.isHalfDay() || r.getLeaveHours() != null)) {
            throw new IllegalArgumentException("A half-day or hourly leave can only be cancelled as a whole.");
        }
    }

    /** Whether the employee's leave plan (on the leave's start date) approves cancellations by itself. */
    private boolean autoApproves(LeaveRequest r) {
        LeavePlanCatalog catalog = planRuleService.catalog(List.of(r.getEmployeeUserId()));
        LeavePlanCatalog.PlanResolution res = catalog.planOf(r.getEmployeeUserId(), r.getStartDate());
        return res != null && catalog.plan(res.planId()).map(LeavePlan::isCancellationAutoApprove).orElse(false);
    }

    // ── Payroll ──────────────────────────────────────────────────────────────────────────────────

    /**
     * When cancelled days fall in a payroll cycle whose run is past draft (a draft just picks the change up when
     * regenerated): unpaid leave in a locked run raises arrears for the next run — the LOP deducted for those days,
     * at the run's daily rate (gross ÷ cycle days, as for an LOP reversal). Only days that run really deducted and that
     * no LOP reversal gave back yet are paid. Runs from before leave was split between cycles deducted the whole leave
     * in the cycle it started in, so those give back every cancelled day. Paid leave never changed pay: NO_PAY_CHANGE.
     */
    void flagPayroll(LeaveCancellation c, LeaveRequest r, NavigableMap<LocalDate, BigDecimal> cancelledDays, User actor) {
        if (cancelledDays.isEmpty()) return;
        List<Payslip> slips = payslipRepository.findVisibleForEmployeeBetween(r.getEmployeeUserId(),
                r.getStartDate(), cancelledDays.lastKey().plusDays(62), LOCKED_RUNS);
        Set<String> cycles = new HashSet<>();
        List<String> notes = new ArrayList<>();
        String flag = null;
        for (Payslip slip : slips) {
            LocalDate start = slip.getPayrollRun().getCycleStart();
            LocalDate end = slip.getPayrollRun().getCycleEnd();
            if (!cycles.add(start + "|" + end)) continue; // the latest run of a cycle only
            BigDecimal days = daysToGiveBack(slip, r, cancelledDays, start, end);
            if (leftToLaterCycle(slip, slips, r, cancelledDays, start, end)) days = days.add(r.getTotalDays());
            if (days.signum() == 0) continue;
            String cycle = LeaveService.date(start) + " to " + LeaveService.date(end);
            String status = slip.getPayrollRun().getStatus();
            String thisFlag;
            if (r.getLeaveType().isPaid()) {
                thisFlag = LeaveCancellation.PAYROLL_NO_PAY_CHANGE;
                notes.add(LeaveBalanceService.formatDays(days) + " paid day(s) in the " + cycle + " payroll: pay was not affected.");
            } else {
                thisFlag = LeaveCancellation.PAYROLL_ARREARS;
                BigDecimal amount = slip.getCycleDays() == 0 ? BigDecimal.ZERO : days.multiply(slip.getGrossPay())
                        .divide(BigDecimal.valueOf(slip.getCycleDays()), 2, RoundingMode.HALF_UP);
                Arrears a = arrearsService.createPending(r.getEmployeeUserId(), slip.getPayrollRun().getPayGroupId(), amount,
                        "Unpaid leave cancelled: " + LeaveBalanceService.formatDays(days) + " day(s) in cycle " + start + "-" + end,
                        ArrearsSourceType.LEAVE_CANCEL, start, end, null, days, actor.getEmail());
                if (a != null) c.setArrearsId(a.getId());
                notes.add(LeaveBalanceService.formatDays(days) + " unpaid day(s) in the " + cycle
                        + " payroll: arrears of " + amount.toPlainString() + " added to the next payroll.");
            }
            flag = stronger(flag, thisFlag);
        }
        c.setPayrollFlag(flag);
        c.setPayrollNote(notes.isEmpty() ? null : String.join(" ", notes));
    }

    /** Cancelled days this payslip deducted. For paid leave (nothing deducted) simply the cancelled days in the cycle. */
    private BigDecimal daysToGiveBack(Payslip slip, LeaveRequest r, NavigableMap<LocalDate, BigDecimal> cancelledDays,
            LocalDate start, LocalDate end) {
        BigDecimal inCycle = cancelledDays.subMap(start, true, end, true).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (r.getLeaveType().isPaid()) return inCycle;
        PayslipCalculationDetails details = PayslipCalculationDetails.parse(slip.getCalculationDetails());
        // The request already shows the dates that are left, so where it began is the earlier of the two.
        LocalDate began = cancelledDays.firstKey().isBefore(r.getStartDate()) ? cancelledDays.firstKey() : r.getStartDate();
        BigDecimal days;
        if (details != null) {
            days = inCycle.min(details.unpaidLeaveDays().getOrDefault(String.valueOf(r.getId()), BigDecimal.ZERO));
        } else if (began.isBefore(start)) {
            days = BigDecimal.ZERO; // charged in the cycle it started in
        } else {
            days = began.isAfter(end) ? BigDecimal.ZERO
                    : cancelledDays.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        BigDecimal given = arrearsService.lopDaysGivenBack(List.of(slip)).getOrDefault(slip.getId(), BigDecimal.ZERO);
        return days.min(slip.getLopDays().subtract(given)).max(BigDecimal.ZERO);
    }

    /**
     * An older payslip deducted the whole leave in the cycle it started in. When every day of that cycle is cancelled,
     * the days left belong to a later cycle that will deduct them itself, so they are given back here too.
     */
    private static boolean leftToLaterCycle(Payslip slip, List<Payslip> locked, LeaveRequest r,
            NavigableMap<LocalDate, BigDecimal> cancelledDays, LocalDate start, LocalDate end) {
        return !r.getLeaveType().isPaid() && slip.getCalculationDetails() == null && "APPROVED".equals(r.getStatus())
                && !cancelledDays.firstKey().isBefore(start) && !cancelledDays.firstKey().isAfter(end) && r.getStartDate().isAfter(end)
                && locked.stream().noneMatch(p -> !p.getPayrollRun().getCycleStart().isAfter(r.getStartDate())
                        && !p.getPayrollRun().getCycleEnd().isBefore(r.getStartDate()));
    }

    private static String stronger(String a, String b) {
        List<String> order = List.of(LeaveCancellation.PAYROLL_NO_PAY_CHANGE, LeaveCancellation.PAYROLL_REVIEW,
                LeaveCancellation.PAYROLL_ARREARS);
        if (a == null) return b;
        return order.indexOf(b) > order.indexOf(a) ? b : a;
    }

    // ── helpers ──────────────────────────────────────────────────────────────────────────────────

    private void notifyEmployee(LeaveCancellation c, LeaveRequest r, User actor, String type, String title, String tail) {
        if (r.getEmployeeUserId().equals(actor.getId())) return;
        notificationService.send(r.getEmployeeUserId(), type, title,
                "The cancellation of " + what(c, r) + " of your " + r.getLeaveType().getName() + " leave was " + tail,
                EMPLOYEE_LEAVE_LINK);
    }

    /** "all days" / "4 Dec 2026 to 5 Dec 2026". */
    private static String what(LeaveCancellation c, LeaveRequest r) {
        if (LeaveCancellation.APPROVED.equals(c.getStatus()) && LeaveService.CANCELLED.equals(r.getStatus())) return "all days";
        return c.getCancelFrom().equals(c.getCancelTo()) ? LeaveService.date(c.getCancelFrom())
                : LeaveService.date(c.getCancelFrom()) + " to " + LeaveService.date(c.getCancelTo());
    }

    private Map<String, Object> snapshot(LeaveCancellation c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cancellationId", c.getId() == null ? null : c.getId().toString());
        m.put("cancelFrom", c.getCancelFrom().toString());
        m.put("cancelTo", c.getCancelTo().toString());
        m.put("days", c.getDays());
        m.put("status", c.getStatus());
        m.put("reason", c.getReason());
        if (c.getDecisionReason() != null) m.put("decisionReason", c.getDecisionReason());
        if (c.isAutoApproved()) m.put("autoApproved", true);
        return m;
    }

    private LeaveRequest requireRequest(UUID id) {
        return leaveRequestRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("Leave request not found"));
    }

    private LeaveCancellation requirePending(UUID id) {
        LeaveCancellation c = cancellationRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Cancellation request not found"));
        if (!LeaveCancellation.PENDING.equals(c.getStatus())) {
            throw new IllegalStateException("This cancellation request has already been decided.");
        }
        return c;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of(attendanceProperties.getZone()));
    }
}
