package com.nforce.onehr.service.talent;

import com.nforce.onehr.dto.talent.SkillRequestResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.dto.talent.CreateSkillRequestRequest;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.AuditSnapshotSerializer;
import com.nforce.onehr.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SkillRequestServiceTest {

    @Mock private SkillRequestRepository skillRequestRepo;
    @Mock private SkillMasterRepository skillMasterRepo;
    @Mock private EmployeeSkillRepository employeeSkillRepo;
    @Mock private com.nforce.onehr.repository.SkillAliasRepository skillAliasRepo;
    @Mock private com.nforce.onehr.repository.SkillTaxonomyRepository taxonomyRepo;
    @Mock private ProficiencyLevelRepository proficiencyLevelRepo;
    @Mock private EmployeeRepository employeeRepo;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private NotificationService notificationService;
    @InjectMocks private SkillRequestService service;

    private static final UUID REQUESTER_ID = UUID.randomUUID();
    private static final UUID REVIEWER_ID = UUID.randomUUID();

    private static SkillRequest pendingRequest(String name) {
        return SkillRequest.builder().id(UUID.randomUUID()).requestedByUserId(REQUESTER_ID)
                .name(name).status("Pending").build();
    }

    private void stubReviewerAndNaming() {
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(REVIEWER_ID).build()));
        when(employeeRepo.findById(REQUESTER_ID)).thenReturn(Optional.empty());
        when(userRepository.findById(REQUESTER_ID)).thenReturn(Optional.of(User.builder().id(REQUESTER_ID).email("requester@test.com").build()));
    }

    @Test
    void approve_mapAndReject_ownRequestIsRefused() {
        SkillRequest own = pendingRequest("Rust");
        when(skillRequestRepo.findById(own.getId())).thenReturn(Optional.of(own));
        when(userRepository.findByEmail("self@test.com"))
                .thenReturn(Optional.of(User.builder().id(REQUESTER_ID).email("self@test.com").build()));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.approve(own.getId(), "self@test.com"));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.mapToExisting(own.getId(), UUID.randomUUID(), "self@test.com"));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.reject(own.getId(), "self@test.com"));
        assertEquals("Pending", own.getStatus());
        verifyNoInteractions(skillMasterRepo);
    }

    @Test
    void submit_notifiesEveryActiveHrAdmin() {
        UUID hr1 = UUID.randomUUID();
        UUID hr2 = UUID.randomUUID();
        when(userRepository.findByEmail("employee@test.com"))
                .thenReturn(Optional.of(User.builder().id(REQUESTER_ID).email("employee@test.com").build()));
        when(skillRequestRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(employeeRepo.findById(REQUESTER_ID)).thenReturn(Optional.of(Employee.builder().fullName("Jane Doe").build()));
        when(userRepository.findActiveHrAdminUserIds()).thenReturn(Set.of(hr1, hr2));

        CreateSkillRequestRequest req = new CreateSkillRequestRequest();
        req.setName("Playwright");

        service.submit(req, "employee@test.com");

        verify(notificationService).send(eq(hr1), eq("SKILL_REQUEST_SUBMITTED"), eq("New Skill Request"),
                eq("Jane Doe has requested a new skill: Playwright."), eq("/talent-performance?tab=settings&sub=requests"));
        verify(notificationService).send(eq(hr2), eq("SKILL_REQUEST_SUBMITTED"), eq("New Skill Request"),
                eq("Jane Doe has requested a new skill: Playwright."), eq("/talent-performance?tab=settings&sub=requests"));
    }

    @Test
    void submit_fallsBackToEmailWhenRequesterHasNoEmployeeRecord() {
        UUID hr1 = UUID.randomUUID();
        when(userRepository.findByEmail("employee@test.com"))
                .thenReturn(Optional.of(User.builder().id(REQUESTER_ID).email("employee@test.com").build()));
        when(skillRequestRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(employeeRepo.findById(REQUESTER_ID)).thenReturn(Optional.empty());
        when(userRepository.findActiveHrAdminUserIds()).thenReturn(Set.of(hr1));

        CreateSkillRequestRequest req = new CreateSkillRequestRequest();
        req.setName("Playwright");

        service.submit(req, "employee@test.com");

        verify(notificationService).send(eq(hr1), eq("SKILL_REQUEST_SUBMITTED"), any(),
                eq("employee@test.com has requested a new skill: Playwright."), any());
    }

    @Test
    void submit_sendsNoNotificationsWhenNoActiveHrAdminExists() {
        when(userRepository.findByEmail("employee@test.com"))
                .thenReturn(Optional.of(User.builder().id(REQUESTER_ID).email("employee@test.com").build()));
        when(skillRequestRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(employeeRepo.findById(REQUESTER_ID)).thenReturn(Optional.of(Employee.builder().fullName("Jane Doe").build()));
        when(userRepository.findActiveHrAdminUserIds()).thenReturn(Set.of());

        CreateSkillRequestRequest req = new CreateSkillRequestRequest();
        req.setName("Playwright");

        service.submit(req, "employee@test.com");

        verifyNoInteractions(notificationService);
    }

    private String refusedSubmit(String name) {
        when(userRepository.findByEmail("employee@test.com"))
                .thenReturn(Optional.of(User.builder().id(REQUESTER_ID).email("employee@test.com").build()));
        CreateSkillRequestRequest req = new CreateSkillRequestRequest();
        req.setName(name);
        String message = assertThrows(IllegalArgumentException.class, () -> service.submit(req, "employee@test.com")).getMessage();
        verify(skillRequestRepo, never()).save(any());
        verifyNoInteractions(notificationService);
        return message;
    }

    @Test
    void submit_refusesASkillThatCanAlreadyBePicked() {
        when(skillMasterRepo.findFirstByNameIgnoreCase("java"))
                .thenReturn(Optional.of(SkillMaster.builder().id(UUID.randomUUID()).name("Java").active(true).build()));

        assertEquals("\"java\" is already in the skill list. Search for it in Add Skill.", refusedSubmit(" java "));
    }

    @Test
    void submit_refusesAnAlternateSpellingAndNamesTheListedSkill() {
        SkillMaster listed = SkillMaster.builder().id(UUID.randomUUID()).name("JavaScript").active(true).build();
        when(skillAliasRepo.findByNormalizedAlias("js"))
                .thenReturn(Optional.of(SkillAlias.builder().skillId(listed.getId()).build()));
        when(skillMasterRepo.findById(listed.getId())).thenReturn(Optional.of(listed));

        assertEquals("\"JS\" is already in the skill list as \"JavaScript\". Search for it in Add Skill.", refusedSubmit("JS"));
    }

    @Test
    void submit_refusesARepeatWhileTheFirstIsPending() {
        when(skillRequestRepo.findByRequestedByUserIdOrderByCreatedAtDesc(REQUESTER_ID)).thenReturn(List.of(pendingRequest("Spring Boot")));

        assertEquals("You have already requested \"spring boot\". HR has not decided yet.", refusedSubmit("spring  boot"));
    }

    @Test
    void submit_allowsAnInactiveSkillAndOneThatWasRejectedBefore() {
        when(userRepository.findByEmail("employee@test.com"))
                .thenReturn(Optional.of(User.builder().id(REQUESTER_ID).email("employee@test.com").build()));
        when(skillRequestRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(skillMasterRepo.findFirstByNameIgnoreCase("Cobol"))
                .thenReturn(Optional.of(SkillMaster.builder().id(UUID.randomUUID()).name("Cobol").active(false).build()));
        SkillRequest rejected = pendingRequest("Cobol");
        rejected.setStatus("Rejected");
        when(skillRequestRepo.findByRequestedByUserIdOrderByCreatedAtDesc(REQUESTER_ID)).thenReturn(List.of(rejected));
        CreateSkillRequestRequest req = new CreateSkillRequestRequest();
        req.setName("Cobol");

        assertEquals("Cobol", service.submit(req, "employee@test.com").getName());
    }

    @Test
    void approve_createsNewSkillAndAttachesToRequesterAtLowestActiveLevel() {
        SkillRequest request = pendingRequest("Kubernetes");
        when(skillRequestRepo.findById(request.getId())).thenReturn(Optional.of(request));
        when(skillMasterRepo.saveAndFlush(any())).thenAnswer(inv -> {
            SkillMaster s = inv.getArgument(0);
            s.setId(UUID.randomUUID());
            return s;
        });
        when(employeeSkillRepo.findByEmployeeUserIdOrderByCreatedAtAsc(REQUESTER_ID)).thenReturn(List.of());
        ProficiencyLevel beginner = ProficiencyLevel.builder().id(UUID.randomUUID()).name("Beginner").sortOrder(1).build();
        ProficiencyLevel advanced = ProficiencyLevel.builder().id(UUID.randomUUID()).name("Advanced").sortOrder(3).build();
        when(proficiencyLevelRepo.findByActiveTrueOrderBySortOrderAsc()).thenReturn(List.of(beginner, advanced));
        stubReviewerAndNaming();

        SkillRequestResponse res = service.approve(request.getId(), "hr@test.com");

        assertEquals("Approved", res.getStatus());
        ArgumentCaptor<EmployeeSkill> captor = ArgumentCaptor.forClass(EmployeeSkill.class);
        verify(employeeSkillRepo).save(captor.capture());
        assertEquals("Kubernetes", captor.getValue().getSkillName());
        assertEquals("Beginner", captor.getValue().getProficiencyLevel(), "defaults to the lowest active level, not just the first in some arbitrary order");
        assertNotNull(captor.getValue().getSkillId());
    }

    @Test
    void mapToExisting_attachesTheExistingSkillRatherThanCreatingANewOne() {
        SkillRequest request = pendingRequest("Core Java");
        SkillMaster existing = SkillMaster.builder().id(UUID.randomUUID()).name("Java").build();
        when(skillRequestRepo.findById(request.getId())).thenReturn(Optional.of(request));
        when(skillMasterRepo.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(employeeSkillRepo.findByEmployeeUserIdOrderByCreatedAtAsc(REQUESTER_ID)).thenReturn(List.of());
        when(proficiencyLevelRepo.findByActiveTrueOrderBySortOrderAsc())
                .thenReturn(List.of(ProficiencyLevel.builder().id(UUID.randomUUID()).name("Beginner").sortOrder(1).build()));
        stubReviewerAndNaming();

        SkillRequestResponse res = service.mapToExisting(request.getId(), existing.getId(), "hr@test.com");

        assertEquals("Mapped", res.getStatus());
        assertEquals(existing.getId(), res.getMappedToSkillId());
        verify(skillMasterRepo, never()).save(any());
    }

    @Test
    void mapToExisting_skipsAttachmentIfRequesterAlreadyHasThatSkill() {
        SkillRequest request = pendingRequest("Core Java");
        SkillMaster existing = SkillMaster.builder().id(UUID.randomUUID()).name("Java").build();
        when(skillRequestRepo.findById(request.getId())).thenReturn(Optional.of(request));
        when(skillMasterRepo.findById(existing.getId())).thenReturn(Optional.of(existing));
        EmployeeSkill alreadyHas = EmployeeSkill.builder().skillId(existing.getId()).build();
        when(employeeSkillRepo.findByEmployeeUserIdOrderByCreatedAtAsc(REQUESTER_ID)).thenReturn(List.of(alreadyHas));
        stubReviewerAndNaming();

        service.mapToExisting(request.getId(), existing.getId(), "hr@test.com");

        verify(employeeSkillRepo, never()).save(any());
    }

    @Test
    void reject_neverCreatesOrAttachesAnySkill() {
        SkillRequest request = pendingRequest("Nonsense Skill");
        when(skillRequestRepo.findById(request.getId())).thenReturn(Optional.of(request));
        stubReviewerAndNaming();

        SkillRequestResponse res = service.reject(request.getId(), "hr@test.com");

        assertEquals("Rejected", res.getStatus());
        verifyNoInteractions(skillMasterRepo);
        verify(employeeSkillRepo, never()).save(any());
    }

    @Test
    void approve_rejectsARequestThatWasAlreadyReviewed() {
        SkillRequest request = pendingRequest("Kubernetes");
        request.setStatus("Rejected");
        when(skillRequestRepo.findById(request.getId())).thenReturn(Optional.of(request));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.approve(request.getId(), "hr@test.com"));
        assertTrue(ex.getMessage().contains("already been reviewed"));
    }

    @Test
    void approve_aSkillAlreadyOnTheList_saysSoAndPointsToMapToExisting() {
        SkillRequest request = pendingRequest("java");
        when(skillRequestRepo.findById(request.getId())).thenReturn(Optional.of(request));
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(REVIEWER_ID).build()));
        when(skillMasterRepo.findFirstByNameIgnoreCase("java"))
                .thenReturn(Optional.of(SkillMaster.builder().id(UUID.randomUUID()).name("Java").build()));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.approve(request.getId(), "hr@test.com"));

        assertTrue(ex.getMessage().contains("already in the skill list") && ex.getMessage().contains("Map to existing"), ex.getMessage());
        assertEquals("Pending", request.getStatus());
        verify(skillMasterRepo, never()).saveAndFlush(any());
        verifyNoInteractions(notificationService);
    }

    @Test
    void approve_anAlternateSpelling_namesTheListedSkill() {
        SkillRequest request = pendingRequest("JS");
        UUID javascript = UUID.randomUUID();
        when(skillRequestRepo.findById(request.getId())).thenReturn(Optional.of(request));
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(REVIEWER_ID).build()));
        when(skillAliasRepo.findByNormalizedAlias("js"))
                .thenReturn(Optional.of(com.nforce.onehr.entity.SkillAlias.builder().skillId(javascript).alias("JS").build()));
        when(skillMasterRepo.findById(javascript)).thenReturn(Optional.of(SkillMaster.builder().id(javascript).name("JavaScript").build()));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.approve(request.getId(), "hr@test.com"));
        assertTrue(ex.getMessage().contains("JavaScript"), ex.getMessage());
    }

    @Test
    void everyDecision_tellsTheRequesterOnce() {
        SkillRequest request = pendingRequest("Nonsense Skill");
        when(skillRequestRepo.findById(request.getId())).thenReturn(Optional.of(request));
        stubReviewerAndNaming();
        service.reject(request.getId(), "hr@test.com");
        verify(notificationService, times(1)).send(eq(REQUESTER_ID), eq("SKILL_REQUEST_REJECTED"), any(), contains("Nonsense Skill"), eq("/my-skills"));

        SkillRequest mapped = pendingRequest("Core Java");
        SkillMaster existing = SkillMaster.builder().id(UUID.randomUUID()).name("Java").build();
        when(skillRequestRepo.findById(mapped.getId())).thenReturn(Optional.of(mapped));
        when(skillMasterRepo.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(employeeSkillRepo.findByEmployeeUserIdOrderByCreatedAtAsc(REQUESTER_ID))
                .thenReturn(List.of(EmployeeSkill.builder().skillId(existing.getId()).build()));
        service.mapToExisting(mapped.getId(), existing.getId(), "hr@test.com");
        verify(notificationService, times(1)).send(eq(REQUESTER_ID), eq("SKILL_REQUEST_MAPPED"), any(), contains("Java"), eq("/my-skills"));
        verifyNoMoreInteractions(notificationService);
    }
}
