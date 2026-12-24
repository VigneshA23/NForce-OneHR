package com.nforce.onehr.service;

import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import com.nforce.onehr.dto.helpdesk.AssignTicketRequest;
import com.nforce.onehr.dto.helpdesk.CreateHelpdeskTicketRequest;
import com.nforce.onehr.dto.helpdesk.SubmitSatisfactionRequest;
import com.nforce.onehr.dto.helpdesk.TicketDetailDto;
import com.nforce.onehr.dto.helpdesk.UpdateTicketStatusRequest;
import com.nforce.onehr.entity.HelpdeskCategory;
import com.nforce.onehr.entity.HelpdeskReply;
import com.nforce.onehr.entity.HelpdeskTicket;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.HelpdeskCategoryRepository;
import com.nforce.onehr.repository.HelpdeskReplyRepository;
import com.nforce.onehr.repository.HelpdeskTicketRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Pure Mockito unit tests — same isolation approach as LeaveServiceTest, since the repo's H2
 * test profile can't create schema for citext-typed entities. Focuses on the module's highest-risk
 * behaviors: employee ticket isolation, internal-note leakage, and the status transition guard —
 * everything else (pagination/search) is thin Spring Data plumbing already covered elsewhere.
 */
@ExtendWith(MockitoExtension.class)
class HelpdeskServiceTest {

    @Mock private HelpdeskTicketRepository ticketRepo;
    @Mock private HelpdeskReplyRepository replyRepo;
    @Mock private HelpdeskCategoryRepository categoryRepo;
    @Mock private UserRepository userRepo;
    @Mock private EmployeeRepository employeeRepo;
    @Mock private NotificationService notificationService;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;

    @Spy private EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService(java.util.Map.of(
            "CUSTOM_DESK_AGENT", java.util.Map.of("helpdesk:VIEW", "ALL", "helpdesk:EDIT", "ALL"),
            "CUSTOM_DESK_VIEWER", java.util.Map.of("helpdesk:VIEW", "ALL"),
            "CUSTOM_OTHER", java.util.Map.of("hr_help_content:VIEW", "ALL")));
    @InjectMocks private HelpdeskService helpdeskService;

    private final UUID employeeId = UUID.randomUUID();
    private final UUID otherEmployeeId = UUID.randomUUID();
    private final UUID hrAdminId = UUID.randomUUID();
    private final String employeeEmail = "employee@test.com";
    private final String otherEmployeeEmail = "other@test.com";
    private final String hrAdminEmail = "hr@test.com";

    private User employeeUser;
    private User hrAdminUser;
    private HelpdeskCategory category;

