package com.nforce.onehr.service;

import com.nforce.onehr.dto.allocation.ProjectAllocationRequest;
import com.nforce.onehr.dto.allocation.ProjectAllocationResponse;
import com.nforce.onehr.dto.opportunity.OpportunityDtos.AssignOpportunityRequest;
import com.nforce.onehr.dto.opportunity.OpportunityDtos.OpportunityRequest;
import com.nforce.onehr.dto.opportunity.OpportunityDtos.OpportunityResponse;
import com.nforce.onehr.entity.BenchStatus;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.InternalOpportunity;
import com.nforce.onehr.entity.OpportunityInterest;
import com.nforce.onehr.entity.OpportunityStatus;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.SkillTaxonomy;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.BenchStatusRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.InternalOpportunityRepository;
import com.nforce.onehr.repository.OpportunityInterestRepository;
import com.nforce.onehr.repository.SkillTaxonomyRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * US-A10 (who can post / who can see), US-A11 (one interest each, poster notified) and US-A12
 * (allocation + bench end + close in one go, failing as a unit).
 */
@ExtendWith(MockitoExtension.class)
class OpportunityServiceTest {

    @Mock private InternalOpportunityRepository opportunityRepository;
    @Mock private OpportunityInterestRepository interestRepository;
    @Mock private SkillTaxonomyRepository taxonomyRepository;
    @Mock private BenchStatusRepository benchRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private NotificationService notificationService;
    @Mock private ProjectAllocationService allocationService;
    @Mock private BenchStatusService benchStatusService;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer snapshotSerializer;

    private OpportunityService service;

    private final UUID skillId = UUID.randomUUID();
    private final User hr = user("HR_ADMIN");
    private final User manager = user("MANAGER");
    private final User benchedEmployee = user("EMPLOYEE");
    private final User activeEmployee = user("EMPLOYEE");

    private final User superAdmin = user("SUPER_ADMIN");
    private final User customPoster = user("CUSTOM_POSTER");
    private final User customAssigner = user("CUSTOM_ASSIGNER");

    // Real seed matrix (V241) plus custom roles: a poster (CREATE + VIEW:ALL) and an assigner (APPROVE only).
    private final EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService(Map.of(
            "CUSTOM_POSTER", Map.of("opportunities:CREATE", "ALL", "opportunities:VIEW", "ALL"),
            "CUSTOM_ASSIGNER", Map.of("opportunities:APPROVE", "ALL")));

    private static User user(String role) {
        User u = new User();
        u.setId(UUID.randomUUID());
        Role r = role.startsWith("CUSTOM_") ? Role.builder().id(99).code(role).displayName(role).build() : SeedMatrix.role(role);
        u.setRoles(new java.util.HashSet<>(java.util.List.of(SeedMatrix.role("EMPLOYEE"), r)));
        return u;
    }

    @BeforeEach
    void setUp() {
        service = new OpportunityService(opportunityRepository, interestRepository, taxonomyRepository, benchRepository,
                employeeRepository, userRepository, notificationService, allocationService, benchStatusService, auditService,
                snapshotSerializer, effectivePermissionService);
        lenient().when(userRepository.findByEmail("sa@t")).thenReturn(Optional.of(superAdmin));
        lenient().when(userRepository.findByEmail("poster@t")).thenReturn(Optional.of(customPoster));
        lenient().when(userRepository.findByEmail("assigner@t")).thenReturn(Optional.of(customAssigner));
        lenient().when(userRepository.findByEmail("hr@t")).thenReturn(Optional.of(hr));
        lenient().when(userRepository.findByEmail("mgr@t")).thenReturn(Optional.of(manager));
        lenient().when(userRepository.findByEmail("benched@t")).thenReturn(Optional.of(benchedEmployee));
        lenient().when(userRepository.findByEmail("active@t")).thenReturn(Optional.of(activeEmployee));
        lenient().when(benchRepository.existsByEmployeeUserIdAndActiveTrue(benchedEmployee.getId())).thenReturn(true);
        lenient().when(taxonomyRepository.findAll()).thenReturn(List.of(
                SkillTaxonomy.builder().id(skillId).skill("Java").category("Eng").build()));
        lenient().when(employeeRepository.findAllById(any())).thenReturn(List.of());
        lenient().when(opportunityRepository.save(any())).thenAnswer(inv -> {
            InternalOpportunity o = inv.getArgument(0);
            if (o.getId() == null) o.setId(UUID.randomUUID());
            return o;
        });
    }

