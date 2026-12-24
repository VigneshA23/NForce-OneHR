-- When the employee last changed a pending leave request (dates, type, reason or attachment); null = never edited.
-- Shown in the Submitted column of My Requests and the Approvals queue with an "Updated" tag.
ALTER TABLE leave_requests ADD COLUMN edited_at TIMESTAMP;
