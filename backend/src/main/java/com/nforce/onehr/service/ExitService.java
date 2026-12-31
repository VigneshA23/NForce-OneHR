package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.*;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.entity.ExitClearanceTask;
import com.nforce.onehr.entity.ExitEvent;
import com.nforce.onehr.entity.ExitSettings;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ExitCaseRepository;
import com.nforce.onehr.repository.ExitClearanceTaskRepository;
import com.nforce.onehr.repository.ExitEventRepository;
import com.nforce.onehr.repository.ExitSettingsRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Exit management: resignation, manager review, HR approval and withdrawal.
 *
 * <pre>
 *   PENDING_MANAGER --approve--> PENDING_HR --HR approve--> APPROVED (serving notice, LWD locked, clearance created)
 *        |   ^--hold--> UNDER_DISCUSSION --(approve / reject)--^
 *        +--reject--> REJECTED
 *   withdraw: before approval -> WITHDRAWN at once; after approval -> manager, then HR, then WITHDRAWN
 * </pre>
 * Three audiences, three scopes: the employee (own case only, identity from the token), the reporting
 * line (direct and indirect reportees) and HR ({@code exit_management:*:ALL}). Every method that takes a
 * case id checks the caller's relationship to that case in here, so a guessed id is a 403.
 */
@Service
@RequiredArgsConstructor
public class ExitService {

    public static final String VIEW_ALL = "exit_management:VIEW:ALL";
    public static final String APPROVE_ALL = "exit_management:APPROVE:ALL";
    private static final List<String> ACTIVE = List.of(ExitCase.PENDING_MANAGER, ExitCase.UNDER_DISCUSSION,
            ExitCase.PENDING_HR, ExitCase.APPROVED, ExitCase.CLEARANCE_COMPLETED);
    private static final long MAX_LETTER_BYTES = 5L * 1024 * 1024;
    /** Timeline notes the employee may read on their own exit; every other note is for management and HR. */
    private static final Set<String> OWN_NOTES = Set.of("SUBMITTED", "ROUTED_TO_HR", "HR_APPROVED", "HR_REJECTED", "LWD_CHANGED",
            "PAST_LWD_CONFIRMED", "ESCALATED", "WITHDRAWN", "WITHDRAWAL_REQUESTED", "WITHDRAWAL_APPROVED", "WITHDRAWAL_HR_REJECTED",
            "INITIATED", "FNF_HOLD", "ACCESS_REVOKE_SCHEDULED", "CLEARANCE_CLEARED", "CLEARANCE_REOPENED", "CLEARANCE_COMPLETED",
            "ASSET_RETURNED", "INTERVIEW_SUBMITTED", "LETTERS_GENERATED", "EXITED", "COMPLETED");
    /** Working steps of the settlement: the employee gets the finished statement, not each draft. */
    private static final Set<String> SETTLEMENT_WORKINGS = Set.of("FNF_CALCULATED", "FNF_LINE_ADDED", "FNF_LINE_REMOVED", "FNF_REOPENED");
    /** Notes that carry the resignation reason, a dues amount or a settlement figure: not for managers further up the line. */
    private static final Set<String> RESTRICTED_NOTES = Set.of("WITHDRAWN", "WITHDRAWAL_REQUESTED", "NOTICE_CALCULATED", "SHORTFALL_WAIVED",
            "FNF_CALCULATED", "FNF_LINE_ADDED", "FNF_LINE_REMOVED", "FNF_FINALIZED", "FNF_REOPENED", "FNF_RELEASED",
            "CLEARANCE_DUES_FOUND", "ASSET_LOST", "ASSET_DAMAGED");
    private static final Set<String> LETTER_EXTENSIONS = Set.of("pdf", "doc", "docx", "png", "jpg", "jpeg");

    private final ExitCaseRepository caseRepository;
    private final ExitEventRepository eventRepository;
    private final ExitClearanceTaskRepository clearanceRepository;
    private final ExitSettingsRepository settingsRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final LeaveBalanceRepository leaveBalanceRepository;
    private final UserRepository userRepository;
    private final EffectivePermissionService permissionService;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final ExitNoticeService noticeService;
    private final ExitClearanceService clearanceService;
    private final ExitAccessService exitAccessService;
    private final AssetService assetService;

    // ================================================================== access / settings

    @Transactional(readOnly = true)
    public ExitAccess access(String email) {
        User user = user(email);
        boolean org = permissionService.hasAuthority(user, VIEW_ALL);
        boolean team = !historyRepository.findCurrentDirectReportIds(user.getId()).isEmpty();
        String def = org ? "org" : team ? "team" : "my-request";
        return new ExitAccess(def, true, team, org);
    }

    @Transactional(readOnly = true)
    public SettingsDto settings() {
        return toDto(loadSettings());
    }

    @Transactional
    public SettingsDto updateSettings(UpdateSettingsRequest req, String email) {
        User actor = user(email);
        ExitSettings s = loadSettings();
        String before = settingsSnapshot(s);
        s.setNoticeDaysConfirmed(req.noticeDaysConfirmed());
        s.setNoticeDaysProbation(req.noticeDaysProbation());
        s.setManagerSlaDays(req.managerSlaDays());
        s.setBuyoutBasis(req.buyoutBasis() == null ? ExitNoticeService.BASIC : req.buyoutBasis());
        s.setAllowLeaveAdjustment(req.allowLeaveAdjustment());
        s.setLeaveAdjustTypeId(req.leaveAdjustTypeId());
        if (req.retirementAge() != null) s.setRetirementAge(req.retirementAge());
        if (req.interviewWindowDays() != null) s.setInterviewWindowDays(req.interviewWindowDays());
        if (req.encashBasis() != null) s.setEncashBasis(req.encashBasis());
        if (req.encashDivisor() != null) s.setEncashDivisor(req.encashDivisor());
        s.setEncashMaxDays(req.encashMaxDays());
        if (req.gratuityEnabled() != null) s.setGratuityEnabled(req.gratuityEnabled());
        if (req.gratuityMinYears() != null) s.setGratuityMinYears(req.gratuityMinYears());
        if (req.gratuityRoundUpDays() != null) s.setGratuityRoundUpDays(req.gratuityRoundUpDays());
        if (req.gratuityDivisor() != null) s.setGratuityDivisor(req.gratuityDivisor());
        if (req.gratuityDays() != null) s.setGratuityDays(req.gratuityDays());
        if (req.gratuityCap() != null) s.setGratuityCap(req.gratuityCap());
        if (req.fnfPaymentDays() != null) s.setFnfPaymentDays(req.fnfPaymentDays());
        if (req.exAccessDays() != null) s.setExAccessDays(req.exAccessDays());
        if (req.reasonCodes() != null) {
            s.setReasonCodes(req.reasonCodes().stream().filter(x -> x != null && !x.isBlank()).map(x -> x.trim().toUpperCase(Locale.ROOT).replace(",", ""))
                    .distinct().collect(java.util.stream.Collectors.joining(",")));
        }
        s.setUpdatedBy(actor.getId());
        settingsRepository.save(s);
        auditService.log(actor.getId(), "EXIT_SETTINGS_UPDATED", actor.getId(), before, settingsSnapshot(s));
        return toDto(s);
    }

