package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.BirthdayEntryDto;
import com.nforce.onehr.dto.CreateEmployeeRequest;
import com.nforce.onehr.dto.DirectoryEntryDto;
import com.nforce.onehr.dto.EmployeeResponse;
import com.nforce.onehr.dto.ManagerDashboardDto;
import com.nforce.onehr.dto.UpdateEmployeeRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.util.RoleUtils;
import com.nforce.onehr.util.TemporaryPassword;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class EmployeeService {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final EffectivePermissionService effectivePermissionService;
    private final BusinessUnitRepository businessUnitRepository;
    private final DepartmentRepository departmentRepository;
    private final DesignationRepository designationRepository;
    private final LocationRepository locationRepository;
    private final ShiftRepository shiftRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final EmailService emailService;
    private final LeaveService leaveService;
    private final ProbationService probationService;
    private final EmployeeCodeGenerator employeeCodeGenerator;
    // Only for createEmployee's initial EmployeeShiftAssignment (effective the admin's own chosen
    // Effective From date, when a Shift is explicitly chosen at creation) — mirrors
    // UserManagementService#createUser's identical use. Added last so every existing
    // explicit-constructor test only needs to append one argument.
    private final EmployeeShiftAssignmentRepository employeeShiftAssignmentRepository;
    // Only for the "Effective From cannot be in the past" check below — the org-wide business-day
    // clock (see AttendanceProperties.zone's own Javadoc), never the JVM default (UTC on Railway).
    private final AttendanceProperties attendanceProperties;
    private final org.springframework.context.ApplicationEventPublisher applicationEventPublisher; // PN-04
    private final com.nforce.onehr.service.revert.RevertJournal revertJournal;
    private final NotificationService notificationService;


    /**
     * HR Admin + Super Admin. The new account is a plain employee: no role is assigned, whoever the caller is.
     */
    @Transactional
    public EmployeeResponse createEmployee(CreateEmployeeRequest req, String actorEmail) {
        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));

        if (userRepository.existsByEmailAndDeletedAtIsNull(req.getEmail().toLowerCase().trim())) {
            throw new IllegalArgumentException("A user with this email already exists");
        }

        // Validated up front (before the employee code sequence is consumed or anything is saved):
        // a reporting manager must hold explicit team responsibility. Assigning one only records the
        // reporting line below — it never grants or changes any role or permission.
        if (req.getManagerId() != null) {
            User manager = userRepository.findById(req.getManagerId())
                    .orElseThrow(() -> new IllegalArgumentException("Selected manager not found"));
            if (!effectivePermissionService.isEligibleReportingManager(manager)) {
                throw new IllegalArgumentException(
                        "This user can't be a reporting manager: none of their roles grants team responsibility "
                                + "(" + EffectivePermissionService.REPORTING_MANAGER_AUTHORITY + "). "
                                + "Assign them the Manager role, or grant that permission to a role they hold, first.");
            }
        }

        String tempPassword = TemporaryPassword.generate();

        // A new employee gets NO role row: baseline employee access is not a role grant, and the
        // default "Employee" category is derived (see RoleCategorization). Anything beyond baseline
        // is assigned explicitly through Roles & Permissions.
        User newUser = User.builder()
                .email(req.getEmail().toLowerCase().trim())
                .passwordHash(passwordEncoder.encode(tempPassword))
                .mustChangePassword(true)
                .active(true)
                .roles(new HashSet<>())
                .build();
        newUser = userRepository.save(newUser);

        String code = employeeCodeGenerator.claim(req.getEmployeeCode());

        Employee emp = Employee.builder()
                .user(newUser)
                .employeeCode(code)
                .fullName(req.getFullName().trim())
                .employmentType(req.getEmploymentType() != null ? req.getEmploymentType() : "FULL_TIME")
                .workMode(req.getWorkMode() != null ? req.getWorkMode() : "ONSITE")
                .joiningDate(req.getJoiningDate())
                .createdBy(actor.getId())
                .build();

        if (req.getBusinessUnitId() != null)
            emp.setBusinessUnit(businessUnitRepository.findById(req.getBusinessUnitId()).orElse(null));
        // A brand-new employee has no legitimate pre-existing assignment to preserve, so this is
        // unconditional (unlike updateEmployee's version below, which only rejects an actual
        // change to a currently-inactive record) — mirrors UserManagementService.createUser's
        // identical Department/Designation/Location/Shift checks.
        if (req.getDepartmentId() != null) {
            Department dept = departmentRepository.findById(req.getDepartmentId()).orElse(null);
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
        // No shiftId in the request at all — same valid, permanent shift-less state
        // UserManagementService#createUser leaves an employee in when its own shiftId is omitted:
        // Shift-dependent interpretation (lateness, scheduled hours) is simply skipped until HR/a
        // Manager assigns one via the Bulk-Edit Team Assignment flow (see
        // EmployeeAssignmentService#bulkUpdateShift) — never fabricated onto the organization's
        // Default Shift just to satisfy a schema invariant that no longer exists (employees.shift_id
        // is nullable — see V178). Check-In/Check-Out still work and attendance is still recorded
        // for a shift-less employee — see AttendanceInterpretationService's NO_SHIFT_ASSIGNED
        // handling. A bogus/stale shift id must never silently leave the employee on an unintended
        // Shift — mirrors UserManagementService#createUser's identical validation.
        Shift selectedShift = null;
        if (req.getShiftId() != null) {
            Shift shift = shiftRepository.findById(req.getShiftId())
                    .orElseThrow(() -> new IllegalArgumentException("Shift not found"));
            if (!shift.isActive())
                throw new IllegalArgumentException("This shift is inactive and cannot be assigned. Choose an active shift.");
            // The admin's own explicit Effective From choice is the ONLY source of this date —
            // required whenever a Shift is picked, never silently defaulted to an "immediately
            // active" assignment the business rule requires an explicit date for. Today and any
            // future date are valid, a past date is rejected — mirrors
            // UserManagementService#createUser/EmployeeAssignmentService#bulkUpdateShift's
            // identical rule. Deliberately NOT derived from joiningDate or "next working day" (the
            // previous, incorrect rule this replaces). Validated before any mutation below.
            if (req.getEffectiveFrom() == null
                    || req.getEffectiveFrom().isBefore(LocalDate.now(ZoneId.of(attendanceProperties.getZone())))) {
                throw new IllegalArgumentException("Effective From is required and cannot be in the past");
            }
            // D2: scheduling starts on the LATER of employment start date and the Shift's own
            // effective date — an effectiveFrom earlier than the employee's own joiningDate would
            // otherwise let EmployeeShiftAssignmentResolver treat this Shift as already governing
            // dates before employment even began. Mirrors UserManagementService#createUser's
            // identical check.
            if (emp.getJoiningDate() != null && req.getEffectiveFrom().isBefore(emp.getJoiningDate())) {
                throw new IllegalArgumentException(
                        "Effective From cannot be before this employee's joining date (" + emp.getJoiningDate() + ")");
            }
            // Employee.shift is only a display/roster cache (see its own Javadoc) — set here for
            // that purpose only; the EmployeeShiftAssignment row below is the sole authoritative
            // source EmployeeShiftAssignmentResolver reads.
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
            EmployeeManagerHistory history = EmployeeManagerHistory.builder()
                    .employeeUserId(newUser.getId())
                    .managerUserId(req.getManagerId())
                    .changedBy(actor.getId())
                    .build();
            historyRepository.save(history);
        }

        auditService.log(actor.getId(), "EMPLOYEE_CREATED", newUser.getId());
        emailService.sendInviteEmail(newUser.getEmail(), req.getFullName().trim(), tempPassword);
        return toResponse(emp, findCurrentManager(newUser.getId()), newUser, tempPassword);
    }

    /**
     * Read-only preview of the Employee ID the Add Employee/User form should display. Does not
     * consume the underlying sequence — see {@link EmployeeCodeGenerator#preview()}.
     */
    @Transactional(readOnly = true)
    public String previewNextEmployeeCode() {
        return employeeCodeGenerator.preview();
    }

    /**
     * HR Admin + Super Admin. Returns EVERY employee — administrators and managers included. This is
     * the Employee Master, not a role list: whether someone also holds an admin or custom role (or
     * any EMPLOYEE role row) has no bearing on appearing here. Role-based grouping lives in
     * {@link com.nforce.onehr.util.RoleCategorization}.
     */
    @Transactional(readOnly = true)
    public List<EmployeeResponse> listEmployees() {
        List<Employee> staff = employeeRepository.findAllWithDetails();
        Map<UUID, EmployeeResponse.ManagerRef> managersByEmployeeId =
                findCurrentManagersBulk(staff.stream().map(Employee::getUserId).toList());
        return staff.stream()
                .map(e -> toResponse(e, managersByEmployeeId.get(e.getUserId()), e.getUser(), null))
                .collect(Collectors.toList());
    }

    /** As {@link #listEmployees()}, limited to {@code userIds} (callers resolve the ids from the actor's scope first). */
    @Transactional(readOnly = true)
    public List<EmployeeResponse> listEmployees(java.util.Collection<UUID> userIds) {
        if (userIds.isEmpty()) return List.of();
        List<Employee> staff = employeeRepository.findAllById(userIds).stream()
                .filter(e -> e.getUser() == null || e.getUser().getDeletedAt() == null).toList();
        Map<UUID, EmployeeResponse.ManagerRef> managers =
                findCurrentManagersBulk(staff.stream().map(Employee::getUserId).toList());
        return staff.stream().map(e -> toResponse(e, managers.get(e.getUserId()), e.getUser(), null))
                .collect(Collectors.toList());
    }

    /**
     * HR Admin + Super Admin. Server-side searched/paginated EMPLOYEE-role staff who don't yet
     * have an onboarding checklist — backs OnboardingService#eligibleEmployeesPaged (the
     * Onboarding page's Pending tab, ONEHR-488/489). Kept here rather than in OnboardingService
     * since it's fundamentally an Employee query + the same Employee->EmployeeResponse mapping
     * listEmployees above already owns.
     */
    @Transactional(readOnly = true)
    public Page<EmployeeResponse> listEligibleForOnboarding(String search, Pageable pageable) {
        Page<Employee> page = employeeRepository.findEligibleForOnboarding(searchPattern(search), pageable);
        Map<UUID, EmployeeResponse.ManagerRef> managersByEmployeeId =
                findCurrentManagersBulk(page.getContent().stream().map(Employee::getUserId).toList());
        return page.map(e -> toResponse(e, managersByEmployeeId.get(e.getUserId()), e.getUser(), null));
    }

    /**
     * "%term%", lowercased, or "%" (matches every row) — never null. findEligibleForOnboarding's
     * LIKE parameter must always bind a concrete String: see OnboardingChecklistRepository
     * #searchByStatus's comment for why a null "IS NULL" parameter breaks under Postgres once
     * the query is promoted to a server-side prepared statement.
     */
    private static String searchPattern(String search) {
        return (search == null || search.isBlank()) ? "%" : "%" + search.trim().toLowerCase() + "%";
    }

    /**
     * HR Admin + Super Admin. Updates only dept/designation/location/employmentType/fullName.
     * Manager and role changes are deliberately not handled here — use UserManagementService.
     */
    @Transactional
    public EmployeeResponse updateEmployee(UUID userId, UpdateEmployeeRequest req, String actorEmail) {
        Employee emp = employeeRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("Employee not found"));
        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));

        // Department/designation/employment type imply active employment — for a deactivated
        // employee these are blocked behind an explicit confirmation (name, location and other
        // offboarding-correction fields stay editable unconditionally). The server is the real
        // boundary here, not just the edit form's disabled inputs.
        if (!emp.getUser().isActive() && !req.isConfirmInactiveEdit() && changesGatedEmployeeFields(emp, req)) {
            throw new IllegalArgumentException(
                    "This employee is inactive. Confirm the change to update Department, Designation, or Employment Type for an inactive employee.");
        }

        String before = auditSnapshot.toJson(employeeSnapshot(emp));
        UUID managerId = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(userId)
                .map(EmployeeManagerHistory::getManagerUserId).orElse(null);
        Map<String, Object> revertBefore = com.nforce.onehr.service.revert.EmployeeRevertHandler.fields(emp, emp.getUser(), managerId);
        // The manager cannot be changed here, so the notice needs no name for it.
        var noticeBefore = ProfileChangeNotice.snapshot(emp, emp.getUser(), managerId, () -> null);

        if (req.getFullName() != null && !req.getFullName().isBlank() && !req.getFullName().trim().equals(emp.getFullName()))
            emp.rename(req.getFullName());
        if (req.getEmploymentType() != null && !req.getEmploymentType().isBlank())
            emp.setEmploymentType(req.getEmploymentType());
        if (req.getWorkMode() != null && !req.getWorkMode().isBlank())
            emp.setWorkMode(req.getWorkMode());
        if (req.isClearBusinessUnit())
            emp.setBusinessUnit(null);
        else if (req.getBusinessUnitId() != null)
            emp.setBusinessUnit(businessUnitRepository.findById(req.getBusinessUnitId()).orElse(null));
        // Only a genuine CHANGE of department/designation/location is checked against the
        // active/inactive rule — an employee already sitting on a since-deactivated master row
        // (active when originally assigned) must stay saveable for unrelated edits (name,
        // employment type, a different field entirely) without being forced off it. Resubmitting
        // the SAME id already on the employee is therefore never rejected, no matter its current
        // active state; only a request that actually moves onto a *different* inactive record is
        // — mirrors UserManagementService.updateUser's identical Department/Designation/Location/
        // Shift checks.
        if (req.getDepartmentId() != null) {
            Department newDepartment = departmentRepository.findById(req.getDepartmentId()).orElse(null);
            UUID currentDepartmentId = emp.getDepartment() != null ? emp.getDepartment().getId() : null;
            UUID newDepartmentId = newDepartment != null ? newDepartment.getId() : null;
            if (!Objects.equals(currentDepartmentId, newDepartmentId)) {
                if (newDepartment != null && !newDepartment.isActive())
                    throw new IllegalArgumentException("This department is inactive and cannot be assigned. Choose an active department.");
                emp.setDepartment(newDepartment);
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
            }
        }
        requireDesignationMatchesDepartment(emp);
        if (req.getLocationId() != null) {
            // TEMPORARY (ONEHR-336 follow-up): see UserManagementService#updateUser's identical
            // guard — Location reassignment via Employee update is disabled for now, pending a
            // proper reassignment flow that correctly effective-dates attendance-relevant history
            // instead of silently changing an employee's current config out from under in-flight/
            // historical Attendance. Only a genuine CHANGE is rejected — resubmitting the SAME
            // location already on the employee is unaffected. Employee CREATION (createEmployee
            // above) is unaffected.
            UUID currentLocationId = emp.getLocation() != null ? emp.getLocation().getId() : null;
            if (!Objects.equals(currentLocationId, req.getLocationId())) {
                throw new IllegalArgumentException(
                        "Location changes are currently unavailable when updating an employee. Contact an administrator.");
            }
        }

        emp = employeeRepository.save(emp);
        applicationEventPublisher.publishEvent(new com.nforce.onehr.service.assignment.EmployeeAttributesChangedEvent(emp.getUserId())); // PN-04
        String after = auditSnapshot.toJson(employeeSnapshot(emp));
        auditService.log(actor.getId(), "EMPLOYEE_UPDATED", userId, before, after);
        // HR Revert (employees:REVERT): the fields this edit actually changed, with their prior values.
        List<Map<String, Object>> diff = com.nforce.onehr.service.revert.EmployeeRevertHandler.changed(revertBefore,
                com.nforce.onehr.service.revert.EmployeeRevertHandler.fields(emp, emp.getUser(), managerId));
        if (!diff.get(0).isEmpty()) {
            revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("employees",
                            com.nforce.onehr.service.revert.EmployeeRevertHandler.FIELDS_UPDATED, "EMPLOYEE", userId)
                    .subject(userId).actor(actor.getId())
                    .summary(emp.getFullName() + ": " + String.join(", ", diff.get(1).keySet()) + " changed")
                    .before(diff.get(0)).after(diff.get(1)).redoable(true));
        }
        ProfileChangeNotice.send(notificationService, actor.getId(), userId, noticeBefore,
                ProfileChangeNotice.snapshot(emp, emp.getUser(), managerId, () -> null));
        return toResponse(emp, findCurrentManager(userId), emp.getUser(), null);
    }

    /** True if the request would actually change one of the fields gated behind confirmInactiveEdit. */
    private boolean changesGatedEmployeeFields(Employee emp, UpdateEmployeeRequest req) {
        UUID currentDepartmentId = emp.getDepartment() != null ? emp.getDepartment().getId() : null;
        UUID currentDesignationId = emp.getDesignation() != null ? emp.getDesignation().getId() : null;
        return (req.getDepartmentId() != null && !Objects.equals(req.getDepartmentId(), currentDepartmentId))
                || (req.getDesignationId() != null && !Objects.equals(req.getDesignationId(), currentDesignationId))
                || (req.getEmploymentType() != null && !req.getEmploymentType().isBlank()
                        && !Objects.equals(emp.getEmploymentType(), req.getEmploymentType()));
    }

    /**
     * Department/designation/location are captured by name/title, not id — the audit detail
     * popup shows these snapshots verbatim, and a raw UUID means nothing to a reader. Naming it
     * at the time of the edit (rather than resolving the id at read time) also means the audit
     * trail keeps showing what it actually was even if that department/designation/location is
     * later renamed or deleted.
     */
    private Map<String, Object> employeeSnapshot(Employee emp) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("fullName", emp.getFullName());
        snapshot.put("employmentType", emp.getEmploymentType());
        snapshot.put("workMode", emp.getWorkMode());
        snapshot.put("businessUnit", emp.getBusinessUnit() != null ? emp.getBusinessUnit().getName() : null);
        snapshot.put("department", emp.getDepartment() != null ? emp.getDepartment().getName() : null);
        snapshot.put("designation", emp.getDesignation() != null ? emp.getDesignation().getTitle() : null);
        snapshot.put("location", emp.getLocation() != null ? emp.getLocation().getName() : null);
        return snapshot;
    }

    /**
     * Rejects an inactive Location, or one with no valid IANA timezone, before it's assigned to
     * an employee — Location is the ONLY source of an employee's effective attendance timezone
     * (see Employee's own class Javadoc / AttendanceRulesService#resolveEmployeeZoneId), so a
     * Location that can't resolve to a real zone must never be assignable in the first place.
     * Should be unreachable for a location created through OrgService (its create/update always
     * validates the timezone against a fixed supported set — see OrgService#SUPPORTED_TIMEZONES),
     * but this is the hard backstop this feature explicitly requires.
     */
    // Designations are department-scoped (see V202) — a designation whose own departmentId
    // disagrees with the employee's resolved department is an invalid combination (e.g. "QA
    // Engineer III" under Finance). A designation with no departmentId at all predates V202 and
    // isn't yet scoped to any one department, so it's allowed under any department until re-saved.
    // Mirrors UserManagementService's identical check.
    private void requireDesignationMatchesDepartment(Employee emp) {
        Department dept = emp.getDepartment();
        Designation desig = emp.getDesignation();
        if (dept != null && desig != null && desig.getDepartmentId() != null
                && !desig.getDepartmentId().equals(dept.getId())) {
            throw new IllegalArgumentException(
                    "'" + desig.getTitle() + "' is not a designation under the '" + dept.getName() + "' department.");
        }
    }

    private void validateAssignableLocation(Location location) {
        if (!location.isActive()) {
            throw new IllegalArgumentException("This location is inactive and cannot be assigned. Choose an active location.");
        }
        String timezone = location.getTimezone();
        boolean validTimezone = timezone != null && !timezone.isBlank();
        if (validTimezone) {
            try {
                ZoneId.of(timezone);
            } catch (DateTimeException e) {
                validTimezone = false;
            }
        }
        if (!validTimezone) {
            throw new IllegalArgumentException(
                    "This location has no valid timezone configured and cannot be assigned. Contact an administrator.");
        }
    }

    /**
     * Returns users eligible to be selected as reporting managers: those whose active roles grant
     * team responsibility ({@link EffectivePermissionService#REPORTING_MANAGER_AUTHORITY}) — Manager,
     * HR Admin, Super Admin, or any custom role granted it. A custom role without it (e.g. one that
     * only administers Roles & Permissions) never qualifies. The returned {@code role} is the
     * candidate's hierarchy tier: their built-in admin role, or MANAGER for a custom-role team lead.
     */
    @Transactional(readOnly = true)
    public List<EmployeeResponse> listPotentialManagers() {
        // Deactivated (active=false, deletedAt still null — "deactivate, never delete" per
        // User's own column comment) is deliberately NOT excluded here: an employee who already
        // reports to a since-deactivated manager needs that manager to still appear (the frontend
        // renders it disabled/non-selectable via the `active` flag on this response) so the
        // existing assignment stays visible and explicable instead of silently vanishing from the
        // list. Only a genuinely deleted user (deletedAt set — UserManagementService's delete path
        // always sets both deletedAt and active=false together) is excluded outright, since that
        // account no longer exists as a real reporting-line candidate at all.
        List<User> eligible = userRepository.findAllWithRoles().stream()
                .filter(u -> u.getDeletedAt() == null && effectivePermissionService.isEligibleReportingManager(u))
                .toList();
        if (eligible.isEmpty()) {
            return List.of();
        }
        // One batch lookup for full names instead of an employeeRepository.findById per user.
        Set<UUID> ids = eligible.stream().map(User::getId).collect(Collectors.toSet());
        Map<UUID, String> namesByUserId = employeeRepository.findNamesByUserIds(ids).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> (String) row[1]));
        // ONEHR bug report: a User row with an eligible role and no Employee row (e.g. a signup
        // that never completed onboarding, or a manually-created auth-only test account) used to
        // fall back to showing up here under its raw email — appearing as a selectable Reporting
        // Manager even though it doesn't exist anywhere else in the app (not in
        // UserManagementService.listUsers, which is driven by employeeRepository.findAllWithDetails,
        // not the users table — so these accounts were literally invisible everywhere except this
        // one dropdown, with no way to find or deactivate them through normal UI). A user with no
        // real Employee profile isn't a legitimate reporting-line candidate, so exclude anyone not
        // present in namesByUserId (i.e. without an actual Employee row) instead of falling back to
        // their email.
        return eligible.stream()
                .filter(u -> namesByUserId.containsKey(u.getId()))
                .map(u -> EmployeeResponse.builder()
                        .userId(u.getId())
                        .email(u.getEmail())
                        .fullName(namesByUserId.getOrDefault(u.getId(), u.getEmail()))
                        .role(managerTier(u))
                        .canApproveRequests(effectivePermissionService.hasAuthority(u, "leave:APPROVE:TEAM"))
                        .active(u.isActive())
                        .build())
                .collect(Collectors.toList());
    }

    private static final Set<String> MANAGER_TIER_ROLES = Set.of("MANAGER", "HR_ADMIN", "SUPER_ADMIN");

    /** Hierarchy tier of a reporting-manager candidate: a built-in admin role as-is, else MANAGER (custom-role team lead). */
    private static String managerTier(User u) {
        String primary = RoleUtils.primaryRoleCode(u.getRoles(), "");
        return MANAGER_TIER_ROLES.contains(primary) ? primary : "MANAGER";
    }

    /**
     * All authenticated users — work-info only, no personal fields.
     */
    @Transactional(readOnly = true)
    public List<DirectoryEntryDto> listDirectory() {
        List<Employee> emps = employeeRepository.findAllWithDetails();
        Map<UUID, EmployeeResponse.ManagerRef> managersByEmployeeId =
                findCurrentManagersBulk(emps.stream().map(Employee::getUserId).toList());
        return emps.stream()
                .map(e -> {
                    var mgr = managersByEmployeeId.get(e.getUserId());
                    return DirectoryEntryDto.builder()
                            .userId(e.getUserId().toString())
                            .employeeCode(e.getEmployeeCode())
                            .fullName(e.getFullName())
                            .email(e.getUser().getEmail())
                            .departmentName(e.getDepartment() != null ? e.getDepartment().getName() : null)
                            .designationName(e.getDesignation() != null ? e.getDesignation().getTitle() : null)
                            .locationName(e.getLocation() != null ? e.getLocation().getName() : null)
                            .workMode(e.getWorkMode())
                            .employmentType(e.getEmploymentType())
                            .active(e.getUser().isActive())
                            .managerName(mgr != null ? mgr.getFullName() : null)
                            .managerEmail(mgr != null ? mgr.getEmail() : null)
                            .build();
                })
                .collect(Collectors.toList());
    }

    /**
     * Org-wide birthdays today or in the next 7 days — same "all authenticated users, work-info
     * only" visibility tier as {@link #listDirectory}. Excludes employees with no {@code
     * dateOfBirth} on file, deactivated users, and anyone already past their {@code
     * lastWorkingDay} — mirrors {@code ExceptionService#isPastEmploymentTermination}'s reasoning
     * for preferring lastWorkingDay over {@code User#active} alone: active=false covers other
     * deactivation reasons too, but a set lastWorkingDay in the past is an unambiguous "no longer
     * employed" signal. Birth year is never read past {@code getMonthValue}/{@code
     * getDayOfMonth()} — {@link BirthdayEntryDto} has no field for it.
     */
    @Transactional(readOnly = true)
    public List<BirthdayEntryDto> listUpcomingBirthdays() {
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        return employeeRepository.findAllWithDetails().stream()
                .filter(e -> e.getDateOfBirth() != null)
                .filter(e -> e.getUser() != null && e.getUser().isActive())
                .filter(e -> e.getLastWorkingDay() == null || !today.isAfter(e.getLastWorkingDay()))
                .map(e -> toBirthdayEntry(e, today))
                .filter(entry -> entry.getDaysUntil() <= 7)
                .sorted(Comparator.comparingInt(BirthdayEntryDto::getDaysUntil)
                        .thenComparing(BirthdayEntryDto::getFullName))
                .collect(Collectors.toList());
    }

    /**
     * Whether {@code userId}'s birthday falls on today (org-wide zone) — reuses this class's own
     * leap-day-aware {@link #nextBirthdayOccurrence} rather than duplicating that math. Used by
     * {@code BirthdayWishService} to keep "send a wish" restricted to someone's actual birthday;
     * false (not an exception) for anyone with no {@code dateOfBirth} on file or no Employee row,
     * matching {@link #listUpcomingBirthdays}'s own "just exclude them" handling of that case.
     */
    @Transactional(readOnly = true)
    public boolean isBirthdayToday(UUID userId) {
        LocalDate today = LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
        return employeeRepository.findById(userId)
                .map(Employee::getDateOfBirth)
                .map(dob -> nextBirthdayOccurrence(dob.getMonthValue(), dob.getDayOfMonth(), today).equals(today))
                .orElse(false);
    }

    private BirthdayEntryDto toBirthdayEntry(Employee e, LocalDate today) {
        LocalDate dob = e.getDateOfBirth();
        int month = dob.getMonthValue();
        int day = dob.getDayOfMonth();
        LocalDate next = nextBirthdayOccurrence(month, day, today);
        int daysUntil = (int) ChronoUnit.DAYS.between(today, next);
        return BirthdayEntryDto.builder()
                .userId(e.getUserId().toString())
                .fullName(e.getFullName())
                .departmentName(e.getDepartment() != null ? e.getDepartment().getName() : null)
                .designationName(e.getDesignation() != null ? e.getDesignation().getTitle() : null)
                .birthdayMonth(month)
                .birthdayDay(day)
                .daysUntil(daysUntil)
                .today(daysUntil == 0)
                .build();
    }

    /**
     * Next calendar occurrence of month/day on or after today — this year unless that date has
     * already passed, in which case next year. A Feb 29 birthday lands on Feb 28 in a non-leap
     * target year (via {@link #clampedDate}) rather than being skipped, mirroring
     * frontend/src/lib/workAnniversary.ts's own leap-day handling for the same reason.
     */
    private LocalDate nextBirthdayOccurrence(int month, int day, LocalDate today) {
        LocalDate candidate = clampedDate(today.getYear(), month, day);
        return candidate.isBefore(today) ? clampedDate(today.getYear() + 1, month, day) : candidate;
    }

    private LocalDate clampedDate(int year, int month, int day) {
        int lastDayOfMonth = YearMonth.of(year, month).lengthOfMonth();
        return LocalDate.of(year, month, Math.min(day, lastDayOfMonth));
    }

    /**
     * Returns direct reports for the given manager email.
     */
    @Transactional(readOnly = true)
    public ManagerDashboardDto getManagerDashboard(String managerEmail) {
        User manager = userRepository.findByEmail(managerEmail)
                .orElseThrow(() -> new IllegalStateException("User not found"));

        List<EmployeeManagerHistory> directReportRels = historyRepository
                .findByManagerUserIdAndEffectiveToIsNull(manager.getId());

        // Trailing 12 calendar months (including the current one), matching the dashboard
        // chart's own bucketing window. Every history row in that window counts as its own
        // join event, even if that employee has since been reassigned away from this manager —
        // "who joined the team when" should survive a later reassignment/removal.
        LocalDateTime since = LocalDate.now().withDayOfMonth(1).minusMonths(11).atStartOfDay();
        List<EmployeeManagerHistory> teamJoinerRels = historyRepository
                .findByManagerUserIdAndEffectiveFromGreaterThanEqual(manager.getId(), since);

        // Both lists' employees are fetched once, in a single batch query (with their user/
        // designation/department associations already joined), instead of one findById
        // (plus per-association lazy loads) per row across the two loops below.
        Set<UUID> employeeIds = new LinkedHashSet<>();
        directReportRels.forEach(rel -> employeeIds.add(rel.getEmployeeUserId()));
        teamJoinerRels.forEach(rel -> employeeIds.add(rel.getEmployeeUserId()));
        Map<UUID, Employee> employeesById = employeeRepository
                .findAllByIdWithUserDetails(employeeIds)
                .stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e));

        List<ManagerDashboardDto.DirectReport> reports = directReportRels
                .stream()
                .map(rel -> employeesById.get(rel.getEmployeeUserId()))
                .filter(Objects::nonNull)
                .map(emp -> ManagerDashboardDto.DirectReport.builder()
                        .userId(emp.getUserId().toString())
                        .employeeCode(emp.getEmployeeCode())
                        .fullName(emp.getFullName())
                        .designationName(emp.getDesignation() != null ? emp.getDesignation().getTitle() : null)
                        .departmentName(emp.getDepartment() != null ? emp.getDepartment().getName() : null)
                        .active(emp.getUser().isActive())
                        .joiningDate(emp.getJoiningDate() != null ? emp.getJoiningDate().toString() : null)
                        .build())
                .collect(Collectors.toList());

        List<ManagerDashboardDto.TeamJoiner> teamJoiners = teamJoinerRels
                .stream()
                .map(rel -> {
                    Employee emp = employeesById.get(rel.getEmployeeUserId());
                    if (emp == null) {
                        return null;
                    }
                    return ManagerDashboardDto.TeamJoiner.builder()
                            .userId(emp.getUserId().toString())
                            .employeeCode(emp.getEmployeeCode())
                            .fullName(emp.getFullName())
                            .designationName(emp.getDesignation() != null ? emp.getDesignation().getTitle() : null)
                            .departmentName(emp.getDepartment() != null ? emp.getDepartment().getName() : null)
                            .active(emp.getUser().isActive())
                            .joinedTeamOn(rel.getEffectiveFrom().toLocalDate().toString())
                            .build();
                })
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        return ManagerDashboardDto.builder()
                .directReportCount(reports.size())
                .directReports(reports)
                .teamJoiners(teamJoiners)
                .build();
    }

    /**
     * HR dashboard — organization-wide equivalent of {@link #getManagerDashboard}. "Team" for HR
     * means every user in the org (any role), so this reuses the same {@link ManagerDashboardDto}
     * shape but sources it from {@link #listDirectory} data instead of a manager's direct reports,
     * and keys the joiners chart off {@code Employee.joiningDate} (org joining date) rather than
     * an {@link EmployeeManagerHistory} team-join event — HR's "team" has no such event.
     */
    @Transactional(readOnly = true)
    public ManagerDashboardDto getOrgDashboard() {
        List<Employee> all = employeeRepository.findAllWithDetails();

        List<ManagerDashboardDto.DirectReport> reports = all.stream()
                .map(emp -> ManagerDashboardDto.DirectReport.builder()
                        .userId(emp.getUserId().toString())
                        .employeeCode(emp.getEmployeeCode())
                        .fullName(emp.getFullName())
                        .designationName(emp.getDesignation() != null ? emp.getDesignation().getTitle() : null)
                        .departmentName(emp.getDepartment() != null ? emp.getDepartment().getName() : null)
                        .active(emp.getUser().isActive())
                        .joiningDate(emp.getJoiningDate() != null ? emp.getJoiningDate().toString() : null)
                        .roleCode(RoleUtils.primaryRoleCode(emp.getUser().getRoles(), "EMPLOYEE"))
                        .build())
                .collect(Collectors.toList());

        // Trailing 12 calendar months (including the current one) — same window as
        // getManagerDashboard's teamJoiners, just keyed off joiningDate instead of effectiveFrom.
        LocalDate since = LocalDate.now().withDayOfMonth(1).minusMonths(11);
        List<ManagerDashboardDto.TeamJoiner> orgJoiners = all.stream()
                .filter(emp -> emp.getJoiningDate() != null && !emp.getJoiningDate().isBefore(since))
                .map(emp -> ManagerDashboardDto.TeamJoiner.builder()
                        .userId(emp.getUserId().toString())
                        .employeeCode(emp.getEmployeeCode())
                        .fullName(emp.getFullName())
                        .designationName(emp.getDesignation() != null ? emp.getDesignation().getTitle() : null)
                        .departmentName(emp.getDepartment() != null ? emp.getDepartment().getName() : null)
                        .active(emp.getUser().isActive())
                        .joinedTeamOn(emp.getJoiningDate().toString())
                        .build())
                .collect(Collectors.toList());

        return ManagerDashboardDto.builder()
                .directReportCount(reports.size())
                .directReports(reports)
                .teamJoiners(orgJoiners)
                .build();
    }

    /**
     * Directory entries for the caller's current Project Team — everyone (including the caller)
     * who presently shares the caller's manager. Interim "peer group" definition (see
     * {@link com.nforce.onehr.repository.EmployeeManagerHistoryRepository#findCurrentPeerIds});
     * shares the exact same {@link DirectoryEntryDto} shape as {@link #listDirectory()} so the
     * frontend can reuse the same card rendering for both.
     */
    @Transactional(readOnly = true)
    public List<DirectoryEntryDto> listPeers(String employeeEmail) {
        Employee self = employeeRepository.findByUser_Email(employeeEmail)
                .orElseThrow(() -> new IllegalStateException(
                        "No employee profile found for this account. Contact HR to complete your profile."));

        // "Project Team" = every employee (including the caller) who currently reports to the
        // same manager — empty if the caller has no manager assigned, since there's no team to
        // belong to in that case.
        if (historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(self.getUserId()).isEmpty()) {
            return List.of();
        }
        // findCurrentPeerIds already includes the caller themself (see its own doc comment) — no
        // need to add self.getUserId() again here.
        List<UUID> teamIds = historyRepository.findCurrentPeerIds(self.getUserId());

        return employeeRepository.findAllById(teamIds).stream()
                .filter(e -> e.getUser() != null && e.getUser().getDeletedAt() == null)
                .map(e -> {
                    var mgr = findCurrentManager(e.getUserId());
                    return DirectoryEntryDto.builder()
                            .userId(e.getUserId().toString())
                            .employeeCode(e.getEmployeeCode())
                            .fullName(e.getFullName())
                            .email(e.getUser().getEmail())
                            .departmentName(e.getDepartment() != null ? e.getDepartment().getName() : null)
                            .designationName(e.getDesignation() != null ? e.getDesignation().getTitle() : null)
                            .locationName(e.getLocation() != null ? e.getLocation().getName() : null)
                            .workMode(e.getWorkMode())
                            .employmentType(e.getEmploymentType())
                            .active(e.getUser().isActive())
                            .managerName(mgr != null ? mgr.getFullName() : null)
                            .managerEmail(mgr != null ? mgr.getEmail() : null)
                            .build();
                })
                .collect(Collectors.toList());
    }

    /** The caller's own current reporting manager — backs the "Appreciate your lead" card (ONEHR-73). */
    @Transactional(readOnly = true)
    public EmployeeResponse.ManagerRef getMyManager(String employeeEmail) {
        Employee self = employeeRepository.findByUser_Email(employeeEmail)
                .orElseThrow(() -> new IllegalStateException(
                        "No employee profile found for this account. Contact HR to complete your profile."));
        return findCurrentManager(self.getUserId());
    }

    /**
     * Raw photo bytes for any employee — deliberately open to every authenticated user (no
     * {@code @PreAuthorize} on the controller endpoint), same visibility as the directory/org
     * chart/team views that already show everyone's name, department and designation. Returns
     * null (→ 404) when the employee has no record or hasn't uploaded a photo, so callers fall
     * back to an initials avatar.
     */
    @Transactional(readOnly = true)
    public byte[] getPhoto(UUID userId) {
        return employeeRepository.findById(userId)
                .map(Employee::getProfilePhoto)
                .filter(photo -> photo != null && photo.length > 0)
                .orElse(null);
    }

    /** Chosen-avatar counterpart to {@link #getPhoto} — checked only when getPhoto returns null,
     * since an uploaded photo and a chosen avatar are mutually exclusive (see ProfileService). */
    @Transactional(readOnly = true)
    public String getAvatarUrl(UUID userId) {
        return employeeRepository.findById(userId)
                .map(Employee::getAvatarUrl)
                .orElse(null);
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

    /**
     * Batch equivalent of {@link #findCurrentManager} for whole-org listings (listDirectory,
     * listEmployees, {@link UserManagementService#listUsers}, and the Penalization Policy
     * Allocation table — package-private specifically so those callers reuse this instead of
     * keeping a second copy of the same lookup) — calling findCurrentManager once per employee
     * used to mean 3 separate round trips each (history lookup, manager User lookup, manager
     * Employee lookup); for ~90 employees that's ~270 sequential queries against a remote DB,
     * easily a minute or more. This does the same lookup in exactly ONE query, regardless of
     * employee count, via {@link EmployeeManagerHistoryRepository#findCurrentManagerInfoByEmployeeIds}.
     */
    Map<UUID, EmployeeResponse.ManagerRef> findCurrentManagersBulk(Collection<UUID> employeeIds) {
        if (employeeIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, EmployeeResponse.ManagerRef> result = new HashMap<>();
        for (Object[] row : historyRepository.findCurrentManagerInfoByEmployeeIds(employeeIds)) {
            UUID employeeId = (UUID) row[0];
            UUID managerId = (UUID) row[1];
            String managerEmail = (String) row[2];
            String managerFullName = (String) row[3];
            result.put(employeeId, EmployeeResponse.ManagerRef.builder()
                    .userId(managerId.toString())
                    .fullName(managerFullName != null ? managerFullName : managerEmail)
                    .email(managerEmail)
                    .build());
        }
        return result;
    }

    private EmployeeResponse toResponse(Employee emp, EmployeeResponse.ManagerRef manager, User user, String tempPassword) {
        String role = RoleUtils.primaryRoleCode(user.getRoles(), "EMPLOYEE");
        return EmployeeResponse.builder()
                .userId(emp.getUserId())
                .employeeCode(emp.getEmployeeCode())
                .fullName(emp.getFullName())
                .email(user.getEmail())
                .role(role)
                .categories(com.nforce.onehr.util.RoleCategorization.categoriesOf(user.getRoles()))
                .businessUnitId(emp.getBusinessUnit() != null ? emp.getBusinessUnit().getId().toString() : null)
                .businessUnitName(emp.getBusinessUnit() != null ? emp.getBusinessUnit().getName() : null)
                .departmentId(emp.getDepartment() != null ? emp.getDepartment().getId().toString() : null)
                .departmentName(emp.getDepartment() != null ? emp.getDepartment().getName() : null)
                .designationId(emp.getDesignation() != null ? emp.getDesignation().getId().toString() : null)
                .designationName(emp.getDesignation() != null ? emp.getDesignation().getTitle() : null)
                .locationId(emp.getLocation() != null ? emp.getLocation().getId().toString() : null)
                .locationName(emp.getLocation() != null ? emp.getLocation().getName() : null)
                .employmentType(emp.getEmploymentType())
                .workMode(emp.getWorkMode())
                .joiningDate(emp.getJoiningDate())
                .active(user.isActive())
                .currentManager(manager)
                .tempPassword(tempPassword)
                .build();
    }
}
