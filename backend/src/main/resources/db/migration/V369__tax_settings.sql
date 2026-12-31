-- TX-03: tax and deduction settings (global while there is one pay group). Defaults reproduce today's behaviour, so nobody's
-- current windows move. The declaration / proof / regime windows themselves stay in tax_window and tax_regime_window.
CREATE TABLE IF NOT EXISTS tax_settings (
    id                                  INT PRIMARY KEY CHECK (id = 1),
    monthly_cutoff_day                  INT          NOT NULL DEFAULT 22 CHECK (monthly_cutoff_day BETWEEN 1 AND 28),
    new_joiner_declaration_days         INT          NOT NULL DEFAULT 30 CHECK (new_joiner_declaration_days >= 0),
    new_joiner_declaration_final_cutoff DATE,
    require_approval_for_changes        BOOLEAN      NOT NULL DEFAULT FALSE,
    allow_late_declarations             BOOLEAN      NOT NULL DEFAULT FALSE,
    require_approval_for_late           BOOLEAN      NOT NULL DEFAULT TRUE,
    reminders_enabled                   BOOLEAN      NOT NULL DEFAULT FALSE,
    proofs_required                     BOOLEAN      NOT NULL DEFAULT TRUE,
    allow_regime_choice                 BOOLEAN      NOT NULL DEFAULT TRUE,
    new_joiner_regime_days              INT          NOT NULL DEFAULT 30 CHECK (new_joiner_regime_days >= 0),
    new_joiner_regime_final_cutoff      DATE,
    professional_tax_enabled            BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_at                          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by                          UUID REFERENCES users(id)
);
INSERT INTO tax_settings (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

-- Declaration approval. APPROVED = counts (auto-approved when made before the cut-off); PENDING = a new (late) declaration waiting for
-- review, not counted; CHANGE_PENDING = an edit/deletion waiting for review (the live values keep counting until it is approved);
-- REJECTED = a rejected new declaration, not counted.
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS approval_status VARCHAR(14) NOT NULL DEFAULT 'APPROVED'
    CHECK (approval_status IN ('APPROVED', 'PENDING', 'CHANGE_PENDING', 'REJECTED'));
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS late BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS counts_from DATE;
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS pending_category VARCHAR(20);
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS pending_name VARCHAR(120);
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS pending_amount NUMERIC(14,2);
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS pending_delete BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS approval_comment VARCHAR(500);
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS approval_by UUID REFERENCES users(id);
ALTER TABLE tax_declaration ADD COLUMN IF NOT EXISTS approval_at TIMESTAMPTZ;
