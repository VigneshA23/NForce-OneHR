package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.AssetReturnDto;
import com.nforce.onehr.dto.exit.ExitDtos.AssetReturnRequest;
import com.nforce.onehr.dto.exit.ExitDtos.ClearanceOwnerDto;
import com.nforce.onehr.dto.exit.ExitDtos.ClearanceOwnerInput;
import com.nforce.onehr.dto.exit.ExitDtos.ClearanceTaskDto;
import com.nforce.onehr.dto.exit.ExitDtos.ClearanceTemplateItem;
import com.nforce.onehr.dto.exit.ExitDtos.ClearanceUpdateRequest;
import com.nforce.onehr.dto.exit.ExitDtos.MyClearanceTask;
import com.nforce.onehr.entity.Asset;
import com.nforce.onehr.entity.AssetAssignment;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ExitAssetReturn;
import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.entity.ExitClearanceOwner;
import com.nforce.onehr.entity.ExitClearanceTask;
import com.nforce.onehr.entity.ExitClearanceTemplate;
import com.nforce.onehr.entity.ExitEvent;
import com.nforce.onehr.entity.ExitSettlementLine;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AssetAssignmentRepository;
import com.nforce.onehr.repository.AssetRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ExitAssetReturnRepository;
import com.nforce.onehr.repository.ExitCaseRepository;
import com.nforce.onehr.repository.ExitClearanceOwnerRepository;
import com.nforce.onehr.repository.ExitClearanceTaskRepository;
import com.nforce.onehr.repository.ExitClearanceTemplateRepository;
import com.nforce.onehr.repository.ExitEventRepository;
import com.nforce.onehr.repository.ExitSettlementLineRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * US-E08 clearance checklist (department no-dues) and US-E09 asset return tracking.
 *
 * <p>Approving an exit creates one task per active template line, due {@code LWD - X days} (never before the
 * approval day), and notifies the department's owners. An owner marks a task Cleared or Dues Found (amount and
 * remarks mandatory; the amount becomes a Final Settlement deduction). When every task is Cleared the case moves
 * to {@code CLEARANCE_COMPLETED}. IT / Admin tasks that track assets cannot be cleared while an asset of the
 * employee is still pending; lost or damaged assets carry a mandatory recovery amount, also a deduction.
 */
@Service
@RequiredArgsConstructor
public class ExitClearanceService {

    public static final String LINE_MANAGER = "LINE_MANAGER";
    public static final String HR = "HR";
    private static final Set<String> OPEN = Set.of(ExitClearanceTask.PENDING, ExitClearanceTask.DUES_FOUND);
    private static final Set<String> ASSET_DEPARTMENTS = Set.of("IT", "ADMIN");

    private final ExitClearanceTaskRepository taskRepository;
    private final ExitClearanceTemplateRepository templateRepository;
    private final ExitClearanceOwnerRepository ownerRepository;
    private final ExitAssetReturnRepository assetReturnRepository;
    private final ExitSettlementLineRepository lineRepository;
    private final ExitCaseRepository caseRepository;
    private final ExitEventRepository eventRepository;
    private final AssetRepository assetRepository;
    private final AssetAssignmentRepository assignmentRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final EffectivePermissionService permissionService;
    private final NotificationService notificationService;
    private final AuditService auditService;

    // ================================================================== creation / cancellation

