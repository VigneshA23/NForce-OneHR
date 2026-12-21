package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.wfh.WfhBlackoutDtos;
import com.nforce.onehr.entity.AttendanceRequest;
import com.nforce.onehr.entity.Department;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.Location;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.entity.WfhBlackout;
import com.nforce.onehr.repository.AttendanceRequestRepository;
import com.nforce.onehr.repository.DepartmentRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LocationRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.repository.WfhBlackoutRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** WFH-06: blackout dates, who they cover, who may set them, and the flag on requests approved before one existed. */
@ExtendWith(MockitoExtension.class)
class WfhBlackoutServiceTest {

    @Mock private WfhBlackoutRepository blackoutRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private LocationRepository locationRepository;
    @Mock private AuditService auditService;
    @Mock private NotificationService notificationService;
    @Mock private AttendanceRequestRepository requestRepository;
    @Mock private AttendanceProperties attendanceProps;

    private WfhBlackoutService service;

    private final UUID deptEng = UUID.randomUUID();
    private final UUID deptOps = UUID.randomUUID();
    private final UUID locPune = UUID.randomUUID();
    private final UUID locGoa = UUID.randomUUID();
    private final UUID managerId = UUID.randomUUID();
    private User hr;
    private User manager;

    private LocalDate today() { return LocalDate.now(ZoneId.of("Asia/Kolkata")); }

