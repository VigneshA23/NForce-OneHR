package com.nforce.onehr.service;

import com.nforce.onehr.dto.attendance.WorkingDaySchedule;
import com.nforce.onehr.dto.wfh.WfhAnchorDtos;
import com.nforce.onehr.entity.AttendanceRequest;
import com.nforce.onehr.entity.Department;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.Location;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.entity.WfhAnchorRule;
import com.nforce.onehr.repository.AttendanceRequestRepository;
import com.nforce.onehr.repository.DepartmentRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LocationRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.repository.WfhAnchorRuleRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.security.SeedMatrix;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** WFH-05: anchor day rules (who they cover, who may set them) and the weekly roster. */
@ExtendWith(MockitoExtension.class)
class WfhAnchorServiceTest {

    @Mock private WfhAnchorRuleRepository ruleRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private LocationRepository locationRepository;
    @Mock private AuditService auditService;
    @Mock private WorkingDayService workingDayService;
    @Mock private AttendanceRequestRepository requestRepository;
    @Mock private LeaveRequestRepository leaveRequestRepository;

    private WfhAnchorService service;

    private final UUID managerId = UUID.randomUUID();
    private final UUID deptId = UUID.randomUUID();
    private final UUID locId = UUID.randomUUID();
    private final Department dept = Department.builder().id(deptId).name("Engineering").build();
    private final Location loc = Location.builder().id(locId).name("Pune").build();
    private User manager;
    private User hr;

    @BeforeEach
    void setUp() {
        EffectivePermissionService perms = SeedMatrix.permissionService(Map.of());
        service = new WfhAnchorService(ruleRepository, employeeRepository, userRepository, historyRepository, departmentRepository,
                locationRepository, perms, auditService, workingDayService, requestRepository, leaveRequestRepository,
                new AuditSnapshotSerializer(new com.fasterxml.jackson.databind.ObjectMapper()));
        manager = User.builder().id(managerId).email("mgr@test.com").roles(Set.of(SeedMatrix.role("MANAGER"))).build();
        hr = User.builder().id(UUID.randomUUID()).email("hr@test.com").roles(Set.of(SeedMatrix.role("HR_ADMIN"))).build();
        lenient().when(userRepository.findByEmail("mgr@test.com")).thenReturn(Optional.of(manager));
        lenient().when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(hr));
        lenient().when(ruleRepository.save(any(WfhAnchorRule.class))).thenAnswer(inv -> {
            WfhAnchorRule r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
        lenient().when(ruleRepository.findByScopeTypeAndScopeId(any(), any())).thenReturn(Optional.empty());
        lenient().when(historyRepository.findByEffectiveToIsNull()).thenReturn(List.of());
    }

    private Employee emp(String name, String mode) {
        return Employee.builder().userId(UUID.randomUUID()).fullName(name).employeeCode(name).workMode(mode)
                .department(dept).location(loc).build();
    }

    private void givenManagerOf(Employee e, UUID mgr) {
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(e.getUserId())).thenReturn(Optional.of(
                EmployeeManagerHistory.builder().employeeUserId(e.getUserId()).managerUserId(mgr).build()));
    }

    private WfhAnchorRule rule(String type, UUID scope, DayOfWeek... days) {
        WfhAnchorRule r = WfhAnchorRule.builder().id(UUID.randomUUID()).scopeType(type).scopeId(scope)
                .anchorDays(WfhAnchorRule.join(Set.of(days))).build();
        lenient().when(ruleRepository.findByScopeTypeAndScopeId(type, scope)).thenReturn(Optional.of(r));
        return r;
    }

    // ---------------------------------------------------------------- which rule applies

    @Test
    void teamRule_beatsDepartment_beatsLocation() {
        Employee e = emp("Asha", "HYBRID");
        givenManagerOf(e, managerId);
        rule(WfhAnchorRule.LOCATION, locId, DayOfWeek.FRIDAY);
        assertEquals(Set.of(DayOfWeek.FRIDAY), service.resolve(e).orElseThrow().days());

        rule(WfhAnchorRule.DEPARTMENT, deptId, DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY);
        assertEquals(Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), service.resolve(e).orElseThrow().days());