    /** Creates the checklist of an approved exit (once) and notifies the owners. */
    @Transactional
    public void createTasks(ExitCase c, LocalDate lwd, LocalDate today) {
        boolean exists = taskRepository.findByCaseIdOrderByCreatedAtAsc(c.getId()).stream()
                .anyMatch(t -> !ExitClearanceTask.CANCELLED.equals(t.getStatus()));
        if (exists) return;
        Map<String, Set<UUID>> recipients = new HashMap<>();
        for (ExitClearanceTemplate t : templateRepository.findByActiveTrueOrderBySortOrderAsc()) {
            LocalDate due = lwd.minusDays(t.getDueDaysBeforeLwd());
            if (due.isBefore(today)) due = today;
            Set<UUID> owners = recipients.computeIfAbsent(t.getDepartment(), d -> ownersOf(d, c));
            taskRepository.save(ExitClearanceTask.builder()
                    .caseId(c.getId()).department(t.getDepartment()).title(t.getTitle())
                    .ownerUserId(owners.isEmpty() ? null : owners.iterator().next())
                    .dueDate(due).tracksAssets(t.isTracksAssets()).autoKey(t.getAutoKey()).build());
        }
        syncAssets(c);
        String name = employeeName(c.getEmployeeUserId());
        recipients.forEach((dept, users) -> users.forEach(u -> notificationService.send(u, "EXIT_CLEARANCE_ASSIGNED",
                "Exit clearance task", "Clearance tasks for " + name + " (" + dept + ") are waiting for you. Last working day: " + lwd + ".",
                "/exit/clearance")));
    }

    /** The exit was withdrawn: open tasks are cancelled and nothing is left to deduct or recover. */
    @Transactional
    public void cancel(ExitCase c) {
        for (ExitClearanceTask t : taskRepository.findByCaseIdOrderByCreatedAtAsc(c.getId())) {
            if (!ExitClearanceTask.CANCELLED.equals(t.getStatus()) && !ExitClearanceTask.CLEARED.equals(t.getStatus())) {
                t.setStatus(ExitClearanceTask.CANCELLED);
                t.setDuesAmount(null);
                taskRepository.save(t);
            }
        }
        for (ExitSettlementLine l : lineRepository.findByCaseId(c.getId())) {
            if (ExitSettlementLine.CLEARANCE_DUES.equals(l.getLineType()) || ExitSettlementLine.ASSET_RECOVERY.equals(l.getLineType())) {
                lineRepository.delete(l);
            }
        }
        c.setClearanceCompletedAt(null);
    }

    // ================================================================== reading

    @Transactional(readOnly = true)
    public List<ClearanceTaskDto> dtos(ExitCase c, boolean hideFinancials) {
        return toDtos(taskRepository.findByCaseIdOrderByCreatedAtAsc(c.getId()), hideFinancials);
    }

    List<ClearanceTaskDto> toDtos(Collection<ExitClearanceTask> tasks, boolean hideFinancials) {
        Set<UUID> ownerIds = tasks.stream().map(ExitClearanceTask::getOwnerUserId).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, String> names = new HashMap<>();
        employeeRepository.findAllById(ownerIds).forEach(e -> names.put(e.getUserId(), e.getFullName()));
        LocalDate today = LocalDate.now();
        List<ClearanceTaskDto> out = new ArrayList<>();
        for (ExitClearanceTask t : tasks) {
            boolean overdue = OPEN.contains(t.getStatus()) && t.getDueDate() != null && t.getDueDate().isBefore(today);
            out.add(new ClearanceTaskDto(t.getId(), t.getDepartment(), t.getTitle(), t.getStatus(), t.getClearedAt(),
                    names.get(t.getOwnerUserId()), t.getDueDate(), overdue, hideFinancials ? null : t.getRemarks(),
                    hideFinancials ? null : t.getDuesAmount(), t.isTracksAssets()));
        }
        return out;
    }

