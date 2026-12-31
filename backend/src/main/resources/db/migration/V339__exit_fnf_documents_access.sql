-- US-E11 F&F settlement, US-E12 exit documents, US-E13 post-exit access, US-E14 settings. Additive and idempotent.

-- ---------------------------------------------------------------- policy configuration (US-E11 / E13 / E14)
ALTER TABLE exit_settings
    ADD COLUMN IF NOT EXISTS encash_basis              VARCHAR(10)   NOT NULL DEFAULT 'BASIC',
    ADD COLUMN IF NOT EXISTS encash_divisor            INT           NOT NULL DEFAULT 30,
    ADD COLUMN IF NOT EXISTS encash_max_days           NUMERIC(6,1),
    ADD COLUMN IF NOT EXISTS gratuity_enabled          BOOLEAN       NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS gratuity_min_years        INT           NOT NULL DEFAULT 5,
    ADD COLUMN IF NOT EXISTS gratuity_round_up_days    INT           NOT NULL DEFAULT 240,
    ADD COLUMN IF NOT EXISTS gratuity_divisor          INT           NOT NULL DEFAULT 26,
    ADD COLUMN IF NOT EXISTS gratuity_days             INT           NOT NULL DEFAULT 15,
    ADD COLUMN IF NOT EXISTS gratuity_cap              NUMERIC(14,2) NOT NULL DEFAULT 2000000,
    ADD COLUMN IF NOT EXISTS fnf_payment_days          INT           NOT NULL DEFAULT 2,
    ADD COLUMN IF NOT EXISTS ex_access_days            INT           NOT NULL DEFAULT 365,
    ADD COLUMN IF NOT EXISTS reason_codes              VARCHAR(2000) NOT NULL DEFAULT '';

DO $$ BEGIN
    ALTER TABLE exit_settings ADD CONSTRAINT chk_exit_encash_basis CHECK (encash_basis IN ('BASIC','BASIC_DA'));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- ---------------------------------------------------------------- exited employees
ALTER TABLE employees ADD COLUMN IF NOT EXISTS exited_at TIMESTAMP;
ALTER TABLE exit_cases ADD COLUMN IF NOT EXISTS exited_at TIMESTAMP;

-- ---------------------------------------------------------------- F&F sheet (one per exit case)
CREATE TABLE IF NOT EXISTS exit_fnf (
    id               UUID PRIMARY KEY,
    case_id          UUID          NOT NULL UNIQUE REFERENCES exit_cases(id) ON DELETE CASCADE,
    status           VARCHAR(12)   NOT NULL DEFAULT 'DRAFT',
    total_earnings   NUMERIC(14,2) NOT NULL DEFAULT 0,
    total_deductions NUMERIC(14,2) NOT NULL DEFAULT 0,
    net_amount       NUMERIC(14,2) NOT NULL DEFAULT 0,
    payment_date     DATE,
    notes            TEXT,
    calculated_at    TIMESTAMP,
    finalized_by     UUID,
    finalized_at     TIMESTAMP,
    reopen_count     INT           NOT NULL DEFAULT 0,
    reopen_reason    TEXT,
    reopened_by      UUID,
    reopened_at      TIMESTAMP,
    created_at       TIMESTAMP     NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_exit_fnf_status CHECK (status IN ('DRAFT','FINALIZED'))
);

-- ---------------------------------------------------------------- generated exit documents (letters, F&F statement)
CREATE TABLE IF NOT EXISTS exit_documents (
    id               UUID PRIMARY KEY,
    case_id          UUID         NOT NULL REFERENCES exit_cases(id) ON DELETE CASCADE,
    doc_type         VARCHAR(20)  NOT NULL,
    file_name        VARCHAR(200) NOT NULL,
    content          BYTEA        NOT NULL,
    override_reason  TEXT,
    generated_by     UUID,
    generated_at     TIMESTAMP    NOT NULL DEFAULT NOW(),
    emailed_at       TIMESTAMP,
    CONSTRAINT chk_exit_document_type CHECK (doc_type IN ('RELIEVING','EXPERIENCE','FNF_STATEMENT')),
    CONSTRAINT uq_exit_document UNIQUE (case_id, doc_type)
);
CREATE INDEX IF NOT EXISTS idx_exit_documents_case ON exit_documents (case_id);
