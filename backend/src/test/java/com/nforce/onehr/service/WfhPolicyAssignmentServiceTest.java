package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.assignments.AssignmentBulkResultResponse;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.AllocateRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.AllocationDto;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.BulkAllocateRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.BulkRemoveRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.ConflictCheckRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.UpdateAllocationRequest;
import com.nforce.onehr.entity.AssignmentRuleAssignment;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.entity.WfhPolicy;
import com.nforce.onehr.entity.WfhPolicyAllocation;
import com.nforce.onehr.repository.AssignmentRuleAssignmentRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.repository.WfhPolicyAllocationRepository;
import com.nforce.onehr.repository.WfhPolicyRepository;
import com.nforce.onehr.service.assignment.AssignmentDomain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** WFH-02: individual, effective-dated assignments: no overlaps, history kept, past never edited. */
@ExtendWith(MockitoExtension.class)
class WfhPolicyAssignmentServiceTest {

    @Mock private WfhPolicyAllocationRepository allocationRepository;
    @Mock private WfhPolicyRepository policyRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private WfhPolicyResolver resolver;
    @Mock private AssignmentRuleAssignmentRepository ruleAssignmentRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private NotificationService notificationService;
    @Mock private AttendanceProperties attendanceProperties;

    private WfhPolicyAssignmentService service;
    private final UUID actorId = UUID.randomUUID();
    private final String actorEmail = "hr@test.com";
    private final UUID employee = UUID.randomUUID();
    private WfhPolicy india;
    private WfhPolicy contractors;
    private LocalDate today;

