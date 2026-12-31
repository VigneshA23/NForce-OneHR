-- NForce OneHR — Flyway Migration V348
-- HR Revert / Undo journal.
--
--   revertable_operations  one row per revertible HR operation, written by the operation's own service in the
--                          same transaction (RevertJournal.record). It stores the exact prior and resulting
--                          state (ids and values, not display names), so a revert restores only what that
--                          operation changed and can detect anything changed since. Only operations performed
--                          after this migration are revertible; older ones have no recorded prior state.
--   revert_transactions    append-only history of every revert and redo (actor, mandatory reason, the state
--                          immediately before and after). Immutable (trigger). At most one REDO per operation.
--
-- The original audit_log rows are never touched; reverts add their own audit rows.
--
-- Rollback: DROP TABLE revert_transactions, revertable_operations; DROP FUNCTION revert_transactions_block_change();

CREATE TABLE IF NOT EXISTS revertable_operations (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    module          VARCHAR(30)  NOT NULL,
    operation_type  VARCHAR(60)  NOT NULL,
    target_type     VARCHAR(60)  NOT NULL,
    target_id       VARCHAR(64)  NOT NULL,
    subject_user_id UUID,
    actor_id        UUID,
    performed_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    summary         VARCHAR(300),
    before_state    JSONB,
    after_state     JSONB,
    side_effects    JSONB,
    redoable        BOOLEAN      NOT NULL DEFAULT FALSE,
    status          VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    version         BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_revertable_operation_status CHECK (status IN ('ACTIVE', 'REVERTED', 'REDONE'))
);
CREATE INDEX IF NOT EXISTS idx_revertable_operations_target
    ON revertable_operations(module, target_type, target_id, performed_at DESC);
CREATE INDEX IF NOT EXISTS idx_revertable_operations_subject ON revertable_operations(subject_user_id);
CREATE INDEX IF NOT EXISTS idx_revertable_operations_performed ON revertable_operations(performed_at DESC);

CREATE TABLE IF NOT EXISTS revert_transactions (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    operation_id        UUID         NOT NULL REFERENCES revertable_operations(id),
    kind                VARCHAR(10)  NOT NULL,
    actor_id            UUID         NOT NULL,
    reason              VARCHAR(500) NOT NULL,
    state_before_action JSONB,
    state_after_action  JSONB,
    redo_available      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_revert_transaction_kind CHECK (kind IN ('REVERT', 'REDO'))
);
CREATE INDEX IF NOT EXISTS idx_revert_transactions_operation ON revert_transactions(operation_id, created_at);
CREATE INDEX IF NOT EXISTS idx_revert_transactions_created ON revert_transactions(created_at DESC);
-- Redo is one-time only.
CREATE UNIQUE INDEX IF NOT EXISTS ux_revert_transactions_one_redo ON revert_transactions(operation_id) WHERE kind = 'REDO';

-- Revert history is permanent.
CREATE OR REPLACE FUNCTION revert_transactions_block_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Revert history is immutable (% on %)', TG_OP, TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_revert_transactions_immutable ON revert_transactions;
CREATE TRIGGER trg_revert_transactions_immutable
    BEFORE UPDATE OR DELETE ON revert_transactions
    FOR EACH ROW EXECUTE FUNCTION revert_transactions_block_change();
