package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.LeaveCancellationService;
import com.nforce.onehr.service.LeavePayrollLocks;
import com.nforce.onehr.service.LeaveService;
import com.nforce.onehr.service.ProfileChangeRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The Approval Center recall handlers added for asset requests, bank / ID changes, FAQs & guides and leave
 * cancellations — each recalls a decision to Pending (approvals:REVERT:ALL).
 */
class ApprovalCenterRecallHandlersTest {

    private final UUID employee = UUID.randomUUID();
    private final UUID approver = UUID.randomUUID();
    private final UUID manager = UUID.randomUUID();
    private final User hr = User.builder().id(UUID.randomUUID()).email("hr@x.test").build();
    private final AuditService audit = mock(AuditService.class);
    private final EmployeeManagerHistoryRepository managers = mock(EmployeeManagerHistoryRepository.class);

    @BeforeEach
    void setUp() {
        EmployeeManagerHistory h = new EmployeeManagerHistory();
        h.setEmployeeUserId(employee);
        h.setManagerUserId(manager);
        when(managers.findByEmployeeUserIdAndEffectiveToIsNull(employee)).thenReturn(Optional.of(h));
    }

    private RevertableOperation op(String type, Object target, Map<String, ?> before, Map<String, ?> after) {
        return RevertableOperation.builder().id(UUID.randomUUID()).module("approvals").operationType(type)
                .targetType("X").targetId(String.valueOf(target)).subjectUserId(employee).actorId(approver)
                .performedAt(Instant.now()).beforeState(RevertStates.write(before)).afterState(RevertStates.write(after))
                .status(RevertableOperation.ACTIVE).version(0L).build();
    }

    private RevertContext ctx() {
        return new RevertContext(hr, "Decided on the wrong request", RevertKind.REVERT, Instant.now());
    }

    // ── Asset requests ───────────────────────────────────────────────────────────────────────────

    @Test
    void assetRequestRecall_putsTheRequestBackToPending_andTellsTheManager() {
        AssetRequestRepository repo = mock(AssetRequestRepository.class);
        AssetRequestRecallHandler handler = new AssetRequestRecallHandler(repo, managers, audit);
        AssetRequest r = new AssetRequest();
        r.setId(7L);
        r.setEmployeeUserId(employee);
        r.setStatus("PENDING");
        Map<String, Object> before = AssetRequestRecallHandler.state(r);
        r.setStatus("APPROVED");
        r.setManagerDecidedBy(approver);
        r.setManagerDecidedAt(Instant.now());
        when(repo.findById(7L)).thenReturn(Optional.of(r));
        when(repo.findLockedById(7L)).thenReturn(Optional.of(r));
        RevertableOperation op = op(AssetRequestRecallHandler.ASSET_REQUEST_DECISION, 7L, before, AssetRequestRecallHandler.state(r));

        Map<String, Object> current = RevertStates.normalize(handler.currentState(op, true));
        assertThat(RevertStates.differingFields(RevertStates.read(op.getAfterState()), current)).isEmpty();
        RevertAssessment a = handler.assess(op, RevertKind.REVERT, current);
        assertThat(a.blockers()).isEmpty();
        assertThat(a.target()).containsEntry("status", "PENDING");

        handler.revert(op, ctx());
        assertThat(r.getStatus()).isEqualTo("PENDING");
        assertThat(r.getManagerDecidedBy()).isNull();
        assertThat(r.getManagerDecidedAt()).isNull();
        verify(repo).save(r);
        assertThat(handler.recipients(op, RevertKind.REVERT)).containsExactly(employee, manager, approver);
    }

    @Test
    void assetRequestRecall_isRefusedOnceTheRequestWasFulfilled() {
        AssetRequest r = new AssetRequest();
        r.setStatus("APPROVED");
        Map<String, Object> recorded = AssetRequestRecallHandler.state(r);
        r.setStatus("FULFILLED");
        // RevertService refuses any field that differs from what the decision left.
        assertThat(RevertStates.differingFields(recorded, AssetRequestRecallHandler.state(r))).containsExactly("status");
    }

    // ── Bank / ID changes ────────────────────────────────────────────────────────────────────────

    private Employee profile(String account) {
        Employee e = new Employee();
        e.setUserId(employee);
        e.setBankAccountNumber(account);
        e.setBankName("Old Bank");
        return e;
    }

