package com.nforce.onehr.service;

import com.nforce.onehr.dto.doc.AnnouncementResponse;
import com.nforce.onehr.dto.doc.CreateAnnouncementRequest;
import com.nforce.onehr.entity.Announcement;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AnnouncementRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * An announcement (draft or published) is actionable only by its creator; a Super Admin
 * always overrides this (e.g. to edit/delete one left behind by an HR Admin no longer
 * with the org). Drafts are visible in the list only to their creator or a Super Admin;
 * published announcements remain visible to all admins.
 */
@ExtendWith(MockitoExtension.class)
class AnnouncementServiceTest {

    @Mock private AnnouncementRepository announcementRepo;
    @Mock private UserRepository userRepo;
    @Mock private NotificationService notificationService;
    @Spy private EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService();

    @InjectMocks
    private AnnouncementService service;

    private final UUID hrAdminAId = UUID.randomUUID();
    private final UUID hrAdminBId = UUID.randomUUID();
    private final UUID superAdminId = UUID.randomUUID();

    private User hrAdminA;
    private User hrAdminB;
    private User superAdmin;

    @BeforeEach
    void setUp() {
        hrAdminA = user(hrAdminAId, "hrA@test.com", "HR_ADMIN");
        hrAdminB = user(hrAdminBId, "hrB@test.com", "HR_ADMIN");
        superAdmin = user(superAdminId, "super@test.com", "SUPER_ADMIN");

        lenient().when(userRepo.findByEmail("hrA@test.com")).thenReturn(Optional.of(hrAdminA));
        lenient().when(userRepo.findByEmail("hrB@test.com")).thenReturn(Optional.of(hrAdminB));
        lenient().when(userRepo.findByEmail("super@test.com")).thenReturn(Optional.of(superAdmin));
    }

    private User user(UUID id, String email, String roleCode) {
        return User.builder().id(id).email(email).active(true)
                .roles(Set.of(Role.builder().id(1).code(roleCode).displayName(roleCode).build()))
                .build();
    }

    private Announcement draft(Long id, UUID createdBy) {
        return Announcement.builder().id(id).title("Draft " + id).body("body")
                .audience("All Employees").createdBy(createdBy).createdAt(Instant.now())
                .active(true).build();
    }

    private Announcement published(Long id, UUID createdBy) {
        Announcement a = draft(id, createdBy);
        a.setPublishedAt(Instant.now());
        return a;
    }

    // ── Draft visibility (list) ─────────