    @BeforeEach
    void setUp() {
        Role employeeRole = Role.builder().code("EMPLOYEE").build();
        Role hrRole = Role.builder().code("HR_ADMIN").build();

        employeeUser = User.builder().id(employeeId).email(employeeEmail).roles(Set.of(employeeRole)).build();
        hrAdminUser = User.builder().id(hrAdminId).email(hrAdminEmail).roles(Set.of(hrRole)).build();
        category = HelpdeskCategory.builder().id(1).name("Leave").active(true).build();

        // employeeOrEmailName() falls back to the email when there's no Employee row.
        lenient().when(employeeRepo.findById(any())).thenReturn(Optional.empty());
        lenient().when(userRepo.findById(employeeId)).thenReturn(Optional.of(employeeUser));
        lenient().when(userRepo.findById(hrAdminId)).thenReturn(Optional.of(hrAdminUser));
        lenient().when(ticketRepo.save(any(HelpdeskTicket.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(replyRepo.save(any(HelpdeskReply.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
    }

    private HelpdeskTicket openTicket() {
        return HelpdeskTicket.builder().id(UUID.randomUUID()).ticketNumber("HR-2026-000001")
                .employeeUserId(employeeId).category(category).description("Need help")
                .status(TicketStatus.OPEN.name()).priority(TicketPriority.MEDIUM.name()).build();
    }

    @Test
    void createTicket_defaultsToOpenStatus_andNotifiesEveryHrAdmin() {
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(categoryRepo.findById(1)).thenReturn(Optional.of(category));
        when(ticketRepo.nextTicketSequence()).thenReturn(1L);
        doReturn(Set.of(hrAdminId)).when(effectivePermissionService).activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL");

        CreateHelpdeskTicketRequest req = new CreateHelpdeskTicketRequest();
        req.setCategoryId(1);
        req.setDescription("My laptop is broken");

        TicketDetailDto detail = helpdeskService.createTicket(req, employeeEmail);

        assertEquals("OPEN", detail.getStatus());
        assertTrue(detail.getTicketNumber().startsWith("HR-"));
        assertEquals(employeeId, detail.getEmployeeUserId());
        verify(notificationService).send(eq(hrAdminId), eq("HELPDESK_TICKET_CREATED"), any(), any(), any());
        verify(auditService).log(eq(employeeId), eq("HELPDESK_TICKET_CREATED"), any());
    }

    @Test
    void createTicket_withInactiveCategory_isRejected() {
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        HelpdeskCategory inactive = HelpdeskCategory.builder().id(2).name("Retired").active(false).build();
        when(categoryRepo.findById(2)).thenReturn(Optional.of(inactive));

        CreateHelpdeskTicketRequest req = new CreateHelpdeskTicketRequest();
        req.setCategoryId(2);
        req.setDescription("x");

        assertThrows(IllegalArgumentException.class, () -> helpdeskService.createTicket(req, employeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void getDetail_anotherEmployeesTicket_isDeniedForEmployee() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(otherEmployeeEmail)).thenReturn(Optional.of(
                User.builder().id(otherEmployeeId).email(otherEmployeeEmail)
                        .roles(Set.of(Role.builder().code("EMPLOYEE").build())).build()));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(AccessDeniedException.class, () -> helpdeskService.getDetail(ticket.getId(), otherEmployeeEmail));
    }

    @Test
    void getDetail_hidesInternalNotes_fromEmployeeCaller() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        HelpdeskReply publicReply = HelpdeskReply.builder().id(UUID.randomUUID()).ticketId(ticket.getId())
                .senderId(hrAdminId).senderRole("HR").message("We're on it").internal(false).build();
        HelpdeskReply internalNote = HelpdeskReply.builder().id(UUID.randomUUID()).ticketId(ticket.getId())
                .senderId(hrAdminId).senderRole("HR").message("Escalate to payroll").internal(true).build();
        when(replyRepo.findByTicketIdOrderByCreatedAtAsc(ticket.getId())).thenReturn(List.of(publicReply, internalNote));

        TicketDetailDto detail = helpdeskService.getDetail(ticket.getId(), employeeEmail);

        assertEquals(1, detail.getReplies().size());
        assertFalse(detail.getReplies().get(0).isInternal());
    }

    @Test
    void getDetail_showsInternalNotes_toHrAdmin() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        HelpdeskReply internalNote = HelpdeskReply.builder().id(UUID.randomUUID()).ticketId(ticket.getId())
                .senderId(hrAdminId).senderRole("HR").message("Escalate to payroll").internal(true).build();
        when(replyRepo.findByTicketIdOrderByCreatedAtAsc(ticket.getId())).thenReturn(List.of(internalNote));

        TicketDetailDto detail = helpdeskService.getDetail(ticket.getId(), hrAdminEmail);

        assertEquals(1, detail.getReplies().size());
        assertTrue(detail.getReplies().get(0).isInternal());
    }

    @Test
    void getReplyAttachment_onInternalNote_isDeniedForOwningEmployee() {
        HelpdeskTicket ticket = openTicket();
        HelpdeskReply internalNoteWithAttachment = HelpdeskReply.builder().id(UUID.randomUUID())
                .ticketId(ticket.getId()).senderId(hrAdminId).senderRole("HR")
                .message("Escalate to payroll").internal(true)
                .attachmentName("payroll.pdf").attachmentData(new byte[]{1, 2, 3}).build();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(replyRepo.findById(internalNoteWithAttachment.getId())).thenReturn(Optional.of(internalNoteWithAttachment));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(AccessDeniedException.class,
                () -> helpdeskService.getReplyAttachment(internalNoteWithAttachment.getId(), employeeEmail));
    }

    @Test
    void getReplyAttachment_onInternalNote_isAllowedForHrAdmin() {
        HelpdeskTicket ticket = openTicket();
        HelpdeskReply internalNoteWithAttachment = HelpdeskReply.builder().id(UUID.randomUUID())
                .ticketId(ticket.getId()).senderId(hrAdminId).senderRole("HR")
                .message("Escalate to payroll").internal(true)
                .attachmentName("payroll.pdf").attachmentData(new byte[]{1, 2, 3}).build();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(replyRepo.findById(internalNoteWithAttachment.getId())).thenReturn(Optional.of(internalNoteWithAttachment));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        HelpdeskReply result = helpdeskService.getReplyAttachment(internalNoteWithAttachment.getId(), hrAdminEmail);

        assertEquals("payroll.pdf", result.getAttachmentName());
    }

    @Test
    void getReplyAttachment_onPublicReply_isAllowedForOwningEmployee() {
        HelpdeskTicket ticket = openTicket();
        HelpdeskReply publicReplyWithAttachment = HelpdeskReply.builder().id(UUID.randomUUID())
                .ticketId(ticket.getId()).senderId(hrAdminId).senderRole("HR")
                .message("Here's the form").internal(false)
                .attachmentName("form.pdf").attachmentData(new byte[]{1, 2, 3}).build();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(replyRepo.findById(publicReplyWithAttachment.getId())).thenReturn(Optional.of(publicReplyWithAttachment));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        HelpdeskReply result = helpdeskService.getReplyAttachment(publicReplyWithAttachment.getId(), employeeEmail);

        assertEquals("form.pdf", result.getAttachmentName());
    }

    @Test
    void addReply_toAnotherEmployeesTicket_isDeniedForEmployee() {
        HelpdeskTicket ticket = openTicket();
        User stranger = User.builder().id(otherEmployeeId).email(otherEmployeeEmail)
                .roles(Set.of(Role.builder().code("EMPLOYEE").build())).build();
        when(userRepo.findByEmail(otherEmployeeEmail)).thenReturn(Optional.of(stranger));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(AccessDeniedException.class,
                () -> helpdeskService.addReply(ticket.getId(), "hi", false, null, otherEmployeeEmail));
        verify(replyRepo, never()).save(any());
    }

    @Test
    void addReply_employeeRequestingInternal_isSilentlyForcedToNonInternal() throws Exception {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        doReturn(Set.of(hrAdminId)).when(effectivePermissionService).activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL");

        var reply = helpdeskService.addReply(ticket.getId(), "please help", true, null, employeeEmail);

        assertFalse(reply.isInternal());
    }

    @Test
    void addReply_onClosedTicket_isRejected() {
        HelpdeskTicket closed = openTicket();
        closed.setStatus(TicketStatus.CLOSED.name());
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(closed.getId())).thenReturn(Optional.of(closed));

        assertThrows(IllegalStateException.class,
                () -> helpdeskService.addReply(closed.getId(), "still there?", false, null, employeeEmail));
        verify(replyRepo, never()).save(any());
    }

    @Test
    void addReply_withUnsupportedAttachmentType_isRejected() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        MultipartFile attachment = new MockMultipartFile("attachment", "malware.exe", "application/octet-stream", "x".getBytes());

        assertThrows(IllegalArgumentException.class,
                () -> helpdeskService.addReply(ticket.getId(), "see attached", false, attachment, employeeEmail));
        verify(replyRepo, never()).save(any());
    }

    @Test
    void addReply_withOversizedAttachment_isRejected() throws Exception {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        MultipartFile attachment = mock(MultipartFile.class);
        when(attachment.isEmpty()).thenReturn(false);
        when(attachment.getSize()).thenReturn(11L * 1024 * 1024);
        when(attachment.getOriginalFilename()).thenReturn("big.pdf");

        assertThrows(IllegalArgumentException.class,
                () -> helpdeskService.addReply(ticket.getId(), "see attached", false, attachment, employeeEmail));
        verify(replyRepo, never()).save(any());
    }

    @Test
    void addReply_withValidAttachment_isSaved() throws Exception {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        MultipartFile attachment = new MockMultipartFile("attachment", "screenshot.png", "image/png", "x".getBytes());

        var reply = helpdeskService.addReply(ticket.getId(), "see attached", false, attachment, employeeEmail);

        assertTrue(reply.isHasAttachment());
        assertEquals("screenshot.png", reply.getAttachmentName());
    }

    @Test
    void updateStatus_skippingToInvalidNextState_isRejected() {
        HelpdeskTicket ticket = openTicket(); // OPEN
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        UpdateTicketStatusRequest req = new UpdateTicketStatusRequest();
        req.setStatus("RESOLVED"); // OPEN -> RESOLVED is not an allowed transition

        assertThrows(IllegalStateException.class, () -> helpdeskService.updateStatus(ticket.getId(), req, hrAdminEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void updateStatus_byEmployee_isDenied() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));

        UpdateTicketStatusRequest req = new UpdateTicketStatusRequest();
        req.setStatus("IN_PROGRESS");

        assertThrows(AccessDeniedException.class, () -> helpdeskService.updateStatus(ticket.getId(), req, employeeEmail));
    }

    @Test
    void updateStatus_toResolved_stampsResolvedAtAndResolvedBy() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.IN_PROGRESS.name());
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        UpdateTicketStatusRequest req = new UpdateTicketStatusRequest();
        req.setStatus("RESOLVED");

        TicketDetailDto detail = helpdeskService.updateStatus(ticket.getId(), req, hrAdminEmail);

        assertEquals("RESOLVED", detail.getStatus());
        assertNotNull(ticket.getResolvedAt());
        assertEquals(hrAdminId, ticket.getResolvedBy());
        // RESOLVED gets its own distinct notification type, not the generic STATUS_CHANGED one.
        verify(notificationService).send(eq(employeeId), eq("HELPDESK_TICKET_RESOLVED"), any(), any(), any());
    }

    @Test
    void updateStatus_openDirectlyToClosed_isRejected() {
        HelpdeskTicket ticket = openTicket(); // OPEN
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        UpdateTicketStatusRequest req = new UpdateTicketStatusRequest();
        req.setStatus("CLOSED"); // OPEN -> CLOSED is not allowed; CLOSED is only reachable from RESOLVED

        assertThrows(IllegalStateException.class, () -> helpdeskService.updateStatus(ticket.getId(), req, hrAdminEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void updateStatus_fromClosed_isAlwaysRejected() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.CLOSED.name());
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        UpdateTicketStatusRequest req = new UpdateTicketStatusRequest();
        req.setStatus("IN_PROGRESS"); // CLOSED is terminal — no reopening, in either direction

        assertThrows(IllegalStateException.class, () -> helpdeskService.updateStatus(ticket.getId(), req, hrAdminEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void updateStatus_resolvedBackToInProgress_isRejected() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.RESOLVED.name());
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        UpdateTicketStatusRequest req = new UpdateTicketStatusRequest();
        req.setStatus("IN_PROGRESS"); // no reopen path exists in the new lifecycle, for anyone

        assertThrows(IllegalStateException.class, () -> helpdeskService.updateStatus(ticket.getId(), req, hrAdminEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void closeTicket_byOwningEmployee_onResolvedTicket_succeeds() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.RESOLVED.name());
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        TicketDetailDto detail = helpdeskService.closeTicket(ticket.getId(), employeeEmail);

        assertEquals("CLOSED", detail.getStatus());
        // The employee closing their own ticket doesn't get a redundant self-notification.
        verify(notificationService, never()).send(any(), any(), any(), any(), any());
    }

    @Test
    void closeTicket_byHrAdmin_onResolvedTicket_succeedsAndNotifiesEmployee() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.RESOLVED.name());
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        TicketDetailDto detail = helpdeskService.closeTicket(ticket.getId(), hrAdminEmail);

        assertEquals("CLOSED", detail.getStatus());
        verify(notificationService).send(eq(employeeId), eq("HELPDESK_TICKET_CLOSED"), any(), any(), any());
    }

    @Test
    void closeTicket_onNonResolvedTicket_isRejected() {
        HelpdeskTicket ticket = openTicket(); // OPEN, not RESOLVED
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(IllegalStateException.class, () -> helpdeskService.closeTicket(ticket.getId(), employeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void closeTicket_alreadyClosed_isRejected() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.CLOSED.name());
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(IllegalStateException.class, () -> helpdeskService.closeTicket(ticket.getId(), employeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void closeTicket_byAnotherEmployee_isDenied() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.RESOLVED.name());
        User stranger = User.builder().id(otherEmployeeId).email(otherEmployeeEmail)
                .roles(Set.of(Role.builder().code("EMPLOYEE").build())).build();
        when(userRepo.findByEmail(otherEmployeeEmail)).thenReturn(Optional.of(stranger));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(AccessDeniedException.class, () -> helpdeskService.closeTicket(ticket.getId(), otherEmployeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void assignTicket_toNonAdminUser_isRejected() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        doReturn(Set.of(hrAdminId)).when(effectivePermissionService).activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL"); // does not include the target

        AssignTicketRequest req = new AssignTicketRequest();
        req.setAssigneeUserId(otherEmployeeId);

        assertThrows(IllegalArgumentException.class, () -> helpdeskService.assignTicket(ticket.getId(), req, hrAdminEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void assignTicket_toDeactivatedAdmin_isRejected() {
        HelpdeskTicket ticket = openTicket();
        UUID deactivatedAdminId = UUID.randomUUID();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        // The deactivated admin still holds the HR_ADMIN role, but the active-only holder lookup
        // excludes them — proving the assignment check is active-only, not just role-only.
        doReturn(Set.of(hrAdminId)).when(effectivePermissionService).activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL");

        AssignTicketRequest req = new AssignTicketRequest();
        req.setAssigneeUserId(deactivatedAdminId);

        assertThrows(IllegalArgumentException.class, () -> helpdeskService.assignTicket(ticket.getId(), req, hrAdminEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void assignTicket_whileOpen_doesNotChangeStatus() {
        // Assignment is orthogonal to status under the simplified lifecycle (see V93) — it only
        // ever sets assignedTo; HR must separately move the ticket to IN_PROGRESS.
        HelpdeskTicket ticket = openTicket(); // OPEN
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        doReturn(Set.of(hrAdminId)).when(effectivePermissionService).activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL");

        AssignTicketRequest req = new AssignTicketRequest();
        req.setAssigneeUserId(hrAdminId);

        TicketDetailDto detail = helpdeskService.assignTicket(ticket.getId(), req, hrAdminEmail);

        assertEquals("OPEN", detail.getStatus());
        assertEquals(hrAdminId, detail.getAssignedTo());
    }

    @Test
    void startWorking_onOpenTicket_assignsToActorAndMovesToInProgress() {
        HelpdeskTicket ticket = openTicket(); // OPEN, unassigned
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        TicketDetailDto detail = helpdeskService.startWorking(ticket.getId(), hrAdminEmail);

        assertEquals("IN_PROGRESS", detail.getStatus());
        assertEquals(hrAdminId, detail.getAssignedTo());
        // Employee is notified of the status change...
        verify(notificationService).send(eq(employeeId), eq("HELPDESK_TICKET_STATUS_CHANGED"), any(), any(), any());
        // ...but the acting HR is never notified of their own self-assignment.
        verify(notificationService, never()).send(eq(hrAdminId), any(), any(), any(), any());
    }

    @Test
    void startWorking_byEmployee_isDenied() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));

        assertThrows(AccessDeniedException.class, () -> helpdeskService.startWorking(ticket.getId(), employeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void startWorking_onNonOpenTicket_isRejected() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.IN_PROGRESS.name());
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(IllegalStateException.class, () -> helpdeskService.startWorking(ticket.getId(), hrAdminEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void startWorking_onTicketAssignedToAnotherHr_reassignsToActingHr() {
        // OPEN tickets are up for grabs — whoever clicks Start Working takes it over, regardless
        // of who it was previously (informally) assigned to. Only CLOSED/RESOLVED/IN_PROGRESS are
        // off-limits (guarded above by the OPEN-only check).
        HelpdeskTicket ticket = openTicket();
        ticket.setAssignedTo(otherEmployeeId);
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        TicketDetailDto detail = helpdeskService.startWorking(ticket.getId(), hrAdminEmail);

        assertEquals(hrAdminId, detail.getAssignedTo());
        assertEquals("IN_PROGRESS", detail.getStatus());
    }

    @Test
    void getDetail_missingTicket_throwsNotFound() {
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        UUID missing = UUID.randomUUID();
        when(ticketRepo.findById(missing)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> helpdeskService.getDetail(missing, employeeEmail));
    }

    // ── Reopen ───────────────────────────────────────────────

    private HelpdeskTicket closedTicket() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.CLOSED.name());
        ticket.setResolvedAt(Instant.now());
        ticket.setResolvedBy(hrAdminId);
        // openTicket()'s @Builder.Default sets updatedAt to "now" already — explicit here so the
        // within-window tests don't depend on that default surviving unnoticed.
        ticket.setUpdatedAt(Instant.now());
        return ticket;
    }

    @Test
    void reopenTicket_closedWithinWindow_movesBackToOpenAndResetsResolvedFields() {
        HelpdeskTicket ticket = closedTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        TicketDetailDto detail = helpdeskService.reopenTicket(ticket.getId(), "still broken", employeeEmail);

        assertEquals("OPEN", detail.getStatus());
        assertNull(ticket.getResolvedAt());
        assertNull(ticket.getResolvedBy());
        verify(replyRepo).save(argThat(r -> "still broken".equals(r.getMessage()) && !r.isInternal()));
        verify(auditService).log(eq(employeeId), eq("HELPDESK_TICKET_REOPENED"), eq(ticket.getId()), any(), any());
    }

    @Test
    void reopenTicket_clearsAnyExistingSatisfactionRating() {
        HelpdeskTicket ticket = closedTicket();
        ticket.setSatisfactionRating(2);
        ticket.setSatisfactionComment("not fixed");
        ticket.setSatisfactionSubmittedAt(Instant.now());
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        helpdeskService.reopenTicket(ticket.getId(), null, employeeEmail);

        assertNull(ticket.getSatisfactionRating());
        assertNull(ticket.getSatisfactionComment());
        assertNull(ticket.getSatisfactionSubmittedAt());
    }

    @Test
    void reopenTicket_closedMoreThanAWeekAgo_isRejected() {
        HelpdeskTicket ticket = closedTicket();
        ticket.setUpdatedAt(Instant.now().minus(8, ChronoUnit.DAYS));
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(IllegalStateException.class, () -> helpdeskService.reopenTicket(ticket.getId(), null, employeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void reopenTicket_onNonClosedTicket_isRejected() {
        HelpdeskTicket ticket = openTicket(); // OPEN, not CLOSED
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(IllegalStateException.class, () -> helpdeskService.reopenTicket(ticket.getId(), null, employeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void reopenTicket_byAnotherEmployee_isDenied() {
        HelpdeskTicket ticket = closedTicket();
        User stranger = User.builder().id(otherEmployeeId).email(otherEmployeeEmail)
                .roles(Set.of(Role.builder().code("EMPLOYEE").build())).build();
        when(userRepo.findByEmail(otherEmployeeEmail)).thenReturn(Optional.of(stranger));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertThrows(AccessDeniedException.class, () -> helpdeskService.reopenTicket(ticket.getId(), null, otherEmployeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void reopenTicket_whenUnassigned_notifiesEveryActiveHrAdmin() {
        HelpdeskTicket ticket = closedTicket(); // unassigned
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        doReturn(Set.of(hrAdminId)).when(effectivePermissionService).activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL");

        helpdeskService.reopenTicket(ticket.getId(), null, employeeEmail);

        verify(notificationService).send(eq(hrAdminId), eq("HELPDESK_TICKET_REOPENED"), any(), any(), any());
    }

    @Test
    void reopenTicket_whenAssigned_notifiesOnlyTheAssignee() {
        HelpdeskTicket ticket = closedTicket();
        ticket.setAssignedTo(hrAdminId);
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        helpdeskService.reopenTicket(ticket.getId(), null, employeeEmail);

        verify(notificationService).send(eq(hrAdminId), eq("HELPDESK_TICKET_REOPENED"), any(), any(), any());
        verify(notificationService, times(1)).send(any(), eq("HELPDESK_TICKET_REOPENED"), any(), any(), any());
    }

    // ── Satisfaction rating ──────────────────────────────────

    @Test
    void submitSatisfaction_onClosedTicket_succeeds() {
        HelpdeskTicket ticket = closedTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        SubmitSatisfactionRequest req = new SubmitSatisfactionRequest();
        req.setRating(5);
        req.setComment("Quick and helpful");

        TicketDetailDto detail = helpdeskService.submitSatisfaction(ticket.getId(), req, employeeEmail);

        assertEquals(5, detail.getSatisfactionRating());
        assertEquals("Quick and helpful", detail.getSatisfactionComment());
        assertNotNull(detail.getSatisfactionSubmittedAt());
        verify(auditService).log(eq(employeeId), eq("HELPDESK_TICKET_SATISFACTION_SUBMITTED"), eq(ticket.getId()));
    }

    @Test
    void submitSatisfaction_onNonClosedTicket_isRejected() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        SubmitSatisfactionRequest req = new SubmitSatisfactionRequest();
        req.setRating(4);

        assertThrows(IllegalStateException.class, () -> helpdeskService.submitSatisfaction(ticket.getId(), req, employeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void submitSatisfaction_whenAlreadySubmitted_isRejected() {
        HelpdeskTicket ticket = closedTicket();
        ticket.setSatisfactionRating(3);
        ticket.setSatisfactionSubmittedAt(Instant.now());
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        SubmitSatisfactionRequest req = new SubmitSatisfactionRequest();
        req.setRating(5);

        assertThrows(IllegalStateException.class, () -> helpdeskService.submitSatisfaction(ticket.getId(), req, employeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void submitSatisfaction_byAnotherEmployee_isDenied() {
        HelpdeskTicket ticket = closedTicket();
        User stranger = User.builder().id(otherEmployeeId).email(otherEmployeeEmail)
                .roles(Set.of(Role.builder().code("EMPLOYEE").build())).build();
        when(userRepo.findByEmail(otherEmployeeEmail)).thenReturn(Optional.of(stranger));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        SubmitSatisfactionRequest req = new SubmitSatisfactionRequest();
        req.setRating(5);

        assertThrows(AccessDeniedException.class, () -> helpdeskService.submitSatisfaction(ticket.getId(), req, otherEmployeeEmail));
        verify(ticketRepo, never()).save(any());
    }

    @Test
    void getDetail_reopenableFlag_trueForRecentlyClosedTicket() {
        HelpdeskTicket ticket = closedTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertTrue(helpdeskService.getDetail(ticket.getId(), employeeEmail).isReopenable());
    }

    @Test
    void getDetail_reopenableFlag_falseForOldClosedTicket() {
        HelpdeskTicket ticket = closedTicket();
        ticket.setUpdatedAt(Instant.now().minus(30, ChronoUnit.DAYS));
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertFalse(helpdeskService.getDetail(ticket.getId(), employeeEmail).isReopenable());
    }

    @Test
    void getDetail_reopenableFlag_falseForOpenTicket() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertFalse(helpdeskService.getDetail(ticket.getId(), employeeEmail).isReopenable());
    }

    // ── Permission-based checks: custom roles behave like the seeded holders ─────

    private User customUser(String roleCode) {
        User u = User.builder().id(UUID.randomUUID()).email(roleCode.toLowerCase() + "@test.com").active(true)
                .roles(Set.of(Role.builder().id(100).code(roleCode).displayName(roleCode).build())).build();
        lenient().when(userRepo.findByEmail(u.getEmail())).thenReturn(Optional.of(u));
        return u;
    }

    @Test
    void getDetail_someoneElsesTicket_visibleWithInternalNotesToViewPermissionHolders_only() {
        HelpdeskTicket ticket = openTicket();
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        HelpdeskReply internal = HelpdeskReply.builder().id(UUID.randomUUID()).ticketId(ticket.getId())
                .senderId(hrAdminId).senderRole("HR").message("internal").internal(true).build();
        when(replyRepo.findByTicketIdOrderByCreatedAtAsc(ticket.getId())).thenReturn(List.of(internal));
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        User viewer = customUser("CUSTOM_DESK_VIEWER");
        User other = customUser("CUSTOM_OTHER");

        assertEquals(1, helpdeskService.getDetail(ticket.getId(), hrAdminEmail).getReplies().size()); // system role unchanged
        assertEquals(1, helpdeskService.getDetail(ticket.getId(), viewer.getEmail()).getReplies().size());
        assertThrows(AccessDeniedException.class, () -> helpdeskService.getDetail(ticket.getId(), other.getEmail()));
    }

    @Test
    void addReply_onSomeoneElsesTicket_asCustomRoleWithEdit_repliesAsHr() throws Exception {
        HelpdeskTicket ticket = openTicket();
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        User agent = customUser("CUSTOM_DESK_AGENT");

        var reply = helpdeskService.addReply(ticket.getId(), "on it", true, null, agent.getEmail());

        assertEquals("HR", reply.getSenderRole());
        assertTrue(reply.isInternal());
    }

    @Test
    void addReply_onSomeoneElsesTicket_asCustomRoleWithViewOnly_isDenied() {
        HelpdeskTicket ticket = openTicket();
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        User viewer = customUser("CUSTOM_DESK_VIEWER");

        assertThrows(AccessDeniedException.class,
                () -> helpdeskService.addReply(ticket.getId(), "hi", false, null, viewer.getEmail()));
        verify(replyRepo, never()).save(any());
    }

    @Test
    void updateStatus_requiresEditPermission_notRoleCode() {
        HelpdeskTicket ticket = openTicket();
        lenient().when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        User agent = customUser("CUSTOM_DESK_AGENT");
        User viewer = customUser("CUSTOM_DESK_VIEWER");
        UpdateTicketStatusRequest req = new UpdateTicketStatusRequest();
        req.setStatus("IN_PROGRESS");

        assertEquals("IN_PROGRESS", helpdeskService.updateStatus(ticket.getId(), req, agent.getEmail()).getStatus());
        assertThrows(AccessDeniedException.class, () -> helpdeskService.updateStatus(ticket.getId(), req, viewer.getEmail()));
    }

    @Test
    void assignTicket_toCustomRoleHolderOfEditPermission_isAccepted() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        User agent = customUser("CUSTOM_DESK_AGENT");
        doReturn(Set.of(hrAdminId, agent.getId())).when(effectivePermissionService)
                .activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL");
        AssignTicketRequest req = new AssignTicketRequest();
        req.setAssigneeUserId(agent.getId());

        assertEquals(agent.getId(), helpdeskService.assignTicket(ticket.getId(), req, hrAdminEmail).getAssignedTo());
    }

    @Test
    void listAssignableAgents_includesCustomRoleHolders_andKeepsDeactivatedAdmins() {
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        User agent = customUser("CUSTOM_DESK_AGENT");
        UUID deactivatedAdminId = UUID.randomUUID();
        doReturn(Set.of(hrAdminId, agent.getId())).when(effectivePermissionService)
                .activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL");
        when(userRepo.findAdminUserIds()).thenReturn(Set.of(hrAdminId, deactivatedAdminId));

        var ids = helpdeskService.listAssignableAgents(hrAdminEmail).stream()
                .map(a -> a.getUserId()).collect(java.util.stream.Collectors.toSet());

        assertEquals(Set.of(hrAdminId, agent.getId(), deactivatedAdminId), ids);
    }

    @Test
    void listAssignableAgents_asCustomRoleWithoutHelpdeskView_isDenied() {
        User other = customUser("CUSTOM_OTHER");

        assertThrows(AccessDeniedException.class, () -> helpdeskService.listAssignableAgents(other.getEmail()));
    }

    // ── The reopen window counts from closing; rating does not extend it ──

    @Test
    void submitSatisfaction_doesNotExtendTheReopenWindow() {
        HelpdeskTicket ticket = closedTicket();
        Instant closed = Instant.now().minus(6, java.time.temporal.ChronoUnit.DAYS);
        ticket.setUpdatedAt(closed); // closed before closed_at existed
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));
        SubmitSatisfactionRequest rating = new SubmitSatisfactionRequest();
        rating.setRating(4);

        helpdeskService.submitSatisfaction(ticket.getId(), rating, employeeEmail);
        ticket.setUpdatedAt(Instant.now()); // what @PreUpdate does on that save

        assertEquals(closed, ticket.getClosedAt());
        ticket.setClosedAt(closed.minus(2, java.time.temporal.ChronoUnit.DAYS));
        assertThrows(IllegalStateException.class, () -> helpdeskService.reopenTicket(ticket.getId(), null, employeeEmail));
    }

    @Test
    void closeTicket_recordsWhenItWasClosed() {
        HelpdeskTicket ticket = openTicket();
        ticket.setStatus(TicketStatus.RESOLVED.name());
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        helpdeskService.closeTicket(ticket.getId(), employeeEmail);

        assertNotNull(ticket.getClosedAt());
    }

    // ── Priority ──

    @Test
    void updatePriority_byHr_isSavedAndAudited_butNotByTheEmployeeOrOnAClosedTicket() {
        HelpdeskTicket ticket = openTicket();
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        when(userRepo.findByEmail(employeeEmail)).thenReturn(Optional.of(employeeUser));
        when(ticketRepo.findById(ticket.getId())).thenReturn(Optional.of(ticket));

        assertEquals("URGENT", helpdeskService.updatePriority(ticket.getId(), "urgent", hrAdminEmail).getPriority());
        verify(auditService).log(eq(hrAdminId), eq("HELPDESK_TICKET_PRIORITY_CHANGED"), eq(ticket.getId()), any(), any());
        assertThrows(IllegalArgumentException.class, () -> helpdeskService.updatePriority(ticket.getId(), "SOON", hrAdminEmail));
        assertThrows(AccessDeniedException.class, () -> helpdeskService.updatePriority(ticket.getId(), "LOW", employeeEmail));
        ticket.setStatus(TicketStatus.CLOSED.name());
        assertThrows(IllegalStateException.class, () -> helpdeskService.updatePriority(ticket.getId(), "LOW", hrAdminEmail));
    }

    @Test
    void listAssignableAgents_marksAnActiveAdminWhoCannotWorkTicketsAsNotAssignable() {
        when(userRepo.findByEmail(hrAdminEmail)).thenReturn(Optional.of(hrAdminUser));
        UUID formerAgent = UUID.randomUUID();
        lenient().when(userRepo.findById(formerAgent)).thenReturn(Optional.of(User.builder().id(formerAgent).email("f@test.com").active(true).build()));
        doReturn(Set.of(hrAdminId)).when(effectivePermissionService).activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL");
        when(userRepo.findAdminUserIds()).thenReturn(Set.of(hrAdminId, formerAgent));

        var byId = helpdeskService.listAssignableAgents(hrAdminEmail).stream()
                .collect(java.util.stream.Collectors.toMap(a -> a.getUserId(), a -> a.isAssignable()));

        assertEquals(java.util.Map.of(hrAdminId, true, formerAgent, false), byId);
    }
}