    private ProfileChangeRequest change() {
        ProfileChangeRequest r = new ProfileChangeRequest();
        r.setId(UUID.randomUUID());
        r.setEmployeeUserId(employee);
        r.setStatus("PENDING");
        r.setOldValues(new LinkedHashMap<>(Map.of("bankAccountNumber", "111122223333", "bankName", "Old Bank")));
        r.setNewValues(new LinkedHashMap<>(Map.of("bankAccountNumber", "999988887777", "bankName", "New Bank")));
        return r;
    }

    @Test
    void profileChangeState_neverHoldsARawIdentifier() {
        ProfileChangeRequest r = change();
        String json = RevertStates.write(ProfileChangeRecallHandler.state(r, profile("111122223333")));
        assertThat(json).doesNotContain("111122223333").doesNotContain("999988887777").contains("3333");
        assertThat(ProfileChangeRecallHandler.state(r, profile("111122223333"))).containsEntry("profileMatches", true);
    }

    @Test
    void profileChangeRecall_writesThePreviousDetailsBack_andNeedsTheRightToDecideThem() {
        ProfileChangeRequestRepository repo = mock(ProfileChangeRequestRepository.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        ProfileChangeRequestService service = mock(ProfileChangeRequestService.class);
        EffectivePermissionService permissions = mock(EffectivePermissionService.class);
        ProfileChangeRecallHandler handler = new ProfileChangeRecallHandler(repo, employees, service, permissions, audit);

        ProfileChangeRequest r = change();
        Employee emp = profile("111122223333");
        Map<String, Object> before = ProfileChangeRecallHandler.state(r, emp);
        // The approval: new values on the profile, request APPROVED.
        emp.setBankAccountNumber("999988887777");
        emp.setBankName("New Bank");
        r.setStatus("APPROVED");
        r.setReviewedBy(approver);
        r.setReviewedAt(LocalDateTime.now());
        when(repo.findById(r.getId())).thenReturn(Optional.of(r));
        when(employees.findById(employee)).thenReturn(Optional.of(emp));
        RevertableOperation op = op(ProfileChangeRecallHandler.PROFILE_CHANGE_DECISION, r.getId(), before, ProfileChangeRecallHandler.state(r, emp));

        assertThatThrownBy(() -> handler.authorize(op, hr)).isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining(ProfileChangeRequestService.APPROVE_AUTHORITY);
        when(permissions.hasAuthority(hr, ProfileChangeRequestService.APPROVE_AUTHORITY)).thenReturn(true);
        handler.authorize(op, hr);

        RevertAssessment a = handler.assess(op, RevertKind.REVERT, RevertStates.normalize(handler.currentState(op, false)));
        assertThat(a.blockers()).isEmpty();
        assertThat(a.target()).doesNotContainKey("profileMatches").containsEntry("status", "PENDING");

        handler.revert(op, ctx());
        assertThat(emp.getBankAccountNumber()).isEqualTo("111122223333");
        assertThat(emp.getBankName()).isEqualTo("Old Bank");
        assertThat(r.getStatus()).isEqualTo("PENDING");
        assertThat(r.getReviewedBy()).isNull();
        verify(employees).save(emp);
    }

    @Test
    void profileChangeRecall_isRefusedAfterALaterEdit_orWithANewerPendingRequest() {
        ProfileChangeRequestRepository repo = mock(ProfileChangeRequestRepository.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        ProfileChangeRequestService service = mock(ProfileChangeRequestService.class);
        ProfileChangeRecallHandler handler = new ProfileChangeRecallHandler(repo, employees, service, mock(EffectivePermissionService.class), audit);

        ProfileChangeRequest r = change();
        r.setStatus("APPROVED");
        Employee emp = profile("999988887777");
        emp.setBankName("New Bank");
        Map<String, Object> recorded = ProfileChangeRecallHandler.state(r, emp);
        // HR edited the account since, to one with the same last four digits: the masked value can't tell, the match flag does.
        emp.setBankAccountNumber("555566667777");
        assertThat(RevertStates.differingFields(recorded, ProfileChangeRecallHandler.state(r, emp))).containsExactly("profileMatches");
        emp.setBankAccountNumber("555566661234");
        assertThat(RevertStates.differingFields(recorded, ProfileChangeRecallHandler.state(r, emp)))
                .containsExactlyInAnyOrder("bankAccountNumber", "profileMatches");

        when(repo.findById(r.getId())).thenReturn(Optional.of(r));
        when(service.hasOtherPending(employee, r.getId())).thenReturn(true);
        RevertableOperation op = op(ProfileChangeRecallHandler.PROFILE_CHANGE_DECISION, r.getId(), Map.of("status", "PENDING"), recorded);
        assertThat(handler.assess(op, RevertKind.REVERT, recorded).blockers()).singleElement().asString().contains("newer bank / ID change");
    }

    // ── FAQs & guides ────────────────────────────────────────────────────────────────────────────

    @Test
    void helpContentRecall_putsTheAttemptAndTheContentBackToPendingApproval() {
        HelpContentApprovalRepository attempts = mock(HelpContentApprovalRepository.class);
        HelpContentRepository contents = mock(HelpContentRepository.class);
        HelpContentRecallHandler handler = new HelpContentRecallHandler(attempts, contents, audit);
        HelpContent c = new HelpContent();
        c.setId(UUID.randomUUID());
        c.setStatus("PENDING_APPROVAL");
        c.setRejectionReason("Earlier note");
        HelpContentApproval a = new HelpContentApproval();
        a.setId(UUID.randomUUID());
        a.setContentId(c.getId());
        a.setSubmittedBy(employee);
        a.setApproverId(manager);
        a.setStatus("PENDING");
        Map<String, Object> before = HelpContentRecallHandler.state(a, c);
        a.setStatus("REJECTED");
        a.setDecidedAt(Instant.now());
        a.setRejectionReason("Wrong category");
        c.setStatus("DRAFT");
        c.setRejectionReason("Wrong category");
        when(attempts.findById(a.getId())).thenReturn(Optional.of(a));
        when(contents.findById(c.getId())).thenReturn(Optional.of(c));
        when(attempts.findByContentIdAndStatus(c.getId(), "PENDING")).thenReturn(Optional.empty());
        RevertableOperation op = op(HelpContentRecallHandler.HELP_CONTENT_DECISION, a.getId(), before, HelpContentRecallHandler.state(a, c));

        assertThat(handler.assess(op, RevertKind.REVERT, handler.currentState(op, false)).blockers()).isEmpty();
        handler.revert(op, ctx());

        assertThat(a.getStatus()).isEqualTo("PENDING");
        assertThat(a.getDecidedAt()).isNull();
        assertThat(a.getRejectionReason()).isNull();
        assertThat(c.getStatus()).isEqualTo("PENDING_APPROVAL");
        assertThat(c.getRejectionReason()).isEqualTo("Earlier note");
        assertThat(handler.recipients(op, RevertKind.REVERT)).containsExactly(employee, approver, manager);
    }

    @Test
    void helpContentRecall_isRefusedWhenTheContentWasSubmittedAgain() {
        HelpContentApprovalRepository attempts = mock(HelpContentApprovalRepository.class);
        HelpContentRecallHandler handler = new HelpContentRecallHandler(attempts, mock(HelpContentRepository.class), audit);
        HelpContentApproval a = new HelpContentApproval();
        a.setId(UUID.randomUUID());
        a.setContentId(UUID.randomUUID());
        HelpContentApproval newer = new HelpContentApproval();
        newer.setId(UUID.randomUUID());
        when(attempts.findById(a.getId())).thenReturn(Optional.of(a));
        when(attempts.findByContentIdAndStatus(a.getContentId(), "PENDING")).thenReturn(Optional.of(newer));
        RevertableOperation op = op(HelpContentRecallHandler.HELP_CONTENT_DECISION, a.getId(), Map.of(), Map.of());
        assertThat(handler.assess(op, RevertKind.REVERT, Map.of()).blockers()).singleElement().asString().contains("submitted for approval again");
    }

    // ── Leave cancellations ──────────────────────────────────────────────────────────────────────

    private final LeaveCancellationRepository cancellations = mock(LeaveCancellationRepository.class);
    private final LeaveRequestRepository leaves = mock(LeaveRequestRepository.class);
    private final LeaveCancellationService cancellationService = mock(LeaveCancellationService.class);
    private final LeaveService leaveService = mock(LeaveService.class);
    private final LeavePayrollLocks locks = mock(LeavePayrollLocks.class);
    private final LeaveCancellationRecallHandler cancellationHandler =
            new LeaveCancellationRecallHandler(cancellations, leaves, cancellationService, leaveService, locks, audit);

    private LeaveRequest leave(String typeCode) {
        LeaveType t = new LeaveType();
        t.setId(UUID.randomUUID());
        t.setCode(typeCode);
        t.setName("Annual Leave");
        LeaveRequest r = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employee).leaveType(t)
                .startDate(LocalDate.of(2027, 1, 4)).endDate(LocalDate.of(2027, 1, 5)).totalDays(new BigDecimal("2"))
                .status("CANCELLED").dayCounts("{}").build();
        when(leaves.findById(r.getId())).thenReturn(Optional.of(r));
        return r;
    }

    private LeaveCancellation cancellation(LeaveRequest r, String status) {
        LeaveCancellation c = LeaveCancellation.builder().id(UUID.randomUUID()).leaveRequestId(r.getId())
                .cancelFrom(r.getStartDate()).cancelTo(r.getEndDate()).days(new BigDecimal("2")).status(status).build();
        when(cancellations.findById(c.getId())).thenReturn(Optional.of(c));
        when(cancellations.findByLeaveRequestIdAndStatus(r.getId(), LeaveCancellation.PENDING)).thenReturn(Optional.empty());
        when(locks.lockedCycles(any(), any(), any())).thenReturn(List.of());
        when(leaves.findActiveInRange(any(), any(), any(), any())).thenReturn(List.of());
        return c;
    }

    @Test
    void cancellationRecall_goesThroughTheLeaveService_andIsAuditedAsARecall() {
        LeaveRequest r = leave("ANNUAL");
        LeaveCancellation c = cancellation(r, LeaveCancellation.APPROVED);
        RevertableOperation op = op(LeaveCancellationRecallHandler.LEAVE_CANCELLATION_DECISION, c.getId(),
                RevertStates.state("status", "PENDING", "dayCounts", "{\"w\":{}}"), LeaveCancellationService.revertState(c, r));

        RevertAssessment a = cancellationHandler.assess(op, RevertKind.REVERT, cancellationHandler.currentState(op, false));
        assertThat(a.blockers()).isEmpty();
        assertThat(a.target()).doesNotContainKey("dayCounts").containsEntry("status", "PENDING");
        assertThat(a.notes()).anyMatch(n -> n.contains("charged to the balance again"));

        cancellationHandler.revert(op, ctx());
        verify(cancellationService).recallDecision(eq(c), eq(r), anyMap(), eq(hr));
    }

    @Test
    void cancellationRecall_isRefusedForPayrollAdjustedDays_compOff_andANewLeaveOnTheFreedDates() {
        LeaveRequest r = leave("COMP_OFF");
        LeaveCancellation c = cancellation(r, LeaveCancellation.APPROVED);
        c.setPayrollFlag(LeaveCancellation.PAYROLL_ARREARS);
        LeaveRequest other = LeaveRequest.builder().id(UUID.randomUUID()).leaveType(r.getLeaveType())
                .startDate(r.getStartDate()).endDate(r.getStartDate()).totalDays(BigDecimal.ONE).status("APPROVED").build();
        when(leaves.findActiveInRange(any(), any(), any(), any())).thenReturn(List.of(other));
        RevertableOperation op = op(LeaveCancellationRecallHandler.LEAVE_CANCELLATION_DECISION, c.getId(),
                RevertStates.state("status", "PENDING", "dayCounts", "{}"), LeaveCancellationService.revertState(c, r));

        RevertAssessment a = cancellationHandler.assess(op, RevertKind.REVERT, Map.of());
        assertThat(a.blockers()).hasSize(3)
                .anyMatch(b -> b.contains("Comp-Off"))
                .anyMatch(b -> b.contains("Payroll has already been adjusted"))
                .anyMatch(b -> b.contains("now covers the cancelled dates"));
    }

    @Test
    void recallOfARejectedCancellation_onlyChecksForAnotherPendingOne() {
        LeaveRequest r = leave("ANNUAL");
        r.setStatus("APPROVED");
        LeaveCancellation c = cancellation(r, LeaveCancellation.REJECTED);
        LeaveCancellation newer = LeaveCancellation.builder().id(UUID.randomUUID()).build();
        when(cancellations.findByLeaveRequestIdAndStatus(r.getId(), LeaveCancellation.PENDING)).thenReturn(Optional.of(newer));
        RevertableOperation op = op(LeaveCancellationRecallHandler.LEAVE_CANCELLATION_DECISION, c.getId(),
                RevertStates.state("status", "PENDING"), LeaveCancellationService.revertState(c, r));

        RevertAssessment a = cancellationHandler.assess(op, RevertKind.REVERT, Map.of());
        assertThat(a.blockers()).singleElement().asString().contains("Another cancellation");
        verifyNoInteractions(locks);
    }
}
