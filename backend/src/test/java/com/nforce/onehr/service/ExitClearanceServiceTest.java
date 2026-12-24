package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.AssetReturnRequest;
import com.nforce.onehr.dto.exit.ExitDtos.ClearanceUpdateRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** US-E08 clearance checklist and US-E09 asset return tracking. */
@ExtendWith(MockitoExtension.class)
class ExitClearanceServiceTest {

    @Mock private ExitClearanceTaskRepository taskRepository;
    @Mock private ExitClearanceTemplateRepository templateRepository;
    @Mock private ExitClearanceOwnerRepository ownerRepository;
    @Mock private ExitAssetReturnRepository assetReturnRepository;
    @Mock private ExitSettlementLineRepository lineRepository;
    @Mock private ExitCaseRepository caseRepository;
    @Mock private ExitEventRepository eventRepository;
    @Mock private AssetRepository assetRepository;
    @Mock private AssetAssignmentRepository assignmentRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private EffectivePermissionService permissionService;
    @Mock private NotificationService notificationService;
    @Mock private AuditService auditService;
    @InjectMocks private ExitClearanceService service;

    private final LocalDate today = LocalDate.now();
    private final UUID empId = UUID.randomUUID();
    private final UUID mgrId = UUID.randomUUID();
    private final UUID itId = UUID.randomUUID();
    private final UUID hrId = UUID.randomUUID();
    private final UUID otherId = UUID.randomUUID();
    private ExitCase exit;