    /** Old/new value for the audit log (US-E14). */
    static String settingsSnapshot(ExitSettings s) {
        return "{\"noticeDaysConfirmed\":" + s.getNoticeDaysConfirmed() + ",\"noticeDaysProbation\":" + s.getNoticeDaysProbation()
                + ",\"managerSlaDays\":" + s.getManagerSlaDays() + ",\"buyoutBasis\":\"" + s.getBuyoutBasis()
                + "\",\"allowLeaveAdjustment\":" + s.isAllowLeaveAdjustment() + ",\"leaveAdjustTypeId\":\"" + s.getLeaveAdjustTypeId()
                + "\",\"retirementAge\":" + s.getRetirementAge() + ",\"interviewWindowDays\":" + s.getInterviewWindowDays()
                + ",\"encashBasis\":\"" + s.getEncashBasis() + "\",\"encashDivisor\":" + s.getEncashDivisor()
                + ",\"encashMaxDays\":\"" + s.getEncashMaxDays() + "\",\"gratuityEnabled\":" + s.isGratuityEnabled()
                + ",\"gratuityMinYears\":" + s.getGratuityMinYears() + ",\"gratuityRoundUpDays\":" + s.getGratuityRoundUpDays()
                + ",\"gratuityDivisor\":" + s.getGratuityDivisor() + ",\"gratuityDays\":" + s.getGratuityDays()
                + ",\"gratuityCap\":\"" + s.getGratuityCap() + "\",\"fnfPaymentDays\":" + s.getFnfPaymentDays()
                + ",\"exAccessDays\":" + s.getExAccessDays() + ",\"reasonCodes\":\"" + s.getReasonCodes() + "\"}";
    }

    // ================================================================== employee: my exit, resign, withdraw

    @Transactional(readOnly = true)
    public MyExit mine(String email) {
        Employee me = employee(email);
        LocalDate today = LocalDate.now();
        List<ExitCase> all = caseRepository.findByEmployeeUserIdOrderByCreatedAtDesc(me.getUserId());
        Optional<ExitCase> active = all.stream().filter(ExitCase::isActive).findFirst();
        View view = view(all, me.getUserId());
        ExitCaseDetail detail = active.map(c -> detail(c, view)).orElse(null);
        List<ExitCaseDto> history = all.stream().filter(c -> active.isEmpty() || !c.getId().equals(active.get().getId()))
                .map(c -> toDto(c, view)).toList();
        return new MyExit(detail, history, active.isEmpty(), preview(me, today));
    }

    @Transactional(readOnly = true)
    public ResignPreview preview(String email) {
        return preview(employee(email), LocalDate.now());
    }

    @Transactional
    public ExitCaseDetail resign(ResignRequest req, MultipartFile letter, String email) {
        Employee me = employee(email);
        if (!me.getUser().isActive()) throw new IllegalStateException("Your account is not active");
        if (caseRepository.findFirstByEmployeeUserIdAndStatusIn(me.getUserId(), ACTIVE).isPresent()) {
            throw new IllegalStateException("You already have an active exit request");
        }
        LocalDate today = LocalDate.now();
        ResignPreview p = preview(me, today);
        if (req.requestedLwd() != null && (req.requestedLwd().isBefore(today) || req.requestedLwd().isAfter(p.calculatedLwd()))) {
            throw new IllegalArgumentException("Requested last working day must be between today and " + p.calculatedLwd());
        }

        Optional<UUID> managerId = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(me.getUserId())
                .map(EmployeeManagerHistory::getManagerUserId);
        ExitCase c = ExitCase.builder()
                .employeeUserId(me.getUserId())
                .approverUserId(managerId.orElse(null))
                .status(managerId.isPresent() ? ExitCase.PENDING_MANAGER : ExitCase.PENDING_HR)
                .reasonCategory(req.reasonCategory())
                .reasonDetail(req.reasonDetail().trim())
                .resignationDate(today)
                .probation(p.probation())
                .noticeDays(p.noticeDays())
                .calculatedLwd(p.calculatedLwd())
                .requestedLwd(req.requestedLwd())
                .personalEmail(req.personalEmail().trim())
                .personalPhone(req.personalPhone().trim())
                .build();
        attachLetter(c, letter);
        c = caseRepository.save(c);

        event(c, "SUBMITTED", "Resignation submitted" + (c.getRequestedLwd() != null ? " with requested LWD " + c.getRequestedLwd() : ""), me.getUserId());
        if (managerId.isEmpty()) event(c, "ROUTED_TO_HR", "No reporting manager - routed to HR", null);
        auditService.log(me.getUserId(), "EXIT_RESIGNATION_SUBMITTED", c.getId());

        String name = me.getFullName();
        if (managerId.isPresent()) {
            notify(managerId.get(), "EXIT_SUBMITTED", "Resignation submitted",
                    name + " has submitted a resignation for your review.", "/exit/team");
        }
        notifyHr(c, "EXIT_SUBMITTED", "Resignation submitted", name + " has submitted a resignation.", me.getUserId());
        return detail(c, view(List.of(c), me.getUserId()));
    }

    @Transactional
    public ExitCaseDetail withdraw(WithdrawRequest req, String email) {
        Employee me = employee(email);
        ExitCase c = caseRepository.findFirstByEmployeeUserIdAndStatusIn(me.getUserId(), ACTIVE)
                .orElseThrow(() -> new IllegalStateException("You have no active exit request to withdraw"));
        LocalDate today = LocalDate.now();
        String reason = req.reason().trim();

        if (!c.isApprovedPhase()) {
            // Not approved yet: nothing to unwind, the case simply closes.
            c.setStatus(ExitCase.WITHDRAWN);
            c.setWithdrawalReason(reason);
            c.setWithdrawalRequestedAt(LocalDateTime.now());
            c.setClosedAt(LocalDateTime.now());
            caseRepository.save(c);
            event(c, "WITHDRAWN", reason, me.getUserId());
            auditService.log(me.getUserId(), "EXIT_WITHDRAWN", c.getId());
            if (c.getApproverUserId() != null) {
                notify(c.getApproverUserId(), "EXIT_WITHDRAWN", "Resignation withdrawn", me.getFullName() + " withdrew their resignation.", "/exit/team");
            }
            notifyHr(c, "EXIT_WITHDRAWN", "Resignation withdrawn", me.getFullName() + " withdrew their resignation.", me.getUserId());
            return detail(c, view(List.of(c), me.getUserId()));
        }

        if (c.getFinalLwd() != null && today.isAfter(c.getFinalLwd())) {
            throw new IllegalStateException("The last working day has passed; the resignation can no longer be withdrawn");
        }
        if (!ExitCase.WD_NONE.equals(c.getWithdrawalStatus())) {
            throw new IllegalStateException("A withdrawal request has already been raised for this exit");
        }
        c.setWithdrawalReason(reason);
        c.setWithdrawalRequestedAt(LocalDateTime.now());
        c.setWithdrawalStatus(c.getApproverUserId() != null ? ExitCase.WD_PENDING_MANAGER : ExitCase.WD_PENDING_HR);
        caseRepository.save(c);
        event(c, "WITHDRAWAL_REQUESTED", reason, me.getUserId());
        auditService.log(me.getUserId(), "EXIT_WITHDRAWAL_REQUESTED", c.getId());
        if (c.getApproverUserId() != null) {
            notify(c.getApproverUserId(), "EXIT_WITHDRAWAL_REQUESTED", "Withdrawal requested",
                    me.getFullName() + " has asked to withdraw their approved resignation.", "/exit/team");
        } else {
            notifyHr(c, "EXIT_WITHDRAWAL_REQUESTED", "Withdrawal requested",
                    me.getFullName() + " has asked to withdraw their approved resignation.", me.getUserId());
        }
        return detail(c, view(List.of(c), me.getUserId()));
    }