        rule(WfhAnchorRule.TEAM, managerId, DayOfWeek.TUESDAY, DayOfWeek.THURSDAY);
        WfhAnchorService.Resolved r = service.resolve(e).orElseThrow();
        assertEquals(Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), r.days());
        assertEquals(WfhAnchorRule.TEAM, r.scopeType());
    }

    @Test
    void remoteEmployees_areExempt_onsiteAndHybridFollowTheRule() {
        rule(WfhAnchorRule.DEPARTMENT, deptId, DayOfWeek.TUESDAY);
        LocalDate tue = LocalDate.of(2027, 1, 5);
        assertEquals(DayOfWeek.TUESDAY, tue.getDayOfWeek());

        assertFalse(service.isAnchorDay(emp("Remote", "REMOTE"), tue));
        assertTrue(service.isAnchorDay(emp("Hybrid", "HYBRID"), tue));
        assertTrue(service.isAnchorDay(emp("Onsite", "ONSITE"), tue));
        assertFalse(service.isAnchorDay(emp("Hybrid", "HYBRID"), tue.plusDays(1)));
        assertNull(service.anchorDayNames(emp("Remote", "REMOTE")));
        assertEquals("Tuesday", service.anchorDayNames(emp("Hybrid", "HYBRID")));
    }

    @Test
    void noRule_meansNoAnchorDays() {
        assertFalse(service.isAnchorDay(emp("Asha", "HYBRID"), LocalDate.of(2027, 1, 5)));
        assertTrue(service.anchorDatesOf(emp("Asha", "HYBRID"), List.of(LocalDate.of(2027, 1, 5))).isEmpty());
    }

    @Test
    void anchorDatesOf_picksTheMatchingDates_inOrder() {
        rule(WfhAnchorRule.DEPARTMENT, deptId, DayOfWeek.TUESDAY, DayOfWeek.THURSDAY);
        LocalDate mon = LocalDate.of(2027, 1, 4);
        List<LocalDate> week = List.of(mon, mon.plusDays(1), mon.plusDays(2), mon.plusDays(3), mon.plusDays(4));

        assertEquals(List.of(mon.plusDays(1), mon.plusDays(3)), service.anchorDatesOf(emp("Asha", "HYBRID"), week));
    }

    // ---------------------------------------------------------------- who may set rules

    @Test
    void aManager_setsOfficeDaysForTheirOwnTeam_andItIsAudited() {
        when(userRepository.existsById(managerId)).thenReturn(true);
        when(employeeRepository.findById(managerId)).thenReturn(Optional.empty());
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of());

        WfhAnchorDtos.Rule out = service.save(new WfhAnchorDtos.SaveRule("TEAM", managerId, List.of("thursday", "TUESDAY")), "mgr@test.com");

        assertEquals(List.of("TUESDAY", "THURSDAY"), out.days());
        verify(auditService).log(eq(manager.getId()), eq("WFH_ANCHOR_RULE_SAVED"), any(UUID.class), eq(null), eq("{\"anchorDays\":\"TUESDAY,THURSDAY\"}"));
    }

    @Test
    void aManager_cannotSetAnotherTeam_aDepartment_orALocation() {
        for (String[] bad : new String[][]{{"TEAM", UUID.randomUUID().toString()}, {"DEPARTMENT", deptId.toString()}, {"LOCATION", locId.toString()}}) {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> service.save(new WfhAnchorDtos.SaveRule(bad[0], UUID.fromString(bad[1]), List.of("MONDAY")), "mgr@test.com"));
            assertTrue(ex.getMessage().contains("your own team"), ex.getMessage());
        }
        verify(ruleRepository, never()).save(any());
    }

    @Test
    void theTeamDropdown_listsOnlyTheManagersOwnTeam_butEveryTeamForHr() {
        UUID otherManager = UUID.randomUUID();
        Employee mine = emp("Mine", "HYBRID"), theirs = emp("Theirs", "HYBRID");
        givenManagerOf(mine, managerId);
        givenManagerOf(theirs, otherManager);
        when(historyRepository.findByEffectiveToIsNull()).thenReturn(List.of(
                com.nforce.onehr.entity.EmployeeManagerHistory.builder().employeeUserId(mine.getUserId()).managerUserId(managerId).build(),
                com.nforce.onehr.entity.EmployeeManagerHistory.builder().employeeUserId(theirs.getUserId()).managerUserId(otherManager).build()));
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of(mine, theirs));
        when(employeeRepository.findById(any())).thenReturn(Optional.empty());

        WfhAnchorDtos.Scopes asManager = service.scopes("mgr@test.com");
        assertEquals(List.of(managerId), asManager.teams().stream().map(WfhAnchorDtos.ScopeOption::id).toList());
        assertTrue(asManager.departments().isEmpty() && asManager.locations().isEmpty());

        WfhAnchorDtos.Scopes asHr = service.scopes("hr@test.com");
        assertEquals(2, asHr.teams().size());
    }

    @Test
    void aManagerWhoAlsoConfiguresShifts_isStillLimitedToTheirOwnTeam() {
        EffectivePermissionService perms = SeedMatrix.permissionService(Map.of("SHIFT_MANAGER",
                Map.of("attendance_requests:APPROVE", "TEAM", "organization_shifts:CONFIGURE", "ALL")));
        WfhAnchorService svc = new WfhAnchorService(ruleRepository, employeeRepository, userRepository, historyRepository, departmentRepository,
                locationRepository, perms, auditService, workingDayService, requestRepository, leaveRequestRepository,
                new AuditSnapshotSerializer(new com.fasterxml.jackson.databind.ObjectMapper()));
        User shiftManager = User.builder().id(UUID.randomUUID()).email("shift@test.com").roles(Set.of(com.nforce.onehr.entity.Role.builder().code("SHIFT_MANAGER").build())).build();
        when(userRepository.findByEmail("shift@test.com")).thenReturn(Optional.of(shiftManager));
        lenient().when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of());

        WfhAnchorDtos.Scopes scopes = svc.scopes("shift@test.com");

        assertEquals(List.of(shiftManager.getId()), scopes.teams().stream().map(WfhAnchorDtos.ScopeOption::id).toList());
        assertTrue(scopes.departments().isEmpty() && scopes.locations().isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> svc.save(new WfhAnchorDtos.SaveRule("TEAM", managerId, List.of("MONDAY")), "shift@test.com"));
    }

    @Test
    void hr_setsAnyScope_andReplacesAnExistingRuleInPlace() {
        when(departmentRepository.existsById(deptId)).thenReturn(true);
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(dept));
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of(emp("A", "HYBRID"), emp("B", "REMOTE")));
        WfhAnchorRule existing = rule(WfhAnchorRule.DEPARTMENT, deptId, DayOfWeek.MONDAY);

        WfhAnchorDtos.Rule out = service.save(new WfhAnchorDtos.SaveRule("DEPARTMENT", deptId, List.of("WEDNESDAY")), "hr@test.com");

        assertEquals(existing.getId(), out.id());
        assertEquals(List.of("WEDNESDAY"), out.days());
        assertEquals("Engineering", out.scopeName());
        assertEquals(2, out.memberCount());
        verify(auditService).log(eq(hr.getId()), eq("WFH_ANCHOR_RULE_SAVED"), eq(existing.getId()), eq("{\"anchorDays\":\"MONDAY\"}"), eq("{\"anchorDays\":\"WEDNESDAY\"}"));
    }

    @Test
    void days_mustBeRealAndBetweenOneAndSix() {
        assertThrows(IllegalArgumentException.class, () -> WfhAnchorService.parseDays(List.of()));
        assertThrows(IllegalArgumentException.class, () -> WfhAnchorService.parseDays(List.of("FUNDAY")));
        assertThrows(IllegalArgumentException.class, () -> WfhAnchorService.parseDays(
                List.of("MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY")));
        assertEquals(Set.of(DayOfWeek.MONDAY), WfhAnchorService.parseDays(List.of(" monday ", "MONDAY")));
    }

    @Test
    void aScopeThatDoesNotExist_isRefused() {
        when(departmentRepository.existsById(deptId)).thenReturn(false);
        assertThrows(IllegalArgumentException.class, () -> service.save(new WfhAnchorDtos.SaveRule("DEPARTMENT", deptId, List.of("MONDAY")), "hr@test.com"));
    }

    @Test
    void aManager_seesOnlyTheirOwnTeamRule_hrSeesAll() {
        WfhAnchorRule mine = rule(WfhAnchorRule.TEAM, managerId, DayOfWeek.TUESDAY);
        WfhAnchorRule other = rule(WfhAnchorRule.DEPARTMENT, deptId, DayOfWeek.MONDAY);
        when(ruleRepository.findAll()).thenReturn(List.of(mine, other));
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of());
        when(employeeRepository.findById(managerId)).thenReturn(Optional.empty());
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(dept));

        assertEquals(1, service.list("mgr@test.com").size());
        assertEquals(2, service.list("hr@test.com").size());
    }

    @Test
    void delete_followsTheSameScopeRules() {
        WfhAnchorRule dep = rule(WfhAnchorRule.DEPARTMENT, deptId, DayOfWeek.MONDAY);
        when(ruleRepository.findById(dep.getId())).thenReturn(Optional.of(dep));

        assertThrows(IllegalArgumentException.class, () -> service.delete(dep.getId(), "mgr@test.com"));
        verify(ruleRepository, never()).delete(any());

        service.delete(dep.getId(), "hr@test.com");
        verify(ruleRepository).delete(dep);
        verify(auditService).log(eq(hr.getId()), eq("WFH_ANCHOR_RULE_REMOVED"), eq(dep.getId()), eq("{\"anchorDays\":\"MONDAY\"}"), eq(null));
    }

    // ---------------------------------------------------------------- mine

    @Test
    void mine_saysExemptForRemote_andTheDaysForOthers() {
        Employee remote = emp("Rem", "REMOTE");
        remote.setUserId(manager.getId());
        when(employeeRepository.findById(manager.getId())).thenReturn(Optional.of(remote));
        WfhAnchorDtos.Mine m = service.mine("mgr@test.com");
        assertTrue(m.exempt());
        assertTrue(m.days().isEmpty());

        Employee hybrid = emp("Hyb", "HYBRID");
        hybrid.setUserId(manager.getId());
        when(employeeRepository.findById(manager.getId())).thenReturn(Optional.of(hybrid));
        rule(WfhAnchorRule.DEPARTMENT, deptId, DayOfWeek.TUESDAY);
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(dept));
        WfhAnchorDtos.Mine m2 = service.mine("mgr@test.com");
        assertFalse(m2.exempt());
        assertEquals(List.of("TUESDAY"), m2.days());
        assertEquals("Engineering", m2.scopeName());
    }

    // ---------------------------------------------------------------- the weekly roster

    private final LocalDate mon = LocalDate.of(2027, 1, 4);

    private void workingDays(Employee e, LocalDate... off) {
        Set<LocalDate> days = new java.util.HashSet<>();
        for (int i = 0; i < 5; i++) days.add(mon.plusDays(i));
        days.removeAll(Set.of(off));
        lenient().when(workingDayService.computeExpectedWorkingDaysBulk(org.mockito.ArgumentMatchers.anyList(), any(), any())).thenAnswer(inv -> {
            Map<UUID, WorkingDaySchedule> m = new java.util.HashMap<>();
            for (Employee x : (List<Employee>) inv.getArgument(0)) {
                m.put(x.getUserId(), WorkingDaySchedule.builder().employeeUserId(x.getUserId()).workingDates(x == e ? days : allWeek()).build());
            }
            return m;
        });
    }

    private Set<LocalDate> allWeek() {
        Set<LocalDate> days = new java.util.HashSet<>();
        for (int i = 0; i < 5; i++) days.add(mon.plusDays(i));
        return days;
    }

    private AttendanceRequest wfhRow(Employee e, LocalDate d, String status, String fraction) {
        return AttendanceRequest.builder().id(UUID.randomUUID()).employeeUserId(e.getUserId()).requestType("WFH")
                .requestDate(d).status(status).wfhDayFraction(new BigDecimal(fraction)).build();
    }

    @Test
    void roster_showsOfficeWfhLeaveOffAndRemote_perMemberAndDay_withHeadcounts() {
        Employee asha = emp("Asha", "HYBRID");
        Employee ben = emp("Ben", "ONSITE");
        Employee cara = emp("Cara", "REMOTE");
        for (Employee e : List.of(asha, ben, cara)) givenManagerOf(e, managerId);
        when(historyRepository.findByEffectiveToIsNull()).thenReturn(List.of(
                EmployeeManagerHistory.builder().employeeUserId(asha.getUserId()).managerUserId(managerId).build(),
                EmployeeManagerHistory.builder().employeeUserId(ben.getUserId()).managerUserId(managerId).build(),
                EmployeeManagerHistory.builder().employeeUserId(cara.getUserId()).managerUserId(managerId).build()));
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of(asha, ben, cara, emp("Outsider", "HYBRID")));
        when(employeeRepository.findById(managerId)).thenReturn(Optional.empty());
        WfhAnchorRule team = rule(WfhAnchorRule.TEAM, managerId, DayOfWeek.TUESDAY, DayOfWeek.THURSDAY);
        when(ruleRepository.findAll()).thenReturn(List.of(team));
        // Ben is on leave Wednesday (a non-working date for him once leave is applied)
        LocalDate wed = mon.plusDays(2);
        workingDays(ben, wed);
        when(requestRepository.findByEmployeeUserIdInAndRequestTypeAndRequestDateBetween(anyCollection(), eq("WFH"), any(), any()))
                .thenReturn(List.of(wfhRow(asha, mon.plusDays(2), "APPROVED", "1.00"),
                        wfhRow(asha, mon.plusDays(3), "PENDING", "1.00"),
                        wfhRow(asha, mon, "REJECTED", "1.00"),
                        wfhRow(ben, mon.plusDays(4), "APPROVED", "0.50")));
        LeaveRequest leave = LeaveRequest.builder().employeeUserId(ben.getUserId()).startDate(wed).endDate(wed).build();
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(anyCollection(), eq("APPROVED"), any(), any()))
                .thenReturn(List.of(leave));

        WfhAnchorDtos.Roster r = service.roster(mon.plusDays(3), "TEAM", managerId, "mgr@test.com");

        assertEquals(mon, r.weekStart());
        assertEquals(mon.plusDays(6), r.weekEnd());
        assertEquals(List.of("Asha", "Ben", "Cara"), r.members().stream().map(WfhAnchorDtos.Member::name).toList());
        List<String> ashaWeek = r.members().get(0).cells().stream().map(WfhAnchorDtos.Cell::status).toList();
        assertEquals(List.of("OFFICE", "OFFICE", "WFH", "WFH_PENDING", "OFFICE", "OFF", "OFF"), ashaWeek);
        assertEquals(List.of("OFFICE", "OFFICE", "LEAVE", "OFFICE", "WFH", "OFF", "OFF"),
                r.members().get(1).cells().stream().map(WfhAnchorDtos.Cell::status).toList());
        assertEquals("REMOTE", r.members().get(2).cells().get(0).status());
        // anchor flags: Tuesday and Thursday for the covered members, never for the remote one
        assertTrue(r.members().get(0).cells().get(1).anchor());
        assertFalse(r.members().get(0).cells().get(2).anchor());
        assertFalse(r.members().get(2).cells().get(1).anchor());
        assertEquals(List.of(false, true, false, true, false, false, false), r.days().stream().map(WfhAnchorDtos.RosterDay::anchor).toList());
        assertEquals(List.of("TUESDAY", "THURSDAY"), r.anchorDays());
        // Wednesday: Asha WFH, Ben on leave, Cara remote -> office 0, wfh 1
        WfhAnchorDtos.Occupancy w = r.occupancy().get(2);
        assertEquals(0, BigDecimal.ZERO.compareTo(w.office()));
        assertEquals(0, BigDecimal.ONE.compareTo(w.wfh()));
        assertEquals(1, w.leave());
        assertEquals(1, w.remote());
        assertEquals(3, w.total());
        // Thursday: a pending request still counts in the office until it is approved
        assertEquals(0, new BigDecimal("2").compareTo(r.occupancy().get(3).office()));
        // Friday: Ben's half day at home
        WfhAnchorDtos.Occupancy fri = r.occupancy().get(4);
        assertEquals(0, new BigDecimal("1.5").compareTo(fri.office()));
        assertEquals(0, new BigDecimal("0.5").compareTo(fri.wfh()));
    }

    @Test
    void roster_aManagerGetsOwnTeam_andCannotAskForAnother() {
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of());
        when(ruleRepository.findAll()).thenReturn(List.of());
        when(employeeRepository.findById(managerId)).thenReturn(Optional.empty());

        WfhAnchorDtos.Roster own = service.roster(mon, null, null, "mgr@test.com");
        assertEquals(managerId, own.scopeId());
        assertEquals("TEAM", own.scopeType());

        assertThrows(IllegalArgumentException.class, () -> service.roster(mon, "TEAM", UUID.randomUUID(), "mgr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.roster(mon, "DEPARTMENT", deptId, "mgr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.roster(mon, "ALL", null, "mgr@test.com"));
    }

    @Test
    void roster_hrCanShowEveryone_aDepartment_butMustChooseOne() {
        when(employeeRepository.findAllActiveWithDetails()).thenReturn(List.of());
        when(ruleRepository.findAll()).thenReturn(List.of());
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(dept));

        assertEquals("Everyone", service.roster(mon, null, null, "hr@test.com").scopeName());
        assertEquals("Engineering", service.roster(mon, "DEPARTMENT", deptId, "hr@test.com").scopeName());
        assertThrows(IllegalArgumentException.class, () -> service.roster(mon, "DEPARTMENT", null, "hr@test.com"));
    }
}
