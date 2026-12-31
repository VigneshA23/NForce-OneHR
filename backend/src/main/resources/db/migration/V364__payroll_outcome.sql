-- PRK-07: Payroll Outcome — release, email and payment tracking per payslip, and a log of bulk payslip downloads.

ALTER TABLE payslips
    ADD COLUMN released_at   timestamp,
    ADD COLUMN released_by   uuid,
    ADD COLUMN email_sent_at timestamp,
    -- BANK_TRANSFER / CHEQUE / CASH; null = taken from the employee's bank details
    ADD COLUMN payment_mode  varchar(20),
    ADD COLUMN paid_at       timestamp,
    ADD COLUMN paid_by       uuid;

-- payslips that were already released before this column existed
UPDATE payslips SET released_at = created_at WHERE released = true AND released_at IS NULL;

CREATE TABLE payslip_bulk_downloads (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    payroll_run_id uuid NOT NULL REFERENCES payroll_runs(id),
    requested_by uuid NOT NULL,
    requested_at timestamp NOT NULL DEFAULT now(),
    file_count integer NOT NULL,
    file_name varchar(200) NOT NULL,
    -- comma-separated employee ids, so the same archive can be built again
    employee_ids text NOT NULL
);
CREATE INDEX idx_payslip_bulk_downloads_run ON payslip_bulk_downloads (payroll_run_id, requested_at DESC);
