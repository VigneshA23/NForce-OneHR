-- LOP reversal: HR corrects an incorrect Loss-of-Pay deduction from an already processed payroll cycle.
-- A request references the original payslip (which holds the original LOP days) and goes
-- PENDING -> APPROVED | REJECTED, then APPROVED -> PROCESSED. Every state change is appended to
-- lop_reversal_events, which is the audit trail and can never be updated or deleted.

CREATE TABLE lop_reversal_requests (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    payslip_id uuid NOT NULL REFERENCES payslips(id),
    payroll_run_id uuid NOT NULL REFERENCES payroll_runs(id),
    employee_id uuid NOT NULL REFERENCES employees(user_id),
    payroll_month date NOT NULL,                 -- first day of the month the original cycle ends in
    original_lop_days numeric(6,2) NOT NULL,
    reversal_days numeric(6,2) NOT NULL,
    per_day_amount numeric(14,2) NOT NULL,
    reversal_amount numeric(14,2) NOT NULL,
    reason text NOT NULL,
    status varchar(20) NOT NULL DEFAULT 'PENDING',
    requested_by uuid NOT NULL,
    requested_at timestamptz NOT NULL DEFAULT now(),
    decided_by uuid,
    decided_at timestamptz,
    decision_comments text,
    processed_by uuid,
    processed_at timestamptz,
    processing_comments text,
    CONSTRAINT chk_lop_reversal_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'PROCESSED')),
    CONSTRAINT chk_lop_reversal_days CHECK (reversal_days > 0 AND reversal_days <= original_lop_days)
);

CREATE INDEX idx_lop_reversal_employee ON lop_reversal_requests(employee_id);
CREATE INDEX idx_lop_reversal_payslip ON lop_reversal_requests(payslip_id);
CREATE INDEX idx_lop_reversal_month_status ON lop_reversal_requests(payroll_month, status);

CREATE TABLE lop_reversal_documents (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    request_id uuid NOT NULL REFERENCES lop_reversal_requests(id),
    file_name varchar(200) NOT NULL,
    content_type varchar(100),
    content bytea NOT NULL,
    uploaded_by uuid NOT NULL,
    uploaded_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_lop_reversal_documents_request ON lop_reversal_documents(request_id);

CREATE TABLE lop_reversal_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    request_id uuid NOT NULL REFERENCES lop_reversal_requests(id),
    event_type varchar(20) NOT NULL,
    actor_id uuid NOT NULL,
    reason text,
    comments text,
    reversal_days numeric(6,2),
    adjustment_amount numeric(14,2),
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT chk_lop_reversal_event_type CHECK (event_type IN ('INITIATED', 'APPROVED', 'REJECTED', 'PROCESSED'))
);

CREATE INDEX idx_lop_reversal_events_request ON lop_reversal_events(request_id, created_at);

-- History is permanent: events and documents can never be edited or removed, and requests can never be deleted.
CREATE FUNCTION lop_reversal_block_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'LOP reversal history is immutable (% on %)', TG_OP, TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_lop_reversal_events_immutable
    BEFORE UPDATE OR DELETE ON lop_reversal_events
    FOR EACH ROW EXECUTE FUNCTION lop_reversal_block_change();
CREATE TRIGGER trg_lop_reversal_requests_no_delete
    BEFORE DELETE ON lop_reversal_requests
    FOR EACH ROW EXECUTE FUNCTION lop_reversal_block_change();
CREATE TRIGGER trg_lop_reversal_documents_immutable
    BEFORE UPDATE OR DELETE ON lop_reversal_documents
    FOR EACH ROW EXECUTE FUNCTION lop_reversal_block_change();