    /** Open tasks the caller owns, on exits that are still live. */
    @Transactional(readOnly = true)
    public List<MyClearanceTask> mine(String email) {
        User actor = user(email);
        Set<String> departments = ownerRepository.findByUserId(actor.getId()).stream()
                .map(ExitClearanceOwner::getDepartment).collect(Collectors.toCollection(HashSet::new));
        boolean hr = permissionService.hasAuthority(actor, ExitService.APPROVE_ALL);
        if (hr) departments.add(HR);
        List<ExitClearanceTask> tasks = new ArrayList<>();
        if (!departments.isEmpty()) {
            tasks.addAll(taskRepository.findByDepartmentInAndStatusIn(departments, OPEN));
        }
        // Reporting manager: LINE_MANAGER tasks of their own team's exits.
        for (ExitClearanceTask t : taskRepository.findByDepartmentInAndStatusIn(List.of(LINE_MANAGER), OPEN)) {
            if (tasks.stream().noneMatch(x -> x.getId().equals(t.getId()))) tasks.add(t);
        }
        Map<UUID, ExitCase> cases = caseRepository.findAllById(tasks.stream().map(ExitClearanceTask::getCaseId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(ExitCase::getId, x -> x));
        List<ExitClearanceTask> visible = tasks.stream().filter(t -> {
            ExitCase c = cases.get(t.getCaseId());
            if (c == null || !c.isApprovedPhase() || c.getEmployeeUserId().equals(actor.getId())) return false;
            return canAct(actor, c, t, hr);
        }).sorted(java.util.Comparator.comparing(ExitClearanceTask::getDueDate, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))).toList();
        Map<UUID, ClearanceTaskDto> dtos = toDtos(visible, false).stream().collect(Collectors.toMap(ClearanceTaskDto::id, x -> x));
        Map<UUID, Employee> employees = employeeRepository.findAllById(cases.values().stream().map(ExitCase::getEmployeeUserId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Employee::getUserId, x -> x, (a, b) -> a));
        List<MyClearanceTask> out = new ArrayList<>();
        for (ExitClearanceTask t : visible) {
            ExitCase c = cases.get(t.getCaseId());
            Employee e = employees.get(c.getEmployeeUserId());
            out.add(new MyClearanceTask(dtos.get(t.getId()), c.getId(), e == null ? "Unknown" : e.getFullName(),
                    e == null ? null : e.getEmployeeCode(), c.getFinalLwd()));
        }
        return out;
    }

    // ================================================================== acting on a task

    @Transactional
    public ClearanceTaskDto update(UUID taskId, ClearanceUpdateRequest req, String email) {
        User actor = user(email);
        ExitClearanceTask t = task(taskId);
        ExitCase c = caseOf(t);
        assertCanAct(actor, c, t);
        if (!c.isApprovedPhase()) throw new IllegalStateException("Clearance is not open for this exit");
        if (ExitClearanceTask.CANCELLED.equals(t.getStatus())) throw new IllegalStateException("This task was cancelled");

        String remarks = req.remarks() == null || req.remarks().isBlank() ? null : req.remarks().trim();
        switch (req.status()) {
            case ExitClearanceTask.DUES_FOUND -> {
                if (remarks == null) throw new IllegalArgumentException("Remarks are required when dues are found");
                if (req.duesAmount() == null || req.duesAmount().signum() <= 0) {
                    throw new IllegalArgumentException("The dues amount is required and must be greater than zero");
                }
                t.setStatus(ExitClearanceTask.DUES_FOUND);
                t.setDuesAmount(req.duesAmount().setScale(2, java.math.RoundingMode.HALF_UP));
                t.setRemarks(remarks);
                upsertLine(c, ExitSettlementLine.CLEARANCE_DUES, t.getId().toString(),
                        t.getDepartment() + " dues - " + t.getTitle(), t.getDuesAmount());
                event(c, "CLEARANCE_DUES_FOUND", t.getDepartment() + ": " + t.getTitle() + " - " + t.getDuesAmount() + " (" + remarks + ")", actor.getId());
            }
            case ExitClearanceTask.CLEARED -> {
                if (t.isTracksAssets()) {
                    syncAssets(c);
                    long pending = assetReturnRepository.countByCaseIdAndStatus(c.getId(), ExitAssetReturn.PENDING);
                    if (pending > 0) {
                        throw new IllegalStateException(pending + " asset(s) are still pending return. Mark each as returned, lost or damaged first.");
                    }
                }
                t.setStatus(ExitClearanceTask.CLEARED);
                t.setClearedBy(actor.getId());
                t.setClearedAt(LocalDateTime.now());
                t.setRemarks(remarks != null ? remarks : t.getRemarks());
                dropLine(c, ExitSettlementLine.CLEARANCE_DUES, t.getId().toString());
                t.setDuesAmount(null);
                event(c, "CLEARANCE_CLEARED", t.getDepartment() + ": " + t.getTitle(), actor.getId());
            }
            default -> { // PENDING: re-open
                t.setStatus(ExitClearanceTask.PENDING);
                t.setClearedBy(null);
                t.setClearedAt(null);
                t.setRemarks(remarks != null ? remarks : t.getRemarks());
                dropLine(c, ExitSettlementLine.CLEARANCE_DUES, t.getId().toString());
                t.setDuesAmount(null);
                event(c, "CLEARANCE_REOPENED", t.getDepartment() + ": " + t.getTitle(), actor.getId());
            }
        }
        taskRepository.save(t);
        auditService.log(actor.getId(), "EXIT_CLEARANCE_" + t.getStatus(), c.getId());
        recomputeCompletion(c, actor.getId());
        return toDtos(List.of(t), false).get(0);
    }

