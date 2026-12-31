package com.nforce.onehr.service;

import com.nforce.onehr.dto.ProfileResponse;
import com.nforce.onehr.dto.UpdateProfileRequest;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Pure Mockito unit tests — same approach as the rest of this epic's service tests. Scoped to
 *  the US-C15/US-C21 addition (panNumber/uanNumber/esiNumber) only, not a full ProfileService
 *  suite (no pre-existing test file to extend — this is the first one). */
@ExtendWith(MockitoExtension.class)
class ProfileServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private AttendanceService attendanceService;
    @Mock private EffectivePermissionService effectivePermissionService;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private ProfileChangeRequestService profileChangeRequestService;
    @Mock private NotificationService notificationService;

    @InjectMocks private ProfileService service;

    private final UUID userId = UUID.randomUUID();
    private final String email = "employee@test.com";

    private User user() {
        return User.builder().id(userId).email(email).active(true).build();
    }

    private Employee employee() {
        return Employee.builder().userId(userId).fullName("Test Employee")
                .panNumber("ABCDE1234F").uanNumber("123456789012").esiNumber("3112345678901234")
                .build();
    }

    @BeforeEach
    void setUp() {
        lenient().when(userRepository.findByEmail(email)).thenReturn(Optional.of(user()));
        lenient().when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(profileChangeRequestService.hasPending(any())).thenReturn(false);
    }

    @Test
    void getProfile_masksPanUanEsi() {
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(employee()));

        ProfileResponse resp = service.getProfile(email);

        assertEquals("•••• •••• 234F", resp.getPanNumber());
        assertEquals("•••• •••• 9012", resp.getUanNumber());
        assertEquals("•••• •••• •••• 1234", resp.getEsiNumber());
    }

    @Test
    void updateProfile_panIsTrimmedAndUppercased_andWaitsForApproval() {
        Employee emp = employee();
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(emp));
        UpdateProfileRequest req = new UpdateProfileRequest();
        req.setPanNumber(" fghij5678k ");

        service.updateProfile(email, req);

        assertEquals("ABCDE1234F", emp.getPanNumber()); // unchanged until HR approves
        verify(profileChangeRequestService).submit(userId, java.util.Collections.singletonMap("panNumber", "ABCDE1234F"),
                java.util.Map.of("panNumber", "FGHIJ5678K"));
    }

    @Test
    void updateProfile_statutoryFieldsAreViewOnlyForTheEmployee() {
        Employee emp = employee();
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(emp));
        UpdateProfileRequest req = new UpdateProfileRequest();
        req.setUanNumber(" 987654321098 ");
        req.setEsiNumber(" abc123 ");
        req.setPfEnabled(!emp.isPfEnabled());
        req.setEsiEnabled(!emp.isEsiEnabled());
        req.setPfNumber("PF-NEW");
        req.setPfRegistrationDate(java.time.LocalDate.of(2020, 1, 1));
        req.setNameAsPerPf("Someone Else");
        req.setProfessionalTaxNumber("PT-NEW");
        boolean pf = emp.isPfEnabled(), esi = emp.isEsiEnabled();
        String uan = emp.getUanNumber(), esiNo = emp.getEsiNumber(), pfNo = emp.getPfNumber(), pt = emp.getProfessionalTaxNumber();
        java.time.LocalDate pfDate = emp.getPfRegistrationDate();
        String pfName = emp.getNameAsPerPf();

        service.updateProfile(email, req);

        assertEquals(pf, emp.isPfEnabled());
        assertEquals(esi, emp.isEsiEnabled());
        assertEquals(uan, emp.getUanNumber());
        assertEquals(esiNo, emp.getEsiNumber());
        assertEquals(pfNo, emp.getPfNumber());
        assertEquals(pfDate, emp.getPfRegistrationDate());
        assertEquals(pfName, emp.getNameAsPerPf());
        assertEquals(pt, emp.getProfessionalTaxNumber());
    }

    @Test
    void updateProfile_fieldsOmitted_leavesExistingValuesUntouched() {
        Employee emp = employee();
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(emp));
        UpdateProfileRequest req = new UpdateProfileRequest(); // no statutory fields set

        service.updateProfile(email, req);

        assertEquals("ABCDE1234F", emp.getPanNumber());
        assertEquals("123456789012", emp.getUanNumber());
        assertEquals("3112345678901234", emp.getEsiNumber());
    }

    @Test
    void getProfileForViewer_withoutSensitiveAccess_nullsOutPanUanEsi() {
        UUID viewerId = UUID.randomUUID();
        User viewer = User.builder().id(viewerId).email("manager@test.com").build();
        when(userRepository.findByEmail("manager@test.com")).thenReturn(Optional.of(viewer));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user()));
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(employee()));
        when(effectivePermissionService.hasAuthority(viewer, "employee_sensitive:VIEW:ALL")).thenReturn(false);

        ProfileResponse resp = service.getProfileForViewer("manager@test.com", userId);

        assertNull(resp.getPanNumber());
        assertNull(resp.getUanNumber());
        assertNull(resp.getEsiNumber());
    }

    @Test
    void getProfileForViewer_withSensitiveAccess_showsMaskedPanUanEsi() {
        UUID viewerId = UUID.randomUUID();
        User viewer = User.builder().id(viewerId).email("hr@test.com").build();
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(viewer));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user()));
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(employee()));
        when(effectivePermissionService.hasAuthority(viewer, "employee_sensitive:VIEW:ALL")).thenReturn(true);

        ProfileResponse resp = service.getProfileForViewer("hr@test.com", userId);

        assertNotNull(resp.getPanNumber());
        assertNotNull(resp.getUanNumber());
        assertNotNull(resp.getEsiNumber());
    }

    // ── HR corrects an employee's personal details ──

    private final UUID hrId = UUID.randomUUID();

    private com.nforce.onehr.dto.HrPersonalDetailsRequest hrRequest(String marital) {
        com.nforce.onehr.dto.HrPersonalDetailsRequest r = new com.nforce.onehr.dto.HrPersonalDetailsRequest();
        r.setFirstName("Asha");
        r.setLastName("Rao");
        r.setGender("Female");
        r.setMaritalStatus(marital);
        r.setDateOfBirth(java.time.LocalDate.of(1994, 5, 2));
        return r;
    }

    private Employee asha() {
        return Employee.builder().userId(userId).firstName("Asha").lastName("Rao").fullName("Asha Rao").gender("Female")
                .maritalStatus("Single").dateOfBirth(java.time.LocalDate.of(1994, 5, 2)).build();
    }

    @Test
    void hrUpdate_correctsMaritalStatus_auditsFieldNamesOnly_andTellsTheEmployee() {
        Employee emp = asha();
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(hrId).email("hr@test.com").build()));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user()));
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(emp));
        when(auditSnapshot.toJson(any())).thenAnswer(inv -> inv.getArgument(0).toString());

        ProfileResponse resp = service.updatePersonalDetailsByHr("hr@test.com", userId, hrRequest("Married"));

        assertEquals("Married", emp.getMaritalStatus());
        assertEquals("Married", resp.getMaritalStatus());
        verify(auditService).log(eq(hrId), eq("EMPLOYEE_PERSONAL_DETAILS_UPDATED"), eq(userId), isNull(),
                eq("{changedFields=Marital status}"));
        verify(notificationService).send(eq(userId), eq("PROFILE_UPDATED_BY_HR"), any(), eq("HR updated your marital status."), any());
    }

    @Test
    void hrUpdate_withNothingChanged_writesNothing() {
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(hrId).email("hr@test.com").build()));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user()));
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(asha()));

        service.updatePersonalDetailsByHr("hr@test.com", userId, hrRequest("Single"));

        verify(employeeRepository, never()).save(any());
        verifyNoInteractions(auditService, notificationService);
    }

    @Test
    void hrUpdate_refusesUnknownValues_andAFutureBirthDate_andRecomputesTheFullName() {
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(hrId).email("hr@test.com").build()));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user()));
        Employee emp = asha();
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(emp));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");

        assertThrows(IllegalArgumentException.class, () -> service.updatePersonalDetailsByHr("hr@test.com", userId, hrRequest("Engaged")));
        com.nforce.onehr.dto.HrPersonalDetailsRequest future = hrRequest("Single");
        future.setDateOfBirth(java.time.LocalDate.now().plusDays(1));
        assertThrows(IllegalArgumentException.class, () -> service.updatePersonalDetailsByHr("hr@test.com", userId, future));

        com.nforce.onehr.dto.HrPersonalDetailsRequest renamed = hrRequest("");
        renamed.setMiddleName("K");
        service.updatePersonalDetailsByHr("hr@test.com", userId, renamed);
        assertEquals("Asha K Rao", emp.getFullName());
        assertNull(emp.getMaritalStatus(), "a blank value clears it");
    }

    @Test
    void aNewBirthDateMustMeetTheMinimumAge_forHrAndForTheEmployee_butOneOnRecordIsLeftAlone() {
        when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(hrId).email("hr@test.com").build()));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user()));
        Employee emp = asha();
        when(employeeRepository.findById(userId)).thenReturn(Optional.of(emp));
        java.time.LocalDate tooYoung = java.time.LocalDate.now().minusYears(17);

        com.nforce.onehr.dto.HrPersonalDetailsRequest byHr = hrRequest("Single");
        byHr.setDateOfBirth(tooYoung);
        assertThrows(IllegalArgumentException.class, () -> service.updatePersonalDetailsByHr("hr@test.com", userId, byHr));

        UpdateProfileRequest own = new UpdateProfileRequest();
        own.setDateOfBirth(tooYoung);
        assertThrows(IllegalArgumentException.class, () -> service.updateProfile(email, own));
        own.setDateOfBirth(java.time.LocalDate.now().plusDays(1));
        assertThrows(IllegalArgumentException.class, () -> service.updateProfile(email, own));
        assertEquals(java.time.LocalDate.of(1994, 5, 2), emp.getDateOfBirth());

        // The forms resend the date with every other edit, so an old record that breaks the rule must stay editable.
        emp.setDateOfBirth(tooYoung);
        own.setDateOfBirth(tooYoung);
        own.setPhone("9876543210");
        service.updateProfile(email, own);
        assertEquals("9876543210", emp.getPhone());
    }

    @Test
    void hrUpdate_valuesMatchIgnoringCase_andAnUntouchedOldValueIsKept() {
        assertEquals("Male", ProfileService.allowedValue("MALE", null, ProfileService.GENDERS, "Gender"));
        assertEquals("Married", ProfileService.allowedValue(" married ", null, ProfileService.MARITAL_STATUSES, "Marital status"));
        assertEquals("M", ProfileService.allowedValue("M", "M", ProfileService.GENDERS, "Gender"), "an old value HR didn't change");
        assertNull(ProfileService.allowedValue("", "Male", ProfileService.GENDERS, "Gender"));
        assertThrows(IllegalArgumentException.class, () -> ProfileService.allowedValue("M", "Male", ProfileService.GENDERS, "Gender"));
    }
}
