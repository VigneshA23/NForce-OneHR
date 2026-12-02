package com.nforce.onehr.service;

import com.nforce.onehr.dto.LeaveApprovalStepDto;
import com.nforce.onehr.entity.ApprovalRule;
import com.nforce.onehr.entity.ApprovalRuleLevel;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveRequestApproval;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.ApprovalRuleLevelRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveRequestApprovalRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * LV-12: multi-level leave approval. When an active Workflow Studio LEAVE rule matches a request (its days and,
 * optionally, its leave type), the request is routed through the rule's levels in order — reporting manager,
 * skip-level manager, HR or a named user — and approved only when the last level approves.
 * <ul>
 *   <li><b>Copy on routing.</b> The levels are copied onto the request (leave_request_approvals) with the people
 *       resolved then, so a later rule edit or manager change never alters a request in flight. Editing a pending
 *       request routes it again from level 1.</li>
 *   <li><b>Skipped levels.</b> A level nobody can take — no reporting / skip-level manager, the requester
 *       themselves, an inactive user, or someone without leave:APPROVE:TEAM — is skipped with the reason.</li>
 *   <li><b>Same approver twice.</b> A level whose approver already approved an earlier level (an HR level, when an
 *       HR approver already did) is approved automatically.</li>
 *   <li><b>SLA.</b> A level not acted on within its SLA is ESCALATED and the next level takes over; when there is
 *       no next level, HR does. An HR level past its SLA stays with HR (HR is reminded).</li>
 *   <li><b>Fallback.</b> If every level was skipped, or the chain ends on an escalation, HR decides.</li>
 *   <li><b>Who may act.</b> The current level's approver; their delegate for today (not on an HR level — the HR
 *       pool has other approvers); and anyone holding leave:APPROVE:ALL, as before.</li>
 * </ul>
 * Requests with no matching rule (and a Super Admin's own leave) keep the single-level routing in
 * {@link LeaveService}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LeaveApprovalChainService {

    private static final String OVERRIDE_AUTHORITY = "leave:APPROVE:ALL";
    private static final String TEAM_AUTHORITY = "leave:APPROVE:TEAM";
    private static final String APPROVALS_LINK = "/approvals?type=LEAVE";
    private static final String EMPLOYEE_LEAVE_LINK = "/my-requests?type=LEAVE";

    private final ApprovalRuleEvaluationService evaluationService;
    private final ApprovalRuleLevelRepository levelRepository;
    private final LeaveRequestApprovalRepository stepRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final EffectivePermissionService effectivePermissionService;
    private final ApprovalDelegationService delegationService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    /** Who acts at the current level, and for whom when they act as a delegate (null otherwise). */
    public record Decider(LeaveRequestApproval step, UUID onBehalfOf) {}

    // ── Routing ──

    /**
     * Routes a pending request through the matching LEAVE rule's levels (removing any earlier chain when
     * {@code edited}) and notifies the first level. Returns false when no rule matches: the request keeps the
     * single-level routing.
     */
    @Transactional
    public boolean route(LeaveRequest r, User actor, boolean edited) {
        if (edited) stepRepository.deleteByLeaveRequestId(r.getId());
        Optional<ApprovalRule> rule = evaluationService.evaluateLeave(r.getLeaveType().getId(), r.getTotalDays());
        List<ApprovalRuleLevel> levels = rule.map(x -> levelRepository.findByRuleIdOrderByLevelNoAsc(x.getId())).orElse(List.of());
        if (levels.isEmpty()) {
            if (r.getApprovalRuleId() != null) {
                r.setApprovalRuleId(null);
                leaveRequestRepository.save(r);
            }
            return false;
        }
        r.setApprovalRuleId(rule.get().getId());
        leaveRequestRepository.save(r);

        UUID manager = currentManager(r.getEmployeeUserId());
        UUID skipLevel = manager == null ? null : currentManager(manager);
        List<LeaveRequestApproval> steps = new ArrayList<>();
        for (ApprovalRuleLevel l : levels) {
            UUID approver = switch (l.getApproverType()) {
                case ApprovalRuleLevel.REPORTING_MANAGER -> manager;
                case ApprovalRuleLevel.SKIP_LEVEL_MANAGER -> skipLevel;
                case ApprovalRuleLevel.USER -> l.getApproverUserId();
                default -> null;
            };
            steps.add(LeaveRequestApproval.builder().leaveRequestId(r.getId()).levelNo(l.getLevelNo())
                    .approverType(l.getApproverType()).approverUserId(approver).slaHours(l.getSlaHours())
                    .status(LeaveRequestApproval.WAITING).build());
        }
        Instant now = Instant.now();
        advance(r, steps, now);
        stepRepository.saveAll(steps);
        String who = name(r.getEmployeeUserId());
        notifyCurrent(r, steps, "LEAVE_REQUEST_SUBMITTED", "New Leave Request",
                who + (edited ? " has updated their " : " has submitted a ") + LeaveService.describe(r)
                        + " request." + levelSuffix(steps));
        return true;
    }

    /** Has this request been routed through levels? */
    @Transactional(readOnly = true)
    public boolean isChained(UUID requestId) {
        return requestId != null && stepRepository.existsByLeaveRequestId(requestId);
    }

    /** The ids among {@code requestIds} that have a chain. */
    @Transactional(readOnly = true)
    public Set<UUID> chainedIds(Collection<UUID> requestIds) {
        if (requestIds.isEmpty()) return Set.of();
        return new HashSet<>(stepRepository.findChainedRequestIds(requestIds));
    }

    // ── Deciding ──

    /**
     * Who may act at the current level: its approver; their delegate today (not on an HR level); anyone holding
     * leave:APPROVE:ALL ({@code overrideRole}). The requester never decides their own request (checked by the caller).
     */
    @Transactional(readOnly = true)
    public Decider requireDecider(User actor, LeaveRequest r, boolean overrideRole) {
        LeaveRequestApproval step = current(stepRepository.findByLeaveRequestIdOrderByLevelNoAsc(r.getId()))
                .orElseThrow(() -> new IllegalStateException("Leave request has already been decided"));
        if (ApprovalRuleLevel.HR.equals(step.getApproverType())) {
            if (overrideRole) return new Decider(step, null);
            throw new AccessDeniedException("This request is waiting for HR approval (level " + step.getLevelNo() + ")");
        }
        UUID approver = step.getApproverUserId();
        if (actor.getId().equals(approver)) return new Decider(step, null);
        if (delegationService.isDelegate(approver, actor.getId(), delegationService.today())) return new Decider(step, approver);
        if (overrideRole) return new Decider(step, null);
        throw new AccessDeniedException("This request is waiting for " + (approver == null ? "another approver" : name(approver))
                + " (level " + step.getLevelNo() + ")");
    }

    /**
     * Records the current level's approval and moves the chain on. Returns true when no level is left — the caller
     * then approves the leave itself; otherwise the next level and the employee are told.
     */
    @Transactional
    public boolean approve(LeaveRequest r, User actor, Decider decider) {
        Instant now = Instant.now();
        List<LeaveRequestApproval> steps = stepRepository.findByLeaveRequestIdOrderByLevelNoAsc(r.getId());
        LeaveRequestApproval step = byId(steps, decider.step().getId());
        if (!LeaveRequestApproval.PENDING.equals(step.getStatus())) {
            throw new IllegalStateException("This level has already been decided");
        }
        step.setStatus(LeaveRequestApproval.APPROVED);
        step.setActedBy(actor.getId());
        step.setActedAt(now);
        step.setOnBehalfOf(decider.onBehalfOf());
        boolean done = advance(r, steps, now);
        stepRepository.saveAll(steps);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("level", step.getLevelNo());
        after.put("approvedBy", actor.getId().toString());
        if (decider.onBehalfOf() != null) after.put("onBehalfOf", decider.onBehalfOf().toString());
        after.put("complete", done);
        auditService.log(actor.getId(), "LEAVE_APPROVAL_LEVEL_APPROVED", r.getId(), null, auditSnapshot.toJson(after));
        if (!done) {
            String by = name(actor.getId()) + (decider.onBehalfOf() != null ? " (for " + name(decider.onBehalfOf()) + ")" : "");
            notifyCurrent(r, steps, "LEAVE_REQUEST_SUBMITTED", "Leave Request Awaiting Your Approval",
                    name(r.getEmployeeUserId()) + "'s " + LeaveService.describe(r) + " request was approved at level "
                            + step.getLevelNo() + " by " + by + " and now needs your approval." + levelSuffix(steps));
            current(steps).ifPresent(next -> notificationService.send(r.getEmployeeUserId(), "LEAVE_LEVEL_APPROVED",
                    "Leave Approved at Level " + step.getLevelNo(),
                    "Your " + LeaveService.describe(r) + " request was approved at level " + step.getLevelNo() + " by " + by
                            + ". It is now with " + waitingOn(next) + ".", EMPLOYEE_LEAVE_LINK));
        }
        return done;
    }

    /** Records the rejection at the current level; the levels still to come are closed. */
    @Transactional
    public void reject(LeaveRequest r, User actor, Decider decider, String reason) {
        Instant now = Instant.now();
        List<LeaveRequestApproval> steps = stepRepository.findByLeaveRequestIdOrderByLevelNoAsc(r.getId());
        LeaveRequestApproval step = byId(steps, decider.step().getId());
        step.setStatus(LeaveRequestApproval.REJECTED);
        step.setActedBy(actor.getId());
        step.setActedAt(now);
        step.setOnBehalfOf(decider.onBehalfOf());
        step.setNote(truncate(reason));
        closeOpen(steps, now, "Rejected at level " + step.getLevelNo());
        stepRepository.saveAll(steps);
    }

    /** Closes the levels still open (the request was withdrawn). */
    @Transactional
    public void close(UUID requestId, String note) {
        List<LeaveRequestApproval> steps = stepRepository.findByLeaveRequestIdOrderByLevelNoAsc(requestId);
        if (steps.isEmpty()) return;
        closeOpen(steps, Instant.now(), note);
        stepRepository.saveAll(steps);
    }

    /** Is the user an approver at one of the request's levels, or approving today for its current level? */
    @Transactional(readOnly = true)
    public boolean isParticipant(UUID requestId, UUID userId) {
        List<LeaveRequestApproval> steps = stepRepository.findByLeaveRequestIdOrderByLevelNoAsc(requestId);
        for (LeaveRequestApproval st : steps) {
            if (userId.equals(st.getApproverUserId()) || userId.equals(st.getActedBy())) return true;
        }
        return current(steps).map(st -> st.getApproverUserId() != null
                && delegationService.isDelegate(st.getApproverUserId(), userId, delegationService.today())).orElse(false);
    }

    /** Who the request is waiting for now: the level's approver and their delegate today, or the HR approvers. */
    @Transactional(readOnly = true)
    public List<UUID> currentRecipients(LeaveRequest r) {
        return current(stepRepository.findByLeaveRequestIdOrderByLevelNoAsc(r.getId()))
                .map(s -> recipients(r, s)).orElse(List.of());
    }

    /**
     * Pending requests whose current level is {@code userId}'s, or that of someone who handed them their approvals
     * today: request id -> that delegator (absent value = the user's own level).
     */
    @Transactional(readOnly = true)
    public Map<UUID, Optional<UUID>> awaiting(UUID userId, LocalDate today) {
        Set<UUID> approvers = new HashSet<>(delegationService.delegatorsFor(userId, today));
        approvers.add(userId);
        Map<UUID, Optional<UUID>> out = new HashMap<>();
        for (LeaveRequestApproval s : stepRepository.findByStatusAndApproverUserIdIn(LeaveRequestApproval.PENDING, approvers)) {
            if (ApprovalRuleLevel.HR.equals(s.getApproverType())) continue;
            Optional<UUID> forWhom = userId.equals(s.getApproverUserId()) ? Optional.empty() : Optional.of(s.getApproverUserId());
            out.merge(s.getLeaveRequestId(), forWhom, (a, b) -> a.isEmpty() ? a : b);
        }
        return out;
    }

    /** Each request's levels, for display (absent = single-level request). */
    @Transactional(readOnly = true)
    public Map<UUID, List<LeaveApprovalStepDto>> stepsFor(Collection<UUID> requestIds) {
        if (requestIds.isEmpty()) return Map.of();
        List<LeaveRequestApproval> all = stepRepository.findByLeaveRequestIdInOrderByLevelNoAsc(requestIds);
        if (all.isEmpty()) return Map.of();
        Set<UUID> people = new HashSet<>();
        for (LeaveRequestApproval s : all) {
            if (s.getApproverUserId() != null) people.add(s.getApproverUserId());
            if (s.getActedBy() != null) people.add(s.getActedBy());
            if (s.getOnBehalfOf() != null) people.add(s.getOnBehalfOf());
        }
        Map<UUID, String> names = names(people);
        Map<UUID, List<LeaveApprovalStepDto>> out = new LinkedHashMap<>();
        for (LeaveRequestApproval s : all) {
            out.computeIfAbsent(s.getLeaveRequestId(), k -> new ArrayList<>()).add(new LeaveApprovalStepDto(
                    s.getLevelNo(), s.getApproverType(), ApprovalRuleService.LEAVE_LEVEL_TYPES.getOrDefault(s.getApproverType(), s.getApproverType()),
                    s.getApproverUserId() == null ? null : names.get(s.getApproverUserId()), s.getStatus(), s.getSlaHours(),
                    s.getActivatedAt(), s.getDueAt(), s.getActedBy() == null ? null : names.get(s.getActedBy()), s.getActedAt(),
                    s.getOnBehalfOf() == null ? null : names.get(s.getOnBehalfOf()), s.getNote()));
        }
        return out;
    }

    // ── SLA escalation ──

    /** Levels past their SLA on requests still pending, oldest first. */
    @Transactional(readOnly = true)
    public List<UUID> overdueStepIds(Instant now) {
        return stepRepository.findOverdueIds(now);
    }

    /**
     * One overdue level: it is ESCALATED and the next level takes over (HR when none is left, or when the next
     * levels would only be approved automatically — escalation never approves leave by itself). An HR level stays
     * with HR, and HR is reminded once. Returns false when the level was no longer overdue.
     */
    @Transactional
    public boolean escalate(UUID stepId, Instant now) {
        LeaveRequestApproval due = stepRepository.findById(stepId).orElse(null);
        if (due == null || !LeaveRequestApproval.PENDING.equals(due.getStatus()) || due.getDueAt() == null
                || due.getDueAt().isAfter(now)) {
            return false;
        }
        LeaveRequest r = leaveRequestRepository.findById(due.getLeaveRequestId()).orElse(null);
        if (r == null || !"PENDING".equals(r.getStatus())) return false;
        List<LeaveRequestApproval> steps = stepRepository.findByLeaveRequestIdOrderByLevelNoAsc(r.getId());
        LeaveRequestApproval step = byId(steps, stepId);
        String sla = step.getSlaHours() + "h";

        if (ApprovalRuleLevel.HR.equals(step.getApproverType())) {
            step.setDueAt(null);
            step.setNote("Not acted on within " + sla + "; HR reminded");
            stepRepository.save(step);
            auditService.log(null, "LEAVE_APPROVAL_ESCALATED", r.getId(), null, auditSnapshot.toJson(Map.of(
                    "level", step.getLevelNo(), "slaHours", step.getSlaHours(), "to", "HR (reminder)")));
            for (UUID hr : hrRecipients(r)) {
                notificationService.send(hr, "LEAVE_APPROVAL_ESCALATED", "Leave Approval Overdue",
                        name(r.getEmployeeUserId()) + "'s " + LeaveService.describe(r) + " request has waited for HR approval for more than "
                                + sla + ".", APPROVALS_LINK);
            }
            return true;
        }

        UUID overdueApprover = step.getApproverUserId();
        step.setStatus(LeaveRequestApproval.ESCALATED);
        step.setActedAt(now);
        step.setNote("Not acted on within " + sla);
        if (advance(r, steps, now)) {
            // The levels after it were approved automatically (same approver as an earlier level): escalation alone
            // must not approve the leave, so HR makes the final decision.
            steps.add(hrStep(r, steps, now, "Escalated to HR: level " + step.getLevelNo() + " was not acted on within " + sla));
        }
        stepRepository.saveAll(steps);
        LeaveRequestApproval next = current(steps).orElseThrow();
        auditService.log(null, "LEAVE_APPROVAL_ESCALATED", r.getId(), null, auditSnapshot.toJson(Map.of(
                "level", step.getLevelNo(), "slaHours", step.getSlaHours(), "toLevel", next.getLevelNo(),
                "to", next.getApproverUserId() != null ? next.getApproverUserId().toString() : next.getApproverType())));
        String what = name(r.getEmployeeUserId()) + "'s " + LeaveService.describe(r) + " request";
        String from = overdueApprover != null ? name(overdueApprover) : ApprovalRuleService.LEAVE_LEVEL_TYPES.get(step.getApproverType());
        notifyCurrent(r, steps, "LEAVE_APPROVAL_ESCALATED", "Leave Request Escalated to You",
                what + " was escalated to you: " + from + " did not act on it within " + sla + "." + levelSuffix(steps));
        if (overdueApprover != null) {
            notificationService.send(overdueApprover, "LEAVE_APPROVAL_ESCALATED", "Leave Request Escalated",
                    what + " was not acted on within " + sla + " and has moved to " + waitingOn(next) + ".", APPROVALS_LINK);
        }
        return true;
    }

    // ── Internals ──

    /**
     * Moves the chain on from its WAITING levels: levels nobody can take are skipped, levels whose approver already
     * approved are approved, and the first remaining one becomes PENDING (due after its SLA). When none remains the
     * chain is complete if something was approved and it didn't end on an escalation; otherwise HR is added.
     */
    boolean advance(LeaveRequest r, List<LeaveRequestApproval> steps, Instant now) {
        steps.sort(Comparator.comparingInt(LeaveRequestApproval::getLevelNo));
        for (LeaveRequestApproval s : steps) {
            if (!LeaveRequestApproval.WAITING.equals(s.getStatus())) continue;
            String skip = skipReason(r, s);
            if (skip != null) {
                s.setStatus(LeaveRequestApproval.SKIPPED);
                s.setActedAt(now);
                s.setNote(skip);
                continue;
            }
            LeaveRequestApproval earlier = approvedEarlierBySameApprover(steps, s);
            if (earlier != null) {
                s.setStatus(LeaveRequestApproval.APPROVED);
                s.setActedBy(earlier.getActedBy());
                s.setOnBehalfOf(earlier.getOnBehalfOf());
                s.setActedAt(now);
                s.setNote("Already approved at level " + earlier.getLevelNo());
                continue;
            }
            activate(s, now);
            return false;
        }
        LeaveRequestApproval lastDecided = null;
        boolean anyApproved = false;
        for (LeaveRequestApproval s : steps) {
            if (LeaveRequestApproval.APPROVED.equals(s.getStatus())) anyApproved = true;
            if (!LeaveRequestApproval.SKIPPED.equals(s.getStatus())) lastDecided = s;
        }
        boolean endedOnEscalation = lastDecided != null && LeaveRequestApproval.ESCALATED.equals(lastDecided.getStatus());
        if (anyApproved && !endedOnEscalation) return true;
        steps.add(hrStep(r, steps, now, endedOnEscalation
                ? "Escalated to HR: level " + lastDecided.getLevelNo() + " was not acted on within " + lastDecided.getSlaHours() + "h"
                : "No approver at the rule's levels, so HR decides"));
        return false;
    }

    private LeaveRequestApproval hrStep(LeaveRequest r, List<LeaveRequestApproval> steps, Instant now, String note) {
        int level = steps.stream().mapToInt(LeaveRequestApproval::getLevelNo).max().orElse(0) + 1;
        LeaveRequestApproval hr = LeaveRequestApproval.builder().leaveRequestId(r.getId()).levelNo(level)
                .approverType(ApprovalRuleLevel.HR).status(LeaveRequestApproval.WAITING).note(note).build();
        activate(hr, now);
        return hr;
    }

    private static void activate(LeaveRequestApproval s, Instant now) {
        s.setStatus(LeaveRequestApproval.PENDING);
        s.setActivatedAt(now);
        s.setDueAt(s.getSlaHours() != null ? now.plus(Duration.ofHours(s.getSlaHours())) : null);
    }

    /** Why nobody can take this level (null = someone can). HR levels are never skipped. */
    private String skipReason(LeaveRequest r, LeaveRequestApproval s) {
        if (ApprovalRuleLevel.HR.equals(s.getApproverType())) return null;
        UUID approver = s.getApproverUserId();
        if (approver == null) {
            return ApprovalRuleLevel.SKIP_LEVEL_MANAGER.equals(s.getApproverType())
                    ? "Skipped: no skip-level manager" : "Skipped: no reporting manager";
        }
        if (approver.equals(r.getEmployeeUserId())) return "Skipped: the approver is the requester";
        User user = userRepository.findById(approver).orElse(null);
        if (user == null || !user.isActive() || user.getDeletedAt() != null) return "Skipped: " + name(approver) + " is not active";
        if (!effectivePermissionService.hasAuthority(user, TEAM_AUTHORITY)) {
            return "Skipped: " + name(approver) + " can't approve leave";
        }
        return null;
    }

    /** An earlier level approved by this level's approver (for an HR level: by anyone holding leave:APPROVE:ALL). */
    private LeaveRequestApproval approvedEarlierBySameApprover(List<LeaveRequestApproval> steps, LeaveRequestApproval s) {
        for (LeaveRequestApproval e : steps) {
            if (e.getLevelNo() >= s.getLevelNo() || !LeaveRequestApproval.APPROVED.equals(e.getStatus()) || e.getActedBy() == null) continue;
            if (ApprovalRuleLevel.HR.equals(s.getApproverType())) {
                if (userRepository.findById(e.getActedBy()).map(u -> effectivePermissionService.hasAuthority(u, OVERRIDE_AUTHORITY)).orElse(false)) {
                    return e;
                }
            } else if (s.getApproverUserId() != null
                    && (s.getApproverUserId().equals(e.getActedBy()) || s.getApproverUserId().equals(e.getOnBehalfOf()))) {
                return e;
            }
        }
        return null;
    }

    private static void closeOpen(List<LeaveRequestApproval> steps, Instant now, String note) {
        for (LeaveRequestApproval s : steps) {
            if (LeaveRequestApproval.PENDING.equals(s.getStatus()) || LeaveRequestApproval.WAITING.equals(s.getStatus())) {
                s.setStatus(LeaveRequestApproval.CLOSED);
                s.setActedAt(now);
                s.setDueAt(null);
                if (s.getNote() == null) s.setNote(truncate(note));
            }
        }
    }

    private static Optional<LeaveRequestApproval> current(List<LeaveRequestApproval> steps) {
        return steps.stream().filter(s -> LeaveRequestApproval.PENDING.equals(s.getStatus())).findFirst();
    }

    private static LeaveRequestApproval byId(List<LeaveRequestApproval> steps, UUID id) {
        return steps.stream().filter(s -> s.getId() != null && s.getId().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Approval level not found"));
    }

    private void notifyCurrent(LeaveRequest r, List<LeaveRequestApproval> steps, String type, String title, String message) {
        current(steps).ifPresent(s -> recipients(r, s).forEach(id -> notificationService.send(id, type, title, message, APPROVALS_LINK)));
    }

    /** The level's approver and their delegate today; for HR, the HR approvers (never the requester). */
    private List<UUID> recipients(LeaveRequest r, LeaveRequestApproval s) {
        if (ApprovalRuleLevel.HR.equals(s.getApproverType())) return hrRecipients(r);
        if (s.getApproverUserId() == null) return List.of();
        Set<UUID> out = new LinkedHashSet<>();
        out.add(s.getApproverUserId());
        UUID delegate = delegationService.activeDelegates(List.of(s.getApproverUserId()), delegationService.today())
                .get(s.getApproverUserId());
        if (delegate != null) out.add(delegate);
        out.remove(r.getEmployeeUserId());
        return List.copyOf(out);
    }

    /** HR Admins (as for other HR-routed requests); anyone holding leave:APPROVE:ALL when there are none. */
    private List<UUID> hrRecipients(LeaveRequest r) {
        Set<UUID> ids = new LinkedHashSet<>(userRepository.findActiveHrAdminUserIds());
        if (ids.isEmpty()) ids.addAll(effectivePermissionService.activeUserIdsWithAuthority("leave", "APPROVE", "ALL"));
        ids.remove(r.getEmployeeUserId());
        return List.copyOf(ids);
    }

    /** " Level 2 of 3." for the current level, or "" for a single level. */
    private static String levelSuffix(List<LeaveRequestApproval> steps) {
        Optional<LeaveRequestApproval> cur = current(steps);
        if (cur.isEmpty() || steps.size() < 2) return "";
        return " Level " + cur.get().getLevelNo() + " of " + steps.size() + ".";
    }

    private String waitingOn(LeaveRequestApproval s) {
        if (ApprovalRuleLevel.HR.equals(s.getApproverType())) return "HR";
        return s.getApproverUserId() == null ? "the next approver" : name(s.getApproverUserId());
    }

    private UUID currentManager(UUID employeeUserId) {
        return historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeUserId)
                .map(EmployeeManagerHistory::getManagerUserId).orElse(null);
    }

    private Map<UUID, String> names(Collection<UUID> ids) {
        Map<UUID, String> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        for (Employee e : employeeRepository.findAllById(ids)) out.put(e.getUserId(), e.getFullName());
        for (UUID id : ids) {
            if (!out.containsKey(id)) out.put(id, userRepository.findById(id).map(User::getEmail).orElse("Unknown"));
        }
        return out;
    }

    private String name(UUID id) {
        return names(List.of(id)).get(id);
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() <= 300 ? s : s.substring(0, 297) + "...";
    }
}
