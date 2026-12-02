-- US-E07 HR-initiated exits, US-E08 clearance checklist, US-E09 asset return tracking, US-E10 exit interview.
-- Additive and idempotent.

-- ---------------------------------------------------------------- settings
ALTER TABLE exit_settings
    ADD COLUMN IF NOT EXISTS retirement_age         INT NOT NULL DEFAULT 60,
    ADD COLUMN IF NOT EXISTS interview_window_days  INT NOT NULL DEFAULT 7;

-- ---------------------------------------------------------------- cases
ALTER TABLE exit_cases
    ADD COLUMN IF NOT EXISTS initiated_by_hr        BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS immediate              BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS immediate_effect       BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS absent_since           DATE,
    ADD COLUMN IF NOT EXISTS notices_sent_dates     VARCHAR(500),
    ADD COLUMN IF NOT EXISTS fnf_hold               BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS fnf_hold_reason        TEXT,
    ADD COLUMN IF NOT EXISTS fnf_released_by        UUID,
    ADD COLUMN IF NOT EXISTS fnf_released_at        TIMESTAMP,
    ADD COLUMN IF NOT EXISTS fnf_release_comment    TEXT,
    ADD COLUMN IF NOT EXISTS access_revoke_on       DATE,
    ADD COLUMN IF NOT EXISTS clearance_completed_at TIMESTAMP;

ALTER TABLE exit_cases DROP CONSTRAINT IF EXISTS chk_exit_case_status;
ALTER TABLE exit_cases ADD CONSTRAINT chk_exit_case_status CHECK (status IN
    ('PENDING_MANAGER','UNDER_DISCUSSION','PENDING_HR','APPROVED','CLEARANCE_COMPLETED','REJECTED','WITHDRAWN','COMPLETED'));

DROP INDEX IF EXISTS uq_exit_case_active;
CREATE UNIQUE INDEX uq_exit_case_active ON exit_cases (employee_user_id)
    WHERE status IN ('PENDING_MANAGER','UNDER_DISCUSSION','PENDING_HR','APPROVED','CLEARANCE_COMPLETED');

-- ---------------------------------------------------------------- clearance tasks, template and owners
ALTER TABLE exit_clearance_tasks
    ADD COLUMN IF NOT EXISTS owner_user_id    UUID,
    ADD COLUMN IF NOT EXISTS due_date         DATE,
    ADD COLUMN IF NOT EXISTS remarks          TEXT,
    ADD COLUMN IF NOT EXISTS dues_amount      NUMERIC(14,2),
    ADD COLUMN IF NOT EXISTS tracks_assets    BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS auto_key         VARCHAR(30),
    ADD COLUMN IF NOT EXISTS last_reminded_on DATE,
    ADD COLUMN IF NOT EXISTS updated_at       TIMESTAMP NOT NULL DEFAULT NOW();

ALTER TABLE exit_clearance_tasks DROP CONSTRAINT IF EXISTS chk_exit_clearance_status;
ALTER TABLE exit_clearance_tasks ADD CONSTRAINT chk_exit_clearance_status
    CHECK (status IN ('PENDING','CLEARED','DUES_FOUND','CANCELLED'));

CREATE TABLE IF NOT EXISTS exit_clearance_template (
    id                  UUID PRIMARY KEY,
    department          VARCHAR(40)  NOT NULL,
    title               VARCHAR(200) NOT NULL,
    due_days_before_lwd INT          NOT NULL DEFAULT 3 CHECK (due_days_before_lwd BETWEEN 0 AND 365),
    tracks_assets       BOOLEAN      NOT NULL DEFAULT FALSE,
    auto_key            VARCHAR(30),
    sort_order          INT          NOT NULL DEFAULT 0,
    active              BOOLEAN      NOT NULL DEFAULT TRUE
);

INSERT INTO exit_clearance_template (id, department, title, due_days_before_lwd, tracks_assets, auto_key, sort_order)
SELECT gen_random_uuid(), v.department, v.title, v.due_days, v.tracks_assets, v.auto_key, v.sort_order
FROM (VALUES
    ('LINE_MANAGER', 'Knowledge transfer and handover',              5, FALSE, NULL,             10),
    ('IT',           'Return laptop and accessories',                2, TRUE,  NULL,             20),
    ('IT',           'Revoke system access and email',               0, FALSE, NULL,             30),
    ('ADMIN',        'Return access card, ID card and other assets', 2, TRUE,  NULL,             40),
    ('FINANCE',      'Settle advances, loans and reimbursements',    3, FALSE, NULL,             50),
    ('HR',           'Exit interview',                               1, FALSE, 'EXIT_INTERVIEW', 60),
    ('HR',           'Collect and verify exit documents',            1, FALSE, NULL,             70)
) AS v(department, title, due_days, tracks_assets, auto_key, sort_order)
WHERE NOT EXISTS (SELECT 1 FROM exit_clearance_template);