    private InternalOpportunity openOpportunity() {
        InternalOpportunity o = InternalOpportunity.builder().id(UUID.randomUUID()).title("Backend help")
                .durationWeeks(6).postedByUserId(manager.getId()).requiredSkillIds(Set.of(skillId)).build();
        lenient().when(opportunityRepository.findById(o.getId())).thenReturn(Optional.of(o));
        lenient().when(opportunityRepository.findByIdForUpdate(o.getId())).thenReturn(Optional.of(o));
        return o;
    }

    // ---- US-A10 ----

    @Test
    void post_isAllowedForHrAndManager_withTaxonomySkills() {
        OpportunityResponse res = service.post("mgr@t", new OpportunityRequest("Backend help", 6, Set.of(skillId), 1));

        assertEquals(OpportunityStatus.OPEN, res.status());
        assertEquals(List.of("Java"), res.requiredSkills());
    }

    @Test
    void post_isRefusedForARegularEmployee() {
        assertThrows(AccessDeniedException.class,
                () -> service.post("active@t", new OpportunityRequest("x", 1, Set.of(skillId), 1)));
        verify(opportunityRepository, never()).save(any());
    }

    @Test
    void post_rejectsASkillThatIsNotInTheTaxonomy() {
        assertThrows(NoSuchElementException.class,
                () -> service.post("hr@t", new OpportunityRequest("x", 1, Set.of(UUID.randomUUID()), 1)));
    }

    @Test
    void list_showsOnlyOpenOnesToABenchedEmployee() {
        InternalOpportunity opp = openOpportunity();
        when(opportunityRepository.findByStatusOrderByCreatedAtDesc(OpportunityStatus.OPEN)).thenReturn(List.of(opp));

        assertEquals(1, service.list("benched@t").size());
        verify(opportunityRepository, never()).findAllByOrderByCreatedAtDesc();
    }

    @Test
    void list_isEmptyForAnEmployeeWhoIsNotOnBench() {
        assertTrue(service.list("active@t").isEmpty());
        verifyNoInteractions(opportunityRepository);
    }

    @Test
    void list_showsEveryOpportunityToHr() {
        InternalOpportunity opp = openOpportunity();
        when(opportunityRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(opp));

        assertEquals(1, service.list("hr@t").size());
    }

    @Test
    void post_andSeeEverything_followOpportunityPermissions_notRoleCodes() {
        InternalOpportunity opp = openOpportunity(); // stubs a mock itself, so not inside thenReturn(...)
        when(opportunityRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(opp));
        for (String email : List.of("hr@t", "sa@t", "mgr@t", "poster@t")) {
            assertEquals(OpportunityStatus.OPEN,
                    service.post(email, new OpportunityRequest("x", 1, Set.of(skillId), 1)).status(), email);
            assertEquals(1, service.list(email).size(), email);
        }
        // the assigner holds APPROVE but neither CREATE nor VIEW:ALL, and is not on bench
        assertThrows(AccessDeniedException.class,
                () -> service.post("assigner@t", new OpportunityRequest("x", 1, Set.of(skillId), 1)));
        assertTrue(service.list("assigner@t").isEmpty());
    }

    // ---- US-A11 ----

    @Test
    void expressInterest_savesItAndNotifiesThePoster() {
        InternalOpportunity opp = openOpportunity();
        when(employeeRepository.findById(benchedEmployee.getId()))
                .thenReturn(Optional.of(Employee.builder().userId(benchedEmployee.getId()).fullName("Asha").build()));

        service.expressInterest("benched@t", opp.getId());

        verify(interestRepository).save(any(OpportunityInterest.class));
        verify(notificationService).send(eq(manager.getId()), eq("OPPORTUNITY_INTEREST"), any(), any(), any());
    }

