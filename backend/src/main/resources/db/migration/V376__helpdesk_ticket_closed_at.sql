-- When a Help Desk ticket was closed, so its 7-day reopen window is counted from that moment and not from the
-- last change (rating a closed ticket used to extend it). Null on tickets closed before this; those keep using updated_at.
ALTER TABLE helpdesk_tickets ADD COLUMN IF NOT EXISTS closed_at TIMESTAMPTZ;
