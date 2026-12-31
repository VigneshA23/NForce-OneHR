package com.nforce.onehr.service;

import com.nforce.onehr.dto.helpdesk.*;
import com.nforce.onehr.entity.HelpdeskCategory;
import com.nforce.onehr.entity.HelpdeskReply;
import com.nforce.onehr.entity.HelpdeskTicket;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.util.AttachmentValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.time.Year;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * HR Help Desk: employee support requests as trackable tickets instead of emails.
 * Follows OnboardingService's shape exactly — {@code actorEmail} resolved from the JWT
 * principal on every call, a {@code requireAdmin} guard for HR-only operations, and
 * NotificationService called directly at each state transition. Employee identity is
 * always derived from the authenticated principal — never from a request payload.
 */
@Service
@RequiredArgsConstructor
public class HelpdeskService {

    // Same authorities HrHelpdeskController's @PreAuthorize gates use — seeded to exactly HR_ADMIN +
    // SUPER_ADMIN (V225), the role pair this service used to check by code, so a custom role granted
    // them works the HR queue the same way.
    private static final String HELPDESK_VIEW_ALL = "helpdesk:VIEW:ALL";
    private static final String HELPDESK_EDIT_ALL = "helpdesk:EDIT:ALL";
    private static final String TICKET_NUMBER_PREFIX = "HR";
    private static final String LINK_EMPLOYEE_HELP = "/help";
    private static final String LINK_ADMIN_QUEUE = "/requests";
    // Same lookback convention already used elsewhere in this app (e.g. regularization's own
    // employee-initiated lookback window) — not a value with any special significance of its own.
    private static final int REOPEN_WINDOW_DAYS = 7;

    private final HelpdeskTicketRepository ticketRepo;
    private final HelpdeskReplyRepository replyRepo;
    private final HelpdeskCategoryRepository categoryRepo;
    private final UserRepository userRepo;
    private final EmployeeRepository employeeRepo;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final EffectivePermissionService effectivePermissionService;

    // ── Category master (dropdown) ─────────────────────────

    @Transactional(readOnly = true)
    public List<HelpdeskCategoryResponse> listActiveCategories() {
        return categoryRepo.findByActiveTrueOrderByNameAsc().stream()
                .map(HelpdeskCategoryResponse::from)
                .collect(Collectors.toList());
    }

    // ── Create (employee) ──────────────────────────────────

    @Transactional
    public TicketDetailDto createTicket(CreateHelpdeskTicketRequest req, String actorEmail) {
        User employee = requireUser(actorEmail);
        HelpdeskCategory category = categoryRepo.findById(req.getCategoryId())
                .filter(HelpdeskCategory::isActive)
                .orElseThrow(() -> new IllegalArgumentException("Unknown or inactive topic: " + req.getCategoryId()));

        HelpdeskTicket ticket = HelpdeskTicket.builder()
                .ticketNumber(generateTicketNumber())
                .employeeUserId(employee.getId())
                .category(category)
                .description(req.getDescription().trim())
                .status(TicketStatus.OPEN.name())
                .priority(TicketPriority.MEDIUM.name())
                .build();
        ticket = ticketRepo.save(ticket);

        auditService.log(employee.getId(), "HELPDESK_TICKET_CREATED", ticket.getId());

        // Active-only, and permission-driven: whoever holds helpdesk:EDIT:ALL (seeded HR Admin +
        // Super Admin, or any custom role granted it) is paged — a deactivated agent isn't.
        for (UUID hrUserId : assignableUserIds()) {
            notificationService.send(hrUserId, "HELPDESK_TICKET_CREATED",
                    "New Help Desk ticket",
                    "Ticket " + ticket.getTicketNumber() + " (" + category.getName() + ") raised by "
                            + employeeOrEmailName(employee.getId()),
                    LINK_ADMIN_QUEUE);
        }

        return toDetail(ticket, false);
    }

    // ── List: employee's own tickets ───────────────────────