    @Test
    void expressInterest_rejectsAnEmployeeWhoIsNotOnBench() {
        InternalOpportunity opp = openOpportunity();

        assertThrows(IllegalStateException.class, () -> service.expressInterest("active@t", opp.getId()));
        verifyNoInteractions(notificationService);
    }

    @Test
    void expressInterest_rejectsADuplicate() {
        InternalOpportunity opp = openOpportunity();
        when(interestRepository.existsByOpportunityIdAndEmployeeUserId(opp.getId(), benchedEmployee.getId())).thenReturn(true);

        assertThrows(IllegalStateException.class, () -> service.expressInterest("benched@t", opp.getId()));
        verify(interestRepository, never()).save(any());
        verifyNoInteractions(notificationService);
    }

    @Test
    void expressInterest_rejectsAClosedOpportunity() {
        InternalOpportunity opp = openOpportunity();
        opp.setStatus(OpportunityStatus.CLOSED);

        assertThrows(IllegalStateException.class, () -> service.expressInterest("benched@t", opp.getId()));
    }

    @Test
    void interests_areHiddenFromAnEmployeeWhoDidNotPostIt() {
        InternalOpportunity opp = openOpportunity();

        assertThrows(AccessDeniedException.class, () -> service.interests("benched@t", opp.getId()));
    }

