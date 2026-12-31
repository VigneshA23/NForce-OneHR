package com.nforce.onehr.service;

import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.dto.EmployeeResponse;
import com.nforce.onehr.dto.asset.AssetAssignmentResponse;
import com.nforce.onehr.dto.doc.RequiredDocumentDto;
import com.nforce.onehr.dto.onboarding.*;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.OnboardingChecklist;
import com.nforce.onehr.entity.OnboardingChecklistItem;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.ApprovalGuards;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Checklist/orchestration layer over Employee, Documents and Assets.
 * Pre-boarding items and the two setup tasks with no existing system of
 * record ("Email & system access created", "Payroll & benefits enrolment")
 * are stored and manually checked off by HR. "Required documents verified",
 * "Laptop assigned" and "Access card assigned" are computed live from
 * DocumentService / AssetService on every read — never persisted — so the
 * checklist can never drift out of sync with the real document/asset state.
 */
@Service
@RequiredArgsConstructor
public class OnboardingService {

    private static final int ATTENTION_WINDOW_DAYS = 2;

    private final OnboardingChecklistRepository checklistRepo;
    private final OnboardingChecklistItemRepository itemRepo;
    private final EmployeeRepository employeeRepo;
    private final EmployeeManagerHistoryRepository historyRepo;
    private final UserRepository userRepo;
    private final EmployeeService employeeService;
    private final DocumentService documentService;
    private final AssetService assetService;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final ExitCaseRepository exitCaseRepository;
    private final EffectivePermissionService effectivePermissionService;

    // ── Start a new flow ───────────────────────────────────

    @Transactional
    public OnboardingChecklistDetailDto startOnboarding(StartOnboardingRequest req, String actorEmail) {
        User actor = requireAuthority(actorEmail, "onboarding:CREATE:ALL");

        UUID employeeUserId = req.getEmployeeUserId();
        if (!employeeRepo.existsById(employeeUserId)) {
            throw new NoSuchElementException("Employee not found: " + employeeUserId);
        }

        requireNotExiting(employeeUserId);
        if (checklistRepo.existsByEmployeeUserId(employeeUserId)) {
            throw new IllegalStateException("Onboarding has already been started for this employee");
        }

        Employee emp = employeeRepo.findById(employeeUserId)
                .orElseThrow(() -> new NoSuchElementException("Employee not found: " + employeeUserId));
        LocalDate joining = emp.getJoiningDate();

        OnboardingChecklist checklist = OnboardingChecklist.builder()
                .employeeUserId(employeeUserId)
                .startedBy(actor.getId())
                .build();
        checklist = checklistRepo.save(checklist);

        List<OnboardingChecklistItem> items = List.of(
                item(checklist.getId(), "PRE_BOARDING", "OFFER_LETTER_COUNTERSIGNED", "Offer letter countersigned", joining.minusDays(8)),
                item(checklist.getId(), "PRE_BOARDING", "WELCOME_EMAIL_SENT", "Welcome email & day-1 logistics sent", joining.minusDays(2)),
                item(checklist.getId(), "PRE_BOARDING", "BUDDY_ASSIGNED", "Onboarding buddy assigned", joining.minusDays(2)),
                item(checklist.getId(), "PRE_BOARDING", "WORKSTATION_READY", "Workstation & seating prepared", joining.minusDays(1)),
                item(checklist.getId(), "SETUP", "EMAIL_ACCESS_CREATED", "Email & system access created", joining.minusDays(2)),
                item(checklist.getId(), "SETUP", "PAYROLL_ENROLLED", "Payroll & benefits enrolment", joining.plusDays(2))
        );
        itemRepo.saveAll(items);

        auditService.log(actor.getId(), "ONBOARDING_STARTED", employeeUserId);
        notificationService.send(employeeUserId, "ONBOARDING_STARTED",
                "Onboarding started",
                "Your onboarding checklist has been created. HR will guide you through the next steps.",
                "/my-documents");

        return detail(checklist.getId());
    }

    // ── Queue ───────────────────────────────────────────────