    @BeforeEach
    void setUp() {
        exit = ExitCase.builder().id(UUID.randomUUID()).employeeUserId(empId).approverUserId(mgrId)
                .status(ExitCase.APPROVED).finalLwd(today.plusDays(10)).build();
        for (UUID id : List.of(empId, mgrId, itId, hrId, otherId)) {
            User u = User.builder().id(id).email(id + "@x.com").active(true).build();
            lenient().when(userRepository.findByEmail(u.getEmail())).thenReturn(Optional.of(u));
            lenient().when(permissionService.hasAuthority(u, ExitService.APPROVE_ALL)).thenReturn(id.equals(hrId));
        }
        lenient().when(caseRepository.findById(exit.getId())).thenReturn(Optional.of(exit));
        lenient().when(ownerRepository.existsByDepartmentInAndUserId(anyCollection(), eq(itId))).thenReturn(true);
        lenient().when(permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")).thenReturn(Set.of(hrId));
    }

    private String email(UUID id) { return id + "@x.com"; }

    private ExitClearanceTask task(String department, boolean assets) {
        ExitClearanceTask t = ExitClearanceTask.builder().id(UUID.randomUUID()).caseId(exit.getId()).department(department)
                .title(department + " task").dueDate(today.plusDays(3)).tracksAssets(assets).build();
        lenient().when(taskRepository.findById(t.getId())).thenReturn(Optional.of(t));
        return t;
    }

    // ---------------------------------------------------------------- creation

    @Test
    void createTasks_buildsEveryTemplateTaskWithADueDateRelativeToTheLwdAndNotifiesOwners() {
        when(taskRepository.findByCaseIdOrderByCreatedAtAsc(exit.getId())).thenReturn(List.of());
        when(templateRepository.findByActiveTrueOrderBySortOrderAsc()).thenReturn(List.of(
                ExitClearanceTemplate.builder().department("IT").title("Laptop").dueDaysBeforeLwd(2).tracksAssets(true).build(),
                ExitClearanceTemplate.builder().department("FINANCE").title("Advances").dueDaysBeforeLwd(30).build()));
        when(ownerRepository.findByDepartment("IT")).thenReturn(List.of(ExitClearanceOwner.builder().department("IT").userId(itId).build()));
        service.createTasks(exit, today.plusDays(10), today);

        ArgumentCaptor<ExitClearanceTask> cap = ArgumentCaptor.forClass(ExitClearanceTask.class);
        verify(taskRepository, org.mockito.Mockito.times(2)).save(cap.capture());
        assertEquals(today.plusDays(8), cap.getAllValues().get(0).getDueDate());
        assertEquals(itId, cap.getAllValues().get(0).getOwnerUserId());
        assertEquals(today, cap.getAllValues().get(1).getDueDate(), "a due date is never before today");
        verify(notificationService).send(eq(itId), eq("EXIT_CLEARANCE_ASSIGNED"), any(), any(), any());
    }

    // ---------------------------------------------------------------- dues and completion

    @Test
    void duesFound_needsRemarksAndAnAmountAndBecomesASettlementDeduction() {
        ExitClearanceTask t = task("FINANCE", false);
        assertThrows(IllegalArgumentException.class, () -> service.update(t.getId(),
                new ClearanceUpdateRequest("DUES_FOUND", " ", new BigDecimal("500")), email(hrId)));
        assertThrows(IllegalArgumentException.class, () -> service.update(t.getId(),
                new ClearanceUpdateRequest("DUES_FOUND", "Advance outstanding", null), email(hrId)));

        service.update(t.getId(), new ClearanceUpdateRequest("DUES_FOUND", "Advance outstanding", new BigDecimal("500")), email(hrId));
        assertEquals(ExitClearanceTask.DUES_FOUND, t.getStatus());
        ArgumentCaptor<ExitSettlementLine> line = ArgumentCaptor.forClass(ExitSettlementLine.class);
        verify(lineRepository).save(line.capture());
        assertEquals(ExitSettlementLine.CLEARANCE_DUES, line.getValue().getLineType());
        assertEquals(0, new BigDecimal("500").compareTo(line.getValue().getAmount()));
    }

    @Test
    void allTasksCleared_movesTheCaseToClearanceCompleted() {
        ExitClearanceTask a = task("HR", false);
        ExitClearanceTask b = task("FINANCE", false);
        b.setStatus(ExitClearanceTask.CLEARED);
        when(taskRepository.findByCaseIdOrderByCreatedAtAsc(exit.getId())).thenReturn(List.of(a, b));
        service.update(a.getId(), new ClearanceUpdateRequest("CLEARED", null, null), email(hrId));
        assertEquals(ExitCase.CLEARANCE_COMPLETED, exit.getStatus());
        assertNotNull(exit.getClearanceCompletedAt());
    }

    @Test
    void lastTaskClearedAfterTheEmployeeLeft_completesTheExit() {
        exit.setFinalLwd(today.minusDays(4));
        exit.setExitedAt(java.time.LocalDateTime.now().minusDays(4));
        ExitClearanceTask a = task("HR", false);
        when(taskRepository.findByCaseIdOrderByCreatedAtAsc(exit.getId())).thenReturn(List.of(a));
        service.update(a.getId(), new ClearanceUpdateRequest("CLEARED", null, null), email(hrId));
        assertEquals(ExitCase.COMPLETED, exit.getStatus());
        assertNotNull(exit.getClosedAt());
        assertNotNull(exit.getClearanceCompletedAt());
    }

    @Test
    void aTaskStillOpen_keepsTheCaseApproved() {
        ExitClearanceTask a = task("HR", false);
        ExitClearanceTask b = task("FINANCE", false);
        when(taskRepository.findByCaseIdOrderByCreatedAtAsc(exit.getId())).thenReturn(List.of(a, b));
        service.update(a.getId(), new ClearanceUpdateRequest("CLEARED", null, null), email(hrId));
        assertEquals(ExitCase.APPROVED, exit.getStatus());
    }

    @Test
    void onlyTheOwnerOrHrMayActOnATask_andNeverTheEmployee() {
        ExitClearanceTask t = task("FINANCE", false);
        ClearanceUpdateRequest clear = new ClearanceUpdateRequest("CLEARED", null, null);
        assertThrows(AccessDeniedException.class, () -> service.update(t.getId(), clear, email(otherId)));
        assertThrows(AccessDeniedException.class, () -> service.update(t.getId(), clear, email(empId)));
    }

    @Test
    void theReportingManagerOwnsTheHandoverTask() {
        ExitClearanceTask t = task(ExitClearanceService.LINE_MANAGER, false);
        service.update(t.getId(), new ClearanceUpdateRequest("CLEARED", "Handed over", null), email(mgrId));
        assertEquals(ExitClearanceTask.CLEARED, t.getStatus());
    }

    // ---------------------------------------------------------------- overdue reminders

    @Test
    void overdueTasks_areRemindedOncePerDay() {
        ExitClearanceTask overdue = task("HR", false);
        overdue.setDueDate(today.minusDays(2));
        ExitClearanceTask reminded = task("HR", false);
        reminded.setDueDate(today.minusDays(2));
        reminded.setLastRemindedOn(today);
        when(taskRepository.findByStatusInAndDueDateBefore(anyCollection(), eq(today))).thenReturn(List.of(overdue, reminded));
        assertEquals(1, service.remindOverdue(today));
        assertEquals(today, overdue.getLastRemindedOn());
        verify(notificationService).send(eq(hrId), eq("EXIT_CLEARANCE_OVERDUE"), any(), any(), any());
    }

    // ---------------------------------------------------------------- assets (US-E09)

    private ExitAssetReturn pendingAsset(long assetId) {
        ExitAssetReturn r = ExitAssetReturn.builder().id(UUID.randomUUID()).caseId(exit.getId()).assetId(assetId).build();
        lenient().when(assetReturnRepository.findById(r.getId())).thenReturn(Optional.of(r));
        lenient().when(assetReturnRepository.findByCaseIdOrderByUpdatedAtAsc(exit.getId())).thenReturn(List.of(r));
        lenient().when(assetRepository.findById(assetId)).thenReturn(Optional.of(Asset.builder().id(assetId).assetTag("LAP-" + assetId).status("ASSIGNED").build()));
        lenient().when(assetRepository.findAllById(any())).thenReturn(List.of());
        lenient().when(assignmentRepository.findByAssetIdAndEffectiveToIsNull(assetId))
                .thenReturn(Optional.of(AssetAssignment.builder().id(1L).assetId(assetId).employeeUserId(empId).build()));
        return r;
    }

    @Test
    void returnedAsset_isUnassignedAndBecomesAvailable() {
        ExitAssetReturn r = pendingAsset(7);
        service.markAsset(r.getId(), new AssetReturnRequest("RETURNED", "GOOD", null, null, null), email(itId));
        assertEquals(ExitAssetReturn.RETURNED, r.getStatus());
        ArgumentCaptor<Asset> asset = ArgumentCaptor.forClass(Asset.class);
        verify(assetRepository).save(asset.capture());
        assertEquals("AVAILABLE", asset.getValue().getStatus());
        ArgumentCaptor<AssetAssignment> assignment = ArgumentCaptor.forClass(AssetAssignment.class);
        verify(assignmentRepository).save(assignment.capture());
        assertNotNull(assignment.getValue().getEffectiveTo());
        verify(lineRepository, never()).save(any());
    }

    @Test
    void lostOrDamagedAsset_needsARecoveryAmountThatBecomesAFnfDeduction() {
        ExitAssetReturn r = pendingAsset(8);
        assertThrows(IllegalArgumentException.class, () -> service.markAsset(r.getId(),
                new AssetReturnRequest("LOST", null, null, null, "Lost in transit"), email(itId)));
        service.markAsset(r.getId(), new AssetReturnRequest("LOST", null, null, new BigDecimal("40000"), "Lost in transit"), email(itId));
        ArgumentCaptor<ExitSettlementLine> line = ArgumentCaptor.forClass(ExitSettlementLine.class);
        verify(lineRepository).save(line.capture());
        assertEquals(ExitSettlementLine.ASSET_RECOVERY, line.getValue().getLineType());
        assertEquals(0, new BigDecimal("40000").compareTo(line.getValue().getAmount()));
    }

    @Test
    void itAdminTask_cannotBeClearedWhileAnAssetIsPending() {
        ExitClearanceTask t = task("IT", true);
        when(assignmentRepository.findByEmployeeUserIdAndEffectiveToIsNull(empId)).thenReturn(List.of());
        when(assetReturnRepository.countByCaseIdAndStatus(exit.getId(), ExitAssetReturn.PENDING)).thenReturn(2L);
        assertThrows(IllegalStateException.class, () -> service.update(t.getId(),
                new ClearanceUpdateRequest("CLEARED", null, null), email(itId)));
        assertEquals(ExitClearanceTask.PENDING, t.getStatus());
    }

    @Test
    void assetsCanBeHandledOnlyByItAdminOrHr() {
        ExitAssetReturn r = pendingAsset(9);
        AssetReturnRequest ret = new AssetReturnRequest("RETURNED", "GOOD", null, null, null);
        assertThrows(AccessDeniedException.class, () -> service.markAsset(r.getId(), ret, email(otherId)));
    }
}
