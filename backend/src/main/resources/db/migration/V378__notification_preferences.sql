-- User preferences > Notifications: each person's own switches. No row = everything on (the default),
-- so nothing changes for anybody until they turn something off.
CREATE TABLE IF NOT EXISTS notification_preferences (
    user_id            UUID PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    email_copies       BOOLEAN NOT NULL DEFAULT TRUE,
    hr_announcements   BOOLEAN NOT NULL DEFAULT TRUE,
    leave_updates      BOOLEAN NOT NULL DEFAULT TRUE,
    approval_updates   BOOLEAN NOT NULL DEFAULT TRUE,
    document_reminders BOOLEAN NOT NULL DEFAULT TRUE,
    updated_at         TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
