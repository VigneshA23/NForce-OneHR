package com.nforce.onehr.service;

import com.nforce.onehr.dto.HrPersonalDetailsRequest;
import com.nforce.onehr.dto.OwnSensitiveProfileResponse;
import com.nforce.onehr.dto.ProfileResponse;
import com.nforce.onehr.dto.ProfileTimelineEvent;
import com.nforce.onehr.dto.SetAvatarRequest;
import com.nforce.onehr.dto.UpdateProfileRequest;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SensitiveDataMasker;
import com.nforce.onehr.util.RoleUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class ProfileService {

    private static final long MAX_PHOTO_BYTES = 500 * 1024; // 500 KB
    private static final Set<String> ALLOWED_WORK_MODES = Set.of("REMOTE", "HYBRID", "ONSITE");
    private static final String MASK_GROUP = "•••• ";

    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final AttendanceService attendanceService;
    private final EffectivePermissionService effectivePermissionService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final ProfileChangeRequestService profileChangeRequestService;
    private final NotificationService notificationService;

    /** The values the profile forms offer (frontend profile/shared.tsx GENDERS / MARITAL_STATUSES). */
    static final List<String> GENDERS = List.of("Male", "Female", "Non-binary", "Prefer not to say");
    static final List<String> MARITAL_STATUSES = List.of("Single", "Married", "Divorced", "Widowed", "Prefer not to say");

    // Not readOnly: isClockedIn() below can trigger a real write (flagging a stale open attendance
    // session as MISSING_CHECKOUT) — the same write AttendanceService#getToday already relies on,
    // and that method is deliberately not readOnly either. Nesting that write inside a readOnly
    // transaction here would risk it being silently suppressed.
    @Transactional
    public ProfileResponse getProfile(String email) {
        User user = requireUser(email);
        return withPendingFlag(user, employeeRepository.findById(user.getId())
                .map(emp -> toResponse(user, emp))
                .orElse(toMinimalResponse(user)));
    }

    // Read-only "View Profile" from the People Directory — any authenticated employee can look up
    // any other employee's safe/public-facing fields (About + Job), same exposure level the
    // directory listing itself already has (EmployeeController#directory, no role restriction).
    // Sensitive self-service fields (DOB, personal email, address, emergency contact, passport,
    // bank details) are nulled out here unless the viewer holds HR_ADMIN/SUPER_ADMIN — those
    // roles already see this detail elsewhere (e.g. onboarding, offboarding), everyone else never
    // should just by clicking a directory row.
    @Transactional(readOnly = true)
    public ProfileResponse getProfileForViewer(String viewerEmail, java.util.UUID targetUserId) {
        User viewer = requireUser(viewerEmail);
        User target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new IllegalArgumentException("Employee not found"));
        Employee emp = employeeRepository.findById(target.getId()).orElse(null);
        ProfileResponse response = emp != null ? toResponse(target, emp) : toMinimalResponse(target);

        if (!hasSensitiveProfileAccess(viewer)) {
            restrictSensitive(response, emp);
        } else {
            // Holders of employee_sensitive:VIEW see these two in full (the person's own profile masks them behind an eye button).
            if (emp != null) {
                response.setPassportNumber(emp.getPassportNumber());
                response.setBankIfsc(emp.getBankIfsc());
            }
            // An unmasked view of someone else's sensitive data is itself an auditable event.
            if (!viewer.getId().equals(target.getId())) auditSensitiveView(viewer, target, emp);
        }
        return response;
    }

    /**
     * The caller's own bank account number, national ID, passport number and IFSC, unmasked: what the eye button on their profile
     * reveals. It is the person's own data, but it is still an unmasked view of sensitive fields, so it is
     * recorded in the audit log like any other (field names only, never values).
     */
    @Transactional(readOnly = true)
    public OwnSensitiveProfileResponse getOwnSensitive(String email) {
        User user = requireUser(email);
        Employee emp = employeeRepository.findById(user.getId()).orElse(null);
        if (emp == null) return new OwnSensitiveProfileResponse(null, null, null, null);
        List<String> fields = new ArrayList<>();
        addIfPresent(fields, "bankAccountNumber", emp.getBankAccountNumber());
        addIfPresent(fields, "nationalId", emp.getNationalId());
        addIfPresent(fields, "passportNumber", emp.getPassportNumber());
        addIfPresent(fields, "bankIfsc", emp.getBankIfsc());
        if (!fields.isEmpty()) {
            auditService.log(user.getId(), "USER_SENSITIVE_DATA_VIEWED", user.getId(),
                    null, auditSnapshot.toJson(Map.of("fields", fields)));
        }
        return new OwnSensitiveProfileResponse(emp.getBankAccountNumber(), emp.getNationalId(), emp.getPassportNumber(), emp.getBankIfsc());
    }

    /** Masks identifier-like values (last 4 kept) and removes the rest; the raw values come from the entity, never the already-masked response.
     * {@code phone} is deliberately left alone: the directory shows it to every colleague as "Work Phone". */
    private void restrictSensitive(ProfileResponse response, Employee emp) {
        response.setSensitiveRestricted(true);
        response.setDateOfBirth(null);
        response.setPersonalEmail(null);
        response.setAddress(null);
        response.setPermanentAddress(null);
        response.setEmergencyContactName(null);
        response.setEmergencyContactPhone(null);
        response.setEmergencyContactRelationship(null);
        response.setMaritalStatus(null);
        response.setPassportExpiry(null);
        response.setBankName(null);
        response.setBankIfsc(null);
        response.setPassportNumber(emp != null ? SensitiveDataMasker.maskId(emp.getPassportNumber()) : null);
        response.setBankAccountNumber(emp != null ? SensitiveDataMasker.maskId(emp.getBankAccountNumber()) : null);
        response.setNationalId(emp != null ? SensitiveDataMasker.maskId(emp.getNationalId()) : null);
        response.setPanNumber(null);
        response.setUanNumber(null);
        response.setEsiNumber(null);
        response.setAccountHolderName(null);
        response.setPfNumber(null);
        response.setPfRegistrationDate(null);
        response.setNameAsPerPf(null);
        response.setProfessionalTaxNumber(null);
    }

    /** Field names only — the audit trail must never hold the sensitive values themselves. */
    private void auditSensitiveView(User viewer, User target, Employee emp) {
        if (emp == null) return;
        List<String> fields = new ArrayList<>();
        addIfPresent(fields, "dateOfBirth", emp.getDateOfBirth());
        addIfPresent(fields, "personalEmail", emp.getPersonalEmail());
        addIfPresent(fields, "address", emp.getAddress());
        addIfPresent(fields, "permanentAddress", emp.getPermanentAddress());
        addIfPresent(fields, "emergencyContact", emp.getEmergencyContactName());
        addIfPresent(fields, "maritalStatus", emp.getMaritalStatus());
        addIfPresent(fields, "passportNumber", emp.getPassportNumber());
        addIfPresent(fields, "passportExpiry", emp.getPassportExpiry());
        addIfPresent(fields, "bankAccountNumber", emp.getBankAccountNumber());
        addIfPresent(fields, "bankName", emp.getBankName());
        addIfPresent(fields, "bankIfsc", emp.getBankIfsc());
        addIfPresent(fields, "nationalId", emp.getNationalId());
        if (fields.isEmpty()) return;
        auditService.log(viewer.getId(), "USER_SENSITIVE_DATA_VIEWED", target.getId(),
                null, auditSnapshot.toJson(Map.of("fields", fields)));
    }

    private static void addIfPresent(List<String> fields, String name, Object value) {
        if (value != null && !(value instanceof String s && s.isBlank())) fields.add(name);
    }

    // Exposed separately (not inferred from field nullness on the client) because a legitimate
    // HR_ADMIN/SUPER_ADMIN viewer looking at an employee who simply never filled in DOB/address/
    // bank details would otherwise see every sensitive field null anyway — indistinguishable from
    // being redacted. DirectoryProfileService surfaces this on its response for exactly that reason.
    @Transactional(readOnly = true)
    public boolean hasSensitiveAccess(String viewerEmail) {
        return hasSensitiveProfileAccess(requireUser(viewerEmail));
    }

    // employee_sensitive:VIEW:ALL (V296) is its own permission: holding the employee master
    // (employees:VIEW:ALL) no longer implies seeing bank, ID, passport, DOB or personal contact.
    // V296 copied it to every role that held employees:VIEW:ALL, so nobody lost access on rollout.
    private boolean hasSensitiveProfileAccess(User viewer) {
        return effectivePermissionService.hasAuthority(viewer, "employee_sensitive:VIEW:ALL");
    }

    @Transactional(readOnly = true)
    public List<ProfileTimelineEvent> getTimeline(String email) {
        User user = requireUser(email);
        Employee emp = employeeRepository.findById(user.getId())
                .orElseThrow(() -> new IllegalStateException("No employee record associated with this account — contact HR"));

        List<ProfileTimelineEvent> events = new ArrayList<>();
        if (emp.getJoiningDate() != null) {
            events.add(ProfileTimelineEvent.builder()
                    .type("JOINED_COMPANY")
                    .date(emp.getJoiningDate())
                    .timestamp(emp.getJoiningDate().atStartOfDay())
                    .description("Joined the company")
                    .build());
        }

        List<EmployeeManagerHistory> history =
                historyRepository.findByEmployeeUserIdOrderByEffectiveFromAsc(user.getId());
        // Skip the first row: that's the initial manager assignment at hire, not a "change".
        for (int i = 1; i < history.size(); i++) {
            EmployeeManagerHistory h = history.get(i);
            String managerName = userRepository.findById(h.getManagerUserId())
                    .map(mgr -> employeeRepository.findById(mgr.getId())
                            .map(Employee::getFullName).orElse(mgr.getEmail()))
                    .orElse("Unknown");
            events.add(ProfileTimelineEvent.builder()
                    .type("MANAGER_CHANGED")
                    .date(h.getEffectiveFrom().toLocalDate())
                    .timestamp(h.getEffectiveFrom())
                    .description("Reporting manager changed to " + managerName)
                    .build());
        }

        // Sort by the full timestamp, not just the date, so multiple changes on the same
        // calendar day still order correctly relative to each other.
        events.sort(Comparator.comparing(ProfileTimelineEvent::getTimestamp));
        return events;
    }

    @Transactional
    public ProfileResponse updateProfile(String email, UpdateProfileRequest req) {
        User user = requireUser(email);
        Employee emp = employeeRepository.findById(user.getId())
                .orElseThrow(() -> new IllegalStateException("No employee record associated with this account — contact HR"));

        if (req.getPhone() != null)                   emp.setPhone(req.getPhone().trim());
        if (req.isClearDateOfBirth())                  emp.setDateOfBirth(null);
        else if (req.getDateOfBirth() != null)          emp.setDateOfBirth(req.getDateOfBirth());
        if (req.getGender() != null)                   emp.setGender(req.getGender().trim());
        if (req.getPersonalEmail() != null)            emp.setPersonalEmail(req.getPersonalEmail().trim());
        if (req.getAddress() != null)                  emp.setAddress(req.getAddress().trim());
        if (req.getEmergencyContactName() != null)     emp.setEmergencyContactName(req.getEmergencyContactName().trim());
        if (req.getEmergencyContactPhone() != null)    emp.setEmergencyContactPhone(req.getEmergencyContactPhone().trim());
        if (req.getWorkMode() != null) {
            String wm = req.getWorkMode().toUpperCase().trim();
            if (ALLOWED_WORK_MODES.contains(wm)) emp.setWorkMode(wm);
        }

        boolean nameChanged = false;
        if (req.getFirstName() != null)        { emp.setFirstName(req.getFirstName().trim()); nameChanged = true; }
        if (req.getMiddleName() != null)       { emp.setMiddleName(req.getMiddleName().trim()); nameChanged = true; }
        if (req.getLastName() != null)         { emp.setLastName(req.getLastName().trim()); nameChanged = true; }
        if (req.getPreferredName() != null)    emp.setPreferredName(req.getPreferredName().trim());
        if (req.getBio() != null)              emp.setBio(req.getBio().trim());
        if (req.getMaritalStatus() != null)    emp.setMaritalStatus(req.getMaritalStatus().trim());
        if (req.getEmergencyContactRelationship() != null)
                                                emp.setEmergencyContactRelationship(req.getEmergencyContactRelationship().trim());
        if (req.getPermanentAddress() != null) emp.setPermanentAddress(req.getPermanentAddress().trim());
        // Bank and government-ID fields never save directly: whatever actually differs from the
        // current value is queued for HR approval (ProfileChangeRequestService) and written to the
        // employee only when approved. Unchanged values are ignored, since the edit form resends them.
        Map<String, String> sensitiveOld = new LinkedHashMap<>();
        Map<String, String> sensitiveNew = new LinkedHashMap<>();
        queueIfChanged(sensitiveOld, sensitiveNew, "passportNumber", emp.getPassportNumber(), req.getPassportNumber());
        if (req.isClearPassportExpiry()) {
            if (emp.getPassportExpiry() != null) {
                sensitiveOld.put("passportExpiry", emp.getPassportExpiry().toString());
                sensitiveNew.put("passportExpiry", null);
            }
        } else if (req.getPassportExpiry() != null && !req.getPassportExpiry().equals(emp.getPassportExpiry())) {
            sensitiveOld.put("passportExpiry", emp.getPassportExpiry() != null ? emp.getPassportExpiry().toString() : null);
            sensitiveNew.put("passportExpiry", req.getPassportExpiry().toString());
        }
        queueIfChanged(sensitiveOld, sensitiveNew, "bankAccountNumber", emp.getBankAccountNumber(), req.getBankAccountNumber());
        queueIfChanged(sensitiveOld, sensitiveNew, "bankName", emp.getBankName(), req.getBankName());
        queueIfChanged(sensitiveOld, sensitiveNew, "bankIfsc", emp.getBankIfsc(), req.getBankIfsc());
        queueIfChanged(sensitiveOld, sensitiveNew, "nationalId", emp.getNationalId(), req.getNationalId());
        // PAN/UAN/ESI aren't wired into ProfileChangeRequestService's approval-apply switch yet
        // (merge of 2026-11-19), so these stay direct-write rather than being queued into an
        // approval path that doesn't know how to apply them — avoids silently stranding an edit as
        // "pending forever". Revisit if/when HR approval should also gate these three.
        if (req.getPanNumber() != null)        emp.setPanNumber(req.getPanNumber().trim().toUpperCase());
        if (req.getUanNumber() != null)        emp.setUanNumber(req.getUanNumber().trim());
        if (req.getEsiNumber() != null)         emp.setEsiNumber(req.getEsiNumber().trim());
        // US-C21 — same direct-write treatment as PAN/UAN/ESI just above, for the same reason.
        if (req.getAccountHolderName() != null) emp.setAccountHolderName(req.getAccountHolderName().trim());
        if (req.getPfEnabled() != null)         emp.setPfEnabled(req.getPfEnabled());
        if (req.getPfNumber() != null)          emp.setPfNumber(req.getPfNumber().trim());
        if (req.getPfRegistrationDate() != null) emp.setPfRegistrationDate(req.getPfRegistrationDate());
        if (req.getNameAsPerPf() != null)       emp.setNameAsPerPf(req.getNameAsPerPf().trim());
        if (req.getEsiEnabled() != null)        emp.setEsiEnabled(req.getEsiEnabled());
        if (req.getProfessionalTaxNumber() != null) emp.setProfessionalTaxNumber(req.getProfessionalTaxNumber().trim());

        // fullName is derived, never client-set: join non-blank first/middle/last with single spaces.
        if (nameChanged) {
            emp.setFullName(deriveFullName(emp));
        }

        employeeRepository.save(emp);
        if (!sensitiveNew.isEmpty()) {
            profileChangeRequestService.submit(user.getId(), sensitiveOld, sensitiveNew);
        }
        return withPendingFlag(user, toResponse(user, emp));
    }

    /**
     * HR corrects an existing employee's basic personal details: name, date of birth, gender and marital status (for
     * example a marital status that decides which leave types apply, LV-06). The caller holds employees:EDIT:ALL and
     * employee_sensitive:VIEW:ALL (checked by the controller). Audited with the names of the fields that changed, never
     * their values, and the employee is told what HR changed.
     */
    @Transactional
    public ProfileResponse updatePersonalDetailsByHr(String actorEmail, java.util.UUID userId, HrPersonalDetailsRequest req) {
        User actor = requireUser(actorEmail);
        User target = userRepository.findById(userId)
                .orElseThrow(() -> new java.util.NoSuchElementException("Employee not found"));
        Employee emp = employeeRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("This user has no employee record to edit."));
        String gender = allowedValue(req.getGender(), emp.getGender(), GENDERS, "Gender");
        String marital = allowedValue(req.getMaritalStatus(), emp.getMaritalStatus(), MARITAL_STATUSES, "Marital status");
        if (req.getDateOfBirth() != null && req.getDateOfBirth().isAfter(java.time.LocalDate.now())) {
            throw new IllegalArgumentException("Date of birth can't be in the future.");
        }
        String first = req.getFirstName().trim(), last = req.getLastName().trim(), middle = blankToNull(req.getMiddleName());

        Map<String, String> labels = new LinkedHashMap<>();
        if (!java.util.Objects.equals(first, emp.getFirstName())) labels.put("firstName", "First name");
        if (!java.util.Objects.equals(middle, blankToNull(emp.getMiddleName()))) labels.put("middleName", "Middle name");
        if (!java.util.Objects.equals(last, emp.getLastName())) labels.put("lastName", "Last name");
        if (!java.util.Objects.equals(req.getDateOfBirth(), emp.getDateOfBirth())) labels.put("dateOfBirth", "Date of birth");
        // A different spelling of the same value ("MALE" -> "Male") is tidied when saving, not a change.
        if (!sameIgnoringCase(gender, emp.getGender())) labels.put("gender", "Gender");
        if (!sameIgnoringCase(marital, emp.getMaritalStatus())) labels.put("maritalStatus", "Marital status");

        if (!labels.isEmpty()) {
            emp.setFirstName(first);
            emp.setMiddleName(middle);
            emp.setLastName(last);
            emp.setDateOfBirth(req.getDateOfBirth());
            emp.setGender(gender);
            emp.setMaritalStatus(marital);
            emp.setFullName(deriveFullName(emp));
            employeeRepository.save(emp);
            // Field names only: these are personal details, and the audit trail never holds sensitive values.
            auditService.log(actor.getId(), "EMPLOYEE_PERSONAL_DETAILS_UPDATED", userId, null,
                    auditSnapshot.toJson(Map.of("changedFields", String.join(", ", labels.values()))));
            if (!actor.getId().equals(userId)) {
                notificationService.send(userId, "PROFILE_UPDATED_BY_HR", "Your profile was updated",
                        "HR updated your " + String.join(", ", labels.values()).toLowerCase() + ".", "/profile");
            }
        }
        ProfileResponse response = toResponse(target, emp);
        response.setPassportNumber(emp.getPassportNumber());
        response.setBankIfsc(emp.getBankIfsc());
        return response;
    }

    /**
     * One of {@code allowed}, matched ignoring case and stored as listed ("MALE" becomes "Male"); blank = null. A value
     * that isn't listed is refused, unless it is the one already on record (older data HR didn't touch).
     */
    static String allowedValue(String submitted, String current, List<String> allowed, String label) {
        String v = blankToNull(submitted);
        if (v == null) return null;
        for (String a : allowed) if (a.equalsIgnoreCase(v)) return a;
        if (v.equals(blankToNull(current))) return v;
        throw new IllegalArgumentException(label + " must be one of: " + String.join(", ", allowed) + ".");
    }

    private static boolean sameIgnoringCase(String a, String b) {
        String x = blankToNull(a), y = blankToNull(b);
        return x == null ? y == null : x.equalsIgnoreCase(y);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static void queueIfChanged(Map<String, String> oldValues, Map<String, String> newValues,
                                       String field, String current, String submitted) {
        if (submitted == null) return;
        String next = submitted.trim();
        if (next.equals(current == null ? "" : current.trim())) return;
        oldValues.put(field, current);
        newValues.put(field, next);
    }

    private ProfileResponse withPendingFlag(User user, ProfileResponse response) {
        response.setPendingSensitiveChange(profileChangeRequestService.hasPending(user.getId()));
        return response;
    }

    private String deriveFullName(Employee emp) {
        return Stream.of(emp.getFirstName(), emp.getMiddleName(), emp.getLastName())
                .filter(s -> s != null && !s.isBlank())
                .collect(Collectors.joining(" "));
    }

    // Shows only the trailing 4 characters, grouped in 4s (prototype-style "•••• •••• 5591").
    // Returns the input unchanged if null/blank/too short to mask meaningfully.
    private String maskTrailing4(String value) {
        if (value == null || value.isBlank()) return value;
        String trimmed = value.trim();
        if (trimmed.length() <= 4) return trimmed;
        String last4 = trimmed.substring(trimmed.length() - 4);
        int maskedGroups = (trimmed.length() - 4 + 3) / 4;
        return MASK_GROUP.repeat(maskedGroups).trim() + " " + last4;
    }

    @Transactional
    public ProfileResponse uploadPhoto(String email, MultipartFile file) throws IOException {
        if (file.isEmpty()) throw new IllegalArgumentException("File is empty");
        if (file.getSize() > MAX_PHOTO_BYTES)
            throw new IllegalArgumentException("Photo must be under 500 KB");
        String contentType = file.getContentType();
        if (contentType == null || !contentType.startsWith("image/"))
            throw new IllegalArgumentException("File must be an image");

        User user = requireUser(email);
        Employee emp = employeeRepository.findById(user.getId())
                .orElseThrow(() -> new IllegalStateException("No employee record associated with this account — contact HR"));
        emp.setProfilePhoto(file.getBytes());
        emp.setAvatarUrl(null); // uploading a real photo replaces any previously chosen avatar
        employeeRepository.save(emp);
        return toResponse(user, emp);
    }

    @Transactional
    public ProfileResponse setAvatar(String email, SetAvatarRequest req) {
        User user = requireUser(email);
        Employee emp = employeeRepository.findById(user.getId())
                .orElseThrow(() -> new IllegalStateException("No employee record associated with this account — contact HR"));
        emp.setAvatarUrl(req.getAvatarUrl());
        emp.setProfilePhoto(null); // mutually exclusive with an uploaded photo
        employeeRepository.save(emp);
        return toResponse(user, emp);
    }

    @Transactional
    public ProfileResponse removePhoto(String email) {
        User user = requireUser(email);
        Employee emp = employeeRepository.findById(user.getId())
                .orElseThrow(() -> new IllegalStateException("No employee record associated with this account — contact HR"));
        emp.setProfilePhoto(null);
        emp.setAvatarUrl(null);
        employeeRepository.save(emp);
        return toResponse(user, emp);
    }

    // Cover upload/remove — same validation and storage pattern as uploadPhoto/removePhoto above,
    // but profileCover is a completely separate column: it never touches profilePhoto/avatarUrl,
    // so the round avatar and the page header background stay fully independent of each other.
    @Transactional
    public ProfileResponse uploadCover(String email, MultipartFile file) throws IOException {
        if (file.isEmpty()) throw new IllegalArgumentException("File is empty");
        if (file.getSize() > MAX_PHOTO_BYTES)
            throw new IllegalArgumentException("Cover image must be under 500 KB");
        String contentType = file.getContentType();
        if (contentType == null || !contentType.startsWith("image/"))
            throw new IllegalArgumentException("File must be an image");

        User user = requireUser(email);
        Employee emp = employeeRepository.findById(user.getId())
                .orElseThrow(() -> new IllegalStateException("No employee record associated with this account — contact HR"));
        emp.setProfileCover(file.getBytes());
        employeeRepository.save(emp);
        return toResponse(user, emp);
    }

    @Transactional
    public ProfileResponse removeCover(String email) {
        User user = requireUser(email);
        Employee emp = employeeRepository.findById(user.getId())
                .orElseThrow(() -> new IllegalStateException("No employee record associated with this account — contact HR"));
        emp.setProfileCover(null);
        employeeRepository.save(emp);
        return toResponse(user, emp);
    }

    private ProfileResponse toMinimalResponse(User user) {
        String role = RoleUtils.primaryRoleCode(user.getRoles(), "EMPLOYEE");
        return ProfileResponse.builder()
                .userId(user.getId())
                .email(user.getEmail())
                .fullName(user.getEmail().split("@")[0])
                .role(role)
                .workMode("ONSITE")
                .employmentType("")
                .active(user.isActive())
                .hasEmployeeRecord(false)
                .build();
    }

    private ProfileResponse toResponse(User user, Employee emp) {
        String managerName  = null;
        String managerEmail = null;
        var managerOpt = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(user.getId());
        if (managerOpt.isPresent()) {
            var mgr = userRepository.findById(managerOpt.get().getManagerUserId()).orElse(null);
            if (mgr != null) {
                managerEmail = mgr.getEmail();
                managerName  = employeeRepository.findById(mgr.getId())
                        .map(Employee::getFullName).orElse(mgr.getEmail());
            }
        }

        String role = RoleUtils.primaryRoleCode(user.getRoles(), "EMPLOYEE");

        String photoDataUrl = null;
        if (emp.getProfilePhoto() != null && emp.getProfilePhoto().length > 0) {
            photoDataUrl = "data:image/jpeg;base64,"
                    + Base64.getEncoder().encodeToString(emp.getProfilePhoto());
        } else if (emp.getAvatarUrl() != null) {
            photoDataUrl = emp.getAvatarUrl();
        }

        String coverDataUrl = null;
        if (emp.getProfileCover() != null && emp.getProfileCover().length > 0) {
            coverDataUrl = "data:image/jpeg;base64,"
                    + Base64.getEncoder().encodeToString(emp.getProfileCover());
        }

        return ProfileResponse.builder()
                .userId(user.getId())
                .email(user.getEmail())
                .fullName(emp.getFullName())
                .role(role)
                .hasEmployeeRecord(true)
                .photoDataUrl(photoDataUrl)
                .coverDataUrl(coverDataUrl)
                .phone(emp.getPhone())
                .dateOfBirth(emp.getDateOfBirth())
                .gender(emp.getGender())
                .personalEmail(emp.getPersonalEmail())
                .address(emp.getAddress())
                .emergencyContactName(emp.getEmergencyContactName())
                .emergencyContactPhone(emp.getEmergencyContactPhone())
                .workMode(emp.getWorkMode())
                .firstName(emp.getFirstName())
                .middleName(emp.getMiddleName())
                .lastName(emp.getLastName())
                .preferredName(emp.getPreferredName())
                .bio(emp.getBio())
                .maritalStatus(emp.getMaritalStatus())
                .emergencyContactRelationship(emp.getEmergencyContactRelationship())
                .permanentAddress(emp.getPermanentAddress())
                .passportNumber(maskTrailing4(emp.getPassportNumber()))
                .passportExpiry(emp.getPassportExpiry())
                .bankAccountNumber(maskTrailing4(emp.getBankAccountNumber()))
                .bankName(emp.getBankName())
                .bankIfsc(maskTrailing4(emp.getBankIfsc()))
                .nationalId(maskTrailing4(emp.getNationalId()))
                .panNumber(maskTrailing4(emp.getPanNumber()))
                .uanNumber(maskTrailing4(emp.getUanNumber()))
                .esiNumber(maskTrailing4(emp.getEsiNumber()))
                .accountHolderName(emp.getAccountHolderName())
                .pfEnabled(emp.isPfEnabled())
                .pfNumber(maskTrailing4(emp.getPfNumber()))
                .pfRegistrationDate(emp.getPfRegistrationDate())
                .nameAsPerPf(emp.getNameAsPerPf())
                .esiEnabled(emp.isEsiEnabled())
                .professionalTaxNumber(maskTrailing4(emp.getProfessionalTaxNumber()))
                .employeeCode(emp.getEmployeeCode())
                .departmentName(emp.getDepartment() != null ? emp.getDepartment().getName() : null)
                .designationName(emp.getDesignation() != null ? emp.getDesignation().getTitle() : null)
                .locationName(emp.getLocation() != null ? emp.getLocation().getName() : null)
                .employmentType(emp.getEmploymentType())
                .joiningDate(emp.getJoiningDate())
                .managerName(managerName)
                .managerEmail(managerEmail)
                .active(user.isActive())
                .jobCode(emp.getJobCode())
                .probationEndDate(emp.getProbationEndDate())
                .exitInProgress(emp.getNoticePeriodStartDate() != null && emp.getLastWorkingDay() != null)
                .exitLastWorkingDay(emp.getLastWorkingDay())
                .confirmationDate(emp.getConfirmationDate())
                .probationStatus(ProbationService.status(emp, java.time.LocalDate.now()).name())
                .probationExtensionCount(emp.getProbationExtensionCount())
                .businessUnitName(emp.getBusinessUnit() != null ? emp.getBusinessUnit().getName() : null)
                .shiftName(emp.getShift() != null ? emp.getShift().getName() : null)
                .weeklyOffPolicyName(emp.getWeeklyOffPolicy() != null ? emp.getWeeklyOffPolicy().getName() : null)
                .attendancePenalizationPolicyName(
                        emp.getPenalisationPolicy() != null ? emp.getPenalisationPolicy().getName() : null)
                .attendanceStatus(attendanceService.isClockedIn(user.getId()) ? "IN" : "OUT")
                .build();
    }

    private User requireUser(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
    }
}
