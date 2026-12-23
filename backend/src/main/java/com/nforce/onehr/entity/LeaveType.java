package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "leave_types")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LeaveType {

    /** Regular paid leave: an entitlement per leave year, kept in {@link LeaveBalance}. */
    public static final String BASIS_ANNUAL = "ANNUAL";
    /** e.g. Maternity: an entitlement per eligible occurrence, kept in {@link LeaveOccurrence} (V310). */
    public static final String BASIS_PER_OCCURRENCE = "PER_OCCURRENCE";

    /** The two built-in types (V314): every install has exactly one of each; never deleted or reclassified. */
    public static final String SYSTEM_PAID = "PAID";
    public static final String SYSTEM_UNPAID = "UNPAID";
    /** LV-14: the built-in type employees take optional holidays with (V340). Outside leave plans, no balance. */
    public static final String OPTIONAL_HOLIDAY_CODE = "OPTIONAL_HOLIDAY";

    public static final String CF_FIRST = "CARRY_FORWARD_FIRST";
    public static final String CURRENT_FIRST = "CURRENT_FIRST";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true, length = 20)
    private String code;

    @Column(nullable = false, length = 50)
    private String name;

    // PAID or UNPAID (see LeaveTypeClassification). UNPAID types are unlimited: they never create,
    // read or deduct from any balance.
    @Column(nullable = false, length = 10)
    @Builder.Default
    private String classification = LeaveTypeClassification.PAID;

    /** SYSTEM_PAID / SYSTEM_UNPAID for the built-in types, null for types HR added. */
    @Column(name = "system_key", length = 10)
    private String systemKey;

    /** Inactive types stay on historical requests but can't be chosen for new ones. */
    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "entitlement_basis", nullable = false, length = 20)
    @Builder.Default
    private String entitlementBasis = BASIS_ANNUAL;

    /** PER_OCCURRENCE only: how long one occurrence stays open for further requests to draw from it. */
    @Column(name = "occurrence_window_months")
    private Integer occurrenceWindowMonths;

    @Column(name = "carry_forward_enabled", nullable = false)
    @Builder.Default
    private boolean carryForwardEnabled = false;

    /** Null = no cap (all unused days carry forward). */
    @Column(name = "carry_forward_max_days")
    private BigDecimal carryForwardMaxDays;

    /** Null = carried-forward days never expire; otherwise they expire N months into the new leave year. */
    @Column(name = "carry_forward_expiry_months")
    private Integer carryForwardExpiryMonths;

    @Column(name = "carry_forward_priority", nullable = false, length = 30)
    @Builder.Default
    private String carryForwardPriority = CF_FIRST;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }

    /** Comp-Off leave draws from the comp-off credit ledger and never has a leave balance row. */
    public boolean isCompOff() {
        return "COMP_OFF".equals(code);
    }

    public boolean isSystem() {
        return systemKey != null;
    }

    public boolean isPaid() {
        return LeaveTypeClassification.PAID.equals(classification);
    }

    /** LV-14: an optional holiday taken through the leave flow — paid, counted against the location's yearly allowance. */
    public boolean isOptionalHoliday() {
        return OPTIONAL_HOLIDAY_CODE.equals(code);
    }

    /** Paid, yearly-balance leave: the only kind that has a {@link LeaveBalance} row. */
    public boolean isAnnualBalance() {
        return isPaid() && !isCompOff() && !isOptionalHoliday() && BASIS_ANNUAL.equals(entitlementBasis);
    }

    public boolean isPerOccurrence() {
        return isPaid() && BASIS_PER_OCCURRENCE.equals(entitlementBasis);
    }
}