    /** The employee submitted the exit interview: the matching HR task completes by itself. */
    @Transactional
    public void autoComplete(ExitCase c, String autoKey, UUID actorId) {
        for (ExitClearanceTask t : taskRepository.findByCaseIdOrderByCreatedAtAsc(c.getId())) {
            if (autoKey.equals(t.getAutoKey()) && !ExitClearanceTask.CLEARED.equals(t.getStatus())
                    && !ExitClearanceTask.CANCELLED.equals(t.getStatus())) {
                t.setStatus(ExitClearanceTask.CLEARED);
                t.setClearedBy(actorId);
                t.setClearedAt(LocalDateTime.now());
                t.setDuesAmount(null);
                taskRepository.save(t);
                event(c, "CLEARANCE_CLEARED", t.getDepartment() + ": " + t.getTitle() + " (completed automatically)", actorId);
            }
        }
        recomputeCompletion(c, actorId);
    }

    /** All tasks cleared -> Clearance Completed; any reopened -> back to Approved. */
    @Transactional
    public void recomputeCompletion(ExitCase c, UUID actorId) {
        List<ExitClearanceTask> live = taskRepository.findByCaseIdOrderByCreatedAtAsc(c.getId()).stream()
                .filter(t -> !ExitClearanceTask.CANCELLED.equals(t.getStatus())).toList();
        boolean allCleared = !live.isEmpty() && live.stream().allMatch(t -> ExitClearanceTask.CLEARED.equals(t.getStatus()));
        if (allCleared && ExitCase.APPROVED.equals(c.getStatus())) {
            c.setStatus(ExitCase.CLEARANCE_COMPLETED);
            c.setClearanceCompletedAt(LocalDateTime.now());
            caseRepository.save(c);
            event(c, "CLEARANCE_COMPLETED", "Every department has cleared its tasks", actorId);
            for (UUID hr : permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")) {
                if (!hr.equals(c.getEmployeeUserId())) {
                    notificationService.send(hr, "EXIT_CLEARANCE_COMPLETED", "Clearance completed",
                            employeeName(c.getEmployeeUserId()) + " has cleared every department.", "/exit/org/" + c.getId());
                }
            }
            if (c.getExitedAt() != null) { // the last working day has passed and access is already removed: nothing is left to do
                c.setStatus(ExitCase.COMPLETED);
                c.setClosedAt(LocalDateTime.now());
                caseRepository.save(c);
                event(c, "COMPLETED", "Clearance finished after the last working day", actorId);
            }
        } else if (!allCleared && ExitCase.CLEARANCE_COMPLETED.equals(c.getStatus())) {
            c.setStatus(ExitCase.APPROVED);
            c.setClearanceCompletedAt(null);
            caseRepository.save(c);
            event(c, "CLEARANCE_REOPENED", "A clearance task is open again", actorId);
        }
    }

    // ================================================================== reminders