    /** The resignation letter, for the employee, the manager handling the exit, or HR. */
    @Transactional(readOnly = true)
    public Letter letter(UUID caseId, String email) {
        User viewer = user(email);
        ExitCase c = load(caseId);
        assertCanReadLetter(c, viewer);
        if (c.getLetterContent() == null) throw new java.util.NoSuchElementException("No resignation letter was uploaded");
        return new Letter(c.getLetterName(), c.getLetterType(), c.getLetterContent());
    }

    public record Letter(String name, String contentType, byte[] content) {}

    // ================================================================== manager: team view and review

    @Transactional(readOnly = true)
    public List<ExitCaseDto> team(String email) {
        User viewer = user(email);
        Set<UUID> reportees = reporteeTree(viewer.getId());
        if (reportees.isEmpty()) return List.of();
        List<ExitCase> cases = caseRepository.findByEmployeeUserIdInOrderByCreatedAtDesc(reportees);
        View view = view(cases, viewer.getId());
        return cases.stream().map(c -> toDto(c, view)).toList();
    }

    @Transactional(readOnly = true)
    public ExitCaseDetail teamCase(UUID caseId, String email) {
        User viewer = user(email);
        ExitCase c = load(caseId);
        assertInTeam(c, viewer);
        return detail(c, view(List.of(c), viewer.getId()));
    }

    @Transactional
    public ExitCaseDetail managerDecide(UUID caseId, ManagerDecisionRequest req, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertCanReview(c, actor);
        if (!ExitCase.PENDING_MANAGER.equals(c.getStatus()) && !ExitCase.UNDER_DISCUSSION.equals(c.getStatus())) {
            throw new IllegalStateException("This resignation is not awaiting manager review");
        }
        String comment = trimToNull(req.comment());
        if (req.rehireEligible() != null) c.setRehireEligible(req.rehireEligible());
        if (req.shortfallRecommendation() != null) c.setShortfallRecommendation(shortfallChoice(req.shortfallRecommendation()));
        Employee emp = employeeByUserId(c.getEmployeeUserId());

        switch (req.action()) {
            case "APPROVE" -> {
                LocalDate lwd = req.lwd() != null ? req.lwd()
                        : c.getRequestedLwd() != null ? c.getRequestedLwd() : c.getCalculatedLwd();
                if (lwd.isBefore(c.getResignationDate())) {
                    throw new IllegalArgumentException("Last working day cannot be before the resignation date");
                }
                c.setManagerLwd(lwd);
                c.setManagerDecision("APPROVED");
                c.setManagerComment(comment);
                c.setManagerDecidedAt(LocalDateTime.now());
                c.setStatus(ExitCase.PENDING_HR);
                event(c, "MANAGER_APPROVED", join("LWD " + lwd, comment), actor.getId());
                notify(c.getEmployeeUserId(), "EXIT_MANAGER_APPROVED", "Resignation approved by manager",
                        "Your manager approved your resignation. It is now with HR.", "/exit/my-request");
                notifyHr(c, "EXIT_PENDING_HR", "Resignation awaiting HR approval", emp.getFullName() + "'s resignation is ready for HR approval.", actor.getId());
            }
            case "HOLD" -> {
                if (comment == null) throw new IllegalArgumentException("A note is required to hold for a retention discussion");
                c.setManagerDecision("HOLD");
                c.setManagerComment(comment);
                c.setManagerDecidedAt(LocalDateTime.now());
                c.setStatus(ExitCase.UNDER_DISCUSSION);
                event(c, "MANAGER_HOLD", comment, actor.getId());
                notify(c.getEmployeeUserId(), "EXIT_UNDER_DISCUSSION", "Retention discussion",
                        "Your manager wants to discuss your resignation: " + comment, "/exit/my-request");
            }
            default -> {
                if (comment == null) throw new IllegalArgumentException("A comment is required to reject a resignation");
                c.setManagerDecision("REJECTED");
                c.setManagerComment(comment);
                c.setManagerDecidedAt(LocalDateTime.now());
                c.setStatus(ExitCase.REJECTED);
                c.setClosedAt(LocalDateTime.now());
                event(c, "MANAGER_REJECTED", comment, actor.getId());
                notify(c.getEmployeeUserId(), "EXIT_REJECTED", "Resignation not accepted",
                        "Your manager did not accept your resignation: " + comment, "/exit/my-request");
            }
        }
        caseRepository.save(c);
        auditService.log(actor.getId(), "EXIT_MANAGER_" + req.action(), c.getId());
        return detail(c, view(List.of(c), actor.getId()));
    }

    @Transactional
    public ExitCaseDetail managerWithdrawalDecision(UUID caseId, WithdrawalDecisionRequest req, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        if (!actor.getId().equals(c.getApproverUserId())) throw new AccessDeniedException("Access denied");
        if (!c.isApprovedPhase() || !ExitCase.WD_PENDING_MANAGER.equals(c.getWithdrawalStatus())) {
            throw new IllegalStateException("No withdrawal request is awaiting manager review");
        }
        String comment = trimToNull(req.comment());
        c.setWithdrawalManagerComment(comment);
        if (req.approve()) {
            c.setWithdrawalStatus(ExitCase.WD_PENDING_HR);
            event(c, "WITHDRAWAL_MANAGER_APPROVED", comment, actor.getId());
            notifyHr(c, "EXIT_WITHDRAWAL_PENDING_HR", "Withdrawal awaiting HR approval", "A withdrawal request is ready for HR approval.", actor.getId());
        } else {
            if (comment == null) throw new IllegalArgumentException("A comment is required to reject a withdrawal");
            c.setWithdrawalStatus(ExitCase.WD_REJECTED);
            event(c, "WITHDRAWAL_MANAGER_REJECTED", comment, actor.getId());
            notify(c.getEmployeeUserId(), "EXIT_WITHDRAWAL_REJECTED", "Withdrawal not approved", "Your manager did not approve the withdrawal: " + comment, "/exit/my-request");
        }
        caseRepository.save(c);
        auditService.log(actor.getId(), req.approve() ? "EXIT_WITHDRAWAL_MANAGER_APPROVED" : "EXIT_WITHDRAWAL_MANAGER_REJECTED", c.getId());
        return detail(c, view(List.of(c), actor.getId()));
    }

    // ================================================================== HR: org view and approval

    @Transactional(readOnly = true)
    public List<ExitCaseDto> orgCases(String status, String q, String email) {
        User viewer = user(email);
        List<ExitCase> cases = status == null || status.isBlank()
                ? caseRepository.findAllByOrderByCreatedAtDesc()
                : caseRepository.findAllByOrderByCreatedAtDesc().stream().filter(c -> status.equals(c.getStatus())).toList();
        View view = view(cases, viewer.getId());
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        return cases.stream().map(c -> toDto(c, view))
                .filter(d -> needle.isEmpty()
                        || (d.employeeName() != null && d.employeeName().toLowerCase(Locale.ROOT).contains(needle))
                        || (d.employeeCode() != null && d.employeeCode().toLowerCase(Locale.ROOT).contains(needle)))
                .toList();
    }

    @Transactional(readOnly = true)
    public ExitCaseDetail orgCase(UUID caseId, String email) {
        User viewer = user(email);
        return detail(load(caseId), view(List.of(load(caseId)), viewer.getId()));
    }