    @Test
    void listAll_creatorSeesOwnDraft() {
        when(announcementRepo.findAllByOrderByCreatedAtDesc())
                .thenReturn(List.of(draft(1L, hrAdminAId)));

        List<AnnouncementResponse> result = service.listAll("hrA@test.com");

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getId());
    }

    @Test
    void listAll_otherHrAdminCannotSeeDraft() {
        when(announcementRepo.findAllByOrderByCreatedAtDesc())
                .thenReturn(List.of(draft(1L, hrAdminAId)));

        List<AnnouncementResponse> result = service.listAll("hrB@test.com");

        assertTrue(result.isEmpty());
    }

    @Test
    void listAll_superAdminSeesOthersDraft() {
        when(announcementRepo.findAllByOrderByCreatedAtDesc())
                .thenReturn(List.of(draft(1L, hrAdminAId)));

        List<AnnouncementResponse> result = service.listAll("super@test.com");

        assertEquals(1, result.size());
    }

    @Test
    void listAll_publishedAnnouncementVisibleToAllAdmins() {
        when(announcementRepo.findAllByOrderByCreatedAtDesc())
                .thenReturn(List.of(published(1L, hrAdminAId)));

        assertEquals(1, service.listAll("hrB@test.com").size());
        assertEquals(1, service.listAll("super@test.com").size());
    }

    // ── Direct access by id (update/publish/deactivate/reactivate/delete) ─────────

    @Test
    void update_otherHrAdminCannotAccessDraftById() {
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(draft(1L, hrAdminAId)));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.update("hrB@test.com", 1L, new com.nforce.onehr.dto.doc.UpdateAnnouncementRequest()));
    }

    @Test
    void update_superAdminCanAccessAnothersDraft() {
        Announcement a = draft(1L, hrAdminAId);
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(a));
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var req = new com.nforce.onehr.dto.doc.UpdateAnnouncementRequest();
        req.setTitle("Edited by super admin");

        AnnouncementResponse result = service.update("super@test.com", 1L, req);

        assertEquals("Edited by super admin", result.getTitle());
    }

    @Test
    void update_creatorCanEditOwnDraft() {
        Announcement a = draft(1L, hrAdminAId);
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(a));
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var req = new com.nforce.onehr.dto.doc.UpdateAnnouncementRequest();
        req.setTitle("Updated title");

        AnnouncementResponse result = service.update("hrA@test.com", 1L, req);

        assertEquals("Updated title", result.getTitle());
    }

    @Test
    void publish_otherHrAdminCannotPublishAnothersDraft() {
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(draft(1L, hrAdminAId)));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.publish("hrB@test.com", 1L));
    }

    @Test
    void publish_creatorCanPublishOwnDraft() {
        Announcement a = draft(1L, hrAdminAId);
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(a));
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AnnouncementResponse result = service.publish("hrA@test.com", 1L);

        assertTrue(result.isPublished());
    }

    @Test
    void publish_afterPublishing_visibilityFollowsExistingAudienceRules() {
        Announcement a = draft(1L, hrAdminAId);
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(a));
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service.publish("hrA@test.com", 1L);

        // Once published, other admins can list it (existing role-based behavior preserved).
        when(announcementRepo.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(a));
        assertEquals(1, service.listAll("hrB@test.com").size());
        assertEquals(1, service.listAll("super@test.com").size());
    }

    @Test
    void delete_otherHrAdminCannotDeleteAnothersDraft() {
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(draft(1L, hrAdminAId)));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.delete("hrB@test.com", 1L));
        verify(announcementRepo, never()).delete(any());
    }

    @Test
    void deactivate_otherHrAdminCannotDeactivateAnothersDraft() {
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(draft(1L, hrAdminAId)));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.deactivate("hrB@test.com", 1L));
    }

    @Test
    void reactivate_otherHrAdminCannotReactivateAnothersDraft() {
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(draft(1L, hrAdminAId)));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.reactivate("hrB@test.com", 1L));
    }

    // ── Ownership after publishing ─────────

    @Test
    void update_otherHrAdminCannotEditPublishedAnnouncement() {
        Announcement a = published(1L, hrAdminAId);
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(a));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.update("hrB@test.com", 1L, new com.nforce.onehr.dto.doc.UpdateAnnouncementRequest()));
    }

    @Test
    void update_creatorCanEditOwnPublishedAnnouncement() {
        Announcement a = published(1L, hrAdminAId);
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(a));
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var req = new com.nforce.onehr.dto.doc.UpdateAnnouncementRequest();
        req.setTitle("Edited by creator");

        AnnouncementResponse result = service.update("hrA@test.com", 1L, req);

        assertEquals("Edited by creator", result.getTitle());
    }

    @Test
    void update_superAdminCanEditAnyonesPublishedAnnouncement() {
        Announcement a = published(1L, hrAdminAId);
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(a));
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var req = new com.nforce.onehr.dto.doc.UpdateAnnouncementRequest();
        req.setTitle("Edited by super admin");

        AnnouncementResponse result = service.update("super@test.com", 1L, req);

        assertEquals("Edited by super admin", result.getTitle());
    }

    @Test
    void delete_superAdminCanDeleteAnyonesPublishedAnnouncement() {
        Announcement a = published(1L, hrAdminAId);
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(a));

        service.delete("super@test.com", 1L);

        verify(announcementRepo).delete(a);
    }

    @Test
    void delete_otherHrAdminCannotDeletePublishedAnnouncement() {
        Announcement a = published(1L, hrAdminAId);
        when(announcementRepo.findById(1L)).thenReturn(Optional.of(a));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.delete("hrB@test.com", 1L));
        verify(announcementRepo, never()).delete(any());
    }

    @Test
    void create_setsCreatedByToActor() {
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        CreateAnnouncementRequest req = new CreateAnnouncementRequest();
        req.setTitle("New draft");
        req.setBody("body");

        AnnouncementResponse result = service.create("hrA@test.com", req);

        assertEquals(hrAdminAId, result.getCreatedBy());
        assertFalse(result.isPublished());
    }

    // ── Audience: each person reads only what is addressed to them ─────────

    private Announcement forAudience(Long id, String audience) {
        Announcement a = published(id, hrAdminAId);
        a.setAudience(audience);
        return a;
    }

    @Test
    void listPublished_showsOnlyAnnouncementsAddressedToTheViewersRoles() {
        when(announcementRepo.findPublished(any())).thenReturn(List.of(
                forAudience(1L, "ALL"), forAudience(2L, "All Employees"), forAudience(3L, "EMPLOYEE,HR_ADMIN"),
                forAudience(4L, "MANAGER,HR_ADMIN"), forAudience(5L, "SUPER_ADMIN"), forAudience(6L, "Somebody")));
        when(userRepo.findByEmail("e@test.com")).thenReturn(Optional.of(user(UUID.randomUUID(), "e@test.com", "EMPLOYEE")));
        when(userRepo.findByEmail("m@test.com")).thenReturn(Optional.of(user(UUID.randomUUID(), "m@test.com", "MANAGER")));
        when(userRepo.findByEmail("c@test.com")).thenReturn(Optional.of(user(UUID.randomUUID(), "c@test.com", "CUSTOM_ROLE")));

        assertEquals(List.of(1L, 2L, 3L), ids(service.listPublished("e@test.com")));
        assertEquals(List.of(1L, 2L, 3L, 4L), ids(service.listPublished("m@test.com")));
        assertEquals(List.of(1L, 2L, 3L), ids(service.listPublished("c@test.com")), "a custom role counts as an employee");
        assertEquals(List.of(1L, 2L, 3L, 4L), ids(service.listPublished("hrA@test.com")));
        assertEquals(List.of(1L, 2L, 3L, 5L), ids(service.listPublished("super@test.com")));
    }

    private static List<Long> ids(List<AnnouncementResponse> list) {
        return list.stream().map(AnnouncementResponse::getId).toList();
    }

    // ── Publishing tells exactly the audience, once ─────────

    private CreateAnnouncementRequest newAnnouncement(String audience, boolean publishNow, Instant scheduledFor) {
        CreateAnnouncementRequest req = new CreateAnnouncementRequest();
        req.setTitle("Town hall");
        req.setBody("Friday at 4");
        req.setAudience(audience);
        req.setPublishNow(publishNow);
        req.setScheduledFor(scheduledFor);
        return req;
    }

    @Test
    void create_publishedNow_notifiesExactlyTheAudience() {
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        List<UUID> managers = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(userRepo.findCurrentUserIdsByRoleCodes(Set.of("MANAGER"))).thenReturn(managers);

        service.create("hrA@test.com", newAnnouncement("MANAGER", true, null));

        verify(notificationService).sendToAll(eq(managers), eq("ANNOUNCEMENT"), any(), eq("Town hall"), eq("/my-documents?tab=announcements"));
        verify(userRepo, never()).findCurrentUserIds();
    }

    @Test
    void create_scheduled_waitsAndNotifiesNobody_andRefusesAPastTime() {
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        Instant tomorrow = Instant.now().plusSeconds(86_400);

        AnnouncementResponse a = service.create("hrA@test.com", newAnnouncement("ALL", false, tomorrow));

        assertFalse(a.isPublished());
        assertEquals(tomorrow, a.getScheduledFor());
        verifyNoInteractions(notificationService);
        assertThrows(IllegalArgumentException.class,
                () -> service.create("hrA@test.com", newAnnouncement("ALL", false, Instant.now().minusSeconds(60))));
        assertThrows(IllegalArgumentException.class, () -> service.create("hrA@test.com", newAnnouncement("BOARD", true, null)));
    }

    @Test
    void publishScheduled_notifiesOnlyWhenThisCallPublishedIt() {
        Announcement a = draft(7L, hrAdminAId);
        List<UUID> everyone = List.of(UUID.randomUUID());
        lenient().when(announcementRepo.findById(7L)).thenReturn(Optional.of(a));
        lenient().when(userRepo.findCurrentUserIds()).thenReturn(everyone);
        when(announcementRepo.claimPublish(eq(7L), any())).thenReturn(1, 0);

        assertTrue(service.publishScheduled(7L, Instant.now()));
        assertFalse(service.publishScheduled(7L, Instant.now()));

        verify(notificationService, times(1)).sendToAll(eq(everyone), any(), any(), any(), any());
    }

    @Test
    void publish_again_doesNotNotifyTwice() {
        when(announcementRepo.findById(8L)).thenReturn(Optional.of(published(8L, hrAdminAId)));
        when(announcementRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.publish("hrA@test.com", 8L);

        verifyNoInteractions(notificationService);
    }
}
