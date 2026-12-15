-- HR Revert/Undo, module support (R3 / R5).
--
-- 1. Regularization: an approved regularization that HR reverts gets the status REVERTED (the attendance row is
--    restored to what it was before), and the approval trail gains a REVERTED row. A redo puts it back to APPROVED.
-- 2. Policies: DELETE becomes an archive (D7). Archived rows stay in the table with their acknowledgments; every
--    read filters them out.
--
-- Additive only: existing rows are unaffected. Idempotent (constraints are dropped and recreated, columns use
-- IF NOT EXISTS).
--
-- Rollback (un-archive or remove archived policies and REVERTED regularizations first):
--   ALTER TABLE regularization_requests DROP CONSTRAINT IF EXISTS regularization_requests_status_check;
--   ALTER TABLE regularization_requests ADD CONSTRAINT regularization_requests_status_check
--     CHECK (status IN ('PENDING','PARTIALLY_APPROVED','APPROVED','REJECTED'));
--   ALTER TABLE regularization_approvals DROP CONSTRAINT IF EXISTS regularization_approvals_action_type_check;
--   ALTER TABLE regularization_approvals ADD CONSTRAINT regularization_approvals_action_type_check
--     CHECK (action_type IN ('APPROVED','REJECTED'));
--   DROP INDEX IF EXISTS idx_policies_archived_at;
--   ALTER TABLE policies DROP COLUMN IF EXISTS archived_at, DROP COLUMN IF EXISTS archived_by,
--     DROP COLUMN IF EXISTS archive_reason;

ALTER TABLE regularization_requests DROP CONSTRAINT IF EXISTS regularization_requests_status_check;
ALTER TABLE regularization_requests ADD CONSTRAINT regularization_requests_status_check
    CHECK (status IN ('PENDING', 'PARTIALLY_APPROVED', 'APPROVED', 'REJECTED', 'REVERTED'));

ALTER TABLE regularization_approvals DROP CONSTRAINT IF EXISTS regularization_approvals_action_type_check;
ALTER TABLE regularization_approvals ADD CONSTRAINT regularization_approvals_action_type_check
    CHECK (action_type IN ('APPROVED', 'REJECTED', 'REVERTED', 'REDONE'));

ALTER TABLE policies ADD COLUMN IF NOT EXISTS archived_at TIMESTAMPTZ;
ALTER TABLE policies ADD COLUMN IF NOT EXISTS archived_by UUID REFERENCES users(id);
ALTER TABLE policies ADD COLUMN IF NOT EXISTS archive_reason TEXT;
CREATE INDEX IF NOT EXISTS idx_policies_archived_at ON policies (archived_at);