    @Transactional(readOnly = true)
    public Dashboard dashboard() {
        List<ExitCase> all = caseRepository.findAll();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (String s : List.of(ExitCase.PENDING_MANAGER, ExitCase.UNDER_DISCUSSION, ExitCase.PENDING_HR, ExitCase.APPROVED,
                ExitCase.CLEARANCE_COMPLETED, ExitCase.REJECTED, ExitCase.WITHDRAWN, ExitCase.COMPLETED)) {
            byStatus.put(s, all.stream().filter(c -> s.equals(c.getStatus())).count());
        }
        long escalated = all.stream().filter(c -> c.getEscalatedAt() != null && ExitCase.PENDING_MANAGER.equals(c.getStatus())).count();
        long wd = all.stream().filter(c -> ExitCase.WD_PENDING_HR.equals(c.getWithdrawalStatus())
                || ExitCase.WD_PENDING_MANAGER.equals(c.getWithdrawalStatus())).count();
        return new Dashboard(all.stream().filter(ExitCase::isActive).count(),
                byStatus.get(ExitCase.PENDING_MANAGER), byStatus.get(ExitCase.UNDER_DISCUSSION),
                byStatus.get(ExitCase.PENDING_HR), byStatus.get(ExitCase.APPROVED) + byStatus.get(ExitCase.CLEARANCE_COMPLETED), escalated, wd, byStatus);
    }

    @Transactional
    public ExitCaseDetail hrApprove(UUID caseId, HrApproveRequest req, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertNotOwn(c, actor);
        if (!hrCanDecide(c)) throw new IllegalStateException("This resignation is not awaiting HR approval");

        LocalDate baseline = c.getManagerLwd() != null ? c.getManagerLwd()
                : c.getRequestedLwd() != null ? c.getRequestedLwd() : c.getCalculatedLwd();
        LocalDate finalLwd = req.finalLwd() != null ? req.finalLwd() : baseline;
        String comment = trimToNull(req.comment());
        boolean changed = !finalLwd.equals(baseline);
        if (changed && comment == null) {
            throw new IllegalArgumentException("A comment is required when the last working day differs from the manager-approved date");
        }
        if (finalLwd.isBefore(c.getResignationDate())) {
            throw new IllegalArgumentException("Last working day cannot be before the resignation date");
        }
        LocalDate today = LocalDate.now();
        boolean past = finalLwd.isBefore(today);
        if (past && !req.confirmPastLwd()) {
            throw new IllegalStateException("The last working day is in the past. Confirm to approve it anyway.");
        }

        if (req.exitType() != null) c.setExitType(req.exitType());
        if (req.reasonCode() != null) c.setReasonCode(reasonCode(req.reasonCode(), c.getReasonCode(), loadSettings()));
        if (req.shortfallDecision() != null) c.setShortfallDecision(shortfallChoice(req.shortfallDecision()));
        c.setHrComment(comment);
        finalizeApproval(c, finalLwd, actor, "WAIVE".equals(req.shortfallDecision()), req.waiverReason(), req.adjustLeave() == null || req.adjustLeave());
        event(c, "HR_APPROVED", join("LWD " + finalLwd, comment), actor.getId());
        if (changed) event(c, "LWD_CHANGED", "From " + baseline + " to " + finalLwd + ": " + comment, actor.getId());
        if (past) event(c, "PAST_LWD_CONFIRMED", "Approved with a last working day in the past (" + finalLwd + ")", actor.getId());
        auditService.log(actor.getId(), past ? "EXIT_HR_APPROVED_PAST_LWD" : "EXIT_HR_APPROVED", c.getId());

        String msg = "HR approved your exit. Your last working day is " + finalLwd + ".";
        notify(c.getEmployeeUserId(), "EXIT_APPROVED", "Resignation approved", msg, "/exit/my-request");
        if (c.getApproverUserId() != null && changed) {
            notify(c.getApproverUserId(), "EXIT_LWD_CHANGED", "Last working day changed by HR",
                    "HR set the last working day to " + finalLwd + " (you approved " + baseline + ").", "/exit/team");
        }
        return detail(c, view(List.of(c), actor.getId()));
    }

    @Transactional
    public ExitCaseDetail hrReject(UUID caseId, CommentRequest req, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertNotOwn(c, actor);
        if (!hrCanDecide(c)) throw new IllegalStateException("This resignation is not awaiting HR approval");
        c.setHrComment(req.comment().trim());
        c.setHrDecidedBy(actor.getId());
        c.setHrDecidedAt(LocalDateTime.now());
        c.setStatus(ExitCase.REJECTED);
        c.setClosedAt(LocalDateTime.now());
        caseRepository.save(c);
        event(c, "HR_REJECTED", c.getHrComment(), actor.getId());
        auditService.log(actor.getId(), "EXIT_HR_REJECTED", c.getId());
        notify(c.getEmployeeUserId(), "EXIT_REJECTED", "Resignation not approved", "HR did not approve the resignation: " + c.getHrComment(), "/exit/my-request");
        return detail(c, view(List.of(c), actor.getId()));
    }

    @Transactional
    public ExitCaseDetail hrWithdrawalDecision(UUID caseId, WithdrawalDecisionRequest req, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertNotOwn(c, actor);
        if (!c.isApprovedPhase() || !ExitCase.WD_PENDING_HR.equals(c.getWithdrawalStatus())) {
            throw new IllegalStateException("No withdrawal request is awaiting HR approval");
        }
        String comment = trimToNull(req.comment());
        c.setWithdrawalHrComment(comment);
        if (req.approve()) {
            c.setStatus(ExitCase.WITHDRAWN);
            c.setClosedAt(LocalDateTime.now());
            c.setLwdLocked(false);
            cancelClearance(c);
            noticeService.release(c);
            Employee emp = employeeByUserId(c.getEmployeeUserId());
            if (c.getFinalLwd() != null && c.getFinalLwd().equals(emp.getLastWorkingDay())) emp.setLastWorkingDay(null);
            emp.setNoticePeriodStartDate(null);
            employeeRepository.save(emp);
            event(c, "WITHDRAWAL_APPROVED", comment, actor.getId());
            notify(c.getEmployeeUserId(), "EXIT_WITHDRAWAL_APPROVED", "Withdrawal approved", "Your resignation is withdrawn. You remain an active employee.", "/exit/my-request");
            if (c.getApproverUserId() != null) {
                notify(c.getApproverUserId(), "EXIT_WITHDRAWAL_APPROVED", "Resignation withdrawn", "An approved resignation on your team was withdrawn.", "/exit/team");
            }
        } else {
            if (comment == null) throw new IllegalArgumentException("A comment is required to reject a withdrawal");
            c.setWithdrawalStatus(ExitCase.WD_REJECTED);
            event(c, "WITHDRAWAL_HR_REJECTED", comment, actor.getId());
            notify(c.getEmployeeUserId(), "EXIT_WITHDRAWAL_REJECTED", "Withdrawal not approved", "HR did not approve the withdrawal: " + comment, "/exit/my-request");
        }
        caseRepository.save(c);
        auditService.log(actor.getId(), req.approve() ? "EXIT_WITHDRAWAL_APPROVED" : "EXIT_WITHDRAWAL_HR_REJECTED", c.getId());
        return detail(c, view(List.of(c), actor.getId()));
    }

    /** HR starts an exit for an employee (termination, retirement, ...): approved at once with the given LWD. */
    @Transactional
    public ExitCaseDetail initiate(InitiateRequest req, String email) {
        return initiate(req, null, email);
    }

