package com.nforce.onehr.entity;

/**
 * PRK-01 — OPEN (inputs editable, nothing calculated) → PROCESSED (Process Payroll has run; can run again)
 * → LOCKED (final; only Unlock reopens it, back to PROCESSED).
 */
public final class PayrollRunStatus {
    public static final String OPEN = "OPEN";
    public static final String PROCESSED = "PROCESSED";
    public static final String LOCKED = "LOCKED";

    private PayrollRunStatus() {}

    /** Inputs (ad-hoc payments/deductions, holds, review decisions) can change until the run is locked. */
    public static boolean isEditable(String status) {
        return OPEN.equals(status) || PROCESSED.equals(status);
    }
}
