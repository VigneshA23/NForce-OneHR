package com.nforce.onehr.service;

import com.nforce.onehr.dto.asset.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.entity.Location;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.ApprovalGuards;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AssetService {

    // Permission gates (V242) — replace the old HR_ADMIN/SUPER_ADMIN / MANAGER role-code checks.
    private static final String VIEW_ALL = "assets:VIEW:ALL";
    private static final String CREATE_ALL = "assets:CREATE:ALL";
    private static final String EDIT_ALL = "assets:EDIT:ALL";
    private static final String APPROVE_ALL = "assets:APPROVE:ALL";
    private static final String APPROVE_TEAM = "assets:APPROVE:TEAM";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final AssetRepository assetRepo;
    private final AssetCategoryRepository categoryRepo;
    private final AssetAssignmentRepository assignmentRepo;
    private final AssetRequestRepository requestRepo;
    private final EmployeeManagerHistoryRepository historyRepo;
    private final UserRepository userRepo;
    private final EmployeeRepository employeeRepo;
    private final LocationRepository locationRepo;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final NotificationService notificationService;
    private final EffectivePermissionService effectivePermissionService;
    private final com.nforce.onehr.service.revert.RevertJournal revertJournal;

    // ── Categories ────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AssetCategoryResponse> listCategories() {
        return categoryRepo.findAll().stream()
                .map(c -> AssetCategoryResponse.builder().id(c.getId()).name(c.getName()).build())
                .collect(Collectors.toList());
    }

    // ── My Assignments (Employee) ─────────────────────────

    @Transactional(readOnly = true)
    public List<AssetAssignmentResponse> myAssignments(String actorEmail) {
        UUID actorId = requireActor(actorEmail).getId();
        return currentAssignmentsForEmployee(actorId);
    }

    /**
     * Same lookup as myAssignments, keyed by an arbitrary employee rather than
     * the caller — for other services (e.g. Onboarding) to reuse without
     * duplicating the current-assignment lookup. No actor/role check: callers
     * are trusted internal services that have already authorized the request.
     */
    @Transactional(readOnly = true)
    public List<AssetAssignmentResponse> currentAssignmentsForEmployee(UUID employeeUserId) {
        return assignmentRepo.findByEmployeeUserIdAndEffectiveToIsNull(employeeUserId).stream()
                .map(a -> toAssignmentResponse(a, true))
                .collect(Collectors.toList());
    }

    @Transactional
    public AssetAssignmentResponse acknowledgeReceipt(Long assignmentId, String actorEmail) {
        UUID actorId = requireActor(actorEmail).getId();
        AssetAssignment assignment = assignmentRepo.findById(assignmentId)
                .orElseThrow(() -> new IllegalArgumentException("Assignment not found"));
        if (!assignment.getEmployeeUserId().equals(actorId)) {
            throw new AccessDeniedException("You can only acknowledge your own assignments");
        }
        if (assignment.getAcknowledgedAt() != null) {
            throw new IllegalStateException("Already acknowledged");
        }
        assignment.setAcknowledgedAt(Instant.now());
        assignmentRepo.save(assignment);
        return toAssignmentResponse(assignment, true);
    }

    // ── Asset Requests ────────────────────────────────────

    @Transactional
    public AssetRequestResponse submitRequest(SubmitAssetRequestRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        AssetCategory category = categoryRepo.findById(req.getCategoryId())
                .orElseThrow(() -> new IllegalArgumentException("Unknown asset category"));

        // Nothing can be needed before the employee joined. Same rule as expense claims, overtime and regularization.
        LocalDate joiningDate = employeeRepo.findById(actor.getId()).map(Employee::getJoiningDate).orElse(null);
        if (req.getRequiredByDate() != null && joiningDate != null && req.getRequiredByDate().isBefore(joiningDate)) {
            throw new IllegalArgumentException(
                    "Required By date cannot be before your joining date (" + joiningDate.format(DAY) + ")");
        }

        AssetRequest entity = AssetRequest.builder()
                .employeeUserId(actor.getId())
                .categoryId(req.getCategoryId())
                .reason(req.getReason().trim())
                .requiredByDate(req.getRequiredByDate())
                .status("PENDING")
                .build();
        entity = requestRepo.save(entity);
        auditService.log(actor.getId(), "ASSET_REQUEST_SUBMITTED", actor.getId());
        // Notify the manager, or whoever approves for someone without one
        String requesterName = employeeName(actor.getId());
        for (UUID approverId : requestApprovers(actor.getId())) {
            notificationService.send(approverId, "ASSET_REQUEST_SUBMITTED",
                    "Asset Request",
                    requesterName + " requested " + category.getName() + ". Reason: " + req.getReason().trim(),
                    "/approvals?type=ASSET_REQUEST");
        }
        return toRequestResponse(entity, category.getName());
    }

    /**
     * The requester's reporting manager when that person can approve asset requests, otherwise everyone who approves
     * them for the whole company. Never the requester: nobody decides their own.
     */
    private Set<UUID> requestApprovers(UUID requesterId) {
        Optional<UUID> manager = historyRepo.findByEmployeeUserIdAndEffectiveToIsNull(requesterId)
                .map(EmployeeManagerHistory::getManagerUserId)
                .filter(id -> !id.equals(requesterId))
                .flatMap(userRepo::findById)
                .filter(m -> m.isActive() && m.getDeletedAt() == null && effectivePermissionService.hasAuthority(m, APPROVE_TEAM))
                .map(User::getId);
        if (manager.isPresent()) return Set.of(manager.get());
        Set<UUID> ids = new LinkedHashSet<>(effectivePermissionService.activeUserIdsWithAuthority("assets", "APPROVE", "ALL"));
        ids.remove(requesterId);
        return ids;
    }

    /** The requester can take back their own request until an asset has been handed over, approved or not. */
    @Transactional
    public AssetRequestResponse withdrawRequest(Long requestId, String actorEmail) {
        User actor = requireActor(actorEmail);
        AssetRequest req = requireOwnedOpenRequest(requestId, actor.getId());

        String before = auditSnapshot.toJson(Map.of("status", req.getStatus()));
        req.setStatus("WITHDRAWN");
        requestRepo.save(req);
        String after = auditSnapshot.toJson(Map.of("status", "WITHDRAWN"));
        auditService.log(actor.getId(), "ASSET_REQUEST_WITHDRAWN", req.getEmployeeUserId(), before, after);
        return toRequestResponse(req, categoryName(req.getCategoryId()));
    }

    @Transactional(readOnly = true)
    public List<AssetRequestResponse> myRequests(String actorEmail) {
        UUID actorId = requireActor(actorEmail).getId();
        return toRequestResponses(requestRepo.findByEmployeeUserIdOrderByCreatedAtDesc(actorId));
    }

    // ── Approval Center: pending asset requests ───────────

    @Transactional(readOnly = true)
    public List<AssetRequestResponse> listPendingForApprover(String actorEmail) {
        User actor = requireActor(actorEmail);
        if (effectivePermissionService.hasAuthority(actor, APPROVE_ALL)) {
            // HR/Super Admin (assets:APPROVE:ALL) see PENDING (to approve) + APPROVED (ready to fulfill).
            // Their own pending request is left out: someone else decides it.
            List<AssetRequestResponse> open = toRequestResponses(requestRepo.findByStatusIn(List.of("PENDING", "APPROVED")).stream()
                    .filter(r -> !("PENDING".equals(r.getStatus()) && actor.getId().equals(r.getEmployeeUserId())))
                    .collect(Collectors.toList()));
            open.forEach(r -> r.setOwn(actor.getId().equals(r.getEmployeeUserId())));
            return open;
        }
        // A reporting line alone never exposes a team's requests: the approver permission is required too.
        if (!effectivePermissionService.hasAuthority(actor, APPROVE_TEAM)) {
            throw new AccessDeniedException("Not authorized to view asset requests awaiting approval");
        }
        // Manager: only own direct reports, only PENDING
        List<AssetRequest> pending = requestRepo.findByStatus("PENDING");
        List<UUID> reportIds = historyRepo.findCurrentDirectReportIds(actor.getId());
        return toRequestResponses(pending.stream()
                .filter(r -> reportIds.contains(r.getEmployeeUserId()))
                .collect(Collectors.toList()));
    }

    @Transactional
    public AssetRequestResponse approveRequest(Long requestId, String actorEmail) {
        User actor = requireActor(actorEmail);
        AssetRequest req = requirePendingRequest(requestId);
        assertCanDecideRequest(actor, req.getEmployeeUserId());

        Map<String, Object> revertBefore = com.nforce.onehr.service.revert.AssetRequestRecallHandler.state(req);
        String before = auditSnapshot.toJson(Map.of("status", "PENDING"));
        req.setStatus("APPROVED");
        req.setManagerDecidedBy(actor.getId());
        req.setManagerDecidedAt(Instant.now());
        requestRepo.save(req);
        journalDecision(req, actor, revertBefore, "approved");
        String after = auditSnapshot.toJson(Map.of("status", "APPROVED", "managerDecidedBy", actor.getId().toString()));
        auditService.log(actor.getId(), "ASSET_REQUEST_APPROVED", req.getEmployeeUserId(), before, after);
        notificationService.send(req.getEmployeeUserId(), "ASSET_REQUEST_APPROVED",
                "Asset Request Approved",
                "Your " + categoryName(req.getCategoryId()) + " request was approved. HR will fulfill it shortly.",
                "/assets?tab=requests");
        return toRequestResponse(req, categoryName(req.getCategoryId()));
    }

    /**
     * Rejects a pending request, or one already approved that is no longer needed or can't be met (until an asset
     * has been handed over). Rejecting an approved request needs a reason, since the employee was told it was approved.
     */
    @Transactional
    public AssetRequestResponse rejectRequest(Long requestId, String reason, String actorEmail) {
        User actor = requireActor(actorEmail);
        AssetRequest req = requestRepo.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Asset request not found"));
        String was = req.getStatus();
        if (!"PENDING".equals(was) && !"APPROVED".equals(was)) {
            throw new IllegalStateException("Only a pending or approved request can be rejected");
        }
        assertCanDecideRequest(actor, req.getEmployeeUserId());
        boolean afterApproval = "APPROVED".equals(was);
        if (afterApproval && (reason == null || reason.isBlank())) {
            throw new IllegalArgumentException("Give a reason: this request was already approved");
        }

        Map<String, Object> revertBefore = com.nforce.onehr.service.revert.AssetRequestRecallHandler.state(req);
        String before = auditSnapshot.toJson(Map.of("status", was));
        req.setStatus("REJECTED");
        req.setManagerDecidedBy(actor.getId());
        req.setManagerDecidedAt(Instant.now());
        req.setRejectionReason(reason != null ? reason.trim() : null);
        requestRepo.save(req);
        journalDecision(req, actor, revertBefore, afterApproval ? "rejected after approval" : "rejected");
        String after = auditSnapshot.toJson(Map.of(
                "status", "REJECTED", "rejectionReason", req.getRejectionReason() != null ? req.getRejectionReason() : ""));
        auditService.log(actor.getId(), "ASSET_REQUEST_REJECTED", req.getEmployeeUserId(), before, after);
        notificationService.send(req.getEmployeeUserId(), "ASSET_REQUEST_REJECTED",
                "Asset Request Rejected",
                "Your " + (afterApproval ? "approved " : "") + categoryName(req.getCategoryId()) + " request was rejected." + (reason != null && !reason.isBlank() ? " Reason: " + reason.trim() : ""),
                "/assets?tab=requests");
        return toRequestResponse(req, categoryName(req.getCategoryId()));
    }

    /**
     * An employee who is leaving gets no new assets: every request still waiting (to be approved, or approved and
     * not yet handed over) is rejected when their exit is approved.
     */
    @Transactional
    public int rejectOpenRequestsForExit(UUID employeeUserId, UUID actorId) {
        String reason = "Closed automatically because your exit has been initiated";
        int n = 0;
        for (AssetRequest req : requestRepo.findByEmployeeUserIdOrderByCreatedAtDesc(employeeUserId)) {
            String was = req.getStatus();
            if (!"PENDING".equals(was) && !"APPROVED".equals(was)) continue;
            req.setStatus("REJECTED");
            req.setManagerDecidedBy(actorId);
            req.setManagerDecidedAt(Instant.now());
            req.setRejectionReason(reason);
            requestRepo.save(req);
            auditService.log(actorId, "ASSET_REQUEST_REJECTED", employeeUserId,
                    auditSnapshot.toJson(Map.of("status", was)),
                    auditSnapshot.toJson(Map.of("status", "REJECTED", "rejectionReason", reason)));
            notificationService.send(employeeUserId, "ASSET_REQUEST_REJECTED", "Asset Request Rejected",
                    "Your " + categoryName(req.getCategoryId()) + " request was rejected. " + reason + ".",
                    "/assets?tab=requests");
            n++;
        }
        return n;
    }

    /** HR Revert (approvals:REVERT): an Approval Center decision on an asset request can be recalled to Pending. */
    private void journalDecision(AssetRequest req, User actor, Map<String, Object> before, String what) {
        revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("approvals",
                        com.nforce.onehr.service.revert.AssetRequestRecallHandler.ASSET_REQUEST_DECISION, "ASSET_REQUEST", req.getId())
                .subject(req.getEmployeeUserId()).actor(actor.getId())
                .summary(categoryName(req.getCategoryId()) + " request " + what + " for " + employeeName(req.getEmployeeUserId()))
                .before(before)
                .after(com.nforce.onehr.service.revert.AssetRequestRecallHandler.state(req)));
    }

    // ── HR: Asset Inventory Management ───────────────────

    @Transactional(readOnly = true)
    public List<AssetResponse> listAllAssets(String actorEmail) {
        requireAuthority(actorEmail, VIEW_ALL);
        List<Asset> assets = assetRepo.findAllWithDetails();
        return toAssetResponses(assets);
    }

    // Lightweight count for callers (e.g. the admin dashboard's asset count tile) that only
    // need the total number of assets and would otherwise pay for listAllAssets's full
    // category/location/assignment/assignee hydration just to read assets.length.
    @Transactional(readOnly = true)
    public long countAssets(String actorEmail) {
        requireAuthority(actorEmail, VIEW_ALL);
        return assetRepo.count();
    }

    @Transactional
    public AssetResponse createAsset(CreateAssetRequest req, String actorEmail) {
        requireAuthority(actorEmail, CREATE_ALL);
        if (assetRepo.existsByAssetTag(req.getAssetTag())) {
            throw new IllegalArgumentException("Asset tag already exists: " + req.getAssetTag());
        }
        Asset asset = assetRepo.save(newAvailableAsset(req));
        UUID actorId = requireActor(actorEmail).getId();
        auditService.log(actorId, "ASSET_CREATED", actorId);
        return toAssetResponse(asset);
    }

    /**
     * Corrects an asset's details (tag, category, brand, model, serial number, purchase, warranty, condition,
     * location). Its status and holder only change through assign, return, repair and retire. A retired asset is a
     * closed record and can't be edited.
     */
    @Transactional
    public AssetResponse updateAsset(Long assetId, CreateAssetRequest req, String actorEmail) {
        requireAuthority(actorEmail, EDIT_ALL);
        User actor = requireActor(actorEmail);
        Asset asset = requireAsset(assetId);
        if ("RETIRED".equals(asset.getStatus())) {
            throw new IllegalStateException("A retired asset can't be edited");
        }
        String tag = req.getAssetTag().trim();
        if (!tag.equals(asset.getAssetTag()) && assetRepo.existsByAssetTag(tag)) {
            throw new IllegalArgumentException("Asset tag already exists: " + tag);
        }
        Map<String, Object> was = details(asset);
        if (!req.getCategoryId().equals(asset.getCategory().getId())) {
            asset.setCategory(categoryRepo.findById(req.getCategoryId())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown asset category")));
        }
        asset.setAssetTag(tag);
        asset.setBrand(req.getBrand());
        asset.setModel(req.getModel());
        asset.setSerialNumber(req.getSerialNumber());
        asset.setPurchaseDate(req.getPurchaseDate());
        asset.setPurchaseCost(req.getPurchaseCost());
        asset.setWarrantyExpiry(req.getWarrantyExpiry());
        if (req.getCondition() != null && !req.getCondition().isBlank()) asset.setCondition(req.getCondition());
        asset.setLocation(req.getLocationId() == null ? null : locationRepo.findById(req.getLocationId())
                .orElseThrow(() -> new IllegalArgumentException("Unknown location")));
        asset = assetRepo.save(asset);

        Map<String, Object> now = details(asset);
        Map<String, Object> changedBefore = new LinkedHashMap<>();
        Map<String, Object> changedAfter = new LinkedHashMap<>();
        for (String field : now.keySet()) {
            if (Objects.equals(was.get(field), now.get(field))) continue;
            changedBefore.put(field, was.get(field));
            changedAfter.put(field, now.get(field));
        }
        if (!changedAfter.isEmpty()) {
            // The tag is always recorded, so the entry says which asset it was.
            changedBefore.put("assetTag", was.get("assetTag"));
            changedAfter.put("assetTag", tag);
            auditService.log(actor.getId(), "ASSET_UPDATED", actor.getId(), auditSnapshot.toJson(changedBefore), auditSnapshot.toJson(changedAfter));
        }
        return toAssetResponse(asset);
    }

    private static Map<String, Object> details(Asset a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("assetTag", a.getAssetTag());
        m.put("category", a.getCategory().getName());
        m.put("brand", text(a.getBrand()));
        m.put("model", text(a.getModel()));
        m.put("serialNumber", text(a.getSerialNumber()));
        m.put("purchaseDate", text(a.getPurchaseDate()));
        m.put("purchaseCost", a.getPurchaseCost() == null ? "" : a.getPurchaseCost().stripTrailingZeros().toPlainString());
        m.put("warrantyExpiry", text(a.getWarrantyExpiry()));
        m.put("condition", text(a.getCondition()));
        m.put("location", a.getLocation() == null ? "" : text(a.getLocation().getName()));
        return m;
    }

    private static String text(Object v) {
        return v == null ? "" : v.toString();
    }

    /** An asset returned damaged comes back from repair: it is available to hand out again, in the condition given. */
    @Transactional
    public AssetResponse completeRepair(Long assetId, String condition, String actorEmail) {
        requireAuthority(actorEmail, EDIT_ALL);
        User actor = requireActor(actorEmail);
        Asset asset = requireAsset(assetId);
        if (!"IN_REPAIR".equals(asset.getStatus())) {
            throw new IllegalStateException("Asset is not in repair");
        }
        if (!"GOOD".equals(condition) && !"FAIR".equals(condition)) {
            throw new IllegalArgumentException("Choose the condition after repair: Good or Fair. An asset that can't be repaired should be retired.");
        }
        String before = auditSnapshot.toJson(Map.of("assetTag", asset.getAssetTag(), "status", "IN_REPAIR", "condition", text(asset.getCondition())));
        asset.setStatus("AVAILABLE");
        asset.setCondition(condition);
        assetRepo.save(asset);
        String after = auditSnapshot.toJson(Map.of("assetTag", asset.getAssetTag(), "status", "AVAILABLE", "condition", condition));
        auditService.log(actor.getId(), "ASSET_REPAIRED", actor.getId(), before, after);
        return toAssetResponse(asset);
    }

    /** Gate for the bulk-import endpoints (template / validate / import) — same permission as single create. */
    public void requireCanCreate(String actorEmail) {
        requireAuthority(actorEmail, CREATE_ALL);
    }

    /**
     * Bulk Add: inserts every already-validated request in ONE transaction (any failure — including a
     * concurrent insert tripping the asset_tag unique constraint — rolls the whole batch back) and
     * writes a single bulk audit event instead of one ASSET_CREATED per row.
     */
    @Transactional
    public int bulkCreateAssets(List<CreateAssetRequest> reqs, String actorEmail) {
        requireAuthority(actorEmail, CREATE_ALL);
        List<Asset> saved = assetRepo.saveAll(reqs.stream().map(this::newAvailableAsset).toList());
        UUID actorId = requireActor(actorEmail).getId();
        auditService.log(actorId, "ASSETS_BULK_CREATED", actorId, null, auditSnapshot.toJson(Map.of(
                "count", saved.size(),
                "assetTags", saved.stream().map(Asset::getAssetTag).toList())));
        return saved.size();
    }

    // Shared by createAsset and bulkCreateAssets so both follow the same persistence rules.
    private Asset newAvailableAsset(CreateAssetRequest req) {
        AssetCategory category = categoryRepo.findById(req.getCategoryId())
                .orElseThrow(() -> new IllegalArgumentException("Unknown asset category"));
        Location location = req.getLocationId() != null
                ? locationRepo.findById(req.getLocationId())
                        .orElseThrow(() -> new IllegalArgumentException("Unknown location"))
                : null;

        return Asset.builder()
                .assetTag(req.getAssetTag())
                .category(category)
                .brand(req.getBrand())
                .model(req.getModel())
                .serialNumber(req.getSerialNumber())
                .purchaseDate(req.getPurchaseDate())
                .purchaseCost(req.getPurchaseCost())
                .warrantyExpiry(req.getWarrantyExpiry())
                .condition(req.getCondition() != null ? req.getCondition() : "GOOD")
                .status("AVAILABLE")
                .location(location)
                .build();
    }

    @Transactional
    public AssetResponse assignAsset(Long assetId, AssignAssetRequest req, String actorEmail) {
        requireAuthority(actorEmail, EDIT_ALL);
        User actor = requireActor(actorEmail);
        Asset asset = requireAsset(assetId);
        if (!"AVAILABLE".equals(asset.getStatus())) {
            throw new IllegalStateException("Asset is not available for assignment (status: " + asset.getStatus() + ")");
        }

        AssetAssignment assignment = AssetAssignment.builder()
                .assetId(assetId)
                .employeeUserId(req.getEmployeeUserId())
                .assignedBy(actor.getId())
                .effectiveFrom(Instant.now())
                .build();
        assignmentRepo.save(assignment);

        String before = auditSnapshot.toJson(Map.of("status", "AVAILABLE"));
        asset.setStatus("ASSIGNED");
        assetRepo.save(asset);
        String after = auditSnapshot.toJson(Map.of("status", "ASSIGNED", "assignedTo", req.getEmployeeUserId().toString()));
        auditService.log(actor.getId(), "ASSET_ASSIGNED", req.getEmployeeUserId(), before, after);
        notifyAssigned(asset, req.getEmployeeUserId());
        return toAssetResponse(asset);
    }

    @Transactional
    public AssetResponse reassignAsset(Long assetId, AssignAssetRequest req, String actorEmail) {
        requireAuthority(actorEmail, EDIT_ALL);
        User actor = requireActor(actorEmail);
        Asset asset = requireAsset(assetId);
        if (!"ASSIGNED".equals(asset.getStatus())) {
            throw new IllegalStateException("Asset is not currently assigned");
        }

        // Close current assignment (effective_to = now) — never update employee_user_id in place
        AssetAssignment current = assignmentRepo.findByAssetIdAndEffectiveToIsNull(assetId)
                .orElseThrow(() -> new IllegalStateException("No open assignment found for this asset"));
        String before = auditSnapshot.toJson(Map.of("assignedTo", current.getEmployeeUserId().toString()));
        current.setEffectiveTo(Instant.now());
        assignmentRepo.saveAndFlush(current); // flush UPDATE before INSERT to satisfy partial unique index

        // New assignment row for the new employee
        AssetAssignment next = AssetAssignment.builder()
                .assetId(assetId)
                .employeeUserId(req.getEmployeeUserId())
                .assignedBy(actor.getId())
                .effectiveFrom(Instant.now())
                .build();
        assignmentRepo.save(next);

        String after = auditSnapshot.toJson(Map.of("assignedTo", req.getEmployeeUserId().toString()));
        auditService.log(actor.getId(), "ASSET_REASSIGNED", req.getEmployeeUserId(), before, after);
        notifyAssigned(asset, req.getEmployeeUserId());
        return toAssetResponse(asset);
    }

    /** Opens the holder's own assets, where they acknowledge it. */
    private void notifyAssigned(Asset asset, UUID employeeUserId) {
        notificationService.send(employeeUserId, "ASSET_ASSIGNED",
                "Asset Assigned",
                asset.getAssetTag() + " (" + asset.getCategory().getName() + ") has been assigned to you.",
                "/assets?tab=assets");
    }

    @Transactional
    public AssetResponse markReturned(Long assetId, MarkReturnedRequest req, String actorEmail) {
        requireAuthority(actorEmail, EDIT_ALL);
        User actor = requireActor(actorEmail);
        Asset asset = requireAsset(assetId);
        if (!"ASSIGNED".equals(asset.getStatus())) {
            throw new IllegalStateException("Asset is not currently assigned");
        }

        AssetAssignment current = assignmentRepo.findByAssetIdAndEffectiveToIsNull(assetId)
                .orElseThrow(() -> new IllegalStateException("No open assignment found"));
        String before = auditSnapshot.toJson(Map.of("status", "ASSIGNED", "assignedTo", current.getEmployeeUserId().toString()));
        current.setEffectiveTo(Instant.now());
        current.setReturnCondition(req.getReturnCondition());
        assignmentRepo.save(current);

        // If returned in DAMAGED condition, send to IN_REPAIR rather than AVAILABLE
        String newStatus = "DAMAGED".equalsIgnoreCase(req.getReturnCondition()) ? "IN_REPAIR" : "AVAILABLE";
        asset.setStatus(newStatus);
        asset.setCondition(req.getReturnCondition());
        assetRepo.save(asset);
        String after = auditSnapshot.toJson(Map.of("status", newStatus, "condition", req.getReturnCondition() != null ? req.getReturnCondition() : ""));
        auditService.log(actor.getId(), "ASSET_RETURNED", current.getEmployeeUserId(), before, after);
        return toAssetResponse(asset);
    }

    @Transactional
    public AssetResponse retireAsset(Long assetId, String actorEmail) {
        requireAuthority(actorEmail, EDIT_ALL);
        User actor = requireActor(actorEmail);
        Asset asset = requireAsset(assetId);
        String before = auditSnapshot.toJson(Map.of("status", asset.getStatus()));

        // ONEHR bug report: retiring a currently-ASSIGNED asset left its AssetAssignment row open
        // (effectiveTo still null) forever, so hrTileSummary's "Assets Assigned" count
        // (assignmentRepo.countByEffectiveToIsNull()) kept counting a retired asset the inventory
        // list itself no longer shows as ASSIGNED — the two numbers silently diverged. Mirrors
        // markReturned's own close-the-open-assignment step; retiring an asset must end its
        // custody the same way returning it does, since it can't still be anyone's responsibility
        // going forward.
        assignmentRepo.findByAssetIdAndEffectiveToIsNull(assetId).ifPresent(current -> {
            current.setEffectiveTo(Instant.now());
            assignmentRepo.save(current);
        });

        asset.setStatus("RETIRED");
        assetRepo.save(asset);
        String after = auditSnapshot.toJson(Map.of("status", "RETIRED"));
        auditService.log(actor.getId(), "ASSET_RETIRED", actor.getId(), before, after);
        return toAssetResponse(asset);
    }

    /**
     * Permanently removes an asset record. Only allowed while the asset has never been assigned: once it has
     * custody history the record is part of the audit trail, so it can only be retired (see retireAsset).
     * Same HR Admin / Super Admin gate as every other inventory action.
     */
    @Transactional
    public void deleteAsset(Long assetId, String actorEmail) {
        requireAuthority(actorEmail, EDIT_ALL);
        User actor = requireActor(actorEmail);
        Asset asset = requireAsset(assetId);
        if (assignmentRepo.existsByAssetId(assetId)) {
            throw new IllegalStateException("This asset has assignment history and can't be deleted. Retire it instead.");
        }
        String before = auditSnapshot.toJson(Map.of("assetTag", asset.getAssetTag(), "status", asset.getStatus()));
        assetRepo.delete(asset);
        auditService.log(actor.getId(), "ASSET_DELETED", actor.getId(), before, null);
    }

    // ── HR: Fulfill approved asset request ───────────────

    @Transactional
    public AssetRequestResponse fulfillRequest(Long requestId, FulfillAssetRequestRequest req, String actorEmail) {
        requireAuthority(actorEmail, EDIT_ALL);
        User actor = requireActor(actorEmail);
        AssetRequest assetReq = requestRepo.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Asset request not found"));
        if (!"APPROVED".equals(assetReq.getStatus())) {
            throw new IllegalStateException("Only APPROVED requests can be fulfilled");
        }

        Asset asset = requireAsset(req.getAssetId());
        if (!"AVAILABLE".equals(asset.getStatus())) {
            throw new IllegalStateException("Selected asset is not available");
        }

        // Create assignment
        AssetAssignment assignment = AssetAssignment.builder()
                .assetId(asset.getId())
                .employeeUserId(assetReq.getEmployeeUserId())
                .assignedBy(actor.getId())
                .effectiveFrom(Instant.now())
                .build();
        assignmentRepo.save(assignment);

        asset.setStatus("ASSIGNED");
        assetRepo.save(asset);

        String before = auditSnapshot.toJson(Map.of("status", "APPROVED"));
        assetReq.setStatus("FULFILLED");
        assetReq.setFulfilledBy(actor.getId());
        assetReq.setFulfilledAt(Instant.now());
        requestRepo.save(assetReq);

        String after = auditSnapshot.toJson(Map.of("status", "FULFILLED", "assetTag", asset.getAssetTag()));
        auditService.log(actor.getId(), "ASSET_REQUEST_FULFILLED", assetReq.getEmployeeUserId(), before, after);
        notificationService.send(assetReq.getEmployeeUserId(), "ASSET_REQUEST_FULFILLED",
                "Asset Request Fulfilled",
                "Your " + categoryName(assetReq.getCategoryId()) + " request has been fulfilled. " + asset.getAssetTag() + " is now assigned to you.",
                "/assets?tab=assets");
        return toRequestResponse(assetReq, categoryName(assetReq.getCategoryId()));
    }

    // ── Manager: Team view (read-only) ────────────────────

    @Transactional(readOnly = true)
    public List<AssetAssignmentResponse> teamAssignments(String actorEmail) {
        User actor = requireActor(actorEmail);
        List<UUID> reportIds = historyRepo.findCurrentDirectReportIds(actor.getId());
        if (reportIds.isEmpty()) return List.of();
        return assignmentRepo.findByEmployeeUserIdInAndEffectiveToIsNull(reportIds).stream()
                .map(a -> toAssignmentResponse(a, true))
                .collect(Collectors.toList());
    }

    // ── Manager: all team asset requests (full lifecycle) ────

    @Transactional(readOnly = true)
    public List<AssetRequestResponse> teamRequests(String actorEmail) {
        User actor = requireActor(actorEmail);
        List<UUID> reportIds = historyRepo.findCurrentDirectReportIds(actor.getId());
        if (reportIds.isEmpty()) return List.of();
        List<String> statuses = List.of("PENDING", "APPROVED", "FULFILLED", "REJECTED", "WITHDRAWN");
        return toRequestResponses(requestRepo.findByStatusInAndEmployeeUserIdIn(statuses, reportIds));
    }

    // ── Tile summary data ─────────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> employeeTileSummary(String actorEmail) {
        UUID actorId = requireActor(actorEmail).getId();
        List<AssetAssignment> current = assignmentRepo.findByEmployeeUserIdAndEffectiveToIsNull(actorId);
        List<String> categories = current.stream()
                .map(a -> {
                    Asset asset = assetRepo.findById(a.getAssetId()).orElse(null);
                    return asset != null ? asset.getCategory().getName() : "";
                })
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());

        String subtitle;
        if (categories.isEmpty()) {
            subtitle = "None assigned";
        } else if (categories.size() <= 3) {
            subtitle = String.join(", ", categories);
        } else {
            subtitle = categories.subList(0, 3).stream().collect(Collectors.joining(", "))
                    + ", +" + (categories.size() - 3) + " more";
        }

        Map<String, Object> result = new HashMap<>();
        result.put("assignedCount", current.size());
        result.put("assignedSubtitle", subtitle);
        result.put("openRequestCount",
                requestRepo.countByEmployeeUserIdAndStatus(actorId, "PENDING"));
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> managerTileSummary(String actorEmail) {
        User actor = requireActor(actorEmail);
        if (!effectivePermissionService.hasAuthority(actor, APPROVE_TEAM)) {
            throw new AccessDeniedException("Not authorized to view team asset figures");
        }
        List<UUID> reportIds = historyRepo.findCurrentDirectReportIds(actor.getId());
        long assigned = reportIds.isEmpty() ? 0 :
                assignmentRepo.findByEmployeeUserIdInAndEffectiveToIsNull(reportIds).size();
        long overdue = reportIds.isEmpty() ? 0 :
                assignmentRepo.findOverdueAssignmentsForEmployees(reportIds).size();
        long pending = reportIds.isEmpty() ? 0 :
                requestRepo.findByStatusAndEmployeeUserIdIn("PENDING", reportIds).size();

        Map<String, Object> result = new HashMap<>();
        result.put("teamAssignedCount", assigned);
        result.put("teamMemberCount", reportIds.size());
        result.put("overdueReturnCount", overdue);
        result.put("pendingRequestCount", pending);
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> hrTileSummary(String actorEmail) {
        requireAuthority(actorEmail, VIEW_ALL);
        long totalAssigned = assignmentRepo.countByEffectiveToIsNull();
        long available = assetRepo.countByStatus("AVAILABLE");
        long overdue = assignmentRepo.findOverdueAssignments().size();
        long pendingFulfillment = requestRepo.findByStatus("APPROVED").size();

        Map<String, Object> result = new HashMap<>();
        result.put("totalAssigned", totalAssigned);
        result.put("available", available);
        result.put("overdueReturns", overdue);
        result.put("pendingFulfillment", pendingFulfillment);
        return result;
    }

    // ── Available assets for fulfillment ─────────────────

    @Transactional(readOnly = true)
    public List<AssetResponse> availableByCategory(Integer categoryId, String actorEmail) {
        requireAuthority(actorEmail, VIEW_ALL);
        return toAssetResponses(assetRepo.findByCategoryIdAndStatus(categoryId, "AVAILABLE"));
    }

    // ── Guards ────────────────────────────────────────────

    private void requireAuthority(String actorEmail, String authority) {
        User actor = requireActor(actorEmail);
        if (!effectivePermissionService.hasAuthority(actor, authority)) {
            throw new AccessDeniedException("Not authorized to perform this asset action");
        }
    }

    private void assertCanDecideRequest(User actor, UUID requestOwnerUserId) {
        ApprovalGuards.assertCanDecide(actor, effectivePermissionService.coverageOf(actor), "assets",
                requestOwnerUserId, null,
                () -> historyRepo.findByEmployeeUserIdAndEffectiveToIsNull(requestOwnerUserId)
                        .map(EmployeeManagerHistory::getManagerUserId)
                        .map(actor.getId()::equals)
                        .orElse(false),
                "asset request", "Not authorized to decide on this request");
    }

    private AssetRequest requirePendingRequest(Long requestId) {
        AssetRequest req = requestRepo.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Asset request not found"));
        if (!"PENDING".equals(req.getStatus())) {
            throw new IllegalStateException("Request is not in PENDING state");
        }
        return req;
    }

    // Ownership + status check for self-service withdrawal — {id} in the URL is client-supplied,
    // so unlike requirePendingRequest (used only by approver actions, which separately verify
    // approval authority via assertCanDecideRequest), this must verify the caller IS the
    // requester, not just that the request exists and is still open.
    private AssetRequest requireOwnedOpenRequest(Long requestId, UUID actorId) {
        AssetRequest req = requestRepo.findById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Asset request not found"));
        if (!req.getEmployeeUserId().equals(actorId)) {
            throw new AccessDeniedException("You can only withdraw your own requests");
        }
        if (!"PENDING".equals(req.getStatus()) && !"APPROVED".equals(req.getStatus())) {
            throw new IllegalStateException("Only a pending or approved request can be withdrawn");
        }
        return req;
    }

    private Asset requireAsset(Long assetId) {
        return assetRepo.findById(assetId)
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + assetId));
    }

    private User requireActor(String email) {
        return userRepo.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    // ── Mappers ───────────────────────────────────────────

    private AssetResponse toAssetResponse(Asset a) {
        AssetAssignment current = assignmentRepo.findByAssetIdAndEffectiveToIsNull(a.getId()).orElse(null);
        String custodianName = null;
        String custodianId = null;
        if (current != null) {
            custodianName = employeeName(current.getEmployeeUserId());
            custodianId = current.getEmployeeUserId().toString();
        }
        return AssetResponse.builder()
                .id(a.getId())
                .assetTag(a.getAssetTag())
                .categoryId(a.getCategory().getId())
                .categoryName(a.getCategory().getName())
                .brand(a.getBrand())
                .model(a.getModel())
                .serialNumber(a.getSerialNumber())
                .purchaseDate(a.getPurchaseDate())
                .purchaseCost(a.getPurchaseCost())
                .warrantyExpiry(a.getWarrantyExpiry())
                .condition(a.getCondition())
                .status(a.getStatus())
                .locationId(a.getLocation() != null ? a.getLocation().getId() : null)  // UUID
                .locationName(a.getLocation() != null ? a.getLocation().getName() : null)
                .currentCustodianName(custodianName)
                .currentCustodianUserId(custodianId)
                .createdAt(a.getCreatedAt())
                .updatedAt(a.getUpdatedAt())
                .build();
    }

    // Batch mapper for AssetResponse lists (listAllAssets, availableByCategory) — resolves
    // current assignments and assignee names for the whole batch in 2 queries total instead of
    // toAssetResponse's 1-2 queries PER asset (findByAssetIdAndEffectiveToIsNull +
    // employeeName's employeeRepo/userRepo lookup). Category/location are still resolved off
    // whatever the caller's query already fetched (JOIN FETCH for listAllAssets; a same-category
    // filter for availableByCategory, which the session's first-level cache dedupes).
    private List<AssetResponse> toAssetResponses(List<Asset> assets) {
        if (assets.isEmpty()) return List.of();

        List<Long> assetIds = assets.stream().map(Asset::getId).collect(Collectors.toList());
        Map<Long, AssetAssignment> currentByAssetId = assignmentRepo.findByAssetIdInAndEffectiveToIsNull(assetIds)
                .stream()
                .collect(Collectors.toMap(AssetAssignment::getAssetId, a -> a));

        Set<UUID> employeeIds = currentByAssetId.values().stream()
                .map(AssetAssignment::getEmployeeUserId)
                .collect(Collectors.toSet());
        Map<UUID, String> namesByEmployeeId = employeeIds.isEmpty() ? Map.of()
                : employeeRepo.findNamesByUserIds(employeeIds).stream()
                        .collect(Collectors.toMap(r -> (UUID) r[0], r -> (String) r[1]));

        return assets.stream().map(a -> {
            AssetAssignment current = currentByAssetId.get(a.getId());
            String custodianName = null;
            String custodianId = null;
            if (current != null) {
                custodianId = current.getEmployeeUserId().toString();
                // Fall back to the same per-id resolution toAssetResponse uses (employee-or-user
                // lookup) for the rare id findNamesByUserIds' Employee-only query doesn't cover.
                custodianName = namesByEmployeeId.containsKey(current.getEmployeeUserId())
                        ? namesByEmployeeId.get(current.getEmployeeUserId())
                        : employeeName(current.getEmployeeUserId());
            }
            return AssetResponse.builder()
                    .id(a.getId())
                    .assetTag(a.getAssetTag())
                    .categoryId(a.getCategory().getId())
                    .categoryName(a.getCategory().getName())
                    .brand(a.getBrand())
                    .model(a.getModel())
                    .serialNumber(a.getSerialNumber())
                    .purchaseDate(a.getPurchaseDate())
                    .purchaseCost(a.getPurchaseCost())
                    .warrantyExpiry(a.getWarrantyExpiry())
                    .condition(a.getCondition())
                    .status(a.getStatus())
                    .locationId(a.getLocation() != null ? a.getLocation().getId() : null)
                    .locationName(a.getLocation() != null ? a.getLocation().getName() : null)
                    .currentCustodianName(custodianName)
                    .currentCustodianUserId(custodianId)
                    .createdAt(a.getCreatedAt())
                    .updatedAt(a.getUpdatedAt())
                    .build();
        }).collect(Collectors.toList());
    }

    private AssetAssignmentResponse toAssignmentResponse(AssetAssignment a, boolean includeAsset) {
        Asset asset = includeAsset ? assetRepo.findById(a.getAssetId()).orElse(null) : null;
        return AssetAssignmentResponse.builder()
                .id(a.getId())
                .assetId(a.getAssetId())
                .assetTag(asset != null ? asset.getAssetTag() : null)
                .categoryName(asset != null ? asset.getCategory().getName() : null)
                .brand(asset != null ? asset.getBrand() : null)
                .model(asset != null ? asset.getModel() : null)
                .condition(asset != null ? asset.getCondition() : null)
                .employeeUserId(a.getEmployeeUserId())
                .employeeName(employeeName(a.getEmployeeUserId()))
                .effectiveFrom(a.getEffectiveFrom())
                .effectiveTo(a.getEffectiveTo())
                .acknowledgedAt(a.getAcknowledgedAt())
                .returnCondition(a.getReturnCondition())
                .build();
    }

    private AssetRequestResponse toRequestResponse(AssetRequest r, String catName) {
        return AssetRequestResponse.builder()
                .id(r.getId())
                .employeeUserId(r.getEmployeeUserId())
                .employeeName(employeeName(r.getEmployeeUserId()))
                .categoryId(r.getCategoryId())
                .categoryName(catName)
                .reason(r.getReason())
                .requiredByDate(r.getRequiredByDate())
                .status(r.getStatus())
                .managerDecidedByName(r.getManagerDecidedBy() != null ? employeeName(r.getManagerDecidedBy()) : null)
                .managerDecidedAt(r.getManagerDecidedAt())
                .fulfilledByName(r.getFulfilledBy() != null ? employeeName(r.getFulfilledBy()) : null)
                .fulfilledAt(r.getFulfilledAt())
                .rejectionReason(r.getRejectionReason())
                .createdAt(r.getCreatedAt())
                .build();
    }

    /**
     * Batched equivalent of {@code requests.stream().map(r -> toRequestResponse(r,
     * categoryName(r.getCategoryId())))} — that per-row form was an N+1 (up to 4 extra queries per
     * row: category name + up to 3 employee-name lookups), which made every asset-request list
     * endpoint (My Requests, Approval Center, team requests) scale with row count against a remote
     * DB. This resolves all category and employee names in two bulk queries up front instead.
     */
    private List<AssetRequestResponse> toRequestResponses(List<AssetRequest> requests) {
        if (requests.isEmpty()) return List.of();
        Set<Integer> categoryIds = requests.stream().map(AssetRequest::getCategoryId).collect(Collectors.toSet());
        Map<Integer, String> catNamesById = categoryRepo.findAllById(categoryIds).stream()
                .collect(Collectors.toMap(AssetCategory::getId, AssetCategory::getName));

        Set<UUID> employeeIds = new HashSet<>();
        for (AssetRequest r : requests) {
            employeeIds.add(r.getEmployeeUserId());
            if (r.getManagerDecidedBy() != null) employeeIds.add(r.getManagerDecidedBy());
            if (r.getFulfilledBy() != null) employeeIds.add(r.getFulfilledBy());
        }
        Map<UUID, String> namesById = new HashMap<>();
        for (Object[] row : employeeRepo.findNamesByUserIds(employeeIds)) {
            namesById.put((UUID) row[0], (String) row[1]);
        }

        return requests.stream()
                .map(r -> AssetRequestResponse.builder()
                        .id(r.getId())
                        .employeeUserId(r.getEmployeeUserId())
                        .employeeName(namesById.get(r.getEmployeeUserId()))
                        .categoryId(r.getCategoryId())
                        .categoryName(catNamesById.getOrDefault(r.getCategoryId(), "Unknown"))
                        .reason(r.getReason())
                        .requiredByDate(r.getRequiredByDate())
                        .status(r.getStatus())
                        .managerDecidedByName(r.getManagerDecidedBy() != null ? namesById.get(r.getManagerDecidedBy()) : null)
                        .managerDecidedAt(r.getManagerDecidedAt())
                        .fulfilledByName(r.getFulfilledBy() != null ? namesById.get(r.getFulfilledBy()) : null)
                        .fulfilledAt(r.getFulfilledAt())
                        .rejectionReason(r.getRejectionReason())
                        .createdAt(r.getCreatedAt())
                        .build())
                .collect(Collectors.toList());
    }

    private String employeeName(UUID userId) {
        return employeeRepo.findById(userId).map(Employee::getFullName)
                .orElseGet(() -> userRepo.findById(userId).map(User::getEmail).orElse("Unknown"));
    }

    private String categoryName(Integer categoryId) {
        return categoryRepo.findById(categoryId).map(AssetCategory::getName).orElse("Unknown");
    }
}