    /**
     * US-E07. The case skips employee submission and is approved straight away ("serving notice", or "immediate" when
     * the LWD is today). Retirement defaults the LWD from date of birth + retirement age; absconding keeps the employee
     * un-notified and holds F&amp;F until HR releases it; termination with immediate effect ends access right away.
     */
    @Transactional
    public ExitCaseDetail initiate(InitiateRequest req, MultipartFile letter, String email) {
        User actor = user(email);
        Employee emp = employeeByUserId(req.employeeUserId());
        if (emp.getUserId().equals(actor.getId())) throw new AccessDeniedException("Access denied");
        if (caseRepository.findFirstByEmployeeUserIdAndStatusIn(emp.getUserId(), ACTIVE).isPresent()) {
            throw new IllegalStateException("This employee already has an active exit");
        }
        LocalDate today = LocalDate.now();
        String type = req.exitType();
        boolean absconding = "ABSCONDING".equals(type);
        boolean immediateEffect = req.immediateEffect() && "TERMINATION".equals(type);
        ExitSettings st = loadSettings();

        LocalDate lwd = req.lwd();
        if (lwd == null && "RETIREMENT".equals(type)) lwd = retirementDateOf(emp, st).retirementDate();
        if (lwd == null && immediateEffect) lwd = today;
        if (lwd == null) throw new IllegalArgumentException("The last working day is required");
        if (immediateEffect && lwd.isAfter(today)) {
            throw new IllegalArgumentException("With immediate effect the last working day must be today or earlier");
        }
        LocalDate noticeDate = req.noticeDate() != null ? req.noticeDate() : today;
        if (noticeDate.isAfter(lwd)) throw new IllegalArgumentException("The notice date cannot be after the last working day");
        if (absconding) {
            if (req.absentSince() == null) throw new IllegalArgumentException("Absent since date is required for absconding");
            if (req.absentSince().isAfter(today)) throw new IllegalArgumentException("Absent since date cannot be in the future");
        }
        boolean past = lwd.isBefore(today);
        if (past && !req.confirmPastLwd()) {
            throw new IllegalStateException("The last working day is in the past. Confirm to proceed anyway.");
        }

        // The notice policy applies to terminations and absconding; for retirement, contract end and death there is nothing to recover.
        boolean probation = isProbation(emp, noticeDate);
        int policy = probation ? st.getNoticeDaysProbation() : st.getNoticeDaysConfirmed();
        boolean policyApplies = "TERMINATION".equals(type) || absconding;
        int noticeDays = policyApplies ? policy : Math.max(0, ExitNoticeService.served(noticeDate, lwd));

        String dates = req.noticesSentDates() == null ? null : req.noticesSentDates().stream().filter(java.util.Objects::nonNull)
                .sorted().map(LocalDate::toString).collect(java.util.stream.Collectors.joining(","));
        ExitCase c = ExitCase.builder()
                .employeeUserId(emp.getUserId())
                .approverUserId(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(emp.getUserId())
                        .map(EmployeeManagerHistory::getManagerUserId).orElse(null))
                .status(ExitCase.PENDING_HR)
                .exitType(type)
                .reasonCategory("OTHER")
                .reasonDetail(req.reasonDetail().trim())
                .reasonCode(reasonCode(req.reasonCode(), null, st))
                .resignationDate(noticeDate)
                .probation(probation)
                .noticeDays(noticeDays)
                .calculatedLwd(lwd)
                .shortfallDecision(shortfallChoice(req.shortfallDecision()))
                .initiatedByHr(true)
                .immediateEffect(immediateEffect)
                .absentSince(absconding ? req.absentSince() : null)
                .noticesSentDates(absconding && dates != null && !dates.isBlank() ? dates : null)
                .fnfHold(absconding)
                .fnfHoldReason(absconding ? "Absconding - held until HR releases it" : null)
                .accessRevokeOn(immediateEffect ? lwd : null)
                .build();
        attachLetter(c, letter);
        c = caseRepository.save(c);
        event(c, "INITIATED", "Exit initiated by HR (" + type + ")", actor.getId());
        boolean waive = "WAIVE".equals(req.shortfallDecision());
        finalizeApproval(c, lwd, actor, waive, waive ? "Waived by HR at initiation" : null, true);
        event(c, "HR_APPROVED", "LWD " + lwd, actor.getId());
        if (past) event(c, "PAST_LWD_CONFIRMED", "Initiated with a last working day in the past (" + lwd + ")", actor.getId());
        if (absconding) event(c, "FNF_HOLD", "F&F on hold until HR releases it (absent since " + req.absentSince() + ")", actor.getId());
        auditService.log(actor.getId(), "EXIT_INITIATED", c.getId());
        // An absconding employee is not told on their work email.
        if (!absconding) {
            notify(emp.getUserId(), "EXIT_APPROVED", "Exit initiated", "HR has initiated your exit. Your last working day is " + lwd + ".", "/exit/my-request");
        }
        if (c.getApproverUserId() != null) {
            notify(c.getApproverUserId(), "EXIT_APPROVED", "Exit initiated", emp.getFullName() + "'s exit was initiated by HR.", "/exit/team");
        }
        // Immediate effect does not wait for the nightly job: the same exit step runs now, after the notice above went out.
        if (immediateEffect) exitAccessService.exit(c.getId());
        return detail(c, view(List.of(c), actor.getId()));
    }

    /** Retirement date for the "Initiate Exit" form: date of birth + the policy retirement age. */
    @Transactional(readOnly = true)
    public RetirementDate retirementDate(UUID employeeUserId) {
        return retirementDateOf(employeeByUserId(employeeUserId), loadSettings());
    }

    private static RetirementDate retirementDateOf(Employee e, ExitSettings s) {
        if (e.getDateOfBirth() == null) {
            throw new IllegalStateException("This employee has no date of birth on record, so the retirement date cannot be worked out");
        }
        return new RetirementDate(e.getDateOfBirth(), s.getRetirementAge(), e.getDateOfBirth().plusYears(s.getRetirementAge()));
    }

    /** HR releases F&F that was held (absconding). */
    @Transactional
    public ExitCaseDetail releaseFnf(UUID caseId, FnfReleaseRequest req, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertNotOwn(c, actor);
        if (!c.isFnfHold()) throw new IllegalStateException("F&F is not on hold for this exit");
        if (c.getFnfReleasedAt() != null) throw new IllegalStateException("F&F was already released");
        c.setFnfReleasedBy(actor.getId());
        c.setFnfReleasedAt(LocalDateTime.now());
        c.setFnfReleaseComment(req.comment().trim());
        caseRepository.save(c);
        event(c, "FNF_RELEASED", c.getFnfReleaseComment(), actor.getId());
        auditService.log(actor.getId(), "EXIT_FNF_RELEASED", c.getId());
        return detail(c, view(List.of(c), actor.getId()));
    }

    // ================================================================== SLA escalation

    /** Cases still awaiting the manager past the SLA go to the skip-level manager and HR, once. */
    @Transactional
    public int escalateOverdue(LocalDateTime now) {
        int days = loadSettings().getManagerSlaDays();
        int n = 0;
        for (ExitCase c : caseRepository.findByStatus(ExitCase.PENDING_MANAGER)) {
            if (c.getEscalatedAt() != null || c.getCreatedAt().plusDays(days).isAfter(now)) continue;
            c.setEscalatedAt(now);
            caseRepository.save(c);
            event(c, "ESCALATED", "No manager action within " + days + " day(s)", null);
            String name = employeeByUserId(c.getEmployeeUserId()).getFullName();
            if (c.getApproverUserId() != null) {
                historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(c.getApproverUserId())
                        .ifPresent(h -> notify(h.getManagerUserId(), "EXIT_ESCALATED", "Resignation escalated",
                                name + "'s resignation has waited more than " + days + " day(s) for their manager.", "/exit/team"));
            }
            notifyHr(c, "EXIT_ESCALATED", "Resignation escalated", name + "'s resignation was not reviewed within " + days + " day(s).", null);
            n++;
        }
        return n;
    }