    /** Daily: owners of overdue open tasks are reminded once per day. Returns how many tasks were reminded. */
    @Transactional
    public int remindOverdue(LocalDate today) {
        int n = 0;
        Map<UUID, ExitCase> cases = new HashMap<>();
        for (ExitClearanceTask t : taskRepository.findByStatusInAndDueDateBefore(OPEN, today)) {
            if (today.equals(t.getLastRemindedOn())) continue;
            ExitCase c = cases.computeIfAbsent(t.getCaseId(), id -> caseRepository.findById(id).orElse(null));
            if (c == null || !c.isApprovedPhase()) continue;
            String name = employeeName(c.getEmployeeUserId());
            for (UUID owner : ownersOf(t.getDepartment(), c)) {
                notificationService.send(owner, "EXIT_CLEARANCE_OVERDUE", "Clearance task overdue",
                        t.getTitle() + " for " + name + " was due on " + t.getDueDate() + ".", "/exit/clearance");
            }
            t.setLastRemindedOn(today);
            taskRepository.save(t);
            n++;
        }
        return n;
    }

    // ================================================================== assets (US-E09)

    /** The employee's assets, each with where its return stands. New assignments are added as pending. */
    @Transactional
    public List<AssetReturnDto> assets(UUID caseId, String email) {
        User actor = user(email);
        ExitCase c = caseRepository.findById(caseId).orElseThrow(() -> new NoSuchElementException("Exit case not found"));
        assertAssetHandler(actor, c);
        if (c.isApprovedPhase()) syncAssets(c);
        return assetDtos(c);
    }

    List<AssetReturnDto> assetDtos(ExitCase c) {
        List<ExitAssetReturn> rows = assetReturnRepository.findByCaseIdOrderByUpdatedAtAsc(c.getId());
        Map<Long, Asset> assets = assetRepository.findAllById(rows.stream().map(ExitAssetReturn::getAssetId).toList())
                .stream().collect(Collectors.toMap(Asset::getId, a -> a));
        List<AssetReturnDto> out = new ArrayList<>();
        for (ExitAssetReturn r : rows) {
            Asset a = assets.get(r.getAssetId());
            out.add(new AssetReturnDto(r.getId(), r.getAssetId(), a == null ? null : a.getAssetTag(),
                    a == null || a.getCategory() == null ? null : a.getCategory().getName(),
                    a == null ? null : a.getBrand(), a == null ? null : a.getModel(), a == null ? null : a.getSerialNumber(),
                    r.getStatus(), r.getReturnCondition(), r.getReturnedOn(), r.getRecoveryAmount(), r.getRemarks()));
        }
        return out;
    }

    @Transactional
    public AssetReturnDto markAsset(UUID returnId, AssetReturnRequest req, String email) {
        User actor = user(email);
        ExitAssetReturn r = assetReturnRepository.findById(returnId).orElseThrow(() -> new NoSuchElementException("Asset not found on this exit"));
        ExitCase c = caseRepository.findById(r.getCaseId()).orElseThrow(() -> new NoSuchElementException("Exit case not found"));
        assertAssetHandler(actor, c);
        if (!c.isApprovedPhase()) throw new IllegalStateException("Asset return is not open for this exit");
        if (!ExitAssetReturn.PENDING.equals(r.getStatus())) throw new IllegalStateException("This asset has already been recorded as " + r.getStatus().toLowerCase());

        boolean loss = ExitAssetReturn.LOST.equals(req.status()) || ExitAssetReturn.DAMAGED.equals(req.status());
        if (loss && (req.recoveryAmount() == null || req.recoveryAmount().signum() <= 0)) {
            throw new IllegalArgumentException("A recovery amount is required for a lost or damaged asset");
        }
        LocalDate on = req.returnedOn() != null ? req.returnedOn() : LocalDate.now();
        if (on.isAfter(LocalDate.now())) throw new IllegalArgumentException("The returned date cannot be in the future");
        String condition = switch (req.status()) {
            case ExitAssetReturn.RETURNED -> req.condition() == null ? "GOOD" : req.condition();
            case ExitAssetReturn.DAMAGED -> "DAMAGED";
            default -> "LOST";
        };

        Asset asset = assetRepository.findById(r.getAssetId()).orElseThrow(() -> new NoSuchElementException("Asset not found"));
        AssetAssignment open = assignmentRepository.findByAssetIdAndEffectiveToIsNull(r.getAssetId()).orElse(null);
        if (open != null) {
            open.setEffectiveTo(Instant.now());
            open.setReturnCondition(condition);
            assignmentRepository.save(open);
        }
        switch (req.status()) {
            case ExitAssetReturn.RETURNED -> { asset.setStatus("AVAILABLE"); asset.setCondition(condition); }
            case ExitAssetReturn.DAMAGED -> { asset.setStatus("IN_REPAIR"); asset.setCondition("DAMAGED"); }
            default -> asset.setStatus("LOST");
        }
        assetRepository.save(asset);

        r.setStatus(req.status());
        r.setReturnCondition(condition);
        r.setReturnedOn(on);
        r.setRemarks(req.remarks() == null || req.remarks().isBlank() ? null : req.remarks().trim());
        r.setRecoveryAmount(loss ? req.recoveryAmount().setScale(2, java.math.RoundingMode.HALF_UP) : null);
        r.setUpdatedBy(actor.getId());
        assetReturnRepository.save(r);
        if (loss) {
            upsertLine(c, ExitSettlementLine.ASSET_RECOVERY, String.valueOf(r.getAssetId()),
                    "Asset " + asset.getAssetTag() + " " + req.status().toLowerCase(), r.getRecoveryAmount());
        }
        event(c, "ASSET_" + req.status(), asset.getAssetTag() + (loss ? " - recovery " + r.getRecoveryAmount() : ""), actor.getId());
        auditService.log(actor.getId(), "EXIT_ASSET_" + req.status(), c.getId());
        return assetDtos(c).stream().filter(d -> d.id().equals(r.getId())).findFirst().orElseThrow();
    }

