package com.nforce.onehr.service;

import com.nforce.onehr.dto.audit.AffectedUserDto;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ApprovalDelegation;
import com.nforce.onehr.entity.ExpenseClaim;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.PenalizationPolicyVersion;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AttendanceRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ApprovalDelegationRepository;
import com.nforce.onehr.repository.ExpenseClaimRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveCarryForwardTransferRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveYearEndRunLineRepository;
import com.nforce.onehr.repository.PenalizationPolicyVersionRepository;
import com.nforce.onehr.repository.RegularizationRequestRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.repository.WebClockInRequestRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditTargetResolverTest {

    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private ExpenseClaimRepository expenseClaimRepository;
    @Mock private AttendanceRepository attendanceRepository;
    @Mock private WebClockInRequestRepository webClockInRequestRepository;
    @Mock private RegularizationRequestRepository regularizationRequestRepository;
    @Mock private PenalizationPolicyVersionRepository penalizationPolicyVersionRepository;
    @Mock private PenalizationPolicyService penalizationPolicyService;
    @Mock private LeaveBalanceRepository leaveBalanceRepository;
    @Mock private LeaveCarryForwardTransferRepository leaveCarryForwardTransferRepository;
    @Mock private LeaveYearEndRunLineRepository leaveYearEndRunLineRepository;
    @Mock private ApprovalDelegationRepository approvalDelegationRepository;
    @Mock private com.nforce.onehr.repository.AttendancePenaltyDisputeRepository penaltyDisputeRepository;

    @InjectMocks private AuditTargetResolver resolver;

    @Test
    void resolve_targetIdNull_returnsDash() {
        assertEquals("—", resolver.resolve("EMPLOYEE_UPDATED", null));
    }

    @Test
    void resolve_employeeAction_resolvesEmployeeName() {
        UUID targetId = UUID.randomUUID();
        when(employeeRepository.findById(targetId)).thenReturn(Optional.of(
                Employee.builder().userId(targetId).fullName("Vikram Rao").build()));

        assertEquals("Vikram Rao", resolver.resolve("EMPLOYEE_UPDATED", targetId));
    }

    @Test
    void resolve_leaveRequestAction_resolvesOwningEmployeeName() {
        UUID targetId = UUID.randomUUID();
        UUID employeeId = UUID.randomUUID();
        when(leaveRequestRepository.findById(targetId)).thenReturn(Optional.of(
                LeaveRequest.builder().id(targetId).employeeUserId(employeeId).build()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(
                Employee.builder().userId(employeeId).fullName("Neha Joshi").build()));

        assertEquals("Neha Joshi", resolver.resolve("LEAVE_REQUEST_APPROVED", targetId));
    }

    @Test
    void resolve_expenseAction_resolvesOwningEmployeeName() {
        UUID targetId = UUID.randomUUID();
        UUID employeeId = UUID.randomUUID();
        when(expenseClaimRepository.findById(targetId)).thenReturn(Optional.of(
                ExpenseClaim.builder().id(targetId).employeeUserId(employeeId).build()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(
                Employee.builder().userId(employeeId).fullName("Arjun Mehta").build()));

        assertEquals("Arjun Mehta", resolver.resolve("EXPENSE_FINAL_APPROVED", targetId));
    }

    @Test
    void resolve_assetAssignedAction_resolvesRecipientDirectly() {
        // AssetService passes the recipient employee's own id as target_id (Asset/AssetAssignment
        // use Long primary keys that can't fit AuditService.log's UUID target slot) — target_id
        // IS the affected employee's id directly here, same convention as EMPLOYEE_*/USER_*.
        UUID targetId = UUID.randomUUID();
        when(employeeRepository.findById(targetId)).thenReturn(Optional.empty());
        when(userRepository.findById(targetId)).thenReturn(Optional.of(
                User.builder().id(targetId).email("priya.nair@nforceone.com").build()));

        assertEquals("priya.nair@nforceone.com", resolver.resolve("ASSET_ASSIGNED", targetId));
    }

    @Test
    void resolve_assetCreatedAction_fallsBackToActor_noDistinctAffectedEmployee() {
        // ASSET_CREATED has no distinct affected employee — falls back to resolving target_id
        // (the actor's own id at that call site) directly, which is the correct/intended fallback.
        UUID actorAsTargetId = UUID.randomUUID();
        when(employeeRepository.findById(actorAsTargetId)).thenReturn(Optional.of(
                Employee.builder().userId(actorAsTargetId).fullName("Priya Nair").build()));

        assertEquals("Priya Nair", resolver.resolve("ASSET_CREATED", actorAsTargetId));
    }

    @Test
    void resolve_regularizationApprovedAction_resolvesEmployeeDirectlyWithoutRequestLookup() {
        // RegularizationService.approve/reject pass the affected employee's own id as target_id
        // (not the RegularizationRequest.id) — must resolve directly, no repository lookup.
        UUID employeeId = UUID.randomUUID();
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(
                Employee.builder().userId(employeeId).fullName("Karan Shah").build()));

        assertEquals("Karan Shah", resolver.resolve("REGULARIZATION_APPROVED", employeeId));
        verifyNoInteractions(regularizationRequestRepository);
    }

    @Test
    void resolve_webClockInApprovedAction_resolvesEmployeeDirectlyWithoutRequestLookup() {
        UUID employeeId = UUID.randomUUID();
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(
                Employee.builder().userId(employeeId).fullName("Divya Iyer").build()));

        assertEquals("Divya Iyer", resolver.resolve("WEB_CLOCK_IN_APPROVED", employeeId));
        verifyNoInteractions(webClockInRequestRepository);
    }

    @Test
    void resolveEmployeeCode_leaveRequestAction_returnsAffectedEmployeesCode() {
        UUID targetId = UUID.randomUUID();
        UUID employeeId = UUID.randomUUID();
        when(leaveRequestRepository.findById(targetId)).thenReturn(Optional.of(
                LeaveRequest.builder().id(targetId).employeeUserId(employeeId).build()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(
                Employee.builder().userId(employeeId).employeeCode("NF-00042").build()));

        assertEquals("NF-00042", resolver.resolveEmployeeCode("LEAVE_REQUEST_APPROVED", targetId));
    }

    @Test
    void resolveEmployeeCode_targetIdNull_returnsEmptyString() {
        assertEquals("", resolver.resolveEmployeeCode("EMPLOYEE_UPDATED", null));
    }

    @Test
    void resolveEmployeeCode_noEmployeeRecord_returnsEmptyStringNeverUuid() {
        UUID targetId = UUID.randomUUID();
        when(employeeRepository.findById(targetId)).thenReturn(Optional.empty());

        String code = resolver.resolveEmployeeCode("ASSET_CREATED", targetId);

        assertEquals("", code);
    }

    @Test
    void resolve_unresolvableTarget_neverShowsADatabaseId() {
        UUID targetId = UUID.randomUUID();
        when(employeeRepository.findById(targetId)).thenReturn(Optional.empty());
        when(userRepository.findById(targetId)).thenReturn(Optional.empty());

        String label = resolver.resolve("LOGIN_FAILED", targetId);

        assertEquals("—", label);
    }

    @Test
    void resolve_repositoryThrows_returnsADashWithoutPropagating() {
        UUID targetId = UUID.randomUUID();
        when(leaveRequestRepository.findById(targetId)).thenThrow(new RuntimeException("db down"));

        String label = resolver.resolve("LEAVE_REQUEST_APPROVED", targetId);

        assertEquals("—", label);
    }

    // ── PENALIZATION_POLICY_CREATED/UPDATED: target_id is a version id standing in for every
    // employee governed by that policy, not one person (see AuditTargetResolver#isMultiEmployeeAction) ──

    @Test
    void resolve_penalizationPolicyUpdated_returnsAffectedEmployeeCountLabel() {
        UUID versionId = UUID.randomUUID();
        UUID policyId = UUID.randomUUID();
        when(penalizationPolicyVersionRepository.findById(versionId)).thenReturn(Optional.of(
                PenalizationPolicyVersion.builder().id(versionId).policyId(policyId).build()));
        when(penalizationPolicyService.resolveAffectedEmployees(policyId)).thenReturn(List.of(
                Employee.builder().userId(UUID.randomUUID()).fullName("Ravi Kumar").build(),
                Employee.builder().userId(UUID.randomUUID()).fullName("Sita Rao").build()));

        assertEquals("2 employees", resolver.resolve("PENALIZATION_POLICY_UPDATED", versionId));
    }

    @Test
    void resolve_penalizationPolicyUpdated_singleAffectedEmployee_usesSingularLabel() {
        UUID versionId = UUID.randomUUID();
        UUID policyId = UUID.randomUUID();
        when(penalizationPolicyVersionRepository.findById(versionId)).thenReturn(Optional.of(
                PenalizationPolicyVersion.builder().id(versionId).policyId(policyId).build()));
        when(penalizationPolicyService.resolveAffectedEmployees(policyId)).thenReturn(List.of(
                Employee.builder().userId(UUID.randomUUID()).fullName("Ravi Kumar").build()));

        assertEquals("1 employee", resolver.resolve("PENALIZATION_POLICY_UPDATED", versionId));
    }

    @Test
    void resolveAffectedUsers_penalizationPolicyCreated_returnsAlphabeticallySortedList() {
        UUID versionId = UUID.randomUUID();
        UUID policyId = UUID.randomUUID();
        UUID zId = UUID.randomUUID();
        UUID aId = UUID.randomUUID();
        when(penalizationPolicyVersionRepository.findById(versionId)).thenReturn(Optional.of(
                PenalizationPolicyVersion.builder().id(versionId).policyId(policyId).build()));
        when(penalizationPolicyService.resolveAffectedEmployees(policyId)).thenReturn(List.of(
                Employee.builder().userId(zId).fullName("Zoya Khan").build(),
                Employee.builder().userId(aId).fullName("Aman Gupta").build()));

        List<AffectedUserDto> affected = resolver.resolveAffectedUsers("PENALIZATION_POLICY_CREATED", versionId);

        assertEquals(List.of(aId, zId), affected.stream().map(AffectedUserDto::getUserId).toList());
    }

    @Test
    void resolveAffectedUsers_versionNotFound_returnsEmptyListWithoutThrowing() {
        UUID versionId = UUID.randomUUID();
        when(penalizationPolicyVersionRepository.findById(versionId)).thenReturn(Optional.empty());

        assertTrue(resolver.resolveAffectedUsers("PENALIZATION_POLICY_UPDATED", versionId).isEmpty());
    }

    @Test
    void resolveAffectedUsers_singleEmployeeAction_returnsEmptyList() {
        // Only the two multi-employee actions populate this list — every other action's single
        // "Affected User" is already fully covered by resolve()'s targetLabel.
        assertTrue(resolver.resolveAffectedUsers("EMPLOYEE_UPDATED", UUID.randomUUID()).isEmpty());
        verifyNoInteractions(penalizationPolicyVersionRepository, penalizationPolicyService);
    }

    // ── Leave actions whose target_id is a balance / request / setting rather than the employee ──

    @Test
    void resolve_leaveBalanceAdjusted_resolvesTheBalancesEmployee() {
        UUID balanceId = UUID.randomUUID();
        UUID employeeId = UUID.randomUUID();
        when(leaveBalanceRepository.findById(balanceId)).thenReturn(Optional.of(
                LeaveBalance.builder().id(balanceId).employeeUserId(employeeId).build()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(
                Employee.builder().userId(employeeId).fullName("Neha Joshi").employeeCode("NF-00042").build()));

        assertEquals("Neha Joshi", resolver.resolve("LEAVE_BALANCE_ADJUSTED", balanceId));
        assertEquals("NF-00042", resolver.resolveEmployeeCode("LEAVE_BALANCE_ADJUSTED", balanceId));
    }

    @Test
    void resolve_leaveCancellation_resolvesTheRequestsEmployee() {
        UUID requestId = UUID.randomUUID();
        UUID employeeId = UUID.randomUUID();
        when(leaveRequestRepository.findById(requestId)).thenReturn(Optional.of(
                LeaveRequest.builder().id(requestId).employeeUserId(employeeId).build()));
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(
                Employee.builder().userId(employeeId).fullName("Karan Shah").build()));

        assertEquals("Karan Shah", resolver.resolve("LEAVE_CANCELLATION_APPROVED", requestId));
    }

    @Test
    void resolve_approvalDelegation_resolvesTheDelegator() {
        UUID delegationId = UUID.randomUUID();
        UUID delegatorId = UUID.randomUUID();
        when(approvalDelegationRepository.findById(delegationId)).thenReturn(Optional.of(
                ApprovalDelegation.builder().id(delegationId).delegatorUserId(delegatorId).build()));
        when(employeeRepository.findById(delegatorId)).thenReturn(Optional.of(
                Employee.builder().userId(delegatorId).fullName("Ravi Kumar").build()));

        assertEquals("Ravi Kumar", resolver.resolve("APPROVAL_DELEGATION_CREATED", delegationId));
    }

    @Test
    void resolve_leaveConfigurationActions_haveNoAffectedUser_neverARawId() {
        UUID settingId = UUID.randomUUID();
        for (String action : List.of("LEAVE_TYPE_CREATED", "LEAVE_PLAN_UPDATED", "LEAVE_PLAN_ALLOCATION_BULK_ASSIGNED",
                "LEAVE_YEAR_END_RUN_CONFIRMED", "OPTIONAL_HOLIDAY_SETTINGS_UPDATED")) {
            assertEquals("—", resolver.resolve(action, settingId), action);
            assertEquals("", resolver.resolveEmployeeCode(action, settingId), action);
        }
        verifyNoInteractions(employeeRepository, userRepository);
    }

    @Test
    void affectedUsers_leavePlanChange_listsTheRecordedEmployeesByName_withTheirEmployeeNumbers() {
        UUID zoya = UUID.randomUUID(), aman = UUID.randomUUID(), gone = UUID.randomUUID();
        when(employeeRepository.findAllById(List.of(zoya, aman, gone))).thenReturn(List.of(
                Employee.builder().userId(zoya).fullName("Zoya Khan").employeeCode("NF-00002").build(),
                Employee.builder().userId(aman).fullName("aman Gupta").employeeCode("NF-00001").build()));
        String after = "{\"plan\":\"Full-time\",\"affectedEmployeeIds\":[\"" + zoya + "\",\"" + aman + "\",\"" + gone + "\",\"" + zoya + "\"]}";

        List<AffectedUserDto> affected = resolver.affectedUsers("LEAVE_PLAN_VERSION_SAVED", UUID.randomUUID(), after);

        assertEquals(List.of(aman, zoya, gone), affected.stream().map(AffectedUserDto::getUserId).toList());
        assertEquals("NF-00001", affected.get(0).getEmployeeCode());
        assertNull(affected.get(2).getFullName()); // no longer an employee record: still counted
        assertEquals("3 employees", AuditTargetResolver.countLabel(affected.size()));
    }

    @Test
    void affectedUsers_bulkPlanAssign_usesTheEmployeesItSucceededFor() {
        UUID a = UUID.randomUUID();
        when(employeeRepository.findAllById(List.of(a))).thenReturn(List.of(
                Employee.builder().userId(a).fullName("Divya Iyer").employeeCode("NF-00007").build()));
        String after = "{\"employeeCount\":1,\"succeededEmployeeIds\":[\"" + a + "\"],\"failed\":[]}";

        assertEquals(1, resolver.affectedUsers("LEAVE_PLAN_ALLOCATION_BULK_ASSIGNED", UUID.randomUUID(), after).size());
        assertEquals("1 employee", AuditTargetResolver.countLabel(1));
    }

    @Test
    void affectedUsers_leavePlanChangeLoggedBeforeEmployeesWereRecorded_isNull_andOtherActionsToo() {
        assertNull(resolver.affectedUsers("LEAVE_PLAN_UPDATED", UUID.randomUUID(), "{\"name\":\"Full-time\"}"));
        assertNull(resolver.affectedUsers("LEAVE_PLAN_UPDATED", UUID.randomUUID(), null));
        assertNull(resolver.affectedUsers("LEAVE_TYPE_UPDATED", UUID.randomUUID(), "{\"affectedEmployeeIds\":[]}"));
        assertNull(resolver.affectedUsers("EMPLOYEE_UPDATED", UUID.randomUUID(), null));
        verifyNoInteractions(employeeRepository);
    }

    @Test
    void affectedUsers_noEmployeesOnThePlan_isAnEmptyList() {
        assertEquals(List.of(), resolver.affectedUsers("LEAVE_PLAN_STATUS_CHANGED", UUID.randomUUID(), "{\"affectedEmployeeIds\":[]}"));
    }

    @Test
    void withoutRecordedIds_dropsTheIdListsOnly() {
        String stripped = AuditTargetResolver.withoutRecordedIds(
                "{\"plan\":\"Full-time\",\"version\":2,\"affectedEmployeeIds\":[\"x\"],\"succeededEmployeeIds\":[\"y\"]}");
        assertEquals("{\"plan\":\"Full-time\",\"version\":2}", stripped);
        assertEquals("{\"plan\":\"Full-time\"}", AuditTargetResolver.withoutRecordedIds("{\"plan\":\"Full-time\"}"));
        assertNull(AuditTargetResolver.withoutRecordedIds(null));
    }

    @Test
    void resolve_leavePlanAllocationAssigned_stillResolvesTheEmployeeDirectly() {
        UUID employeeId = UUID.randomUUID();
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(
                Employee.builder().userId(employeeId).fullName("Divya Iyer").build()));

        assertEquals("Divya Iyer", resolver.resolve("LEAVE_PLAN_ALLOCATION_ASSIGNED", employeeId));
    }

    @Test
    void resolve_penaltyDispute_showsTheEmployeeWhoRaisedIt() {
        UUID disputeId = UUID.randomUUID();
        UUID employeeId = UUID.randomUUID();
        when(penaltyDisputeRepository.findById(disputeId)).thenReturn(Optional.of(
                com.nforce.onehr.entity.AttendancePenaltyDispute.builder().id(disputeId).employeeUserId(employeeId).build()));
        Employee e = new Employee(); e.setFullName("Neha Joshi"); e.setEmployeeCode("NF-00012");
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(e));

        assertEquals("Neha Joshi", resolver.resolve("ATTENDANCE_PENALTY_DISPUTE_RAISED", disputeId));
        assertEquals("NF-00012", resolver.resolveEmployeeCode("ATTENDANCE_PENALTY_DISPUTE_RAISED", disputeId));
    }

    @Test
    void resolve_hybridRosterSettings_haveNoAffectedUser() {
        for (String action : new String[]{"WFH_ANCHOR_RULE_SAVED", "WFH_ANCHOR_RULE_REMOVED", "WFH_BLACKOUT_CREATED", "WFH_BLACKOUT_UPDATED", "WFH_BLACKOUT_REMOVED"}) {
            assertEquals("—", resolver.resolve(action, UUID.randomUUID()), action);
        }
    }
}