    // ================================================================== internals

    private void finalizeApproval(ExitCase c, LocalDate finalLwd, User actor, boolean waive, String waiverReason, boolean adjustLeave) {
        c.setFinalLwd(finalLwd);
        c.setLwdLocked(true);
        c.setStatus(ExitCase.APPROVED);
        c.setImmediate(finalLwd.equals(LocalDate.now()));
        c.setHrDecidedBy(actor.getId());
        c.setHrDecidedAt(LocalDateTime.now());
        caseRepository.save(c);
        clearanceService.createTasks(c, finalLwd, LocalDate.now());
        Employee emp = employeeByUserId(c.getEmployeeUserId());
        emp.setNoticePeriodStartDate(c.getResignationDate());
        emp.setLastWorkingDay(finalLwd);
        employeeRepository.save(emp);
        applyNotice(c, finalLwd, actor, waive, waiverReason, adjustLeave);
        int assets = assetService.rejectOpenRequestsForExit(c.getEmployeeUserId(), actor.getId());
        if (assets > 0) event(c, "ASSET_REQUESTS_REJECTED", assets + " open asset request(s) rejected", actor.getId());
    }

    /** US-E06: stores notice served, shortfall and recovery for the approved last working day, and records it. */
    private void applyNotice(ExitCase c, LocalDate lwd, User actor, boolean waive, String waiverReason, boolean adjustLeave) {
        ExitNoticeService.Calc k = noticeService.apply(c, lwd, waive, waiverReason, adjustLeave, actor.getId());
        if (k == null) return;
        c.setShortfallDecision(waive && k.shortfall() > 0 ? "WAIVE" : k.shortfall() > 0 ? "RECOVER" : c.getShortfallDecision());
        caseRepository.save(c);
        event(c, "NOTICE_CALCULATED", "Served " + k.served() + " of " + k.policyNotice() + " days; shortfall " + k.shortfall()
                + (k.leaveAdjusted().signum() > 0 ? "; leave adjusted " + k.leaveAdjusted().stripTrailingZeros().toPlainString() + " day(s)" : "")
                + "; recovery " + k.recovery().toPlainString() + " (" + k.basis() + ")"
                + (k.payMissing() ? " - no salary structure, amount could not be calculated" : ""), actor.getId());
        if (c.isShortfallWaived()) event(c, "SHORTFALL_WAIVED", c.getWaiverReason(), actor.getId());
        auditService.log(actor.getId(), c.isShortfallWaived() ? "EXIT_SHORTFALL_WAIVED" : "EXIT_NOTICE_CALCULATED", c.getId());
    }

    /** What the notice settlement would be for a last working day and decision, without saving anything. */
    @Transactional(readOnly = true)
    public NoticeSettlementDto noticePreview(UUID caseId, LocalDate lwd, String decision, Boolean adjustLeave) {
        ExitCase c = load(caseId);
        LocalDate day = lwd != null ? lwd : c.getFinalLwd() != null ? c.getFinalLwd()
                : c.getManagerLwd() != null ? c.getManagerLwd() : c.getRequestedLwd() != null ? c.getRequestedLwd() : c.getCalculatedLwd();
        boolean waive = "WAIVE".equals(decision);
        ExitNoticeService.Calc k = noticeService.calculate(c, day, waive, adjustLeave == null || adjustLeave);
        return ExitNoticeService.toDto(k, waive && k.shortfall() > 0, null);
    }

    /** HR waives or re-applies the shortfall after approval; the last working day stays as approved. */
    @Transactional
    public ExitCaseDetail updateShortfall(UUID caseId, ShortfallRequest req, String email) {
        User actor = user(email);
        ExitCase c = load(caseId);
        assertNotOwn(c, actor);
        if (!c.isApprovedPhase() || c.getFinalLwd() == null) {
            throw new IllegalStateException("The shortfall can be changed only on an approved exit");
        }
        applyNotice(c, c.getFinalLwd(), actor, "WAIVE".equals(req.decision()), req.waiverReason(), req.adjustLeave() == null || req.adjustLeave());
        return detail(c, view(List.of(c), actor.getId()));
    }

    private static List<LocalDate> parseDates(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        List<LocalDate> out = new ArrayList<>();
        for (String s : csv.split(",")) {
            if (!s.isBlank()) out.add(LocalDate.parse(s.trim()));
        }
        return out;
    }

    private void cancelClearance(ExitCase c) {
        clearanceService.cancel(c);
    }

    private boolean hrCanDecide(ExitCase c) {
        return ExitCase.PENDING_HR.equals(c.getStatus())
                || (ExitCase.PENDING_MANAGER.equals(c.getStatus()) && c.getEscalatedAt() != null);
    }

    private ResignPreview preview(Employee e, LocalDate today) {
        ExitSettings s = loadSettings();
        boolean probation = isProbation(e, today);
        int days = probation ? s.getNoticeDaysProbation() : s.getNoticeDaysConfirmed();
        return new ResignPreview(today, days, probation, today.plusDays(days), e.getPersonalEmail(), e.getPhone());
    }

    static boolean isProbation(Employee e, LocalDate today) {
        if (e.getConfirmationDate() != null && !e.getConfirmationDate().isAfter(today)) return false;
        return e.getProbationEndDate() != null && !today.isAfter(e.getProbationEndDate());
    }

    private void attachLetter(ExitCase c, MultipartFile letter) {
        if (letter == null || letter.isEmpty()) return;
        if (letter.getSize() > MAX_LETTER_BYTES) throw new IllegalArgumentException("The resignation letter must be 5 MB or smaller");
        String name = letter.getOriginalFilename() == null ? "resignation-letter" : letter.getOriginalFilename().replaceAll("[\\\\/]", "_");
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        if (!LETTER_EXTENSIONS.contains(ext)) throw new IllegalArgumentException("The resignation letter must be a PDF, Word document or image");
        try {
            c.setLetterContent(letter.getBytes());
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the uploaded letter");
        }
        c.setLetterName(name);
        c.setLetterType(letter.getContentType() == null ? "application/octet-stream" : letter.getContentType());
    }

    /** Direct and indirect reportees (current reporting lines only), never including the manager. */
    Set<UUID> reporteeTree(UUID managerId) {
        Set<UUID> seen = new HashSet<>();
        Deque<UUID> queue = new ArrayDeque<>();
        queue.add(managerId);
        seen.add(managerId);
        Set<UUID> out = new HashSet<>();
        while (!queue.isEmpty()) {
            for (UUID id : historyRepository.findCurrentDirectReportIds(queue.poll())) {
                if (seen.add(id)) {
                    out.add(id);
                    queue.add(id);
                }
            }
        }
        return out;
    }

    private void assertInTeam(ExitCase c, User viewer) {
        if (c.getEmployeeUserId().equals(viewer.getId()) || !reporteeTree(viewer.getId()).contains(c.getEmployeeUserId())) {
            throw new AccessDeniedException("Access denied");
        }
    }