    /** Adds a pending row for every asset the employee still holds that the exit does not track yet. */
    void syncAssets(ExitCase c) {
        for (AssetAssignment a : assignmentRepository.findByEmployeeUserIdAndEffectiveToIsNull(c.getEmployeeUserId())) {
            if (assetReturnRepository.findByCaseIdAndAssetId(c.getId(), a.getAssetId()).isEmpty()) {
                assetReturnRepository.save(ExitAssetReturn.builder().caseId(c.getId()).assetId(a.getAssetId()).assignmentId(a.getId()).build());
            }
        }
    }

    // ================================================================== template and owners (HR configuration)

    @Transactional(readOnly = true)
    public List<ClearanceTemplateItem> template() {
        return templateRepository.findAllByOrderBySortOrderAsc().stream().map(t -> new ClearanceTemplateItem(t.getId(),
                t.getDepartment(), t.getTitle(), t.getDueDaysBeforeLwd(), t.isTracksAssets(), t.getAutoKey(), t.isActive())).toList();
    }

    /** Replaces the template. Exits already approved keep the tasks they were created with. */
    @Transactional
    public List<ClearanceTemplateItem> saveTemplate(List<ClearanceTemplateItem> items, String email) {
        User actor = user(email);
        templateRepository.deleteAll(templateRepository.findAll());
        templateRepository.flush();
        int order = 10;
        for (ClearanceTemplateItem i : items) {
            templateRepository.save(ExitClearanceTemplate.builder().department(i.department()).title(i.title().trim())
                    .dueDaysBeforeLwd(i.dueDaysBeforeLwd()).tracksAssets(i.tracksAssets())
                    .autoKey(i.autoKey() == null || i.autoKey().isBlank() ? null : i.autoKey()).sortOrder(order).active(i.active()).build());
            order += 10;
        }
        auditService.log(actor.getId(), "EXIT_CLEARANCE_TEMPLATE_UPDATED", actor.getId());
        return template();
    }

    @Transactional(readOnly = true)
    public List<ClearanceOwnerDto> owners() {
        List<ExitClearanceOwner> all = ownerRepository.findAll();
        Map<UUID, String> names = new HashMap<>();
        employeeRepository.findAllById(all.stream().map(ExitClearanceOwner::getUserId).collect(Collectors.toSet()))
                .forEach(e -> names.put(e.getUserId(), e.getFullName()));
        return all.stream().sorted(java.util.Comparator.comparing(ExitClearanceOwner::getDepartment))
                .map(o -> new ClearanceOwnerDto(o.getDepartment(), o.getUserId(), names.getOrDefault(o.getUserId(), "Unknown"))).toList();
    }

