package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.attendance.WfhPolicyDto;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.entity.WfhPolicy;
import com.nforce.onehr.repository.AssignmentRuleAssignmentRepository;
import com.nforce.onehr.repository.AssignmentRuleRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.repository.WfhPolicyAllocationRepository;
import com.nforce.onehr.repository.WfhPolicyRepository;
import com.nforce.onehr.service.assignment.AssignmentDomain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** WFH-01 and WFH-02: the policies themselves: the seeded default, validation, several policies, one default, safe deletion. */
@ExtendWith(MockitoExtension.class)
class WfhPolicyServiceTest {

    @Mock private WfhPolicyRepository wfhPolicyRepository;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private WfhPolicyResolver resolver;
    @Mock private WfhPolicyAllocationRepository allocationRepository;
    @Mock private AssignmentRuleRepository ruleRepository;
    @Mock private AssignmentRuleAssignmentRepository ruleAssignmentRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private AttendanceProperties attendanceProperties;

    private WfhPolicyService service;
    private WfhPolicy stored;
    private final UUID actorId = UUID.randomUUID();
    private final String actorEmail = "hr@test.com";

    @BeforeEach
    void setUp() {
        service = new WfhPolicyService(wfhPolicyRepository, userRepository, auditService, auditSnapshot, resolver, allocationRepository,
                ruleRepository, ruleAssignmentRepository, employeeRepository, attendanceProperties);
        stored = WfhPolicy.legacyDefault();
        stored.setId(UUID.randomUUID());
        lenient().when(wfhPolicyRepository.findByDefaultPolicyTrue()).thenReturn(Optional.of(stored));
        lenient().when(wfhPolicyRepository.findById(stored.getId())).thenReturn(Optional.of(stored));
        lenient().when(wfhPolicyRepository.findByNameIgnoreCase(any())).thenReturn(Optional.empty());
        lenient().when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));
        lenient().when(wfhPolicyRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(wfhPolicyRepository.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
        lenient().when(attendanceProperties.getZone()).thenReturn("Asia/Kolkata");
    }

    private WfhPolicyDto valid(String name) {
        WfhPolicyDto d = service.getDefault();
        d.setId(null);
        d.setName(name);
        return d;
    }

    private WfhPolicy another(String name) {
        WfhPolicy p = WfhPolicy.legacyDefault();
        p.setId(UUID.randomUUID());
        p.setName(name);
        p.setDefaultPolicy(false);
        lenient().when(wfhPolicyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        return p;
    }

    // ── WFH-01 ──

    @Test
    void theDefaultReproducesTheOldConstants() {
        WfhPolicyDto d = service.getDefault();

        assertEquals(0, new BigDecimal("2").compareTo(d.getLimitPerMonth()));
        assertNull(d.getLimitPerWeek());
        assertNull(d.getLimitPerYear());
        assertEquals(2, d.getNoticeDays());
        assertEquals("CALENDAR", d.getNoticeDayType());
        assertEquals(0, d.getBackDatedDays());
        assertEquals(List.of("FULL_DAY", "FIRST_HALF", "SECOND_HALF"), d.getAllowedModes());
        assertEquals("MANAGER_APPROVAL", d.getApprovalMode());
        assertTrue(d.getRestrictedWeekdays().isEmpty());
        assertEquals("BLOCK", d.getOverLimitBehaviour());
    }

    @Test
    void update_savesEveryRule_andAuditsTheChange() {
        WfhPolicyDto d = valid("Default WFH policy");
        d.setLimitPerWeek(new BigDecimal("1.5"));
        d.setLimitPerMonth(null);
        d.setLimitPerYear(new BigDecimal("20"));
        d.setNoticeDays(3);
        d.setNoticeDayType("WORKING");
        d.setBackDatedDays(2);
        d.setAllowedModes(List.of("FULL_DAY"));
        d.setApprovalMode("AUTO_APPROVE_WITHIN_LIMITS");
        d.setRestrictedWeekdays(List.of("MONDAY", "FRIDAY"));
        d.setRestrictDayBeforeHoliday(true);
        d.setRestrictDayAfterHoliday(true);
        d.setOverLimitBehaviour("ALLOW_WITH_JUSTIFICATION");

        WfhPolicyDto saved = service.update(stored.getId(), d, actorEmail);

        assertEquals(0, new BigDecimal("1.5").compareTo(saved.getLimitPerWeek()));
        assertNull(saved.getLimitPerMonth(), "a blank limit stays blank, meaning unlimited");
        assertEquals(List.of("FULL_DAY"), saved.getAllowedModes());
        assertEquals(List.of("MONDAY", "FRIDAY"), saved.getRestrictedWeekdays());
        assertEquals("WORKING", saved.getNoticeDayType());
        assertEquals(actorId, stored.getUpdatedBy());
        verify(auditService).log(eq(actorId), eq("WFH_POLICY_UPDATED"), eq(stored.getId()), any(), any());
    }

    @Test
    void limitsMustBeWholeOrHalfDays() {
        WfhPolicyDto d = valid("X");
        d.setLimitPerMonth(new BigDecimal("1.25"));

        assertThrows(IllegalArgumentException.class, () -> service.update(stored.getId(), d, actorEmail));
        verify(wfhPolicyRepository, never()).save(any());
    }

    @Test
    void atLeastOneDurationMustBeAllowed() {
        WfhPolicyDto d = valid("X");
        d.setAllowedModes(List.of());
        assertThrows(IllegalArgumentException.class, () -> service.update(stored.getId(), d, actorEmail));
        d.setAllowedModes(List.of("QUARTER_DAY"));
        assertThrows(IllegalArgumentException.class, () -> service.update(stored.getId(), d, actorEmail));
    }

    @Test
    void partialDaySettingsAreValidatedAndSaved() {
        WfhPolicyDto d = valid("X");
        d.setPartialDayAllowedModes(List.of());
        assertThrows(IllegalArgumentException.class, () -> service.update(stored.getId(), d, actorEmail));
        d.setPartialDayAllowedModes(List.of("HALF_SHIFT"));
        assertThrows(IllegalArgumentException.class, () -> service.update(stored.getId(), d, actorEmail));
        d.setPartialDayAllowedModes(List.of("LATE_ARRIVE", "LEAVING_EARLY"));
        d.setPartialDayMonthlyMinutes(-5);
        assertThrows(IllegalArgumentException.class, () -> service.update(stored.getId(), d, actorEmail));

        d.setPartialDayMonthlyMinutes(180);
        d.setPartialDayNoticeDays(3);
        WfhPolicyDto saved = service.update(stored.getId(), d, actorEmail);

        assertEquals(180, saved.getPartialDayMonthlyMinutes());
        assertEquals(3, saved.getPartialDayNoticeDays());
        assertEquals(List.of("LATE_ARRIVE", "LEAVING_EARLY"), saved.getPartialDayAllowedModes());
        d.setPartialDayMonthlyMinutes(null);
        assertNull(service.update(stored.getId(), d, actorEmail).getPartialDayMonthlyMinutes());
    }

    @Test
    void unknownWeekdaysAreRejected_andRestrictingEveryDayIsRefused() {
        WfhPolicyDto d = valid("X");
        d.setRestrictedWeekdays(List.of("FUNDAY"));
        assertThrows(IllegalArgumentException.class, () -> service.update(stored.getId(), d, actorEmail));

        d.setRestrictedWeekdays(List.of("MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"));
        assertThrows(IllegalArgumentException.class, () -> service.update(stored.getId(), d, actorEmail));
        verify(wfhPolicyRepository, never()).save(any());
    }

    @Test
    void weekdaysAreStoredInCalendarOrderWhateverOrderTheyArrive() {
        WfhPolicyDto d = valid("X");
        d.setRestrictedWeekdays(List.of("friday", "monday"));

        assertEquals(List.of("MONDAY", "FRIDAY"), service.update(stored.getId(), d, actorEmail).getRestrictedWeekdays());
    }

    // ── WFH-02: several policies ──

    @Test
    void create_addsASecondPolicy_thatIsNeverTheDefault() {
        WfhPolicyDto d = valid("Contractors");
        d.setLimitPerMonth(null);

        WfhPolicyDto created = service.create(d, actorEmail);

        assertEquals("Contractors", created.getName());
        assertNull(created.getLimitPerMonth(), "unlimited for contractors");
        assertFalse(created.isDefaultPolicy(), "only makeDefault changes which policy is the default");
        verify(auditService).log(eq(actorId), eq("WFH_POLICY_CREATED"), any(), any(), any());
    }

    @Test
    void policyNamesAreUnique_ignoringCase() {
        WfhPolicy clash = another("Contractors");
        when(wfhPolicyRepository.findByNameIgnoreCase("contractors")).thenReturn(Optional.of(clash));

        assertThrows(IllegalArgumentException.class, () -> service.create(valid("contractors"), actorEmail));
        verify(wfhPolicyRepository, never()).save(any());
    }

    @Test
    void renamingAPolicyToItsOwnName_isNotAClash() {
        when(wfhPolicyRepository.findByNameIgnoreCase("Default WFH policy")).thenReturn(Optional.of(stored));

        assertEquals("Default WFH policy", service.update(stored.getId(), valid("Default WFH policy"), actorEmail).getName());
    }

    @Test
    void list_showsEveryPolicyWithItsEmployeeCount() {
        WfhPolicy india = another("Full-time India");
        when(wfhPolicyRepository.findAllByOrderByDefaultPolicyDescNameAsc()).thenReturn(List.of(stored, india));
        UUID e1 = UUID.randomUUID();
        when(employeeRepository.findDirectoryRows()).thenReturn(List.<Object[]>of(new Object[]{e1, "A", "NF-1"}));
        when(resolver.countByPolicy(any(), any())).thenReturn(Map.of(india.getId(), 7L));

        List<WfhPolicyDto> list = service.list();

        assertEquals(2, list.size());
        assertEquals(0L, list.get(0).getEmployeeCount());
        assertEquals(7L, list.get(1).getEmployeeCount());
    }

    @Test
    void makeDefault_movesTheDefaultInOrder_soThereIsNeverTwo() {
        WfhPolicy india = another("Full-time India");

        WfhPolicyDto d = service.makeDefault(india.getId(), actorEmail);

        assertTrue(d.isDefaultPolicy());
        assertFalse(stored.isDefaultPolicy());
        InOrder order = inOrder(wfhPolicyRepository);
        order.verify(wfhPolicyRepository).saveAndFlush(stored);   // the old default is released first
        order.verify(wfhPolicyRepository).save(india);
    }

    // ── safe deletion ──

    @Test
    void theDefaultPolicyCannotBeDeleted() {
        assertThrows(IllegalStateException.class, () -> service.delete(stored.getId(), actorEmail));
        verify(wfhPolicyRepository, never()).delete(any());
    }

    @Test
    void aPolicyWithIndividualAssignmentsCannotBeDeleted() {
        WfhPolicy india = another("Full-time India");
        when(allocationRepository.countByPolicyId(india.getId())).thenReturn(3L);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.delete(india.getId(), actorEmail));
        assertTrue(ex.getMessage().contains("3 individual assignment"));
    }

    @Test
    void aPolicyThatARuleOrRuleHistoryPointsAtIsKept() {
        WfhPolicy india = another("Full-time India");
        when(ruleRepository.existsByDomainAndTargetId(AssignmentDomain.WFH_POLICY, india.getId())).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> service.delete(india.getId(), actorEmail));

        when(ruleRepository.existsByDomainAndTargetId(AssignmentDomain.WFH_POLICY, india.getId())).thenReturn(false);
        when(ruleAssignmentRepository.existsByDomainAndTargetId(AssignmentDomain.WFH_POLICY, india.getId())).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> service.delete(india.getId(), actorEmail));
        verify(wfhPolicyRepository, never()).delete(any());
    }

    @Test
    void anUnusedPolicyCanBeDeleted_andItIsAudited() {
        WfhPolicy india = another("Unused");

        service.delete(india.getId(), actorEmail);

        verify(wfhPolicyRepository).delete(india);
        verify(auditService).log(eq(actorId), eq("WFH_POLICY_DELETED"), eq(india.getId()), any(), eq(null));
    }

    @Test
    void effectivePolicyFor_asksTheResolverForTheDate() {
        UUID employee = UUID.randomUUID();
        LocalDate date = LocalDate.of(2026, 12, 10);
        when(resolver.resolve(employee, date)).thenReturn(new WfhPolicyResolver.Resolution(stored, "DEFAULT", null));

        assertSame(stored, service.effectivePolicyFor(employee, date));
    }
}