    @BeforeEach
    void setUp() {
        EffectivePermissionService perms = SeedMatrix.permissionService(Map.of());
        service = new WfhBlackoutService(blackoutRepository, employeeRepository, userRepository, historyRepository, departmentRepository,
                locationRepository, perms, auditService, notificationService, requestRepository, attendanceProps,
                new AuditSnapshotSerializer(new com.fasterxml.jackson.databind.ObjectMapper()));
        hr = User.builder().id(UUID.randomUUID()).email("hr@test.com").roles(Set.of(SeedMatrix.role("HR_ADMIN"))).build();
        manager = User.builder().id(managerId).email("mgr@test.com").roles(Set.of(SeedMatrix.role("MANAGER"))).build();
        lenient().when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(hr));
        lenient().when(userRepository.findByEmail("mgr@test.com")).thenReturn(Optional.of(manager));
        lenient().when(attendanceProps.getZone()).thenReturn("Asia/Kolkata");
        lenient().when(blackoutRepository.save(any(WfhBlackout.class))).thenAnswer(inv -> {
            WfhBlackout b = inv.getArgument(0);
            if (b.getId() == null) b.setId(UUID.randomUUID());
            return b;
        });
        lenient().when(historyRepository.findByEffectiveToIsNull()).thenReturn(List.of());
        lenient().when(requestRepository.findByRequestTypeAndStatusAndRequestDateBetween(anyString(), anyString(), any(), any())).thenReturn(List.of());
    }

    private Employee emp(String name, UUID dept, UUID loc) {
        return Employee.builder().userId(UUID.randomUUID()).fullName(name).employeeCode(name)
                .department(Department.builder().id(dept).name("D").build()).location(Location.builder().id(loc).name("L").build()).build();
    }

    private WfhBlackout blackout(String type, UUID scope, LocalDate from, LocalDate to, String reason) {
        return WfhBlackout.builder().id(UUID.randomUUID()).scopeType(type).scopeId(scope).startDate(from).endDate(to).reason(reason).build();
    }

    private void givenBlackouts(WfhBlackout... all) {
        lenient().when(blackoutRepository.findByEndDateGreaterThanEqualAndStartDateLessThanEqual(any(), any())).thenReturn(List.of(all));
    }

    private AttendanceRequest approved(Employee e, LocalDate date) {
        return AttendanceRequest.builder().id(UUID.randomUUID()).employeeUserId(e.getUserId()).requestType("WFH").requestDate(date)
                .partialDayMode("FULL_DAY").status("APPROVED").build();
    }

    // ---------------------------------------------------------------- who a blackout covers

    @Test
    void anOrganisationBlackout_blocksEveryone_alocationOnlyThatLocation_aDepartmentOnlyThatDepartment() {
        LocalDate d = today().plusDays(20);
        givenBlackouts(blackout("ORGANISATION", null, d, d, "Audit week"),
                blackout("LOCATION", locGoa, d.plusDays(1), d.plusDays(1), "Goa client visit"),
                blackout("DEPARTMENT", deptOps, d.plusDays(2), d.plusDays(2), "Ops inventory"));
        Employee pune = emp("Pune Eng", deptEng, locPune);
        Employee goa = emp("Goa Eng", deptEng, locGoa);
        Employee ops = emp("Pune Ops", deptOps, locPune);
        List<LocalDate> three = List.of(d, d.plusDays(1), d.plusDays(2));

        assertEquals(Map.of(d, "Audit week"), service.blockedDates(pune, three));
        assertEquals(Map.of(d, "Audit week", d.plusDays(1), "Goa client visit"), service.blockedDates(goa, three));
        assertEquals(Map.of(d, "Audit week", d.plusDays(2), "Ops inventory"), service.blockedDates(ops, three));
    }

    @Test
    void noBlackouts_meansNothingIsBlocked() {
        givenBlackouts();
        assertTrue(service.blockedDates(emp("A", deptEng, locPune), List.of(today().plusDays(5))).isEmpty());
        assertTrue(service.blockedDates(emp("A", deptEng, locPune), List.of()).isEmpty());
    }

    @Test
    void anEmployeeWithNoRecord_isStillBlockedByAnOrganisationWideBlackout() {
        LocalDate d = today().plusDays(9);
        givenBlackouts(blackout("ORGANISATION", null, d, d, "Audit week"), blackout("LOCATION", locGoa, d, d, "Goa"));
        assertEquals(Map.of(d, "Audit week"), service.blockedDates(null, List.of(d)));
    }

    @Test
    void mine_listsTheBlackoutsThatApplyToTheCaller() {
        LocalDate d = today().plusDays(20);
        Employee me = emp("Me", deptEng, locPune);
        me.setUserId(manager.getId());
        when(employeeRepository.findById(manager.getId())).thenReturn(Optional.of(me));
        givenBlackouts(blackout("ORGANISATION", null, d, d, "Audit week"), blackout("LOCATION", locGoa, d, d, "Goa"));

        List<WfhBlackoutDtos.Window> out = service.mine("mgr@test.com", null, null);

        assertEquals(1, out.size());
        assertEquals("Audit week", out.get(0).reason());
        assertEquals("Whole organisation", out.get(0).scopeName());
    }

    // ---------------------------------------------------------------- HR manages them

    private WfhBlackoutDtos.Save save(String type, UUID scope, LocalDate from, LocalDate to, String reason) {
        return new WfhBlackoutDtos.Save(from, to, reason, type, scope);
    }

    @Test
    void onlyHrCanManageBlackouts() {
        LocalDate d = today().plusDays(5);
        assertThrows(AccessDeniedException.class, () -> service.create(save("ORGANISATION", null, d, d, "Audit"), "mgr@test.com"));
        assertThrows(AccessDeniedException.class, () -> service.list("mgr@test.com"));
        assertThrows(AccessDeniedException.class, () -> service.delete(UUID.randomUUID(), "mgr@test.com"));
        verify(blackoutRepository, never()).save(any());
    }

    @Test
    void theSameDatesForTheSameScope_cannotBeBlackedOutTwice() {
        LocalDate d = today().plusDays(5);
        WfhBlackout existing = blackout("ORGANISATION", null, d, d.plusDays(3), "christmas");
        existing.setId(UUID.randomUUID());
        when(blackoutRepository.findByEndDateGreaterThanEqualAndStartDateLessThanEqual(any(), any())).thenReturn(List.of(existing));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(save("organisation", null, d, d.plusDays(3), "christmas"), "hr@test.com"));

        assertEquals("A blackout for these dates and this scope already exists.", ex.getMessage());
        verify(blackoutRepository, never()).save(any());
    }

    @Test
    void sameDatesForADifferentScope_orADifferentRange_areStillAllowed() {
        LocalDate d = today().plusDays(5);
        WfhBlackout existing = blackout("DEPARTMENT", deptEng, d, d.plusDays(3), "christmas");
        existing.setId(UUID.randomUUID());
        when(blackoutRepository.findByEndDateGreaterThanEqualAndStartDateLessThanEqual(any(), any())).thenReturn(List.of(existing));

        service.create(save("organisation", null, d, d.plusDays(3), "christmas"), "hr@test.com");
        service.create(save("organisation", null, d, d.plusDays(4), "christmas"), "hr@test.com");

        verify(blackoutRepository, times(2)).save(any());
    }

    @Test
    void hr_createsAnOrganisationBlackout_andItIsAudited() {
        LocalDate d = today().plusDays(5);

        WfhBlackoutDtos.Blackout out = service.create(save("organisation", UUID.randomUUID(), d, d.plusDays(4), "  Audit week  "), "hr@test.com");

        assertEquals("ORGANISATION", out.scopeType());
        assertNull(out.scopeId(), "a whole-organisation blackout has no scope id");
        assertEquals("Audit week", out.reason());
        assertEquals("Whole organisation", out.scopeName());
        // The audit columns are JSONB: the state must be a valid JSON document (plain text made the insert fail and the save with it).
        org.mockito.ArgumentCaptor<String> after = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(auditService).log(eq(hr.getId()), eq("WFH_BLACKOUT_CREATED"), any(UUID.class), eq(null), after.capture());
        try {
            com.fasterxml.jackson.databind.JsonNode json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(after.getValue());
            assertEquals("Audit week", json.get("reason").asText());
            assertEquals("ORGANISATION", json.get("scopeType").asText());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new AssertionError("the audit state is not valid JSON: " + after.getValue(), e);
        }
    }

    @Test
    void aLocationOrDepartmentBlackout_needsAnExistingOne() {
        LocalDate d = today().plusDays(5);
        when(locationRepository.existsById(locGoa)).thenReturn(false);
        assertThrows(IllegalArgumentException.class, () -> service.create(save("LOCATION", locGoa, d, d, "x"), "hr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.create(save("LOCATION", null, d, d, "x"), "hr@test.com"));
        when(departmentRepository.existsById(deptOps)).thenReturn(true);
        when(departmentRepository.findById(deptOps)).thenReturn(Optional.of(Department.builder().id(deptOps).name("Operations").build()));
        WfhBlackoutDtos.Blackout out = service.create(save("DEPARTMENT", deptOps, d, d, "Inventory"), "hr@test.com");
        assertEquals("Operations", out.scopeName());
    }

    @Test
    void aBlackoutNeedsAReason_aSensibleRange_andACurrentDate() {
        LocalDate d = today().plusDays(5);
        assertThrows(IllegalArgumentException.class, () -> service.create(save("ORGANISATION", null, d, d, "   "), "hr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.create(save("ORGANISATION", null, d, d.minusDays(1), "x"), "hr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.create(save("ORGANISATION", null, today().minusDays(3), today().minusDays(1), "x"), "hr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.create(save("PLANET", null, d, d, "x"), "hr@test.com"));
        verify(blackoutRepository, never()).save(any());
    }

    @Test
    void hr_updatesAndRemoves() {
        LocalDate d = today().plusDays(5);
        WfhBlackout existing = blackout("ORGANISATION", null, d, d, "Audit");
        when(blackoutRepository.findById(existing.getId())).thenReturn(Optional.of(existing));

        WfhBlackoutDtos.Blackout out = service.update(existing.getId(), save("ORGANISATION", null, d, d.plusDays(2), "Audit and close"), "hr@test.com");
        assertEquals(d.plusDays(2), out.endDate());
        assertEquals("Audit and close", out.reason());
        assertEquals(hr.getId(), existing.getUpdatedBy());

        service.delete(existing.getId(), "hr@test.com");
        verify(blackoutRepository).delete(existing);
        verify(auditService).log(eq(hr.getId()), eq("WFH_BLACKOUT_REMOVED"), eq(existing.getId()), anyString(), eq(null));
    }

    // ---------------------------------------------------------------- requests already approved

    @Test
    void creatingABlackout_flagsApprovedDaysToTheirManager_andCancelsNothing() {
        LocalDate d = today().plusDays(10);
        Employee asha = emp("Asha", deptEng, locPune);
        Employee ben = emp("Ben", deptEng, locPune);
        Employee goa = emp("Goa Person", deptEng, locGoa);
        AttendanceRequest a = approved(asha, d);
        AttendanceRequest b = approved(ben, d.plusDays(1));
        AttendanceRequest g = approved(goa, d);
        when(requestRepository.findByRequestTypeAndStatusAndRequestDateBetween(eq("WFH"), eq("APPROVED"), any(), any())).thenReturn(List.of(a, b, g));
        when(employeeRepository.findAllById(any())).thenReturn(List.of(asha, ben, goa));
        when(historyRepository.findByEffectiveToIsNull()).thenReturn(List.of(
                EmployeeManagerHistory.builder().employeeUserId(asha.getUserId()).managerUserId(managerId).build(),
                EmployeeManagerHistory.builder().employeeUserId(ben.getUserId()).managerUserId(managerId).build()));
        when(locationRepository.existsById(locPune)).thenReturn(true);
        when(locationRepository.findById(locPune)).thenReturn(Optional.of(Location.builder().id(locPune).name("Pune").build()));

        WfhBlackoutDtos.Blackout out = service.create(save("LOCATION", locPune, d, d.plusDays(1), "Audit week"), "hr@test.com");

        assertEquals(2, out.flaggedCount(), "the Goa request is outside the blackout's location");
        verify(notificationService).send(eq(managerId), eq("ATTENDANCE"), eq("Approved Work From Home on blackout dates"),
                contains("2 approved Work From Home days"), any());
        verify(notificationService, times(1)).send(any(), anyString(), anyString(), anyString(), anyString());
        verify(requestRepository, never()).save(any());
        assertEquals("APPROVED", a.getStatus());
        assertEquals("APPROVED", b.getStatus());
    }

    @Test
    void noApprovedDaysAffected_meansNoNotification() {
        LocalDate d = today().plusDays(10);
        service.create(save("ORGANISATION", null, d, d, "Audit"), "hr@test.com");
        verifyNoInteractions(notificationService);
    }

    @Test
    void flagged_aManagerSeesTheirTeamOnly_hrSeesAll() {
        LocalDate d = today().plusDays(10);
        Employee asha = emp("Asha", deptEng, locPune);
        Employee other = emp("Other", deptEng, locPune);
        AttendanceRequest mine = approved(asha, d);
        AttendanceRequest elsewhere = approved(other, d);
        elsewhere.setAssignedApproverId(UUID.randomUUID());
        WfhBlackout bo = blackout("ORGANISATION", null, d, d, "Audit week");
        givenBlackouts(bo);
        when(requestRepository.findByRequestTypeAndStatusAndRequestDateBetween(eq("WFH"), eq("APPROVED"), any(), any())).thenReturn(List.of(mine, elsewhere));
        when(employeeRepository.findAllById(any())).thenReturn(List.of(asha, other));
        when(historyRepository.findByEffectiveToIsNull()).thenReturn(List.of(
                EmployeeManagerHistory.builder().employeeUserId(asha.getUserId()).managerUserId(managerId).build()));

        List<WfhBlackoutDtos.Flagged> forManager = service.flagged("mgr@test.com");
        List<WfhBlackoutDtos.Flagged> forHr = service.flagged("hr@test.com");

        assertEquals(List.of("Asha"), forManager.stream().map(WfhBlackoutDtos.Flagged::employeeName).toList());
        assertEquals("Audit week", forManager.get(0).reason());
        assertEquals(2, forHr.size());
    }

    @Test
    void flagged_ignoresApprovedDaysOutsideTheBlackoutOrOutsideItsScope() {
        LocalDate d = today().plusDays(10);
        Employee goa = emp("Goa Person", deptEng, locGoa);
        AttendanceRequest inGoa = approved(goa, d);
        AttendanceRequest before = approved(goa, d.minusDays(3));
        givenBlackouts(blackout("LOCATION", locPune, d, d, "Pune only"));
        when(requestRepository.findByRequestTypeAndStatusAndRequestDateBetween(eq("WFH"), eq("APPROVED"), any(), any())).thenReturn(List.of(inGoa, before));
        when(employeeRepository.findAllById(any())).thenReturn(List.of(goa));

        assertTrue(service.flagged("hr@test.com").isEmpty());
    }
}
