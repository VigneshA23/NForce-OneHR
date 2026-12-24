package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/** One person's notification switches (User preferences). No row means everything is on. */
@Entity
@Table(name = "notification_preferences")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class NotificationPreference {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "email_copies", nullable = false)
    @Builder.Default
    private boolean emailCopies = true;

    @Column(name = "hr_announcements", nullable = false)
    @Builder.Default
    private boolean hrAnnouncements = true;

    @Column(name = "leave_updates", nullable = false)
    @Builder.Default
    private boolean leaveUpdates = true;

    @Column(name = "approval_updates", nullable = false)
    @Builder.Default
    private boolean approvalUpdates = true;

    @Column(name = "document_reminders", nullable = false)
    @Builder.Default
    private boolean documentReminders = true;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    protected void touch() {
        updatedAt = LocalDateTime.now();
    }
}
