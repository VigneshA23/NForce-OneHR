package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.*;
import com.nforce.onehr.dto.penalization.CreateAllocationRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.dto.roles.RoleDtos;
import com.nforce.onehr.exception.GovernanceBoundaryException;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.ForceLogoutBroadcaster;
import com.nforce.onehr.util.DateOfBirthRule;
import com.nforce.onehr.util.RoleUtils;
import com.nforce.onehr.util.TemporaryPassword;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class UserManagementService {

    private static final Set<String> PHASE1_ROLES = Set.of("EMPLOYEE", "MANAGER", "HR_ADMIN", "SUPER_ADMIN");
    // Assigning or removing ANY role - including the one picked when creating a user - needs this
    // on top of the endpoint's own user_management permission (see validateRoleChange).
    private static final String ASSIGN_ROLES_AUTHORITY = "user_roles:EDIT:ALL";

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final BusinessUnitRepository businessUnitRepository;
    private final DepartmentRepository departmentRepository;
    private final DesignationRepository designationRepository;
    private final LocationRepository locationRepository;
    private final ShiftRepository shiftRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final ProbationService probationService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final EmailService emailService;
    private final NotificationService notificationService;
    private final LeaveService leaveService;
    private final ForceLogoutBroadcaster forceLogoutBroadcaster;
    private final EmployeeCodeGenerator employeeCodeGenerator;
    // Only for createUser's initial EmployeeShiftAssignment (effective the admin's own chosen
    // Effective From date, when a Shift is explicitly chosen at creation) — see
    // EmployeeShiftAssignment's own Javadoc.
    private final EmployeeShiftAssignmentRepository employeeShiftAssignmentRepository;
    // Resolves the CURRENTLY-effective assignment for the user list / Edit User response — never
    // Employee.shift (a best-effort display cache that assignShift/bulk-assign/CSV import do not
    // keep in sync — see that field's own Javadoc).
    private final EmployeeShiftAssignmentResolver employeeShiftAssignmentResolver;
    // Only for the package-private findCurrentManagersBulk bulk manager lookup used by
    // listUsers() below — reuses EmployeeService's existing bulk implementation instead of a
    // second copy of the same N+1-prone-if-done-per-row logic.
    private final EmployeeService employeeService;
    // Only for the "Effective From cannot be in the past" check below — the org-wide business-day
    // clock (see AttendanceProperties.zone's own Javadoc), never the JVM default (UTC on Railway).
    private final AttendanceProperties attendanceProperties;
    // Four-step wizard, Step 3: Weekly-Off Policy assignment at creation — reuses
    // EmployeeAssignmentService#assignWeeklyOffAtCreation (same validation/entity-creation code
    // CSV import and the manager bulk-assign endpoint already use), called as a separate injected
    // bean so its own plain @Transactional (default REQUIRED propagation) joins THIS method's
    // transaction rather than running independently.
    private final EmployeeAssignmentService employeeAssignmentService;
    // Step 3: Attendance (Penalisation) Policy assignment at creation — reuses
    // PenalizationPolicyAllocationService#allocate as-is (already not manager-scoped, unlike the
    // Weekly-Off bulk path), same same-transaction reasoning as employeeAssignmentService above.
    private final PenalizationPolicyAllocationService penalizationPolicyAllocationService;
    // Privilege-ceiling checks (see validateRoleChange / assertCanManage) and the effective-
    // permissions view of Manage Roles.
    private final EffectivePermissionService effectivePermissionService;
    // Account Owner rules (V346): protected accounts, boundary refusals on record, high-risk confirmation.
    private final GovernanceGuard governanceGuard;
    private final org.springframework.context.ApplicationEventPublisher applicationEventPublisher; // PN-04
    private final com.nforce.onehr.service.revert.RevertJournal revertJournal;

    /** DOB, marital status, phone, personal email and emergency contact are sensitive profile data: entering them for another person needs employee_sensitive:EDIT, not just user_management:CREATE. */
    private void requireSensitiveEditIfProvided(User actor, CreateUserRequest req) {
        boolean provided = req.getDateOfBirth() != null
                || trimOrNull(req.getMaritalStatus()) != null
                || trimOrNull(req.getPhone()) != null
                || trimOrNull(req.getPersonalEmail()) != null
                || trimOrNull(req.getEmergencyContactName()) != null
                || trimOrNull(req.getEmergencyContactPhone()) != null
                || trimOrNull(req.getEmergencyContactRelationship()) != null;
        if (provided && !effectivePermissionService.hasAuthority(actor, "employee_sensitive:EDIT:ALL"))
            throw new AccessDeniedException("Missing employee_sensitive:EDIT:ALL");
    }

    /** The same test createUser applies before refusing an email. */
    @Transactional(readOnly = true)
    public boolean isEmailAvailable(String email) {
        return !userRepository.existsByEmailAndDeletedAtIsNull(email.toLowerCase().trim());
    }

    /** Step 1 of the Create Employee form, enforced on the server too so a direct API call cannot skip it. */
    void validateBasicDetails(CreateUserRequest req) {
        String company = req.getEmail() == null ? "" : req.getEmail().trim();
        String personal = req.getPersonalEmail() == null ? "" : req.getPersonalEmail().trim();
        if (!personal.isEmpty() && personal.equalsIgnoreCase(company)) {
            throw new IllegalArgumentException("Personal email must be different from the company email.");
        }
        requireTenDigitPhone(req.getPhone(), "Phone number");
        requireTenDigitPhone(req.getEmergencyContactPhone(), "Emergency contact phone");
        String phone = digitsOf(req.getPhone());
        if (!phone.isEmpty() && phone.equals(digitsOf(req.getEmergencyContactPhone()))) {
            throw new IllegalArgumentException("Emergency contact phone must be different from the phone number.");
        }
        LocalDate dob = req.getDateOfBirth();
        if (dob != null) DateOfBirthRule.check(dob, LocalDate.now(ZoneId.of(attendanceProperties.getZone())));
    }

    private static String digitsOf(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
    }

    private static void requireTenDigitPhone(String value, String label) {
        if (value == null) return;
        String digits = value.replaceAll("\\D", "");
        if (digits.isEmpty()) return;
        if (digits.length() != 10) {
            throw new IllegalArgumentException(label + " must be exactly 10 digits.");
        }
    }

    /** Super Admin: create a user with any Phase 1 role. */
    @Transactional
    public EmployeeResponse createUser(CreateUserRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        requireSensitiveEditIfProvided(actor, req);

        String roleCode = req.getRole().toUpperCase();
        if (!PHASE1_ROLES.contains(roleCode))
            throw new IllegalArgumentException("Role '" + roleCode + "' is not a valid Phase 1 role");
        if (userRepository.existsByEmailAndDeletedAtIsNull(req.getEmail().toLowerCase().trim()))
            throw new IllegalArgumentException("A user with this email already exists");
        validateBasicDetails(req);

        Role role = roleRepository.findByCode(roleCode)
                .orElseThrow(() -> new IllegalArgumentException("Role not found: " + roleCode));
        Set<Role> initialRoles = rolesFor(role);
        // Creating an account with a role IS assigning that role - same guard as Manage Roles, so
        // user_management:CREATE alone can never mint a Super Admin.
        List<HighRiskConfirmationRequiredException.Item> highRisk =
                validateRoleChange(actor, null, Set.of(), initialRoles, req.getReason(), req.getConfirmHighRisk());
        // Up front, before the employee code sequence is consumed or anything is saved.
        if (req.getManagerId() != null) requireEligibleReportingManager(req.getManagerId());

        String tempPassword = TemporaryPassword.generate();
        User newUser = User.builder()
                .email(req.getEmail().toLowerCase().trim())
                .passwordHash(passwordEncoder.encode(tempPassword))
                .mustChangePassword(true)
                .active(true)
                .roles(initialRoles)
                .build();
        newUser = userRepository.save(newUser);

        String code = employeeCodeGenerator.claim(req.getEmployeeCode());
        Employee emp = Employee.builder()
                .user(newUser)
                .employeeCode(code)
                // fullName stays exactly as submitted — its own independent, required field (see
                // CreateUserRequest's own comment on why the Step 1 name-part fields below are
                // never derived back into it).
                .fullName(req.getFullName().trim())
                .employmentType(req.getEmploymentType() != null ? req.getEmploymentType() : "FULL_TIME")
                .workMode(req.getWorkMode() != null ? req.getWorkMode() : "ONSITE")
                .joiningDate(req.getJoiningDate())
                .createdBy(actor.getId())
                // Four-step wizard, Step 1 (Basic Information) — same nullable Employee columns
                // ProfileService#updateProfile already sets; trimmed the same way that method
                // trims its own string inputs. All optional, left null if not supplied.
                .firstName(trimOrNull(req.getFirstName()))
                .middleName(trimOrNull(req.getMiddleName()))
                .lastName(trimOrNull(req.getLastName()))
                .dateOfBirth(req.getDateOfBirth())
                .gender(trimOrNull(req.getGender()))
                .maritalStatus(trimOrNull(req.getMaritalStatus()))
                .phone(trimOrNull(req.getPhone()))
                .personalEmail(trimOrNull(req.getPersonalEmail()))
                .emergencyContactName(trimOrNull(req.getEmergencyContactName()))
                .emergencyContactPhone(trimOrNull(req.getEmergencyContactPhone()))
                .emergencyContactRelationship(trimOrNull(req.getEmergencyContactRelationship()))
                .build();

        if (req.getBusinessUnitId() != null)
            emp.setBusinessUnit(businessUnitRepository.findById(req.getBusinessUnitId()).orElse(null));
        if (req.getDepartmentId() != null) {
            Department dept = departmentRepository.findById(req.getDepartmentId()).orElse(null);
            // A brand-new employee can never have a legitimate pre-existing assignment to
            // preserve, so this is unconditional — same reasoning as the Shift check below.
            if (dept != null && !dept.isActive())
                throw new IllegalArgumentException("This department is inactive and cannot be assigned. Choose an active department.");
            emp.setDepartment(dept);
        }
        if (req.getDesignationId() != null) {
            Designation desig = designationRepository.findById(req.getDesignationId()).orElse(null);
            if (desig != null && !desig.isActive())
                throw new IllegalArgumentException("This designation is inactive and cannot be assigned. Choose an active designation.");
            emp.setDesignation(desig);
        }
        requireDesignationMatchesDepartment(emp);
        if (req.getLocationId() != null) {
            Location loc = locationRepository.findById(req.getLocationId())
                    .orElseThrow(() -> new IllegalArgumentException("Selected location was not found."));
            validateAssignableLocation(loc);
            emp.setLocation(loc);
        }
        // No shift explicitly chosen is now a valid, permanent state — a brand-new employee with
        // no Shift is never defaulted onto the organization's Default Shift just to satisfy a
        // schema invariant that no longer exists (employees.shift_id is nullable — see V178).
        // Shift-dependent interpretation (lateness, scheduled hours) is simply skipped for them
        // until someone explicitly assigns a Shift — see AttendanceInterpretationService's
        // NO_SHIFT_ASSIGNED handling.
        Shift selectedShift = null;
        if (req.getShiftId() != null) {
            // A bogus/stale shift id must never silently leave the employee on an unintended
            // Shift.
            Shift shift = shiftRepository.findById(req.getShiftId())
                    .orElseThrow(() -> new IllegalArgumentException("Shift not found"));
            // A brand-new employee can never have a legitimate pre-existing assignment to
            // preserve, so this is unconditional (unlike updateUser's version below, which only
            // rejects an actual change to a currently-inactive shift).
            if (!shift.isActive())
                throw new IllegalArgumentException("This shift is inactive and cannot be assigned. Choose an active shift.");
            // The admin's own explicit Effective From choice is the ONLY source of this date — see
            // EmployeeShiftAssignment.effectiveFrom's own Javadoc. Required whenever a Shift is
            // picked (never silently defaulted to an "immediately active" assignment the business
            // rule requires an explicit date for); today and any future date are valid, a past date
            // is rejected — mirrors EmployeeAssignmentService#bulkUpdateShift's identical rule.
            // Deliberately NOT derived from joiningDate or "next working day" (the previous,
            // incorrect rule this replaces) — a weekly-off/holiday selected date is honored exactly
            // as chosen; applicable-day/weekly-off rules decide attendance applicability
            // independently, never the effective date itself. Validated before any mutation below.
            if (req.getEffectiveFrom() == null
                    || req.getEffectiveFrom().isBefore(LocalDate.now(ZoneId.of(attendanceProperties.getZone())))) {
                throw new IllegalArgumentException("Effective From is required and cannot be in the past");
            }
            // D2: scheduling starts on the LATER of employment start date and the Shift's own
            // effective date — an effectiveFrom earlier than the employee's own joiningDate would
            // otherwise let EmployeeShiftAssignmentResolver treat this Shift as already governing
            // dates before employment even began.
            if (emp.getJoiningDate() != null && req.getEffectiveFrom().isBefore(emp.getJoiningDate())) {
                throw new IllegalArgumentException(
                        "Effective From cannot be before this employee's joining date (" + emp.getJoiningDate() + ")");
            }
            // Employee.shift is only a display/roster cache (see its own Javadoc) — set here for
            // that purpose only; it is never what makes this Shift effective for attendance. The
            // EmployeeShiftAssignment row below is the sole authoritative source
            // EmployeeShiftAssignmentResolver reads.
            emp.setShift(shift);
            selectedShift = shift;
        }

        probationService.applyOnCreate(emp, req.getProbationEndDate(), req.getNoProbation());
        emp = employeeRepository.save(emp);
        probationService.recordCreated(emp, actor.getId());
        applicationEventPublisher.publishEvent(new com.nforce.onehr.service.assignment.EmployeeAttributesChangedEvent(emp.getUserId())); // PN-04
        leaveService.initializeDefaultBalances(newUser.getId());

        if (selectedShift != null) {
            employeeShiftAssignmentRepository.save(EmployeeShiftAssignment.builder()
                    .employeeUserId(newUser.getId())
                    .shift(selectedShift)
                    .effectiveFrom(req.getEffectiveFrom())
                    .createdBy(actor.getId())
                    .build());
        }

        if (req.getManagerId() != null) {
            validateNoCycle(newUser.getId(), req.getManagerId());
            // Assigning a reporting manager only records the reporting line — it never grants or
            // changes any role or permission (manager access is assigned explicitly).
            historyRepository.save(EmployeeManagerHistory.builder()
                    .employeeUserId(newUser.getId())
                    .managerUserId(req.getManagerId())
                    .changedBy(actor.getId())
                    .build());
        }

        // Four-step wizard, Step 3 — Weekly-Off Policy and Attendance (Penalisation) Policy, both
        // optional. Both calls are separate injected beans whose own plain @Transactional (default
        // REQUIRED propagation) joins THIS method's transaction: a failure in either rolls back
        // the entire employee creation (User + Employee + Shift/manager/leave-balances above)
        // rather than leaving a partially-configured employee behind. No new assignment logic is
        // introduced — both reuse existing, already-tested services (see each method's own
        // Javadoc).
        if (req.getWeeklyOffPolicyId() != null) {
            if (req.getWeeklyOffEffectiveFrom() == null) {
                throw new IllegalArgumentException("Weekly-Off Effective From is required when a Weekly-Off Policy is selected");
            }
            employeeAssignmentService.assignWeeklyOffAtCreation(
                    newUser.getId(), req.getWeeklyOffPolicyId(), req.getWeeklyOffEffectiveFrom(), actor.getId());
        }
        if (req.getPenalisationPolicyId() != null) {
            if (req.getPenalisationEffectiveFrom() == null) {
                throw new IllegalArgumentException("Attendance Policy Effective From is required when an Attendance Policy is selected");
            }
            CreateAllocationRequest allocationReq = new CreateAllocationRequest();
            allocationReq.setEmployeeUserId(newUser.getId());
            allocationReq.setPenalisationPolicyId(req.getPenalisationPolicyId());
            allocationReq.setEffectiveFrom(req.getPenalisationEffectiveFrom());
            penalizationPolicyAllocationService.allocate(allocationReq, actorEmail);
        }

        auditService.log(actor.getId(), "USER_CREATED", newUser.getId());
        governanceGuard.highRiskApplied(actor, newUser.getId(), null,
                "Created the account " + newUser.getEmail() + " with the " + roleCode + " role", highRisk, req.getReason());
        emailService.sendInviteEmail(newUser.getEmail(), req.getFullName().trim(), tempPassword);
        notificationService.send(newUser.getId(), "ACCOUNT",
                "Welcome to OneHR",
                "Your account has been created. Please log in and change your temporary password.",
                "/profile");
        return toResponse(emp, findCurrentManager(newUser.getId()), newUser, tempPassword);
    }

    /**
     * The role set implied by picking a primary role in User Management. Every account is staff
     * first, but that baseline (self-service attendance punch, leave, etc.) is not a role: it needs
     * no EMPLOYEE row, so Super Admin/HR Admin/Manager are never also placed in the Employee list.
     * Picking EMPLOYEE simply means "no administrative role" and yields an empty set.
     */
    private Set<Role> rolesFor(Role assignedRole) {
        Set<Role> roles = new HashSet<>();
        if (!"EMPLOYEE".equals(assignedRole.getCode())) {
            roles.add(assignedRole);
        }
        return roles;
    }

    /**
     * Super Admin: list all users across all roles.
     *
     * Resolves every employee's current manager in one bulk lookup (see
     * {@link EmployeeService#findCurrentManagersBulk}) instead of calling
     * {@link #findCurrentManager} once per employee — that per-row version does up to 3 extra
     * queries each, which for the full org list turns into hundreds of sequential round trips.
     */
    @Transactional(readOnly = true)
    public List<EmployeeResponse> listUsers() {
        List<Employee> emps = employeeRepository.findAllWithDetails();
        Map<UUID, EmployeeResponse.ManagerRef> managersByEmployeeId =
                employeeService.findCurrentManagersBulk(emps.stream().map(Employee::getUserId).toList());
        // Batch-resolved ONCE for the whole list — the CURRENTLY-effective assignment per employee,
        // via the same authoritative source (never Employee.shift) and the same batch query
        // EmployeeAssignmentService#listTeamAssignments uses, rather than one resolver call per row.
        List<UUID> employeeIds = emps.stream().map(Employee::getUserId).toList();
        Map<UUID, Shift> effectiveShiftByEmployee = new HashMap<>();
        for (EmployeeShiftAssignment a : employeeShiftAssignmentRepository
                .findByEmployeeUserIdInAndEffectiveFromLessThanEqualOrderByEmployeeUserIdAscEffectiveFromDesc(employeeIds, currentBusinessDate())) {
            effectiveShiftByEmployee.putIfAbsent(a.getEmployeeUserId(), a.getShift()); // first seen per employee = latest effectiveFrom
        }
        return emps.stream()
                .map(e -> toResponse(e, managersByEmployeeId.get(e.getUserId()), e.getUser(), null, effectiveShiftByEmployee.get(e.getUserId())))
                .collect(Collectors.toList());
    }

    /**
     * Super Admin: update all fields.
     * Manager change closes the current history row and inserts a new one — never overwrites.
     */
    @Transactional
    public EmployeeResponse updateUser(UUID userId, UpdateUserRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        Employee emp = employeeRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        User target = emp.getUser();
        assertCanManage(actor, target, "edit");
        String before = auditSnapshot.toJson(userSnapshot(emp, target));
        String currentRole = RoleUtils.primaryRoleCode(target.getRoles(), "EMPLOYEE");
        UUID currentManagerId = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(userId)
                .map(EmployeeManagerHistory::getManagerUserId)
                .orElse(null);
        // HR Revert (employees:REVERT): the revertible fields as they were, journaled below if any changed.
        Map<String, Object> revertBefore = com.nforce.onehr.service.revert.EmployeeRevertHandler.fields(emp, target, currentManagerId);
        var noticeBefore = ProfileChangeNotice.snapshot(emp, target, currentManagerId, () -> resolveEmployeeName(currentManagerId));
        ProfileChangeNotice.Field newShiftNotice = null;
        boolean forceLogoutRequired = false;
        boolean managerChanged = false;
        boolean emailChanged = false;
        String oldEmail = null;
        // Clearing is always asked for by name: a null id above only ever means "not sent".
        boolean clearBusinessUnit = req.clears(UpdateUserRequest.BUSINESS_UNIT);
        boolean clearManager = req.clears(UpdateUserRequest.REPORTING_MANAGER) && currentManagerId != null;
        if (clearManager) {
            String roleAfter = req.getRole() != null && !req.getRole().isBlank() ? req.getRole().toUpperCase() : currentRole;
            if (req.getManagerId() != null || !"SUPER_ADMIN".equals(roleAfter)) {
                throw new IllegalArgumentException("Reporting Manager is required for this role.");
            }
        }

        // Role/manager/department/designation/employment type imply active employment — for a
        // deactivated user these are blocked behind an explicit confirmation (name, location,
        // shift and other offboarding-correction fields stay editable unconditionally). The
        // server is the real boundary here, not just the edit form's disabled inputs.
        if (!target.isActive() && !req.isConfirmInactiveEdit()
                && (clearManager || changesGatedUserFields(emp, currentRole, currentManagerId, req))) {
            throw new IllegalArgumentException(
                    "This user is inactive. Confirm the change to update Role, Manager, Department, Designation, or Employment Type for an inactive user.");
        }

        // The joining date is saved with the rest of the form (one transaction), so a refused change never leaves half
        // of it behind. First, because the default probation date is worked out from the employment type held until now.
        LocalDate oldJoiningDate = emp.getJoiningDate();
        boolean joiningDateChanged = req.getJoiningDate() != null && !req.getJoiningDate().equals(oldJoiningDate);
        if (joiningDateChanged) {
            emp.setJoiningDate(req.getJoiningDate());
            // A probation end date still on the policy default moves with the joining date.
            probationService.onJoiningDateChanged(emp, oldJoiningDate, actor.getId());
        }

        if (req.getFullName() != null && !req.getFullName().isBlank()) {
            String fullName = req.getFullName().trim();
            if (!Objects.equals(emp.getFullName(), fullName)) {
                emp.rename(fullName);
                forceLogoutRequired = true;
            }
        }
        // Email — same uniqueness rule as createUser (excluding this user's own current row,
        // since re-saving the same value the employee already has must never trip "already
        // exists"). Normalized to lowercase+trim before storing/comparing, matching createUser.
        if (req.getEmail() != null && !req.getEmail().isBlank()) {
            String newEmail = req.getEmail().toLowerCase().trim();
            if (!Objects.equals(target.getEmail(), newEmail)) {
                if (userRepository.existsByEmailAndDeletedAtIsNull(newEmail))
                    throw new IllegalArgumentException("A user with this email already exists");
                oldEmail = target.getEmail();
                target.setEmail(newEmail);
                forceLogoutRequired = true;
                emailChanged = true;
            }
        }
        if (req.getEmploymentType() != null && !req.getEmploymentType().isBlank()
                && !Objects.equals(emp.getEmploymentType(), req.getEmploymentType())) {
            emp.setEmploymentType(req.getEmploymentType());
            forceLogoutRequired = true;
        }
        if (req.getWorkMode() != null && !req.getWorkMode().isBlank()
                && !Objects.equals(emp.getWorkMode(), req.getWorkMode())) {
            emp.setWorkMode(req.getWorkMode());
            forceLogoutRequired = true;
        }
        if (clearBusinessUnit) {
            if (emp.getBusinessUnit() != null) {
                emp.setBusinessUnit(null);
                forceLogoutRequired = true;
            }
        } else if (req.getBusinessUnitId() != null) {
            BusinessUnit newBusinessUnit = businessUnitRepository.findById(req.getBusinessUnitId()).orElse(null);
            UUID currentBusinessUnitId = emp.getBusinessUnit() != null ? emp.getBusinessUnit().getId() : null;
            UUID newBusinessUnitId = newBusinessUnit != null ? newBusinessUnit.getId() : null;
            if (!Objects.equals(currentBusinessUnitId, newBusinessUnitId)) {
                emp.setBusinessUnit(newBusinessUnit);
                forceLogoutRequired = true;
            }
        }
        if (req.getDepartmentId() != null) {
            Department newDepartment = departmentRepository.findById(req.getDepartmentId()).orElse(null);
            UUID currentDepartmentId = emp.getDepartment() != null ? emp.getDepartment().getId() : null;
            UUID newDepartmentId = newDepartment != null ? newDepartment.getId() : null;
            if (!Objects.equals(currentDepartmentId, newDepartmentId)) {
                // Only guarded on an actual change — re-saving an employee whose existing
                // assignment already points at a since-deactivated department (departmentId
                // unchanged) must keep working untouched, not get blocked by this check.
                if (newDepartment != null && !newDepartment.isActive())
                    throw new IllegalArgumentException("This department is inactive and cannot be assigned. Choose an active department.");
                emp.setDepartment(newDepartment);
                forceLogoutRequired = true;
            }
        }
        if (req.getDesignationId() != null) {
            Designation newDesignation = designationRepository.findById(req.getDesignationId()).orElse(null);
            UUID currentDesignationId = emp.getDesignation() != null ? emp.getDesignation().getId() : null;
            UUID newDesignationId = newDesignation != null ? newDesignation.getId() : null;
            if (!Objects.equals(currentDesignationId, newDesignationId)) {
                if (newDesignation != null && !newDesignation.isActive())
                    throw new IllegalArgumentException("This designation is inactive and cannot be assigned. Choose an active designation.");
                emp.setDesignation(newDesignation);
                forceLogoutRequired = true;
            }
        }
        requireDesignationMatchesDepartment(emp);
        if (req.getLocationId() != null) {
            // TEMPORARY (ONEHR-336 follow-up): Location reassignment via Employee update is
            // disabled for now — pending a proper reassignment flow that correctly effective-dates
            // attendance-relevant history (see ShiftVersion's own versioning design, which Location
            // has no equivalent of yet) instead of silently changing an employee's current
            // config out from under in-flight/historical Attendance. Only a genuine CHANGE is
            // rejected — resubmitting the SAME location already on the employee (e.g. an edit form
            // that always sends the current value) is unaffected, exactly like the change-detection
            // every other field here uses. Employee CREATION (createUser above) is unaffected.
            UUID currentLocationId = emp.getLocation() != null ? emp.getLocation().getId() : null;
            if (!Objects.equals(currentLocationId, req.getLocationId())) {
                throw new IllegalArgumentException(
                        "Location changes are currently unavailable when updating an employee. Contact an administrator.");
            }
        }
        if (req.getShiftId() != null) {
            // Resolved against the AUTHORITATIVE current assignment (never Employee.shift, a
            // best-effort display cache — see its own Javadoc), so a no-op resubmission of the
            // employee's own already-effective shift is correctly treated as "no change," exactly
            // like every other field here.
            LocalDate shiftToday = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
            UUID currentShiftId = employeeShiftAssignmentResolver.resolveIfPresent(userId, shiftToday)
                    .map(a -> a.getShift().getId())
                    .orElse(null);
            if (!Objects.equals(currentShiftId, req.getShiftId())) {
                Shift newShift = shiftRepository.findById(req.getShiftId())
                        .orElseThrow(() -> new IllegalArgumentException("Shift not found"));
                if (!newShift.isActive()) {
                    throw new IllegalArgumentException("This shift is inactive and cannot be assigned. Choose an active shift.");
                }
                // The admin's own explicit Effective From choice is the ONLY source of this date —
                // required whenever the shift actually changes, never silently defaulted to an
                // "immediately active" assignment. Today and any future date are valid, a past
                // date is rejected — mirrors createUser/EmployeeAssignmentService#bulkUpdateShift's
                // identical rule.
                if (req.getShiftEffectiveFrom() == null || req.getShiftEffectiveFrom().isBefore(shiftToday)) {
                    throw new IllegalArgumentException("Effective From is required and cannot be in the past");
                }
                // D2: scheduling starts on the LATER of employment start date and the Shift's own
                // effective date — mirrors createUser/EmployeeAssignmentService#bulkUpdateShift's
                // identical check.
                if (emp.getJoiningDate() != null && req.getShiftEffectiveFrom().isBefore(emp.getJoiningDate())) {
                    throw new IllegalArgumentException("Effective From cannot be before this employee's joining date ("
                            + emp.getJoiningDate() + ")");
                }
                // Same pending/current-replacement semantics as
                // EmployeeAssignmentService#assignShift: at most one PENDING (not-yet-effective)
                // assignment ever exists for an employee, replaced (never stacked) regardless of
                // whether it is earlier or later than the new one; re-choosing the
                // currently-effective assignment's own exact effectiveFrom again replaces it in
                // place too, rather than leaving two rows tied on the same date (an ambiguous tie
                // in EmployeeShiftAssignmentResolver's own resolution order). An assignment already
                // governing an earlier date is never touched — it keeps governing every date up to
                // the new one, and no already-effective (let alone historical) Attendance is ever
                // affected by this call: Attendance.shiftId is snapshotted once at check-in time
                // (see AttendanceInterpretationService), never re-derived from the employee's
                // current assignment, so this write cannot retroactively disturb an already-open
                // or already-closed attendance session.
                EmployeeShiftAssignment pendingAssignment = employeeShiftAssignmentRepository
                        .findFirstByEmployeeUserIdAndEffectiveFromGreaterThanOrderByEffectiveFromAsc(userId, shiftToday)
                        .orElse(null);
                EmployeeShiftAssignment currentAssignment = employeeShiftAssignmentResolver
                        .resolveIfPresent(userId, shiftToday).orElse(null);
                if (pendingAssignment != null) {
                    employeeShiftAssignmentRepository.delete(pendingAssignment);
                }
                if (currentAssignment != null && currentAssignment.getEffectiveFrom().equals(req.getShiftEffectiveFrom())) {
                    employeeShiftAssignmentRepository.delete(currentAssignment);
                }
                employeeShiftAssignmentRepository.save(EmployeeShiftAssignment.builder()
                        .employeeUserId(userId)
                        .shift(newShift)
                        .effectiveFrom(req.getShiftEffectiveFrom())
                        .createdBy(actor.getId())
                        .build());
                // Employee.shift is only a display/roster cache (see its own Javadoc) — set here
                // for that purpose only; the EmployeeShiftAssignment row above is the sole
                // authoritative source EmployeeShiftAssignmentResolver reads.
                emp.setShift(newShift);
                newShiftNotice = ProfileChangeNotice.shift(newShift.getId(), newShift.getName(), req.getShiftEffectiveFrom());
                forceLogoutRequired = true;
            }
        }

        // Role change
        if (req.getRole() != null && !req.getRole().isBlank()) {
            String roleCode = req.getRole().toUpperCase();
            if (!PHASE1_ROLES.contains(roleCode))
                throw new IllegalArgumentException("Invalid role: " + roleCode);
            if (!Objects.equals(currentRole, roleCode)) {
                requireNotExited(emp);
                Role newRole = roleRepository.findByCode(roleCode)
                        .orElseThrow(() -> new IllegalArgumentException("Role not found: " + roleCode));
                // This field picks the PRIMARY (system) role only — custom roles granted through
                // Manage Roles are carried over untouched rather than wiped by the reset.
                Set<Role> next = target.getRoles().stream().filter(r -> !r.isSystem())
                        .collect(Collectors.toCollection(HashSet::new));
                next.addAll(rolesFor(newRole));
                List<HighRiskConfirmationRequiredException.Item> highRisk =
                        validateRoleChange(actor, target, target.getRoles(), next, req.getReason(), req.getConfirmHighRisk());
                target.getRoles().clear();
                target.getRoles().addAll(next);
                forceLogoutRequired = true;
                // Separate, access-control-specific audit entry alongside the generic
                // USER_UPDATED one logged below — see AuditActionCategory#ACCESS_CONTROL.
                auditService.log(actor.getId(), "ROLE_CHANGED", userId,
                        auditSnapshot.toJson(Map.of("role", currentRole == null ? "" : currentRole)),
                        auditSnapshot.toJson(Map.of("role", roleCode)));
                governanceGuard.highRiskApplied(actor, userId, null,
                        "Changed " + target.getEmail() + "'s role from " + currentRole + " to " + roleCode, highRisk, req.getReason());
            }
        }

        // Manager change — effective-dating: close current, insert new
        if (clearManager) {
            historyRepository.closeCurrentEntry(userId, LocalDateTime.now());
            forceLogoutRequired = true;
            managerChanged = true;
        } else if (req.getManagerId() != null) {
            if (!Objects.equals(currentManagerId, req.getManagerId())) {
                validateNoCycle(userId, req.getManagerId());
                requireEligibleReportingManager(req.getManagerId());
                historyRepository.closeCurrentEntry(userId, LocalDateTime.now());
                historyRepository.save(EmployeeManagerHistory.builder()
                        .employeeUserId(userId)
                        .managerUserId(req.getManagerId())
                        .changedBy(actor.getId())
                        .build());
                // Reporting-line change only: roles and permissions are never touched here.
                forceLogoutRequired = true;
                managerChanged = true;
            }
        }

        if (forceLogoutRequired) {
            // Invalidates every JWT already issued to this user (see JwtAuthenticationFilter) —
            // their very next API call fails auth under the old token even if their open tab
            // misses the SSE push.
            target.setTokenVersion(target.getTokenVersion() + 1);
            target.setTokenVersionReason("PROFILE_UPDATED");
            userRepository.save(target);
        }

        emp = employeeRepository.save(emp);
        applicationEventPublisher.publishEvent(new com.nforce.onehr.service.assignment.EmployeeAttributesChangedEvent(emp.getUserId())); // PN-04

        UUID managerAfter = managerChanged ? req.getManagerId() : currentManagerId;
        var noticeAfter = ProfileChangeNotice.snapshot(emp, target, managerAfter, () -> resolveEmployeeName(managerAfter));
        if (newShiftNotice != null) noticeAfter.put(ProfileChangeNotice.SHIFT, newShiftNotice);
        ProfileChangeNotice.send(notificationService, actor.getId(), target.getId(), noticeBefore, noticeAfter);
        if (emailChanged) {
            // Sent to the NEW address — the whole point is confirming the user can actually
            // receive mail there and giving them the correct address to sign in with next time.
            // The in-app notification above is not enough on its own: the token bump
            // (forceLogoutRequired) already ends their session, so they won't see it until they
            // sign back in with the new email anyway.
            emailService.sendEmailUpdatedEmail(target.getEmail(), emp.getFullName(), oldEmail);
        }

        String after = auditSnapshot.toJson(userSnapshot(emp, target));
        auditService.log(actor.getId(), "USER_UPDATED", userId, before, after);
        if (joiningDateChanged) auditJoiningDate(actor, emp, oldJoiningDate, req.getJoiningDateNote());
        journalFieldChanges(emp, target, revertBefore, managerAfter, actor);

        if (forceLogoutRequired) {
            forceLogoutAfterCommit(target.getId());
        }

        return toResponse(emp, findCurrentManager(userId), target, null);
    }

    /**
     * Super Admin only (enforced at the controller). Changes the joining date on its own. The Edit User form sends it
     * with the rest of its fields instead (updateUser), so everything is saved or refused together; both keep the same
     * audit trail of the old date, new date, and the reason.
     */
    @Transactional
    public EmployeeResponse updateJoiningDate(UUID userId, UpdateJoiningDateRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        Employee emp = employeeRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        User target = emp.getUser();
        assertCanManage(actor, target, "edit");

        LocalDate oldJoiningDate = emp.getJoiningDate();
        // The manager is not part of this edit, so the notice needs no name for it.
        var noticeBefore = ProfileChangeNotice.snapshot(emp, target, null, () -> null);
        emp.setJoiningDate(req.getNewJoiningDate());
        // A probation end date still on the policy default moves with the joining date.
        probationService.onJoiningDateChanged(emp, oldJoiningDate, actor.getId());
        emp = employeeRepository.save(emp);
        applicationEventPublisher.publishEvent(new com.nforce.onehr.service.assignment.EmployeeAttributesChangedEvent(emp.getUserId())); // PN-04

        auditJoiningDate(actor, emp, oldJoiningDate, req.getNote());
        ProfileChangeNotice.send(notificationService, actor.getId(), target.getId(), noticeBefore,
                ProfileChangeNotice.snapshot(emp, target, null, () -> null));
        return toResponse(emp, findCurrentManager(userId), target, null);
    }

    private void auditJoiningDate(User actor, Employee emp, LocalDate oldJoiningDate, String note) {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("joiningDate", oldJoiningDate != null ? oldJoiningDate.toString() : null);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("joiningDate", emp.getJoiningDate().toString());
        if (note != null && !note.isBlank()) after.put("note", note.trim());
        auditService.log(actor.getId(), "JOINING_DATE_UPDATED", emp.getUserId(), auditSnapshot.toJson(before), auditSnapshot.toJson(after));
    }

    /** True if the request would actually change one of the fields gated behind confirmInactiveEdit. */
    private boolean changesGatedUserFields(Employee emp, String currentRole, UUID currentManagerId, UpdateUserRequest req) {
        UUID currentDepartmentId = emp.getDepartment() != null ? emp.getDepartment().getId() : null;
        UUID currentDesignationId = emp.getDesignation() != null ? emp.getDesignation().getId() : null;
        return (req.getDepartmentId() != null && !Objects.equals(req.getDepartmentId(), currentDepartmentId))
                || (req.getDesignationId() != null && !Objects.equals(req.getDesignationId(), currentDesignationId))
                || (req.getEmploymentType() != null && !req.getEmploymentType().isBlank()
                        && !Objects.equals(emp.getEmploymentType(), req.getEmploymentType()))
                || (req.getRole() != null && !req.getRole().isBlank()
                        && !Objects.equals(currentRole, req.getRole().toUpperCase()))
                || (req.getManagerId() != null && !Objects.equals(currentManagerId, req.getManagerId()));
    }

    /**
     * Role and manager are the two fields most worth diffing here — everything else mirrors
     * EmployeeService. Department/designation/location/manager are captured by name, not id —
     * the audit detail popup shows these snapshots verbatim, and a raw UUID means nothing to a
     * reader. Naming it at the time of the edit (rather than resolving the id at read time) also
     * means the audit trail keeps showing what it actually was even if that department/
     * designation/location/manager is later renamed, reassigned, or deleted.
     */
    private Map<String, Object> userSnapshot(Employee emp, User user) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("fullName", emp.getFullName());
        snapshot.put("email", user.getEmail());
        snapshot.put("employmentType", emp.getEmploymentType());
        snapshot.put("workMode", emp.getWorkMode());
        snapshot.put("businessUnit", emp.getBusinessUnit() != null ? emp.getBusinessUnit().getName() : null);
        snapshot.put("department", emp.getDepartment() != null ? emp.getDepartment().getName() : null);
        snapshot.put("designation", emp.getDesignation() != null ? emp.getDesignation().getTitle() : null);
        snapshot.put("location", emp.getLocation() != null ? emp.getLocation().getName() : null);
        snapshot.put("shift", emp.getShift() != null ? emp.getShift().getName() : null);
        snapshot.put("role", RoleUtils.primaryRoleCode(user.getRoles(), "EMPLOYEE"));
        UUID managerId = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(emp.getUserId())
                .map(EmployeeManagerHistory::getManagerUserId).orElse(null);
        snapshot.put("manager", resolveEmployeeName(managerId));
        return snapshot;
    }

    // Mirrors EmployeeService's identical helper — see its own Javadoc for the full rationale.
    private void requireDesignationMatchesDepartment(Employee emp) {
        Department dept = emp.getDepartment();
        Designation desig = emp.getDesignation();
        if (dept != null && desig != null && desig.getDepartmentId() != null
                && !desig.getDepartmentId().equals(dept.getId())) {
            throw new IllegalArgumentException(
                    "'" + desig.getTitle() + "' is not a designation under the '" + dept.getName() + "' department.");
        }
    }

    /**
     * Rejects an inactive Location, or one with no valid IANA timezone, before it's assigned.
     * Mirrors EmployeeService's identical helper — see its own Javadoc for the full rationale.
     */
    private void validateAssignableLocation(Location location) {
        if (!location.isActive()) {
            throw new IllegalArgumentException("This location is inactive and cannot be assigned. Choose an active location.");
        }
        String timezone = location.getTimezone();
        boolean validTimezone = timezone != null && !timezone.isBlank();
        if (validTimezone) {
            try {
                java.time.ZoneId.of(timezone);
            } catch (java.time.DateTimeException e) {
                validTimezone = false;
            }
        }
        if (!validTimezone) {
            throw new IllegalArgumentException(
                    "This location has no valid timezone configured and cannot be assigned. Contact an administrator.");
        }
    }

    /** Best-effort display name for a user id — employee's full name, falling back to email, null if no id. */
    private String resolveEmployeeName(UUID userId) {
        if (userId == null) return null;
        return employeeRepository.findById(userId)
                .map(Employee::getFullName)
                .orElseGet(() -> userRepository.findById(userId).map(User::getEmail).orElse(null));
    }

    /** Super Admin: generate new temp password, set must_change_password = true. */
    @Transactional
    public ResetPasswordResponse resetPassword(UUID userId, String actorEmail) {
        User actor = requireActor(actorEmail);
        User target = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        // A reset hands the actor a working temp password — the most direct takeover path if a
        // lesser admin could do it to a Super Admin.
        assertCanManage(actor, target, "reset the password of");

        // Snapshot deliberately excludes the password hash — never log credential material,
        // only the safe, hash-free "must change password" flag flip.
        String before = auditSnapshot.toJson(Map.of("mustChangePassword", target.isMustChangePassword()));
        String tempPassword = TemporaryPassword.generate();
        target.updatePasswordHash(passwordEncoder.encode(tempPassword));
        target.setMustChangePassword(true);
        // The new password has to work straight away, so a reset also ends a sign-in lockout.
        target.clearLoginLock();
        // Invalidates any JWT issued under the old password (see JwtAuthenticationFilter).
        target.setTokenVersion(target.getTokenVersion() + 1);
        target.setTokenVersionReason("PASSWORD_CHANGED");
        userRepository.save(target);
        String after = auditSnapshot.toJson(Map.of("mustChangePassword", true));

        auditService.log(actor.getId(), "PASSWORD_RESET", userId, before, after);
        // No linkPath: the Password Reset notification intentionally has no "Open related
        // page" action in the Notifications tab (ONEHR-351) — email delivery is unaffected.
        notificationService.send(target.getId(), "SECURITY",
                "Password Reset by Administrator",
                "An administrator has reset your password. Please log in with your temporary password and change it immediately.",
                null);
        // The person can't read the in-app message before signing in, so the temporary password also goes by email.
        String sentTo = passwordEmailAddress(target);
        if (sentTo != null) {
            String fullName = employeeRepository.findById(userId).map(Employee::getFullName).orElse(target.getEmail());
            emailService.sendAdminPasswordResetEmail(sentTo, fullName, tempPassword);
        }
        return ResetPasswordResponse.builder()
                .tempPassword(tempPassword)
                .emailedTo(sentTo)
                .message("Password reset. User must change password on next login.")
                .build();
    }

    /**
     * Where a reset password is mailed: the address the person signs in with. That is the work email, except for someone
     * who has left, whose work mailbox is gone and who signs in with their personal email (US-E13). Null = nobody could
     * use the password (deactivated or deleted account), so nothing is sent.
     */
    private String passwordEmailAddress(User target) {
        if (!target.isActive() || target.getDeletedAt() != null) return null;
        if (employeeRepository.findExitedAt(target.getId()) == null) return target.getEmail();
        return employeeRepository.findById(target.getId()).map(Employee::getPersonalEmail)
                .map(UserManagementService::trimOrNull).orElse(null);
    }

    /** Ends a sign-in lockout before its 4 hours are up, leaving the password as it is. Same rights as resetting the password. */
    @Transactional
    public EmployeeResponse unlockAccount(UUID userId, String actorEmail) {
        User actor = requireActor(actorEmail);
        Employee emp = employeeRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        User target = emp.getUser();
        assertCanManage(actor, target, "unlock");
        if (!target.isLoginLocked(Instant.now())) throw new IllegalStateException("This account is not locked.");

        String before = auditSnapshot.toJson(Map.of("lockedUntil", target.getLockedUntil().toString()));
        target.clearLoginLock();
        userRepository.save(target);
        auditService.log(actor.getId(), "USER_UNLOCKED", userId, before, auditSnapshot.toJson(Map.of("locked", false)));
        return toResponse(emp, findCurrentManager(userId), target, null);
    }

    /**
     * Super Admin: activate or deactivate. Deactivated user's existing JWT stops working
     * immediately (JWT filter checks isEnabled) — two guards below exist specifically because
     * that immediacy makes a mistaken deactivation unrecoverable in-app:
     *  - self-deactivation would end the actor's own session mid-request, with no other Super
     *    Admin necessarily available to undo it;
     *  - deactivating the last active Super Admin would leave nobody able to reactivate anyone,
     *    including themselves — recoverable only via direct DB access.
     * Both are re-checked here (not just hidden in the UI) since the API is the actual
     * security boundary.
     */
    @Transactional
    public EmployeeResponse setActiveStatus(UUID userId, boolean active, String actorEmail) {
        User actor = requireActor(actorEmail);
        Employee emp = employeeRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        User target = emp.getUser();
        assertCanManage(actor, target, active ? "activate" : "deactivate");

        if (active && emp.getExitedAt() != null) {
            throw new IllegalStateException(emp.getFullName() + " has exited the company, so their account can't be reactivated.");
        }

        if (!active) {
            assertNotSelfOrLastActiveSuperAdmin(actor, target, "deactivate");
            governanceGuard.assertNotLastOwner(target, "deactivate");
        }

        boolean wasActive = target.isActive();
        String before = auditSnapshot.toJson(Map.of("active", target.isActive()));
        target.setActive(active);
        userRepository.save(target);
        String after = auditSnapshot.toJson(Map.of("active", active));
        auditService.log(actor.getId(), active ? "USER_ACTIVATED" : "USER_DEACTIVATED", userId, before, after);
        if (wasActive && !active) {
            revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("employees",
                            com.nforce.onehr.service.revert.EmployeeRevertHandler.DEACTIVATED, "EMPLOYEE", userId)
                    .subject(userId).actor(actor.getId()).summary(emp.getFullName() + " deactivated")
                    .before(Map.of("active", true)).after(Map.of("active", false)).redoable(true));
        }
        return toResponse(emp, findCurrentManager(userId), target, null);
    }

    /**
     * Super Admin: soft-delete — sets deleted_at. Deleted user's JWT stops working immediately.
     * Carries the exact same self/last-Super-Admin lockout risk as {@link #setActiveStatus} (it
     * also forces active=false), so it re-checks the same guard rather than leaving delete as a
     * bypass of the deactivation restriction above.
     */
    @Transactional
    public void softDeleteUser(UUID userId, String actorEmail) {
        User actor = requireActor(actorEmail);
        User target = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        if (target.getDeletedAt() != null)
            throw new IllegalArgumentException("User is already deleted");
        assertCanManage(actor, target, "delete");
        boolean wasActive = target.isActive();
        UUID manager = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(userId)
                .map(EmployeeManagerHistory::getManagerUserId).orElse(null);
        softDelete(actor, target);
        revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("employees",
                        com.nforce.onehr.service.revert.EmployeeRevertHandler.DELETED, "EMPLOYEE", userId)
                .subject(userId).actor(actor.getId())
                .summary(employeeRepository.findById(userId).map(Employee::getFullName).orElse(target.getEmail()) + " deleted")
                .before(com.nforce.onehr.service.revert.RevertStates.state("deleted", false, "active", wasActive, "managerUserId", manager))
                .after(com.nforce.onehr.service.revert.RevertStates.state("deleted", true, "active", false, "managerUserId", null))
                .redoable(true));
    }

    private void softDelete(User actor, User target) {
        UUID userId = target.getId();
        assertNotSelfOrLastActiveSuperAdmin(actor, target, "delete");
        governanceGuard.assertNotLastOwner(target, "delete");
        String before = auditSnapshot.toJson(Map.of("deletedAt", "null", "active", target.isActive()));
        target.setDeletedAt(Instant.now());
        target.setActive(false);
        userRepository.save(target);
        // Close out the employee's open manager-history row so they immediately stop being
        // anyone's "current" direct report/peer — without this, every screen that resolves a
        // manager's team via findCurrentDirectReportIds/findCurrentPeerIds keeps surfacing the
        // deleted user forever, since a soft delete otherwise never touches this table.
        historyRepository.closeCurrentEntry(userId, LocalDateTime.now());
        String after = auditSnapshot.toJson(Map.of("deletedAt", target.getDeletedAt().toString(), "active", false));
        auditService.log(actor.getId(), "USER_SOFT_DELETED", userId, before, after);
    }

    // ── HR Revert support (EmployeeRevertHandler) ─────────────────────────────────────────────────
    // Each runs inside the revert's transaction; the handler has already checked REVERT, the self guard and
    // assertCanManageForRevert. Nothing here is journaled again (a redo must not create a new operation).

    private void journalFieldChanges(Employee emp, User user, Map<String, Object> before, UUID managerNow, User actor) {
        List<Map<String, Object>> diff = com.nforce.onehr.service.revert.EmployeeRevertHandler.changed(before,
                com.nforce.onehr.service.revert.EmployeeRevertHandler.fields(emp, user, managerNow));
        if (diff.get(0).isEmpty()) return;
        revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("employees",
                        com.nforce.onehr.service.revert.EmployeeRevertHandler.FIELDS_UPDATED, "EMPLOYEE", emp.getUserId())
                .subject(emp.getUserId()).actor(actor.getId())
                .summary(emp.getFullName() + ": " + String.join(", ", diff.get(1).keySet()) + " changed")
                .before(diff.get(0)).after(diff.get(1)).redoable(true));
    }

    /** The same account-management check every edit gets (privilege ceiling, Account Owner protection). */
    @Transactional(readOnly = true)
    public void assertCanManageForRevert(User actor, UUID userId) {
        User target = userRepository.findById(userId).orElseThrow(() -> new java.util.NoSuchElementException("User not found"));
        assertCanManage(actor, target, "revert changes to");
    }

    /** Why these field values can't be put back now (same validation as an edit). */
    @Transactional(readOnly = true)
    public List<String> restoreFieldBlockers(UUID userId, Map<String, Object> target) {
        List<String> out = new ArrayList<>();
        User user = userRepository.findById(userId).orElseThrow(() -> new java.util.NoSuchElementException("User not found"));
        Employee emp = employeeRepository.findById(userId).orElseThrow(() -> new java.util.NoSuchElementException("Employee not found"));
        if (user.getDeletedAt() != null) out.add("The account has been deleted since.");
        if (target.containsKey("email")) {
            String email = com.nforce.onehr.service.revert.RevertStates.string(target.get("email"));
            if (email != null && !email.equalsIgnoreCase(user.getEmail()) && userRepository.existsByEmailAndDeletedAtIsNull(email.toLowerCase()))
                out.add("Another account now uses " + email + ".");
        }
        if (target.containsKey("businessUnitId")) {
            UUID id = com.nforce.onehr.service.revert.RevertStates.uuid(target.get("businessUnitId"));
            if (id != null && businessUnitRepository.findById(id).isEmpty()) out.add("The previous business unit no longer exists.");
        }
        Department dept = emp.getDepartment();
        if (target.containsKey("departmentId")) {
            UUID id = com.nforce.onehr.service.revert.RevertStates.uuid(target.get("departmentId"));
            dept = id == null ? null : departmentRepository.findById(id).orElse(null);
            if (id != null && dept == null) out.add("The previous department no longer exists.");
            else if (dept != null && !dept.isActive()) out.add("The previous department (" + dept.getName() + ") is inactive.");
        }
        Designation desig = emp.getDesignation();
        if (target.containsKey("designationId")) {
            UUID id = com.nforce.onehr.service.revert.RevertStates.uuid(target.get("designationId"));
            desig = id == null ? null : designationRepository.findById(id).orElse(null);
            if (id != null && desig == null) out.add("The previous designation no longer exists.");
            else if (desig != null && !desig.isActive()) out.add("The previous designation (" + desig.getTitle() + ") is inactive.");
        }
        if (dept != null && desig != null && desig.getDepartmentId() != null && !desig.getDepartmentId().equals(dept.getId()))
            out.add("'" + desig.getTitle() + "' is not a designation under the '" + dept.getName() + "' department.");
        if (target.containsKey("managerUserId")) {
            UUID manager = com.nforce.onehr.service.revert.RevertStates.uuid(target.get("managerUserId"));
            if (manager != null) {
                String problem = managerProblem(userId, manager);
                if (problem != null) out.add("The previous reporting manager can't be assigned again: " + problem);
            }
        }
        return out;
    }

    /** Null when {@code managerId} can be this employee's reporting manager now; otherwise why not. */
    @Transactional(readOnly = true)
    public String managerProblem(UUID employeeId, UUID managerId) {
        User manager = userRepository.findById(managerId).orElse(null);
        if (manager == null || manager.getDeletedAt() != null) return "that account no longer exists.";
        if (!manager.isActive()) return "that account is inactive.";
        try {
            requireEligibleReportingManager(managerId);
            validateNoCycle(employeeId, managerId);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        return null;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void restoreFieldsForRevert(UUID userId, Map<String, Object> target, User actor, String reason) {
        List<String> blockers = restoreFieldBlockers(userId, target);
        if (!blockers.isEmpty()) throw new IllegalStateException(String.join(" ", blockers));
        Employee emp = employeeRepository.findById(userId).orElseThrow();
        User user = emp.getUser();
        String before = auditSnapshot.toJson(userSnapshot(emp, user));
        for (Map.Entry<String, Object> f : target.entrySet()) {
            Object v = f.getValue();
            switch (f.getKey()) {
                case "fullName" -> emp.rename(com.nforce.onehr.service.revert.RevertStates.string(v));
                case "email" -> user.setEmail(v == null ? user.getEmail() : v.toString().toLowerCase().trim());
                case "employmentType" -> emp.setEmploymentType(com.nforce.onehr.service.revert.RevertStates.string(v));
                case "workMode" -> emp.setWorkMode(com.nforce.onehr.service.revert.RevertStates.string(v));
                case "businessUnitId" -> emp.setBusinessUnit(v == null ? null
                        : businessUnitRepository.findById(com.nforce.onehr.service.revert.RevertStates.uuid(v)).orElse(null));
                case "departmentId" -> emp.setDepartment(v == null ? null
                        : departmentRepository.findById(com.nforce.onehr.service.revert.RevertStates.uuid(v)).orElse(null));
                case "designationId" -> emp.setDesignation(v == null ? null
                        : designationRepository.findById(com.nforce.onehr.service.revert.RevertStates.uuid(v)).orElse(null));
                case "managerUserId" -> {
                    historyRepository.closeCurrentEntry(userId, LocalDateTime.now());
                    UUID manager = com.nforce.onehr.service.revert.RevertStates.uuid(v);
                    if (manager != null) historyRepository.save(EmployeeManagerHistory.builder()
                            .employeeUserId(userId).managerUserId(manager).changedBy(actor.getId()).build());
                }
                default -> { }
            }
        }
        user.setTokenVersion(user.getTokenVersion() + 1);
        user.setTokenVersionReason("PROFILE_UPDATED");
        userRepository.save(user);
        employeeRepository.save(emp);
        applicationEventPublisher.publishEvent(new com.nforce.onehr.service.assignment.EmployeeAttributesChangedEvent(userId));
        String after = auditSnapshot.toJson(userSnapshot(emp, user));
        AuditService.afterCommit(() -> auditService.log(actor.getId(), "USER_UPDATED", userId, before, after));
        forceLogoutAfterCommit(userId);
    }

    @Transactional(readOnly = true)
    public List<String> reactivateBlockers(UUID userId) {
        List<String> out = new ArrayList<>();
        User user = userRepository.findById(userId).orElseThrow(() -> new java.util.NoSuchElementException("User not found"));
        if (user.getDeletedAt() != null) out.add("The account has been deleted since.");
        if (employeeRepository.findExitedAt(userId) != null) out.add("The employee has been exit-processed; an exited employee can't be reactivated here.");
        return out;
    }

    /** What stops disabling the account again (redo of a deactivation or delete). */
    @Transactional(readOnly = true)
    public List<String> deactivateBlockers(UUID userId) {
        User target = userRepository.findById(userId).orElseThrow(() -> new java.util.NoSuchElementException("User not found"));
        boolean superAdmin = target.getRoles().stream().anyMatch(r -> "SUPER_ADMIN".equals(r.getCode()));
        if (superAdmin && target.isActive() && userRepository.findActiveSuperAdmins().stream().noneMatch(u -> !u.getId().equals(userId)))
            return List.of("This is the last active Super Admin.");
        try {
            governanceGuard.assertNotLastOwner(target, "deactivate");
        } catch (RuntimeException e) {
            return List.of(e.getMessage());
        }
        return List.of();
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void setActiveForRevert(UUID userId, boolean active, User actor, String reason) {
        User target = userRepository.findById(userId).orElseThrow();
        if (active) {
            List<String> blockers = reactivateBlockers(userId);
            if (!blockers.isEmpty()) throw new IllegalStateException(String.join(" ", blockers));
        } else {
            assertNotSelfOrLastActiveSuperAdmin(actor, target, "deactivate");
            governanceGuard.assertNotLastOwner(target, "deactivate");
        }
        boolean was = target.isActive();
        target.setActive(active);
        userRepository.save(target);
        if (!active) forceLogoutAfterCommit(userId);
        AuditService.afterCommit(() -> auditService.log(actor.getId(), active ? "USER_ACTIVATED" : "USER_DEACTIVATED", userId,
                auditSnapshot.toJson(Map.of("active", was)), auditSnapshot.toJson(Map.of("active", active, "reason", reason))));
    }

    @Transactional(readOnly = true)
    public List<String> undeleteBlockers(UUID userId) {
        List<String> out = new ArrayList<>();
        User user = userRepository.findById(userId).orElseThrow(() -> new java.util.NoSuchElementException("User not found"));
        if (user.getDeletedAt() == null) out.add("The account is not deleted.");
        else if (userRepository.existsByEmailAndDeletedAtIsNull(user.getEmail()))
            out.add("Another account now uses " + user.getEmail() + ", so this one can't be restored.");
        return out;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void undeleteForRevert(UUID userId, boolean active, UUID managerUserId, User actor, String reason) {
        List<String> blockers = undeleteBlockers(userId);
        if (!blockers.isEmpty()) throw new IllegalStateException(String.join(" ", blockers));
        User target = userRepository.findById(userId).orElseThrow();
        target.setDeletedAt(null);
        target.setActive(active);
        userRepository.save(target);
        boolean relinked = managerUserId != null && managerProblem(userId, managerUserId) == null;
        if (relinked) {
            historyRepository.save(EmployeeManagerHistory.builder()
                    .employeeUserId(userId).managerUserId(managerUserId).changedBy(actor.getId()).build());
        }
        AuditService.afterCommit(() -> auditService.log(actor.getId(), "USER_RESTORED", userId,
                auditSnapshot.toJson(Map.of("deleted", true)),
                auditSnapshot.toJson(Map.of("deleted", false, "active", active, "managerRelinked", relinked, "reason", reason))));
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void softDeleteForRevert(UUID userId, User actor, String reason) {
        User target = userRepository.findById(userId).orElseThrow();
        if (target.getDeletedAt() != null) throw new IllegalStateException("The account is already deleted.");
        softDelete(actor, target);
    }

    /**
     * Shared guard for setActiveStatus(active=false) and softDeleteUser — both end up disabling
     * `target`'s login, so both must block:
     *  - acting on your own account (would end the actor's own session mid-request), and
     *  - the last remaining active Super Admin (would leave nobody able to reactivate anyone).
     * `verb` is only used to phrase the error ("deactivate"/"delete").
     */
    private void assertNotSelfOrLastActiveSuperAdmin(User actor, User target, String verb) {
        if (target.getId().equals(actor.getId()))
            throw new IllegalArgumentException("You cannot " + verb + " your own account. Ask another Super Admin to do this.");
        boolean targetIsSuperAdmin = target.getRoles().stream().anyMatch(r -> "SUPER_ADMIN".equals(r.getCode()));
        if (targetIsSuperAdmin && target.isActive()) {
            boolean anotherActiveSuperAdminExists = userRepository.findActiveSuperAdmins().stream()
                    .anyMatch(u -> !u.getId().equals(target.getId()));
            if (!anotherActiveSuperAdminExists)
                throw new IllegalArgumentException("Cannot " + verb + " the last active Super Admin. Assign Super Admin to another user first.");
        }
    }

    /**
     * The guard every role-assignment path shares (createUser, updateUser's role field,
     * setUserRoles / Roles & Permissions membership). {@code target} is null when creating.
     *  - assigning roles needs user_roles:EDIT:ALL, on top of whichever endpoint got us here;
     *  - nobody changes their own roles (no self-escalation, no self-lockout) — same "ask another
     *    Super Admin" rule as self-deactivation;
     *  - only active, assignable roles can be newly added (placeholders like DELIVERY can't);
     *  - privilege ceiling: every permission of the roles held before OR after must already be
     *    within the actor's own coverage, so assigning can't grant more than the actor has and
     *    removing can't strip a more-privileged account;
     *  - the last active Super Admin can't lose that role (same rule as deactivate/delete).
     */
    private List<HighRiskConfirmationRequiredException.Item> validateRoleChange(User actor, User target, Set<Role> current,
                                                                               Set<Role> next, String reason, Boolean confirmHighRisk) {
        if (!effectivePermissionService.coverageOf(actor).contains(ASSIGN_ROLES_AUTHORITY))
            throw new AccessDeniedException("Missing " + ASSIGN_ROLES_AUTHORITY);
        if (target != null && target.getId().equals(actor.getId()))
            throw new IllegalArgumentException("You cannot change your own roles. Ask another administrator to do this.");
        governanceGuard.assertMayManageAccount(actor, target, "change the roles of");
        for (Role added : next) {
            if (current.contains(added)) continue;
            if (!added.isActive())
                throw new IllegalArgumentException("Role '" + added.getDisplayName() + "' is inactive and cannot be assigned.");
            if (added.isSystem() && !added.isPhase1())
                throw new IllegalArgumentException("Role '" + added.getDisplayName() + "' is not assignable.");
        }
        Set<Role> touched = new HashSet<>(current);
        touched.addAll(next);
        // Fenced permissions need an Account Owner delegation to assign or remove; a Super Admin role's own
        // fenced grants are never required (its reach into a fence is governed by the fence itself).
        try {
            effectivePermissionService.assertCanAdminister(actor, effectivePermissionService.administrationScope(touched),
                    "You can only assign or remove roles whose permissions you hold yourself.");
        } catch (GovernanceBoundaryException e) {
            governanceGuard.recordRejection(actor, target == null ? null : target.getId(), null, e);
            throw e;
        }
        if (target != null && target.isActive() && holdsSuperAdmin(current) && !holdsSuperAdmin(next)) {
            boolean anotherActiveSuperAdminExists = userRepository.findActiveSuperAdmins().stream()
                    .anyMatch(u -> !u.getId().equals(target.getId()));
            if (!anotherActiveSuperAdminExists)
                throw new IllegalArgumentException("Cannot remove Super Admin from the last active Super Admin. Assign Super Admin to another user first.");
        }
        // Last, so a change that is refused anyway never asks for confirmation first.
        return governanceGuard.requireConfirmation(
                GovernanceGuard.changed(effectivePermissionService.administrationScope(current), effectivePermissionService.administrationScope(next)),
                holdsSuperAdmin(current) != holdsSuperAdmin(next), confirmHighRisk, reason);
    }

    /**
     * Rejects acting on an account whose access exceeds the actor's own (e.g. a custom-role user
     * administrator resetting a Super Admin's password or editing their email). A Super Admin
     * always passes — their coverage is the superset (see EffectivePermissionService).
     */
    private void assertCanManage(User actor, User target, String verb) {
        governanceGuard.assertMayManageAccount(actor, target, verb);
        try {
            effectivePermissionService.assertCanAdminister(actor, effectivePermissionService.administrationScope(target.getRoles()),
                    "You can't manage this account: it has access beyond your own.");
        } catch (GovernanceBoundaryException e) {
            governanceGuard.recordRejection(actor, target.getId(), null, e);
            throw e;
        }
    }

    private static boolean holdsSuperAdmin(Collection<Role> roles) {
        return roles.stream().anyMatch(r -> "SUPER_ADMIN".equals(r.getCode()));
    }

    /** Manage Roles: the user's held roles plus their effective permissions and which role grants each. */
    @Transactional(readOnly = true)
    public RoleDtos.UserRolesResponse getUserRoles(UUID userId) {
        User user = userRepository.findById(userId).filter(u -> u.getDeletedAt() == null)
                .orElseThrow(() -> new NoSuchElementException("User not found"));
        List<RoleDtos.RoleRef> roles = user.getRoles().stream()
                .filter(r -> !"EMPLOYEE".equals(r.getCode()))
                .sorted(Comparator.comparing(Role::getDisplayName))
                // autoGranted is kept for API compatibility only: MANAGER is no longer granted automatically.
                .map(r -> new RoleDtos.RoleRef(r.getId(), r.getCode(), r.getDisplayName(), r.isSystem(), r.isActive(), false))
                .toList();
        List<RoleDtos.EffectiveGrant> effective = effectivePermissionService.effectiveGrantsWithSources(user.getRoles()).stream()
                .map(g -> new RoleDtos.EffectiveGrant(g.moduleCode(), g.moduleName(), g.action(), g.scope(), g.sources()))
                .toList();
        String fullName = employeeRepository.findById(userId).map(Employee::getFullName).orElse(user.getEmail());
        return new RoleDtos.UserRolesResponse(userId, fullName, user.getEmail(), roles, effective);
    }

    /**
     * Manage Roles: replaces the user's whole role set with {@code roleIds}. Nothing is ever restored
     * or added implicitly — no EMPLOYEE role, no Manager role — so a removed role stays removed. The
     * default Employee category is derived (see RoleCategorization), not stored. Like any other role change, it ends the user's sessions so their client
     * reloads the new nav/permissions (backend authorization is re-resolved per request anyway).
     */
    public RoleDtos.UserRolesResponse setUserRoles(UUID userId, Collection<Integer> roleIds, String actorEmail) {
        return setUserRoles(userId, roleIds, null, null, actorEmail);
    }

    /** {@code reason}/{@code confirmHighRisk}: required (else 428) when the change is high-risk — see validateRoleChange. */
    @Transactional
    public RoleDtos.UserRolesResponse setUserRoles(UUID userId, Collection<Integer> roleIds, String reason,
                                                   Boolean confirmHighRisk, String actorEmail) {
        User actor = requireActor(actorEmail);
        User target = userRepository.findById(userId).filter(u -> u.getDeletedAt() == null)
                .orElseThrow(() -> new NoSuchElementException("User not found"));
        Set<Role> next = new HashSet<>();
        for (Integer roleId : new LinkedHashSet<>(roleIds)) {
            next.add(roleRepository.findById(roleId)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown role: " + roleId)));
        }
        // EMPLOYEE is never assigned: it is the default category, not a role. A request that still
        // names it (an older client) is simply ignored, and a legacy EMPLOYEE row on the user is
        // not by itself a change.
        next.removeIf(r -> "EMPLOYEE".equals(r.getCode()));

        Set<Role> current = new HashSet<>(target.getRoles());
        if (withoutBaseline(next).equals(withoutBaseline(current))) return getUserRoles(userId);
        employeeRepository.findById(userId).ifPresent(UserManagementService::requireNotExited);
        List<HighRiskConfirmationRequiredException.Item> highRisk =
                validateRoleChange(actor, target, current, next, reason, confirmHighRisk);

        target.getRoles().clear();
        target.getRoles().addAll(next);
        target.setTokenVersion(target.getTokenVersion() + 1);
        target.setTokenVersionReason("PROFILE_UPDATED");
        userRepository.save(target);

        Map<String, Object> afterRoles = new LinkedHashMap<>(Map.of("roles", roleCodes(next)));
        if (reason != null && !reason.isBlank()) afterRoles.put("reason", reason.trim());
        if (!highRisk.isEmpty()) afterRoles.put("highRisk", true);
        auditService.log(actor.getId(), "ROLE_CHANGED", userId,
                auditSnapshot.toJson(Map.of("roles", roleCodes(current))),
                auditSnapshot.toJson(afterRoles));
        // Gaining or losing Super Admin is the single most sensitive access change: its own audit action so
        // it can be filtered and alerted on, alongside the generic ROLE_CHANGED above.
        if (holdsSuperAdmin(current) != holdsSuperAdmin(next)) {
            auditService.log(actor.getId(), "ROLE_SUPER_ADMIN_CHANGED", userId,
                    auditSnapshot.toJson(Map.of("roles", roleCodes(current))),
                    auditSnapshot.toJson(Map.of("roles", roleCodes(next))));
        }
        notificationService.send(target.getId(), "ACCOUNT", "Roles Updated",
                "Your roles have been updated by an administrator.", "/profile");
        governanceGuard.highRiskApplied(actor, userId, null,
                "Changed the roles of " + target.getEmail() + " to " + roleCodes(next), highRisk, reason);
        forceLogoutAfterCommit(target.getId());
        return getUserRoles(userId);
    }

    private static Set<Role> withoutBaseline(Collection<Role> roles) {
        return roles.stream().filter(r -> !"EMPLOYEE".equals(r.getCode())).collect(Collectors.toSet());
    }

    private static List<String> roleCodes(Collection<Role> roles) {
        return roles.stream().map(Role::getCode).sorted().toList();
    }

    /**
     * Rejects any manager assignment that would create a circular reporting chain.
     * Walks the proposed manager's ancestor chain; if it reaches employeeId at any point
     * the assignment would form a cycle and is rejected with a clear error.
     *
     * Walks one link at a time via findByEmployeeUserIdAndEffectiveToIsNull instead of loading
     * every currently-open manager-history row org-wide into memory (the previous approach) —
     * this call runs synchronously inside createUser/updateUser whenever a manager is assigned,
     * so its cost used to scale with total headcount on every single hire. It now scales with
     * the reporting chain's depth instead, which is what actually bounds a real org hierarchy.
     */
    private void validateNoCycle(UUID employeeId, UUID proposedManagerId) {
        if (proposedManagerId == null) return;
        if (proposedManagerId.equals(employeeId))
            throw new IllegalArgumentException("Cannot assign a user as their own manager.");

        UUID cur = proposedManagerId;
        Set<UUID> visited = new HashSet<>();
        while (cur != null) {
            if (!visited.add(cur)) break; // cycle already in data — stop traversal
            if (cur.equals(employeeId))
                throw new IllegalArgumentException(
                        "Cannot assign this manager: it would create a circular reporting chain. " +
                        "The proposed manager is already a direct or indirect report of this user.");
            cur = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(cur)
                    .map(EmployeeManagerHistory::getManagerUserId)
                    .orElse(null);
        }
    }

    /**
     * A reporting manager must hold an explicit organisational responsibility for a team — the
     * employees:VIEW:TEAM permission (Manager; HR Admin/Super Admin via ALL; or any custom role
     * granted it). A custom role that only administers Roles & Permissions does not qualify, and
     * being assigned as someone's manager never grants the permission itself.
     */
    private void requireEligibleReportingManager(UUID managerId) {
        User manager = userRepository.findById(managerId)
                .orElseThrow(() -> new IllegalArgumentException("Selected manager not found"));
        if (!effectivePermissionService.isEligibleReportingManager(manager)) {
            throw new IllegalArgumentException(
                    "This user can't be a reporting manager: none of their roles grants team responsibility "
                            + "(" + EffectivePermissionService.REPORTING_MANAGER_AUTHORITY + "). "
                            + "Assign them the Manager role, or grant that permission to a role they hold, first.");
        }
    }

    private EmployeeResponse.ManagerRef findCurrentManager(UUID employeeId) {
        return historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employeeId)
                .flatMap(h -> userRepository.findById(h.getManagerUserId()))
                .map(mgr -> {
                    String name = employeeRepository.findById(mgr.getId())
                            .map(Employee::getFullName).orElse(mgr.getEmail());
                    return EmployeeResponse.ManagerRef.builder()
                            .userId(mgr.getId().toString())
                            .fullName(name)
                            .email(mgr.getEmail())
                            .build();
                })
                .orElse(null);
    }

    private EmployeeResponse toResponse(Employee emp, EmployeeResponse.ManagerRef manager, User user, String tempPassword) {
        return toResponse(emp, manager, user, tempPassword, effectiveShiftOf(emp.getUserId(), currentBusinessDate()));
    }

    /**
     * @param effectiveShift the employee's CURRENTLY-effective Shift (see {@link #effectiveShiftOf})
     *                       — never {@code emp.getShift()}, a best-effort display cache only (see
     *                       that field's own Javadoc). Null for NO_SHIFT_ASSIGNED or an assignment
     *                       that hasn't taken effect yet, exactly as it should read to an admin.
     */
    private EmployeeResponse toResponse(Employee emp, EmployeeResponse.ManagerRef manager, User user, String tempPassword, Shift effectiveShift) {
        String role = RoleUtils.primaryRoleCode(user.getRoles(), "EMPLOYEE");
        return EmployeeResponse.builder()
                .userId(emp.getUserId())
                .employeeCode(emp.getEmployeeCode())
                .fullName(emp.getFullName())
                .email(user.getEmail())
                .role(role)
                .roleNames(user.getRoles().stream().map(Role::getDisplayName).filter(Objects::nonNull).sorted().toList())
                .categories(com.nforce.onehr.util.RoleCategorization.categoriesOf(user.getRoles()))
                .businessUnitId(emp.getBusinessUnit() != null ? emp.getBusinessUnit().getId().toString() : null)
                .businessUnitName(emp.getBusinessUnit() != null ? emp.getBusinessUnit().getName() : null)
                .departmentId(emp.getDepartment() != null ? emp.getDepartment().getId().toString() : null)
                .departmentName(emp.getDepartment() != null ? emp.getDepartment().getName() : null)
                .designationId(emp.getDesignation() != null ? emp.getDesignation().getId().toString() : null)
                .designationName(emp.getDesignation() != null ? emp.getDesignation().getTitle() : null)
                .locationId(emp.getLocation() != null ? emp.getLocation().getId().toString() : null)
                .locationName(emp.getLocation() != null ? emp.getLocation().getName() : null)
                .shiftId(effectiveShift != null ? effectiveShift.getId().toString() : null)
                .shiftName(effectiveShift != null ? effectiveShift.getName() : null)
                .employmentType(emp.getEmploymentType())
                .workMode(emp.getWorkMode())
                .joiningDate(emp.getJoiningDate())
                .active(user.isActive())
                .lockedUntil(user.isLoginLocked(Instant.now()) ? user.getLockedUntil() : null)
                .currentManager(manager)
                .tempPassword(tempPassword)
                .build();
    }

    /** The org-wide business "today" (see {@code AttendanceProperties.zone}'s own Javadoc), never the JVM default. */
    private LocalDate currentBusinessDate() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    /**
     * The employee's CURRENTLY-effective Shift, resolved the same authoritative way the attendance
     * engine and My Team (EmployeeAssignmentService#listTeamAssignments) do — never
     * {@code Employee.shift}, a best-effort display cache that assignShift (Bulk-Edit Team
     * Assignment/CSV import) does not keep in sync. Null for a no-shift employee or one whose
     * assignment isn't effective yet.
     */
    private Shift effectiveShiftOf(UUID employeeUserId, LocalDate asOf) {
        return employeeShiftAssignmentResolver.resolveIfPresent(employeeUserId, asOf)
                .map(EmployeeShiftAssignment::getShift)
                .orElse(null);
    }

    private static void requireNotExited(Employee emp) {
        if (emp.hasExited(LocalDate.now())) {
            throw new IllegalArgumentException(emp.getFullName() + " has exited the company, so their role can't be changed.");
        }
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    /** Null/blank-safe trim for the optional Step 1 fields — mirrors ProfileService's own trimming of these same columns. */
    private static String trimOrNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void forceLogoutAfterCommit(UUID userId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    forceLogoutBroadcaster.forceLogout(userId);
                }
            });
            return;
        }
        forceLogoutBroadcaster.forceLogout(userId);
    }
}
