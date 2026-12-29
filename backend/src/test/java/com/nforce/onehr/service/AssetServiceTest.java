package com.nforce.onehr.service;

import com.nforce.onehr.dto.asset.AssetResponse;
import com.nforce.onehr.dto.asset.CreateAssetRequest;
import com.nforce.onehr.entity.Asset;
import com.nforce.onehr.entity.AssetAssignment;
import com.nforce.onehr.entity.AssetCategory;
import com.nforce.onehr.entity.AssetRequest;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AssetServiceTest {

    @Mock private AssetRepository assetRepo;
    @Mock private AssetCategoryRepository categoryRepo;
    @Mock private AssetAssignmentRepository assignmentRepo;
    @Mock private AssetRequestRepository requestRepo;
    @Mock private EmployeeManagerHistoryRepository historyRepo;
    @Mock private UserRepository userRepo;
    @Mock private EmployeeRepository employeeRepo;
    @Mock private LocationRepository locationRepo;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private NotificationService notificationService;
    // Real seed matrix (V225..V242) plus custom roles: one holding every assets permission, one
    // holding only assets:APPROVE:TEAM, one holding an unrelated permission only.
    @Spy private EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService(Map.of(
            "CUSTOM_ASSETS", Map.of("assets:VIEW", "ALL", "assets:CREATE", "ALL", "assets:EDIT", "ALL", "assets:APPROVE", "ALL"),
            "CUSTOM_TEAM_APPROVER", Map.of("assets:APPROVE", "TEAM"),
            "CUSTOM_OTHER", Map.of("holidays:VIEW", "ALL")));

    @Mock private com.nforce.onehr.service.revert.RevertJournal revertJournal;
    @InjectMocks
    private AssetService assetService;

    private final String adminEmail = "admin@test.com";
    private User adminUser;
    private AssetCategory category;

    @BeforeEach
    void setUp() {
        adminUser = User.builder().id(UUID.randomUUID()).email(adminEmail)
                .roles(Set.of(SeedMatrix.role("HR_ADMIN")))
                .build();
        category = AssetCategory.builder().id(1).name("Laptop").build();

        lenient().when(userRepo.findByEmail(adminEmail)).thenReturn(Optional.of(adminUser));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
    }

    private Asset assetWithStatus(String status) {
        return Asset.builder().id(1L).assetTag("A-1").category(category).status(status).build();
    }

    // ── ONEHR bug: "Assets Assigned" tile overcounted retired-but-still-open assignments ──

    @Test
    void retireAsset_currentlyAssigned_closesTheOpenAssignment() {
        Asset asset = assetWithStatus("ASSIGNED");
        AssetAssignment openAssignment = AssetAssignment.builder()
                .id(11L).assetId(1L).employeeUserId(UUID.randomUUID()).build();

        when(assetRepo.findById(1L)).thenReturn(Optional.of(asset));
        // First call is retireAsset's own close-the-assignment lookup; toAssetResponse's own
        // re-lookup afterward must see it as no longer open — same as a real DB round-trip would.
        when(assignmentRepo.findByAssetIdAndEffectiveToIsNull(1L))
                .thenReturn(Optional.of(openAssignment), Optional.empty());
        when(assetRepo.save(any(Asset.class))).thenAnswer(inv -> inv.getArgument(0));

        AssetResponse res = assetService.retireAsset(1L, adminEmail);

        assertEquals("RETIRED", res.getStatus());
        assertNull(res.getCurrentCustodianUserId(), "a retired asset must not still show a custodian");

        ArgumentCaptor<AssetAssignment> saved = ArgumentCaptor.forClass(AssetAssignment.class);
        verify(assignmentRepo).save(saved.capture());
        assertNotNull(saved.getValue().getEffectiveTo(), "the open assignment must be closed, not left dangling");
    }

    @Test
    void retireAsset_notCurrentlyAssigned_doesNotTouchAssignments() {
        Asset asset = assetWithStatus("AVAILABLE");
        when(assetRepo.findById(1L)).thenReturn(Optional.of(asset));
        when(assignmentRepo.findByAssetIdAndEffectiveToIsNull(1L)).thenReturn(Optional.empty());
        when(assetRepo.save(any(Asset.class))).thenAnswer(inv -> inv.getArgument(0));

        AssetResponse res = assetService.retireAsset(1L, adminEmail);

        assertEquals("RETIRED", res.getStatus());
        verify(assignmentRepo, never()).save(any());
    }

    // ── Permission gates (V242): system roles unchanged, custom roles follow their grants ──

    private final String actorEmail = "actor@test.com";
    private final UUID actorId = UUID.randomUUID();
    private final UUID requesterId = UUID.randomUUID();

    private void actingAs(String roleCode) {
        Role role = roleCode.startsWith("CUSTOM_")
                ? Role.builder().id(100).code(roleCode).displayName(roleCode).build()
                : SeedMatrix.role(roleCode);
        User actor = User.builder().id(actorId).email(actorEmail).roles(Set.of(role)).build();
        lenient().when(userRepo.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
    }

    private void retirableAsset() {
        lenient().when(assetRepo.findById(1L)).thenReturn(Optional.of(assetWithStatus("AVAILABLE")));
        lenient().when(assetRepo.save(any(Asset.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private void pendingRequest(boolean requesterReportsToActor) {
        lenient().when(requestRepo.findById(5L)).thenReturn(Optional.of(AssetRequest.builder()
                .id(5L).employeeUserId(requesterId).categoryId(1).status("PENDING").build()));
        lenient().when(historyRepo.findByEmployeeUserIdAndEffectiveToIsNull(requesterId)).thenReturn(Optional.of(
                EmployeeManagerHistory.builder().employeeUserId(requesterId)
                        .managerUserId(requesterReportsToActor ? actorId : UUID.randomUUID()).build()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"HR_ADMIN", "SUPER_ADMIN", "CUSTOM_ASSETS"})
    void inventoryGates_allowHrSuperAdminAndCustomRoleWithAssetsPermissions(String roleCode) {
        actingAs(roleCode);
        retirableAsset();

        assertDoesNotThrow(() -> assetService.listAllAssets(actorEmail));
        assertDoesNotThrow(() -> assetService.countAssets(actorEmail));
        assertDoesNotThrow(() -> assetService.hrTileSummary(actorEmail));
        assertDoesNotThrow(() -> assetService.availableByCategory(1, actorEmail));
        assertDoesNotThrow(() -> assetService.retireAsset(1L, actorEmail));
        // Past the CREATE gate: fails on the unknown category, not on authorization.
        CreateAssetRequest create = new CreateAssetRequest();
        create.setAssetTag("A-9");
        create.setCategoryId(99);
        assertThrows(IllegalArgumentException.class, () -> assetService.createAsset(create, actorEmail));
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "MANAGER", "CUSTOM_OTHER", "CUSTOM_TEAM_APPROVER"})
    void inventoryGates_denyEveryoneElse(String roleCode) {
        actingAs(roleCode);
        retirableAsset();

        assertThrows(AccessDeniedException.class, () -> assetService.listAllAssets(actorEmail));
        assertThrows(AccessDeniedException.class, () -> assetService.countAssets(actorEmail));
        assertThrows(AccessDeniedException.class, () -> assetService.hrTileSummary(actorEmail));
        assertThrows(AccessDeniedException.class, () -> assetService.availableByCategory(1, actorEmail));
        assertThrows(AccessDeniedException.class, () -> assetService.retireAsset(1L, actorEmail));
        assertThrows(AccessDeniedException.class, () -> assetService.createAsset(new CreateAssetRequest(), actorEmail));
        verify(assetRepo, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"HR_ADMIN", "SUPER_ADMIN", "CUSTOM_ASSETS"})
    void approve_orgWideHolderCanDecideAnyonesRequest(String roleCode) {
        actingAs(roleCode);
        pendingRequest(false);

        assertEquals("APPROVED", assetService.approveRequest(5L, actorEmail).getStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = {"MANAGER", "CUSTOM_TEAM_APPROVER"})
    void approve_teamHolderCanDecideOnlyADirectReportsRequest(String roleCode) {
        actingAs(roleCode);
        pendingRequest(true);
        assertEquals("REJECTED", assetService.rejectRequest(5L, "no", actorEmail).getStatus());

        pendingRequest(false);
        assertThrows(AccessDeniedException.class, () -> assetService.approveRequest(5L, actorEmail));
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "CUSTOM_OTHER"})
    void approve_deniedWithoutApprovePermissionEvenForADirectReport(String roleCode) {
        actingAs(roleCode);
        pendingRequest(true);

        assertThrows(AccessDeniedException.class, () -> assetService.approveRequest(5L, actorEmail));
    }

    @ParameterizedTest
    @ValueSource(strings = {"HR_ADMIN", "SUPER_ADMIN", "CUSTOM_ASSETS"})
    void pendingQueue_orgWideHolderSeesPendingAndApprovedForEveryone(String roleCode) {
        actingAs(roleCode);
        when(requestRepo.findByStatusIn(List.of("PENDING", "APPROVED"))).thenReturn(List.of());

        assetService.listPendingForApprover(actorEmail);

        verify(requestRepo, never()).findByStatus(any());
    }

    /** The screen hides Reject on the viewer's own approved request, which the server refuses to let them decide. */
    @Test
    void pendingQueue_marksTheViewersOwnApprovedRequest() {
        actingAs("HR_ADMIN");
        when(requestRepo.findByStatusIn(List.of("PENDING", "APPROVED"))).thenReturn(List.of(
                AssetRequest.builder().id(8L).employeeUserId(actorId).categoryId(1).status("APPROVED").build(),
                AssetRequest.builder().id(9L).employeeUserId(requesterId).categoryId(1).status("APPROVED").build()));

        assertEquals(List.of(8L), assetService.listPendingForApprover(actorEmail).stream()
                .filter(r -> r.isOwn()).map(r -> r.getId()).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"MANAGER", "CUSTOM_TEAM_APPROVER"})
    void pendingQueue_everyoneElseSeesOnlyDirectReportsPending(String roleCode) {
        actingAs(roleCode);
        when(requestRepo.findByStatus("PENDING")).thenReturn(List.of(
                AssetRequest.builder().id(5L).employeeUserId(requesterId).categoryId(1).status("PENDING").build(),
                AssetRequest.builder().id(6L).employeeUserId(UUID.randomUUID()).categoryId(1).status("PENDING").build()));
        when(historyRepo.findCurrentDirectReportIds(actorId)).thenReturn(List.of(requesterId));

        assertEquals(List.of(5L), assetService.listPendingForApprover(actorEmail).stream().map(r -> r.getId()).toList());
        verify(requestRepo, never()).findByStatusIn(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "CUSTOM_OTHER"})
    void pendingQueueAndManagerTiles_areDenied_toAReportingLineWithoutTheApprovePermission(String roleCode) {
        // Phase 1: having direct reports used to be enough to read their pending asset requests.
        actingAs(roleCode);
        lenient().when(historyRepo.findCurrentDirectReportIds(actorId)).thenReturn(List.of(requesterId));

        assertThrows(AccessDeniedException.class, () -> assetService.listPendingForApprover(actorEmail));
        assertThrows(AccessDeniedException.class, () -> assetService.managerTileSummary(actorEmail));
        verifyNoInteractions(requestRepo);
    }

    @ParameterizedTest
    @ValueSource(strings = {"HR_ADMIN", "SUPER_ADMIN", "CUSTOM_ASSETS"})
    void approve_andReject_ownRequestIsRefused_evenWithTheOrgWideOverride(String roleCode) {
        actingAs(roleCode);
        lenient().when(requestRepo.findById(7L)).thenReturn(Optional.of(AssetRequest.builder()
                .id(7L).employeeUserId(actorId).categoryId(1).status("PENDING").build()));

        assertThrows(AccessDeniedException.class, () -> assetService.approveRequest(7L, actorEmail));
        assertThrows(AccessDeniedException.class, () -> assetService.rejectRequest(7L, "no", actorEmail));
        verify(requestRepo, never()).save(any());
    }

    // ── Delete: only assets that were never assigned ──

    @Test
    void deleteAsset_neverAssigned_deletesAndAudits() {
        Asset asset = assetWithStatus("AVAILABLE");
        when(assetRepo.findById(1L)).thenReturn(Optional.of(asset));
        when(assignmentRepo.existsByAssetId(1L)).thenReturn(false);

        assetService.deleteAsset(1L, adminEmail);

        verify(assetRepo).delete(asset);
        verify(auditService).log(eq(adminUser.getId()), eq("ASSET_DELETED"), eq(adminUser.getId()), any(), isNull());
    }

    @Test
    void deleteAsset_withAssignmentHistory_isRefusedAndNothingIsDeleted() {
        Asset asset = assetWithStatus("RETIRED");
        when(assetRepo.findById(1L)).thenReturn(Optional.of(asset));
        when(assignmentRepo.existsByAssetId(1L)).thenReturn(true);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> assetService.deleteAsset(1L, adminEmail));

        assertTrue(ex.getMessage().contains("Retire it instead"));
        verify(assetRepo, never()).delete(any(Asset.class));
        verify(auditService, never()).log(any(), eq("ASSET_DELETED"), any(), any(), any());
    }

    // ── Repair, editing, reassignment, and requests after approval ──

    @Test
    void completeRepair_makesTheAssetAvailableAgainAndAudits_onlyFromInRepair() {
        Asset asset = assetWithStatus("IN_REPAIR");
        when(assetRepo.findById(1L)).thenReturn(Optional.of(asset));
        when(assetRepo.save(any(Asset.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThrows(IllegalArgumentException.class, () -> assetService.completeRepair(1L, "DAMAGED", adminEmail));
        assertEquals("AVAILABLE", assetService.completeRepair(1L, "GOOD", adminEmail).getStatus());
        assertEquals("GOOD", asset.getCondition());
        verify(auditService).log(eq(adminUser.getId()), eq("ASSET_REPAIRED"), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> assetService.completeRepair(1L, "GOOD", adminEmail));
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "MANAGER", "CUSTOM_TEAM_APPROVER"})
    void editAndRepair_areDeniedWithoutTheEditPermission(String roleCode) {
        actingAs(roleCode);
        assertThrows(AccessDeniedException.class, () -> assetService.completeRepair(1L, "GOOD", actorEmail));
        assertThrows(AccessDeniedException.class, () -> assetService.updateAsset(1L, new CreateAssetRequest(), actorEmail));
        verify(assetRepo, never()).save(any());
    }

    private CreateAssetRequest edit(String tag) {
        CreateAssetRequest req = new CreateAssetRequest();
        req.setAssetTag(tag);
        req.setCategoryId(1);
        req.setBrand("Dell");
        return req;
    }

    @Test
    void updateAsset_changesTheDetailsKeepsTheStatusAndAudits() {
        Asset asset = assetWithStatus("ASSIGNED");
        when(assetRepo.findById(1L)).thenReturn(Optional.of(asset));
        when(assetRepo.save(any(Asset.class))).thenAnswer(inv -> inv.getArgument(0));

        AssetResponse res = assetService.updateAsset(1L, edit("A-2"), adminEmail);

        assertEquals("A-2", res.getAssetTag());
        assertEquals("Dell", asset.getBrand());
        assertEquals("ASSIGNED", res.getStatus());
        verify(auditService).log(eq(adminUser.getId()), eq("ASSET_UPDATED"), any(), any(), any());
    }

    @Test
    void updateAsset_refusesATagInUseAndARetiredAsset() {
        when(assetRepo.findById(1L)).thenReturn(Optional.of(assetWithStatus("AVAILABLE")));
        when(assetRepo.existsByAssetTag("A-2")).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> assetService.updateAsset(1L, edit("A-2"), adminEmail));

        when(assetRepo.findById(1L)).thenReturn(Optional.of(assetWithStatus("RETIRED")));
        assertThrows(IllegalStateException.class, () -> assetService.updateAsset(1L, edit("A-1"), adminEmail));
        verify(assetRepo, never()).save(any());
    }

    private AssetRequest request(UUID owner, String status) {
        AssetRequest r = AssetRequest.builder().id(9L).employeeUserId(owner).categoryId(1).status(status).build();
        lenient().when(requestRepo.findById(9L)).thenReturn(Optional.of(r));
        return r;
    }

    @Test
    void rejectRequest_alreadyApproved_needsAReasonThenRejects() {
        AssetRequest r = request(requesterId, "APPROVED");

        assertThrows(IllegalArgumentException.class, () -> assetService.rejectRequest(9L, " ", adminEmail));
        assertEquals("APPROVED", r.getStatus());
        assertEquals("REJECTED", assetService.rejectRequest(9L, "No stock", adminEmail).getStatus());
        verify(notificationService).send(eq(requesterId), eq("ASSET_REQUEST_REJECTED"), any(), contains("No stock"), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FULFILLED", "REJECTED", "WITHDRAWN"})
    void closedRequests_canNeitherBeRejectedNorWithdrawn(String status) {
        request(adminUser.getId(), status);
        assertThrows(RuntimeException.class, () -> assetService.withdrawRequest(9L, adminEmail));
        request(requesterId, status);
        assertThrows(IllegalStateException.class, () -> assetService.rejectRequest(9L, "no", adminEmail));
        verify(requestRepo, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "APPROVED"})
    void withdrawRequest_theOwnerCanTakeBackAnOpenRequest_approvedOrNot(String status) {
        request(adminUser.getId(), status);
        assertEquals("WITHDRAWN", assetService.withdrawRequest(9L, adminEmail).getStatus());
    }

    @Test
    void reassignAsset_tellsTheNewHolder() {
        UUID newHolder = UUID.randomUUID();
        when(assetRepo.findById(1L)).thenReturn(Optional.of(assetWithStatus("ASSIGNED")));
        lenient().when(assetRepo.save(any(Asset.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(assignmentRepo.findByAssetIdAndEffectiveToIsNull(1L)).thenReturn(Optional.of(
                AssetAssignment.builder().id(1L).assetId(1L).employeeUserId(requesterId).build()));
        User holder = User.builder().id(newHolder).email("new@test.com").roles(Set.of(SeedMatrix.role("EMPLOYEE"))).build();
        lenient().when(userRepo.findById(newHolder)).thenReturn(Optional.of(holder));
        com.nforce.onehr.dto.asset.AssignAssetRequest req = new com.nforce.onehr.dto.asset.AssignAssetRequest();
        req.setEmployeeUserId(newHolder);

        assetService.reassignAsset(1L, req, adminEmail);

        verify(notificationService).send(eq(newHolder), eq("ASSET_ASSIGNED"), any(), any(), any());
    }

    // ── Required By date against joining date ────────────

    @Test
    void submitRequest_requiredByBeforeJoiningDate_isRefused() {
        java.time.LocalDate joined = java.time.LocalDate.of(2026, 3, 10);
        stubRequester(joined);

        IllegalArgumentException ex = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> assetService.submitRequest(requestNeededBy(joined.minusDays(1)), "new@x.com"));

        org.junit.jupiter.api.Assertions.assertEquals(
                "Required By date cannot be before your joining date (10 Mar 2026)", ex.getMessage());
        org.mockito.Mockito.verify(requestRepo, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void submitRequest_requiredByOnJoiningDateOrBlank_isSaved() {
        java.time.LocalDate joined = java.time.LocalDate.of(2026, 3, 10);
        stubRequester(joined);
        org.mockito.Mockito.when(requestRepo.save(org.mockito.ArgumentMatchers.any())).thenAnswer(i -> i.getArgument(0));

        org.junit.jupiter.api.Assertions.assertEquals(joined,
                assetService.submitRequest(requestNeededBy(joined), "new@x.com").getRequiredByDate());
        org.junit.jupiter.api.Assertions.assertNull(
                assetService.submitRequest(requestNeededBy(null), "new@x.com").getRequiredByDate());
    }

    private void stubRequester(java.time.LocalDate joined) {
        UUID id = UUID.randomUUID();
        org.mockito.Mockito.when(userRepo.findByEmail("new@x.com"))
                .thenReturn(java.util.Optional.of(com.nforce.onehr.entity.User.builder().id(id).email("new@x.com").build()));
        org.mockito.Mockito.when(categoryRepo.findById(1))
                .thenReturn(java.util.Optional.of(com.nforce.onehr.entity.AssetCategory.builder().id(1).name("Laptop").build()));
        org.mockito.Mockito.when(employeeRepo.findById(id)).thenReturn(java.util.Optional.of(
                com.nforce.onehr.entity.Employee.builder().fullName("New Joiner").joiningDate(joined).build()));
    }

    private static com.nforce.onehr.dto.asset.SubmitAssetRequestRequest requestNeededBy(java.time.LocalDate date) {
        com.nforce.onehr.dto.asset.SubmitAssetRequestRequest req = new com.nforce.onehr.dto.asset.SubmitAssetRequestRequest();
        req.setCategoryId(1);
        req.setReason("Laptop");
        req.setRequiredByDate(date);
        return req;
    }
}