    @Transactional
    public List<OnboardingChecklistSummaryDto> listQueue(String actorEmail) {
        requireAuthority(actorEmail, "onboarding:VIEW:ALL");
        LocalDate today = LocalDate.now();
        List<OnboardingChecklist> all = checklistRepo.findAllWithActiveEmployee();

        return all.stream()
                .map(c -> employeeRepo.findById(c.getEmployeeUserId()).map(emp -> {
                    Computed computed = compute(c, emp, today);
                    return toSummary(c, emp, computed);
                }))
                .filter(Optional::isPresent)
                .map(Optional::get)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<EmployeeResponse> eligibleEmployees(String actorEmail) {
        requireAuthority(actorEmail, "onboarding:VIEW:ALL");
        Set<UUID> onboarded = checklistRepo.findAll().stream()
                .map(OnboardingChecklist::getEmployeeUserId)
                .collect(Collectors.toSet());
        return employeeService.listEmployees().stream()
                .filter(e -> e.isActive() && !onboarded.contains(e.getUserId()))
                .collect(Collectors.toList());
    }

    // Server-side searched/paginated Pending tab (ONEHR-488/489) — filters and pages at the
    // database via EmployeeRepository#findEligibleForOnboarding instead of loading every
    // not-yet-onboarded employee into the browser to filter/paginate client-side.
    @Transactional(readOnly = true)
    public Page<EmployeeResponse> eligibleEmployeesPaged(String actorEmail, String search, int page, int size) {
        requireAuthority(actorEmail, "onboarding:VIEW:ALL");
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.ASC, "fullName"));
        return employeeService.listEligibleForOnboarding(search, pageable);
    }

    // Server-side searched/paginated Onboarding Started / Successfully Onboarded tabs
    // (ONEHR-488/489). Filters and pages at the database (OnboardingChecklistRepository
    // #searchByStatus) so #compute's per-employee document/asset lookups only run for the
    // current page's rows, not every checklist on every request. DEACTIVATED is the history tab
    // for IN_PROGRESS checklists whose employee was deactivated mid-onboarding — they're excluded
    // from IN_PROGRESS (and #stats' started/overdue counts) since they're no longer active cases.
    @Transactional(readOnly = true)
    public Page<OnboardingChecklistSummaryDto> searchQueue(String actorEmail, String status, String search, int page, int size) {
        requireAuthority(actorEmail, "onboarding:VIEW:ALL");
        if (!"IN_PROGRESS".equals(status) && !"COMPLETED".equals(status) && !"DEACTIVATED".equals(status)) {
            throw new IllegalArgumentException("status must be IN_PROGRESS, COMPLETED or DEACTIVATED");
        }
        String pattern = (search == null || search.isBlank()) ? "%" : "%" + search.trim().toLowerCase() + "%";
        Sort sort = "COMPLETED".equals(status)
                ? Sort.by(Sort.Direction.DESC, "completedAt")
                : Sort.by(Sort.Direction.DESC, "startedAt");
        Pageable pageable = PageRequest.of(page, size, sort);
        LocalDate today = LocalDate.now();

        Page<OnboardingChecklist> rows = "DEACTIVATED".equals(status)
                ? checklistRepo.searchDeactivatedInProgress(pattern, pageable)
                : checklistRepo.searchByStatus(status, pattern, pageable);
        return rows
                .map(c -> {
                    Employee emp = employeeRepo.findById(c.getEmployeeUserId())
                            .orElseThrow(() -> new NoSuchElementException("Employee not found: " + c.getEmployeeUserId()));
                    return toSummary(c, emp, compute(c, emp, today));
                });
    }

    // Aggregate KPI cards for the Onboarding page header — one full-corpus computation (the
    // same one #listQueue/#eligibleEmployees always did) reduced to a handful of counts, kept
    // independent of pagination/search so the cards never lag behind or get capped by whichever
    // page a tab happens to be showing.
    @Transactional(readOnly = true)
    public OnboardingStatsDto stats(String actorEmail) {
        requireAuthority(actorEmail, "onboarding:VIEW:ALL");
        long pendingCount = eligibleEmployees(actorEmail).size();
        List<OnboardingChecklistSummaryDto> all = listQueue(actorEmail);
        // A deactivated employee's still-open checklist isn't an active onboarding case — counted
        // separately (Deactivated tab) rather than in Onboarding Started / Overdue Tasks.
        List<OnboardingChecklistSummaryDto> started = all.stream()
                .filter(r -> !r.isArchived() && r.isActive()).collect(Collectors.toList());
        long deactivatedCount = all.stream().filter(r -> !r.isArchived() && !r.isActive()).count();
        List<OnboardingChecklistSummaryDto> completed = all.stream()
                .filter(OnboardingChecklistSummaryDto::isArchived).collect(Collectors.toList());
        long overdueCount = started.stream().filter(r -> "OVERDUE".equals(r.getStatus())).count();

        LocalDate today = LocalDate.now();
        long completedThisMonth = completed.stream()
                .filter(r -> r.getCompletedDate() != null
                        && r.getCompletedDate().getYear() == today.getYear()
                        && r.getCompletedDate().getMonthValue() == today.getMonthValue())
                .count();
        long avgDays = completed.isEmpty() ? 0 : Math.round(completed.stream()
                .mapToLong(r -> r.getDurationDays() != null ? r.getDurationDays() : 0L)
                .average().orElse(0));

        return OnboardingStatsDto.builder()
                .pendingCount(pendingCount)
                .startedCount(started.size())
                .completedCount(completed.size())
                .overdueCount(overdueCount)
                .deactivatedCount(deactivatedCount)
                .completedThisMonthCount(completedThisMonth)
                .avgCompletionDays(avgDays)
                .build();
    }

    // ── Detail ──────────────────────────────────────────────

    @Transactional
    public OnboardingChecklistDetailDto getDetail(UUID checklistId, String actorEmail) {
        requireAuthority(actorEmail, "onboarding:VIEW:ALL");
        return detail(checklistId);
    }

    // Unchecked — for returning the result of an operation whose own permission was already checked.
    private OnboardingChecklistDetailDto detail(UUID checklistId) {
        OnboardingChecklist checklist = checklistRepo.findById(checklistId)
                .orElseThrow(() -> new NoSuchElementException("Onboarding checklist not found: " + checklistId));
        Employee emp = employeeRepo.findById(checklist.getEmployeeUserId())
                .orElseThrow(() -> new NoSuchElementException("Employee not found: " + checklist.getEmployeeUserId()));

        LocalDate today = LocalDate.now();
        Computed c = compute(checklist, emp, today);
        boolean archived = "COMPLETED".equals(checklist.getStatus());
        boolean locked = isExiting(checklist.getEmployeeUserId());
        boolean readyToComplete = !locked && "IN_PROGRESS".equals(checklist.getStatus()) && c.doneItems == c.totalItems;

        List<TimelineEntryDto> timeline = new ArrayList<>();
        timeline.add(TimelineEntryDto.builder().at(checklist.getStartedAt())
                .text("Onboarding started").meta("checklist generated for pre-boarding, documents and setup").build());
        Stream.concat(c.preBoarding.stream(), c.setup.stream())
                .filter(i -> !i.isAuto() && i.getDoneAt() != null)
                .forEach(i -> timeline.add(TimelineEntryDto.builder().at(i.getDoneAt())
                        .text(i.getLabel()).meta("checked off by " + i.getDoneByName()).build()));
        if (archived && checklist.getCompletedAt() != null) {
            timeline.add(TimelineEntryDto.builder().at(checklist.getCompletedAt())
                    .text("Onboarding complete").meta("all tasks done · archived").build());
        }
        timeline.sort(Comparator.comparing(TimelineEntryDto::getAt));

        return OnboardingChecklistDetailDto.builder()
                .checklistId(checklist.getId())
                .employeeUserId(emp.getUserId())
                .employeeName(emp.getFullName())
                .employeeCode(emp.getEmployeeCode())
                .departmentName(emp.getDepartment() != null ? emp.getDepartment().getName() : null)
                .designationName(emp.getDesignation() != null ? emp.getDesignation().getTitle() : null)
                .locationName(emp.getLocation() != null ? emp.getLocation().getName() : null)
                .managerName(currentManagerName(emp.getUserId()))
                .joiningDate(emp.getJoiningDate())
                .active(isActive(emp))
                .archived(archived)
                .locked(locked)
                .status(archived ? "COMPLETE" : c.statusLabel)
                .completedAt(checklist.getCompletedAt())
                .readyToComplete(readyToComplete)
                .totalItems(c.totalItems)
                .doneItems(c.doneItems)
                .preBoarding(c.preBoarding)
                .setup(c.setup)
                .documentsItem(c.documentsItem)
                .documentsBreakdown(c.documentsBreakdown)
                .timeline(timeline)
                .build();
    }

    // ── Explicit completion (HR-triggered; no longer an automatic side effect of reads) ──

    @Transactional
    public OnboardingChecklistDetailDto completeOnboarding(UUID checklistId, String actorEmail) {
        User actor = requireAuthority(actorEmail, "onboarding:APPROVE:ALL");
        OnboardingChecklist checklist = checklistRepo.findById(checklistId)
                .orElseThrow(() -> new NoSuchElementException("Onboarding checklist not found: " + checklistId));
        ApprovalGuards.assertNotOwn(actor.getId(), checklist.getEmployeeUserId(), "onboarding");
        requireNotExiting(checklist.getEmployeeUserId());
        if (!"IN_PROGRESS".equals(checklist.getStatus())) {
            throw new IllegalStateException("This onboarding flow is not in progress");
        }
        Employee emp = employeeRepo.findById(checklist.getEmployeeUserId())
                .orElseThrow(() -> new NoSuchElementException("Employee not found: " + checklist.getEmployeeUserId()));

        Computed c = compute(checklist, emp, LocalDate.now());
        if (c.doneItems != c.totalItems) {
            throw new IllegalStateException("Onboarding is not ready to be completed — some items are still pending");
        }

        // Atomic conditional update, not a read-then-write: if another request completed this
        // same checklist between our read above and now, rowsUpdated is 0 and we reject cleanly
        // instead of both requests writing COMPLETED and both logging a completion audit entry.
        int rowsUpdated = checklistRepo.completeIfInProgress(checklistId, Instant.now());
        if (rowsUpdated == 0) {
            throw new IllegalStateException("This onboarding flow is not in progress");
        }
        auditService.log(actor.getId(), "ONBOARDING_COMPLETED", checklist.getEmployeeUserId());

        return detail(checklistId);
    }

    // ── Toggle a manual item ────────────────────────────────

    @Transactional
    public OnboardingChecklistDetailDto toggleItem(UUID checklistId, UUID itemId, String actorEmail) {
        User actor = requireAuthority(actorEmail, "onboarding:EDIT:ALL");
        OnboardingChecklist checklist = checklistRepo.findById(checklistId)
                .orElseThrow(() -> new NoSuchElementException("Onboarding checklist not found: " + checklistId));
        OnboardingChecklistItem item = itemRepo.findById(itemId)
                .orElseThrow(() -> new NoSuchElementException("Checklist item not found: " + itemId));
        if (!item.getChecklistId().equals(checklistId)) {
            throw new IllegalArgumentException("Item does not belong to this checklist");
        }
        if ("COMPLETED".equals(checklist.getStatus())) {
            throw new IllegalStateException("This onboarding flow is already complete and archived");
        }
        requireNotExiting(checklist.getEmployeeUserId());
        if (item.isNotApplicable()) {
            throw new IllegalStateException("This task was marked Not Applicable");
        }

        item.setDone(!item.isDone());
        if (item.isDone()) {
            item.setDoneAt(Instant.now());
            item.setDoneBy(actor.getId());
        } else {
            item.setDoneAt(null);
            item.setDoneBy(null);
        }
        itemRepo.save(item);
        auditService.log(actor.getId(),
                item.isDone() ? "ONBOARDING_ITEM_CHECKED" : "ONBOARDING_ITEM_UNCHECKED",
                checklist.getEmployeeUserId());

        return detail(checklistId);
    }

    // ── Exit ────────────────────────────────────────────────

    private static final Set<String> EXIT_APPROVED =
            Set.of(ExitCase.APPROVED, ExitCase.CLEARANCE_COMPLETED, ExitCase.COMPLETED);

    private boolean isExiting(UUID employeeUserId) {
        return exitCaseRepository.findFirstByEmployeeUserIdAndStatusIn(employeeUserId, EXIT_APPROVED).isPresent();
    }

    private void requireNotExiting(UUID employeeUserId) {
        if (isExiting(employeeUserId)) {
            throw new IllegalStateException("This employee's exit is approved, so onboarding can no longer be changed");
        }
    }

    /** The unfinished manual tasks of someone whose exit is approved. The caller is guarded by the exit permission. */
    @Transactional(readOnly = true)
    public List<OnboardingItemDto> pendingForExit(UUID caseId) {
        return unfinishedItems(approvedExit(caseId)).stream().map(this::toManualDto).collect(Collectors.toList());
    }

    /** The one change still allowed after approval: recording that unfinished tasks will not be done. */
    @Transactional
    public List<OnboardingItemDto> markNotApplicable(UUID caseId, Collection<UUID> itemIds, String actorEmail) {
        User actor = userRepo.findByEmail(actorEmail).orElseThrow(() -> new IllegalStateException("Actor not found"));
        ExitCase exit = approvedExit(caseId);
        if (exit.getEmployeeUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You cannot change your own onboarding");
        }
        List<OnboardingChecklistItem> marked = unfinishedItems(exit).stream()
                .filter(i -> itemIds.contains(i.getId())).collect(Collectors.toList());
        marked.forEach(i -> i.setNotApplicable(true));
        itemRepo.saveAll(marked);
        if (!marked.isEmpty()) {
            auditService.log(actor.getId(), "ONBOARDING_ITEM_NOT_APPLICABLE", exit.getEmployeeUserId());
        }
        return pendingForExit(caseId);
    }

    private ExitCase approvedExit(UUID caseId) {
        ExitCase exit = exitCaseRepository.findById(caseId)
                .orElseThrow(() -> new NoSuchElementException("Exit case not found"));
        if (!EXIT_APPROVED.contains(exit.getStatus())) {
            throw new IllegalStateException("The exit is not approved yet");
        }
        return exit;
    }

    private List<OnboardingChecklistItem> unfinishedItems(ExitCase exit) {
        return checklistRepo.findByEmployeeUserId(exit.getEmployeeUserId())
                .filter(c -> !"COMPLETED".equals(c.getStatus()))
                .map(c -> itemRepo.findByChecklistIdOrderByDueDateAsc(c.getId()).stream()
                        .filter(i -> !i.isDone() && !i.isNotApplicable()).collect(Collectors.toList()))
                .orElseGet(List::of);
    }

    // ── Computation ─────────────────────────────────────────

    private static class Computed {
        List<OnboardingItemDto> preBoarding;
        List<OnboardingItemDto> setup;
        OnboardingItemDto documentsItem;
        List<DocumentsBreakdownDto> documentsBreakdown;
        int totalItems;
        int doneItems;
        String statusLabel;
    }

    private Computed compute(OnboardingChecklist checklist, Employee emp, LocalDate today) {
        List<OnboardingChecklistItem> stored = itemRepo.findByChecklistIdOrderByDueDateAsc(checklist.getId());

        List<OnboardingItemDto> preBoarding = stored.stream()
                .filter(i -> "PRE_BOARDING".equals(i.getCategory()))
                .map(this::toManualDto)
                .collect(Collectors.toList());

        List<OnboardingItemDto> setupManual = stored.stream()
                .filter(i -> "SETUP".equals(i.getCategory()))
                .map(this::toManualDto)
                .collect(Collectors.toList());

        List<AssetAssignmentResponse> assignments = assetService.currentAssignmentsForEmployee(emp.getUserId());
        LocalDate setupAutoDue = emp.getJoiningDate().minusDays(1);
        List<OnboardingItemDto> setup = new ArrayList<>();
        setup.add(autoAssetItem("LAPTOP_ASSIGNED", "Laptop assigned", "Laptop", assignments, setupAutoDue));
        setup.add(autoAssetItem("ACCESS_CARD_ASSIGNED", "Access card assigned", "Access Card", assignments, setupAutoDue));
        setup.addAll(setupManual);

        List<RequiredDocumentDto> required = documentService.requiredDocumentsFor(emp.getUserId());
        List<DocumentsBreakdownDto> breakdown = required.stream()
                .map(r -> DocumentsBreakdownDto.builder()
                        .documentTypeName(r.getDocumentTypeName())
                        .status(!r.isUploaded() ? "MISSING" : r.getStatus())
                        .build())
                .collect(Collectors.toList());
        long verifiedCount = required.stream().filter(r -> "VERIFIED".equals(r.getStatus())).count();
        boolean docsComplete = !required.isEmpty() && required.stream().allMatch(r -> "VERIFIED".equals(r.getStatus()));
        OnboardingItemDto documentsItem = OnboardingItemDto.builder()
                .itemKey("DOCUMENTS_VERIFIED")
                .label("Required documents verified")
                .category("DOCUMENTS")
                .auto(true)
                .source("Documents")
                .done(docsComplete)
                .meta(verifiedCount + " of " + required.size() + " required documents verified")
                .build();

        int total = (int) Stream.concat(preBoarding.stream(), setup.stream()).filter(i -> !i.isNotApplicable()).count() + 1;
        int done = (int) (preBoarding.stream().filter(i -> i.isDone() && !i.isNotApplicable()).count()
                + setup.stream().filter(i -> i.isDone() && !i.isNotApplicable()).count()
                + (docsComplete ? 1 : 0));

        List<OnboardingItemDto> dueTracked = Stream.concat(preBoarding.stream(), setup.stream())
                .filter(i -> !i.isNotApplicable()).collect(Collectors.toList());
        boolean anyOverdue = dueTracked.stream()
                .anyMatch(i -> !i.isDone() && i.getDueDate() != null && i.getDueDate().isBefore(today));
        boolean anySoon = dueTracked.stream()
                .anyMatch(i -> !i.isDone() && i.getDueDate() != null && !i.getDueDate().isBefore(today)
                        && ChronoUnit.DAYS.between(today, i.getDueDate()) <= ATTENTION_WINDOW_DAYS);

        Computed c = new Computed();
        c.preBoarding = preBoarding;
        c.setup = setup;
        c.documentsItem = documentsItem;
        c.documentsBreakdown = breakdown;
        c.totalItems = total;
        c.doneItems = done;
        c.statusLabel = anyOverdue ? "OVERDUE" : anySoon ? "ATTENTION" : "ON_TRACK";
        return c;
    }

    private OnboardingChecklistSummaryDto toSummary(OnboardingChecklist checklist, Employee emp, Computed c) {
        boolean archived = "COMPLETED".equals(checklist.getStatus());

        String nextDueLabel = null;
        LocalDate nextDueDate = null;
        if (!archived) {
            List<OnboardingItemDto> incomplete = Stream.concat(c.preBoarding.stream(), c.setup.stream())
                    .filter(i -> !i.isDone() && !i.isNotApplicable())
                    .sorted(Comparator.comparing(OnboardingItemDto::getDueDate, Comparator.nullsLast(Comparator.naturalOrder())))
                    .collect(Collectors.toList());
            if (!incomplete.isEmpty()) {
                nextDueLabel = incomplete.get(0).getLabel();
                nextDueDate = incomplete.get(0).getDueDate();
            } else if (!c.documentsItem.isDone()) {
                nextDueLabel = c.documentsItem.getLabel();
            }
        }

        LocalDate completedDate = checklist.getCompletedAt() != null
                ? checklist.getCompletedAt().atZone(ZoneId.systemDefault()).toLocalDate() : null;
        Long durationDays = completedDate != null ? ChronoUnit.DAYS.between(emp.getJoiningDate(), completedDate) : null;

        return OnboardingChecklistSummaryDto.builder()
                .checklistId(checklist.getId())
                .employeeUserId(emp.getUserId())
                .employeeName(emp.getFullName())
                .employeeCode(emp.getEmployeeCode())
                .departmentName(emp.getDepartment() != null ? emp.getDepartment().getName() : null)
                .designationName(emp.getDesignation() != null ? emp.getDesignation().getTitle() : null)
                .joiningDate(emp.getJoiningDate())
                .active(isActive(emp))
                .archived(archived)
                .status(archived ? "COMPLETE" : c.statusLabel)
                .totalItems(c.totalItems)
                .doneItems(c.doneItems)
                .nextDueLabel(nextDueLabel)
                .nextDueDate(nextDueDate)
                .completedDate(completedDate)
                .durationDays(durationDays != null ? Math.abs(durationDays) : null)
                .build();
    }

    private OnboardingItemDto toManualDto(OnboardingChecklistItem item) {
        return OnboardingItemDto.builder()
                .id(item.getId())
                .itemKey(item.getItemKey())
                .label(item.getLabel())
                .category(item.getCategory())
                .auto(false)
                .dueDate(item.getDueDate())
                .done(item.isDone())
                .notApplicable(item.isNotApplicable())
                .doneAt(item.getDoneAt())
                .doneByName(item.getDoneBy() != null ? employeeOrEmailName(item.getDoneBy()) : null)
                .build();
    }

    private OnboardingItemDto autoAssetItem(String key, String label, String categoryName,
                                             List<AssetAssignmentResponse> assignments, LocalDate dueDate) {
        Optional<AssetAssignmentResponse> match = assignments.stream()
                .filter(a -> categoryName.equalsIgnoreCase(a.getCategoryName()))
                .findFirst();
        boolean done = match.isPresent();
        return OnboardingItemDto.builder()
                .itemKey(key)
                .label(label)
                .category("SETUP")
                .auto(true)
                .source("Assets")
                .dueDate(dueDate)
                .done(done)
                .doneAt(done ? match.get().getEffectiveFrom() : null)
                .doneByName(done ? "System" : null)
                .meta(done ? match.get().getAssetTag() : null)
                .build();
    }

    private OnboardingChecklistItem item(UUID checklistId, String category, String itemKey, String label, LocalDate dueDate) {
        return OnboardingChecklistItem.builder()
                .checklistId(checklistId).category(category).itemKey(itemKey).label(label).dueDate(dueDate)
                .build();
    }

    // Deactivation lives on User.active (soft delete is User.deletedAt, already filtered at the
    // repository). A missing User association is treated as active rather than hiding the row.
    private static boolean isActive(Employee emp) {
        return emp.getUser() == null || emp.getUser().isActive();
    }

    private String currentManagerName(UUID employeeUserId) {
        return historyRepo.findByEmployeeUserIdAndEffectiveToIsNull(employeeUserId)
                .map(EmployeeManagerHistory::getManagerUserId)
                .map(this::employeeOrEmailName)
                .orElse(null);
    }

    private String employeeOrEmailName(UUID userId) {
        return employeeRepo.findById(userId).map(Employee::getFullName)
                .orElseGet(() -> userRepo.findById(userId).map(User::getEmail).orElse("Unknown"));
    }

    // Every onboarding:* authority used here is seeded to exactly HR_ADMIN + SUPER_ADMIN (V225) — the
    // set the old ADMIN_ROLES check named — and matches the endpoint's own @PreAuthorize.
    private User requireAuthority(String actorEmail, String authority) {
        User actor = userRepo.findByEmail(actorEmail)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + actorEmail));
        if (!effectivePermissionService.hasAuthority(actor, authority)) {
            throw new AccessDeniedException("HR Admin or Super Admin role required");
        }
        return actor;
    }
}
