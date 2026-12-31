package com.nforce.onehr.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.time.LocalDate;
import java.util.UUID;

// Super Admin scope — all fields editable including manager (triggers history) and role.
@Data
public class UpdateUserRequest {
    @Pattern(regexp = "^(?=.*\\p{L})[\\p{L}\\s'-]+$",
             message = "Full name can only contain letters, spaces, hyphens, and apostrophes")
    private String fullName;

    // Optional — null/blank means "leave unchanged" (same convention as every other field here).
    // Mirrors CreateUserRequest's identical @Email + @Pattern pair; see its comment for why the
    // extra pattern is needed on top of bare @Email.
    @Email
    @Pattern(regexp = "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$", message = "Enter a valid email address with a proper domain (e.g. name@company.com)")
    private String email;

    private String role;
    private UUID businessUnitId;
    private UUID departmentId;
    private UUID designationId;
    private UUID locationId;
    private UUID shiftId;
    // Required whenever shiftId represents an actual CHANGE from the employee's currently
    // (authoritatively) effective shift — see UserManagementService#updateUser, which resolves
    // "current" via EmployeeShiftAssignmentResolver, never the Employee.shift display cache.
    // Mirrors CreateUserRequest/EmployeeAssignmentService#bulkUpdateShift's identical field: the
    // admin's own explicit choice, today or any future date, never derived from joiningDate or
    // "next working day."
    private LocalDate shiftEffectiveFrom;
    private String employmentType;
    private String workMode;
    private UUID managerId;

    /** Names accepted in {@link #clear}. */
    public static final String BUSINESS_UNIT = "BUSINESS_UNIT";
    public static final String REPORTING_MANAGER = "REPORTING_MANAGER";

    /**
     * Fields to empty. A missing or null id above always means "leave unchanged", so emptying one is asked for by name.
     * Only what an employee may be without: the business unit, and the reporting manager of a Super Admin.
     */
    private java.util.Set<@Pattern(regexp = "BUSINESS_UNIT|REPORTING_MANAGER", message = "This field can't be cleared") String> clear;

    public boolean clears(String field) {
        return clear != null && clear.contains(field);
    }

    // Saved in the same transaction as everything above; the reason goes to the JOINING_DATE_UPDATED audit entry.
    private LocalDate joiningDate;
    private String joiningDateNote;

    // Role/manager/department/designation/employment type imply active employment — changing
    // any of them for a deactivated user is blocked unless the caller explicitly confirms (see
    // UserManagementService#updateUser). Defaults to false so a stale/older client that never
    // sends this field is always treated as unconfirmed.
    private boolean confirmInactiveEdit;

    // Deliberately NO timezone field — see UpdateEmployeeRequest's identical comment.

    // High-risk confirmation (V346): when the role picked here gains or removes Super Admin, or HIGH-sensitivity /
    // Account-Owner-fenced permissions, the request must carry confirmHighRisk=true and a reason (else 428).
    @jakarta.validation.constraints.Size(max = 500)
    private String reason;
    private Boolean confirmHighRisk;
}
