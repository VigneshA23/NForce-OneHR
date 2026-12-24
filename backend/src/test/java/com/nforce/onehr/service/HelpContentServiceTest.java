package com.nforce.onehr.service;

import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import com.nforce.onehr.dto.helpcontent.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Pure Mockito unit tests — same isolation approach as {@code HelpdeskServiceTest}. Specification
 * based filtering (listPublished/listAll) is thin Spring Data plumbing not meaningfully testable
 * against a mock repository, so these focus on authorization guards, the six-status lifecycle
 * transitions, approver resolution, and the approval-attempt audit trail — the module's actual
 * logic.
 */
@ExtendWith(MockitoExtension.class)
class HelpContentServiceTest {

    @Mock private HelpContentRepository repo;
    @Mock private HelpContentAttachmentRepository attachmentRepo;
    @Mock private HelpContentAudienceRepository audienceRepo;
    @Mock private HelpContentApprovalRepository approvalRepo;
    @Mock private HelpContentApprovalAttachmentRepository approvalAttachmentRepo;
    @Mock private EmployeeManagerHistoryRepository managerHistoryRepo;
    @Mock private NotificationService notificationService;
    @Mock private UserRepository userRepo;
    @Mock private EmployeeRepository employeeRepo;

    @Spy private EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService(java.util.Map.of(
            "CUSTOM_CONTENT_AUTHOR", java.util.Map.of("hr_help_content:CREATE", "ALL"),
            "CUSTOM_CONTENT_APPROVER", java.util.Map.of("hr_help_content:APPROVE", "ALL"),
            "CUSTOM_CONTENT_EDIT_APPROVER", java.util.Map.of("hr_help_content:EDIT", "ALL", "hr_help_content:APPROVE", "ALL"),
            "CUSTOM_CONTENT_VIEWER", java.util.Map.of("hr_help_content:VIEW", "ALL"),
            "CUSTOM_TEAM_APPROVER", java.util.Map.of("hr_help_content:APPROVE", "TEAM"),
            "CUSTOM_OTHER", java.util.Map.of("helpdesk:VIEW", "ALL")));
    @Mock private com.nforce.onehr.service.revert.RevertJournal revertJournal;
    @InjectMocks private HelpContentService service;

    private final UUID employeeId = UUID.randomUUID();
    private final UUID hrAdminId = UUID.randomUUID();
    private final UUID otherAdminId = UUID.randomUUID();
    private final UUID superAdminId = UUID.randomUUID();
    private final String employeeEmail = "employee@test.com";
    private final String hrAdminEmail = "hr@test.com";
    private final String otherAdminEmail = "hr2@test.com";
    private final String superAdminEmail = "sa@test.com";

    private User employeeUser;
    private User hrAdminUser;
    private User otherAdminUser;
    private User superAdminUser;

    @BeforeEach
    void setUp() {
        employeeUser = User.builder().id(employeeId).email(employeeEmail).active(true)
                .roles(Set.of(Role.builder().code("EMPLOYEE").build())).build();
        hrAdminUser = User.builder().id(hrAdminId).email(hrAdminEmail).active(true)
                .roles(Set.of(Role.builder().code("HR_ADMIN").build())).build();
        // A second HR Admin, unrelated to any content created by hrAdminUser — used to prove
        // creation access alone never grants ownership of another admin's draft.
        otherAdminUser = User.builder().id(otherAdminId).email(otherAdminEmail).active(true)
                .roles(Set.of(Role.builder().code("HR_ADMIN").build())).build();
        // Super Admin gets no blanket bypass of draft ownership either (unlike its fallback
        // approval-center authority elsewhere in this service).
        superAdminUser = User.builder().id(superAdminId).email(superAdminEmail).active(true)
                .roles(Set.of(Role.builder().code("SUPER_ADMIN").build())).build();

        lenient().when(employeeRepo.findById(any())).thenReturn(Optional.empty());
        lenient().when(userRepo.findById(employeeId)).thenReturn(Optional.of(employeeUser));
        lenient().when(userRepo.findById(hrAdminId)).thenReturn(Optional.of(hrAdminUser));
        lenient().when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        lenient().when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        lenient().when(userRepo.findByEmail(otherAdminEmail)).thenReturn(Optional.of(otherAdminUser));
        lenient().when(userRepo.findByEmail(superAdminEmail)).thenReturn(Optional.of(superAdminUser));
        // No audience rows by default anywhere — "visible to everyone", same as this feature's
        // pre-existing unfiltered behavior. Tests exercising audience targeting override this.
        lenient().when(audienceRepo.findByContentId(any())).thenReturn(List.of());
        lenient().when(repo.save(any(HelpContent.class))).thenAnswer(inv -> {
            HelpContent c = inv.getArgument(0);
            if (c.getId() == null) c.setId(UUID.randomUUID());
            return c;
        });
        lenient().when(attachmentRepo.save(any(HelpContentAttachment.class))).thenAnswer(inv -> {
            HelpContentAttachment a = inv.getArgument(0);
            if (a.getId() == null) a.setId(UUID.randomUUID());
            return a;
        });
        lenient().when(audienceRepo.save(any(HelpContentAudience.class))).thenAnswer(inv -> {
            HelpContentAudience a = inv.getArgument(0);
            if (a.getId() == null) a.setId(UUID.randomUUID());
            return a;
        });
        lenient().when(approvalRepo.save(any(HelpContentApproval.class))).thenAnswer(inv -> {
            HelpContentApproval a = inv.getArgument(0);
            if (a.getId() == null) a.setId(UUID.randomUUID());
            return a;
        });
    }

    /** Fallback-approver lookup: the active holders of hr_help_content:APPROVE:ALL, resolved to users. */
    private void stubFallbackApprovers(User... holders) {
        Set<UUID> ids = new java.util.LinkedHashSet<>();
        for (User u : holders) ids.add(u.getId());
        doReturn(ids).when(effectivePermissionService).activeUserIdsWithAuthority("hr_help_content", "APPROVE", "ALL");
        when(userRepo.findAllById(ids)).thenReturn(List.of(holders));
    }

    private static User customUser(String roleCode) {
        return User.builder().id(UUID.randomUUID()).email(roleCode.toLowerCase() + "@test.com").active(true)
                .roles(Set.of(Role.builder().id(100).code(roleCode).displayName(roleCode).build())).build();
    }

    private HelpContent faq() {
        return HelpContent.builder().id(UUID.randomUUID()).type(HelpContentType.FAQ.name())
                .title("How do I apply for leave?").createdBy(hrAdminId).build(); // status defaults to DRAFT
    }

    private static PublishRequest publishRequest(String... audiences) {
        PublishRequest req = new PublishRequest();
        req.setAudience(audiences.length == 0 ? null : List.of(audiences));
        return req;
    }

    private static String sha256(byte[] data) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ── Creation (role-gated, starts DRAFT) ─────────────────────

    @Test
    void create_asEmployee_isDenied() {
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        CreateHelpContentRequest req = new CreateHelpContentRequest();
        req.setType("FAQ");
        req.setTitle("x");

        assertThrows(AccessDeniedException.class, () -> service.create(req, employeeEmail));
        verify(repo, never()).save(any());
    }

    @Test
    void create_asHrAdmin_startsAsDraft() {
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        CreateHelpContentRequest req = new CreateHelpContentRequest();
        req.setType("GUIDE");
        req.setTitle("Leave Policy");

        HelpContentDetailDto detail = service.create(req, hrAdminEmail);

        assertEquals("GUIDE", detail.getType());
        assertEquals("DRAFT", detail.getStatus());
    }

    @Test
    void create_withInvalidType_isRejected() {
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        CreateHelpContentRequest req = new CreateHelpContentRequest();
        req.setType("NOT_A_TYPE");
        req.setTitle("x");

        assertThrows(IllegalArgumentException.class, () -> service.create(req, hrAdminEmail));
        verify(repo, never()).save(any());
    }

    @Test
    void create_asHrAdmin_faqSucceeds() {
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        CreateHelpContentRequest req = new CreateHelpContentRequest();
        req.setType("FAQ");
        req.setTitle("How do I apply for leave?");

        HelpContentDetailDto detail = service.create(req, hrAdminEmail);

        assertEquals("FAQ", detail.getType());
        assertEquals("DRAFT", detail.getStatus());
    }