    @Transactional(readOnly = true)
    public Page<TicketSummaryDto> listMine(String actorEmail, String status, String search, int page, int size) {
        User employee = requireUser(actorEmail);
        Specification<HelpdeskTicket> spec = Specification
                .allOf(HelpdeskTicketSpecifications.employeeIs(employee.getId()),
                        HelpdeskTicketSpecifications.statusIs(status),
                        HelpdeskTicketSpecifications.searchText(search));
        return ticketRepo.findAll(spec, PageRequest.of(page, size, Sort.by("createdAt").descending()))
                .map(this::toSummary);
    }

    // ── List: HR queue (all tickets) ───────────────────────

    @Transactional(readOnly = true)
    public Page<TicketSummaryDto> listQueue(String actorEmail, List<String> statuses, UUID assignedTo, String search, int page, int size) {
        requireAuthority(actorEmail, HELPDESK_VIEW_ALL);
        // statusIn already handles null/empty as "no filter" and a single-element list identically
        // to the old exact-match statusIs — this supports the "Active Queue" (OPEN + IN_PROGRESS)
        // default filter without adding any new query logic.
        Specification<HelpdeskTicket> spec = Specification
                .allOf(HelpdeskTicketSpecifications.statusIn(statuses),
                        HelpdeskTicketSpecifications.assignedTo(assignedTo),
                        HelpdeskTicketSpecifications.searchText(search),
                        HelpdeskTicketSpecifications.requesterNotDeleted());
        return ticketRepo.findAll(spec, PageRequest.of(page, size, Sort.by("createdAt").descending()))
                .map(this::toSummary);
    }

    // ── Detail (owner-or-admin) ─────────────────────────────

