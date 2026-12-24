package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.CreateUserRequest;
import com.nforce.onehr.dto.EmployeeResponse;
import com.nforce.onehr.dto.UpdateUserRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.exception.EmployeeCodeConflictException;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.ForceLogoutBroadcaster;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * Pure Mockito unit tests around Super Admin updateUser behavior: token-version invalidation,
 * force-logout broadcast, and targeted employee notifications for actual profile changes.
 */
@ExtendWith(MockitoExtension.class)
class UserManagementServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private DesignationRepository designationRepository;
    @Mock private LocationRepository locationRepository;
    @Mock private ShiftRepository shiftRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private EmailService emailService;
    @Mock private NotificationService notificationService;
    @Mock private LeaveService leaveService;
    @Mock private ForceLogoutBroadcaster forceLogoutBroadcaster;
    @Mock private EmployeeCodeGenerator employeeCodeGenerator;
    @Mock private EmployeeService employeeService;
    @Mock private EmployeeShiftAssignmentRepository employeeShiftAssignmentRepository;
    @Mock private EmployeeShiftAssignmentResolver employeeShiftAssignmentResolver;
    @Mock private AttendanceProperties attendanceProperties;
    @Mock private EmployeeAssignmentService employeeAssignmentService;
    @Mock private PenalizationPolicyAllocationService penalizationPolicyAllocationService;
    // Stubbed to a Super-Admin-equivalent actor (can assign roles, ceiling always satisfied) — the
    // ceiling/escalation rules themselves are covered against the real service in
    // UserManagementServiceRolesTest.
    @Mock private EffectivePermissionService effectivePermissionService;

    @Mock private org.springframework.context.ApplicationEventPublisher applicationEventPublisher;
    @Mock private com.nforce.onehr.service.GovernanceGuard governanceGuard;
    @Mock com.nforce.onehr.service.revert.RevertJournal revertJournal;
    @Mock ProbationService probationService;
    @InjectMocks private UserManagementService userManagementService;

    private final UUID actorId = UUID.randomUUID();
    private final UUID targetUserId = UUID.randomUUID();
    private final String actorEmail = "admin@test.com";
    private final UUID currentDepartmentId = UUID.randomUUID();
    private final UUID newDepartmentId = UUID.randomUUID();
    private final UUID currentDesignationId = UUID.randomUUID();
    private final UUID newDesignationId = UUID.randomUUID();
    private final UUID currentLocationId = UUID.randomUUID();
    private final UUID newLocationId = UUID.randomUUID();
    private final UUID currentManagerId = UUID.randomUUID();
    private final UUID newManagerId = UUID.randomUUID();
    private final UUID activeShiftId = UUID.randomUUID();
    private final UUID inactiveShiftId = UUID.randomUUID();

    private User targetUser;
    private Employee targetEmployee;
    private Department currentDepartment;
    private Department newDepartment;
    private Designation currentDesignation;
    private Designation newDesignation;
    private Location currentLocation;
    private Location newLocation;
    private Shift activeShift;
    private Shift inactiveShift;

    @BeforeEach
    void setUp() {
        User actor = User.builder().id(actorId).email(actorEmail).build();
        targetUser = User.builder().id(targetUserId).email("target@test.com")
                .roles(new LinkedHashSet<>(Set.of(Role.builder().id(1).code("EMPLOYEE").build())))
                .tokenVersion(3)
                .build();
        currentDepartment = Department.builder().id(currentDepartmentId).name("Operations").build();
        newDepartment = Department.builder().id(newDepartmentId).name("Finance").build();
        currentDesignation = Designation.builder().id(currentDesignationId).title("Analyst").build();
        newDesignation = Designation.builder().id(newDesignationId).title("Senior Analyst").build();
        currentLocation = Location.builder().id(currentLocationId).name("Hyderabad").timezone("Asia/Kolkata").build();
        newLocation = Location.builder().id(newLocationId).name("Bengaluru").timezone("Asia/Kolkata").build();
        targetEmployee = Employee.builder().userId(targetUserId).user(targetUser)
                .fullName("Target User").employmentType("FULL_TIME").workMode("ONSITE")
                .department(currentDepartment).designation(currentDesignation).location(currentLocation)
                .joiningDate(LocalDate.now()).build();

        lenient().when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        lenient().when(employeeRepository.findById(targetUserId)).thenReturn(Optional.of(targetEmployee));
        lenient().when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(any())).thenReturn(Optional.empty());
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
        lenient().when(departmentRepository.findById(currentDepartmentId)).thenReturn(Optional.of(currentDepartment));
        lenient().when(departmentRepository.findById(newDepartmentId)).thenReturn(Optional.of(newDepartment));
        lenient().when(designationRepository.findById(currentDesignationId)).thenReturn(Optional.of(currentDesignation));
        lenient().when(designationRepository.findById(newDesignationId)).thenReturn(Optional.of(newDesignation));
        lenient().when(locationRepository.findById(currentLocationId)).thenReturn(Optional.of(currentLocation));
        lenient().when(locationRepository.findById(newLocationId)).thenReturn(Optional.of(newLocation));

        activeShift = Shift.builder().id(activeShiftId).name("Day Shift").active(true).build();
        inactiveShift = Shift.builder().id(inactiveShiftId).name("Retired Shift").active(false).build();
        lenient().when(shiftRepository.findById(activeShiftId)).thenReturn(Optional.of(activeShift));
        lenient().when(shiftRepository.findById(inactiveShiftId)).thenReturn(Optional.of(inactiveShift));
        // The org-wide business-day clock the "Effective From cannot be in the past" check reads
        // from (see AttendanceProperties.zone's own Javadoc) — never the JVM default.
        lenient().when(attendanceProperties.getZone()).thenReturn("Asia/Kolkata");
        lenient().when(effectivePermissionService.coverage(any())).thenReturn(Set.of("user_roles:EDIT:ALL"));
        lenient().when(effectivePermissionService.coverageOf(any())).thenReturn(Set.of("user_roles:EDIT:ALL"));
    }

    private UpdateUserRequest requestWithRole(String roleCode) {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setRole(roleCode);
        return req;
    }

    private void assertForcedLogout(UpdateUserRequest req) {
        userManagementService.updateUser(targetUserId, req, actorEmail);

        assertEquals(4, targetUser.getTokenVersion());
        verify(userRepository).save(targetUser);
        verify(forceLogoutBroadcaster).forceLogout(targetUserId);
    }

    @Test
    void updateUser_roleChange_bumpsTokenVersionAndForcesLogout() {
        Role hrAdmin = Role.builder().id(2).code("HR_ADMIN").build();
        when(roleRepository.findByCode("HR_ADMIN")).thenReturn(Optional.of(hrAdmin));

        userManagementService.updateUser(targetUserId, requestWithRole("hr_admin"), actorEmail);

        assertEquals(4, targetUser.getTokenVersion());
        verify(userRepository).save(targetUser);
        verify(forceLogoutBroadcaster).forceLogout(targetUserId);
        assertNotifiedOnce("Role: Hr admin.");
    }

    private void assertNotifiedOnce(String message) {
        verify(notificationService).send(targetUserId, "ACCOUNT", "Your profile was updated", message, "/profile");
        verifyNoMoreInteractions(notificationService);
    }

    @Test
    void updateUser_severalChanges_sendOneNotificationWithTheNewValues() {
        com.nforce.onehr.entity.BusinessUnit unit = com.nforce.onehr.entity.BusinessUnit.builder().id(UUID.randomUUID()).name("Cloud").build();
        targetEmployee.setBusinessUnit(unit);
        Role manager = Role.builder().id(3).code("MANAGER").displayName("Manager").build();
        when(roleRepository.findByCode("MANAGER")).thenReturn(Optional.of(manager));
        when(userRepository.existsByEmailAndDeletedAtIsNull("new@test.com")).thenReturn(false);
        UpdateUserRequest req = requestWithRole("MANAGER");
        req.setDesignationId(newDesignationId);
        req.setDepartmentId(newDepartmentId);
        req.setEmploymentType("PART_TIME");
        req.setWorkMode("HYBRID");
        req.setEmail("new@test.com");
        req.setShiftId(activeShiftId);
        LocalDate from = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).plusDays(3);
        req.setShiftEffectiveFrom(from);
        req.setClear(Set.of(UpdateUserRequest.BUSINESS_UNIT));

        userManagementService.updateUser(targetUserId, req, actorEmail);

        assertNotifiedOnce("Role: Manager. Designation: Senior Analyst. Department: Finance. Business unit: none. "
                + "Employment type: Part time. Work mode: Hybrid. Email: new@test.com. Shift: Day Shift from "
                + from.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy")) + ".");
        // The new sign-in address still gets its own email.
        verify(emailService).sendEmailUpdatedEmail("new@test.com", "Target User", "target@test.com");
    }

    @Test
    void updateUser_editingYourOwnRecord_sendsNoNotification() {
        when(userRepository.findByEmail("target@test.com")).thenReturn(Optional.of(targetUser));
        UpdateUserRequest req = new UpdateUserRequest();
        req.setWorkMode("HYBRID");

        userManagementService.updateUser(targetUserId, req, "target@test.com");

        verifyNoInteractions(notificationService);
    }

    @Test
    void updateJoiningDate_tellsTheEmployee() {
        com.nforce.onehr.dto.UpdateJoiningDateRequest req = new com.nforce.onehr.dto.UpdateJoiningDateRequest();
        req.setNewJoiningDate(LocalDate.of(2026, 3, 2));

        userManagementService.updateJoiningDate(targetUserId, req, actorEmail);

        assertNotifiedOnce("Joining date: 2 Mar 2026.");
    }

    @Test
    void updateUser_fullNameChange_forcesLogoutWithoutRoleNotification() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setFullName("New Name");

        assertForcedLogout(req);

        assertNotifiedOnce("Name: New Name.");
    }

    @Test
    void updateUser_employmentTypeChange_forcesLogout() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setEmploymentType("CONTRACT");

        assertForcedLogout(req);
    }

    @Test
    void updateUser_workModeChange_forcesLogout() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setWorkMode("REMOTE");

        assertForcedLogout(req);
    }

    @Test
    void updateUser_departmentChange_forcesLogout() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setDepartmentId(newDepartmentId);

        assertForcedLogout(req);
    }

    @Test
    void updateUser_designationChange_forcesLogout() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setDesignationId(newDesignationId);

        assertForcedLogout(req);
    }

    // TEMPORARY (ONEHR-336 follow-up): Shift and Location reassignment via Employee update is
    // disabled for now — see UserManagementService.updateUser's own guard comment for why
    // (pending a proper reassignment flow that correctly effective-dates attendance-relevant
    // history). Employee CREATION (createUser) is unaffected by this restriction — see the
    // CreateUser nested test class below, whose shift/location assignment tests are untouched.

    @Test
    void updateUser_locationChange_isRejected() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setLocationId(newLocationId);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> userManagementService.updateUser(targetUserId, req, actorEmail));

        assertTrue(ex.getMessage().contains("Location"));
        assertEquals(currentLocation, targetEmployee.getLocation());
        verify(userRepository, never()).save(any());
        verifyNoInteractions(forceLogoutBroadcaster);
    }

    @Test
    void updateUser_unchangedLocation_isStillAllowed_doesNotThrowOrForceLogout() {
        // Resubmitting the SAME location already on the employee (e.g. an edit form that always
        // sends the current value) must keep working — only a genuine change is rejected.
        UpdateUserRequest req = new UpdateUserRequest();
        req.setLocationId(currentLocationId);

        userManagementService.updateUser(targetUserId, req, actorEmail);

        assertEquals(currentLocation, targetEmployee.getLocation());
        assertEquals(3, targetUser.getTokenVersion());
        verifyNoInteractions(forceLogoutBroadcaster);
    }

    // Phase 2 (ONEHR-336 follow-up resolved): individual shift reassignment restored, reusing the
    // same EmployeeShiftAssignment infrastructure/validation as createUser and
    // EmployeeAssignmentService#bulkUpdateShift. "Current" is resolved via
    // EmployeeShiftAssignmentResolver (never the Employee.shift display cache), so these tests
    // stub that resolver rather than Employee.shift directly.

    private void stubCurrentAssignment(Shift shift, LocalDate effectiveFrom) {
        lenient().when(employeeShiftAssignmentResolver.resolveIfPresent(eq(targetUserId), any()))
                .thenReturn(Optional.of(EmployeeShiftAssignment.builder()
                        .employeeUserId(targetUserId).shift(shift).effectiveFrom(effectiveFrom).build()));
    }

    @Test
    void updateUser_shiftChange_succeeds_withExplicitEffectiveFrom() {
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        LocalDate effectiveFrom = today.plusDays(1);
        UpdateUserRequest req = new UpdateUserRequest();
        req.setShiftId(activeShiftId);
        req.setShiftEffectiveFrom(effectiveFrom);

        userManagementService.updateUser(targetUserId, req, actorEmail);

        // Employee.shift is only a display/roster cache — set for that purpose, never what
        // actually governs attendance (the saved EmployeeShiftAssignment row is).
        assertEquals(activeShift, targetEmployee.getShift());
        assertEquals(4, targetUser.getTokenVersion());
        verify(forceLogoutBroadcaster).forceLogout(targetUserId);
        org.mockito.ArgumentCaptor<EmployeeShiftAssignment> captor =
                org.mockito.ArgumentCaptor.forClass(EmployeeShiftAssignment.class);
        verify(employeeShiftAssignmentRepository).save(captor.capture());
        assertEquals(targetUserId, captor.getValue().getEmployeeUserId());
        assertEquals(activeShift, captor.getValue().getShift());
        assertEquals(effectiveFrom, captor.getValue().getEffectiveFrom());
    }

    @Test
    void updateUser_shiftChange_rejectsMissingEffectiveFrom() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setShiftId(activeShiftId);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> userManagementService.updateUser(targetUserId, req, actorEmail));

        assertTrue(ex.getMessage().contains("Effective From"));
        verifyNoInteractions(employeeShiftAssignmentRepository);
        verifyNoInteractions(forceLogoutBroadcaster);
    }

    @Test
    void updateUser_shiftChange_rejectsPastEffectiveFrom() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setShiftId(activeShiftId);
        req.setShiftEffectiveFrom(LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).minusDays(1));

        assertThrows(IllegalArgumentException.class,
                () -> userManagementService.updateUser(targetUserId, req, actorEmail));

        verifyNoInteractions(employeeShiftAssignmentRepository);
        verifyNoInteractions(forceLogoutBroadcaster);
    }

    // D2: scheduling starts on the LATER of employment start date and the Shift's own effective
    // date — same floor createUser/EmployeeAssignmentService#bulkUpdateShift enforce.
    @Test
    void updateUser_shiftChange_rejectsEffectiveFromBeforeJoiningDate() {
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        targetEmployee.setJoiningDate(today.plusDays(30));
        UpdateUserRequest req = new UpdateUserRequest();
        req.setShiftId(activeShiftId);
        req.setShiftEffectiveFrom(today.plusDays(1));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> userManagementService.updateUser(targetUserId, req, actorEmail));

        assertTrue(ex.getMessage().contains("joining date"));
        verifyNoInteractions(employeeShiftAssignmentRepository);
    }

    @Test
    void updateUser_changingToInactiveShift_throwsAndDoesNotModifyEmployeeOrForceLogout() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setShiftId(inactiveShiftId);
        req.setShiftEffectiveFrom(LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).plusDays(1));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> userManagementService.updateUser(targetUserId, req, actorEmail));

        assertTrue(ex.getMessage().contains("inactive"));
        assertNull(targetEmployee.getShift());
        verify(userRepository, never()).save(any());
        verifyNoInteractions(forceLogoutBroadcaster);
    }

    // The employee already being on a shift that's since been deactivated (shiftId unchanged in
    // this request) must keep working — this is a no-op re-save, not a new assignment, and must
    // never be blocked by the inactive-shift guard above. "Unchanged" is now resolved against the
    // AUTHORITATIVE assignment (stubbed below), not the stale Employee.shift cache the old,
    // disabled implementation compared against.
    @Test
    void updateUser_unchangedShift_evenIfNowInactive_doesNotThrowOrForceLogout() {
        targetEmployee.setShift(inactiveShift);
        stubCurrentAssignment(inactiveShift, LocalDate.now().minusDays(10));
        UpdateUserRequest req = new UpdateUserRequest();
        req.setShiftId(inactiveShiftId);

        userManagementService.updateUser(targetUserId, req, actorEmail);

        assertEquals(inactiveShift, targetEmployee.getShift());
        assertEquals(3, targetUser.getTokenVersion());
        verifyNoInteractions(employeeShiftAssignmentRepository);
        verifyNoInteractions(forceLogoutBroadcaster);
    }

    // Mirrors EmployeeAssignmentService#assignShift's exact pending-replacement semantics: at
    // most one PENDING (not-yet-effective) assignment ever exists, replaced rather than stacked.
    @Test
    void updateUser_shiftChange_replacesAnyExistingPendingAssignment() {
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        EmployeeShiftAssignment existingPending = EmployeeShiftAssignment.builder()
                .id(UUID.randomUUID()).employeeUserId(targetUserId).effectiveFrom(today.plusDays(5)).build();
        when(employeeShiftAssignmentRepository
                .findFirstByEmployeeUserIdAndEffectiveFromGreaterThanOrderByEffectiveFromAsc(targetUserId, today))
                .thenReturn(Optional.of(existingPending));
        UpdateUserRequest req = new UpdateUserRequest();
        req.setShiftId(activeShiftId);
        req.setShiftEffectiveFrom(today.plusDays(10));

        userManagementService.updateUser(targetUserId, req, actorEmail);

        verify(employeeShiftAssignmentRepository).delete(existingPending);
        verify(employeeShiftAssignmentRepository).save(argThat(a -> today.plusDays(10).equals(a.getEffectiveFrom())));
    }

    @Test
    void updateUser_managerChange_forcesLogoutAndSendsManagerUpdatedNotification() {
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(targetUserId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder()
                        .employeeUserId(targetUserId)
                        .managerUserId(currentManagerId)
                        .build()));
        User newManager = User.builder().id(newManagerId).email("newmanager@test.com").build();
        lenient().when(userRepository.findById(newManagerId)).thenReturn(Optional.of(newManager));
        lenient().when(employeeRepository.findById(newManagerId)).thenReturn(Optional.of(
                Employee.builder().userId(newManagerId).fullName("Priya Sharma").build()));
        when(effectivePermissionService.isEligibleReportingManager(newManager)).thenReturn(true);
        Set<Role> rolesBefore = new HashSet<>(targetUser.getRoles());

        UpdateUserRequest req = new UpdateUserRequest();
        req.setManagerId(newManagerId);

        assertForcedLogout(req);

        // Changing the reporting line never touches roles or permissions.
        assertEquals(rolesBefore, targetUser.getRoles());
        verify(roleRepository, never()).findByCode("MANAGER");

        verify(historyRepository).closeCurrentEntry(eq(targetUserId), any());
        verify(historyRepository).save(argThat(h ->
                targetUserId.equals(h.getEmployeeUserId())
                        && newManagerId.equals(h.getManagerUserId())
                        && actorId.equals(h.getChangedBy())));
        assertNotifiedOnce("Reporting manager: Priya Sharma.");
    }

    @Test
    void updateUser_managerWithoutTeamResponsibility_isRejected_nothingIsChanged() {
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(targetUserId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder()
                        .employeeUserId(targetUserId)
                        .managerUserId(currentManagerId)
                        .build()));
        // E.g. a custom role that only administers Roles & Permissions: no employees:VIEW:TEAM.
        User rolesOnly = User.builder().id(newManagerId).email("rolesonly@test.com").build();
        lenient().when(userRepository.findById(newManagerId)).thenReturn(Optional.of(rolesOnly));
        when(effectivePermissionService.isEligibleReportingManager(rolesOnly)).thenReturn(false);

        UpdateUserRequest req = new UpdateUserRequest();
        req.setManagerId(newManagerId);

        assertThrows(IllegalArgumentException.class, () -> userManagementService.updateUser(targetUserId, req, actorEmail));
        verify(historyRepository, never()).closeCurrentEntry(any(), any());
        verify(historyRepository, never()).save(any(EmployeeManagerHistory.class));
    }

    @Test
    void updateUser_unchangedManager_sendsNoManagerNotificationAndDoesNotForceLogout() {
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(targetUserId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder()
                        .employeeUserId(targetUserId)
                        .managerUserId(currentManagerId)
                        .build()));

        UpdateUserRequest req = new UpdateUserRequest();
        req.setManagerId(currentManagerId);

        userManagementService.updateUser(targetUserId, req, actorEmail);

        assertEquals(3, targetUser.getTokenVersion());
        verify(userRepository, never()).save(any());
        verifyNoInteractions(forceLogoutBroadcaster);
        verify(historyRepository, never()).closeCurrentEntry(any(), any());
        verify(historyRepository, never()).save(any(EmployeeManagerHistory.class));
        verifyNoInteractions(notificationService);
    }

    @Test
    void updateUser_unchangedProfile_doesNotForceLogout() {
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(targetUserId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder()
                        .employeeUserId(targetUserId)
                        .managerUserId(currentManagerId)
                        .build()));

        UpdateUserRequest req = new UpdateUserRequest();
        req.setFullName("Target User");
        req.setRole("EMPLOYEE");
        req.setDepartmentId(currentDepartmentId);
        req.setDesignationId(currentDesignationId);
        req.setLocationId(currentLocationId);
        req.setEmploymentType("FULL_TIME");
        req.setWorkMode("ONSITE");
        req.setManagerId(currentManagerId);

        userManagementService.updateUser(targetUserId, req, actorEmail);

        assertEquals(3, targetUser.getTokenVersion());
        verify(userRepository, never()).save(any());
        verifyNoInteractions(forceLogoutBroadcaster);
        verifyNoInteractions(notificationService);
    }

    @Test
    void updateUser_nonRoleProfileChange_namesOnlyWhatChanged() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setWorkMode("HYBRID");

        assertForcedLogout(req);

        assertNotifiedOnce("Work mode: Hybrid.");
    }

    @Test
    void updateUser_invalidRole_throwsWithoutBumpingTokenVersionOrForceLogout() {
        assertThrows(IllegalArgumentException.class,
                () -> userManagementService.updateUser(targetUserId, requestWithRole("NOT_A_ROLE"), actorEmail));

        assertEquals(3, targetUser.getTokenVersion());
        verifyNoInteractions(forceLogoutBroadcaster);
    }

    // Admin-initiated reset (ONEHR-179): must also invalidate any session issued under the old
    // password, same as the self-service changePassword/forgotPassword paths in AuthService.
    @Test
    void resetPassword_bumpsTokenVersion() {
        when(userRepository.findById(targetUserId)).thenReturn(Optional.of(targetUser));
        when(passwordEncoder.encode(anyString())).thenReturn("temp-hash");

        userManagementService.resetPassword(targetUserId, actorEmail);

        assertEquals(4, targetUser.getTokenVersion());
        assertTrue(targetUser.isMustChangePassword());
        verify(userRepository).save(targetUser);
    }

    // ── Password reset email, lockout, unlock ──

    private void lockTarget() {
        targetUser.setFailedLoginAttempts(7);
        targetUser.setLockedUntil(java.time.Instant.now().plusSeconds(3600));
    }

    @Test
    void resetPassword_emailsTheTemporaryPasswordAndEndsTheLockout() {
        lockTarget();
        when(userRepository.findById(targetUserId)).thenReturn(Optional.of(targetUser));
        when(passwordEncoder.encode(anyString())).thenReturn("temp-hash");

        var response = userManagementService.resetPassword(targetUserId, actorEmail);

        verify(emailService).sendAdminPasswordResetEmail("target@test.com", "Target User", response.getTempPassword());
        assertEquals("target@test.com", response.getEmailedTo());
        assertNull(targetUser.getLockedUntil());
        assertEquals(0, targetUser.getFailedLoginAttempts());
    }

    @Test
    void resetPassword_ofADeactivatedAccount_sendsNoEmail() {
        targetUser.setActive(false);
        when(userRepository.findById(targetUserId)).thenReturn(Optional.of(targetUser));
        when(passwordEncoder.encode(anyString())).thenReturn("temp-hash");

        assertNull(userManagementService.resetPassword(targetUserId, actorEmail).getEmailedTo());

        verify(emailService, never()).sendAdminPasswordResetEmail(any(), any(), any());
    }

    @Test
    void resetPassword_ofSomeoneWhoHasLeft_goesToTheirPersonalEmail() {
        targetEmployee.setPersonalEmail("me@home.com");
        when(employeeRepository.findExitedAt(targetUserId)).thenReturn(java.time.LocalDateTime.now());
        when(userRepository.findById(targetUserId)).thenReturn(Optional.of(targetUser));
        when(passwordEncoder.encode(anyString())).thenReturn("temp-hash");

        userManagementService.resetPassword(targetUserId, actorEmail);

        verify(emailService).sendAdminPasswordResetEmail(eq("me@home.com"), any(), any());
    }

    @Test
    void unlockAccount_endsTheLockoutKeepsThePasswordAndIsAudited() {
        lockTarget();
        targetUser.updatePasswordHash("their-own-hash");

        EmployeeResponse response = userManagementService.unlockAccount(targetUserId, actorEmail);

        assertNull(targetUser.getLockedUntil());
        assertEquals(0, targetUser.getFailedLoginAttempts());
        assertEquals("their-own-hash", targetUser.getPasswordHash());
        assertNull(response.getLockedUntil());
        verify(auditService).log(eq(actorId), eq("USER_UNLOCKED"), eq(targetUserId), any(), any());
    }

    @Test
    void unlockAccount_isRefusedWhenTheAccountIsNotLocked() {
        targetUser.setLockedUntil(java.time.Instant.now().minusSeconds(60)); // the lock has already run out

        assertThrows(IllegalStateException.class, () -> userManagementService.unlockAccount(targetUserId, actorEmail));

        verify(auditService, never()).log(any(), eq("USER_UNLOCKED"), any(), any(), any());
    }

    // ── Clearing fields, and the joining date saved with the rest ──

    private void withManager() {
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(targetUserId)).thenReturn(Optional.of(
                EmployeeManagerHistory.builder().employeeUserId(targetUserId).managerUserId(currentManagerId).build()));
    }

    @Test
    void updateUser_businessUnitIsEmptiedOnlyWhenAskedByName() {
        BusinessUnit unit = BusinessUnit.builder().id(UUID.randomUUID()).name("Cloud").build();
        targetEmployee.setBusinessUnit(unit);

        userManagementService.updateUser(targetUserId, new UpdateUserRequest(), actorEmail);
        assertEquals(unit, targetEmployee.getBusinessUnit(), "a field that was not sent stays as it is");

        UpdateUserRequest req = new UpdateUserRequest();
        req.setClear(Set.of(UpdateUserRequest.BUSINESS_UNIT));
        userManagementService.updateUser(targetUserId, req, actorEmail);
        assertNull(targetEmployee.getBusinessUnit());
    }

    @Test
    void updateUser_managerCanBeClearedForASuperAdmin() {
        withManager();
        targetUser.setRoles(new LinkedHashSet<>(Set.of(Role.builder().id(4).code("SUPER_ADMIN").build())));
        UpdateUserRequest req = new UpdateUserRequest();
        req.setClear(Set.of(UpdateUserRequest.REPORTING_MANAGER));

        userManagementService.updateUser(targetUserId, req, actorEmail);

        verify(historyRepository).closeCurrentEntry(eq(targetUserId), any());
        verify(historyRepository, never()).save(any(EmployeeManagerHistory.class));
    }

    @Test
    void updateUser_managerCannotBeClearedForAnyoneElse() {
        withManager();
        UpdateUserRequest req = new UpdateUserRequest();
        req.setClear(Set.of(UpdateUserRequest.REPORTING_MANAGER));

        assertThrows(IllegalArgumentException.class, () -> userManagementService.updateUser(targetUserId, req, actorEmail));

        verify(historyRepository, never()).closeCurrentEntry(any(), any());
    }

    @Test
    void updateUser_savesTheJoiningDateWithTheRestAndAuditsTheReason() {
        LocalDate before = targetEmployee.getJoiningDate();
        LocalDate after = before.minusDays(10);
        UpdateUserRequest req = new UpdateUserRequest();
        req.setFullName("New Name");
        req.setJoiningDate(after);
        req.setJoiningDateNote(" typed wrong ");

        userManagementService.updateUser(targetUserId, req, actorEmail);

        assertEquals("New Name", targetEmployee.getFullName());
        assertEquals(after, targetEmployee.getJoiningDate());
        verify(probationService).onJoiningDateChanged(targetEmployee, before, actorId);
        verify(auditService).log(eq(actorId), eq("JOINING_DATE_UPDATED"), eq(targetUserId), any(), any());
        verify(auditSnapshot).toJson(Map.of("joiningDate", after.toString(), "note", "typed wrong"));
    }

    @Test
    void updateUser_refusedSave_writesNeitherTheJoiningDateNorAnyAuditEntry() {
        when(effectivePermissionService.isEligibleReportingManager(any())).thenReturn(false);
        when(userRepository.findById(newManagerId)).thenReturn(Optional.of(User.builder().id(newManagerId).email("m@test.com").build()));
        UpdateUserRequest req = new UpdateUserRequest();
        req.setJoiningDate(LocalDate.now().minusDays(10));
        req.setManagerId(newManagerId);

        assertThrows(IllegalArgumentException.class, () -> userManagementService.updateUser(targetUserId, req, actorEmail));

        verify(employeeRepository, never()).save(any());
        verifyNoInteractions(auditService);
    }

    // ONEHR-351: the admin-triggered Password Reset notification must not carry a linkPath,
    // so the Notifications tab renders no "Open related page" action for it. The reset email
    // itself (EmailService) is untouched by this change.
    @Test
    void resetPassword_sendsNotificationWithNoRelatedPageLink() {
        when(userRepository.findById(targetUserId)).thenReturn(Optional.of(targetUser));
        when(passwordEncoder.encode(anyString())).thenReturn("temp-hash");

        userManagementService.resetPassword(targetUserId, actorEmail);

        verify(notificationService).send(eq(targetUserId), eq("SECURITY"),
                eq("Password Reset by Administrator"), anyString(), isNull());
    }

    // Employee ID rework (ONEHR): createUser must go through the centralized
    // EmployeeCodeGenerator instead of any local MAX+1 lookup — see also EmployeeServiceCreateTest
    // for the equivalent coverage on EmployeeService#createEmployee.
    @Nested
    class CreateUser {

        private CreateUserRequest req;

        @BeforeEach
        void setUp() {
            User actor = User.builder().id(actorId).email(actorEmail).build();
            Role employeeRole = Role.builder().id(1).code("EMPLOYEE").build();

            lenient().when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
            lenient().when(userRepository.existsByEmailAndDeletedAtIsNull(any())).thenReturn(false);
            lenient().when(roleRepository.findByCode("EMPLOYEE")).thenReturn(Optional.of(employeeRole));
            lenient().when(userRepository.save(any(User.class))).thenAnswer(inv -> {
                User u = inv.getArgument(0);
                if (u.getId() == null) u.setId(targetUserId);
                return u;
            });
            lenient().when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
            lenient().when(employeeShiftAssignmentRepository.save(any(EmployeeShiftAssignment.class)))
                    .thenAnswer(inv -> inv.getArgument(0));

            req = new CreateUserRequest();
            req.setFullName("Jane Smith");
            req.setEmail("jane@nforceone.com");
            req.setRole("EMPLOYEE");
            req.setJoiningDate(LocalDate.now());
        }

        private String refusal() {
            lenient().when(effectivePermissionService.hasAuthority(any(), eq("employee_sensitive:EDIT:ALL"))).thenReturn(true);
            return assertThrows(IllegalArgumentException.class, () -> userManagementService.createUser(req, actorEmail)).getMessage();
        }

        @Test
        void personalEmailThatMatchesTheCompanyEmail_isRefused() {
            req.setPersonalEmail("  JANE@nforceone.com ");
            assertEquals("Personal email must be different from the company email.", refusal());
        }

        @Test
        void aPhoneOrEmergencyPhoneThatIsNotTenDigits_isRefused() {
            req.setPhone("98765");
            assertEquals("Phone number must be exactly 10 digits.", refusal());
            req.setPhone("9876543210");
            req.setEmergencyContactPhone("123456789012");
            assertEquals("Emergency contact phone must be exactly 10 digits.", refusal());
        }

        @Test
        void theSameNumberForPhoneAndEmergencyContact_isRefused() {
            req.setPhone("9876543210");
            req.setEmergencyContactPhone("9876543210");
            assertEquals("Emergency contact phone must be different from the phone number.", refusal());
        }

        @Test
        void aFutureOrUnderageDateOfBirth_isRefused() {
            req.setDateOfBirth(LocalDate.now().plusDays(1));
            assertEquals("Date of birth cannot be in the future.", refusal());
            req.setDateOfBirth(LocalDate.now().minusYears(17));
            assertEquals("The employee must be at least 18 years old.", refusal());
        }

        @Test
        void managerWithoutTeamResponsibility_isRejected_beforeTheCodeSequenceIsConsumed() {
            UUID managerId = UUID.randomUUID();
            User rolesOnly = User.builder().id(managerId).email("rolesonly@test.com").build();
            when(userRepository.findById(managerId)).thenReturn(Optional.of(rolesOnly));
            when(effectivePermissionService.isEligibleReportingManager(rolesOnly)).thenReturn(false);
            req.setManagerId(managerId);

            assertThrows(IllegalArgumentException.class, () -> userManagementService.createUser(req, actorEmail));

            verifyNoInteractions(employeeCodeGenerator);
            verify(userRepository, never()).save(any(User.class));
            verify(historyRepository, never()).save(any(EmployeeManagerHistory.class));
        }

        @Test
        void usesCodeClaimedByCentralizedGenerator() {
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");

            var response = userManagementService.createUser(req, actorEmail);

            assertEquals("NF-2026-0057", response.getEmployeeCode());
            verify(employeeCodeGenerator).claim(req.getEmployeeCode());
        }

        @Test
        void passesSubmittedPreviewCodeThroughToGenerator() {
            req.setEmployeeCode("NF-2026-0056");
            when(employeeCodeGenerator.claim("NF-2026-0056")).thenReturn("NF-2026-0056");

            var response = userManagementService.createUser(req, actorEmail);

            assertEquals("NF-2026-0056", response.getEmployeeCode());
            verify(employeeCodeGenerator).claim("NF-2026-0056");
        }

        @Test
        void generatorConflict_failsWithoutPersistingEmployee() {
            req.setEmployeeCode("NF-2026-0056");
            when(employeeCodeGenerator.claim("NF-2026-0056"))
                    .thenThrow(new EmployeeCodeConflictException("NF-2026-0056"));

            assertThrows(EmployeeCodeConflictException.class,
                    () -> userManagementService.createUser(req, actorEmail));

            verify(employeeRepository, never()).save(any());
        }

        // A brand-new employee can never have a legitimate pre-existing assignment to an
        // inactive shift, so unlike updateUser's guard this one is unconditional — see
        // UserManagementService.createUser's own shiftId branch.
        @Test
        void assigningInactiveShift_throwsWithoutPersistingEmployee() {
            req.setShiftId(inactiveShiftId);
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");

            assertThrows(IllegalArgumentException.class,
                    () -> userManagementService.createUser(req, actorEmail));

            verify(employeeRepository, never()).save(any());
        }

        // Regression: the Designation dropdown used to hand out every org-wide designation
        // regardless of the selected Department (e.g. "QA Engineer III" selectable under
        // Finance) — this is the backend backstop for that same invalid combination.
        @Test
        void designationFromAnotherDepartment_throwsWithoutPersistingEmployee() {
            UUID financeId = UUID.randomUUID();
            Department finance = Department.builder().id(financeId).name("Finance").active(true).build();
            UUID engineeringId = UUID.randomUUID();
            UUID qaEngineerId = UUID.randomUUID();
            Designation qaEngineer = Designation.builder().id(qaEngineerId).title("QA Engineer III").active(true).departmentId(engineeringId).build();
            req.setDepartmentId(financeId);
            req.setDesignationId(qaEngineerId);
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");
            when(departmentRepository.findById(financeId)).thenReturn(Optional.of(finance));
            when(designationRepository.findById(qaEngineerId)).thenReturn(Optional.of(qaEngineer));

            assertThrows(IllegalArgumentException.class,
                    () -> userManagementService.createUser(req, actorEmail));

            verify(employeeRepository, never()).save(any());
        }

        /**
         * Employee.shift is set immediately (display/roster cache only); the authoritative
         * EmployeeShiftAssignment is created effective EXACTLY the date the admin chose in the
         * Effective From field — never derived from joining date or "next working day" (the
         * previous, incorrect rule this replaces — see the business rule's own worked examples).
         */
        @Test
        void assigningActiveShift_succeeds_andCreatesAssignmentEffectiveOnTheChosenDate() {
            req.setShiftId(activeShiftId);
            LocalDate chosenDate = LocalDate.now().plusDays(3);
            req.setEffectiveFrom(chosenDate);
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");

            userManagementService.createUser(req, actorEmail);

            verify(employeeRepository).save(argThat(e -> activeShift.equals(e.getShift())));
            verify(employeeShiftAssignmentRepository).save(argThat(a ->
                    activeShift.equals(a.getShift())
                            && chosenDate.equals(a.getEffectiveFrom())
                            && targetUserId.equals(a.getEmployeeUserId())));
        }

        /** Business rule Case 2: today is a VALID choice — the assignment is effective today itself. */
        @Test
        void assigningActiveShift_effectiveToday_isAccepted() {
            req.setShiftId(activeShiftId);
            LocalDate today = LocalDate.now();
            req.setEffectiveFrom(today);
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");

            userManagementService.createUser(req, actorEmail);

            verify(employeeShiftAssignmentRepository).save(argThat(a -> today.equals(a.getEffectiveFrom())));
        }

        /**
         * Business rule Case 1: an Effective From date that happens to be a weekly off is honored
         * exactly as selected — never silently moved to the next working day. (This test doesn't
         * itself configure a weekly-off policy; it documents that nothing here would even look at
         * one — the chosen date is persisted verbatim regardless.)
         */
        @Test
        void assigningActiveShift_effectiveDateOnAWeeklyOff_isHonoredExactly_neverMovedToNextWorkingDay() {
            req.setShiftId(activeShiftId);
            LocalDate saturday = LocalDate.now().with(java.time.DayOfWeek.SATURDAY).isBefore(LocalDate.now())
                    ? LocalDate.now().with(java.time.DayOfWeek.SATURDAY).plusWeeks(1) : LocalDate.now().with(java.time.DayOfWeek.SATURDAY);
            req.setEffectiveFrom(saturday);
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");

            userManagementService.createUser(req, actorEmail);

            verify(employeeShiftAssignmentRepository).save(argThat(a -> saturday.equals(a.getEffectiveFrom())));
        }

        /**
         * Code-review corrective pass: the "cannot be in the past" check must read the org-wide
         * business-day clock (AttendanceProperties.zone) rather than the JVM default zone — this
         * fails if that dependency is ever removed/bypassed again.
         */
        @Test
        void assigningActiveShift_effectiveFromValidation_readsConfiguredBusinessZone_notJvmDefault() {
            req.setShiftId(activeShiftId);
            req.setEffectiveFrom(LocalDate.now().plusDays(1));
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");

            userManagementService.createUser(req, actorEmail);

            verify(attendanceProperties, atLeastOnce()).getZone();
        }

        /** Business rule Case 4: a past Effective From is rejected outright. */
        @Test
        void assigningActiveShift_rejectsPastEffectiveFrom() {
            req.setShiftId(activeShiftId);
            req.setEffectiveFrom(LocalDate.now().minusDays(1));

            assertThrows(IllegalArgumentException.class, () -> userManagementService.createUser(req, actorEmail));

            verify(employeeRepository, never()).save(any());
            verifyNoInteractions(employeeShiftAssignmentRepository);
        }

        /** Effective From is required whenever a Shift is picked — never silently defaulted to "today". */
        @Test
        void assigningActiveShift_rejectsMissingEffectiveFrom() {
            req.setShiftId(activeShiftId);

            assertThrows(IllegalArgumentException.class, () -> userManagementService.createUser(req, actorEmail));

            verify(employeeRepository, never()).save(any());
            verifyNoInteractions(employeeShiftAssignmentRepository);
        }

        /**
         * No shiftId in the request at all — a shift-less employee is now a valid, permanent state
         * (ONEHR-355 fix): this must never be silently defaulted onto the organization's Default
         * Shift (that fabrication was itself ONEHR-355's root cause), and no
         * EmployeeShiftAssignment row is created either, since there is no Shift to assign. No
         * Effective From is required either, since there is no Shift to make effective.
         */
        @Test
        void noShiftSpecified_leavesEmployeeShiftLess() {
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");

            userManagementService.createUser(req, actorEmail);

            verify(employeeRepository).save(argThat(e -> e.getShift() == null));
            verifyNoInteractions(employeeShiftAssignmentRepository);
        }

        // Sensitive profile data entered for someone else needs employee_sensitive:EDIT, on top of
        // user_management:CREATE — the actor in this fixture holds neither employee_sensitive grant.
        @Test
        void sensitiveFieldsWithoutEditPermission_areRefused_andNothingIsSaved() {
            req.setPhone("555-0100");

            org.junit.jupiter.api.Assertions.assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    () -> userManagementService.createUser(req, actorEmail));

            org.mockito.Mockito.verify(userRepository, org.mockito.Mockito.never()).save(any());
            org.mockito.Mockito.verify(employeeRepository, org.mockito.Mockito.never()).save(any());
        }

        // Four-step wizard, Step 1 (Basic Information) — optional fields map straight onto the
        // same Employee columns ProfileService/My Profile already read/write; fullName stays
        // exactly as submitted (see CreateUserRequest's own comment on why it's never derived
        // from these).
        @Test
        void step1BasicInfoFields_areMappedOntoTheSavedEmployee() {
            req.setFirstName(" Jane ");
            req.setMiddleName("");
            req.setLastName("Smith");
            req.setDateOfBirth(LocalDate.of(1990, 5, 20));
            req.setGender("Female");
            req.setMaritalStatus("Single");
            req.setPhone(" 9876543210 ");
            req.setPersonalEmail("jane.personal@example.com");
            req.setEmergencyContactName("John Smith");
            req.setEmergencyContactPhone("9876543211");
            req.setEmergencyContactRelationship("Spouse");
            when(effectivePermissionService.hasAuthority(any(), org.mockito.ArgumentMatchers.eq("employee_sensitive:EDIT:ALL")))
                    .thenReturn(true);
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");

            userManagementService.createUser(req, actorEmail);

            verify(employeeRepository).save(argThat(e ->
                    "Jane Smith".equals(e.getFullName()) // untouched, directly-submitted fullName
                            && "Jane".equals(e.getFirstName())
                            && e.getMiddleName() == null // blank input normalized to null, not stored as ""
                            && "Smith".equals(e.getLastName())
                            && LocalDate.of(1990, 5, 20).equals(e.getDateOfBirth())
                            && "Female".equals(e.getGender())
                            && "Single".equals(e.getMaritalStatus())
                            && "9876543210".equals(e.getPhone())
                            && "jane.personal@example.com".equals(e.getPersonalEmail())
                            && "John Smith".equals(e.getEmergencyContactName())
                            && "9876543211".equals(e.getEmergencyContactPhone())
                            && "Spouse".equals(e.getEmergencyContactRelationship())));
        }

        @Test
        void step1BasicInfoFields_allOptional_absentLeavesThemNull() {
            when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");

            userManagementService.createUser(req, actorEmail);

            verify(employeeRepository).save(argThat(e ->
                    e.getFirstName() == null && e.getMiddleName() == null && e.getLastName() == null
                            && e.getDateOfBirth() == null && e.getGender() == null && e.getMaritalStatus() == null
                            && e.getPhone() == null && e.getPersonalEmail() == null
                            && e.getEmergencyContactName() == null && e.getEmergencyContactPhone() == null
                            && e.getEmergencyContactRelationship() == null));
        }

        // Step 3 — Weekly-Off Policy assignment at creation. Routed through
        // EmployeeAssignmentService#assignWeeklyOffAtCreation (a separate injected bean), never a
        // duplicated insert here — see that method's own tests in EmployeeAssignmentServiceTest
        // for its validation behavior.
        @Nested
        class WeeklyOffAssignmentAtCreation {

            private final UUID weeklyOffPolicyId = UUID.randomUUID();

            @BeforeEach
            void setUp() {
                when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");
            }

            @Test
            void policyAndEffectiveFromProvided_delegatesToEmployeeAssignmentService() {
                LocalDate effectiveFrom = LocalDate.now().plusDays(2);
                req.setWeeklyOffPolicyId(weeklyOffPolicyId);
                req.setWeeklyOffEffectiveFrom(effectiveFrom);

                userManagementService.createUser(req, actorEmail);

                verify(employeeAssignmentService).assignWeeklyOffAtCreation(
                        targetUserId, weeklyOffPolicyId, effectiveFrom, actorId);
            }

            @Test
            void noPolicySelected_neverCallsEmployeeAssignmentService() {
                userManagementService.createUser(req, actorEmail);

                verifyNoInteractions(employeeAssignmentService);
            }

            @Test
            void policySelected_missingEffectiveFrom_throwsAndNeverDelegates() {
                req.setWeeklyOffPolicyId(weeklyOffPolicyId);

                IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                        () -> userManagementService.createUser(req, actorEmail));

                assertTrue(ex.getMessage().contains("Effective From"));
                verifyNoInteractions(employeeAssignmentService);
            }

            /**
             * Propagation proof (see Decisions Log #2 / #5): this repo has no real-database test
             * infrastructure (see EmployeeCodeGeneratorTest's own documented precedent) so true
             * cross-table rollback is a Spring @Transactional guarantee exercised at the database
             * level, not re-provable here. What IS provable at this level: a failure from the
             * reused assignment service is never caught/swallowed inside createUser — it propagates
             * straight out, before the USER_CREATED audit entry or the invite email are ever sent,
             * which is exactly the behavior Spring's proxy needs to see in order to mark the
             * surrounding (shared, REQUIRED-propagation) transaction for rollback.
             */
            @Test
            void assignmentFailure_propagatesUncaught_beforeAuditOrInviteEmail() {
                LocalDate effectiveFrom = LocalDate.now().plusDays(2);
                req.setWeeklyOffPolicyId(weeklyOffPolicyId);
                req.setWeeklyOffEffectiveFrom(effectiveFrom);
                doThrow(new IllegalArgumentException("Weekly off policy not found"))
                        .when(employeeAssignmentService)
                        .assignWeeklyOffAtCreation(any(), any(), any(), any());

                assertThrows(IllegalArgumentException.class, () -> userManagementService.createUser(req, actorEmail));

                verifyNoInteractions(auditService);
                verifyNoInteractions(emailService);
            }
        }

        // Step 3 — Attendance (Penalisation) Policy assignment at creation. Reuses
        // PenalizationPolicyAllocationService#allocate as-is (no new service method needed — see
        // the plan's own rationale for why this one, unlike Weekly-Off, needed no wrapper).
        @Nested
        class PenalisationPolicyAssignmentAtCreation {

            private final UUID penalisationPolicyId = UUID.randomUUID();

            @BeforeEach
            void setUp() {
                when(employeeCodeGenerator.claim(req.getEmployeeCode())).thenReturn("NF-2026-0057");
            }

            @Test
            void policyAndEffectiveFromProvided_delegatesToAllocationService() {
                LocalDate effectiveFrom = LocalDate.now();
                req.setPenalisationPolicyId(penalisationPolicyId);
                req.setPenalisationEffectiveFrom(effectiveFrom);

                userManagementService.createUser(req, actorEmail);

                verify(penalizationPolicyAllocationService).allocate(argThat(a ->
                        targetUserId.equals(a.getEmployeeUserId())
                                && penalisationPolicyId.equals(a.getPenalisationPolicyId())
                                && effectiveFrom.equals(a.getEffectiveFrom())
                                && a.getEffectiveTo() == null), eq(actorEmail));
            }

            @Test
            void noPolicySelected_neverCallsAllocationService() {
                userManagementService.createUser(req, actorEmail);

                verifyNoInteractions(penalizationPolicyAllocationService);
            }

            @Test
            void policySelected_missingEffectiveFrom_throwsAndNeverDelegates() {
                req.setPenalisationPolicyId(penalisationPolicyId);

                IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                        () -> userManagementService.createUser(req, actorEmail));

                assertTrue(ex.getMessage().contains("Effective From"));
                verifyNoInteractions(penalizationPolicyAllocationService);
            }

            /** Propagation proof — see WeeklyOffAssignmentAtCreation's identical test for the full rationale. */
            @Test
            void assignmentFailure_propagatesUncaught_beforeAuditOrInviteEmail() {
                LocalDate effectiveFrom = LocalDate.now();
                req.setPenalisationPolicyId(penalisationPolicyId);
                req.setPenalisationEffectiveFrom(effectiveFrom);
                doThrow(new IllegalStateException("This employee already has an allocation..."))
                        .when(penalizationPolicyAllocationService)
                        .allocate(any(), any());

                assertThrows(IllegalStateException.class, () -> userManagementService.createUser(req, actorEmail));

                verifyNoInteractions(auditService);
                verifyNoInteractions(emailService);
            }
        }
    }

    // N+1 fix: listUsers() must resolve every employee's current manager via
    // EmployeeService#findCurrentManagersBulk (one bulk call) instead of calling
    // findCurrentManager once per employee (up to 3 extra queries each).
    @Nested
    class ListUsers {

        private final UUID emp1Id = UUID.randomUUID();
        private final UUID emp2Id = UUID.randomUUID();
        private final UUID emp3Id = UUID.randomUUID();
        private final UUID managerId = UUID.randomUUID();

        private Employee employeeWithManager(UUID id, String name) {
            User user = User.builder().id(id).email(name.toLowerCase().replace(' ', '.') + "@test.com")
                    .roles(new LinkedHashSet<>(Set.of(Role.builder().id(1).code("EMPLOYEE").build())))
                    .build();
            return Employee.builder().userId(id).user(user).employeeCode("NF-" + id)
                    .fullName(name).employmentType("FULL_TIME").workMode("ONSITE")
                    .joiningDate(LocalDate.now()).build();
        }

        @Test
        void resolvesManagersInOneBulkCall_insteadOfPerEmployee() {
            Employee emp1 = employeeWithManager(emp1Id, "Employee One");
            Employee emp2 = employeeWithManager(emp2Id, "Employee Two");
            when(employeeRepository.findAllWithDetails()).thenReturn(List.of(emp1, emp2));
            when(employeeService.findCurrentManagersBulk(any())).thenReturn(Map.of());

            userManagementService.listUsers();

            verify(employeeService, times(1)).findCurrentManagersBulk(argThat(ids ->
                    new HashSet<>(ids).equals(Set.of(emp1Id, emp2Id))));
            // The per-row lookups findCurrentManager() would have used — none of them should be
            // hit for a list operation now that the bulk path is used instead.
            verifyNoInteractions(historyRepository);
            verify(userRepository, never()).findById(any());
        }

        @Test
        void attachesBulkResolvedManager_toMatchingEmployee() {
            Employee emp1 = employeeWithManager(emp1Id, "Employee One");
            Employee emp2 = employeeWithManager(emp2Id, "Employee Two");
            when(employeeRepository.findAllWithDetails()).thenReturn(List.of(emp1, emp2));

            EmployeeResponse.ManagerRef manager = EmployeeResponse.ManagerRef.builder()
                    .userId(managerId.toString()).fullName("Manager Person").email("manager@test.com").build();
            when(employeeService.findCurrentManagersBulk(any()))
                    .thenReturn(Map.of(emp1Id, manager));

            var results = userManagementService.listUsers();

            assertEquals(manager, results.get(0).getCurrentManager());
            // emp2 has no entry in the bulk map — must resolve to no manager, not an error.
            assertNull(results.get(1).getCurrentManager());
        }

        @Test
        void preservesEmployeeOrderingFromFindAllWithDetails() {
            Employee emp1 = employeeWithManager(emp1Id, "Employee One");
            Employee emp2 = employeeWithManager(emp2Id, "Employee Two");
            Employee emp3 = employeeWithManager(emp3Id, "Employee Three");
            when(employeeRepository.findAllWithDetails()).thenReturn(List.of(emp2, emp3, emp1));
            when(employeeService.findCurrentManagersBulk(any())).thenReturn(Map.of());

            var results = userManagementService.listUsers();

            assertEquals(List.of("Employee Two", "Employee Three", "Employee One"),
                    results.stream().map(EmployeeResponse::getFullName).toList());
        }

        @Test
        void employeeWithNoManagerHistory_hasNullCurrentManager() {
            Employee emp1 = employeeWithManager(emp1Id, "Employee One");
            when(employeeRepository.findAllWithDetails()).thenReturn(List.of(emp1));
            // Bulk lookup deliberately omits emp1 — no manager-history row for them.
            when(employeeService.findCurrentManagersBulk(any())).thenReturn(Map.of());

            var results = userManagementService.listUsers();

            assertNull(results.get(0).getCurrentManager());
        }
    }

    /**
     * Code-review fix: the Super Admin response's shiftId/shiftName must read the employee's
     * CURRENTLY-effective {@link EmployeeShiftAssignment} (via {@link EmployeeShiftAssignmentResolver}),
     * never the stale {@code Employee.shift} display cache that Bulk-Edit Team Assignment/CSV
     * import (EmployeeAssignmentService#assignShift) do not keep in sync.
     */
    @Nested
    class EffectiveShiftInResponse {

        @Test
        void activeAssignment_isReflectedInTheResponse() {
            when(employeeShiftAssignmentResolver.resolveIfPresent(eq(targetUserId), any(LocalDate.class)))
                    .thenReturn(Optional.of(EmployeeShiftAssignment.builder()
                            .employeeUserId(targetUserId).shift(activeShift).effectiveFrom(LocalDate.now().minusDays(5)).build()));

            EmployeeResponse response = userManagementService.setActiveStatus(targetUserId, true, actorEmail);

            assertEquals(activeShiftId.toString(), response.getShiftId());
            assertEquals("Day Shift", response.getShiftName());
        }

        /**
         * A real, existing assignment whose effectiveFrom hasn't arrived yet simply isn't returned
         * by resolveIfPresent (its own "as of this date" contract) — the response must show no
         * shift at all, never the not-yet-effective one, until its Effective From date arrives.
         */
        @Test
        void pendingFutureAssignment_doesNotAppearActiveBeforeItsEffectiveFromDate() {
            when(employeeShiftAssignmentResolver.resolveIfPresent(eq(targetUserId), any(LocalDate.class)))
                    .thenReturn(Optional.empty());

            EmployeeResponse response = userManagementService.setActiveStatus(targetUserId, true, actorEmail);

            assertNull(response.getShiftId());
            assertNull(response.getShiftName());
        }

        @Test
        void noShiftAssigned_returnsNullShift() {
            targetEmployee.setShift(null);
            when(employeeShiftAssignmentResolver.resolveIfPresent(eq(targetUserId), any(LocalDate.class)))
                    .thenReturn(Optional.empty());

            EmployeeResponse response = userManagementService.setActiveStatus(targetUserId, true, actorEmail);

            assertNull(response.getShiftId());
            assertNull(response.getShiftName());
        }

        /** Employee.shift is a best-effort display cache only — a resolver value that disagrees with it must win. */
        @Test
        void staleEmployeeShiftCache_isIgnored_authoritativeAssignmentWins() {
            targetEmployee.setShift(inactiveShift); // stale cache: still points at the OLD shift
            when(employeeShiftAssignmentResolver.resolveIfPresent(eq(targetUserId), any(LocalDate.class)))
                    .thenReturn(Optional.of(EmployeeShiftAssignment.builder()
                            .employeeUserId(targetUserId).shift(activeShift).effectiveFrom(LocalDate.now()).build()));

            EmployeeResponse response = userManagementService.setActiveStatus(targetUserId, true, actorEmail);

            assertEquals(activeShiftId.toString(), response.getShiftId());
            assertEquals("Day Shift", response.getShiftName());
        }
    }

    // ── HR Revert (employees:REVERT) ─────────────────────────────────────────────────────────────

    @Test
    void updateUser_journalsOnlyTheChangedRevertibleFields_withTheirPriorValues() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setFullName("New Name");
        req.setDepartmentId(newDepartmentId);
        userManagementService.updateUser(targetUserId, req, actorEmail);

        org.mockito.ArgumentCaptor<com.nforce.onehr.service.revert.RevertJournal.Entry> entry =
                org.mockito.ArgumentCaptor.forClass(com.nforce.onehr.service.revert.RevertJournal.Entry.class);
        verify(revertJournal).record(entry.capture());
        assertEquals("EMPLOYEE_FIELDS_UPDATED", entry.getValue().operationType());
        assertEquals(targetUserId, entry.getValue().subjectUserId());
        assertEquals(Set.of("fullName", "departmentId"), entry.getValue().before().keySet());
        assertEquals("Target User", entry.getValue().before().get("fullName"));
        assertEquals(currentDepartmentId, entry.getValue().before().get("departmentId"));
        assertEquals("New Name", entry.getValue().after().get("fullName"));
    }

    @Test
    void updateUser_withNothingRevertibleChanged_journalsNothing() {
        UpdateUserRequest req = new UpdateUserRequest();
        req.setFullName("Target User");
        userManagementService.updateUser(targetUserId, req, actorEmail);
        verify(revertJournal, never()).record(any());
    }

    @Test
    void restoreFieldBlockers_reportAnInactiveDepartment_aTakenEmail_andAnIneligibleManager() {
        when(userRepository.findById(targetUserId)).thenReturn(Optional.of(targetUser));
        newDepartment.setActive(false);
        when(userRepository.existsByEmailAndDeletedAtIsNull("old@test.com")).thenReturn(true);
        User manager = User.builder().id(newManagerId).email("m@test.com").active(true).build();
        when(userRepository.findById(newManagerId)).thenReturn(Optional.of(manager));
        when(effectivePermissionService.isEligibleReportingManager(manager)).thenReturn(false);

        List<String> blockers = userManagementService.restoreFieldBlockers(targetUserId,
                new java.util.LinkedHashMap<>(Map.of("departmentId", newDepartmentId.toString(), "email", "old@test.com",
                        "managerUserId", newManagerId.toString())));

        assertEquals(3, blockers.size(), blockers.toString());
        assertTrue(blockers.stream().anyMatch(b -> b.contains("inactive")));
        assertTrue(blockers.stream().anyMatch(b -> b.contains("old@test.com")));
        assertTrue(blockers.stream().anyMatch(b -> b.contains("reporting manager")));
    }

    @Test
    void undeleteAndReactivateBlockers_coverATakenEmailAndAnExitedEmployee() {
        targetUser.setDeletedAt(java.time.Instant.now());
        when(userRepository.findById(targetUserId)).thenReturn(Optional.of(targetUser));
        when(userRepository.existsByEmailAndDeletedAtIsNull("target@test.com")).thenReturn(true);
        assertTrue(userManagementService.undeleteBlockers(targetUserId).get(0).contains("Another account"));

        targetUser.setDeletedAt(null);
        when(employeeRepository.findExitedAt(targetUserId)).thenReturn(java.time.LocalDateTime.now());
        assertTrue(userManagementService.reactivateBlockers(targetUserId).get(0).contains("exit-processed"));
    }

    @Test
    void restoreFieldsForRevert_putsTheValuesBack_movesTheManagerThroughHistory_andSignsTheUserOut() {
        when(userRepository.findById(targetUserId)).thenReturn(Optional.of(targetUser));
        User manager = User.builder().id(currentManagerId).email("m@test.com").active(true).build();
        when(userRepository.findById(currentManagerId)).thenReturn(Optional.of(manager));
        when(effectivePermissionService.isEligibleReportingManager(manager)).thenReturn(true);
        User actor = User.builder().id(actorId).email(actorEmail).build();

        userManagementService.restoreFieldsForRevert(targetUserId,
                new java.util.LinkedHashMap<>(Map.of("fullName", "Old Name", "departmentId", newDepartmentId.toString(),
                        "managerUserId", currentManagerId.toString())), actor, "Edited the wrong employee");

        assertEquals("Old Name", targetEmployee.getFullName());
        assertEquals(newDepartment, targetEmployee.getDepartment());
        verify(historyRepository).closeCurrentEntry(eq(targetUserId), any());
        verify(historyRepository).save(argThat(h -> currentManagerId.equals(h.getManagerUserId()) && actorId.equals(h.getChangedBy())));
        assertEquals(4, targetUser.getTokenVersion());
        verify(forceLogoutBroadcaster).forceLogout(targetUserId);
        verify(revertJournal, never()).record(any());
    }
}
