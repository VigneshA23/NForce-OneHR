package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.expense.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ExpenseService {

    // Permission gates (V225/V236 seed). Each one's seeded holder set is exactly the role set the
    // old FINAL_APPROVER_ROLES / "is SUPER_ADMIN" checks named, so system roles behave identically
    // and a custom role granted the permission behaves like those holders:
    //   APPROVE:ALL / VIEW:ALL / CONFIGURE:ALL -> HR_ADMIN + SUPER_ADMIN (MANAGER's TEAM grant doesn't reach ALL)
    //   OVERRIDE (expenses_override:APPROVE:ALL, V236) -> SUPER_ADMIN only
    private static final String APPROVE_ALL = "expenses:APPROVE:ALL";
    // Manager-stage approval needs this permission AND the reporting line — see requireCurrentManagerOf.
    private static final String APPROVE_TEAM = "expenses:APPROVE:TEAM";
    private static final String VIEW_TEAM = "expenses:VIEW:TEAM";
    private static final String VIEW_ALL = "expenses:VIEW:ALL";
    private static final String CONFIGURE_ALL = "expenses:CONFIGURE:ALL";
    private static final String OVERRIDE = "expenses_override:APPROVE:ALL";
    private static final String STAGE_HR_ADMIN = "HR_ADMIN";
    private static final String STAGE_SUPER_ADMIN = "SUPER_ADMIN";
    /** Oldest claimable expense, counted back from today. The form's date picker uses the same limit. */
    public static final int MAX_CLAIM_AGE_DAYS = 30;
    /** A rejected claim no longer uses up its day's limit. */
    private static final List<String> REJECTED_STATUSES = List.of("MANAGER_REJECTED", "FINAL_REJECTED");
    private static final java.time.format.DateTimeFormatter DAY = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final ExpenseClaimRepository claimRepo;
    private final ExpenseCategoryRepository categoryRepo;
    private final EmployeeManagerHistoryRepository historyRepo;
    private final UserRepository userRepo;
    private final EmployeeRepository employeeRepo;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final NotificationService notificationService;
    private final AttendanceProperties attendanceProperties;
    private final ApprovalRuleEvaluationService approvalRuleEvaluationService;
    private final EffectivePermissionService effectivePermissionService;
    private final RoleRepository roleRepo;
    private final com.nforce.onehr.service.revert.RevertJournal revertJournal;

    // ── Categories ────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ExpenseCategoryResponse> listCategories() {
        return categoryRepo.findAll().stream().map(this::toCategoryResponse).collect(Collectors.toList());
    }

    @Transactional
    public ExpenseCategoryResponse createCategory(CreateExpenseCategoryRequest req, String actorEmail) {
        requirePermission(actorEmail, CONFIGURE_ALL);
        ExpenseCategory cat = ExpenseCategory.builder()
                .name(req.getName().trim())
                .requiresReceiptAbove(req.getRequiresReceiptAbove())
                .dailyLimit(req.getDailyLimit())
                .secondApprovalAbove(req.getSecondApprovalAbove())
                .build();
        cat = categoryRepo.save(cat);
        return toCategoryResponse(cat);
    }

    @Transactional
    public ExpenseCategoryResponse updateCategory(Integer categoryId, CreateExpenseCategoryRequest req, String actorEmail) {
        requirePermission(actorEmail, CONFIGURE_ALL);
        ExpenseCategory cat = categoryRepo.findById(categoryId)
                .orElseThrow(() -> new IllegalArgumentException("Category not found"));
        cat.setName(req.getName().trim());
        cat.setRequiresReceiptAbove(req.getRequiresReceiptAbove());
        cat.setDailyLimit(req.getDailyLimit());
        cat.setSecondApprovalAbove(req.getSecondApprovalAbove());
        cat = categoryRepo.save(cat);
        return toCategoryResponse(cat);
    }

    // ── Submit claim (all authenticated users) ───────────

    @Transactional
    public ExpenseClaimResponse submit(SubmitExpenseClaimRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        ExpenseCategory category = categoryRepo.findById(req.getCategoryId())
                .orElseThrow(() -> new IllegalArgumentException("Unknown expense category"));
        LocalDate today = (attendanceProperties != null && attendanceProperties.getZone() != null)
                ? LocalDate.now(ZoneId.of(attendanceProperties.getZone()))
                : LocalDate.now();
        if (req.getExpenseDate() != null && req.getExpenseDate().isAfter(today)) {
            throw new IllegalArgumentException("Expense date cannot be in the future");
        }
        LocalDate oldest = today.minusDays(MAX_CLAIM_AGE_DAYS);
        if (req.getExpenseDate() != null && req.getExpenseDate().isBefore(oldest)) {
            throw new IllegalArgumentException("Expenses must be claimed within " + MAX_CLAIM_AGE_DAYS
                    + " days. The expense date must be on or after " + oldest.format(DAY));
        }

        // Nothing can be claimed for a date before the employee joined. Same rule as overtime and regularization.
        LocalDate joiningDate = employeeRepo.findById(actor.getId()).map(Employee::getJoiningDate).orElse(null);
        if (req.getExpenseDate() != null && joiningDate != null && req.getExpenseDate().isBefore(joiningDate)) {
            throw new IllegalArgumentException(
                    "Expense date cannot be before your joining date (" + joiningDate.format(DAY) + ")");
        }

        // Server-side receipt requirement check — mirrors the frontend's live validation
        boolean receiptRequired = req.getAmount().compareTo(category.getRequiresReceiptAbove()) > 0;
        if (receiptRequired && (req.getReceiptUrl() == null || req.getReceiptUrl().isBlank())) {
            throw new IllegalArgumentException(
                    "A receipt is required for " + category.getName()
                    + " claims above " + category.getRequiresReceiptAbove());
        }
        requireWithinDailyLimit(category, actor.getId(), req.getExpenseDate(), req.getAmount());

        // Someone other than the claimant must be able to decide it, or it would wait forever.
        Set<UUID> firstApprovers = managerStageApprovers(actor.getId());
        if (firstApprovers.isEmpty()) {
            throw new IllegalStateException("Nobody can approve your claim yet: you have no reporting manager who approves "
                    + "expenses, and no one else approves expenses for the company. Ask an administrator to set this up, then submit again.");
        }

        // Workflow Studio: snapshot the routing decision NOW, at submission, from whichever rule
        // is active for EXPENSE at this exact moment — see ExpenseClaim.requiresSecondApproval's
        // own Javadoc for why this is never re-evaluated later at managerApprove() time.
        ApprovalRuleEvaluationService.Decision decision = approvalRuleEvaluationService
                .evaluateExpense(req.getAmount(), category.getSecondApprovalAbove());

        ExpenseClaim claim = ExpenseClaim.builder()
                .employeeUserId(actor.getId())
                .categoryId(req.getCategoryId())
                .amount(req.getAmount())
                .expenseDate(req.getExpenseDate())
                .businessPurpose(req.getBusinessPurpose().trim())
                .receiptUrl(req.getReceiptUrl())
                .status("SUBMITTED")
                .requiresSecondApproval(decision.secondApprovalRequired())
                .evaluatedRuleId(decision.evaluatedRuleId())
                .approvalStages(ApprovalRuleEvaluationService.toCsv(decision.requiredStages()))
                .build();
        claim = claimRepo.save(claim);
        auditService.log(actor.getId(), "EXPENSE_SUBMITTED", actor.getId());
        // Notify the manager, or whoever approves for someone without one
        String submitterName = employeeName(actor.getId());
        String catName = category.getName();
        String amtStr = String.format("₹%.2f", claim.getAmount());
        for (UUID approverId : firstApprovers) {
            notificationService.send(approverId, "EXPENSE_SUBMITTED",
                    "New Expense Claim",
                    submitterName + " submitted a " + catName + " claim for " + amtStr,
                    "/approvals?type=EXPENSE");
        }
        return toClaimResponse(claim, category.getName());
    }

    /**
     * The category's Daily Limit caps what one person claims in it for one expense date, whatever the number of
     * claims. Blank or 0 = no limit. Rejected claims don't count.
     */
    private void requireWithinDailyLimit(ExpenseCategory category, UUID employeeId, LocalDate date, BigDecimal amount) {
        BigDecimal limit = category.getDailyLimit();
        if (limit == null || limit.signum() <= 0 || date == null) return;
        BigDecimal already = claimRepo.sumClaimedOnDate(employeeId, category.getId(), date, REJECTED_STATUSES);
        if (already == null) already = BigDecimal.ZERO;
        if (already.add(amount).compareTo(limit) <= 0) return;
        BigDecimal left = limit.subtract(already).max(BigDecimal.ZERO);
        throw new IllegalArgumentException(String.format("The daily limit for %s is ₹%.2f. ", category.getName(), limit)
                + (already.signum() == 0 ? "This claim is above it."
                : String.format("You have already claimed ₹%.2f for %s, so you can claim at most ₹%.2f more for that day.",
                        already, date.format(DAY), left)));
    }

    @Transactional(readOnly = true)
    public List<ExpenseClaimResponse> myClaims(String actorEmail) {
        UUID actorId = requireActor(actorEmail).getId();
        return toClaimResponses(claimRepo.findSummaryByEmployeeUserIdOrderByCreatedAtDesc(actorId));
    }

    // ── Receipt (secure, on-demand — reuses the existing receiptUrl storage) ──

    /** Decoded receipt bytes ready to stream back, plus enough to set Content-Type/filename. */
    public record ReceiptFile(byte[] data, String contentType, String fileName) {}

    /**
     * Authorization mirrors managerApprove/managerReject exactly (see requireCurrentManagerOf):
     * the claim's own employee, their current manager, or HR_ADMIN/SUPER_ADMIN (blanket
     * fallback authority, same convention as every other approval workflow in this app). This is
     * enforced here — server-side, regardless of what the frontend shows or hides — not just by
     * which pages happen to render a "View Receipt" button.
     *
     * <p>receiptUrl has always been stored as a base64 data: URI (see ExpenseClaim.receiptUrl's
     * own Javadoc) — this decodes that existing storage into real bytes with a correct
     * Content-Type, rather than introducing a second storage mechanism.
     */
    @Transactional(readOnly = true)
    public ReceiptFile getReceipt(UUID claimId, String actorEmail) {
        User actor = requireActor(actorEmail);
        ExpenseClaim claim = claimRepo.findById(claimId)
                .orElseThrow(() -> new NoSuchElementException("Expense claim not found: " + claimId));
        if (!claim.getEmployeeUserId().equals(actor.getId())) {
            Approver approver = approver(actor);
            // Whoever can decide the claim's current final stage needs its receipt to do so — for
            // the system stages that's already covered by the APPROVE:ALL override below; this
            // adds the holders of a custom-role stage (V236).
            boolean atTheirStage = "MANAGER_APPROVED".equals(claim.getStatus())
                    && canActAtFinalStage(approver, claim.getPendingFinalStage());
            if (!atTheirStage) requireCurrentManagerOf(approver, claim.getEmployeeUserId());
        }
        if (claim.getReceiptUrl() == null || claim.getReceiptUrl().isBlank()) {
            throw new NoSuchElementException("No receipt attached to this claim");
        }
        return decodeReceiptDataUri(claim.getReceiptUrl(), claimId);
    }

    private ReceiptFile decodeReceiptDataUri(String receiptUrl, UUID claimId) {
        // Standard "data:<mediaType>;base64,<payload>" — exactly what FileReader.readAsDataURL
        // produces on the frontend (AssetsExpensesPage's fileToBase64), and the only format this
        // field has ever been written in.
        int comma = receiptUrl.indexOf(',');
        if (!receiptUrl.startsWith("data:") || comma < 0) {
            throw new IllegalStateException("Receipt for claim " + claimId + " is not in the expected data-URI format");
        }
        String header = receiptUrl.substring(5, comma);
        String mediaType = header.contains(";") ? header.substring(0, header.indexOf(';')) : header;
        byte[] data = Base64.getDecoder().decode(receiptUrl.substring(comma + 1));
        String ext = switch (mediaType) {
            case "image/png" -> "png";
            case "image/jpeg" -> "jpg";
            case "image/gif" -> "gif";
            case "application/pdf" -> "pdf";
            default -> "bin";
        };
        String contentType = mediaType.isBlank() ? "application/octet-stream" : mediaType;
        return new ReceiptFile(data, contentType, "receipt-" + claimId + "." + ext);
    }

    // ── Employee tile summary ─────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> employeeTileSummary(String actorEmail) {
        UUID actorId = requireActor(actorEmail).getId();
        // Open claims = SUBMITTED or MANAGER_APPROVED
        List<ExpenseClaim> open = claimRepo.findByEmployeeUserIdInAndStatus(List.of(actorId), "SUBMITTED");
        open.addAll(claimRepo.findByEmployeeUserIdInAndStatus(List.of(actorId), "MANAGER_APPROVED"));
        BigDecimal openAmount = open.stream().map(ExpenseClaim::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // Windowed on when the claim was cleared for payroll (not the expense date): the clearance month
        // is the payroll month the employee is paid in - see the repository query's own comment.
        YearMonth now = YearMonth.now(ZoneId.of("UTC"));
        Instant from = now.atDay(1).atStartOfDay(ZoneId.of("UTC")).toInstant();
        Instant to = now.atEndOfMonth().plusDays(1).atStartOfDay(ZoneId.of("UTC")).toInstant();
        BigDecimal approvedAmt = claimRepo.sumApprovedThisMonth(actorId, from, to);
        long approvedCount = claimRepo.countApprovedThisMonth(actorId, from, to);

        Map<String, Object> result = new HashMap<>();
        result.put("openClaimCount", open.size());
        result.put("openClaimAmount", openAmount);
        result.put("approvedThisMonthAmount", approvedAmt);
        result.put("approvedThisMonthCount", approvedCount);
        return result;
    }

    // ── Manager stage: pending for approval ───────────────

    @Transactional(readOnly = true)
    public List<ExpenseClaimResponse> pendingForManager(String actorEmail) {
        User actor = requireActor(actorEmail);
        requirePermission(actor, APPROVE_TEAM);
        List<UUID> reportIds = historyRepo.findCurrentDirectReportIds(actor.getId());
        if (reportIds.isEmpty()) return List.of();
        return toClaimResponses(claimRepo.findSummaryByEmployeeUserIdInAndStatus(reportIds, "SUBMITTED"));
    }

    @Transactional
    public ExpenseClaimResponse managerApprove(UUID claimId, String actorEmail) {
        User actor = requireActor(actorEmail);
        ExpenseClaim claim = requireClaimInStatus(claimId, "SUBMITTED");
        Map<String, Object> revertBefore = com.nforce.onehr.service.revert.ExpenseRevertHandler.state(claim);
        requireCurrentManagerOf(approver(actor), claim.getEmployeeUserId());
        String approverRole = resolveManagerStageApproverRole(actor, claim.getEmployeeUserId());

        String before = auditSnapshot.toJson(Map.of("status", "SUBMITTED"));
        claim.setManagerDecidedBy(actor.getId());
        claim.setManagerDecidedAt(Instant.now());
        claim.setManagerApprovedByRole(approverRole);

        // Workflow Studio: a claim whose submission-time rule evaluation decided the HR/final
        // stage wasn't required (see ExpenseClaim.requiresSecondApproval) is fully cleared by
        // Manager approval alone — it skips MANAGER_APPROVED entirely and never appears in
        // pendingForFinalApprover, since that query only ever looks at status. This is the one
        // place the configured rule actually changes real approval routing, not just what a
        // dashboard displays.
        if (claim.isRequiresSecondApproval()) {
            claim.setStatus("MANAGER_APPROVED");
            claim.setPendingFinalStage(nextFinalStage(claim, ApprovalRuleEvaluationService.ROLE_MANAGER));
        } else {
            claim.setStatus("CLEARED_FOR_PAYROLL");
        }
        claimRepo.save(claim);
        String after = auditSnapshot.toJson(Map.of("status", claim.getStatus(), "managerDecidedBy", actor.getId().toString(), "managerApprovedByRole", approverRole));
        auditService.log(actor.getId(), "EXPENSE_MANAGER_APPROVED", claimId, before, after);
        journalDecision(claim, actor, revertBefore, "approved by the manager");

        String amountStr = String.format("₹%.2f", claim.getAmount());
        String catName = categoryName(claim.getCategoryId());
        String approverPhrase = managerStageApproverPhrase(approverRole);
        if (claim.isRequiresSecondApproval()) {
            notificationService.send(claim.getEmployeeUserId(), "EXPENSE_MANAGER_APPROVED",
                    "Expense Claim Approved",
                    "Your " + catName + " claim for " + amountStr + " was approved " + approverPhrase + ".",
                    "/assets?tab=claims");
            notifyFinalStage(claim, catName);
        } else {
            // No HR/final stage required for this claim — Manager approval was the only approval
            // needed, so tell the employee it's fully cleared rather than "approved by your
            // manager" (which would incorrectly imply an HR step still remains).
            notificationService.send(claim.getEmployeeUserId(), "EXPENSE_MANAGER_APPROVED",
                    "Expense Cleared for Payroll",
                    "Your " + catName + " claim for " + amountStr + " was approved " + approverPhrase + " and cleared for payroll — no further approval required.",
                    "/assets?tab=claims");
        }
        return toClaimResponse(claim, catName);
    }

    @Transactional
    public ExpenseClaimResponse managerReject(UUID claimId, String reason, String actorEmail) {
        User actor = requireActor(actorEmail);
        ExpenseClaim claim = requireClaimInStatus(claimId, "SUBMITTED");
        Map<String, Object> revertBefore = com.nforce.onehr.service.revert.ExpenseRevertHandler.state(claim);
        requireCurrentManagerOf(approver(actor), claim.getEmployeeUserId());
        String approverRole = resolveManagerStageApproverRole(actor, claim.getEmployeeUserId());

        String before = auditSnapshot.toJson(Map.of("status", "SUBMITTED"));
        claim.setStatus("MANAGER_REJECTED");
        claim.setManagerDecidedBy(actor.getId());
        claim.setManagerDecidedAt(Instant.now());
        claim.setManagerRejectionReason(reason.trim());
        claim.setManagerApprovedByRole(approverRole);
        claimRepo.save(claim);
        String after = auditSnapshot.toJson(Map.of("status", "MANAGER_REJECTED", "managerRejectionReason", claim.getManagerRejectionReason(), "managerApprovedByRole", approverRole));
        auditService.log(actor.getId(), "EXPENSE_MANAGER_REJECTED", claimId, before, after);
        journalDecision(claim, actor, revertBefore, "rejected by the manager");
        notificationService.send(claim.getEmployeeUserId(), "EXPENSE_MANAGER_REJECTED",
                "Expense Claim Rejected",
                "Your " + categoryName(claim.getCategoryId()) + " claim for " + String.format("₹%.2f", claim.getAmount()) + " was rejected. Reason: " + reason.trim(),
                "/assets?tab=claims");
        return toClaimResponse(claim, categoryName(claim.getCategoryId()));
    }

    // ── Final stage (HR Admin / Super Admin) ─────────────

    // ONEHR bug report: HR Admin/Super Admin couldn't see a claim in the Approval Center until
    // after Manager approval, blocking oversight of the manager stage entirely. Every other
    // approval-queue type in this app already gives HR/SA admin's blanket "all pending regardless
    // of stage" visibility (see RegularizationService.listPendingForApprover, and the class-level
    // doc comment on ApprovalCenterController) — Expense was the one outlier still hard-restricted
    // to MANAGER_APPROVED only. The backend was never actually blocking admins from acting at the
    // manager stage (managerApprove/managerReject already bypass the reporting-line check for
    // HR_ADMIN/SUPER_ADMIN — see requireCurrentManagerOf), so this was purely a visibility gap,
    // not a workflow-ordering safeguard: a SUBMITTED claim still can't skip straight to final
    // clearance (finalApprove/finalReject still require MANAGER_APPROVED via requireClaimInStatus).
    @Transactional(readOnly = true)
    public List<ExpenseClaimResponse> pendingForFinalApprover(String actorEmail) {
        Approver approver = approver(requireActor(actorEmail));
        requireFinalStageAccess(approver);
        // SUBMITTED claims are here for the manager-stage override, so only for APPROVE:ALL holders
        // (every caller that got this far before V236) — a custom-stage-only approver sees just
        // the claims awaiting their stage.
        boolean managerStageOverride = approver.can(APPROVE_ALL);
        UUID actorId = approver.user().getId();
        Map<String, Set<UUID>> holders = new HashMap<>();
        // A multi-layer claim (see ExpenseClaim.pendingFinalStage) only shows at the final stage
        // for whoever can act on its CURRENT stage — an HR Admin who already approved a
        // Manager -> HR Admin -> Super Admin claim no longer sees it once it moves on to Super Admin.
        // Claims this person may not decide (their own, or one they already approved at the manager stage while
        // someone else can take the final one) are left out, so the queue never offers a refused action.
        return toClaimResponses(claimRepo.findSummaryByStatusIn(List.of("SUBMITTED", "MANAGER_APPROVED")).stream()
                .filter(c -> !actorId.equals(c.getEmployeeUserId()))
                .filter(c -> "MANAGER_APPROVED".equals(c.getStatus())
                        ? mayDecideFinalStage(approver, c.getPendingFinalStage(), c.getEmployeeUserId(), c.getManagerDecidedBy(), holders)
                        : managerStageOverride)
                .collect(Collectors.toList()));
    }

    /** Whether {@link #pendingForFinalApprover} is open to this user — for callers (e.g. the
     * Approval Center) deciding whether to ask, instead of re-deriving "is HR/SA" from role codes. */
    @Transactional(readOnly = true)
    public boolean hasFinalApproverQueue(String actorEmail) {
        return hasFinalStageAccess(approver(requireActor(actorEmail)));
    }

    /**
     * Whether this person approves expense claims only because their custom role is a stage of the expense approval
     * rule (Workflow Studio) or of a claim still waiting: they may open the Approval Center for those claims, without
     * any expense permission. False for anyone who does not hold a custom role.
     */
    @Transactional(readOnly = true)
    public boolean holdsExpenseStage(User user) {
        List<String> customRoles = EffectivePermissionService.activeRoles(user.getRoles()).stream()
                .filter(r -> !r.isSystem()).map(Role::getCode).toList();
        if (customRoles.isEmpty()) return false;
        return approvalRuleEvaluationService.activeExpenseStages().stream().anyMatch(customRoles::contains)
                || claimRepo.existsByStatusAndPendingFinalStageIn("MANAGER_APPROVED", customRoles);
    }

    @Transactional
    public ExpenseClaimResponse finalApprove(UUID claimId, String actorEmail) {
        User actor = requireActor(actorEmail);
        Approver approver = approver(actor);
        requireFinalStageAccess(approver);
        ExpenseClaim claim = requireClaimInStatus(claimId, "MANAGER_APPROVED");
        Map<String, Object> revertBefore = com.nforce.onehr.service.revert.ExpenseRevertHandler.state(claim);
        requireMayDecideFinalStage(approver, claim);

        // Multi-layer approval: this approval satisfies the current stage, plus any immediately
        // following stages this same actor also holds the role for (a Super Admin approving at the
        // HR Admin stage of Manager -> HR Admin -> Super Admin isn't asked to approve twice). If a
        // stage held by someone else remains, the claim stays MANAGER_APPROVED and moves on to it.
        String next = nextFinalStage(claim, claim.getPendingFinalStage());
        while (next != null && holdsStage(approver, next)) {
            next = nextFinalStage(claim, next);
        }
        if (next != null) {
            String before = auditSnapshot.toJson(Map.of("status", "MANAGER_APPROVED", "pendingFinalStage", String.valueOf(claim.getPendingFinalStage())));
            claim.setPendingFinalStage(next);
            claimRepo.save(claim);
            String after = auditSnapshot.toJson(Map.of("status", "MANAGER_APPROVED", "pendingFinalStage", next, "approvedBy", actor.getId().toString()));
            auditService.log(actor.getId(), "EXPENSE_STAGE_APPROVED", claimId, before, after);
            journalDecision(claim, actor, revertBefore, "approved at a stage");
            notificationService.send(claim.getEmployeeUserId(), "EXPENSE_MANAGER_APPROVED",
                    "Expense Claim Approved",
                    "Your " + categoryName(claim.getCategoryId()) + " claim for " + String.format("₹%.2f", claim.getAmount())
                            + " was approved and is now awaiting " + stageLabel(next) + " approval.",
                    "/assets?tab=claims");
            notifyFinalStage(claim, categoryName(claim.getCategoryId()));
            return toClaimResponse(claim, categoryName(claim.getCategoryId()));
        }

        String before = auditSnapshot.toJson(Map.of("status", "MANAGER_APPROVED"));
        claim.setPendingFinalStage(null);
        claim.setStatus("CLEARED_FOR_PAYROLL");
        claim.setFinalDecidedBy(actor.getId());
        claim.setFinalDecidedAt(Instant.now());
        claimRepo.save(claim);
        String after = auditSnapshot.toJson(Map.of("status", "CLEARED_FOR_PAYROLL", "finalDecidedBy", actor.getId().toString()));
        auditService.log(actor.getId(), "EXPENSE_FINAL_APPROVED", claimId, before, after);
        journalDecision(claim, actor, revertBefore, "cleared for payroll");
        notificationService.send(claim.getEmployeeUserId(), "EXPENSE_FINAL_APPROVED",
                "Expense Cleared for Payroll",
                "Your " + categoryName(claim.getCategoryId()) + " claim for " + String.format("₹%.2f", claim.getAmount()) + " has been cleared for payroll.",
                "/assets?tab=claims");
        return toClaimResponse(claim, categoryName(claim.getCategoryId()));
    }

    @Transactional
    public ExpenseClaimResponse finalReject(UUID claimId, String reason, String actorEmail) {
        User actor = requireActor(actorEmail);
        Approver approver = approver(actor);
        requireFinalStageAccess(approver);
        ExpenseClaim claim = requireClaimInStatus(claimId, "MANAGER_APPROVED");
        Map<String, Object> revertBefore = com.nforce.onehr.service.revert.ExpenseRevertHandler.state(claim);
        requireMayDecideFinalStage(approver, claim);
        String rejectedBy = finalStageApproverLabel(approver, claim.getPendingFinalStage());

        String before = auditSnapshot.toJson(Map.of("status", "MANAGER_APPROVED"));
        claim.setPendingFinalStage(null);
        claim.setStatus("FINAL_REJECTED");
        claim.setFinalDecidedBy(actor.getId());
        claim.setFinalDecidedAt(Instant.now());
        claim.setFinalRejectionReason(reason.trim());
        claimRepo.save(claim);
        String after = auditSnapshot.toJson(Map.of("status", "FINAL_REJECTED", "finalRejectionReason", claim.getFinalRejectionReason()));
        auditService.log(actor.getId(), "EXPENSE_FINAL_REJECTED", claimId, before, after);
        journalDecision(claim, actor, revertBefore, "rejected at the final stage");
        notificationService.send(claim.getEmployeeUserId(), "EXPENSE_FINAL_REJECTED",
                "Expense Claim Rejected",
                "Your " + categoryName(claim.getCategoryId()) + " claim for " + String.format("₹%.2f", claim.getAmount()) + " was rejected by " + rejectedBy + ". Reason: " + reason.trim(),
                "/assets?tab=claims");
        return toClaimResponse(claim, categoryName(claim.getCategoryId()));
    }

    /** HR Revert (expenses:REVERT): every approval-stage decision is journaled with the claim's exact prior state. */
    private void journalDecision(ExpenseClaim claim, User actor, Map<String, Object> before, String what) {
        revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("expenses",
                        com.nforce.onehr.service.revert.ExpenseRevertHandler.EXPENSE_DECISION, "EXPENSE_CLAIM", claim.getId())
                .subject(claim.getEmployeeUserId()).actor(actor.getId())
                .summary(categoryName(claim.getCategoryId()) + " claim of " + String.format("₹%.2f", claim.getAmount()) + " " + what)
                .before(before)
                .after(com.nforce.onehr.service.revert.ExpenseRevertHandler.state(claim))
                .redoable(true));
    }

    // ── Mark as Paid (HR Admin / Super Admin) ─────────────

    @Transactional(readOnly = true)
    public List<ExpenseClaimResponse> clearedForPayroll(String actorEmail) {
        requirePermission(actorEmail, VIEW_ALL);
        return toClaimResponses(claimRepo.findSummaryByStatus("CLEARED_FOR_PAYROLL"));
    }

    @Transactional
    public ExpenseClaimResponse markPaid(UUID claimId, String actorEmail) {
        User actor = requireActor(actorEmail);
        requirePermission(actor, APPROVE_ALL);
        ExpenseClaim claim = requireClaimInStatus(claimId, "CLEARED_FOR_PAYROLL");

        String before = auditSnapshot.toJson(Map.of("status", "CLEARED_FOR_PAYROLL"));
        claim.setStatus("PAID");
        claim.setPaidAt(Instant.now());
        claimRepo.save(claim);
        String after = auditSnapshot.toJson(Map.of("status", "PAID", "paidAt", claim.getPaidAt().toString()));
        auditService.log(actor.getId(), "EXPENSE_MARKED_PAID", claimId, before, after);
        notificationService.send(claim.getEmployeeUserId(), "EXPENSE_PAID",
                "Expense Paid",
                "Your " + categoryName(claim.getCategoryId()) + " claim for " + String.format("₹%.2f", claim.getAmount()) + " has been paid.",
                "/assets?tab=claims");
        return toClaimResponse(claim, categoryName(claim.getCategoryId()));
    }

    // ── Manager: all team claims (full lifecycle) ─────────

    @Transactional(readOnly = true)
    public List<ExpenseClaimResponse> allTeamClaims(String actorEmail) {
        User actor = requireActor(actorEmail);
        requirePermission(actor, VIEW_TEAM);
        List<UUID> reportIds = historyRepo.findCurrentDirectReportIds(actor.getId());
        if (reportIds.isEmpty()) return List.of();
        return toClaimResponses(claimRepo.findSummaryByEmployeeUserIdInOrderByCreatedAtDesc(reportIds));
    }

    // ── Manager tile summary ──────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> managerTileSummary(String actorEmail) {
        User actor = requireActor(actorEmail);
        requirePermission(actor, VIEW_TEAM);
        List<UUID> reportIds = historyRepo.findCurrentDirectReportIds(actor.getId());
        long pendingCount = reportIds.isEmpty() ? 0 :
                claimRepo.countByEmployeeUserIdInAndStatus(reportIds, "SUBMITTED");
        BigDecimal pendingAmount = reportIds.isEmpty() ? BigDecimal.ZERO :
                claimRepo.sumAmountByEmployeeUserIdInAndStatus(reportIds, "SUBMITTED");

        YearMonth now = YearMonth.now(ZoneId.of("UTC"));
        Instant from = now.atDay(1).atStartOfDay(ZoneId.of("UTC")).toInstant();
        Instant to = now.atEndOfMonth().plusDays(1).atStartOfDay(ZoneId.of("UTC")).toInstant();
        List<ExpenseClaim> approvedByMe = claimRepo.findManagerApprovedInWindow(actor.getId(), from, to);
        BigDecimal approvedAmt = approvedByMe.stream().map(ExpenseClaim::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Object> result = new HashMap<>();
        result.put("pendingCount", pendingCount);
        result.put("pendingAmount", pendingAmount);
        result.put("approvedThisMonthAmount", approvedAmt);
        result.put("approvedThisMonthCount", approvedByMe.size());
        return result;
    }

    // ── HR tile summary ───────────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> hrTileSummary(String actorEmail) {
        requirePermission(actorEmail, VIEW_ALL);
        long pendingClearance = claimRepo.findByStatus("MANAGER_APPROVED").size();
        BigDecimal pendingAmount = claimRepo.sumAmountByStatus("MANAGER_APPROVED");
        return Map.of("pendingClearanceCount", pendingClearance, "pendingAmount", pendingAmount);
    }

    // ── Guards ────────────────────────────────────────────

    /** The actor's expense-approval powers, resolved once per request (one permission query). */
    private record Approver(User user, Set<String> authorities, Set<String> activeRoleCodes, boolean holdsCustomRole) {
        boolean can(String authority) { return authorities.contains(authority); }
    }

    private Approver approver(User actor) {
        List<Role> active = EffectivePermissionService.activeRoles(actor.getRoles());
        return new Approver(actor, effectivePermissionService.coverageOf(actor),
                active.stream().map(Role::getCode).collect(Collectors.toSet()),
                active.stream().anyMatch(r -> !r.isSystem()));
    }

    private void requirePermission(String actorEmail, String authority) {
        requirePermission(requireActor(actorEmail), authority);
    }

    private void requirePermission(User actor, String authority) {
        if (!effectivePermissionService.hasAuthority(actor, authority)) {
            throw new AccessDeniedException("Permission required: " + authority);
        }
    }

    /** May reach the final-stage queue/actions at all: APPROVE:ALL holders (exactly today's
     * HR_ADMIN/SUPER_ADMIN), or a custom role's holder, since a custom role can be named as a
     * stage (V236). Which claims they may actually decide is canActAtFinalStage's per-claim call. */
    private boolean hasFinalStageAccess(Approver approver) {
        return approver.can(APPROVE_ALL) || approver.holdsCustomRole();
    }

    private void requireFinalStageAccess(Approver approver) {
        if (!hasFinalStageAccess(approver)) {
            throw new AccessDeniedException("Permission required: " + APPROVE_ALL);
        }
    }

    /**
     * Who may act at a final stage:
     * <ul>
     *   <li>null (legacy single final stage) / HR_ADMIN stage: expenses:APPROVE:ALL — exactly the
     *       HR_ADMIN + SUPER_ADMIN pair that could act there before;</li>
     *   <li>SUPER_ADMIN stage: expenses_override:APPROVE:ALL — Super Admin only, as before;</li>
     *   <li>a custom-role stage (V236): that role's active holders.</li>
     * </ul>
     * The override permission also acts at any non-HR stage — Super Admin's usual override, which
     * already let it act at the HR Admin stage (via APPROVE:ALL), never the reverse.
     */
    private boolean canActAtFinalStage(Approver approver, String stage) {
        if (stage == null || STAGE_HR_ADMIN.equals(stage)) return approver.can(APPROVE_ALL);
        if (approver.can(OVERRIDE)) return true;
        return !STAGE_SUPER_ADMIN.equals(stage) && approver.activeRoleCodes().contains(stage);
    }

    /**
     * Whether the actor holds {@code stage} outright (not merely via an override), so one approval
     * also satisfies it. SUPER_ADMIN stage: the override permission (holder set = Super Admin, as
     * before). HR_ADMIN stage: deliberately still the HR_ADMIN role itself — "HR Admin but not
     * Super Admin" can't be a permission (Super Admin holds them all), and Super Admin skipping a
     * later HR stage would change today's routing. Custom-role stage: that role's holders.
     */
    private boolean holdsStage(Approver approver, String stage) {
        if (STAGE_SUPER_ADMIN.equals(stage)) return approver.can(OVERRIDE);
        return approver.activeRoleCodes().contains(stage);
    }

    private void requireMayDecideFinalStage(Approver approver, ExpenseClaim claim) {
        User actor = approver.user();
        requireNotOwnClaim(actor, claim.getEmployeeUserId());
        if (mayDecideFinalStage(approver, claim.getPendingFinalStage(), claim.getEmployeeUserId(), claim.getManagerDecidedBy(), new HashMap<>())) return;
        if (!canActAtFinalStage(approver, claim.getPendingFinalStage())) {
            throw new AccessDeniedException("This claim is awaiting " + stageLabel(claim.getPendingFinalStage()) + " approval");
        }
        requireNotSameApproverAsManagerStage(actor, claim);
    }

    /**
     * May this person decide a claim waiting at {@code stage}? Normally whoever can act at that stage and did not
     * already decide it at the manager stage. When that leaves nobody at all (say, the only Super Admin's own claim at
     * the Super Admin stage) {@link #finalStageDeciders} names who steps in. Never the claimant.
     */
    private boolean mayDecideFinalStage(Approver approver, String stage, UUID ownerId, UUID managerDecidedBy, Map<String, Set<UUID>> holders) {
        UUID actorId = approver.user().getId();
        if (actorId.equals(ownerId)) return false;
        boolean atStage = canActAtFinalStage(approver, stage);
        if (atStage && !actorId.equals(managerDecidedBy)) return true;
        if (!atStage && !approver.can(APPROVE_ALL)) return false;
        return finalStageDeciders(stage, ownerId, managerDecidedBy, holders).contains(actorId);
    }

    /**
     * The people a claim waiting at {@code stage} is for, so that it can never be stuck: whoever holds the stage;
     * failing that, anyone else who approves expenses for the whole company; and only when there is no such second
     * person, the one who already approved it at the manager stage. Never the claimant.
     */
    private Set<UUID> finalStageDeciders(String stage, UUID ownerId, UUID managerDecidedBy, Map<String, Set<UUID>> holders) {
        Set<UUID> atStage = holders.computeIfAbsent(String.valueOf(stage), k -> finalStageHolders(stage));
        Set<UUID> others = without(atStage, ownerId, managerDecidedBy);
        if (!others.isEmpty()) return others;
        Set<UUID> companyWide = holders.computeIfAbsent(STAGE_HR_ADMIN, k -> finalStageHolders(STAGE_HR_ADMIN));
        others = without(companyWide, ownerId, managerDecidedBy);
        if (!others.isEmpty()) return others;
        Set<UUID> anyone = new LinkedHashSet<>(atStage);
        anyone.addAll(companyWide);
        return without(anyone, ownerId, null);
    }

    /** Every active user {@link #canActAtFinalStage} would accept at this stage, except overriding Super Admins at a custom-role stage. */
    private Set<UUID> finalStageHolders(String stage) {
        if (stage == null || STAGE_HR_ADMIN.equals(stage)) return effectivePermissionService.activeUserIdsWithAuthority("expenses", "APPROVE", "ALL");
        if (!STAGE_SUPER_ADMIN.equals(stage)) {
            Set<UUID> holders = roleRepo.findByCode(stage).filter(Role::isActive)
                    .map(r -> userRepo.findHoldersOfRole(r.getId()).stream().filter(User::isActive).map(User::getId).collect(Collectors.toSet()))
                    .orElse(Set.of());
            if (!holders.isEmpty()) return holders;
        }
        return effectivePermissionService.activeUserIdsWithAuthority("expenses_override", "APPROVE", "ALL");
    }

    private static Set<UUID> without(Set<UUID> ids, UUID a, UUID b) {
        return ids.stream().filter(id -> !id.equals(a) && !id.equals(b)).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Who decides a new claim: the employee's reporting manager when that person can approve expenses, otherwise
     * everyone who approves expenses for the whole company. Never the claimant.
     */
    private Set<UUID> managerStageApprovers(UUID employeeId) {
        Optional<UUID> manager = historyRepo.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)
                .map(EmployeeManagerHistory::getManagerUserId)
                .filter(id -> !id.equals(employeeId))
                .flatMap(userRepo::findById)
                .filter(m -> m.isActive() && m.getDeletedAt() == null && effectivePermissionService.hasAuthority(m, APPROVE_TEAM))
                .map(User::getId);
        if (manager.isPresent()) return Set.of(manager.get());
        return without(effectivePermissionService.activeUserIdsWithAuthority("expenses", "APPROVE", "ALL"), employeeId, null);
    }

    /** Tells whoever can decide the stage the claim has just reached that it is waiting for them. */
    private void notifyFinalStage(ExpenseClaim claim, String catName) {
        String message = employeeName(claim.getEmployeeUserId()) + "'s " + catName + " claim for "
                + String.format("₹%.2f", claim.getAmount()) + " is waiting for your approval.";
        for (UUID id : finalStageDeciders(claim.getPendingFinalStage(), claim.getEmployeeUserId(), claim.getManagerDecidedBy(), new HashMap<>())) {
            notificationService.send(id, "EXPENSE_SUBMITTED", "Expense Claim Awaiting Approval", message, "/approvals?type=EXPENSE&stage=FINAL");
        }
    }

    /** Who rejected at a final stage, for the employee's notice: the stage they hold, else their own role. */
    private String finalStageApproverLabel(Approver approver, String stage) {
        if (stage != null && holdsStage(approver, stage)) return stageLabel(stage);
        if (approver.activeRoleCodes().contains(STAGE_SUPER_ADMIN)) return stageLabel(STAGE_SUPER_ADMIN);
        if (approver.activeRoleCodes().contains(STAGE_HR_ADMIN)) return stageLabel(STAGE_HR_ADMIN);
        return EffectivePermissionService.activeRoles(approver.user().getRoles()).stream().filter(r -> !r.isSystem())
                .map(Role::getDisplayName).filter(Objects::nonNull).sorted().findFirst().orElse("the final approver");
    }

    // Closes the loophole an HR Admin/Super Admin override at the Manager stage would otherwise
    // open: without this, the same person could clear BOTH the Manager stage (via
    // requireCurrentManagerOf's override) and the HR/final stage of one claim, single-handedly.
    // Not currently an intentional part of the workflow for any role — every stage is meant to be
    // a distinct check by a distinct person.
    private void requireNotSameApproverAsManagerStage(User actor, ExpenseClaim claim) {
        if (actor.getId().equals(claim.getManagerDecidedBy())) {
            throw new AccessDeniedException("You already decided this claim at the Manager stage — a different approver is required for final approval.");
        }
    }

    /** The final (non-Manager) stage after {@code current} in the claim's snapshotted stage list,
     * or null when {@code current} is the last one (or the claim predates V201's stage list). */
    private String nextFinalStage(ExpenseClaim claim, String current) {
        if (claim.getApprovalStages() == null || current == null) return null;
        List<String> stages = ApprovalRuleEvaluationService.parseStages(claim.getApprovalStages());
        int i = stages.indexOf(current);
        for (int j = i + 1; i >= 0 && j < stages.size(); j++) {
            if (ApprovalRuleEvaluationService.isFinalStage(stages.get(j))) return stages.get(j);
        }
        return null;
    }

    private String stageLabel(String stage) {
        if (STAGE_SUPER_ADMIN.equals(stage)) return "Super Admin";
        if (STAGE_HR_ADMIN.equals(stage)) return "HR Admin";
        if (stage == null) return "HR Admin or Super Admin";
        // A custom-role stage (V236): its display name, falling back to the code if since deleted.
        return roleRepo.findByCode(stage).map(Role::getDisplayName).orElse(stage);
    }

    /** MANAGER if {@code actor} is the employee's actual current reporting manager, otherwise
     * whichever final-approver role they used to clear requireCurrentManagerOf's override branch
     * (HR_ADMIN/SUPER_ADMIN) — i.e. this IS an override of the real manager. Snapshotted onto the
     * claim at decision time rather than re-derived later, since the employee's reporting manager
     * can change afterward. */
    private String resolveManagerStageApproverRole(User actor, UUID employeeUserId) {
        Optional<EmployeeManagerHistory> current = historyRepo.findByEmployeeUserIdAndEffectiveToIsNull(employeeUserId);
        if (current.isPresent() && current.get().getManagerUserId().equals(actor.getId())) {
            return ApprovalRuleEvaluationService.ROLE_MANAGER;
        }
        // Audit/display label only (not an access decision) — left as a role-code check.
        boolean isSuperAdmin = actor.getRoles().stream().anyMatch(r -> "SUPER_ADMIN".equals(r.getCode()));
        return isSuperAdmin ? "SUPER_ADMIN" : "HR_ADMIN";
    }

    private String managerStageApproverPhrase(String approverRole) {
        if (ApprovalRuleEvaluationService.ROLE_MANAGER.equals(approverRole)) return "by your manager";
        return "by " + stageLabel(approverRole) + " on behalf of your manager";
    }

    /**
     * Manager-stage gate — permission AND eligibility, never the reporting line alone:
     * nobody decides their own claim; expenses:APPROVE:ALL holders (HR_ADMIN/SUPER_ADMIN by
     * default, or a custom role granted it) may decide any claim; everyone else needs
     * expenses:APPROVE:TEAM (Manager, or any custom role granted it — no built-in role required)
     * AND must be the employee's current reporting manager.
     */
    private void requireCurrentManagerOf(Approver approver, UUID employeeUserId) {
        requireNotOwnClaim(approver.user(), employeeUserId);
        if (approver.can(APPROVE_ALL)) return;
        if (!approver.can(APPROVE_TEAM)) {
            throw new AccessDeniedException("Permission required: " + APPROVE_TEAM);
        }
        EmployeeManagerHistory current = historyRepo.findByEmployeeUserIdAndEffectiveToIsNull(employeeUserId)
                .orElseThrow(() -> new AccessDeniedException("Employee has no assigned manager"));
        if (!current.getManagerUserId().equals(approver.user().getId())) {
            throw new AccessDeniedException("You are not the current manager of this employee");
        }
    }

    private void requireNotOwnClaim(User actor, UUID claimOwnerUserId) {
        if (actor.getId().equals(claimOwnerUserId)) {
            throw new AccessDeniedException("You cannot decide on your own expense claim");
        }
    }

    private ExpenseClaim requireClaimInStatus(UUID claimId, String expectedStatus) {
        ExpenseClaim claim = claimRepo.findById(claimId)
                .orElseThrow(() -> new IllegalArgumentException("Expense claim not found"));
        if (!expectedStatus.equals(claim.getStatus())) {
            throw new IllegalStateException(
                    "Claim is in status " + claim.getStatus() + ", expected " + expectedStatus);
        }
        return claim;
    }

    private User requireActor(String email) {
        return userRepo.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    // ── Mappers ───────────────────────────────────────────

    private ExpenseCategoryResponse toCategoryResponse(ExpenseCategory c) {
        return ExpenseCategoryResponse.builder()
                .id(c.getId()).name(c.getName())
                .requiresReceiptAbove(c.getRequiresReceiptAbove())
                .dailyLimit(c.getDailyLimit())
                .secondApprovalAbove(c.getSecondApprovalAbove())
                .build();
    }

    private ExpenseClaimResponse toClaimResponse(ExpenseClaim c, String catName) {
        return ExpenseClaimResponse.builder()
                .id(c.getId())
                .employeeUserId(c.getEmployeeUserId())
                .employeeName(employeeName(c.getEmployeeUserId()))
                .categoryId(c.getCategoryId())
                .categoryName(catName)
                .amount(c.getAmount())
                .expenseDate(c.getExpenseDate())
                .businessPurpose(c.getBusinessPurpose())
                // receiptUrl deliberately omitted here: the stored value is the full base64 data:
                // URI (can be several MB), and nothing on the frontend reads this field from a
                // response — receipts are always fetched on demand via the dedicated, authorized
                // GET /claims/{id}/receipt endpoint (see ReceiptViewerModal). Inlining it here was
                // turning every claim in a list response into a multi-MB payload for no reader.
                .status(c.getStatus())
                .managerDecidedByName(c.getManagerDecidedBy() != null ? employeeName(c.getManagerDecidedBy()) : null)
                .managerDecidedAt(c.getManagerDecidedAt())
                .managerRejectionReason(c.getManagerRejectionReason())
                .managerApprovedByRole(c.getManagerApprovedByRole())
                .finalDecidedByName(c.getFinalDecidedBy() != null ? employeeName(c.getFinalDecidedBy()) : null)
                .finalDecidedAt(c.getFinalDecidedAt())
                .finalRejectionReason(c.getFinalRejectionReason())
                .paidAt(c.getPaidAt())
                .createdAt(c.getCreatedAt())
                .requiresSecondApproval(c.isRequiresSecondApproval())
                .pendingFinalStage(c.getPendingFinalStage())
                .build();
    }

    private String employeeName(UUID userId) {
        return employeeRepo.findById(userId).map(Employee::getFullName)
                .orElseGet(() -> userRepo.findById(userId).map(User::getEmail).orElse("Unknown"));
    }

    private String categoryName(Integer categoryId) {
        return categoryRepo.findById(categoryId).map(ExpenseCategory::getName).orElse("Unknown");
    }

    /**
     * Batched equivalent of {@code claims.stream().map(c -> toClaimResponse(c,
     * categoryName(c.getCategoryId())))} — that per-row form was an N+1 (up to 4 extra queries per
     * row: category name + up to 3 employee-name lookups), which made every expense-claim list
     * endpoint (My Claims, pending-for-manager, pending-for-final-approver, cleared-for-payroll,
     * team claims) scale with row count against a remote DB. This resolves all category and
     * employee names in bulk up front instead.
     */
    private List<ExpenseClaimResponse> toClaimResponses(List<ExpenseClaimSummary> claims) {
        if (claims.isEmpty()) return List.of();
        Set<Integer> categoryIds = claims.stream().map(ExpenseClaimSummary::getCategoryId).collect(Collectors.toSet());
        Map<Integer, String> catNamesById = categoryRepo.findAllById(categoryIds).stream()
                .collect(Collectors.toMap(ExpenseCategory::getId, ExpenseCategory::getName));

        Set<UUID> employeeIds = new HashSet<>();
        for (ExpenseClaimSummary c : claims) {
            employeeIds.add(c.getEmployeeUserId());
            if (c.getManagerDecidedBy() != null) employeeIds.add(c.getManagerDecidedBy());
            if (c.getFinalDecidedBy() != null) employeeIds.add(c.getFinalDecidedBy());
        }
        Map<UUID, String> namesById = new HashMap<>();
        for (Object[] row : employeeRepo.findNamesByUserIds(employeeIds)) {
            namesById.put((UUID) row[0], (String) row[1]);
        }
        Set<UUID> missing = new HashSet<>(employeeIds);
        missing.removeAll(namesById.keySet());
        if (!missing.isEmpty()) {
            for (User u : userRepo.findAllById(missing)) {
                namesById.put(u.getId(), u.getEmail());
            }
        }

        return claims.stream()
                .map(c -> ExpenseClaimResponse.builder()
                        .id(c.getId())
                        .employeeUserId(c.getEmployeeUserId())
                        .employeeName(namesById.getOrDefault(c.getEmployeeUserId(), "Unknown"))
                        .categoryId(c.getCategoryId())
                        .categoryName(catNamesById.getOrDefault(c.getCategoryId(), "Unknown"))
                        .amount(c.getAmount())
                        .expenseDate(c.getExpenseDate())
                        .businessPurpose(c.getBusinessPurpose())
                        // receiptUrl omitted — see toClaimResponse's comment above.
                        .status(c.getStatus())
                        .managerDecidedByName(c.getManagerDecidedBy() != null ? namesById.get(c.getManagerDecidedBy()) : null)
                        .managerDecidedAt(c.getManagerDecidedAt())
                        .managerRejectionReason(c.getManagerRejectionReason())
                        .managerApprovedByRole(c.getManagerApprovedByRole())
                        .finalDecidedByName(c.getFinalDecidedBy() != null ? namesById.get(c.getFinalDecidedBy()) : null)
                        .finalDecidedAt(c.getFinalDecidedAt())
                        .finalRejectionReason(c.getFinalRejectionReason())
                        .paidAt(c.getPaidAt())
                        .createdAt(c.getCreatedAt())
                        .requiresSecondApproval(c.isRequiresSecondApproval())
                        .pendingFinalStage(c.getPendingFinalStage())
                        .build())
                .collect(Collectors.toList());
    }
}
