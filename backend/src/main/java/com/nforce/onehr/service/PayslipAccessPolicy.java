package com.nforce.onehr.service;

import com.nforce.onehr.entity.User;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * US-C12 — who may read an employee's payslip: the employee themself, or someone who holds
 * {@code payroll:VIEW:ALL}. That is the same permission every admin payslip endpoint is gated on, and it
 * goes through {@link EffectivePermissionService} so an Account Owner's Payroll fence (V346) applies here too.
 * It used to be "role IN (HR_ADMIN, SUPER_ADMIN)" by role code, which would have let a fenced Super Admin
 * through; HR Admin has held no payroll permission since V275, so nobody reachable loses access.
 *
 * <p><b>A Manager is deliberately NOT allowed</b>, unlike leave/expense/attendance where "a manager
 * sees their direct reports" is the norm in this app. A payslip is salary data; reporting to someone
 * is not a reason to see what they earn. This policy therefore never consults the reporting
 * hierarchy (no {@code DirectReportScopeService}), and a user who is both an employee's Manager and
 * has no payroll permission is refused exactly like any other colleague. Do not "fix" this to match the
 * other modules.
 */
@Component
@RequiredArgsConstructor
public class PayslipAccessPolicy {

    static final String VIEW_ANY_PAYSLIP = "payroll:VIEW:ALL";

    private final EffectivePermissionService effectivePermissionService;

    /** @throws AccessDeniedException (mapped to 403) unless {@code actor} is the payslip's owner or holds payroll:VIEW:ALL. */
    public void requireCanView(User actor, UUID payslipEmployeeId) {
        if (actor.getId().equals(payslipEmployeeId)) {
            return;
        }
        if (!effectivePermissionService.hasAuthority(actor, VIEW_ANY_PAYSLIP)) {
            throw new AccessDeniedException("You are not allowed to view this payslip");
        }
    }
}