-- Who owns a department's clearance tasks (LINE_MANAGER is the reporting manager; HR falls back to HR approvers).
CREATE TABLE IF NOT EXISTS exit_clearance_owners (
    id         UUID PRIMARY KEY,
    department VARCHAR(40) NOT NULL,
    user_id    UUID        NOT NULL,
    CONSTRAINT uq_exit_clearance_owner UNIQUE (department, user_id)
);

-- ---------------------------------------------------------------- asset returns (per exiting employee's assets)
CREATE TABLE IF NOT EXISTS exit_asset_returns (
    id               UUID PRIMARY KEY,
    case_id          UUID        NOT NULL REFERENCES exit_cases(id) ON DELETE CASCADE,
    asset_id         BIGINT      NOT NULL,
    assignment_id    BIGINT,
    status           VARCHAR(12) NOT NULL DEFAULT 'PENDING',
    return_condition VARCHAR(20),
    returned_on      DATE,
    recovery_amount  NUMERIC(14,2),
    remarks          TEXT,
    updated_by       UUID,
    updated_at       TIMESTAMP   NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_exit_asset_return_status CHECK (status IN ('PENDING','RETURNED','LOST','DAMAGED')),
    CONSTRAINT uq_exit_asset_return UNIQUE (case_id, asset_id)
);
CREATE INDEX IF NOT EXISTS idx_exit_asset_returns_case ON exit_asset_returns (case_id);

-- ---------------------------------------------------------------- settlement lines: several per type (dues, assets)
ALTER TABLE exit_settlement_lines ADD COLUMN IF NOT EXISTS ref_id VARCHAR(64);
ALTER TABLE exit_settlement_lines DROP CONSTRAINT IF EXISTS uq_exit_settlement_line;
CREATE UNIQUE INDEX IF NOT EXISTS uq_exit_settlement_line_ref ON exit_settlement_lines (case_id, line_type, COALESCE(ref_id, ''));

-- ---------------------------------------------------------------- exit interview
CREATE TABLE IF NOT EXISTS exit_interview_questions (
    id        UUID PRIMARY KEY,
    position  INT          NOT NULL DEFAULT 0,
    kind      VARCHAR(10)  NOT NULL CHECK (kind IN ('RATING','TEXT')),
    category  VARCHAR(20),
    prompt    VARCHAR(500) NOT NULL,
    required  BOOLEAN      NOT NULL DEFAULT TRUE,
    active    BOOLEAN      NOT NULL DEFAULT TRUE
);

INSERT INTO exit_interview_questions (id, position, kind, category, prompt, required)
SELECT gen_random_uuid(), v.position, v.kind, v.category, v.prompt, v.required
FROM (VALUES
    (10, 'RATING', 'MANAGER',      'How would you rate the support and guidance you received from your manager?', TRUE),
    (20, 'RATING', 'GROWTH',       'How would you rate your growth and learning opportunities here?',            TRUE),
    (30, 'RATING', 'COMPENSATION', 'How would you rate your compensation and benefits?',                          TRUE),
    (40, 'RATING', 'CULTURE',      'How would you rate the culture and working environment?',                    TRUE),
    (50, 'TEXT',   NULL,           'What is the main reason you decided to leave?',                              TRUE),
    (60, 'TEXT',   NULL,           'What could we have done differently to keep you?',                           FALSE),
    (70, 'TEXT',   NULL,           'Is there anything else you would like to share?',                            FALSE)
) AS v(position, kind, category, prompt, required)
WHERE NOT EXISTS (SELECT 1 FROM exit_interview_questions);

CREATE TABLE IF NOT EXISTS exit_interview_responses (
    id           UUID PRIMARY KEY,
    case_id      UUID      NOT NULL UNIQUE REFERENCES exit_cases(id) ON DELETE CASCADE,
    submitted_at TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS exit_interview_answers (
    id          UUID PRIMARY KEY,
    response_id UUID NOT NULL REFERENCES exit_interview_responses(id) ON DELETE CASCADE,
    question_id UUID NOT NULL,
    rating      INT CHECK (rating BETWEEN 1 AND 5),
    answer_text TEXT
);
CREATE INDEX IF NOT EXISTS idx_exit_interview_answers_response ON exit_interview_answers (response_id);
