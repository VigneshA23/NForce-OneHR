package com.nforce.onehr.service;

import com.nforce.onehr.dto.NotificationDto;
import com.nforce.onehr.entity.Notification;
import com.nforce.onehr.repository.NotificationRepository;
import com.nforce.onehr.repository.NotificationSpecifications;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationService {

    private static final Map<String, String> PRIORITY_BY_TYPE = buildPriorityMap();

    private static Map<String, String> buildPriorityMap() {
        Map<String, String> m = new HashMap<>();
        // HIGH — a negative outcome or a hard deadline; genuinely needs prompt attention. Kept
        // narrow on purpose: a routine "X submitted, please review" was previously rated HIGH
        // right alongside these, which meant a manager's queue of ordinary pending-approval
        // items was indistinguishable (all red) from an actual rejection or expiring document —
        // see the "same colour for every priority" bug report. Those routine submissions now
        // sit at MEDIUM below, so HIGH is reserved for things that actually warrant urgency.
        m.put("LEAVE_REJECTED",                   "HIGH");
        m.put("LEAVE_CANCELLATION_REJECTED",      "HIGH");  // LV-08: the leave stands; the employee must turn up
        m.put("EXPENSE_MANAGER_REJECTED",         "HIGH");
        m.put("EXPENSE_FINAL_REJECTED",           "HIGH");
        m.put("ASSET_REQUEST_REJECTED",           "HIGH");
        m.put("DOCUMENT_REJECTED",                "HIGH");
        m.put("DOCUMENT_EXPIRY",                  "HIGH");
        m.put("ATTENDANCE_REQUEST_REJECTED",      "HIGH");
        m.put("OVERTIME_REJECTED",                "HIGH");
        m.put("OVERTIME_SUBMITTED",               "MEDIUM");  // goes to approver: action needed, routine
        m.put("ATTENDANCE_REQUEST_AUTO_APPROVED", "LOW");  // to the approver: the policy approved it, nothing to do
        m.put("REGULARIZATION_REJECTED",          "HIGH");
        m.put("LEAVE_JOB_FAILED",                 "HIGH");  // to Super Admins: a nightly leave job failed for some employees (YE-07)
        m.put("HELP_CONTENT_REJECTED",            "HIGH");
        m.put("PROFILE_CHANGE_REJECTED",          "HIGH");
        m.put("LOP_REVERSAL_REJECTED",            "HIGH");
        // MEDIUM — attention needed, not urgent (routine approvals-pending and routine approved/
        // informational items both land here; neither is a red-flag event)
        m.put("EXPENSE_SUBMITTED",                "MEDIUM");  // goes to manager: action needed, routine
        m.put("ASSET_REQUEST_SUBMITTED",          "MEDIUM");  // goes to manager: action needed, routine
        m.put("ATTENDANCE",                       "MEDIUM");  // goes to approver: action needed, routine
        m.put("REGULARIZATION_SUBMITTED",         "MEDIUM");  // goes to approver: action needed, routine
        m.put("LEAVE_REQUEST_SUBMITTED",          "MEDIUM");  // goes to manager/HR/Super Admin: action needed, routine
        m.put("HELP_CONTENT_SUBMITTED",           "MEDIUM");  // goes to approver: action needed, routine
        m.put("PROFILE_CHANGE_SUBMITTED",         "MEDIUM");  // goes to HR approver: action needed, routine
        m.put("PROFILE_CHANGE_APPROVED",          "MEDIUM");
        m.put("HELPDESK_TICKET_CREATED",          "MEDIUM");  // goes to HR: action needed, routine
        m.put("HELPDESK_TICKET_REOPENED",         "MEDIUM");  // goes to HR/assignee: action needed, routine
        m.put("SKILL_REQUEST_SUBMITTED",          "MEDIUM");  // goes to HR: action needed, routine
        m.put("LEAVE_APPROVED",                   "MEDIUM");
        m.put("LEAVE_CANCELLATION_REQUESTED",     "MEDIUM");  // LV-08: to the approver
        m.put("LEAVE_CANCELLED",                  "MEDIUM");  // LV-08: to the employee (and the approver when automatic)
        m.put("LEAVE_YEAR_END_REMINDER",          "MEDIUM");  // unused leave before the year ends (YE-05)
        m.put("LEAVE_NEW_YEAR_BALANCE",           "MEDIUM");  // the new leave year's opening balance (YE-05)
        m.put("LEAVE_TEAM_UNUSED_DIGEST",         "MEDIUM");  // to managers: reports with unused leave (YE-05)
        m.put("LEAVE_YEAR_CHANGED",               "MEDIUM");  // to everyone: the leave year changed (or the change was undone)
        m.put("EXPENSE_MANAGER_APPROVED",         "MEDIUM");
        m.put("EXPENSE_FINAL_APPROVED",           "MEDIUM");
        m.put("EXPENSE_PAID",                     "MEDIUM");
        m.put("ASSET_REQUEST_APPROVED",           "MEDIUM");
        m.put("ASSET_ASSIGNED",                   "MEDIUM");
        m.put("ASSET_REQUEST_FULFILLED",          "MEDIUM");
        m.put("DOCUMENT_VERIFIED",                "MEDIUM");
        m.put("DOCUMENT_REMINDER",                "MEDIUM");
        m.put("ATTENDANCE_REQUEST_APPROVED",      "MEDIUM");
        m.put("OVERTIME_APPROVED",                "MEDIUM");
        m.put("REGULARIZATION_APPROVED",          "MEDIUM");
        m.put("REGULARIZATION_PARTIALLY_APPROVED","MEDIUM");
        m.put("POLICY_PUBLISHED",                 "MEDIUM");
        m.put("POLICY_REMINDER",                  "MEDIUM");
        m.put("ANNOUNCEMENT",                     "MEDIUM");
        m.put("HELP_CONTENT_APPROVED",            "MEDIUM");
        m.put("HELPDESK_TICKET_REPLIED",          "MEDIUM");
        m.put("HELPDESK_TICKET_STATUS_CHANGED",   "MEDIUM");
        m.put("HELPDESK_TICKET_ASSIGNED",         "MEDIUM");
        m.put("HELPDESK_TICKET_RESOLVED",         "MEDIUM");
        m.put("HELPDESK_TICKET_CLOSED",           "MEDIUM");
        m.put("KUDOS",                            "MEDIUM");
        m.put("BIRTHDAY_WISH",                    "MEDIUM");
        m.put("ACCOUNT",                          "MEDIUM");
        m.put("GOVERNANCE",                       "HIGH");    // V346: Account Owner / Super Admin boundary changes
        m.put("REVERT",                           "MEDIUM");  // HR revert/undo of a record that concerns you
        // LOW — purely informational
        m.put("BIRTHDAY",                         "LOW");  // to the birthday person themselves: celebratory, not actionable
        m.put("BIRTHDAY_TODAY_HR",                "LOW");  // to HR/Super Admin: awareness, not actionable
        m.put("SECURITY",                         "LOW");
        m.put("LEAVE_REQUEST_UPDATED",            "MEDIUM");  // to the approver: a pending request was changed by the employee
        m.put("LEAVE_CANCELLATION_WITHDRAWN",     "LOW");  // to the approver: a pending cancellation was taken back
        m.put("HOLIDAY_ADDED",                    "LOW");  // to everyone at the location, at most once a day
        m.put("HOLIDAY_CHANGED",                  "MEDIUM");  // to everyone at the location: a coming holiday moved, renamed or removed
        m.put("LEAVE_WITHDRAWN",                  "LOW");  // LV-08: to the approver: a pending request was withdrawn
        m.put("LEAVE_LEVEL_APPROVED",             "LOW");  // LV-12: to the employee: one level approved, the next one is deciding
        m.put("LEAVE_APPROVAL_DELEGATED",         "MEDIUM");  // LV-12: to the delegate: approvals handed over (or taken back)
        m.put("LEAVE_APPROVAL_ESCALATED",         "HIGH");  // LV-12: an approval level's SLA passed: the next level must act
        m.put("PROFILE_UPDATED_BY_HR",            "LOW");  // to the employee: HR corrected their personal details
        m.put("LEAVE_OPTIONAL_HOLIDAY_TAKEN",     "LOW");  // LV-14: to the manager: an optional holiday taken (no approval needed)
        m.put("WEB_CLOCK_IN_NOTICE",               "LOW");  // goes to manager: informational only, no action
        return java.util.Collections.unmodifiableMap(m);
    }

    private final NotificationRepository notificationRepository;

    /**
     * Create a notification. Always silent — exceptions are caught so a notification
     * failure never aborts the calling transaction.
     */
    /** US-E15: set by Spring when the exit module is present; keeps NotificationService's constructor unchanged. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ExitNotificationHook exitHook;

    /** Only {@link #sendToAll} needs it; a field for the same reason. Null in unit tests, where it saves row by row. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    private static final int BATCH = 500;

    /**
     * The same notification to many people (a whole location), as JDBC batches: one insert per person would run past
     * the transaction timeout on the remote database. Commits on its own and never throws, so call it after the
     * change it is about has been committed. Not for the exit types, which {@link #send} screens per person.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = Exception.class)
    public void sendToAll(java.util.Collection<UUID> userIds, String type, String title, String message, String linkPath) {
        if (userIds == null) return;
        List<UUID> recipients = userIds.stream().distinct().filter(id -> wanted(id, type, linkPath)).toList();
        if (recipients.isEmpty()) return;
        if (jdbcTemplate == null) { // unit tests without a database
            recipients.forEach(id -> send(id, type, title, message, linkPath));
            return;
        }
        try {
            String priority = PRIORITY_BY_TYPE.getOrDefault(type, "MEDIUM");
            jdbcTemplate.batchUpdate(
                    "INSERT INTO notifications (user_id, type, title, message, link_path, is_read, priority, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, FALSE, ?, CURRENT_TIMESTAMP)",
                    recipients, BATCH, (ps, userId) -> {
                        ps.setObject(1, userId);
                        ps.setString(2, type);
                        ps.setString(3, title);
                        ps.setString(4, message);
                        ps.setString(5, linkPath);
                        ps.setString(6, priority);
                    });
        } catch (Exception e) {
            log.warn("Failed to persist {} notification for {} users: {}", type, recipients.size(), e.getMessage());
        }
    }

    /** The person's own switches (User preferences); optional for the same reason as the hook above. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationPreferenceService preferences;

    public void send(UUID userId, String type, String title, String message, String linkPath) {
        if (!wanted(userId, type, linkPath)) return;
        boolean exit = exitHook != null && ExitNotificationHook.applies(type);
        if (exit && !exitHook.allow(userId)) return; // an absconding employee is told nothing
        try {
            String priority = PRIORITY_BY_TYPE.getOrDefault(type, "MEDIUM");
            notificationRepository.save(Notification.builder()
                    .userId(userId)
                    .type(type)
                    .title(title)
                    .message(message)
                    .linkPath(linkPath)
                    .priority(priority)
                    .build());
        } catch (Exception e) {
            log.warn("Failed to persist notification for user {}: {}", userId, e.getMessage());
        }
        if (exit) exitHook.email(userId, title, message);
    }

    private boolean wanted(UUID userId, String type, String linkPath) {
        try {
            return preferences == null || preferences.allowsInApp(userId, type, linkPath);
        } catch (Exception e) {
            log.warn("Could not read notification preferences, sending anyway: {}", e.getMessage());
            return true;
        }
    }

    @Transactional(readOnly = true)
    public Page<NotificationDto> getNotifications(UUID userId, int page, int size) {
        return notificationRepository
                .findByUserIdOrderByCreatedAtDesc(userId, PageRequest.of(page, size))
                .map(this::toDto);
    }

    /**
     * The Notifications page: the caller's own notifications across every page, narrowed by the filters given
     * (a null or blank one is not applied). {@code category} is a {@link NotificationCategories} name.
     */
    @Transactional(readOnly = true)
    public Page<NotificationDto> search(UUID userId, String text, String category, String priority, Boolean read,
                                        boolean oldestFirst, int page, int size) {
        Specification<Notification> spec = NotificationSpecifications.ofUser(userId);
        if (text != null && !text.isBlank()) spec = spec.and(NotificationSpecifications.textContains(text.trim()));
        if (priority != null && !priority.isBlank()) spec = spec.and(NotificationSpecifications.priority(priority));
        if (read != null) spec = spec.and(NotificationSpecifications.read(read));
        if (category != null && !category.isBlank()) {
            java.util.List<String> prefixes = NotificationCategories.prefixes(category);
            spec = spec.and(prefixes.isEmpty()
                    ? Specification.not(NotificationSpecifications.typeStartsWithAny(NotificationCategories.allPrefixes()))
                    : NotificationSpecifications.typeStartsWithAny(prefixes));
        }
        Sort sort = Sort.by(oldestFirst ? Sort.Direction.ASC : Sort.Direction.DESC, "createdAt", "id");
        return notificationRepository.findAll(spec, PageRequest.of(page, size, sort)).map(this::toDto);
    }

    /** Backs the notification bell — unread only, newest first. */
    @Transactional(readOnly = true)
    public Page<NotificationDto> getUnreadNotifications(UUID userId, int page, int size) {
        return notificationRepository
                .findByUserIdAndReadFalseOrderByCreatedAtDesc(userId, PageRequest.of(page, size))
                .map(this::toDto);
    }

    @Transactional(readOnly = true)
    public long getUnreadCount(UUID userId) {
        return notificationRepository.countByUserIdAndReadFalse(userId);
    }

    @Transactional
    public void markRead(Long notificationId, UUID userId) {
        notificationRepository.findById(notificationId).ifPresent(n -> {
            if (n.getUserId().equals(userId)) {
                n.setRead(true);
                notificationRepository.save(n);
            }
        });
    }

    @Transactional
    public void markAllRead(UUID userId) {
        notificationRepository.markAllReadByUserId(userId);
    }

    private NotificationDto toDto(Notification n) {
        return NotificationDto.builder()
                .id(n.getId())
                .type(n.getType())
                .category(NotificationCategories.of(n.getType()))
                .title(n.getTitle())
                .message(n.getMessage())
                .linkPath(n.getLinkPath())
                .read(n.isRead())
                .priority(n.getPriority())
                .createdAt(n.getCreatedAt())
                .build();
    }
}
