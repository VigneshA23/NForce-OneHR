package com.nforce.onehr.dto;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.util.UUID;

@Data @Builder
public class ProfileResponse {

    // Identity
    private UUID userId;
    private String email;
    private String fullName;
    private String role;
    private String photoDataUrl;
    // My Profile page header background — independent of photoDataUrl (the round avatar). Null
    // means no custom cover has been uploaded, so the frontend falls back to the existing
    // theme-color banner image.
    private String coverDataUrl;

    // Self-service editable
    private String phone;
    private LocalDate dateOfBirth;
    private String gender;
    private String personalEmail;
    private String address;
    private String emergencyContactName;
    private String emergencyContactPhone;
    private String workMode;

    // Self-service editable — ESS "My Profile" redesign
    private String firstName;
    private String middleName;
    private String lastName;
    private String preferredName;
    private String bio;
    private String maritalStatus;
    private String emergencyContactRelationship;
    private String permanentAddress;      // "address" above stays Current Address
    private String passportNumber;
    private LocalDate passportExpiry;
    private String bankAccountNumber;     // masked, e.g. "•••• •••• 5591"
    private String bankName;
    private String bankIfsc;
    private String nationalId;            // masked
    private String panNumber;             // masked
    private String uanNumber;             // masked
    private String esiNumber;             // masked
    private String accountHolderName;
    private boolean pfEnabled;
    private String pfNumber;              // masked
    private LocalDate pfRegistrationDate;
    private String nameAsPerPf;
    private boolean esiEnabled;
    private String professionalTaxNumber; // masked
    /** True when the viewer lacks employee_sensitive:VIEW and sensitive fields were masked or removed, so the UI can say "Restricted" instead of showing blanks. */
    private boolean sensitiveRestricted;
    /** True while the employee's own bank / government-ID edit is waiting for HR approval (their own profile only). */
    private boolean pendingSensitiveChange;

    // Employment — read-only, HR-managed
    private String employeeCode;
    private String departmentName;
    private String designationName;
    private String locationName;
    private String employmentType;
    private LocalDate joiningDate;
    private String managerName;
    private String managerEmail;
    private boolean active;
    private boolean hasEmployeeRecord;

    // Job tab — read-only, HR-managed
    private String jobCode;
    private LocalDate probationEndDate;
    private boolean exitInProgress;
    private LocalDate exitLastWorkingDay;
    private LocalDate confirmationDate;

    // Probation (V355): NOT_APPLICABLE | ON_PROBATION | EXTENDED | OVERDUE | CONFIRMED, as of today.
    private String probationStatus;
    private int probationExtensionCount;
    private String businessUnitName;
    private String shiftName;
    private String weeklyOffPolicyName;
    private String attendancePenalizationPolicyName;

    // Attendance indicator — "IN" | "OUT"
    private String attendanceStatus;
}
