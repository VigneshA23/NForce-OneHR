-- LV-11: leave ledger and HR balance adjustments.
--
-- leave_ledger_entries: every movement of a yearly paid-leave balance (one row of leave_balances), append-only.
-- The balance rows stay where they are and are still what the app computes with; every place that changes them
-- now also writes an entry, so the entries of a balance always sum to what it holds (see reconciliation below).
--   entry_type  OPENING        balance before the ledger started, an opening-balance upload, or the backfill below
--               ACCRUAL        credited by the accrual engine (negative when a re-credit lowers it)
--               AVAILED        approved leave (negative)
--               CANCELLED      approved leave cancelled, days given back (positive)
--               PENALTY        attendance penalty deduction (negative; positive when the penalty is reversed)
--               CARRY_FORWARD  days carried into this year (positive) or out of the closed year (negative)
--               LAPSE          unused days lapsing at year end, or carried-forward days expiring (negative)
--               ENCASHMENT     unused days encashed at year end (negative)
--               ADJUSTMENT     HR's manual credit / debit, with a reason
--   bucket      CURRENT (this year's credit) or CARRIED_FORWARD.
--   days        signed.
-- Reconciliation: for a balance row, sum(days) = (total_days - used_days)
--   + (carried_forward_days - carried_forward_used_days - carried_forward_expired_days)
--   - (carried + encashed + lapsed of the transfer out of that year, once the year is closed).
--
-- Backfill (this migration): accrual credits, approved leave (dated charged days), active penalty deductions,
-- carry-forward in and out, lapses and expiries, encashments, then one OPENING entry per balance for whatever the
-- recorded history doesn't explain (manual changes before LV-11, late-arrival penalties, rounding), so every
-- balance reconciles from day one.
--
-- New permission leave:ADJUST (ALL) for HR Admin and Super Admin: manual credit / debit and bulk upload.
--
-- Rollback: drop leave_ledger_entries; delete the leave:ADJUST role_permissions and permission; restore
-- chk_permission_action without ADJUST.

ALTER TABLE permissions DROP CONSTRAINT chk_permission_action;
ALTER TABLE permissions ADD CONSTRAINT chk_permission_action
    CHECK (action IN ('VIEW','CREATE','EDIT','DELETE','APPROVE','REVERT','EXPORT','CONFIGURE','ADJUST'));

INSERT INTO permissions (module_id, action)
SELECT m.id, v.action
FROM (VALUES
    ('leave', 'ADJUST')
) AS v(module_code, action)
JOIN modules m ON m.code = v.module_code
ON CONFLICT (module_id, action) DO NOTHING;

INSERT INTO role_permissions (role_id, permission_id, scope)
SELECT r.id, p.id, v.scope
FROM (VALUES
    ('SUPER_ADMIN', 'leave', 'ADJUST', 'ALL'),
    ('HR_ADMIN', 'leave', 'ADJUST', 'ALL')
) AS v(role_code, module_code, action, scope)
JOIN roles r ON r.code = v.role_code
JOIN modules m ON m.code = v.module_code
JOIN permissions p ON p.module_id = m.id AND p.action = v.action
ON CONFLICT (role_id, permission_id) DO NOTHING;

UPDATE permissions p SET min_scope = v.min_scope, max_scope = v.max_scope
FROM (VALUES
    ('leave', 'ADJUST', 'ALL', 'ALL')
) AS v(module_code, action, min_scope, max_scope)
JOIN modules mo ON mo.code = v.module_code
WHERE p.module_id = mo.id AND p.action = v.action;

CREATE TABLE leave_ledger_entries (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    employee_user_id UUID          NOT NULL,
    leave_type_id    UUID          NOT NULL REFERENCES leave_types(id),
    year             INTEGER       NOT NULL,
    entry_date       DATE          NOT NULL,
    entry_type       VARCHAR(14)   NOT NULL,
    bucket           VARCHAR(15)   NOT NULL DEFAULT 'CURRENT',
    days             NUMERIC(7, 2) NOT NULL,
    source_type      VARCHAR(20),
    source_id        UUID,
    note             TEXT,
    created_by       UUID,
    created_at       TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_leave_ledger_type CHECK (entry_type IN ('OPENING','ACCRUAL','AVAILED','CANCELLED','PENALTY',
        'CARRY_FORWARD','LAPSE','ENCASHMENT','ADJUSTMENT')),
    CONSTRAINT chk_leave_ledger_bucket CHECK (bucket IN ('CURRENT', 'CARRIED_FORWARD'))
);

CREATE INDEX idx_leave_ledger_balance ON leave_ledger_entries(employee_user_id, leave_type_id, year);
CREATE INDEX idx_leave_ledger_source ON leave_ledger_entries(source_type, source_id);

-- ── Backfill ─────────────────────────────────────────────────────────────────────────────────────

CREATE TEMP TABLE v331_balances AS
SELECT b.id, b.employee_user_id, b.leave_type_id, b.year,
       (b.total_days - b.used_days) AS current_left,
       (b.carried_forward_days - b.carried_forward_used_days - b.carried_forward_expired_days) AS cf_left
FROM leave_balances b
JOIN leave_types t ON t.id = b.leave_type_id
WHERE t.classification = 'PAID' AND t.entitlement_basis = 'ANNUAL' AND t.code <> 'COMP_OFF';

-- Accrual credits (paused months are 0-day markers).
INSERT INTO leave_ledger_entries (employee_user_id, leave_type_id, year, entry_date, entry_type, days, source_type, source_id, note)
SELECT c.employee_user_id, c.leave_type_id, c.year, make_date(c.year, c.month, 1), 'ACCRUAL', c.days, 'ACCRUAL_CREDIT', c.id,
       CASE WHEN c.source = 'MIGRATION' THEN 'Credited before monthly crediting (V314)' ELSE 'Credited for ' || to_char(make_date(c.year, c.month, 1), 'Mon YYYY') END
FROM leave_accrual_credits c
JOIN v331_balances b ON b.employee_user_id = c.employee_user_id AND b.leave_type_id = c.leave_type_id AND b.year = c.year
WHERE c.days <> 0 AND c.source <> 'PAUSED';

-- Approved leave: its charged dates (day_counts), per leave year; requests before V323 count in their start year.
INSERT INTO leave_ledger_entries (employee_user_id, leave_type_id, year, entry_date, entry_type, days, source_type, source_id, note)
SELECT r.employee_user_id, r.leave_type_id, d.yr, min(d.dt), 'AVAILED', -sum(d.days), 'LEAVE_REQUEST', r.id,
       'Leave ' || to_char(r.start_date, 'DD Mon YYYY') || CASE WHEN r.end_date <> r.start_date THEN ' to ' || to_char(r.end_date, 'DD Mon YYYY') ELSE '' END
FROM leave_requests r
CROSS JOIN LATERAL (
    SELECT e.key::date AS dt, extract(year FROM e.key::date)::int AS yr, e.value::numeric AS days
    FROM jsonb_each_text(coalesce(r.day_counts -> 'working', '{}'::jsonb)) e
    UNION ALL
    SELECT e.key::date, extract(year FROM e.key::date)::int, e.value::numeric
    FROM jsonb_each_text(coalesce(r.day_counts -> 'sandwiched', '{}'::jsonb)) e
    UNION ALL
    SELECT r.start_date, extract(year FROM r.start_date)::int, r.total_days WHERE r.day_counts IS NULL
) d
JOIN v331_balances b ON b.employee_user_id = r.employee_user_id AND b.leave_type_id = r.leave_type_id AND b.year = d.yr
WHERE r.status = 'APPROVED'
GROUP BY r.employee_user_id, r.leave_type_id, d.yr, r.id, r.start_date, r.end_date;

-- Active attendance-penalty deductions (leave_breakdown: leave type code -> days).
INSERT INTO leave_ledger_entries (employee_user_id, leave_type_id, year, entry_date, entry_type, days, source_type, source_id, note)
SELECT p.employee_user_id, t.id, extract(year FROM p.incident_date)::int, p.incident_date, 'PENALTY', -(e.value::numeric),
       'PENALTY', p.id, 'Attendance penalty on ' || to_char(p.incident_date, 'DD Mon YYYY')
FROM attendance_penalties p
CROSS JOIN LATERAL jsonb_each_text(p.leave_breakdown::jsonb) e
JOIN leave_types t ON t.code = e.key
JOIN v331_balances b ON b.employee_user_id = p.employee_user_id AND b.leave_type_id = t.id
                     AND b.year = extract(year FROM p.incident_date)::int
WHERE p.status = 'PENDING_REVIEW' AND p.leave_deduction_days > 0 AND p.leave_breakdown IS NOT NULL
  AND p.leave_breakdown LIKE '{%' AND e.value::numeric <> 0;

-- Carried forward into a year, and the carried days that expired in it.
INSERT INTO leave_ledger_entries (employee_user_id, leave_type_id, year, entry_date, entry_type, bucket, days, source_type, note)
SELECT lb.employee_user_id, lb.leave_type_id, lb.year, make_date(lb.year, 1, 1), 'CARRY_FORWARD', 'CARRIED_FORWARD',
       lb.carried_forward_days, 'CARRY_FORWARD', 'Carried forward from ' || (lb.year - 1)
FROM leave_balances lb JOIN v331_balances b ON b.id = lb.id
WHERE lb.carried_forward_days > 0;

INSERT INTO leave_ledger_entries (employee_user_id, leave_type_id, year, entry_date, entry_type, bucket, days, source_type, note)
SELECT lb.employee_user_id, lb.leave_type_id, lb.year, coalesce(lb.carried_forward_expires_on, make_date(lb.year, 1, 1)),
       'LAPSE', 'CARRIED_FORWARD', -lb.carried_forward_expired_days, 'CARRY_FORWARD_EXPIRY', 'Carried-forward days expired'
FROM leave_balances lb JOIN v331_balances b ON b.id = lb.id
WHERE lb.carried_forward_expired_days > 0;

-- The closed year's unused days leaving it: carried out, encashed, lapsed.
INSERT INTO leave_ledger_entries (employee_user_id, leave_type_id, year, entry_date, entry_type, days, source_type, source_id, note)
SELECT x.employee_user_id, x.leave_type_id, x.from_year, make_date(x.from_year, 12, 31), v.entry_type, -v.days, 'YEAR_END', x.id, v.note
FROM leave_carry_forward_transfers x
JOIN v331_balances b ON b.employee_user_id = x.employee_user_id AND b.leave_type_id = x.leave_type_id AND b.year = x.from_year
CROSS JOIN LATERAL (VALUES
    ('CARRY_FORWARD', x.carried_days, 'Carried forward to ' || (x.from_year + 1)),
    ('ENCASHMENT', coalesce(x.encashed_days, 0), 'Encashed at year end'),
    ('LAPSE', x.lapsed_days, 'Lapsed at year end')
) AS v(entry_type, days, note)
WHERE v.days > 0;

-- Whatever the recorded history doesn't explain: one OPENING entry per balance, so every balance reconciles.
INSERT INTO leave_ledger_entries (employee_user_id, leave_type_id, year, entry_date, entry_type, days, source_type, note)
SELECT b.employee_user_id, b.leave_type_id, b.year, make_date(b.year, 1, 1), 'OPENING',
       (b.current_left + b.cf_left - coalesce(x.closed_out, 0)) - coalesce(s.total, 0), 'MIGRATION',
       'Balance not explained by the recorded history when the ledger started'
FROM v331_balances b
LEFT JOIN (SELECT employee_user_id, leave_type_id, year, sum(days) AS total FROM leave_ledger_entries
           GROUP BY employee_user_id, leave_type_id, year) s
       ON s.employee_user_id = b.employee_user_id AND s.leave_type_id = b.leave_type_id AND s.year = b.year
LEFT JOIN (SELECT employee_user_id, leave_type_id, from_year, sum(carried_days + coalesce(encashed_days, 0) + lapsed_days) AS closed_out
           FROM leave_carry_forward_transfers GROUP BY employee_user_id, leave_type_id, from_year) x
       ON x.employee_user_id = b.employee_user_id AND x.leave_type_id = b.leave_type_id AND x.from_year = b.year
WHERE (b.current_left + b.cf_left - coalesce(x.closed_out, 0)) - coalesce(s.total, 0) <> 0;

DROP TABLE v331_balances;