    /** The letter states the reason for leaving, so it follows the same rule as the reason itself. */
    private void assertCanReadLetter(ExitCase c, User viewer) {
        UUID id = viewer.getId();
        if (c.getEmployeeUserId().equals(id)) return;
        if (permissionService.hasAuthority(viewer, VIEW_ALL)) return;
        UUID manager = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(c.getEmployeeUserId())
                .map(EmployeeManagerHistory::getManagerUserId).orElse(null);
        if (id.equals(manager) || id.equals(c.getApproverUserId())) return;
        if (c.getEscalatedAt() != null && isSkipLevel(c, id)) return;
        throw new AccessDeniedException("Access denied");
    }

    /** The approver reviews; once escalated, so does the approver's own manager. */
    private void assertCanReview(ExitCase c, User actor) {
        if (actor.getId().equals(c.getEmployeeUserId())) throw new AccessDeniedException("Access denied");
        if (actor.getId().equals(c.getApproverUserId())) return;
        if (c.getEscalatedAt() != null && isSkipLevel(c, actor.getId())) return;
        throw new AccessDeniedException("Access denied");
    }

    private boolean isSkipLevel(ExitCase c, UUID viewerId) {
        return c.getApproverUserId() != null && historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(c.getApproverUserId())
                .map(h -> viewerId.equals(h.getManagerUserId())).orElse(false);
    }

    private void assertNotOwn(ExitCase c, User actor) {
        if (c.getEmployeeUserId().equals(actor.getId())) throw new AccessDeniedException("Access denied");
    }

    private ExitCase load(UUID id) {
        return caseRepository.findById(id).orElseThrow(() -> new java.util.NoSuchElementException("Exit case not found"));
    }

    private ExitSettings loadSettings() {
        return settingsRepository.findById(ExitSettings.SINGLETON_ID)
                .orElseGet(() -> settingsRepository.save(ExitSettings.builder().build()));
    }

    private SettingsDto toDto(ExitSettings s) {
        return new SettingsDto(s.getNoticeDaysConfirmed(), s.getNoticeDaysProbation(), s.getManagerSlaDays(), s.getBuyoutBasis(),
                s.isAllowLeaveAdjustment(), s.getLeaveAdjustTypeId(), s.getRetirementAge(), s.getInterviewWindowDays(),
                s.getEncashBasis(), s.getEncashDivisor(), s.getEncashMaxDays(), s.isGratuityEnabled(), s.getGratuityMinYears(),
                s.getGratuityRoundUpDays(), s.getGratuityDivisor(), s.getGratuityDays(), s.getGratuityCap(), s.getFnfPaymentDays(),
                s.getExAccessDays(),
                s.getReasonCodes() == null || s.getReasonCodes().isBlank() ? List.of() : List.of(s.getReasonCodes().split(",")),
                s.getUpdatedAt());
    }

    private User user(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private Employee employee(String email) {
        return employeeRepository.findByUser_Email(email).orElseThrow(() -> new IllegalArgumentException(
                "No employee profile found for this account. Contact HR to complete your profile."));
    }

    private Employee employeeByUserId(UUID userId) {
        return employeeRepository.findById(userId).orElseThrow(() -> new java.util.NoSuchElementException("Employee not found"));
    }

    private void event(ExitCase c, String event, String note, UUID actor) {
        eventRepository.save(ExitEvent.builder().caseId(c.getId()).event(event).note(note).actorId(actor).build());
    }

    private void notify(UUID userId, String type, String title, String message, String link) {
        notificationService.send(userId, type, title, message, link);
    }

    /** HR approvers, minus the person the case is about. */
    private void notifyHr(ExitCase c, String type, String title, String message, UUID except) {
        for (UUID id : permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")) {
            if (id.equals(c.getEmployeeUserId()) || id.equals(except)) continue;
            notify(id, type, title, message, "/exit/org/" + c.getId());
        }
    }

    /** "Buyout" and "Recover" always deducted the same amount, so there is one choice now; older cases read as recovered. */
    static String shortfallChoice(String decision) {
        return "BUYOUT".equals(decision) ? "RECOVER" : decision;
    }

    /**
     * The reason code must be one HR set up under Exit settings. A code already on the case stays valid after it is
     * taken off the list, and with no list configured any code is accepted.
     */
    static String reasonCode(String requested, String current, ExitSettings s) {
        String code = trimToNull(requested);
        if (code == null || code.equals(current)) return code;
        if (s.getReasonCodes() == null || s.getReasonCodes().isBlank()) return code;
        for (String known : s.getReasonCodes().split(",")) {
            if (known.trim().equalsIgnoreCase(code)) return known.trim();
        }
        throw new IllegalArgumentException("Choose a reason code from the list in Exit settings");
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String join(String a, String b) {
        return b == null ? a : a + " - " + b;
    }

    // ------------------------------------------------------------------ DTO assembly

    /** Names and per-case clearance counts for one rendering pass, resolved in bulk. */
    private record View(UUID viewerId, boolean hr, boolean hrView, Map<UUID, Employee> employees, Map<UUID, String> managers,
                        Map<UUID, UUID> managerIds,
                        Map<UUID, List<ExitClearanceTask>> clearance, Map<UUID, UUID> skipLevelOf) {}

    private View view(Collection<ExitCase> cases, UUID viewerId) {
        Set<UUID> ids = new HashSet<>();
        for (ExitCase c : cases) {
            ids.add(c.getEmployeeUserId());
            if (c.getApproverUserId() != null) ids.add(c.getApproverUserId());
            if (c.getHrDecidedBy() != null) ids.add(c.getHrDecidedBy());
        }
        ids.add(viewerId);
        Map<UUID, Employee> employees = employeeRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e, (a, b) -> a));
        Map<UUID, String> managers = new HashMap<>();
        Map<UUID, UUID> managerIds = new HashMap<>();
        Set<UUID> empIds = cases.stream().map(ExitCase::getEmployeeUserId).collect(Collectors.toSet());
        if (!empIds.isEmpty()) {
            for (Object[] m : historyRepository.findCurrentManagerInfoByEmployeeIds(empIds)) {
                managers.put((UUID) m[0], m[3] != null ? (String) m[3] : (String) m[2]);
                managerIds.put((UUID) m[0], (UUID) m[1]);
            }
        }
        Map<UUID, List<ExitClearanceTask>> clearance = new HashMap<>();
        Map<UUID, UUID> skip = new HashMap<>();
        for (ExitCase c : cases) {
            clearance.put(c.getId(), clearanceRepository.findByCaseIdOrderByCreatedAtAsc(c.getId()));
            if (c.getApproverUserId() != null) {
                historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(c.getApproverUserId())
                        .ifPresent(h -> skip.put(c.getId(), h.getManagerUserId()));
            }
        }
        User viewer = userRepository.findById(viewerId).orElse(null);
        boolean hr = permissionService.hasAuthority(viewer, APPROVE_ALL);
        boolean hrView = hr || permissionService.hasAuthority(viewer, VIEW_ALL);
        return new View(viewerId, hr, hrView, employees, managers, managerIds, clearance, skip);
    }

    /** What a viewer may read on a case, whichever page they opened it from. */
    private enum Audience {
        /** The employee: never the manager's comment, rehire eligibility or settlement figures. */
        OWN,
        /** HR, the direct manager and whoever is deciding on the request. */
        FULL,
        /** Managers further up: progress only, without contact details, the reason for leaving or money. */
        UPPER_LINE
    }

