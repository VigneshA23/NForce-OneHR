package com.nforce.onehr.service;

import com.nforce.onehr.dto.doc.*;
import com.nforce.onehr.entity.Announcement;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AnnouncementRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.util.RoleUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AnnouncementService {

    // announcements:VIEW/CREATE/EDIT/DELETE are seeded to exactly HR_ADMIN + SUPER_ADMIN (V225) — the
    // set the old ADMIN_ROLES check named. MANAGE_ANY (V237) is seeded to SUPER_ADMIN only — the old
    // isSuperAdmin override: see others' drafts and act on another author's announcement.
    private static final String MANAGE_ANY = "announcements:CONFIGURE:ALL";

    /** The audiences the form offers. EMPLOYEE is everyone, as for policies (PolicyService). */
    private static final Set<String> AUDIENCE_ROLES = PolicyService.ALL_ROLE_CODES;
    /** A scheduled announcement missed by more than this (e.g. an old draft) is left for its author to publish. */
    private static final Duration SCHEDULE_CATCH_UP = Duration.ofDays(2);
    static final String LINK = "/my-documents?tab=announcements";

    private final AnnouncementRepository announcementRepo;
    private final UserRepository userRepo;
    private final EffectivePermissionService effectivePermissionService;
    private final NotificationService notificationService;

    /** What this person reads on My Documents: published announcements addressed to one of their roles. */
    @Transactional(readOnly = true)
    public List<AnnouncementResponse> listPublished(String viewerEmail) {
        Set<String> viewerRoles = RoleUtils.effectiveRoleCodes(requireUser(viewerEmail).getRoles());
        return announcementRepo.findPublished(Instant.now()).stream()
                .filter(a -> isForEveryone(a.getAudience()) || audienceRoles(a.getAudience()).stream().anyMatch(viewerRoles::contains))
                .map(AnnouncementResponse::from)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<AnnouncementResponse> listAll(String actorEmail) {
        User actor = requireAuthority(actorEmail, "announcements:VIEW:ALL");
        boolean manageAny = canManageAny(actor);
        return announcementRepo.findAllByOrderByCreatedAtDesc().stream()
                .filter(a -> a.getPublishedAt() != null || manageAny || actor.getId().equals(a.getCreatedBy()))
                .map(AnnouncementResponse::from)
                .collect(Collectors.toList());
    }

    @Transactional
    public AnnouncementResponse create(String actorEmail, CreateAnnouncementRequest req) {
        User actor = requireAuthority(actorEmail, "announcements:CREATE:ALL");
        requireKnownAudience(req.getAudience());
        if (!req.isPublishNow()) requireFutureSchedule(req.getScheduledFor());
        Announcement a = Announcement.builder()
                .title(req.getTitle())
                .body(req.getBody())
                .audience(req.getAudience() != null ? req.getAudience() : "All Employees")
                .scheduledFor(req.isPublishNow() ? null : req.getScheduledFor())
                .publishedAt(req.isPublishNow() ? Instant.now() : null)
                .createdBy(actor.getId())
                .build();
        a = announcementRepo.save(a);
        if (a.getPublishedAt() != null) notifyAudience(a);
        return AnnouncementResponse.from(a);
    }

    @Transactional
    public AnnouncementResponse publish(String actorEmail, Long id) {
        User actor = requireAuthority(actorEmail, "announcements:EDIT:ALL");
        Announcement a = findOwned(actor, id);
        Instant now = Instant.now();
        boolean first = a.getPublishedAt() == null && announcementRepo.claimPublish(id, now) == 1;
        a.setPublishedAt(now);
        a.setActive(true);
        a = announcementRepo.save(a);
        if (first) notifyAudience(a);
        return AnnouncementResponse.from(a);
    }

    /** Ids of the scheduled announcements to publish now (AnnouncementPublishScheduler). */
    @Transactional(readOnly = true)
    public List<Long> dueScheduled(Instant now) {
        return announcementRepo.findDueScheduled(now, now.minus(SCHEDULE_CATCH_UP));
    }

    /** Publishes one due announcement and tells its audience; false when someone published it first. */
    @Transactional
    public boolean publishScheduled(Long id, Instant now) {
        if (announcementRepo.claimPublish(id, now) != 1) return false;
        announcementRepo.findById(id).ifPresent(this::notifyAudience);
        return true;
    }

    @Transactional
    public AnnouncementResponse update(String actorEmail, Long id, UpdateAnnouncementRequest req) {
        User actor = requireAuthority(actorEmail, "announcements:EDIT:ALL");
        Announcement a = findOwned(actor, id);
        if (req.getTitle() != null && !req.getTitle().isBlank()) a.setTitle(req.getTitle());
        if (req.getBody() != null && !req.getBody().isBlank()) a.setBody(req.getBody());
        if (req.getAudience() != null && !req.getAudience().isBlank()) {
            if (!req.getAudience().equals(a.getAudience())) requireKnownAudience(req.getAudience());
            a.setAudience(req.getAudience());
        }
        if (a.getPublishedAt() == null) {
            if (req.isClearSchedule()) {
                a.setScheduledFor(null);
            } else if (req.getScheduledFor() != null && !req.getScheduledFor().equals(a.getScheduledFor())) {
                requireFutureSchedule(req.getScheduledFor());
                a.setScheduledFor(req.getScheduledFor());
            }
        }
        return AnnouncementResponse.from(announcementRepo.save(a));
    }

    @Transactional
    public AnnouncementResponse deactivate(String actorEmail, Long id) {
        User actor = requireAuthority(actorEmail, "announcements:EDIT:ALL");
        Announcement a = findOwned(actor, id);
        a.setActive(false);
        return AnnouncementResponse.from(announcementRepo.save(a));
    }

    @Transactional
    public AnnouncementResponse reactivate(String actorEmail, Long id) {
        User actor = requireAuthority(actorEmail, "announcements:EDIT:ALL");
        Announcement a = findOwned(actor, id);
        a.setActive(true);
        return AnnouncementResponse.from(announcementRepo.save(a));
    }

    @Transactional
    public void delete(String actorEmail, Long id) {
        User actor = requireAuthority(actorEmail, "announcements:DELETE:ALL");
        Announcement a = findOwned(actor, id);
        announcementRepo.delete(a);
    }

    // Sent once the announcement is committed, as one batch: the audience can be the whole company.
    private void notifyAudience(Announcement a) {
        List<UUID> recipients = isForEveryone(a.getAudience())
                ? userRepo.findCurrentUserIds()
                : userRepo.findCurrentUserIdsByRoleCodes(audienceRoles(a.getAudience()));
        String title = a.getTitle();
        AuditService.afterCommit(() -> notificationService.sendToAll(recipients, "ANNOUNCEMENT",
                "New announcement", title, LINK));
    }

    private static boolean isForEveryone(String audience) {
        return audience == null || audience.isBlank() || audience.equalsIgnoreCase("ALL")
                || audience.equalsIgnoreCase("All Employees") || audienceRoles(audience).contains("EMPLOYEE");
    }

    private static Set<String> audienceRoles(String audience) {
        return Arrays.stream(audience.split(",")).map(String::trim).collect(Collectors.toSet());
    }

    private static void requireKnownAudience(String audience) {
        if (!isForEveryone(audience) && !AUDIENCE_ROLES.containsAll(audienceRoles(audience))) {
            throw new IllegalArgumentException("Unknown audience: " + audience);
        }
    }

    private static void requireFutureSchedule(Instant scheduledFor) {
        if (scheduledFor != null && !scheduledFor.isAfter(Instant.now())) {
            throw new IllegalArgumentException("Choose a publishing time in the future");
        }
    }

    private User requireUser(String email) {
        return userRepo.findByEmail(email)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + email));
    }

    private User requireAuthority(String email, String authority) {
        User u = requireUser(email);
        if (!effectivePermissionService.hasAuthority(u, authority)) {
            throw new AccessDeniedException("Access denied");
        }
        return u;
    }

    private boolean canManageAny(User u) {
        return effectivePermissionService.hasAuthority(u, MANAGE_ANY);
    }

    // Only the creator may act on their own announcement (draft or published) — a holder of
    // MANAGE_ANY (Super Admin by default) overrides this, e.g. to edit/delete an announcement left behind by
    // an HR Admin no longer with the org.
    private Announcement findOwned(User actor, Long id) {
        Announcement a = announcementRepo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Announcement not found: " + id));
        if (!actor.getId().equals(a.getCreatedBy()) && !canManageAny(actor)) {
            throw new AccessDeniedException("Access denied");
        }
        return a;
    }
}