    @Transactional
    public List<ClearanceOwnerDto> saveOwners(List<ClearanceOwnerInput> items, String email) {
        User actor = user(email);
        ownerRepository.deleteAll(ownerRepository.findAll());
        ownerRepository.flush();
        Set<String> seen = new HashSet<>();
        for (ClearanceOwnerInput i : items) {
            if (!seen.add(i.department() + "|" + i.userId())) continue;
            ownerRepository.save(ExitClearanceOwner.builder().department(i.department()).userId(i.userId()).build());
        }
        auditService.log(actor.getId(), "EXIT_CLEARANCE_OWNERS_UPDATED", actor.getId());
        return owners();
    }

    // ================================================================== helpers

    /** Who is responsible for a department's tasks on this exit. */
    Set<UUID> ownersOf(String department, ExitCase c) {
        Set<UUID> out = new LinkedHashSet<>();
        if (LINE_MANAGER.equals(department) && c.getApproverUserId() != null) out.add(c.getApproverUserId());
        ownerRepository.findByDepartment(department).forEach(o -> out.add(o.getUserId()));
        if (out.isEmpty() || HR.equals(department)) {
            out.addAll(permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL"));
        }
        out.remove(c.getEmployeeUserId());
        return out;
    }

    private boolean canAct(User actor, ExitCase c, ExitClearanceTask t, boolean hr) {
        if (actor.getId().equals(c.getEmployeeUserId())) return false;
        if (hr) return true;
        if (LINE_MANAGER.equals(t.getDepartment()) && actor.getId().equals(c.getApproverUserId())) return true;
        return ownerRepository.existsByDepartmentInAndUserId(List.of(t.getDepartment()), actor.getId());
    }

    private void assertCanAct(User actor, ExitCase c, ExitClearanceTask t) {
        if (!canAct(actor, c, t, permissionService.hasAuthority(actor, ExitService.APPROVE_ALL))) throw new AccessDeniedException("Access denied");
    }

    private void assertAssetHandler(User actor, ExitCase c) {
        if (actor.getId().equals(c.getEmployeeUserId())) throw new AccessDeniedException("Access denied");
        if (permissionService.hasAuthority(actor, ExitService.APPROVE_ALL)) return;
        if (ownerRepository.existsByDepartmentInAndUserId(ASSET_DEPARTMENTS, actor.getId())) return;
        throw new AccessDeniedException("Access denied");
    }

    private void upsertLine(ExitCase c, String type, String refId, String description, BigDecimal amount) {
        ExitSettlementLine line = lineRepository.findByCaseIdAndLineTypeAndRefId(c.getId(), type, refId)
                .orElseGet(() -> ExitSettlementLine.builder().caseId(c.getId()).lineType(type).refId(refId).build());
        line.setAmount(amount);
        line.setDescription(description.length() > 300 ? description.substring(0, 300) : description);
        lineRepository.save(line);
    }

    private void dropLine(ExitCase c, String type, String refId) {
        lineRepository.findByCaseIdAndLineTypeAndRefId(c.getId(), type, refId).ifPresent(lineRepository::delete);
    }

    private void event(ExitCase c, String event, String note, UUID actor) {
        eventRepository.save(ExitEvent.builder().caseId(c.getId()).event(event).note(note).actorId(actor).build());
    }

    private ExitClearanceTask task(UUID id) {
        return taskRepository.findById(id).orElseThrow(() -> new NoSuchElementException("Clearance task not found"));
    }

    private ExitCase caseOf(ExitClearanceTask t) {
        return caseRepository.findById(t.getCaseId()).orElseThrow(() -> new NoSuchElementException("Exit case not found"));
    }

    private User user(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new NoSuchElementException("User not found"));
    }

    private String employeeName(UUID userId) {
        return employeeRepository.findById(userId).map(Employee::getFullName).orElse("the employee");
    }
}
