package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "employees")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Employee {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    @OneToOne(fetch = FetchType.LAZY)
    @MapsId
    @JoinColumn(name = "user_id")
    private User user;

    @Column(name = "employee_code", nullable = false, unique = true)
    private String employeeCode;

    @Column(name = "full_name", nullable = false)
    private String fullName;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "business_unit_id")
    private BusinessUnit businessUnit;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id")
    private Department department;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "designation_id")
    private Designation designation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "location_id")
    private Location location;

    // Shift/weekly-off/penalisation assignments (ONEHR-108) — separate from workMode above,
    // which is a self-service ONSITE/REMOTE/HYBRID profile attribute, not a policy assignment.
    //
    // NULLABLE (V160's NOT NULL was reverted by V178 — ONEHR-355 follow-up): a brand-new employee
    // with no Shift explicitly chosen is a valid, permanent state, not a defect to paper over with
    // a fabricated Default Shift — see EmployeeService#createEmployee/UserManagementService
    // #createUser. This field is ALSO only ever a best-effort display/roster cache, never the
    // authoritative source for which Shift governs a given date, whether null or set —
    // {@link EmployeeShiftAssignment} (resolved via {@link
    // com.nforce.onehr.service.EmployeeShiftAssignmentResolver}, keyed by the specific date in
    // question) is that source. Shift-dependent attendance interpretation (lateness, scheduled
    // hours) is skipped entirely, never guessed, when no assignment is effective for the date in
    // question — see {@link com.nforce.onehr.service.AttendanceInterpretationService}'s
    // NO_SHIFT_ASSIGNED handling.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shift_id")
    private Shift shift;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "weekly_off_policy_id")
    private WeeklyOffPolicy weeklyOffPolicy;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "penalisation_policy_id")
    private PenalisationPolicy penalisationPolicy;

    @Column(name = "employment_type", nullable = false)
    @Builder.Default
    private String employmentType = "FULL_TIME";

    @Column(name = "work_mode", nullable = false)
    @Builder.Default
    private String workMode = "ONSITE";

    @Column(name = "joining_date", nullable = false)
    private LocalDate joiningDate;

    // Notice period (Section 9) — null lastWorkingDay means "not under notice". No richer
    // offboarding workflow exists in this codebase; these are the minimal facts the Penalization
    // Policy engine needs to decide "is this employee under notice on this attendance date"
    // (noticePeriodStartDate <= date <= lastWorkingDay). See ExceptionService.isUnderNoticePeriod.
    @Column(name = "notice_period_start_date")
    private LocalDate noticePeriodStartDate;

    @Column(name = "last_working_day")
    private LocalDate lastWorkingDay;

    /** Set by the scheduled exit job at the end of the last working day (US-E13); null for current employees. */
    @Column(name = "exited_at")
    private java.time.LocalDateTime exitedAt;

    /** Left the company: processed by the exit job, or the last working day is already past. */
    public boolean hasExited(LocalDate today) {
        return exitedAt != null || (lastWorkingDay != null && lastWorkingDay.isBefore(today));
    }

    /**
     * Sets the display name from a single "full name" field and re-splits it into first/middle/last, which My
     * Profile shows: otherwise the two keep showing different names.
     */
    public void rename(String newFullName) {
        String[] parts = newFullName.trim().split("\\s+");
        fullName = String.join(" ", parts);
        firstName = parts[0];
        lastName = parts.length > 1 ? parts[parts.length - 1] : null;
        middleName = parts.length > 2 ? String.join(" ", java.util.Arrays.copyOfRange(parts, 1, parts.length - 1)) : null;
    }

    // Self-service profile fields — employee updates these themselves
    @Column(name = "phone", length = 30)
    private String phone;

    @Column(name = "date_of_birth")
    private LocalDate dateOfBirth;

    @Column(name = "gender", length = 20)
    private String gender;

    @Column(name = "personal_email", length = 255)
    private String personalEmail;

    @Column(name = "address")
    private String address;

    @Column(name = "emergency_contact_name", length = 200)
    private String emergencyContactName;

    @Column(name = "emergency_contact_phone", length = 30)
    private String emergencyContactPhone;

    // ESS "My Profile" redesign — additional self-service fields (V194).
    @Column(name = "first_name", length = 100)
    private String firstName;

    @Column(name = "middle_name", length = 100)
    private String middleName;

    @Column(name = "last_name", length = 100)
    private String lastName;

    @Column(name = "preferred_name", length = 100)
    private String preferredName;

    @Column(name = "bio")
    private String bio;

    @Column(name = "marital_status", length = 30)
    private String maritalStatus;

    @Column(name = "emergency_contact_relationship", length = 50)
    private String emergencyContactRelationship;

    @Column(name = "permanent_address")
    private String permanentAddress;

    @Column(name = "passport_number", length = 50)
    private String passportNumber;

    @Column(name = "passport_expiry")
    private LocalDate passportExpiry;

    @Column(name = "bank_account_number", length = 50)
    private String bankAccountNumber;

    @Column(name = "bank_name", length = 150)
    private String bankName;

    @Column(name = "bank_ifsc", length = 20)
    private String bankIfsc;

    @Column(name = "national_id", length = 50)
    private String nationalId;

    // US-C15/US-C21 — statutory IDs "My Finances" needs alongside bank details. Same self-service,
    // masked-on-read treatment as nationalId/bankAccountNumber above (see ProfileService).
    @Column(name = "pan_number", length = 20)
    private String panNumber;

    @Column(name = "uan_number", length = 20)
    private String uanNumber;

    @Column(name = "esi_number", length = 20)
    private String esiNumber;

    // US-C21 (ONEHR-621/621) — the rest of the "statutory and finance identifiers" set. Merged
    // into this same storage/access rule as bank/PAN/UAN/ESI above, per that ticket's own dev note.
    @Column(name = "account_holder_name", length = 150)
    private String accountHolderName;

    @Column(name = "pf_enabled", nullable = false)
    @Builder.Default
    private boolean pfEnabled = false;

    @Column(name = "pf_number", length = 30)
    private String pfNumber;

    @Column(name = "pf_registration_date")
    private LocalDate pfRegistrationDate;

    @Column(name = "name_as_per_pf", length = 150)
    private String nameAsPerPf;

    @Column(name = "esi_enabled", nullable = false)
    @Builder.Default
    private boolean esiEnabled = false;

    @Column(name = "professional_tax_number", length = 30)
    private String professionalTaxNumber;

    // Job tab — read-only, HR-managed.
    @Column(name = "job_code", length = 50)
    private String jobCode;

    @Column(name = "probation_end_date")
    private LocalDate probationEndDate;

    @Column(name = "confirmation_date")
    private LocalDate confirmationDate;

    // Probation management (V355): how many times probation was extended, and the end date the
    // daily ProbationScheduler last sent its "ending soon" / "ended" notice for (idempotency).
    @Column(name = "probation_extension_count", nullable = false)
    @Builder.Default
    private int probationExtensionCount = 0;

    @Column(name = "probation_reminder_sent_for")
    private LocalDate probationReminderSentFor;

    @Column(name = "probation_due_notified_for")
    private LocalDate probationDueNotifiedFor;

    // Deliberately NO timezone field. The finalized Location/Timezone model (see V169's migration
    // comment) makes Location the single, non-bypassable source of an employee's effective
    // attendance timezone — Employee → Location → Location.timezone — so there is no per-employee
    // override to keep in sync with it. (A prior Admin-settable Employee.timezone override
    // existed briefly — see V166/V169 — but was never actually used in production: every
    // employee row had it null, so removing it changed no employee's resolved timezone.) See
    // AttendanceRulesService#resolveEmployeeZoneId for the resolution chain, and
    // Attendance.timezone for why changing an employee's Location only ever affects FUTURE
    // attendance, never reinterpreting an already-snapshotted historical record.

    @Column(name = "profile_photo", columnDefinition = "BYTEA")
    private byte[] profilePhoto;

    // Alternative to profilePhoto — a generated avatar (DiceBear) URL, mutually exclusive with
    // an uploaded photo. See ProfileService.setAvatar/uploadPhoto/removePhoto.
    @Column(name = "avatar_url")
    private String avatarUrl;

    // My Profile page header background — entirely independent of profilePhoto/avatarUrl above
    // (the round avatar). Null means "no custom cover", in which case the page falls back to its
    // existing theme-color banner image. See ProfileService.uploadCover/removeCover.
    @Column(name = "profile_cover", columnDefinition = "BYTEA")
    private byte[] profileCover;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