    @Test
    void create_withType_QUICK_HELP_isRejected() {
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        CreateHelpContentRequest req = new CreateHelpContentRequest();
        req.setType("QUICK_HELP");
        req.setTitle("x");

        assertThrows(IllegalArgumentException.class, () -> service.create(req, hrAdminEmail));
        verify(repo, never()).save(any());
    }

    @Test
    void create_withType_DOCUMENT_isRejected() {
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        CreateHelpContentRequest req = new CreateHelpContentRequest();
        req.setType("DOCUMENT");
        req.setTitle("x");

        assertThrows(IllegalArgumentException.class, () -> service.create(req, hrAdminEmail));
        verify(repo, never()).save(any());
    }

    // ── Draft visibility: private to its creator (ONEHR-505) ────
    //
    // getForAdmin is the single-item admin read path; listAll's own DRAFT-vs-creator filtering
    // is Specification-based and covered separately by HelpContentSpecificationsTest (a real
    // JPA context), consistent with this suite's stated avoidance of testing Specification
    // composition against mocks.

    @Test
    void getForAdmin_ownDraft_isVisibleToCreator() {
        HelpContent draft = faq(); // createdBy = hrAdminId, status defaults to DRAFT
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));

        HelpContentDetailDto detail = service.getForAdmin(draft.getId(), hrAdminEmail);

        assertEquals(draft.getId(), detail.getId());
        assertEquals("DRAFT", detail.getStatus());
    }

    @Test
    void getForAdmin_anotherAdminsDraft_isNotExposed() {
        UUID otherAdminId = UUID.randomUUID();
        String otherAdminEmail = "hr2@test.com";
        User otherAdmin = User.builder().id(otherAdminId).email(otherAdminEmail).active(true)
                .roles(Set.of(Role.builder().code("HR_ADMIN").build())).build();
        when(userRepo.findByEmail(otherAdminEmail)).thenReturn(Optional.of(otherAdmin));

        HelpContent draft = faq(); // createdBy = hrAdminId, not otherAdminId
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));

        assertThrows(NoSuchElementException.class, () -> service.getForAdmin(draft.getId(), otherAdminEmail));
    }

    @Test
    void getForAdmin_anotherAdminsDraft_isNotExposedEvenToSuperAdmin() {
        // Creation access (or SUPER_ADMIN itself) does not imply access to another user's draft —
        // only the resolved approver/creator/submit-for-review flow does, and this content was
        // never submitted.
        UUID superAdminId = UUID.randomUUID();
        String superAdminEmail = "sa@test.com";
        User superAdmin = User.builder().id(superAdminId).email(superAdminEmail).active(true)
                .roles(Set.of(Role.builder().code("SUPER_ADMIN").build())).build();
        when(userRepo.findByEmail(superAdminEmail)).thenReturn(Optional.of(superAdmin));

        HelpContent draft = faq(); // createdBy = hrAdminId
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));

        assertThrows(NoSuchElementException.class, () -> service.getForAdmin(draft.getId(), superAdminEmail));
    }

    @Test
    void getForAdmin_anotherAdminsPublishedContent_remainsVisible() {
        // Existing published-content visibility must be unaffected — only DRAFT is restricted.
        UUID otherAdminId = UUID.randomUUID();
        String otherAdminEmail = "hr2@test.com";
        User otherAdmin = User.builder().id(otherAdminId).email(otherAdminEmail).active(true)
                .roles(Set.of(Role.builder().code("HR_ADMIN").build())).build();
        when(userRepo.findByEmail(otherAdminEmail)).thenReturn(Optional.of(otherAdmin));

        HelpContent published = HelpContent.builder().id(UUID.randomUUID()).type(HelpContentType.FAQ.name())
                .title("Published FAQ").status("PUBLISHED").createdBy(hrAdminId).build();
        when(repo.findById(published.getId())).thenReturn(Optional.of(published));

        HelpContentDetailDto detail = service.getForAdmin(published.getId(), otherAdminEmail);

        assertEquals(published.getId(), detail.getId());
        assertEquals("PUBLISHED", detail.getStatus());
    }

    @Test
    void getForAdmin_anotherAdminsPendingApprovalContent_remainsVisible() {
        // The existing submit-for-review visibility (any admin can see submitted content in the
        // shared queue) is an intentional, preserved exception to creator-only visibility.
        UUID otherAdminId = UUID.randomUUID();
        String otherAdminEmail = "hr2@test.com";
        User otherAdmin = User.builder().id(otherAdminId).email(otherAdminEmail).active(true)
                .roles(Set.of(Role.builder().code("HR_ADMIN").build())).build();
        when(userRepo.findByEmail(otherAdminEmail)).thenReturn(Optional.of(otherAdmin));

        HelpContent pending = HelpContent.builder().id(UUID.randomUUID()).type(HelpContentType.FAQ.name())
                .title("Submitted FAQ").status("PENDING_APPROVAL").createdBy(hrAdminId).build();
        when(repo.findById(pending.getId())).thenReturn(Optional.of(pending));

        HelpContentDetailDto detail = service.getForAdmin(pending.getId(), otherAdminEmail);

        assertEquals(pending.getId(), detail.getId());
        assertEquals("PENDING_APPROVAL", detail.getStatus());
    }

    // ── Draft ownership: mutation authorization (residual fix, ONEHR-465/505 follow-up) ────
    //
    // getForAdmin's creator-only gate (above) also governs every mutation entry point that
    // accepts a raw content id, via the shared #assertDraftOwner check — verified below for
    // every write path that can reach a DRAFT (update/submit/delete/attachment mutations).
    // withdraw is NOT covered here: it only ever operates on PENDING_APPROVAL content (never
    // DRAFT — see its own status guard), and its pre-existing creator-or-SuperAdmin check (see
    // withdraw_byNonAuthor_isDenied above) is untouched, intentional workflow.

    @Test
    void update_anotherAdminsDraft_isRejected() {
        HelpContent draft = faq(); // createdBy = hrAdminId
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));
        UpdateHelpContentRequest req = new UpdateHelpContentRequest();
        req.setTitle("Hijacked title");

        assertThrows(NoSuchElementException.class, () -> service.update(draft.getId(), req, otherAdminEmail));
        verify(repo, never()).save(argThat(c -> "Hijacked title".equals(c.getTitle())));
    }

    @Test
    void update_anotherAdminsDraft_isRejectedEvenForSuperAdmin() {
        // Creation access (or SUPER_ADMIN itself) does not imply ownership of another user's draft.
        HelpContent draft = faq();
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));
        UpdateHelpContentRequest req = new UpdateHelpContentRequest();
        req.setTitle("Hijacked title");

        assertThrows(NoSuchElementException.class, () -> service.update(draft.getId(), req, superAdminEmail));
    }

    @Test
    void update_ownDraft_stillSucceeds() {
        // Regression guard: the new ownership check must not block the legitimate creator.
        HelpContent draft = faq();
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));
        UpdateHelpContentRequest req = new UpdateHelpContentRequest();
        req.setTitle("Creator's own edit");

        HelpContentDetailDto result = service.update(draft.getId(), req, hrAdminEmail);

        assertEquals("Creator's own edit", result.getTitle());
    }

    @Test
    void editingAnotherAdminsPublishedContent_remainsAllowed() {
        // Existing shared-authority behavior for non-DRAFT content must be unaffected: any admin
        // may edit PUBLISHED content (forking a new draft revision) even though they didn't
        // create the original — only a DRAFT is creator-locked.
        HelpContent published = HelpContent.builder().id(UUID.randomUUID()).type(HelpContentType.FAQ.name())
                .title("Original").status("PUBLISHED").createdBy(hrAdminId).build();
        when(repo.findById(published.getId())).thenReturn(Optional.of(published));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(published.getId())).thenReturn(List.of());
        UpdateHelpContentRequest req = new UpdateHelpContentRequest();
        req.setTitle("Edited by another admin");

        HelpContentDetailDto revision = service.update(published.getId(), req, otherAdminEmail);

        assertEquals("DRAFT", revision.getStatus());
        assertNotEquals(published.getId(), revision.getId());
    }

    @Test
    void submit_anotherAdminsDraft_isRejected() {
        HelpContent draft = faq();
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));

        assertThrows(NoSuchElementException.class, () -> service.submit(draft.getId(), otherAdminEmail));
        verify(approvalRepo, never()).save(any());
    }

    @Test
    void delete_anotherAdminsDraft_isRejected() {
        HelpContent draft = faq();
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));

        assertThrows(NoSuchElementException.class, () -> service.delete(draft.getId(), otherAdminEmail));
        verify(repo, never()).delete(any(HelpContent.class));
    }

    @Test
    void delete_anotherAdminsDraft_isRejectedEvenForSuperAdmin() {
        HelpContent draft = faq();
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));

        assertThrows(NoSuchElementException.class, () -> service.delete(draft.getId(), superAdminEmail));
    }

    @Test
    void addAttachment_toAnotherAdminsDraft_isRejected() throws IOException {
        HelpContent draft = faq();
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));
        MockMultipartFile file = new MockMultipartFile("file", "doc.pdf", "application/pdf", "hi".getBytes());

        assertThrows(NoSuchElementException.class, () -> service.addAttachment(draft.getId(), file, otherAdminEmail));
        verify(attachmentRepo, never()).save(any());
    }

    @Test
    void removeAttachment_fromAnotherAdminsDraft_isRejected() {
        HelpContent draft = faq();
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));

        assertThrows(NoSuchElementException.class,
                () -> service.removeAttachment(draft.getId(), UUID.randomUUID(), otherAdminEmail));
    }

    // ── Submission & approver resolution ────────────────────────

    @Test
    void submit_fromDraft_resolvesDirectActiveManagerAndCreatesFirstAttempt() {
        HelpContent content = faq();
        UUID managerId = UUID.randomUUID();
        User manager = User.builder().id(managerId).email("manager@test.com").active(true)
                .roles(Set.of(Role.builder().code("MANAGER").build())).build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId())).thenReturn(List.of());
        when(approvalRepo.countByContentId(content.getId())).thenReturn(0L);
        when(managerHistoryRepo.findByEmployeeUserIdAndEffectiveToIsNull(hrAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(hrAdminId).managerUserId(managerId).build()));
        when(userRepo.findById(managerId)).thenReturn(Optional.of(manager));

        HelpContentDetailDto result = service.submit(content.getId(), hrAdminEmail);

        assertEquals("PENDING_APPROVAL", result.getStatus());
        ArgumentCaptor<HelpContentApproval> captor = ArgumentCaptor.forClass(HelpContentApproval.class);
        verify(approvalRepo).save(captor.capture());
        assertEquals(managerId, captor.getValue().getApproverId());
        assertEquals(1, captor.getValue().getAttemptNumber());
        assertEquals("PENDING", captor.getValue().getStatus());
        verify(notificationService).send(eq(managerId), eq("HELP_CONTENT_SUBMITTED"), any(), any(), any());
    }

    @Test
    void submit_withInactiveDirectManager_walksUpToNextActiveManager() {
        HelpContent content = faq();
        UUID inactiveMgrId = UUID.randomUUID();
        UUID activeMgrId = UUID.randomUUID();
        User inactiveMgr = User.builder().id(inactiveMgrId).email("inactive@test.com").active(false).build();
        User activeMgr = User.builder().id(activeMgrId).email("active@test.com").active(true)
                .roles(Set.of(Role.builder().code("MANAGER").build())).build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId())).thenReturn(List.of());
        when(approvalRepo.countByContentId(content.getId())).thenReturn(0L);
        when(managerHistoryRepo.findByEmployeeUserIdAndEffectiveToIsNull(hrAdminId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(hrAdminId).managerUserId(inactiveMgrId).build()));
        when(managerHistoryRepo.findByEmployeeUserIdAndEffectiveToIsNull(inactiveMgrId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(inactiveMgrId).managerUserId(activeMgrId).build()));
        when(userRepo.findById(inactiveMgrId)).thenReturn(Optional.of(inactiveMgr));
        when(userRepo.findById(activeMgrId)).thenReturn(Optional.of(activeMgr));

        service.submit(content.getId(), hrAdminEmail);

        ArgumentCaptor<HelpContentApproval> captor = ArgumentCaptor.forClass(HelpContentApproval.class);
        verify(approvalRepo).save(captor.capture());
        assertEquals(activeMgrId, captor.getValue().getApproverId());
    }

    @Test
    void submit_withNoManagerInChain_fallsBackToActiveSuperAdmin() {
        HelpContent content = faq();
        UUID superAdminId = UUID.randomUUID();
        User superAdmin = User.builder().id(superAdminId).email("sa@test.com").active(true)
                .roles(Set.of(Role.builder().code("SUPER_ADMIN").build())).build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId())).thenReturn(List.of());
        when(approvalRepo.countByContentId(content.getId())).thenReturn(0L);
        when(managerHistoryRepo.findByEmployeeUserIdAndEffectiveToIsNull(hrAdminId)).thenReturn(Optional.empty());
        stubFallbackApprovers(superAdmin);

        service.submit(content.getId(), hrAdminEmail);

        ArgumentCaptor<HelpContentApproval> captor = ArgumentCaptor.forClass(HelpContentApproval.class);
        verify(approvalRepo).save(captor.capture());
        assertEquals(superAdminId, captor.getValue().getApproverId());
    }

    @Test
    void submit_notFromDraft_isRejected() {
        HelpContent content = faq();
        content.setStatus("PENDING_APPROVAL");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(AccessDeniedException.class, () -> service.submit(content.getId(), hrAdminEmail));
    }

    // ── Pending approval is locked ───────────────────────────────

    @Test
    void update_neverChangesType() {
        HelpContent content = faq(); // type = FAQ, status defaults to DRAFT
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        UpdateHelpContentRequest req = new UpdateHelpContentRequest(); // no type field exists on this DTO
        req.setTitle("Updated title");

        HelpContentDetailDto result = service.update(content.getId(), req, hrAdminEmail);

        assertEquals("FAQ", result.getType());
    }

    @Test
    void update_onPendingApprovalContent_isLocked() {
        HelpContent content = faq();
        content.setStatus("PENDING_APPROVAL");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        UpdateHelpContentRequest req = new UpdateHelpContentRequest();
        req.setTitle("x");

        assertThrows(AccessDeniedException.class, () -> service.update(content.getId(), req, hrAdminEmail));
    }

    @Test
    void archive_onPendingApprovalContent_isRejected() {
        HelpContent content = faq();
        content.setStatus("PENDING_APPROVAL");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(AccessDeniedException.class, () -> service.archive(content.getId(), hrAdminEmail));
    }

    @Test
    void delete_onPendingApprovalContent_isRejected() {
        HelpContent content = faq();
        content.setStatus("PENDING_APPROVAL");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(AccessDeniedException.class, () -> service.delete(content.getId(), hrAdminEmail));
    }

    @Test
    void withdraw_fromPendingApproval_returnsToDraftAndStoresReason() {
        HelpContent content = faq();
        content.setStatus("PENDING_APPROVAL");
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(content.getId()).status("PENDING").attemptNumber(1).build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(approvalRepo.findByContentIdAndStatus(content.getId(), "PENDING")).thenReturn(Optional.of(attempt));

        WithdrawRequest req = new WithdrawRequest();
        req.setReason("Need to fix a typo before HR review");

        HelpContentDetailDto result = service.withdraw(content.getId(), req, hrAdminEmail);

        assertEquals("DRAFT", result.getStatus());
        ArgumentCaptor<HelpContentApproval> captor = ArgumentCaptor.forClass(HelpContentApproval.class);
        verify(approvalRepo).save(captor.capture());
        assertEquals("WITHDRAWN", captor.getValue().getStatus());
        assertEquals("Need to fix a typo before HR review", captor.getValue().getWithdrawalReason());
    }

    // ── Reject / Approve ─────────────────────────────────────────

    @Test
    void reject_returnsContentToDraftAndStoresReasonForAuthor() {
        HelpContent content = faq();
        content.setStatus("PENDING_APPROVAL");
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(content.getId()).approverId(hrAdminId).status("PENDING").attemptNumber(1)
                .snapshotTitle(content.getTitle()).build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(approvalRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        RejectRequest req = new RejectRequest();
        req.setReason("Please fix the formatting");

        HelpContentDetailDto result = service.rejectAttempt(attempt.getId(), req, hrAdminEmail);

        assertEquals("DRAFT", result.getStatus());
        assertEquals("Please fix the formatting", result.getRejectionReason());
    }

    @Test
    void approve_setsContentApprovedAndClearsRejectionReason() {
        HelpContent content = faq();
        content.setStatus("PENDING_APPROVAL");
        content.setRejectionReason("old reason from a prior attempt");
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(content.getId()).approverId(hrAdminId).status("PENDING").attemptNumber(2)
                .snapshotTitle(content.getTitle()).build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(approvalRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        HelpContentDetailDto result = service.approveAttempt(attempt.getId(), hrAdminEmail);

        assertEquals("APPROVED", result.getStatus());
        assertNull(result.getRejectionReason());
    }

    @Test
    void approve_byUnrelatedUser_isDenied() {
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(UUID.randomUUID()).approverId(UUID.randomUUID()).status("PENDING").build();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(approvalRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));

        assertThrows(AccessDeniedException.class, () -> service.approveAttempt(attempt.getId(), employeeEmail));
    }

    @Test
    void approve_bySuperAdmin_isAllowedAsFallbackAuthorityEvenIfNotTheResolvedApprover() {
        UUID superAdminId = UUID.randomUUID();
        String superAdminEmail = "sa2@test.com";
        User superAdminUser = User.builder().id(superAdminId).email(superAdminEmail)
                .roles(Set.of(Role.builder().code("SUPER_ADMIN").build())).build();
        HelpContent content = faq();
        content.setStatus("PENDING_APPROVAL");
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(content.getId()).approverId(UUID.randomUUID()).status("PENDING").attemptNumber(1)
                .snapshotTitle(content.getTitle()).build();

        when(userRepo.findByEmail(superAdminEmail)).thenReturn(Optional.of(superAdminUser));
        when(approvalRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        HelpContentDetailDto result = service.approveAttempt(attempt.getId(), superAdminEmail);

        assertEquals("APPROVED", result.getStatus());
    }

    @Test
    void approve_byTheAuthorWhoSubmittedIt_isDeniedEvenIfSuperAdmin() {
        HelpContent content = faq();
        content.setStatus("PENDING_APPROVAL");
        content.setCreatedBy(hrAdminId);
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(content.getId()).approverId(hrAdminId).submittedBy(hrAdminId).status("PENDING").attemptNumber(1)
                .snapshotTitle(content.getTitle()).build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(approvalRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));

        assertThrows(AccessDeniedException.class, () -> service.approveAttempt(attempt.getId(), hrAdminEmail));
    }

    @Test
    void withdraw_byNonAuthor_isDenied() {
        HelpContent content = faq(); // createdBy = hrAdminId
        content.setStatus("PENDING_APPROVAL");
        UUID otherAdminId = UUID.randomUUID();
        String otherAdminEmail = "other-hr@test.com";
        User otherAdmin = User.builder().id(otherAdminId).email(otherAdminEmail).active(true)
                .roles(Set.of(Role.builder().code("HR_ADMIN").build())).build();

        when(userRepo.findByEmail(otherAdminEmail)).thenReturn(Optional.of(otherAdmin));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        WithdrawRequest req = new WithdrawRequest();
        req.setReason("not my request");

        assertThrows(AccessDeniedException.class, () -> service.withdraw(content.getId(), req, otherAdminEmail));
    }

    @Test
    void resubmission_afterRejection_createsANewAttemptNumber() {
        HelpContent content = faq();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId())).thenReturn(List.of());
        when(managerHistoryRepo.findByEmployeeUserIdAndEffectiveToIsNull(hrAdminId)).thenReturn(Optional.empty());
        stubFallbackApprovers(hrAdminUser);

        when(approvalRepo.countByContentId(content.getId())).thenReturn(0L);
        service.submit(content.getId(), hrAdminEmail); // attempt #1

        HelpContentApproval attempt1 = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(content.getId()).approverId(hrAdminId).status("PENDING").attemptNumber(1)
                .snapshotTitle(content.getTitle()).build();
        when(approvalRepo.findById(attempt1.getId())).thenReturn(Optional.of(attempt1));
        RejectRequest rejectReq = new RejectRequest();
        rejectReq.setReason("needs work");
        service.rejectAttempt(attempt1.getId(), rejectReq, hrAdminEmail); // -> DRAFT

        when(approvalRepo.countByContentId(content.getId())).thenReturn(1L);
        service.submit(content.getId(), hrAdminEmail); // attempt #2

        // 3 saves total: attempt #1 created by submit(), attempt #1 updated to REJECTED by
        // rejectAttempt(), then attempt #2 created by the second submit().
        ArgumentCaptor<HelpContentApproval> captor = ArgumentCaptor.forClass(HelpContentApproval.class);
        verify(approvalRepo, times(3)).save(captor.capture());
        assertEquals(1, captor.getAllValues().get(0).getAttemptNumber());
        assertEquals(2, captor.getAllValues().get(2).getAttemptNumber());
    }

    // ── Publish / Unpublish / Archive / Restore ──────────────────

    @Test
    void publish_fromDraft_isRejected() {
        HelpContent content = faq();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(AccessDeniedException.class, () -> service.publish(content.getId(), publishRequest("EMPLOYEE"), hrAdminEmail));
    }

    @Test
    void publish_fromApproved_succeeds() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        HelpContentDetailDto result = service.publish(content.getId(), publishRequest("EMPLOYEE"), hrAdminEmail);

        assertEquals("PUBLISHED", result.getStatus());
    }

    @Test
    void unpublish_thenPublish_requiresNoNewApproval() {
        HelpContent content = faq();
        content.setStatus("PUBLISHED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        HelpContentDetailDto unpublished = service.unpublish(content.getId(), hrAdminEmail);
        assertEquals("UNPUBLISHED", unpublished.getStatus());

        HelpContentDetailDto republished = service.publish(content.getId(), publishRequest("EMPLOYEE"), hrAdminEmail);
        assertEquals("PUBLISHED", republished.getStatus());
        verifyNoInteractions(approvalRepo);
    }

    // ── Publish audience targeting — chosen at publish time, not on the Add/Edit form ─────

    @Test
    void publish_withNoAudience_isRejected() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(IllegalArgumentException.class, () -> service.publish(content.getId(), publishRequest(), hrAdminEmail));
        verify(audienceRepo, never()).save(any());
    }

    @Test
    void publish_withNullAudienceList_isRejected() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(IllegalArgumentException.class, () -> service.publish(content.getId(), new PublishRequest(), hrAdminEmail));
    }

    @Test
    void publish_withUnknownAudienceCode_isRejected() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(IllegalArgumentException.class, () -> service.publish(content.getId(), publishRequest("SUPER_ADMIN"), hrAdminEmail));
    }

    @Test
    void publish_withDefaultEmployeeOnly_persistsSingleTag() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.publish(content.getId(), publishRequest("EMPLOYEE"), hrAdminEmail);

        verify(audienceRepo).deleteByContentId(content.getId());
        ArgumentCaptor<HelpContentAudience> captor = ArgumentCaptor.forClass(HelpContentAudience.class);
        verify(audienceRepo, times(1)).save(captor.capture());
        assertEquals("EMPLOYEE", captor.getValue().getAudience());
    }

    @Test
    void publish_withMultipleAudiences_persistsAllSelectedTags() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.publish(content.getId(), publishRequest("HR", "ADMIN"), hrAdminEmail);

        ArgumentCaptor<HelpContentAudience> captor = ArgumentCaptor.forClass(HelpContentAudience.class);
        verify(audienceRepo, times(2)).save(captor.capture());
        Set<String> saved = captor.getAllValues().stream().map(HelpContentAudience::getAudience).collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of("HR", "ADMIN"), saved);
    }

    @Test
    void publish_replacesPreviousAudienceSelectionRatherThanMerging() {
        HelpContent content = faq();
        content.setStatus("UNPUBLISHED"); // previously published with some earlier selection
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.publish(content.getId(), publishRequest("MANAGER"), hrAdminEmail);

        verify(audienceRepo).deleteByContentId(content.getId());
        ArgumentCaptor<HelpContentAudience> captor = ArgumentCaptor.forClass(HelpContentAudience.class);
        verify(audienceRepo, times(1)).save(captor.capture());
        assertEquals("MANAGER", captor.getValue().getAudience());
    }

    @Test
    void editingUnpublishedContent_demotesToDraftRequiringApprovalAgain() {
        HelpContent content = faq();
        content.setStatus("UNPUBLISHED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        UpdateHelpContentRequest req = new UpdateHelpContentRequest();
        req.setTitle("Updated while unpublished");

        HelpContentDetailDto result = service.update(content.getId(), req, hrAdminEmail);

        assertEquals("DRAFT", result.getStatus());
        assertEquals(content.getId(), result.getId()); // in-place, no fork — nothing was employee-visible
        assertThrows(AccessDeniedException.class, () -> service.publish(content.getId(), publishRequest("EMPLOYEE"), hrAdminEmail));
    }

    @Test
    void editingApprovedContent_demotesToDraftInPlace() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        UpdateHelpContentRequest req = new UpdateHelpContentRequest();
        req.setTitle("Corrected wording");

        HelpContentDetailDto result = service.update(content.getId(), req, hrAdminEmail);

        assertEquals("DRAFT", result.getStatus());
        assertEquals(content.getId(), result.getId());
    }

    @Test
    void editingPublishedContent_forksNewDraftRevisionAndLeavesOriginalLive() {
        HelpContent published = faq();
        published.setStatus("PUBLISHED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(published.getId())).thenReturn(Optional.of(published));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(published.getId())).thenReturn(List.of());

        UpdateHelpContentRequest req = new UpdateHelpContentRequest();
        req.setTitle("Updated wording for v2");

        HelpContentDetailDto revision = service.update(published.getId(), req, hrAdminEmail);

        assertNotEquals(published.getId(), revision.getId());
        assertEquals("DRAFT", revision.getStatus());
        assertEquals("PUBLISHED", published.getStatus()); // employees still see the old version
    }

    @Test
    void publishingAForkedRevision_archivesTheSupersededOriginal() {
        HelpContent original = faq();
        original.setStatus("PUBLISHED");
        HelpContent revision = HelpContent.builder().id(UUID.randomUUID()).type("FAQ").title("v2")
                .status("APPROVED").supersedesId(original.getId()).createdBy(hrAdminId).build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(revision.getId())).thenReturn(Optional.of(revision));
        when(repo.findById(original.getId())).thenReturn(Optional.of(original));

        HelpContentDetailDto result = service.publish(revision.getId(), publishRequest("EMPLOYEE"), hrAdminEmail);

        assertEquals("PUBLISHED", result.getStatus());
        assertEquals("ARCHIVED", original.getStatus());
    }

    @Test
    void archive_removesContentFromEmployeeVisibility() {
        HelpContent content = faq();
        content.setStatus("PUBLISHED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.archive(content.getId(), hrAdminEmail);

        assertThrows(NoSuchElementException.class, () -> service.getPublished(content.getId(), employeeEmail));
    }

    @Test
    void restore_fromArchived_alwaysReturnsToDraftNeverPublished() {
        HelpContent content = faq();
        content.setStatus("ARCHIVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        HelpContentDetailDto result = service.restore(content.getId(), hrAdminEmail);

        assertEquals("DRAFT", result.getStatus());
    }

    @Test
    void restore_fromNonArchivedStatus_isRejected() {
        HelpContent content = faq();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(AccessDeniedException.class, () -> service.restore(content.getId(), hrAdminEmail));
    }

    // ── Archive / Delete availability per status ───────────────────
    //
    // Business rule: an unapproved DRAFT has nothing worth retaining via archive (delete only);
    // everything except the locked PENDING_APPROVAL stage may be permanently deleted by HR/Super
    // Admin.

    @Test
    void delete_fromDraft_isAllowed() {
        HelpContent content = faq();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.delete(content.getId(), hrAdminEmail);

        verify(repo).delete(content);
    }

    @Test
    void delete_fromPublished_isAllowed() {
        HelpContent content = faq();
        content.setStatus("PUBLISHED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.delete(content.getId(), hrAdminEmail);

        verify(repo).delete(content);
    }

    @Test
    void delete_fromApproved_isAllowed() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.delete(content.getId(), hrAdminEmail);

        verify(repo).delete(content);
    }

    @Test
    void delete_fromUnpublished_isAllowed() {
        HelpContent content = faq();
        content.setStatus("UNPUBLISHED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.delete(content.getId(), hrAdminEmail);

        verify(repo).delete(content);
    }

    @Test
    void archive_fromDraft_isRejected() {
        HelpContent content = faq(); // status defaults to DRAFT
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(AccessDeniedException.class, () -> service.archive(content.getId(), hrAdminEmail));
    }

    @Test
    void archive_fromApproved_isAllowed() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        HelpContentDetailDto result = service.archive(content.getId(), hrAdminEmail);

        assertEquals("ARCHIVED", result.getStatus());
    }

    // ── Employee visibility ───────────────────────────────────────

    @Test
    void getPublished_onApprovedButUnpublishedContent_isInvisibleToEmployees() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertThrows(NoSuchElementException.class, () -> service.getPublished(content.getId(), employeeEmail));
    }

    @Test
    void getPublished_onPublishedContent_isVisible() {
        HelpContent content = faq();
        content.setStatus("PUBLISHED");
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        HelpContentDetailDto detail = service.getPublished(content.getId(), employeeEmail);

        assertEquals(content.getTitle(), detail.getTitle());
    }

    @Test
    void getPublished_untaggedContent_isVisibleToEveryone() {
        HelpContent content = faq();
        content.setStatus("PUBLISHED");
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        // audienceRepo.findByContentId defaults to List.of() in setUp() — no tags at all.

        assertDoesNotThrow(() -> service.getPublished(content.getId(), employeeEmail));
    }

    @Test
    void getPublished_deniesViewerWhoseBucketDoesNotMatchAnyTag() {
        HelpContent content = faq();
        content.setStatus("PUBLISHED");
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(audienceRepo.findByContentId(content.getId()))
                .thenReturn(List.of(HelpContentAudience.builder().contentId(content.getId()).audience("MANAGER").build()));

        assertThrows(NoSuchElementException.class, () -> service.getPublished(content.getId(), employeeEmail));
    }

    @Test
    void getPublished_allowsManagerWhenTaggedManager() {
        HelpContent content = faq();
        content.setStatus("PUBLISHED");
        UUID managerId = UUID.randomUUID();
        String managerEmail = "manager@test.com";
        // Distinct ids — Role's equals/hashCode is id-only (see RoleUtils's class doc), so two
        // transient (unpersisted) Role instances would otherwise both be id=null and compare
        // equal, making Set.of(...) throw "duplicate element" even though the codes differ.
        User managerUser = User.builder().id(managerId).email(managerEmail).active(true)
                .roles(Set.of(Role.builder().id(101).code("EMPLOYEE").build(), Role.builder().id(102).code("MANAGER").build())).build();
        when(userRepo.findByEmail(managerEmail)).thenReturn(Optional.of(managerUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(audienceRepo.findByContentId(content.getId()))
                .thenReturn(List.of(HelpContentAudience.builder().contentId(content.getId()).audience("MANAGER").build()));

        // A manager holds EMPLOYEE too (see UserManagementService#rolesFor), but this asserts
        // the MANAGER-only tag is matched via the MANAGER role specifically, not a hierarchy.
        assertDoesNotThrow(() -> service.getPublished(content.getId(), managerEmail));
    }

    // ── View tracking: opening content increments viewCount; searching/listing never does ──

    @Test
    void trackView_onPublishedFaq_incrementsViewCount() {
        HelpContent content = faq();
        content.setStatus("PUBLISHED");
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.trackView(content.getId(), employeeEmail);

        verify(repo).incrementViewCount(content.getId());
    }

    @Test
    void trackView_onPublishedGuide_incrementsViewCount() {
        HelpContent content = HelpContent.builder().id(UUID.randomUUID()).type("GUIDE")
                .title("Leave Policy").status("PUBLISHED").createdBy(hrAdminId).build();
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.trackView(content.getId(), employeeEmail);

        verify(repo).incrementViewCount(content.getId());
    }

    @Test
    void trackView_onNonPublishedContent_doesNotIncrementViewCount() {
        HelpContent content = faq(); // status defaults to DRAFT
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        service.trackView(content.getId(), employeeEmail);

        verify(repo, never()).incrementViewCount(any());
    }

    @Test
    void trackView_deniedByAudience_doesNotIncrementViewCount() {
        HelpContent content = faq();
        content.setStatus("PUBLISHED");
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(audienceRepo.findByContentId(content.getId()))
                .thenReturn(List.of(HelpContentAudience.builder().contentId(content.getId()).audience("HR").build()));

        service.trackView(content.getId(), employeeEmail);

        verify(repo, never()).incrementViewCount(any());
    }

    @Test
    void listPublished_searchingOrListing_neverIncrementsViewCount() {
        when(repo.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

        service.listPublished(null, null, "leave policy", null, 0, 20, employeeEmail); // simulates a search

        verify(repo, never()).incrementViewCount(any());
    }

    // ── Popularity ranking: featured, then most-viewed, drives employee-facing order ──────

    @Test
    void listPublished_defaultSort_ranksByFeaturedThenViewCountThenDisplayOrderThenCreatedAt() {
        when(repo.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);

        service.listPublished(null, null, null, null, 0, 20, employeeEmail);

        verify(repo).findAll(any(Specification.class), captor.capture());
        List<Sort.Order> orders = captor.getValue().getSort().toList();
        assertEquals(List.of(
                Sort.Order.desc("featured"),
                Sort.Order.desc("viewCount"),
                Sort.Order.asc("displayOrder"),
                Sort.Order.desc("createdAt")
        ), orders);
    }

    @Test
    void listPublished_explicitPopularSort_matchesDefaultSort() {
        when(repo.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

        service.listPublished(null, null, null, null, 0, 20, employeeEmail);       // no sort param at all
        service.listPublished(null, null, null, "popular", 0, 20, employeeEmail);  // explicit "popular"

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(repo, times(2)).findAll(any(Specification.class), captor.capture());
        List<Pageable> calls = captor.getAllValues();
        assertEquals(calls.get(0).getSort(), calls.get(1).getSort());
    }

    @Test
    void listPublished_appliesSameSortRegardlessOfType() {
        when(repo.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

        service.listPublished("FAQ", null, null, null, 0, 20, employeeEmail);
        service.listPublished("GUIDE", null, null, null, 0, 20, employeeEmail);

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(repo, times(2)).findAll(any(Specification.class), captor.capture());
        List<Pageable> calls = captor.getAllValues();
        assertEquals(calls.get(0).getSort(), calls.get(1).getSort());
    }

    // ── Order/displayOrder removal from the form must not break requests ──────────────────

    @Test
    void create_withoutExplicitDisplayOrder_stillSucceeds() {
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        CreateHelpContentRequest req = new CreateHelpContentRequest();
        req.setType("FAQ");
        req.setTitle("How do I apply for leave?");
        // displayOrder intentionally left unset, same as what the form now sends.

        HelpContentDetailDto detail = service.create(req, hrAdminEmail);

        assertEquals(0, detail.getDisplayOrder());
        assertEquals("DRAFT", detail.getStatus());
    }

    @Test
    void update_withoutExplicitDisplayOrder_leavesExistingDisplayOrderUntouched() {
        HelpContent content = faq();
        content.setDisplayOrder(7); // pre-existing hand-curated value from before this change
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        UpdateHelpContentRequest req = new UpdateHelpContentRequest(); // displayOrder left unset
        req.setTitle("Updated title");

        HelpContentDetailDto result = service.update(content.getId(), req, hrAdminEmail);

        assertEquals(7, result.getDisplayOrder());
    }

    // ── Attachments participate in approval ───────────────────────

    @Test
    void addAttachment_onApprovedContent_demotesToDraftRequiringNewApproval() throws IOException {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId())).thenReturn(List.of());

        MultipartFile file = new MockMultipartFile("file", "policy.pdf", "application/pdf", "hello".getBytes());
        HelpContentDetailDto result = service.addAttachment(content.getId(), file, hrAdminEmail);

        assertEquals("DRAFT", result.getStatus());
        verify(attachmentRepo).save(any(HelpContentAttachment.class));
    }

    @Test
    void removeAttachment_onApprovedContent_demotesToDraftRequiringNewApproval() {
        HelpContent content = faq();
        content.setStatus("APPROVED");
        HelpContentAttachment attachment = HelpContentAttachment.builder().id(UUID.randomUUID())
                .contentId(content.getId()).fileName("policy.pdf").checksum("abc").build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findById(attachment.getId())).thenReturn(Optional.of(attachment));

        HelpContentDetailDto result = service.removeAttachment(content.getId(), attachment.getId(), hrAdminEmail);

        assertEquals("DRAFT", result.getStatus());
        verify(attachmentRepo).delete(attachment);
    }

    @Test
    void removeThenReAddSameAttachment_stillRequiresAFreshApprovalCycle() throws IOException {
        HelpContent content = faq(); // DRAFT
        byte[] bytes = "same-bytes".getBytes();
        HelpContentAttachment existing = HelpContentAttachment.builder().id(UUID.randomUUID())
                .contentId(content.getId()).displayOrder(0).fileName("policy.pdf").fileType("application/pdf")
                .fileSize((long) bytes.length).fileData(bytes).checksum(sha256(bytes)).build();

        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findById(existing.getId())).thenReturn(Optional.of(existing));

        // Remove, then re-add the exact same file — the content itself never left DRAFT, so it
        // must still be explicitly submitted; the point is approval is never bypassed just
        // because the final attachment state happens to match what it was before.
        service.removeAttachment(content.getId(), existing.getId(), hrAdminEmail);
        MultipartFile file = new MockMultipartFile("file", "policy.pdf", "application/pdf", bytes);
        service.addAttachment(content.getId(), file, hrAdminEmail);

        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId())).thenReturn(List.of());
        when(approvalRepo.countByContentId(content.getId())).thenReturn(0L);
        when(managerHistoryRepo.findByEmployeeUserIdAndEffectiveToIsNull(hrAdminId)).thenReturn(Optional.empty());
        stubFallbackApprovers(hrAdminUser);

        assertEquals("DRAFT", content.getStatus());
        service.submit(content.getId(), hrAdminEmail);
        assertEquals("PENDING_APPROVAL", content.getStatus());
    }

    /**
     * Regression: found via live E2E testing (add A/B/C, reorder, remove A leaving a gap at
     * order 1, then re-add) — using COUNT instead of MAX(order)+1 for the new attachment's
     * position collided with a surviving attachment's order, which then made
     * remapAttachment's order-based tie-breaking pick the wrong attachment on a later fork.
     */
    @Test
    void addAttachment_afterAGapLeftByEarlierRemoval_doesNotCollideWithSurvivingOrder() throws IOException {
        HelpContent content = faq(); // DRAFT
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        // Simulates the repository state after 3 attachments were added (orders 0,1,2) and the
        // middle one (order 1) was removed — orders 0 and 2 survive, leaving a gap.
        HelpContentAttachment survivorAtOrder0 = HelpContentAttachment.builder().id(UUID.randomUUID())
                .contentId(content.getId()).displayOrder(0).fileName("a.txt").checksum("a").build();
        HelpContentAttachment survivorAtOrder2 = HelpContentAttachment.builder().id(UUID.randomUUID())
                .contentId(content.getId()).displayOrder(2).fileName("c.txt").checksum("c").build();
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId()))
                .thenReturn(List.of(survivorAtOrder0, survivorAtOrder2));

        MultipartFile file = new MockMultipartFile("file", "d.txt", "text/plain", "d".getBytes());
        service.addAttachment(content.getId(), file, hrAdminEmail);

        ArgumentCaptor<HelpContentAttachment> captor = ArgumentCaptor.forClass(HelpContentAttachment.class);
        verify(attachmentRepo).save(captor.capture());
        assertEquals(3, captor.getValue().getDisplayOrder(), "must be MAX(order)+1 = 3, not COUNT = 2 (which collides with the order-2 survivor)");
    }

    @Test
    void addAttachment_withUnsupportedFileType_isRejected() {
        HelpContent content = faq();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        MultipartFile file = new MockMultipartFile("file", "script.exe", "application/octet-stream", "x".getBytes());

        assertThrows(IllegalArgumentException.class, () -> service.addAttachment(content.getId(), file, hrAdminEmail));
        verify(attachmentRepo, never()).save(any());
    }

    @Test
    void addAttachment_exceedingSizeLimit_isRejected() {
        HelpContent content = faq();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getSize()).thenReturn(11L * 1024 * 1024);
        when(file.getOriginalFilename()).thenReturn("big.pdf");

        assertThrows(IllegalArgumentException.class, () -> service.addAttachment(content.getId(), file, hrAdminEmail));
        verify(attachmentRepo, never()).save(any());
    }

    @Test
    void addAttachment_pastTheAttachmentLimit_isRejected() {
        HelpContent content = faq();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.countByContentId(content.getId())).thenReturn(5L);

        MultipartFile file = new MockMultipartFile("file", "f.pdf", "application/pdf", "x".getBytes());

        assertThrows(IllegalArgumentException.class, () -> service.addAttachment(content.getId(), file, hrAdminEmail));
        verify(attachmentRepo, never()).save(any());
    }

    @Test
    void addAttachments_multipleFilesInOneCall_savesAllWithSequentialOrder() throws IOException {
        HelpContent content = faq();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId())).thenReturn(List.of());
        when(attachmentRepo.countByContentId(content.getId())).thenReturn(0L);

        List<MultipartFile> files = List.of(
                new MockMultipartFile("files", "a.pdf", "application/pdf", "a".getBytes()),
                new MockMultipartFile("files", "b.png", "image/png", "b".getBytes()));

        service.addAttachments(content.getId(), files, hrAdminEmail);

        ArgumentCaptor<HelpContentAttachment> captor = ArgumentCaptor.forClass(HelpContentAttachment.class);
        verify(attachmentRepo, times(2)).save(captor.capture());
        assertEquals(0, captor.getAllValues().get(0).getDisplayOrder());
        assertEquals(1, captor.getAllValues().get(1).getDisplayOrder());
    }

    @Test
    void addAttachments_exceedingLimitAsABatch_isRejectedBeforeSavingAny() {
        HelpContent content = faq();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.countByContentId(content.getId())).thenReturn(3L);

        List<MultipartFile> files = List.of(
                new MockMultipartFile("files", "a.pdf", "application/pdf", "a".getBytes()),
                new MockMultipartFile("files", "b.png", "image/png", "b".getBytes()),
                new MockMultipartFile("files", "c.png", "image/png", "c".getBytes()));

        assertThrows(IllegalArgumentException.class, () -> service.addAttachments(content.getId(), files, hrAdminEmail));
        verify(attachmentRepo, never()).save(any());
    }

    // ── Approval Center pending-only queue ────────────────────────

    @Test
    void listPendingApprovals_forManager_returnsOnlyAttemptsResolvedToThem() {
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(UUID.randomUUID()).approverId(hrAdminId).status("PENDING").attemptNumber(1)
                .submittedBy(hrAdminId).snapshotTitle("Leave FAQ").build();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(approvalRepo.findByApproverIdAndStatus(hrAdminId, "PENDING")).thenReturn(List.of(attempt));

        List<ApprovalAttemptDto> result = service.listPendingApprovalsForApprover(hrAdminEmail);

        assertEquals(1, result.size());
        assertEquals("Leave FAQ", result.get(0).getContentTitle());
        verify(approvalRepo, never()).findByStatus(any());
    }

    @Test
    void listPendingApprovals_forSuperAdmin_seesEveryPendingAttemptRegardlessOfApprover() {
        UUID saId = UUID.randomUUID();
        String saEmail = "sa3@test.com";
        User sa = User.builder().id(saId).email(saEmail)
                .roles(Set.of(Role.builder().code("SUPER_ADMIN").build())).build();
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(UUID.randomUUID()).approverId(UUID.randomUUID()).status("PENDING").attemptNumber(1)
                .submittedBy(UUID.randomUUID()).snapshotTitle("Guide").build();

        when(userRepo.findByEmail(saEmail)).thenReturn(Optional.of(sa));
        when(approvalRepo.findByStatus("PENDING")).thenReturn(List.of(attempt));

        List<ApprovalAttemptDto> result = service.listPendingApprovalsForApprover(saEmail);

        assertEquals(1, result.size());
        verify(approvalRepo, never()).findByApproverIdAndStatus(any(), any());
    }

    // ── Permission-based checks: custom roles behave like the seeded holders ─────

    @Test
    void seed_fallbackApprovalAuthority_isHeldBySuperAdminOnly_whileTeamApprovalIsManagerAndHrAdmin() {
        // The blanket fallback (APPROVE:ALL) is Super Admin only...
        assertEquals("ALL", SeedMatrix.grants("SUPER_ADMIN").get("hr_help_content:APPROVE"));
        // ...a resolved approver (the author's manager) needs APPROVE:TEAM (V271): Manager + HR Admin.
        assertEquals("TEAM", SeedMatrix.grants("MANAGER").get("hr_help_content:APPROVE"));
        assertEquals("TEAM", SeedMatrix.grants("HR_ADMIN").get("hr_help_content:APPROVE"));
        assertNull(SeedMatrix.grants("EMPLOYEE").get("hr_help_content:APPROVE"));
    }

    @Test
    void create_asCustomRoleWithCreatePermission_succeeds() {
        User author = customUser("CUSTOM_CONTENT_AUTHOR");
        when(userRepo.findByEmail(author.getEmail())).thenReturn(Optional.of(author));
        CreateHelpContentRequest req = new CreateHelpContentRequest();
        req.setType("FAQ");
        req.setTitle("x");

        assertEquals("DRAFT", service.create(req, author.getEmail()).getStatus());
    }

    @Test
    void create_asCustomRoleWithoutCreatePermission_isDenied() {
        User other = customUser("CUSTOM_OTHER");
        when(userRepo.findByEmail(other.getEmail())).thenReturn(Optional.of(other));
        CreateHelpContentRequest req = new CreateHelpContentRequest();
        req.setType("FAQ");
        req.setTitle("x");

        assertThrows(AccessDeniedException.class, () -> service.create(req, other.getEmail()));
        verify(repo, never()).save(any());
    }

    @Test
    void draftAttachment_isReadableByViewPermissionHolders_only() {
        HelpContent draft = faq(); // DRAFT — never employee-visible
        HelpContentAttachment att = HelpContentAttachment.builder().id(UUID.randomUUID()).contentId(draft.getId()).build();
        User viewer = customUser("CUSTOM_CONTENT_VIEWER");
        User other = customUser("CUSTOM_OTHER");
        when(userRepo.findByEmail(viewer.getEmail())).thenReturn(Optional.of(viewer));
        when(userRepo.findByEmail(other.getEmail())).thenReturn(Optional.of(other));
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));
        when(attachmentRepo.findById(att.getId())).thenReturn(Optional.of(att));

        assertEquals(att, service.getAttachmentFile(draft.getId(), att.getId(), hrAdminEmail)); // system role unchanged
        assertEquals(att, service.getAttachmentFile(draft.getId(), att.getId(), viewer.getEmail()));
        assertThrows(AccessDeniedException.class, () -> service.getAttachmentFile(draft.getId(), att.getId(), other.getEmail()));
        assertThrows(AccessDeniedException.class, () -> service.getAttachmentFile(draft.getId(), att.getId(), employeeEmail));
    }

    private HelpContentApproval pendingAttemptFor(HelpContent content) {
        content.setStatus("PENDING_APPROVAL");
        return HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(content.getId()).approverId(UUID.randomUUID()).submittedBy(hrAdminId)
                .status("PENDING").attemptNumber(1).snapshotTitle(content.getTitle()).build();
    }

    @Test
    void approve_byCustomRoleWithApprovePermission_isAllowedAsFallbackAuthority() {
        User approver = customUser("CUSTOM_CONTENT_APPROVER");
        HelpContent content = faq();
        HelpContentApproval attempt = pendingAttemptFor(content);
        when(userRepo.findByEmail(approver.getEmail())).thenReturn(Optional.of(approver));
        when(approvalRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertEquals("APPROVED", service.approveAttempt(attempt.getId(), approver.getEmail()).getStatus());
    }

    @Test
    void approve_byNonResolvedHrAdminOrCustomRoleWithoutApprove_isDenied() {
        HelpContent content = faq();
        HelpContentApproval attempt = pendingAttemptFor(content);
        User other = customUser("CUSTOM_OTHER");
        when(userRepo.findByEmail(other.getEmail())).thenReturn(Optional.of(other));
        when(approvalRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));

        // HR Admin never had the Super-Admin fallback authority — unchanged.
        assertThrows(AccessDeniedException.class, () -> service.approveAttempt(attempt.getId(), otherAdminEmail));
        assertThrows(AccessDeniedException.class, () -> service.approveAttempt(attempt.getId(), other.getEmail()));
    }

    @Test
    void withdraw_byCustomRoleWithApprovePermission_isAllowedForSomeoneElsesRequest() {
        // Withdraw is an EDIT-gated authoring action, so this role holds EDIT as well as APPROVE.
        User approver = customUser("CUSTOM_CONTENT_EDIT_APPROVER");
        HelpContent content = faq(); // createdBy = hrAdminId
        HelpContentApproval attempt = pendingAttemptFor(content);
        when(userRepo.findByEmail(approver.getEmail())).thenReturn(Optional.of(approver));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(approvalRepo.findByContentIdAndStatus(content.getId(), "PENDING")).thenReturn(Optional.of(attempt));
        WithdrawRequest req = new WithdrawRequest();
        req.setReason("stale");

        assertEquals("DRAFT", service.withdraw(content.getId(), req, approver.getEmail()).getStatus());
    }

    @Test
    void listPendingApprovals_forCustomRoleWithApprovePermission_seesEveryPendingAttempt() {
        User approver = customUser("CUSTOM_CONTENT_APPROVER");
        when(userRepo.findByEmail(approver.getEmail())).thenReturn(Optional.of(approver));
        when(approvalRepo.findByStatus("PENDING")).thenReturn(List.of());

        service.listPendingApprovalsForApprover(approver.getEmail());

        verify(approvalRepo, never()).findByApproverIdAndStatus(any(), any());
    }

    @Test
    void listPendingApprovals_withoutAnyApprovePermission_isDenied_noQueueAtAll() {
        User other = customUser("CUSTOM_OTHER");
        when(userRepo.findByEmail(other.getEmail())).thenReturn(Optional.of(other));

        assertThrows(AccessDeniedException.class, () -> service.listPendingApprovalsForApprover(other.getEmail()));

        verify(approvalRepo, never()).findByStatus(any());
        verify(approvalRepo, never()).findByApproverIdAndStatus(any(), any());
    }

    @Test
    void listPendingApprovals_forTeamApprover_seesOnlyAttemptsResolvedToThem() {
        User teamApprover = customUser("CUSTOM_TEAM_APPROVER");
        when(userRepo.findByEmail(teamApprover.getEmail())).thenReturn(Optional.of(teamApprover));
        when(approvalRepo.findByApproverIdAndStatus(teamApprover.getId(), "PENDING")).thenReturn(List.of());

        service.listPendingApprovalsForApprover(teamApprover.getEmail());

        verify(approvalRepo, never()).findByStatus(any());
    }

    @Test
    void approve_byResolvedApproverWithTeamPermission_isAllowed_withoutTheManagerRole() {
        User teamApprover = customUser("CUSTOM_TEAM_APPROVER");
        HelpContent content = faq();
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(content.getId()).approverId(teamApprover.getId()).submittedBy(hrAdminId)
                .status("PENDING").attemptNumber(1).snapshotTitle(content.getTitle()).build();
        when(userRepo.findByEmail(teamApprover.getEmail())).thenReturn(Optional.of(teamApprover));
        when(approvalRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));

        assertEquals("APPROVED", service.approveAttempt(attempt.getId(), teamApprover.getEmail()).getStatus());
    }

    @Test
    void approve_byResolvedApproverWithoutThePermission_isDenied_theReportingLineAloneIsNotEnough() {
        User noPermission = customUser("CUSTOM_OTHER");
        HelpContent content = faq();
        HelpContentApproval attempt = HelpContentApproval.builder().id(UUID.randomUUID())
                .contentId(content.getId()).approverId(noPermission.getId()).submittedBy(hrAdminId)
                .status("PENDING").attemptNumber(1).snapshotTitle(content.getTitle()).build();
        when(userRepo.findByEmail(noPermission.getEmail())).thenReturn(Optional.of(noPermission));
        when(approvalRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));

        assertThrows(AccessDeniedException.class, () -> service.approveAttempt(attempt.getId(), noPermission.getEmail()));
        RejectRequest req = new RejectRequest();
        req.setReason("no");
        assertThrows(AccessDeniedException.class, () -> service.rejectAttempt(attempt.getId(), req, noPermission.getEmail()));
    }

    @Test
    void submit_withNoManagerInChain_fallsBackToEarliestCreatedApprovalAuthorityHolder() {
        HelpContent content = faq();
        User newer = customUser("CUSTOM_CONTENT_APPROVER");
        newer.setCreatedAt(java.time.LocalDateTime.of(2026, 5, 1, 0, 0));
        User earliest = User.builder().id(UUID.randomUUID()).email("sa-old@test.com").active(true)
                .roles(Set.of(Role.builder().code("SUPER_ADMIN").build())).build();
        earliest.setCreatedAt(java.time.LocalDateTime.of(2024, 1, 1, 0, 0));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId())).thenReturn(List.of());
        when(approvalRepo.countByContentId(content.getId())).thenReturn(0L);
        when(managerHistoryRepo.findByEmployeeUserIdAndEffectiveToIsNull(hrAdminId)).thenReturn(Optional.empty());
        stubFallbackApprovers(newer, earliest);

        service.submit(content.getId(), hrAdminEmail);

        ArgumentCaptor<HelpContentApproval> captor = ArgumentCaptor.forClass(HelpContentApproval.class);
        verify(approvalRepo).save(captor.capture());
        assertEquals(earliest.getId(), captor.getValue().getApproverId());
    }

    @Test
    void editingAnotherAdminsPublishedContent_givesTheEditorTheirOwnDraft() {
        HelpContent published = HelpContent.builder().id(UUID.randomUUID()).type(HelpContentType.FAQ.name())
                .title("Original").status("PUBLISHED").createdBy(hrAdminId).build();
        when(repo.findById(published.getId())).thenReturn(Optional.of(published));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(any())).thenReturn(List.of());
        UpdateHelpContentRequest req = new UpdateHelpContentRequest();
        req.setTitle("Edited by another admin");

        service.update(published.getId(), req, otherAdminEmail);

        ArgumentCaptor<HelpContent> saved = ArgumentCaptor.forClass(HelpContent.class);
        verify(repo, atLeastOnce()).save(saved.capture());
        HelpContent draft = saved.getAllValues().stream().filter(c -> "DRAFT".equals(c.getStatus())).findFirst().orElseThrow();
        assertEquals(otherAdminId, draft.getCreatedBy());
        when(repo.findById(draft.getId())).thenReturn(Optional.of(draft));
        assertEquals("Edited by another admin", service.getForAdmin(draft.getId(), otherAdminEmail).getTitle());
    }

    @Test
    void submit_byTheFirstFallbackApprover_goesToAnotherOne() {
        HelpContent content = faq();
        hrAdminUser.setCreatedAt(java.time.LocalDateTime.of(2020, 1, 1, 0, 0));
        superAdminUser.setCreatedAt(java.time.LocalDateTime.of(2024, 1, 1, 0, 0));
        when(repo.findById(content.getId())).thenReturn(Optional.of(content));
        when(attachmentRepo.findByContentIdOrderByDisplayOrderAsc(content.getId())).thenReturn(List.of());
        when(managerHistoryRepo.findByEmployeeUserIdAndEffectiveToIsNull(hrAdminId)).thenReturn(Optional.empty());
        stubFallbackApprovers(hrAdminUser, superAdminUser);

        service.submit(content.getId(), hrAdminEmail);

        ArgumentCaptor<HelpContentApproval> captor = ArgumentCaptor.forClass(HelpContentApproval.class);
        verify(approvalRepo).save(captor.capture());
        assertEquals(superAdminId, captor.getValue().getApproverId());
    }
}