    private static Audience audience(ExitCase c, View v) {
        UUID me = v.viewerId();
        if (me.equals(c.getEmployeeUserId())) return Audience.OWN;
        if (v.hrView() || me.equals(c.getApproverUserId()) || me.equals(v.managerIds().get(c.getEmployeeUserId()))) return Audience.FULL;
        if (c.getEscalatedAt() != null && me.equals(v.skipLevelOf().get(c.getId()))) return Audience.FULL;
        return Audience.UPPER_LINE;
    }

    /** The notice position with the day counts only: no salary-based figures and no waiver remarks. */
    private static NoticeSettlementDto daysOnly(NoticeSettlementDto n) {
        return n == null ? null : new NoticeSettlementDto(n.servedDays(), n.policyNoticeDays(), n.shortfallDays(), n.leaveAdjustedDays(),
                n.netShortfallDays(), null, null, null, n.waived(), null, null, null, false);
    }

    private ExitCaseDto toDto(ExitCase c, View v) {
        Employee e = v.employees().get(c.getEmployeeUserId());
        List<ExitClearanceTask> tasks = v.clearance().getOrDefault(c.getId(), List.of());
        long total = tasks.stream().filter(t -> !ExitClearanceTask.CANCELLED.equals(t.getStatus())).count();
        long cleared = tasks.stream().filter(t -> ExitClearanceTask.CLEARED.equals(t.getStatus())).count();
        LocalDate effective = c.getFinalLwd() != null ? c.getFinalLwd()
                : c.getManagerLwd() != null ? c.getManagerLwd() : c.getRequestedLwd();
        // Same rule as the notice settlement (both end days count), so the two always show the same number.
        long shortfall = effective == null ? 0
                : ExitNoticeService.shortfall(c.getNoticeDays(), ExitNoticeService.served(c.getResignationDate(), effective));
        Audience who = audience(c, v);
        boolean own = who == Audience.OWN;
        boolean upper = who == Audience.UPPER_LINE;
        NoticeSettlementDto notice = ExitNoticeService.toDto(c, c.getWaivedBy() == null ? null
                : employeeRepository.findById(c.getWaivedBy()).map(Employee::getFullName).orElse(null));
        return new ExitCaseDto(c.getId(), c.getEmployeeUserId(), e == null ? null : e.getEmployeeCode(),
                e == null ? "Unknown" : e.getFullName(),
                e == null || e.getDepartment() == null ? null : e.getDepartment().getName(),
                v.managers().get(c.getEmployeeUserId()), c.getStatus(), c.getExitType(), upper ? null : c.getReasonCategory(),
                upper ? null : c.getReasonDetail(), upper ? null : c.getReasonCode(), c.getResignationDate(), c.isProbation(), c.getNoticeDays(),
                c.getCalculatedLwd(), c.getRequestedLwd(), c.getManagerLwd(), c.getFinalLwd(), c.isLwdLocked(), shortfall,
                upper ? null : c.getPersonalEmail(), upper ? null : c.getPersonalPhone(), upper ? null : c.getLetterName(),
                c.getManagerDecision(), own ? null : c.getManagerComment(),
                own ? null : c.getRehireEligible(), own ? null : shortfallChoice(c.getShortfallRecommendation()),
                c.getHrComment(), shortfallChoice(c.getShortfallDecision()),
                c.getEscalatedAt() != null, c.getWithdrawalStatus(), upper ? null : c.getWithdrawalReason(),
                own ? null : c.getWithdrawalManagerComment(), c.getWithdrawalHrComment(), actions(c, v), (int) total, (int) cleared,
                c.getCreatedAt(), who == Audience.FULL ? notice : daysOnly(notice),
                c.isInitiatedByHr(), c.isImmediate(), c.isImmediateEffect(), c.getAbsentSince(), parseDates(c.getNoticesSentDates()),
                c.isFnfHold(), c.getFnfHoldReason(), c.getFnfReleasedAt(), who == Audience.FULL ? c.getFnfReleaseComment() : null, c.getAccessRevokeOn(),
                c.getClearanceCompletedAt(), own);
    }

    private static boolean noteVisible(String event, Audience who) {
        return switch (who) {
            case OWN -> OWN_NOTES.contains(event);
            case UPPER_LINE -> !RESTRICTED_NOTES.contains(event);
            case FULL -> true;
        };
    }

    /** What the viewer can do with this case right now - the UI shows exactly these buttons. */
    private List<String> actions(ExitCase c, View v) {
        List<String> a = new ArrayList<>();
        UUID me = v.viewerId();
        LocalDate today = LocalDate.now();
        if (me.equals(c.getEmployeeUserId())) {
            boolean before = ExitCase.PENDING_MANAGER.equals(c.getStatus()) || ExitCase.UNDER_DISCUSSION.equals(c.getStatus())
                    || ExitCase.PENDING_HR.equals(c.getStatus());
            boolean afterOk = c.isApprovedPhase() && ExitCase.WD_NONE.equals(c.getWithdrawalStatus())
                    && (c.getFinalLwd() == null || !today.isAfter(c.getFinalLwd()));
            if (before || afterOk) a.add("WITHDRAW");
            return a;
        }
        boolean reviewer = me.equals(c.getApproverUserId()) || (c.getEscalatedAt() != null && me.equals(v.skipLevelOf().get(c.getId())));
        if (reviewer && (ExitCase.PENDING_MANAGER.equals(c.getStatus()) || ExitCase.UNDER_DISCUSSION.equals(c.getStatus()))) a.add("MANAGER_DECIDE");
        if (me.equals(c.getApproverUserId()) && c.isApprovedPhase()
                && ExitCase.WD_PENDING_MANAGER.equals(c.getWithdrawalStatus())) a.add("MANAGER_WITHDRAWAL");
        if (v.hr()) {
            if (hrCanDecide(c)) { a.add("HR_APPROVE"); a.add("HR_REJECT"); }
            if (c.isApprovedPhase() && ExitCase.WD_PENDING_HR.equals(c.getWithdrawalStatus())) a.add("HR_WITHDRAWAL");
            if (c.isFnfHold() && c.getFnfReleasedAt() == null) a.add("RELEASE_FNF");
        }
        return a;
    }

    private ExitCaseDetail detail(ExitCase c, View v) {
        Audience who = audience(c, v);
        List<EventDto> timeline = eventRepository.findByCaseIdOrderByCreatedAtAsc(c.getId()).stream()
                .filter(ev -> who != Audience.OWN || !SETTLEMENT_WORKINGS.contains(ev.getEvent())).map(ev -> {
            String actor = null;
            if (ev.getActorId() != null) {
                Employee e = v.employees().get(ev.getActorId());
                actor = e != null ? e.getFullName() : userRepository.findById(ev.getActorId()).map(User::getEmail).orElse(null);
            }
            return new EventDto(ev.getEvent(), noteVisible(ev.getEvent(), who) ? ev.getNote() : null, actor, ev.getCreatedAt());
        }).toList();
        List<ClearanceTaskDto> clearance = clearanceService.toDtos(v.clearance().getOrDefault(c.getId(), List.of()), who != Audience.FULL);
        List<LeaveBalanceDto> balances = leaveBalanceRepository
                .findByEmployeeUserIdAndYear(c.getEmployeeUserId(), LeaveBalanceService.leaveYearOf(LocalDate.now())).stream()
                .map(b -> new LeaveBalanceDto(b.getLeaveType().getName(), b.getTotalDays(), b.getUsedDays(),
                        b.getTotalDays().subtract(b.getUsedDays()))).toList();
        return new ExitCaseDetail(toDto(c, v), timeline, clearance, balances);
    }
}