    @Test
    void interests_areVisibleToThePoster_andToApproveHolders_only() {
        InternalOpportunity opp = openOpportunity(); // posted by the manager
        when(interestRepository.findByOpportunityIdOrderByExpressedAtAsc(opp.getId())).thenReturn(List.of());

        for (String email : List.of("mgr@t", "hr@t", "sa@t", "assigner@t")) {
            assertTrue(service.interests(email, opp.getId()).isEmpty(), email);
        }
        // a poster-role holder (custom, or another manager) who didn't post this one is refused
        assertThrows(AccessDeniedException.class, () -> service.interests("poster@t", opp.getId()));
        opp.setPostedByUserId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.interests("mgr@t", opp.getId()));
    }

    // ---- US-A12 ----

    private AssignOpportunityRequest assignRequest() {
        return new AssignOpportunityRequest(benchedEmployee.getId(), UUID.randomUUID(), 100,
                LocalDate.now(), LocalDate.now().plusWeeks(6), false);
    }

    @Test
    void assign_allocates_endsBench_thenClosesTheOpportunity() {
        InternalOpportunity opp = openOpportunity();
        UUID allocationId = UUID.randomUUID();
        when(allocationService.allocate(anyString(), any(ProjectAllocationRequest.class)))
                .thenReturn(ProjectAllocationResponse.builder().id(allocationId).build());

        OpportunityResponse res = service.assign("hr@t", opp.getId(), assignRequest());

        InOrder order = inOrder(allocationService, benchStatusService, opportunityRepository);
        order.verify(allocationService).allocate(anyString(), any(ProjectAllocationRequest.class));
        order.verify(benchStatusService).endForAllocation(eq(hr.getId()), eq(benchedEmployee.getId()), eq(allocationId), any());
        order.verify(opportunityRepository).save(opp);
        assertEquals(OpportunityStatus.CLOSED, res.status());
        assertEquals(Set.of(benchedEmployee.getId()), opp.getAssignedEmployeeUserIds());
        verify(auditService).log(eq(hr.getId()), eq("INTERNAL_OPPORTUNITY_CLOSED"), eq(benchedEmployee.getId()), isNull(), any());
    }

    @Test
    void assign_worksWhenThePosterIsAlsoTheAssignee() {
        InternalOpportunity opp = openOpportunity();
        opp.setPostedByUserId(benchedEmployee.getId());
        when(allocationService.allocate(anyString(), any(ProjectAllocationRequest.class)))
                .thenReturn(ProjectAllocationResponse.builder().id(UUID.randomUUID()).build());

        OpportunityResponse res = service.assign("hr@t", opp.getId(), assignRequest());

        assertEquals(OpportunityStatus.CLOSED, res.status());
    }

    @Test
    void assign_whenTheAllocationFails_leavesBenchAndOpportunityUntouched() {
        InternalOpportunity opp = openOpportunity();
        when(allocationService.allocate(anyString(), any(ProjectAllocationRequest.class)))
                .thenThrow(new IllegalArgumentException("Capacity exceeds 100%"));

        assertThrows(IllegalArgumentException.class, () -> service.assign("hr@t", opp.getId(), assignRequest()));

        verifyNoInteractions(benchStatusService);
        verify(opportunityRepository, never()).save(any());
        assertEquals(OpportunityStatus.OPEN, opp.getStatus());
        verifyNoInteractions(auditService);
    }

    @Test
    void assign_whenEndingBenchFails_neverClosesTheOpportunity() {
        InternalOpportunity opp = openOpportunity();
        when(allocationService.allocate(anyString(), any(ProjectAllocationRequest.class)))
                .thenReturn(ProjectAllocationResponse.builder().id(UUID.randomUUID()).build());
        when(benchStatusService.endForAllocation(any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("Employee is not on bench"));

        assertThrows(IllegalStateException.class, () -> service.assign("hr@t", opp.getId(), assignRequest()));

        verify(opportunityRepository, never()).save(any());
        assertEquals(OpportunityStatus.OPEN, opp.getStatus());
    }

    @Test
    void assign_isHrOnly_andRejectsAnAlreadyClosedOpportunity() {
        InternalOpportunity opp = openOpportunity();
        assertThrows(AccessDeniedException.class, () -> service.assign("mgr@t", opp.getId(), assignRequest()));

        opp.setStatus(OpportunityStatus.CLOSED);
        assertThrows(IllegalStateException.class, () -> service.assign("hr@t", opp.getId(), assignRequest()));
        verifyNoInteractions(allocationService);
    }

    @Test
    void assign_followsOpportunitiesApprove_forSuperAdminAndCustomRoles() {
        when(allocationService.allocate(anyString(), any(ProjectAllocationRequest.class)))
                .thenReturn(ProjectAllocationResponse.builder().id(UUID.randomUUID()).build());
        for (String email : List.of("sa@t", "assigner@t")) {
            assertEquals(OpportunityStatus.CLOSED, service.assign(email, openOpportunity().getId(), assignRequest()).status(), email);
        }
        assertThrows(AccessDeniedException.class, () -> service.assign("poster@t", openOpportunity().getId(), assignRequest()));
    }

    @Test
    void assign_over100Percent_returnsTheWarningAndChangesNothing_thenAssignsOnceConfirmed() {
        InternalOpportunity opp = openOpportunity();
        when(allocationService.allocate(anyString(), any(ProjectAllocationRequest.class))).thenAnswer(inv -> {
            ProjectAllocationRequest r = inv.getArgument(1);
            return ProjectAllocationResponse.builder().id(r.isConfirm() ? UUID.randomUUID() : null)
                    .warning("Employee would be allocated 150% for this date range (over 100%)").build();
        });

        OpportunityResponse held = service.assign("hr@t", opp.getId(), assignRequest());
        assertTrue(held.warning().contains("150%"), held.warning());
        assertEquals(OpportunityStatus.OPEN, held.status());
        assertTrue(opp.getAssignedEmployeeUserIds().isEmpty());
        verifyNoInteractions(benchStatusService, notificationService, auditService);
        verify(opportunityRepository, never()).save(any());

        AssignOpportunityRequest r = assignRequest();
        OpportunityResponse done = service.assign("hr@t", opp.getId(), new AssignOpportunityRequest(r.employeeId(), r.projectId(),
                r.capacityPercent(), r.startDate(), r.endDate(), true));
        assertEquals(OpportunityStatus.CLOSED, done.status());
        assertNull(done.warning());
    }

    @Test
    void assign_tellsTheAssigneeOnce_notAlsoAboutTheAllocation() {
        InternalOpportunity opp = openOpportunity();
        when(allocationService.allocate(anyString(), argThat(ProjectAllocationRequest::isSkipNotification)))
                .thenReturn(ProjectAllocationResponse.builder().id(UUID.randomUUID()).build());
        service.assign("hr@t", opp.getId(), assignRequest());
        verify(notificationService, times(1)).send(eq(benchedEmployee.getId()), eq("OPPORTUNITY_ASSIGNED"), any(), contains("Backend help"), any());
        verifyNoMoreInteractions(notificationService);
    }

    @Test
    void list_carriesTheLinkedMasterSkillIds() {
        UUID masterId = UUID.randomUUID();
        when(taxonomyRepository.findAll()).thenReturn(List.of(
                SkillTaxonomy.builder().id(skillId).skill("Java").category("Eng").skillMasterId(masterId).build()));
        InternalOpportunity opp = openOpportunity();
        when(opportunityRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(opp));
        assertEquals(List.of(masterId), service.list("hr@t").get(0).requiredSkillMasterIds());
    }

    // ---- ONEHR-1180: anyone on bench can be assigned ----

    @Test
    void candidates_areEveryoneOnBench_interestedFirst_withoutThoseAlreadyAssigned() {
        InternalOpportunity opp = openOpportunity();
        UUID asha = UUID.randomUUID(), bala = UUID.randomUUID(), taken = UUID.randomUUID();
        opp.getAssignedEmployeeUserIds().add(taken);
        when(benchRepository.findActiveForActiveEmployees()).thenReturn(java.util.stream.Stream.of(asha, bala, taken)
                .map(id -> BenchStatus.builder().employeeUserId(id).build()).toList());
        when(interestRepository.findByOpportunityIdOrderByExpressedAtAsc(opp.getId())).thenReturn(List.of(
                OpportunityInterest.builder().opportunityId(opp.getId()).employeeUserId(bala).build()));
        when(employeeRepository.findAllById(List.of(asha, bala))).thenReturn(List.of(
                Employee.builder().userId(asha).fullName("Asha").build(),
                Employee.builder().userId(bala).fullName("Bala").build()));

        var candidates = service.candidates("hr@t", opp.getId());

        assertEquals(List.of("Bala", "Asha"), candidates.stream().map(c -> c.employeeName()).toList());
        assertThrows(AccessDeniedException.class, () -> service.candidates("mgr@t", opp.getId()));
    }

    // ---- ONEHR-1182: several positions ----

    @Test
    void assign_staysOpenUntilEveryPositionIsFilled() {
        InternalOpportunity opp = openOpportunity();
        opp.setPositions(2);
        when(allocationService.allocate(anyString(), any(ProjectAllocationRequest.class)))
                .thenReturn(ProjectAllocationResponse.builder().id(UUID.randomUUID()).build());

        assertEquals(OpportunityStatus.OPEN, service.assign("hr@t", opp.getId(), assignRequest()).status());
        assertThrows(IllegalStateException.class, () -> service.assign("hr@t", opp.getId(), assignRequest()));

        AssignOpportunityRequest r = assignRequest();
        OpportunityResponse done = service.assign("hr@t", opp.getId(), new AssignOpportunityRequest(UUID.randomUUID(),
                r.projectId(), r.capacityPercent(), r.startDate(), r.endDate(), false));
        assertEquals(OpportunityStatus.CLOSED, done.status());
        assertEquals(2, opp.getAssignedEmployeeUserIds().size());
    }

    // ---- ONEHR-1181: closing without filling ----

    @Test
    void close_closesWithoutAllocating_andTellsThoseInterested() {
        InternalOpportunity opp = openOpportunity();
        when(interestRepository.findByOpportunityIdOrderByExpressedAtAsc(opp.getId())).thenReturn(List.of(
                OpportunityInterest.builder().opportunityId(opp.getId()).employeeUserId(benchedEmployee.getId()).build()));

        assertEquals(OpportunityStatus.CLOSED, service.close("hr@t", opp.getId()).status());

        verifyNoInteractions(allocationService, benchStatusService);
        verify(notificationService).send(eq(benchedEmployee.getId()), eq("OPPORTUNITY_CLOSED"), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> service.close("hr@t", opp.getId()));
    }

    @Test
    void close_isForHrAndThePosterOnly() {
        for (String email : List.of("mgr@t", "sa@t", "assigner@t")) { // the manager posted it
            assertEquals(OpportunityStatus.CLOSED, service.close(email, openOpportunity().getId()).status(), email);
        }
        for (String email : List.of("poster@t", "benched@t")) {
            UUID id = openOpportunity().getId();
            assertThrows(AccessDeniedException.class, () -> service.close(email, id), email);
        }
    }
}
