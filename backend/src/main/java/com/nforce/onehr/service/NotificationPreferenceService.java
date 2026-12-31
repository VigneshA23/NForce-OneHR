package com.nforce.onehr.service;

import com.nforce.onehr.dto.NotificationPreferencesDto;
import com.nforce.onehr.entity.NotificationPreference;
import com.nforce.onehr.repository.NotificationPreferenceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The switches under User preferences → Notifications, honoured where notifications are created
 * ({@link NotificationService#send}) and where the email copy of one is sent ({@link EmailService}).
 *
 * <p>Only the types listed here can ever be muted. Anything else — passwords and access changes, a request
 * waiting for the person's decision, a policy to acknowledge, a rejected or expiring document, a penalty, an
 * exit step — always arrives, whatever the switches say.
 *
 * <p>Bulk sends ask once per recipient, so the answer comes from a short-lived snapshot of the people who
 * switched something off (usually a handful), never from a query per recipient.
 */
@Service
@RequiredArgsConstructor
public class NotificationPreferenceService {

    enum Switch { EMAIL, HR_ANNOUNCEMENTS, LEAVE_UPDATES, APPROVAL_UPDATES, DOCUMENT_REMINDERS }

    /** Another server instance's change is seen within this long; this one's own at once. */
    private static final long SNAPSHOT_TTL_MILLIS = 30_000;

    private static final Map<String, Switch> SWITCH_BY_TYPE = Map.of(
            "ANNOUNCEMENT", Switch.HR_ANNOUNCEMENTS,
            "LEAVE_APPROVED", Switch.LEAVE_UPDATES,
            "LEAVE_REJECTED", Switch.LEAVE_UPDATES,
            "LEAVE_LEVEL_APPROVED", Switch.LEAVE_UPDATES,
            "DOCUMENT_REMINDER", Switch.DOCUMENT_REMINDERS,
            "DOCUMENT_VERIFIED", Switch.DOCUMENT_REMINDERS);

    /** A request in the approver's own queue that no longer needs them. The requester's copy of the same type is never muted. */
    private static final Set<String> APPROVER_STATUS_TYPES = Set.of(
            "LEAVE_WITHDRAWN", "LEAVE_CANCELLATION_WITHDRAWN", "ATTENDANCE_REQUEST_WITHDRAWN", "ATTENDANCE_REQUEST_CANCELLED", "ATTENDANCE_REQUEST_AUTO_APPROVED");
    private static final String APPROVAL_CENTER_LINK = "/approvals";

    private final NotificationPreferenceRepository repository;

    private record Snapshot(long loadedAt, Map<Switch, Set<UUID>> off, Set<String> emailOff) { }

    private volatile Snapshot snapshot;

    @Transactional(readOnly = true)
    public NotificationPreferencesDto get(UUID userId) {
        return toDto(repository.findById(userId).orElseGet(NotificationPreference::new));
    }

    @Transactional
    public NotificationPreferencesDto save(UUID userId, NotificationPreferencesDto dto) {
        NotificationPreference p = repository.findById(userId)
                .orElseGet(() -> NotificationPreference.builder().userId(userId).build());
        p.setEmailCopies(dto.emailCopies());
        p.setHrAnnouncements(dto.hrAnnouncements());
        p.setLeaveUpdates(dto.leaveUpdates());
        p.setApprovalUpdates(dto.approvalUpdates());
        p.setDocumentReminders(dto.documentReminders());
        return toDto(repository.save(p));
    }

    /** Called once a change is committed, so the next send reads it. */
    public void refresh() {
        snapshot = null;
    }

    /** False when the person switched this kind of in-app notification off. */
    public boolean allowsInApp(UUID userId, String type, String linkPath) {
        Switch s = switchFor(type, linkPath);
        return s == null || !current().off().get(s).contains(userId);
    }

    /** False when the person asked not to be emailed copies of what they already get in the app. */
    public boolean allowsEmailCopy(String email) {
        return email == null || !current().emailOff().contains(email.toLowerCase(Locale.ROOT));
    }

    static Switch switchFor(String type, String linkPath) {
        if (type == null) return null;
        if (APPROVER_STATUS_TYPES.contains(type)) {
            return linkPath != null && linkPath.startsWith(APPROVAL_CENTER_LINK) ? Switch.APPROVAL_UPDATES : null;
        }
        return SWITCH_BY_TYPE.get(type);
    }

    private Snapshot current() {
        Snapshot s = snapshot;
        if (s != null && System.currentTimeMillis() - s.loadedAt() < SNAPSHOT_TTL_MILLIS) {
            return s;
        }
        Map<Switch, Set<UUID>> off = new EnumMap<>(Switch.class);
        for (Switch each : Switch.values()) off.put(each, new HashSet<>());
        Set<String> emailOff = new HashSet<>();
        for (NotificationPreferenceRepository.OptOut o : repository.findOptOuts()) {
            NotificationPreference p = o.getPreference();
            if (!p.isEmailCopies() && o.getEmail() != null) emailOff.add(o.getEmail().toLowerCase(Locale.ROOT));
            if (!p.isHrAnnouncements()) off.get(Switch.HR_ANNOUNCEMENTS).add(p.getUserId());
            if (!p.isLeaveUpdates()) off.get(Switch.LEAVE_UPDATES).add(p.getUserId());
            if (!p.isApprovalUpdates()) off.get(Switch.APPROVAL_UPDATES).add(p.getUserId());
            if (!p.isDocumentReminders()) off.get(Switch.DOCUMENT_REMINDERS).add(p.getUserId());
        }
        s = new Snapshot(System.currentTimeMillis(), off, emailOff);
        snapshot = s;
        return s;
    }

    private static NotificationPreferencesDto toDto(NotificationPreference p) {
        return new NotificationPreferencesDto(p.isEmailCopies(), p.isHrAnnouncements(), p.isLeaveUpdates(),
                p.isApprovalUpdates(), p.isDocumentReminders());
    }
}
