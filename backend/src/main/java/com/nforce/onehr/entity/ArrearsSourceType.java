package com.nforce.onehr.entity;

/** Valid values for {@link Arrears#getSourceType()}. */
public final class ArrearsSourceType {
    public static final String SALARY_REVISION = "SALARY_REVISION";
    public static final String LOP_REVERSAL = "LOP_REVERSAL";
    public static final String HOLD_RELEASE = "HOLD_RELEASE";
    /** LV-08: unpaid leave cancelled after its payroll run was approved — the LOP deducted is paid back. */
    public static final String LEAVE_CANCEL = "LEAVE_CANCEL";

    /** PRK-04: a joiner/leaver's pay for a run that was deferred to the next one ("Pay as arrears next month"). */
    public static final String PAY_DEFERRED = "PAY_DEFERRED";

    private ArrearsSourceType() {
    }
}