    @BeforeEach
    void setUp() {
        service = new WfhPolicyAssignmentService(allocationRepository, policyRepository, employeeRepository, userRepository, resolver,
                ruleAssignmentRepository, auditService, auditSnapshot, notificationService, attendanceProperties);
        today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        lenient().when(attendanceProperties.getZone()).thenReturn("Asia/Kolkata");
        lenient().when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));
        lenient().when(employeeRepository.existsById(employee)).thenReturn(true);
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
        lenient().when(allocationRepository.save(any())).thenAnswer(i -> {
            WfhPolicyAllocation a = i.getArgument(0);
            if (a.getId() == null) a.setId(UUID.randomUUID());
            return a;
        });
        lenient().when(allocationRepository.findOverlapping(any(), any(), any(), any())).thenReturn(List.of());
        india = policy("Full-time India");
        contractors = policy("Contractors");
        lenient().when(resolver.resolve(any(), any())).thenReturn(new WfhPolicyResolver.Resolution(contractors, "DEFAULT", null));
    }

    private WfhPolicy policy(String name) {
        WfhPolicy p = WfhPolicy.legacyDefault();
        p.setId(UUID.randomUUID());
        p.setName(name);
        lenient().when(policyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        return p;
    }

    private WfhPolicyAllocation existing(LocalDate from, LocalDate to) {
        return WfhPolicyAllocation.builder().id(UUID.randomUUID()).employeeUserId(employee).policyId(india.getId())
                .effectiveFrom(from).effectiveTo(to).createdBy(actorId).build();
    }

    @Test
    void allocate_recordsAnEffectiveDatedAssignment_auditsAndTellsTheEmployee() {
        AllocationDto dto = service.allocate(new AllocateRequest(employee, india.getId(), today, null), actorEmail);

        assertEquals("Full-time India", dto.policyName());
        assertEquals("CURRENT", dto.status());
        verify(auditService).log(eq(actorId), eq("WFH_POLICY_ALLOCATION_ASSIGNED"), eq(employee), any(), any());
        verify(notificationService).send(eq(employee), eq("WFH_POLICY_CHANGED"), any(), any(), any());
    }

    @Test
    void anAssignmentStartingLater_isUpcoming() {
        assertEquals("FUTURE", service.allocate(new AllocateRequest(employee, india.getId(), today.plusDays(10), null), actorEmail).status());
    }

    @Test
    void overlappingAssignments_areRefused_withTheClashSpelledOut() {
        when(allocationRepository.findOverlapping(eq(employee), any(), any(), any())).thenReturn(List.of(existing(today.minusDays(5), null)));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.allocate(new AllocateRequest(employee, contractors.getId(), today, null), actorEmail));

        assertTrue(ex.getMessage().contains("Full-time India"), ex.getMessage());
        verify(allocationRepository, never()).save(any());
    }

    @Test
    void anEndDateBeforeTheStart_isRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> service.allocate(new AllocateRequest(employee, india.getId(), today, today.minusDays(1)), actorEmail));
    }

    @Test
    void unknownEmployeeOrPolicy_isRefused() {
        assertThrows(java.util.NoSuchElementException.class,
                () -> service.allocate(new AllocateRequest(UUID.randomUUID(), india.getId(), today, null), actorEmail));
        assertThrows(java.util.NoSuchElementException.class,
                () -> service.allocate(new AllocateRequest(employee, UUID.randomUUID(), today, null), actorEmail));
    }

    @Test
    void aPastAssignment_canNeverBeEditedOrRemoved() {
        WfhPolicyAllocation past = existing(today.minusDays(60), today.minusDays(30));
        when(allocationRepository.findById(past.getId())).thenReturn(Optional.of(past));

        assertThrows(IllegalStateException.class, () -> service.update(past.getId(), new UpdateAllocationRequest(contractors.getId(), today, null), actorEmail));
        assertThrows(IllegalStateException.class, () -> service.remove(past.getId(), actorEmail));
    }

    @Test
    void removingACurrentAssignment_endsItYesterday_soHistoryIsKept() {
        WfhPolicyAllocation current = existing(today.minusDays(20), null);
        when(allocationRepository.findById(current.getId())).thenReturn(Optional.of(current));

        service.remove(current.getId(), actorEmail);

        assertEquals(today.minusDays(1), current.getEffectiveTo());
        verify(allocationRepository, never()).delete(any());
    }

    @Test
    void removingAnAssignmentThatHasNotStarted_deletesIt() {
        WfhPolicyAllocation upcoming = existing(today.plusDays(5), null);
        when(allocationRepository.findById(upcoming.getId())).thenReturn(Optional.of(upcoming));

        service.remove(upcoming.getId(), actorEmail);

        verify(allocationRepository).delete(upcoming);
    }

    @Test
    void update_changesThePolicyAndDates_andIgnoresItselfInTheOverlapCheck() {
        WfhPolicyAllocation current = existing(today.minusDays(3), null);
        when(allocationRepository.findById(current.getId())).thenReturn(Optional.of(current));

        service.update(current.getId(), new UpdateAllocationRequest(contractors.getId(), today.minusDays(3), today.plusDays(30)), actorEmail);

        assertEquals(contractors.getId(), current.getPolicyId());
        assertEquals(today.plusDays(30), current.getEffectiveTo());
        verify(allocationRepository).findOverlapping(eq(employee), any(), any(), eq(current.getId()));
        verify(auditService).log(eq(actorId), eq("WFH_POLICY_ALLOCATION_UPDATED"), eq(employee), any(), any());
    }

    @Test
    void bulkAllocate_oneFailureNeverBlocksTheRest() {
        UUID clash = UUID.randomUUID(), fine = UUID.randomUUID();
        when(employeeRepository.existsById(clash)).thenReturn(true);
        when(employeeRepository.existsById(fine)).thenReturn(true);
        WfhPolicyAllocation overlapping = existing(today.minusDays(1), null);
        overlapping.setEmployeeUserId(clash);
        when(allocationRepository.findOverlapping(eq(clash), any(), any(), any())).thenReturn(List.of(overlapping));

        AssignmentBulkResultResponse r = service.bulkAllocate(new BulkAllocateRequest(List.of(clash, fine, fine), india.getId(), today, null), actorEmail);

        assertEquals(List.of(fine), r.getSucceededIds(), "duplicates are collapsed");
        assertEquals(1, r.getFailed().size());
        assertEquals(clash, r.getFailed().get(0).getEmployeeUserId());
    }

    @Test
    void bulkRemove_endsCurrentOnes_andReportsThoseWithNothingToRemove() {
        UUID withOne = UUID.randomUUID(), withNone = UUID.randomUUID();
        WfhPolicyAllocation current = existing(today.minusDays(9), null);
        current.setEmployeeUserId(withOne);
        when(allocationRepository.findByEmployeeUserIdOrderByEffectiveFromDesc(withOne)).thenReturn(List.of(current));
        when(allocationRepository.findByEmployeeUserIdOrderByEffectiveFromDesc(withNone)).thenReturn(List.of());

        AssignmentBulkResultResponse r = service.bulkRemove(new BulkRemoveRequest(List.of(withOne, withNone)), actorEmail);

        assertEquals(List.of(withOne), r.getSucceededIds());
        assertEquals(withNone, r.getFailed().get(0).getEmployeeUserId());
        assertEquals(today.minusDays(1), current.getEffectiveTo());
    }

    @Test
    void checkConflicts_returnsOnlyTheEmployeesThatWouldClash() {
        UUID clash = UUID.randomUUID(), fine = UUID.randomUUID();
        WfhPolicyAllocation overlapping = existing(today.minusDays(1), null);
        when(allocationRepository.findOverlapping(eq(clash), any(), any(), any())).thenReturn(List.of(overlapping));

        Map<UUID, AllocationDto> out = service.checkConflicts(new ConflictCheckRequest(List.of(clash, fine), today, null, null));

        assertEquals(1, out.size());
        assertEquals("Full-time India", out.get(clash).policyName());
    }

    @Test
    void resolve_saysWhichPolicyAppliesOnADateAndWhy() {
        LocalDate date = today.plusDays(15);
        when(resolver.resolve(employee, date)).thenReturn(new WfhPolicyResolver.Resolution(india, WfhPolicyResolver.SOURCE_RULE, "Full-time India rule"));

        var r = service.resolve(employee, date);

        assertEquals("Full-time India", r.policyName());
        assertEquals("RULE", r.source());
        assertEquals("Full-time India rule", r.ruleName());
        assertEquals(date, r.date());
    }

    @Test
    void anEmployeeKeepsTwoHistories_individualAssignmentsAndWhatTheRulesAssignedOverTime() {
        ArgumentCaptor<Object> unused = ArgumentCaptor.forClass(Object.class);
        AssignmentRuleAssignment stint = AssignmentRuleAssignment.builder().domain(AssignmentDomain.WFH_POLICY).employeeUserId(employee)
                .targetId(contractors.getId()).ruleName("Contractors").effectiveFrom(today.minusDays(200)).effectiveTo(today.minusDays(100)).build();
        when(ruleAssignmentRepository.findByDomainAndEmployeeUserIdOrderByEffectiveFromDescCreatedAtDesc(AssignmentDomain.WFH_POLICY, employee))
                .thenReturn(List.of(stint));
        when(allocationRepository.findByEmployeeUserIdOrderByEffectiveFromDesc(employee))
                .thenReturn(List.of(existing(today.minusDays(5), null)));
        when(policyRepository.findAll()).thenReturn(List.of(india, contractors));
        com.nforce.onehr.dto.penalization.EmployeeAllocationProjection projection = org.mockito.Mockito.mock(com.nforce.onehr.dto.penalization.EmployeeAllocationProjection.class);
        when(projection.getEmployeeUserId()).thenReturn(employee);
        when(projection.getFullName()).thenReturn("Asha Rao");
        when(employeeRepository.findAllocationProjectionsByIds(List.of(employee))).thenReturn(List.of(projection));

        var detail = service.employee(employee);

        assertEquals(1, detail.history().size());
        assertEquals("Full-time India", detail.history().get(0).policyName());
        assertEquals(1, detail.ruleHistory().size());
        assertEquals("Contractors", detail.ruleHistory().get(0).policyName());
        assertEquals(today.minusDays(100), detail.ruleHistory().get(0).effectiveTo());
    }
}