    @Transactional(readOnly = true)
    public TicketDetailDto getDetail(UUID ticketId, String actorEmail) {
        User actor = requireUser(actorEmail);
        boolean isAdmin = effectivePermissionService.hasAuthority(actor, HELPDESK_VIEW_ALL);
        HelpdeskTicket ticket = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));
        if (!isAdmin && !ticket.getEmployeeUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You may only view your own tickets");
        }
        return toDetail(ticket, !isAdmin);
    }

    // ── Reply (owner employee or any HR admin) ─────────────

    @Transactional
    public ReplyDto addReply(UUID ticketId, String message, boolean internalRequested,
                              MultipartFile attachment, String actorEmail) throws IOException {
        User actor = requireUser(actorEmail);
        boolean isAdmin = effectivePermissionService.hasAuthority(actor, HELPDESK_EDIT_ALL);
        HelpdeskTicket ticket = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));

        if (!isAdmin) {
            if (!ticket.getEmployeeUserId().equals(actor.getId())) {
                throw new AccessDeniedException("You may only reply to your own tickets");
            }
        }
        if (TicketStatus.CLOSED.name().equals(ticket.getStatus())) {
            throw new IllegalStateException("This ticket is closed and can no longer receive replies");
        }

        // Internal notes are HR-only, regardless of what the client sends.
        boolean internal = isAdmin && internalRequested;

        HelpdeskReply.HelpdeskReplyBuilder replyBuilder = HelpdeskReply.builder()
                .ticketId(ticket.getId())
                .senderId(actor.getId())
                .senderRole(isAdmin ? SenderRole.HR.name() : SenderRole.EMPLOYEE.name())
                .message(message.trim())
                .internal(internal);
        applyAttachment(replyBuilder, attachment);
        HelpdeskReply reply = replyRepo.save(replyBuilder.build());

        auditService.log(actor.getId(), "HELPDESK_TICKET_REPLIED", ticket.getId());

        if (isAdmin) {
            if (!internal) {
                notificationService.send(ticket.getEmployeeUserId(), "HELPDESK_TICKET_REPLIED",
                        "HR replied to your ticket",
                        "New reply on ticket " + ticket.getTicketNumber(), LINK_EMPLOYEE_HELP);
            }
        } else if (ticket.getAssignedTo() != null) {
            notificationService.send(ticket.getAssignedTo(), "HELPDESK_TICKET_REPLIED",
                    "Employee replied to their ticket",
                    "New reply on ticket " + ticket.getTicketNumber(), LINK_ADMIN_QUEUE);
        } else {
            // Active-only, same reasoning as createTicket's fan-out above.
            for (UUID hrUserId : assignableUserIds()) {
                notificationService.send(hrUserId, "HELPDESK_TICKET_REPLIED",
                        "Employee replied on an unassigned ticket",
                        "New reply on ticket " + ticket.getTicketNumber(), LINK_ADMIN_QUEUE);
            }
        }

        return toReplyDto(reply);
    }

    // ── Status change (HR only) ─────────────────────────────

    @Transactional
    public TicketDetailDto updateStatus(UUID ticketId, UpdateTicketStatusRequest req, String actorEmail) {
        User actor = requireAuthority(actorEmail, HELPDESK_EDIT_ALL);
        HelpdeskTicket ticket = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));

        TicketStatus current = TicketStatus.from(ticket.getStatus());
        TicketStatus target = TicketStatus.from(req.getStatus());
        if (current == target) {
            return toDetail(ticket, false);
        }
        if (!current.canTransitionTo(target)) {
            throw new IllegalStateException("Cannot move a ticket from " + current + " to " + target);
        }

        ticket.setStatus(target.name());
        if (target == TicketStatus.RESOLVED) {
            ticket.setResolvedAt(Instant.now());
            ticket.setResolvedBy(actor.getId());
        }
        if (target == TicketStatus.CLOSED) ticket.setClosedAt(Instant.now());
        ticketRepo.save(ticket);

        if (req.getComment() != null && !req.getComment().isBlank()) {
            replyRepo.save(HelpdeskReply.builder()
                    .ticketId(ticket.getId())
                    .senderId(actor.getId())
                    .senderRole(SenderRole.HR.name())
                    .message(req.getComment().trim())
                    .internal(false)
                    .build());
        }

        // audit_log.before_state/after_state are JSON columns — must serialize via
        // AuditSnapshotSerializer (see LeaveService's approve/reject), not pass raw strings;
        // Postgres rejects a bare unquoted string as invalid JSON.
        String before = auditSnapshot.toJson(Map.of("status", current.name()));
        String after = auditSnapshot.toJson(Map.of("status", target.name()));
        auditService.log(actor.getId(), "HELPDESK_TICKET_STATUS_CHANGED", ticket.getId(), before, after);
        notifyStatusChange(ticket, target);

        return toDetail(ticket, false);
    }

    /**
     * A ticket's employee is always notified on every status change, but RESOLVED and CLOSED
     * get their own distinct notification types (rather than sharing the generic
     * HELPDESK_TICKET_STATUS_CHANGED type) so the frontend can render a dedicated icon/CTA —
     * e.g. "Close this ticket" — for the two states the employee actually needs to act on.
     */
    private void notifyStatusChange(HelpdeskTicket ticket, TicketStatus target) {
        String type = switch (target) {
            case RESOLVED -> "HELPDESK_TICKET_RESOLVED";
            case CLOSED -> "HELPDESK_TICKET_CLOSED";
            default -> "HELPDESK_TICKET_STATUS_CHANGED";
        };
        String title = switch (target) {
            case RESOLVED -> "Your ticket was resolved";
            case CLOSED -> "Your ticket was closed";
            default -> "Your ticket status changed";
        };
        notificationService.send(ticket.getEmployeeUserId(), type, title,
                "Ticket " + ticket.getTicketNumber() + " is now " + target.name().replace('_', ' '),
                LINK_EMPLOYEE_HELP);
    }

    // ── Close (RESOLVED -> CLOSED only; owning employee or any HR admin) ────

    /**
     * The one status change an employee may make themselves: closing their own ticket once HR
     * has marked it RESOLVED. Gated the same way as every other shared endpoint — owner-or-admin
     * — and routed through the same {@link TicketStatus#canTransitionTo} guard HR's updateStatus
     * uses, so CLOSED stays reachable only from RESOLVED and only ever forward.
     */
    @Transactional
    public TicketDetailDto closeTicket(UUID ticketId, String actorEmail) {
        User actor = requireUser(actorEmail);
        boolean isAdmin = effectivePermissionService.hasAuthority(actor, HELPDESK_EDIT_ALL);
        HelpdeskTicket ticket = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));

        if (!isAdmin && !ticket.getEmployeeUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You may only close your own tickets");
        }

        TicketStatus current = TicketStatus.from(ticket.getStatus());
        if (!current.canTransitionTo(TicketStatus.CLOSED)) {
            throw new IllegalStateException("Only a resolved ticket can be closed (current status: " + current + ")");
        }

        ticket.setStatus(TicketStatus.CLOSED.name());
        ticket.setClosedAt(Instant.now());
        ticketRepo.save(ticket);

        String before = auditSnapshot.toJson(Map.of("status", current.name()));
        String after = auditSnapshot.toJson(Map.of("status", TicketStatus.CLOSED.name()));
        auditService.log(actor.getId(), "HELPDESK_TICKET_STATUS_CHANGED", ticket.getId(), before, after);

        // Skip notifying the employee when they're the one who just closed it themselves —
        // only notify when HR performed the close, same as every other admin-initiated change.
        if (!actor.getId().equals(ticket.getEmployeeUserId())) {
            notifyStatusChange(ticket, TicketStatus.CLOSED);
        }

        return toDetail(ticket, !isAdmin);
    }

    // ── Reopen (CLOSED -> OPEN; owning employee only, within REOPEN_WINDOW_DAYS) ────

    /**
     * The one exception to {@link TicketStatus}'s otherwise strictly-linear, no-reopening
     * lifecycle (see that class's own Javadoc on why CLOSED is normally terminal) — deliberately
     * NOT a loosening of {@link TicketStatus#canTransitionTo}, which HR's generic
     * {@link #updateStatus} still goes through unchanged. This is a separate, explicit,
     * employee-only action for the one real-world case that matters: the issue wasn't actually
     * fixed. Resets resolvedAt/resolvedBy and any satisfaction rating already given — the ticket
     * is being re-worked from scratch, so whatever it eventually closes as again should be judged
     * on its own merits, not the previous round's.
     */
    @Transactional
    public TicketDetailDto reopenTicket(UUID ticketId, String reason, String actorEmail) {
        User actor = requireUser(actorEmail);
        HelpdeskTicket ticket = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));

        if (!ticket.getEmployeeUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You may only reopen your own tickets");
        }
        if (!canReopen(ticket)) {
            throw new IllegalStateException("This ticket can no longer be reopened — only a ticket "
                    + "closed within the last " + REOPEN_WINDOW_DAYS + " days can be reopened");
        }

        TicketStatus before = TicketStatus.from(ticket.getStatus());
        ticket.setStatus(TicketStatus.OPEN.name());
        ticket.setResolvedAt(null);
        ticket.setResolvedBy(null);
        ticket.setClosedAt(null);
        ticket.setSatisfactionRating(null);
        ticket.setSatisfactionComment(null);
        ticket.setSatisfactionSubmittedAt(null);
        ticketRepo.save(ticket);

        if (reason != null && !reason.isBlank()) {
            replyRepo.save(HelpdeskReply.builder()
                    .ticketId(ticket.getId())
                    .senderId(actor.getId())
                    .senderRole(SenderRole.EMPLOYEE.name())
                    .message(reason.trim())
                    .internal(false)
                    .build());
        }

        String beforeJson = auditSnapshot.toJson(Map.of("status", before.name()));
        String afterJson = auditSnapshot.toJson(Map.of("status", TicketStatus.OPEN.name()));
        // Self-submitted (same reasoning as TICKET_CREATED/TICKET_REPLIED) — intentionally not
        // added to AuditActionCategory, so it won't surface in the personal Activity History
        // feature, matching those two actions' treatment exactly.
        auditService.log(actor.getId(), "HELPDESK_TICKET_REOPENED", ticket.getId(), beforeJson, afterJson);

        // Same fan-out precedent as createTicket/addReply's unassigned branch.
        if (ticket.getAssignedTo() != null) {
            notificationService.send(ticket.getAssignedTo(), "HELPDESK_TICKET_REOPENED",
                    "Ticket reopened",
                    "Ticket " + ticket.getTicketNumber() + " was reopened by the employee", LINK_ADMIN_QUEUE);
        } else {
            for (UUID hrUserId : assignableUserIds()) {
                notificationService.send(hrUserId, "HELPDESK_TICKET_REOPENED",
                        "Ticket reopened",
                        "Ticket " + ticket.getTicketNumber() + " was reopened by the employee", LINK_ADMIN_QUEUE);
            }
        }

        return toDetail(ticket, true);
    }

    /** CLOSED, and closed within the window. A ticket closed before closed_at existed falls back to its last update. */
    private boolean canReopen(HelpdeskTicket ticket) {
        if (!TicketStatus.CLOSED.name().equals(ticket.getStatus())) return false;
        return closedAt(ticket).isAfter(Instant.now().minus(REOPEN_WINDOW_DAYS, ChronoUnit.DAYS));
    }

    private static Instant closedAt(HelpdeskTicket ticket) {
        return ticket.getClosedAt() != null ? ticket.getClosedAt() : ticket.getUpdatedAt();
    }

    // ── Satisfaction rating (CLOSED only; owning employee only; once) ────

    @Transactional
    public TicketDetailDto submitSatisfaction(UUID ticketId, SubmitSatisfactionRequest req, String actorEmail) {
        User actor = requireUser(actorEmail);
        HelpdeskTicket ticket = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));

        if (!ticket.getEmployeeUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You may only rate your own tickets");
        }
        if (!TicketStatus.CLOSED.name().equals(ticket.getStatus())) {
            throw new IllegalStateException("Only a closed ticket can be rated");
        }
        if (ticket.getSatisfactionSubmittedAt() != null) {
            throw new IllegalStateException("You've already rated this ticket");
        }

        ticket.setSatisfactionRating(req.getRating());
        ticket.setSatisfactionComment(req.getComment() != null && !req.getComment().isBlank() ? req.getComment().trim() : null);
        ticket.setSatisfactionSubmittedAt(Instant.now());
        // Pinned before this save moves updatedAt: rating a ticket must not give more days to reopen it.
        ticket.setClosedAt(closedAt(ticket));
        ticketRepo.save(ticket);

        // Self-submitted feedback, not an operational decision — intentionally not added to
        // AuditActionCategory (same treatment as TICKET_CREATED/TICKET_REPLIED/TICKET_REOPENED).
        auditService.log(actor.getId(), "HELPDESK_TICKET_SATISFACTION_SUBMITTED", ticket.getId());

        return toDetail(ticket, true);
    }

    // ── Assign (HR only) ─────────────────────────────────────

    @Transactional
    public TicketDetailDto assignTicket(UUID ticketId, AssignTicketRequest req, String actorEmail) {
        User actor = requireAuthority(actorEmail, HELPDESK_EDIT_ALL);
        HelpdeskTicket ticket = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));

        // Active-only: a deactivated admin can no longer be picked as a *new* assignment target,
        // even though an existing assignment made before they were deactivated is left untouched.
        if (!assignableUserIds().contains(req.getAssigneeUserId())) {
            throw new IllegalArgumentException("Assignee must be an active user who can work Help Desk tickets");
        }

        // Assignment is orthogonal to status — it no longer implies a status change (see V93);
        // HR explicitly moves OPEN -> IN_PROGRESS when they actually start working the ticket.
        ticket.setAssignedTo(req.getAssigneeUserId());
        ticketRepo.save(ticket);

        // Audit records who performed the assignment (the acting HR admin), not who was
        // assigned — the notification below is correctly the other way around (assignee only).
        auditService.log(actor.getId(), "HELPDESK_TICKET_ASSIGNED", ticket.getId());
        notificationService.send(req.getAssigneeUserId(), "HELPDESK_TICKET_ASSIGNED",
                "Ticket assigned to you",
                "Ticket " + ticket.getTicketNumber() + " has been assigned to you", LINK_ADMIN_QUEUE);

        return toDetail(ticket, false);
    }

    // ── Priority (HR only) ───────────────────────────────────

    /** Every ticket starts at MEDIUM; HR raises or lowers it while it is being worked on. */
    @Transactional
    public TicketDetailDto updatePriority(UUID ticketId, String priority, String actorEmail) {
        User actor = requireAuthority(actorEmail, HELPDESK_EDIT_ALL);
        HelpdeskTicket ticket = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));
        TicketPriority target;
        try {
            target = TicketPriority.valueOf(priority == null ? "" : priority.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Priority must be Low, Medium, High or Urgent");
        }
        if (TicketStatus.CLOSED.name().equals(ticket.getStatus())) {
            throw new IllegalStateException("The priority of a closed ticket cannot be changed");
        }
        String current = ticket.getPriority();
        if (target.name().equals(current)) return toDetail(ticket, false);
        ticket.setPriority(target.name());
        ticketRepo.save(ticket);
        auditService.log(actor.getId(), "HELPDESK_TICKET_PRIORITY_CHANGED", ticket.getId(),
                auditSnapshot.toJson(Map.of("priority", current)), auditSnapshot.toJson(Map.of("priority", target.name())));
        return toDetail(ticket, false);
    }

    /**
     * "Start Working": the one explicit business action that both assigns an OPEN ticket to the
     * acting HR admin themselves and moves it to IN_PROGRESS, atomically. Deliberately a single
     * endpoint rather than the frontend chaining assign+updateStatus — the frontend has no
     * reliable way to know its own user id (the JWT/auth store only carries email), and chaining
     * two calls would risk a partial-failure state (assigned but still OPEN) plus a pointless
     * self-notification. Viewing a ticket (getDetail) never calls this — only this explicit
     * action does.
     */
    @Transactional
    public TicketDetailDto startWorking(UUID ticketId, String actorEmail) {
        User actor = requireAuthority(actorEmail, HELPDESK_EDIT_ALL);
        HelpdeskTicket ticket = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));

        TicketStatus current = TicketStatus.from(ticket.getStatus());
        if (current != TicketStatus.OPEN) {
            throw new IllegalStateException("Only an open ticket can be started (current status: " + current + ")");
        }

        ticket.setAssignedTo(actor.getId());
        ticket.setStatus(TicketStatus.IN_PROGRESS.name());
        ticketRepo.save(ticket);

        auditService.log(actor.getId(), "HELPDESK_TICKET_ASSIGNED", ticket.getId());
        String before = auditSnapshot.toJson(Map.of("status", current.name()));
        String after = auditSnapshot.toJson(Map.of("status", TicketStatus.IN_PROGRESS.name()));
        auditService.log(actor.getId(), "HELPDESK_TICKET_STATUS_CHANGED", ticket.getId(), before, after);

        // Reuse the existing status-change notification (to the employee); deliberately skip the
        // assignment notification here since actor == assignee — notifying yourself is noise,
        // same precedent as closeTicket's self-close skip below.
        notifyStatusChange(ticket, TicketStatus.IN_PROGRESS);

        return toDetail(ticket, false);
    }

    // ── Dashboard (HR only) ──────────────────────────────────

    @Transactional(readOnly = true)
    public HelpdeskDashboardDto getDashboard(String actorEmail) {
        requireAuthority(actorEmail, HELPDESK_VIEW_ALL);
        // Must mirror listQueue's filtering exactly (including requesterNotDeleted()) so the
        // counts shown on the summary cards always match what's actually listed under each
        // status tab — a bare countByStatus() would count tickets the queue silently excludes.
        return HelpdeskDashboardDto.builder()
                .openCount(countByStatus(TicketStatus.OPEN.name()))
                .inProgressCount(countByStatus(TicketStatus.IN_PROGRESS.name()))
                .resolvedCount(countByStatus(TicketStatus.RESOLVED.name()))
                .closedCount(countByStatus(TicketStatus.CLOSED.name()))
                .build();
    }

    private long countByStatus(String status) {
        Specification<HelpdeskTicket> spec = Specification.allOf(
                HelpdeskTicketSpecifications.statusIs(status),
                HelpdeskTicketSpecifications.requesterNotDeleted());
        return ticketRepo.count(spec);
    }

    @Transactional(readOnly = true)
    public List<AssignableAgentDto> listAssignableAgents(String actorEmail) {
        requireAuthority(actorEmail, HELPDESK_VIEW_ALL);
        // Every active user who can be assigned a ticket (same set assignTicket validates against),
        // plus findAdminUserIds' deactivated HR/Super Admins, which this list has always shown
        // (active=false) so tickets still assigned to them stay filterable.
        Set<UUID> assignable = assignableUserIds();
        Set<UUID> agentIds = new java.util.HashSet<>(assignable);
        agentIds.addAll(userRepo.findAdminUserIds());
        return agentIds.stream()
                .map(id -> AssignableAgentDto.builder()
                        .userId(id)
                        .name(employeeOrEmailName(id))
                        .active(userRepo.findById(id).map(User::isActive).orElse(false))
                        .assignable(assignable.contains(id))
                        .build())
                .sorted((a, b) -> a.getName().compareToIgnoreCase(b.getName()))
                .collect(Collectors.toList());
    }

    // ── Attachment download (owner-or-admin) ────────────────

    @Transactional(readOnly = true)
    public HelpdeskReply getReplyAttachment(UUID replyId, String actorEmail) {
        User actor = requireUser(actorEmail);
        HelpdeskReply reply = replyRepo.findById(replyId)
                .orElseThrow(() -> new NoSuchElementException("Attachment not found: " + replyId));
        if (reply.getAttachmentData() == null) {
            throw new NoSuchElementException("This reply has no attachment");
        }
        HelpdeskTicket ticket = ticketRepo.findById(reply.getTicketId())
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + reply.getTicketId()));
        boolean isAdmin = effectivePermissionService.hasAuthority(actor, HELPDESK_VIEW_ALL);
        if (!isAdmin && !ticket.getEmployeeUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You may not access this attachment");
        }
        // Internal notes are never visible to the employee — including their attachments — even
        // though the employee owns the parent ticket. Mirrors toDetail()'s hideInternal filter,
        // which otherwise strips this same reply out of the conversation the employee ever sees.
        if (!isAdmin && reply.isInternal()) {
            throw new AccessDeniedException("You may not access this attachment");
        }
        return reply;
    }

    // ── Mapping ──────────────────────────────────────────────

    private TicketSummaryDto toSummary(HelpdeskTicket t) {
        return TicketSummaryDto.builder()
                .id(t.getId())
                .ticketNumber(t.getTicketNumber())
                .categoryName(t.getCategory().getName())
                .status(t.getStatus())
                .priority(t.getPriority())
                .employeeUserId(t.getEmployeeUserId())
                .employeeName(employeeOrEmailName(t.getEmployeeUserId()))
                .assignedTo(t.getAssignedTo())
                .assignedToName(t.getAssignedTo() != null ? employeeOrEmailName(t.getAssignedTo()) : null)
                .replyCount(replyRepo.countByTicketId(t.getId()))
                .satisfactionRating(t.getSatisfactionRating())
                .createdAt(t.getCreatedAt())
                .updatedAt(t.getUpdatedAt())
                .build();
    }

    private TicketDetailDto toDetail(HelpdeskTicket t, boolean hideInternal) {
        List<ReplyDto> replies = replyRepo.findByTicketIdOrderByCreatedAtAsc(t.getId()).stream()
                .filter(r -> !hideInternal || !r.isInternal())
                .map(this::toReplyDto)
                .collect(Collectors.toList());

        return TicketDetailDto.builder()
                .id(t.getId())
                .ticketNumber(t.getTicketNumber())
                .categoryId(t.getCategory().getId())
                .categoryName(t.getCategory().getName())
                .description(t.getDescription())
                .status(t.getStatus())
                .priority(t.getPriority())
                .employeeUserId(t.getEmployeeUserId())
                .employeeName(employeeOrEmailName(t.getEmployeeUserId()))
                .assignedTo(t.getAssignedTo())
                .assignedToName(t.getAssignedTo() != null ? employeeOrEmailName(t.getAssignedTo()) : null)
                .resolvedAt(t.getResolvedAt())
                .resolvedByName(t.getResolvedBy() != null ? employeeOrEmailName(t.getResolvedBy()) : null)
                .satisfactionRating(t.getSatisfactionRating())
                .satisfactionComment(t.getSatisfactionComment())
                .satisfactionSubmittedAt(t.getSatisfactionSubmittedAt())
                .reopenable(canReopen(t))
                .createdAt(t.getCreatedAt())
                .updatedAt(t.getUpdatedAt())
                .replies(replies)
                .build();
    }

    private ReplyDto toReplyDto(HelpdeskReply r) {
        return ReplyDto.builder()
                .id(r.getId())
                .senderId(r.getSenderId())
                .senderName(employeeOrEmailName(r.getSenderId()))
                .senderRole(r.getSenderRole())
                .message(r.getMessage())
                .internal(r.isInternal())
                .hasAttachment(r.getAttachmentData() != null)
                .attachmentName(r.getAttachmentName())
                .attachmentUrl(r.getAttachmentData() != null ? "/api/helpdesk/replies/" + r.getId() + "/attachment" : null)
                .createdAt(r.getCreatedAt())
                .build();
    }

    private void applyAttachment(HelpdeskReply.HelpdeskReplyBuilder builder, MultipartFile attachment) throws IOException {
        if (attachment == null || attachment.isEmpty()) return;
        // Same 10MB/allow-list rule HelpContent enforces on its own attachments — a reply
        // attachment is optional, so only validate once we know one was actually provided.
        AttachmentValidator.validate(attachment);
        builder.attachmentName(attachment.getOriginalFilename())
                .attachmentType(attachment.getContentType())
                .attachmentSize(attachment.getSize())
                .attachmentData(attachment.getBytes());
    }

    private String generateTicketNumber() {
        long seq = ticketRepo.nextTicketSequence();
        return TICKET_NUMBER_PREFIX + "-" + Year.now() + "-" + String.format("%06d", seq);
    }

    private User requireUser(String actorEmail) {
        return userRepo.findByEmail(actorEmail)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + actorEmail));
    }

    private User requireAuthority(String actorEmail, String authority) {
        User actor = requireUser(actorEmail);
        if (!effectivePermissionService.hasAuthority(actor, authority)) {
            throw new AccessDeniedException("Help Desk permission required: " + authority);
        }
        return actor;
    }

    /** Active users who can work (be assigned and be paged about) a ticket — helpdesk:EDIT:ALL, seeded
     *  to HR_ADMIN + SUPER_ADMIN; a custom role granted it qualifies too. */
    private Set<UUID> assignableUserIds() {
        return effectivePermissionService.activeUserIdsWithAuthority("helpdesk", "EDIT", "ALL");
    }

    private String employeeOrEmailName(UUID userId) {
        return employeeRepo.findById(userId).map(e -> e.getFullName())
                .orElseGet(() -> userRepo.findById(userId).map(User::getEmail).orElse("Unknown"));
    }
}
