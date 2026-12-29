package com.nforce.onehr.service;

import com.nforce.onehr.dto.ApprovalItemDto;
import com.nforce.onehr.dto.LeaveRequestResponse;
import com.nforce.onehr.dto.asset.AssetRequestResponse;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.TreeMap;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Which module queues the Approval Center fetches for a caller: by APPROVE permission per module
 * (the old Manager/HR/Super Admin gate for system roles), so a custom role sees exactly the
 * modules it was granted (assets via V242's assets:APPROVE). FAQs & Guides follow the author's manager
 * chain but, like every other queue, need the permission (hr_help_content:APPROVE:TEAM, V271) — no role code.
 */
@ExtendWith(MockitoExtension.class)
class ApprovalCenterServiceTest {

    private static final String EMAIL = "actor@test.com";

    @Mock private LeaveService leaveService;
    @Mock private LeaveCancellationService leaveCancellationService;
    @Mock private RegularizationService regularizationService;
    @Mock private ExpenseService expenseService;
    @Mock private AssetService assetService;
    @Mock private AttendanceRequestService attendanceRequestService;
    @Mock private OvertimeRequestService overtimeRequestService;
    @Mock private CompOffPolicyService compOffPolicyService;
    @Mock private CompOffService compOffService;
    @Mock private HelpContentService helpContentService;
    @Mock private ProfileChangeRequestService profileChangeRequestService;
    @Mock private UserRepository userRepo;
    @Spy private EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService(Map.of(
            "CUSTOM_OVERTIME", Map.of("overtime:APPROVE", "TEAM"),
            "CUSTOM_EXPENSE_TEAM", Map.of("expenses:APPROVE", "TEAM"),
            "CUSTOM_EXPENSE_ALL", Map.of("expenses:APPROVE", "ALL"),
            "CUSTOM_NOTHING", Map.of("leave:VIEW", "ALL"),
            "CUSTOM_ASSET_TEAM", Map.of("assets:APPROVE", "TEAM"),
            "CUSTOM_CONTENT_TEAM", Map.of("hr_help_content:APPROVE", "TEAM"),
            "CUSTOM_PROFILE_APPROVER", Map.of("employee_sensitive:APPROVE", "ALL")));

    @InjectMocks private ApprovalCenterService service;

    @org.junit.jupiter.api.BeforeEach
    void policyDefaults() {
        lenient().when(compOffPolicyService.compOffEnabled()).thenReturn(true);
        lenient().when(compOffPolicyService.overtimeEnabled()).thenReturn(true);
    }

    private void actorWith(String... codes) {
        int[] customId = {100};
        User actor = User.builder().id(UUID.randomUUID()).email(EMAIL).roles(Arrays.stream(codes)
                .map(c -> c.startsWith("CUSTOM_")
                        ? Role.builder().id(customId[0]++).code(c).displayName(c).build()
                        : SeedMatrix.role(c))
                .collect(Collectors.toSet())).build();
        when(userRepo.findByEmail(EMAIL)).thenReturn(Optional.of(actor));
    }

    private void verifyModuleQueues(boolean leave, boolean regularization, boolean wfh, boolean overtime) {
        verify(leaveService, times(leave ? 1 : 0)).listPendingApprovals(EMAIL);
        verify(regularizationService, times(regularization ? 1 : 0)).listPendingForApprover(EMAIL);
        verify(attendanceRequestService, times(wfh ? 1 : 0)).listPendingForApprover(EMAIL);
        verify(overtimeRequestService, times(overtime ? 1 : 0)).listPendingForApprover(EMAIL);
    }

    @Test
    void compOffLeave_isHiddenWhenCompOffIsOff_andOvertimeQueueWhenOvertimeIsOff() {
        actorWith("EMPLOYEE", "MANAGER");
        when(compOffPolicyService.compOffEnabled()).thenReturn(false);
        when(compOffPolicyService.overtimeEnabled()).thenReturn(false);
        when(leaveService.listPendingApprovals(EMAIL)).thenReturn(List.of(
                LeaveRequestResponse.builder().id(UUID.randomUUID()).employeeUserId(UUID.randomUUID()).employeeName("Emp")
                        .leaveTypeCode("COMP_OFF").leaveTypeName("Comp-Off").startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2026, 12, 1)).totalDays(BigDecimal.ONE).build(),
                LeaveRequestResponse.builder().id(UUID.randomUUID()).employeeUserId(UUID.randomUUID()).employeeName("Emp")
                        .leaveTypeCode("PAID").leaveTypeName("Paid Leave").startDate(LocalDate.of(2026, 12, 2)).endDate(LocalDate.of(2026, 12, 2)).totalDays(BigDecimal.ONE).build()));

        List<ApprovalItemDto> items = service.pendingApprovals(EMAIL);

        assertEquals(List.of("Paid Leave"), items.stream().map(ApprovalItemDto::getLeaveTypeName).toList());
        verify(overtimeRequestService, never()).listPendingForApprover(EMAIL);
    }

    @Test
    void compOffCredits_areInTheQueueOfWhoeverMayApproveLeave_whileCompOffIsOn() {
        actorWith("EMPLOYEE", "MANAGER");
        UUID credit = UUID.randomUUID();
        when(compOffService.pendingApprovals(EMAIL)).thenReturn(List.of(new com.nforce.onehr.dto.compoff.CompOffDtos.CreditDto(
                credit, UUID.randomUUID(), "E1", "Asha", null, "EARNED", LocalDate.of(2026, 12, 5), new BigDecimal("1.5"), BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("1.5"), "PENDING_APPROVAL", LocalDate.of(2026, 12, 7), null, "Worked", null)));

        ApprovalItemDto item = service.pendingApprovals(EMAIL).get(0);

        assertEquals("COMP_OFF_CREDIT", item.getRequestType());
        assertEquals(credit.toString(), item.getId());
        assertEquals(new BigDecimal("1.5"), item.getCompOffDays());

        when(compOffPolicyService.compOffEnabled()).thenReturn(false);
        assertTrue(service.pendingApprovals(EMAIL).isEmpty());
    }

    @Test
    void compOffCredits_areNeverReadWithoutLeaveApproval() {
        actorWith("CUSTOM_NOTHING");
        service.pendingApprovals(EMAIL);
        verifyNoInteractions(compOffService);
    }

    @Test
    void leaveItem_carriesThePerYearDaysActuallyCharged_soTheScreenNeverRecomputesThemFromTheDateRange() {
        actorWith("EMPLOYEE", "MANAGER");
        when(leaveService.listPendingApprovals(EMAIL)).thenReturn(List.of(LeaveRequestResponse.builder()
                .id(UUID.randomUUID()).employeeUserId(UUID.randomUUID()).employeeName("Emp")
                .leaveTypeName("Paid Leave").startDate(LocalDate.of(2026, 12, 24)).endDate(LocalDate.of(2027, 1, 2))
                .totalDays(new BigDecimal("7"))
                .daysByYear(new TreeMap<>(Map.of(2026, new BigDecimal("6"), 2027, BigDecimal.ONE))).build(),
                LeaveRequestResponse.builder().id(UUID.randomUUID()).employeeUserId(UUID.randomUUID()).employeeName("Emp")
                        .leaveTypeName("Paid Leave").startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2026, 12, 3))
                        .totalDays(new BigDecimal("3")).build()));

        List<ApprovalItemDto> leave = service.pendingApprovals(EMAIL).stream()
                .filter(i -> "LEAVE".equals(i.getRequestType())).toList();

        assertEquals(2, leave.size());
        assertEquals(Map.of(2026, new BigDecimal("6"), 2027, BigDecimal.ONE), leave.get(0).getLeaveDaysByYear());
        assertNull(leave.get(1).getLeaveDaysByYear(), "a single-year request has no breakdown");
    }

    @Test
    void employee_getsNothing() {
        actorWith("EMPLOYEE");

        assertTrue(service.pendingApprovals(EMAIL).isEmpty());
        verifyModuleQueues(false, false, false, false);
        verifyNoInteractions(expenseService, assetService, helpContentService);
    }

    @Test
    void helpContentQueue_isPermissionDriven_customTeamApproverYes_rolesOnlyNo_noRoleCodeInvolved() {
        actorWith("CUSTOM_CONTENT_TEAM");
        service.pendingApprovals(EMAIL);
        verify(helpContentService).listPendingApprovalsForApprover(EMAIL);

        clearInvocations(helpContentService);
        actorWith("CUSTOM_NOTHING");
        service.pendingApprovals(EMAIL);
        verifyNoInteractions(helpContentService);
    }

    @Test
    void manager_getsEveryQueue_expenseAtManagerStage() {
        actorWith("EMPLOYEE", "MANAGER");

        service.pendingApprovals(EMAIL);

        verifyModuleQueues(true, true, true, true);
        verify(expenseService).pendingForManager(EMAIL);
        verify(expenseService, never()).pendingForFinalApprover(any());
        verify(assetService).listPendingForApprover(EMAIL);
        verify(helpContentService).listPendingApprovalsForApprover(EMAIL);
    }

    @Test
    void hrAdminAndSuperAdmin_getEveryQueue_expenseAtBothStages_assetsPendingOnly() {
        for (String code : List.of("HR_ADMIN", "SUPER_ADMIN")) {
            clearInvocations(leaveService, regularizationService, expenseService, assetService,
                    attendanceRequestService, overtimeRequestService, helpContentService);
            actorWith("EMPLOYEE", code);
            when(assetService.listPendingForApprover(EMAIL)).thenReturn(List.of(asset(1L, "PENDING"), asset(2L, "APPROVED")));

            List<String> ids = service.pendingApprovals(EMAIL).stream().map(i -> i.getId()).toList();

            assertEquals(List.of("1"), ids, code);
            verifyModuleQueues(true, true, true, true);
            verify(expenseService).pendingForFinalApprover(EMAIL);
            verify(expenseService, never()).pendingForManager(any());
            verify(helpContentService).listPendingApprovalsForApprover(EMAIL);
        }
    }

    @Test
    void profileChangeQueue_followsEmployeeSensitiveApprove_andNothingElse() {
        actorWith("CUSTOM_PROFILE_APPROVER");
        when(profileChangeRequestService.listPending(EMAIL)).thenReturn(List.of(
                com.nforce.onehr.dto.ProfileChangeRequestResponse.builder().id(UUID.randomUUID())
                        .employeeUserId(UUID.randomUUID()).employeeName("Pat").fields(List.of()).build()));

        List<com.nforce.onehr.dto.ApprovalItemDto> items = service.pendingApprovals(EMAIL);

        assertEquals(1, items.size());
        assertEquals("PROFILE_CHANGE", items.get(0).getRequestType());
        verifyModuleQueues(false, false, false, false);
    }

    @Test
    void withoutEmployeeSensitiveApprove_theProfileChangeQueueIsNeverQueried() {
        actorWith("EMPLOYEE", "MANAGER");

        service.pendingApprovals(EMAIL);

        verify(profileChangeRequestService, never()).listPending(any());
    }

    @Test
    void managerWhoIsAlsoHrAdmin_getsPendingAssetsOnly_likeAnyHrAdmin() {
        actorWith("EMPLOYEE", "MANAGER", "HR_ADMIN");
        when(assetService.listPendingForApprover(EMAIL)).thenReturn(List.of(asset(1L, "PENDING"), asset(2L, "APPROVED")));

        assertEquals(1, service.pendingApprovals(EMAIL).size());
        verify(assetService, times(1)).listPendingForApprover(EMAIL);
        verify(expenseService).pendingForFinalApprover(EMAIL);
        verify(expenseService, never()).pendingForManager(any());
    }

    @Test
    void customRole_getsOnlyTheQueuesItWasGranted() {
        actorWith("EMPLOYEE", "CUSTOM_OVERTIME");

        service.pendingApprovals(EMAIL);

        verifyModuleQueues(false, false, false, true);
        // Holding a custom role means it's asked whether that role is a Workflow Studio expense stage.
        verify(expenseService).hasFinalApproverQueue(EMAIL);
        verifyNoMoreInteractions(expenseService);
        verifyNoInteractions(assetService, helpContentService);
    }

    @Test
    void customRoleNamedAsAnExpenseStage_getsThatStagesQueue() {
        actorWith("EMPLOYEE", "CUSTOM_NOTHING");
        when(expenseService.hasFinalApproverQueue(EMAIL)).thenReturn(true);

        service.pendingApprovals(EMAIL);

        verify(expenseService).pendingForFinalApprover(EMAIL);
        verify(expenseService, never()).pendingForManager(any());
    }

    @Test
    void customRole_withTeamAssetApproval_getsItsReportsAssetRequests() {
        actorWith("EMPLOYEE", "CUSTOM_ASSET_TEAM");
        when(assetService.listPendingForApprover(EMAIL)).thenReturn(List.of(asset(1L, "PENDING")));

        assertEquals(1, service.pendingApprovals(EMAIL).size());
        verify(assetService).listPendingForApprover(EMAIL);
    }

    @Test
    void customRole_expenseStageFollowsScope() {
        actorWith("EMPLOYEE", "CUSTOM_EXPENSE_TEAM");
        service.pendingApprovals(EMAIL);
        verify(expenseService).pendingForManager(EMAIL);
        verify(expenseService, never()).pendingForFinalApprover(any());

        clearInvocations(expenseService);
        actorWith("EMPLOYEE", "CUSTOM_EXPENSE_ALL");
        service.pendingApprovals(EMAIL);
        verify(expenseService).pendingForFinalApprover(EMAIL);
        verify(expenseService, never()).pendingForManager(any());
    }

    @Test
    void customRoleWithoutAnyApprovePermission_getsNothing() {
        actorWith("EMPLOYEE", "CUSTOM_NOTHING");

        assertTrue(service.pendingApprovals(EMAIL).isEmpty());
        verifyModuleQueues(false, false, false, false);
        verify(expenseService).hasFinalApproverQueue(EMAIL);
        verifyNoMoreInteractions(expenseService);
        verifyNoInteractions(assetService, helpContentService);
    }

    // WFH-03: the days of one multi-day request arrive as one approval item the manager can decide day by day.
    private static com.nforce.onehr.dto.attendance.AttendanceRequestResponse wfhRow(UUID group, java.time.LocalDate date, String mode) {
        return com.nforce.onehr.dto.attendance.AttendanceRequestResponse.builder().id(UUID.randomUUID()).employeeUserId(UUID.randomUUID())
                .employeeName("Asha Rao").requestType("WFH").requestDate(date).partialDayMode(mode).wfhDayFraction(new java.math.BigDecimal("1.00"))
                .reason("Offsite").status("PENDING").requestGroupId(group).build();
    }

    @Test
    void aMultiDayWfhRequest_isOneApprovalItemListingItsDays() {
        actorWith("EMPLOYEE", "MANAGER");
        UUID group = UUID.randomUUID();
        java.time.LocalDate mon = java.time.LocalDate.of(2026, 12, 7);
        var single = com.nforce.onehr.dto.attendance.AttendanceRequestResponse.builder().id(UUID.randomUUID()).employeeUserId(UUID.randomUUID())
                .employeeName("Ravi").requestType("WFH").requestDate(mon).reason("x").status("PENDING").build();
        when(attendanceRequestService.listPendingForApprover(EMAIL)).thenReturn(new java.util.ArrayList<>(List.of(
                wfhRow(group, mon.plusDays(2), "FULL_DAY"), single, wfhRow(group, mon, "FULL_DAY"), wfhRow(group, mon.plusDays(1), "FIRST_HALF"))));

        var items = service.pendingApprovals(EMAIL).stream().filter(i -> "WFH".equals(i.getRequestType())).toList();

        assertEquals(2, items.size(), "three days of one request plus one separate single day");
        var grouped = items.stream().filter(i -> i.getWfhGroupId() != null).findFirst().orElseThrow();
        assertEquals(group.toString(), grouped.getId());
        assertEquals(List.of(mon, mon.plusDays(1), mon.plusDays(2)), grouped.getWfhDays().stream().map(d -> d.date()).toList(), "days in date order");
        assertEquals("FIRST_HALF", grouped.getWfhDays().get(1).mode());
        assertEquals(mon, grouped.getAttendanceDate());
        assertNull(items.stream().filter(i -> i.getWfhGroupId() == null).findFirst().orElseThrow().getWfhDays(), "a plain request has no day list");
    }

    @Test
    void assetRequestItem_carriesTheEmployeesRequiredByDate_notTheSubmissionDate() {
        actorWith("EMPLOYEE", "CUSTOM_ASSET_TEAM");
        java.time.LocalDate requiredBy = java.time.LocalDate.of(2020, 1, 15);
        when(assetService.listPendingForApprover(EMAIL)).thenReturn(List.of(AssetRequestResponse.builder()
                .id(1L).status("PENDING").requiredByDate(requiredBy).createdAt(Instant.now()).build()));

        assertEquals(requiredBy, service.pendingApprovals(EMAIL).get(0).getRequiredByDate());
    }

    private static AssetRequestResponse asset(Long id, String status) {
        return AssetRequestResponse.builder().id(id).status(status).createdAt(Instant.now()).build();
    }
}
