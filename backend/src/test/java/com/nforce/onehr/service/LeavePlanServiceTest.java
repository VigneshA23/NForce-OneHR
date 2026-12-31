package com.nforce.onehr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.LeavePlanDtos;
import com.nforce.onehr.dto.LeavePlanDtos.CreatePlanRequest;
import org.mockito.ArgumentCaptor;
import com.nforce.onehr.dto.LeavePlanDtos.SaveVersionRequest;
import com.nforce.onehr.dto.LeavePlanDtos.TypeRuleRequest;
import com.nforce.onehr.entity.LeavePlan;
import com.nforce.onehr.entity.LeavePlanTypeRule;
import com.nforce.onehr.entity.LeavePlanVersion;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AssignmentRuleAssignmentRepository;
import com.nforce.onehr.repository.AssignmentRuleRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeavePlanAllocationRepository;
import com.nforce.onehr.repository.LeavePlanRepository;
import com.nforce.onehr.repository.LeavePlanTypeEligibilityRepository;
import com.nforce.onehr.repository.LeavePlanTypeOverrideRepository;
import com.nforce.onehr.repository.LeavePlanTypeRuleRepository;
import com.nforce.onehr.repository.LeavePlanVersionRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** LV-01: plan versions on a timeline, unchanged saves, closed years, and the plan safeguards. */
@ExtendWith(MockitoExtension.class)
class LeavePlanServiceTest {

    @Mock private LeavePlanRepository planRepo;
    @Mock private LeavePlanVersionRepository versionRepo;
    @Mock private LeavePlanTypeRuleRepository ruleRepo;
    @Mock private com.nforce.onehr.repository.LeavePlanTypeClubbingRepository clubbingRepo;
    @Mock private LeavePlanTypeEligibilityRepository eligibilityRepo;
    @Mock private LeavePlanTypeOverrideRepository overrideRepo;
    @Mock private LeavePlanAllocationRepository allocationRepo;
    @Mock private AssignmentRuleRepository assignmentRuleRepo;
    @Mock private AssignmentRuleAssignmentRepository ruleAssignmentRepo;
    @Mock private LeaveTypeRepository typeRepo;
    @Mock private EmployeeRepository employeeRepo;
    @Mock private UserRepository userRepo;
    @Mock private LeavePlanRuleService planRuleService;
    @Mock private LeaveAccrualService accrual;
    @Mock private AuditService audit;
    @Mock private com.nforce.onehr.repository.LeaveRequestRepository leaveRequestRepo;

    private LeavePlanService service;
    /** The real "today" decides which years are closed, so dates are relative to it. */
    private final int year = LocalDate.now(ZoneId.of(new AttendanceProperties().getZone())).getYear();
    private final User hr = User.builder().id(UUID.randomUUID()).email("hr@test.com").build();
    private final LeaveType paid = LeaveType.builder().id(UUID.randomUUID()).code("PAID").name("Paid Leave").build();
    private final LeaveType unpaid = LeaveType.builder().id(UUID.randomUUID()).code("UNPAID").name("Unpaid Leave").classification("UNPAID").build();
    private final LeavePlan plan = LeavePlan.builder().id(UUID.randomUUID()).name("Full-time India").orgDefault(true).build();
    private final List<LeavePlanVersion> versions = new ArrayList<>();
    private final List<LeavePlanTypeRule> rules = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new LeavePlanService(planRepo, versionRepo, ruleRepo, clubbingRepo, eligibilityRepo, overrideRepo, allocationRepo, assignmentRuleRepo,
                ruleAssignmentRepo, typeRepo, employeeRepo, userRepo, planRuleService, accrual, audit,
                new AuditSnapshotSerializer(new ObjectMapper()), new AttendanceProperties(), leaveRequestRepo);
        lenient().when(userRepo.findByEmail("hr@test.com")).thenReturn(Optional.of(hr));
        lenient().when(planRepo.findById(plan.getId())).thenReturn(Optional.of(plan));
        lenient().when(planRepo.findAllByOrderByNameAsc()).thenReturn(List.of(plan));
        lenient().when(typeRepo.findById(any())).thenAnswer(inv -> List.of(paid, unpaid).stream()
                .filter(t -> t.getId().equals(inv.getArgument(0))).findFirst());
        lenient().when(planRuleService.catalogForAll()).thenReturn(new LeavePlanCatalog(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), null));
        lenient().when(versionRepo.findByPlanIdOrderByEffectiveFromAsc(plan.getId())).thenAnswer(inv -> versions.stream()
                .sorted(Comparator.comparing(LeavePlanVersion::getEffectiveFrom)).toList());
        lenient().when(versionRepo.save(any())).thenAnswer(inv -> store(inv.getArgument(0)));
        lenient().when(versionRepo.saveAndFlush(any())).thenAnswer(inv -> store(inv.getArgument(0)));
        lenient().when(ruleRepo.save(any())).thenAnswer(inv -> {
            LeavePlanTypeRule r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            rules.add(r);
            return r;
        });
        lenient().when(ruleRepo.findByVersionId(any())).thenAnswer(inv -> rules.stream()
                .filter(r -> r.getVersionId().equals(inv.getArgument(0))).toList());
        lenient().doAnswer(inv -> {
            List<LeavePlanTypeRule> gone = new ArrayList<>(inv.<Iterable<LeavePlanTypeRule>>getArgument(0) instanceof List<?> l
                    ? (List<LeavePlanTypeRule>) l : List.of());
            rules.removeAll(gone);
            return null;
        }).when(ruleRepo).deleteAll(any());
    }

    private LeavePlanVersion store(LeavePlanVersion v) {
        if (v.getId() == null) v.setId(UUID.randomUUID());
        if (!versions.contains(v)) versions.add(v);
        return v;
    }

    private LeavePlanVersion version(int n, LocalDate from, LocalDate to, String paidDays) {
        LeavePlanVersion v = store(LeavePlanVersion.builder().planId(plan.getId()).version(n).effectiveFrom(from).effectiveTo(to).build());
        rules.add(LeavePlanTypeRule.builder().id(UUID.randomUUID()).versionId(v.getId()).leaveTypeId(paid.getId())
                .days(new BigDecimal(paidDays)).build());
        return v;
    }

    private List<TypeRuleRequest> paidDays(String days) {
        return List.of(new TypeRuleRequest(paid.getId(), new BigDecimal(days), "YEARLY", false, null, null, null, null));
    }

    private BigDecimal paidDaysIn(LeavePlanVersion v) {
        return rules.stream().filter(r -> r.getVersionId().equals(v.getId())).findFirst().orElseThrow().getDays();
    }

    private LocalDate jan1() {
        return LocalDate.of(year, 1, 1);
    }

    @Test
    void savingFromADate_endsTheVersionItStartsIn_andOpensANewOne() {
        LeavePlanVersion v1 = version(1, jan1(), null, "15");
        service.saveVersion(plan.getId(), new SaveVersionRequest(LocalDate.of(year, 7, 1), paidDays("18"), false), "hr@test.com");

        assertEquals(LocalDate.of(year, 6, 30), v1.getEffectiveTo());
        LeavePlanVersion v2 = versions.stream().filter(v -> v.getVersion() == 2).findFirst().orElseThrow();
        assertEquals(LocalDate.of(year, 7, 1), v2.getEffectiveFrom());
        assertNull(v2.getEffectiveTo());
        assertEquals(0, new BigDecimal("18").compareTo(paidDaysIn(v2)));
        assertEquals(0, new BigDecimal("15").compareTo(paidDaysIn(v1))); // history untouched
        verify(audit).log(eq(hr.getId()), eq("LEAVE_PLAN_VERSION_SAVED"), eq(plan.getId()), any(), any());
        verify(accrual, never()).reconcile(any(), any(), anyBoolean()); // credited months keep their days unless asked
    }

    @Test
    void savingAVersion_recordsTheEmployeesOnThePlan_asTheAuditEntrysAffectedEmployees() {
        version(1, jan1(), null, "15");
        UUID asha = UUID.randomUUID(), ben = UUID.randomUUID();
        when(planRuleService.catalogForAll()).thenReturn(new LeavePlanCatalog(Map.of(plan.getId(), plan), Map.of(), Map.of(), Map.of(), Map.of(), null));
        when(employeeRepo.findLeaveProfiles()).thenReturn(List.of(
                new com.nforce.onehr.dto.LeaveEmployeeProfile(asha, null, null, null, null, null, null, true, null),
                new com.nforce.onehr.dto.LeaveEmployeeProfile(ben, null, null, null, null, null, null, true, null)));

        service.saveVersion(plan.getId(), new SaveVersionRequest(LocalDate.of(year, 7, 1), paidDays("18"), false), "hr@test.com");

        org.mockito.ArgumentCaptor<String> after = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(audit).log(eq(hr.getId()), eq("LEAVE_PLAN_VERSION_SAVED"), eq(plan.getId()), any(), after.capture());
        List<java.util.UUID> recorded = AuditTargetResolver.recordedIds(after.getValue());
        assertNotNull(recorded);
        assertEquals(java.util.Set.of(asha, ben), new java.util.HashSet<>(recorded));
    }

    private SaveVersionRequest update(LeavePlanVersion v, List<TypeRuleRequest> rules, boolean recredit) {
        return new SaveVersionRequest(null, rules, recredit, LeavePlanService.MODE_UPDATE, v.getId());
    }

    private SaveVersionRequest create(LocalDate from, LeavePlanVersion base, List<TypeRuleRequest> rules) {
        return new SaveVersionRequest(from, rules, false, LeavePlanService.MODE_CREATE, base.getId());
    }

    /** The plan is the org default: every employee listed is on it, unless allocated to another plan. */
    private void employees(UUID... ids) {
        when(employeeRepo.findLeaveProfiles()).thenReturn(java.util.Arrays.stream(ids)
                .map(id -> new com.nforce.onehr.dto.LeaveEmployeeProfile(id, null, null, null, null, null, null, true, null)).toList());
    }

    private final LeavePlan otherPlan = LeavePlan.builder().id(UUID.randomUUID()).name("Interns").build();

    private LeavePlanCatalog catalogWith(Map<UUID, List<com.nforce.onehr.entity.LeavePlanAllocation>> allocations) {
        return new LeavePlanCatalog(Map.of(plan.getId(), plan, otherPlan.getId(), otherPlan), Map.of(), Map.of(), allocations, Map.of(), null);
    }

    @Test
    void updatingAVersion_changesItsRulesInPlace_andReCreditsOnlyThisPlansEmployees() {
        LeavePlanVersion v1 = version(1, jan1(), null, "15");
        UUID onPlan = UUID.randomUUID(), elsewhere = UUID.randomUUID();
        employees(onPlan, elsewhere);
        when(planRuleService.catalogForAll()).thenReturn(catalogWith(Map.of(elsewhere, List.of(
                com.nforce.onehr.entity.LeavePlanAllocation.builder().employeeUserId(elsewhere).planId(otherPlan.getId())
                        .effectiveFrom(jan1()).build()))));

        service.saveVersion(plan.getId(), update(v1, paidDays("20"), true), "hr@test.com");

        assertEquals(1, versions.size());
        assertEquals(jan1(), v1.getEffectiveFrom());
        assertNull(v1.getEffectiveTo());
        assertEquals(0, new BigDecimal("20").compareTo(paidDaysIn(v1)));
        // "re-credit" from 1 Jan also resets migrated balances — of this plan's employees only.
        verify(accrual).reconcile(java.util.Set.of(onPlan), jan1(), true);
    }

    @Test
    void aPastVersion_cantBeUpdated_andANewVersionCantStartOnAnotherVersionsFirstDay() {
        LocalDate today = LocalDate.now(ZoneId.of(new AttendanceProperties().getZone()));
        org.junit.jupiter.api.Assumptions.assumeTrue(today.getDayOfYear() > 2, "needs a past version this leave year");
        LeavePlanVersion past = version(1, jan1(), today.minusDays(1), "15");
        version(2, today, null, "15");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.saveVersion(plan.getId(), update(past, paidDays("20"), false), "hr@test.com"));
        assertTrue(ex.getMessage().contains("in the past"), ex.getMessage());

        ex = assertThrows(IllegalArgumentException.class,
                () -> service.saveVersion(plan.getId(), create(today, past, paidDays("20")), "hr@test.com"));
        assertTrue(ex.getMessage().contains("update it instead"), ex.getMessage());
        assertEquals(0, new BigDecimal("15").compareTo(paidDaysIn(past)));
    }

    @Test
    void aVersionInsertedBeforeAScheduledOne_endsWhereTheScheduledOneBegins_andVersionsAreNumberedByDate() {
        LeavePlanVersion first = version(1, jan1(), LocalDate.of(year, 12, 31), "15");
        LeavePlanVersion next = version(2, LocalDate.of(year + 1, 1, 1), null, "15");
        service.saveVersion(plan.getId(), create(LocalDate.of(year, 7, 1), first, paidDays("18")), "hr@test.com");
        LeavePlanVersion inserted = versions.stream().filter(v -> v.getEffectiveFrom().equals(LocalDate.of(year, 7, 1))).findFirst().orElseThrow();
        assertEquals(LocalDate.of(year, 12, 31), inserted.getEffectiveTo());
        assertNull(next.getEffectiveTo());
        assertEquals(List.of(1, 2, 3), List.of(first.getVersion(), inserted.getVersion(), next.getVersion()));
        // The scheduled version still had the old 15 days, so the change is carried into it.
        assertEquals(0, new BigDecimal("18").compareTo(paidDaysIn(next)));
    }

    @Test
    void aChangeIsCarriedIntoLaterVersions_exceptWhereTheyChangedThatSettingThemselves() {
        LeavePlanVersion current = version(1, jan1(), LocalDate.of(year, 12, 31), "15");
        LeavePlanVersion ownDays = version(2, LocalDate.of(year + 1, 1, 1), null, "20");
        List<TypeRuleRequest> carryForward = List.of(new TypeRuleRequest(paid.getId(), new BigDecimal("18"), "YEARLY", true,
                new BigDecimal("5"), 12, null, null));

        LeavePlanDtos.VersionImpact impact = service.previewVersion(plan.getId(), update(current, carryForward, false));
        assertEquals(List.of("Days per year", "Carry forward"), impact.changes().stream().map(LeavePlanDtos.RuleChange::setting).toList());
        assertEquals("Off", impact.changes().get(1).before());
        assertEquals("On: max 5 days, expires after 12 months", impact.changes().get(1).after());
        LeavePlanDtos.LaterVersionChange later = impact.laterVersions().get(0);
        assertEquals(List.of("Paid Leave: Carry forward"), later.applied());
        assertEquals(List.of("Paid Leave: Days per year (v2 has its own)"), later.kept());

        service.saveVersion(plan.getId(), update(current, carryForward, false), "hr@test.com");
        LeavePlanTypeRule next = rules.stream().filter(r -> r.getVersionId().equals(ownDays.getId())).findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("20").compareTo(next.getDays()), "v2 keeps its own days");
        assertTrue(next.isCarryForwardEnabled(), "and gets the carry-forward");
        assertEquals(0, new BigDecimal("5").compareTo(next.getCarryForwardMaxDays()));
        assertEquals(0, new BigDecimal("18").compareTo(paidDaysIn(current)));
    }

    @Test
    void aTypeAddedOrRemoved_isAddedToOrRemovedFromLaterVersionsToo() {
        LeavePlanVersion current = version(1, jan1(), LocalDate.of(year, 12, 31), "15");
        LeavePlanVersion next = version(2, LocalDate.of(year + 1, 1, 1), null, "20");
        List<TypeRuleRequest> withUnpaid = List.of(
                new TypeRuleRequest(paid.getId(), new BigDecimal("15"), "YEARLY", false, null, null, null, null),
                new TypeRuleRequest(unpaid.getId(), null, null, false, null, null, null, null));
        service.saveVersion(plan.getId(), update(current, withUnpaid, false), "hr@test.com");
        assertTrue(rules.stream().anyMatch(r -> r.getVersionId().equals(next.getId()) && r.getLeaveTypeId().equals(unpaid.getId())));

        List<TypeRuleRequest> unpaidOnly = List.of(new TypeRuleRequest(unpaid.getId(), null, null, false, null, null, null, null));
        service.saveVersion(plan.getId(), update(current, unpaidOnly, false), "hr@test.com");
        assertTrue(rules.stream().noneMatch(r -> r.getVersionId().equals(next.getId()) && r.getLeaveTypeId().equals(paid.getId())),
                "Paid Leave left the plan, from v1 on");
    }

    @Test
    void deletingAScheduledVersion_letsThePreviousOneRunOn_onlyScheduledOnesCanBeDeleted() {
        LeavePlanVersion current = version(1, jan1(), LocalDate.of(year, 12, 31), "15");
        LeavePlanVersion scheduled = version(2, LocalDate.of(year + 1, 1, 1), null, "20");
        when(versionRepo.findById(any())).thenAnswer(inv -> versions.stream().filter(v -> v.getId().equals(inv.getArgument(0))).findFirst());
        doAnswer(inv -> versions.remove(inv.<LeavePlanVersion>getArgument(0))).when(versionRepo).delete(any());

        assertThrows(IllegalArgumentException.class, () -> service.deleteVersion(current.getId(), "hr@test.com"));
        service.deleteVersion(scheduled.getId(), "hr@test.com");

        assertEquals(List.of(current), versions);
        assertNull(current.getEffectiveTo());
        verify(audit).log(eq(hr.getId()), eq("LEAVE_PLAN_VERSION_DELETED"), eq(plan.getId()), any(), any());
    }

    @Test
    void thePreview_countsThisPlansEmployeesAndTheirLeaveOfTheChangedTypes_andSavesNothing() {
        LeavePlanVersion v1 = version(1, jan1(), null, "15");
        UUID e = UUID.randomUUID();
        employees(e);
        when(planRuleService.catalogForAll()).thenReturn(catalogWith(Map.of()));
        when(leaveRequestRepo.countForPlanChange(eq(java.util.Set.of(e)), eq(java.util.Set.of(paid.getId())), eq("PENDING"), eq(jan1()), any())).thenReturn(2L);
        when(leaveRequestRepo.countForPlanChange(eq(java.util.Set.of(e)), eq(java.util.Set.of(paid.getId())), eq("APPROVED"), eq(jan1()), any())).thenReturn(5L);

        LeavePlanDtos.VersionImpact impact = service.previewVersion(plan.getId(), update(v1, paidDays("20"), false));

        assertEquals("UPDATE", impact.action());
        assertEquals(1, impact.version());
        assertEquals(jan1(), impact.effectiveFrom());
        assertEquals(List.of(new LeavePlanDtos.RuleChange("Paid Leave", "Days per year", "15", "20")), impact.changes());
        assertEquals(1, impact.employees());
        assertEquals(2, impact.pendingLeave());
        assertEquals(5, impact.approvedLeave());
        assertTrue(impact.affectsPast());
        assertEquals(0, new BigDecimal("15").compareTo(paidDaysIn(v1)));
        verify(audit, never()).log(any(), any(), any(), any(), any());
    }

    @Test
    void everyCanonicalSettingBelongsToOneCarriedUnit() {
        java.util.Set<String> covered = new java.util.HashSet<>();
        LeavePlanService.RULE_UNITS.forEach(u -> covered.addAll(u.keys()));
        java.util.Set<String> keys = new java.util.TreeSet<>(service.canonicalByType(paidDays("15")).get(paid.getId()).keySet());
        keys.removeAll(List.of("leaveTypeCode", "minHours")); // derived, not set by HR
        keys.removeAll(covered);
        assertEquals(java.util.Set.of(), keys, "settings no unit carries into later versions");
    }

    @Test
    void unchangedRules_createNothing() {
        version(1, jan1(), null, "15");
        service.saveVersion(plan.getId(), new SaveVersionRequest(LocalDate.of(year, 7, 1), paidDays("15.00"), true), "hr@test.com");
        assertEquals(1, versions.size());
        verify(audit, never()).log(any(), eq("LEAVE_PLAN_VERSION_SAVED"), any(), any(), any());
        verify(accrual, never()).reconcile(any(), any(), anyBoolean());
    }

    @Test
    void closedLeaveYears_cantBeChanged() {
        version(1, jan1(), null, "15");
        assertThrows(IllegalArgumentException.class, () -> service.saveVersion(plan.getId(),
                new SaveVersionRequest(LocalDate.of(year - 1, 12, 1), paidDays("18"), false), "hr@test.com"));
    }

    @Test
    void rules_needDaysForPaidTypes_noCarryForwardForUnpaid_andEachTypeOnce() {
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(
                List.of(new TypeRuleRequest(paid.getId(), null, "YEARLY", false, null, null, null, null))));
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(
                List.of(new TypeRuleRequest(unpaid.getId(), null, null, true, null, null, null, null))));
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(
                new TypeRuleRequest(paid.getId(), BigDecimal.TEN, null, false, null, null, null, null),
                new TypeRuleRequest(paid.getId(), BigDecimal.ONE, null, false, null, null, null, null))));
        assertEquals(2, service.validateRules(List.of(
                new TypeRuleRequest(paid.getId(), BigDecimal.TEN, null, false, null, null, null, null),
                new TypeRuleRequest(unpaid.getId(), null, null, false, null, null, null, null))).size());
    }

    @Test
    void rules_optionalHolidayIsNotPartOfAPlan() {
        // LV-14: each location's allowance is set on the Holidays page.
        LeaveType oh = LeaveType.builder().id(UUID.randomUUID()).code(LeaveType.OPTIONAL_HOLIDAY_CODE).name("Optional Holiday").build();
        when(typeRepo.findById(oh.getId())).thenReturn(Optional.of(oh));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.validateRules(
                List.of(new TypeRuleRequest(oh.getId(), BigDecimal.ONE, null, false, null, null, null, null))));
        assertTrue(e.getMessage().contains("isn't part of a leave plan"), e.getMessage());
    }

    @Test
    void halfHourSteps() {
        assertTrue(LeavePlanService.isHalfHourStep(new BigDecimal("0.5")));
        assertTrue(LeavePlanService.isHalfHourStep(new BigDecimal("2.00")));
        assertTrue(LeavePlanService.isHalfHourStep(new BigDecimal("7.5")));
        assertFalse(LeavePlanService.isHalfHourStep(new BigDecimal("0.25")));
        assertFalse(LeavePlanService.isHalfHourStep(new BigDecimal("2.3")));
        assertFalse(LeavePlanService.isHalfHourStep(BigDecimal.ZERO));
    }

    private static LeavePlanDtos.RuleLimits limits(BigDecimal minDays, BigDecimal maxDays, String mode, List<UUID> notNextTo,
                                                   BigDecimal minHours, boolean hourly, String types) {
        return new LeavePlanDtos.RuleLimits(mode, minDays, maxDays, null, null, null, null, null, true, hourly, minHours,
                null, types, null, notNextTo);
    }

    @Test
    void limits_mustMakeSenseTogether() {
        java.util.function.Function<LeavePlanDtos.RuleLimits, List<TypeRuleRequest>> paidWith = l -> List.of(
                new TypeRuleRequest(paid.getId(), BigDecimal.TEN, null, false, null, null, null, null, l));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.validateRules(paidWith.apply(
                limits(new BigDecimal("3"), new BigDecimal("2"), null, null, null, false, null)))).getMessage().contains("minimum days"));
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(paidWith.apply(
                limits(null, null, null, List.of(paid.getId()), null, false, null)))); // blocks itself
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(paidWith.apply(
                limits(null, null, null, null, new BigDecimal("2"), false, null)))); // min hours without hourly
        IllegalArgumentException noMin = assertThrows(IllegalArgumentException.class, () -> service.validateRules(paidWith.apply(
                limits(null, null, null, null, null, true, null)))); // hourly without a minimum
        assertTrue(noMin.getMessage().contains("set the minimum hours"), noMin.getMessage());
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(paidWith.apply(
                limits(null, null, null, null, new BigDecimal("1.25"), true, null)))); // not a 0.5-hour step
        assertEquals(1, service.validateRules(paidWith.apply(limits(null, null, null, null, new BigDecimal("1.5"), true, null))).size());
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(paidWith.apply(
                limits(null, null, null, null, null, false, "pdf, ../exe")))); // not an extension
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(
                new TypeRuleRequest(unpaid.getId(), null, null, false, null, null, null, null,
                        limits(null, null, "EARNED_ONLY", null, null, false, null)))));
        // Earned-only paid leave needs no days.
        assertEquals(1, service.validateRules(List.of(new TypeRuleRequest(paid.getId(), null, null, false, null, null, null, null,
                limits(null, null, "EARNED_ONLY", null, null, false, null)))).size());
    }

    @Test
    void compOff_isAlwaysEarnedOnly_whateverTheEditorSends() {
        LeaveType compOff = LeaveType.builder().id(UUID.randomUUID()).code("COMP_OFF").name("Comp-Off").build();
        assertEquals("EARNED_ONLY", LeavePlanService.modeOf(compOff, LeavePlanDtos.RuleLimits.DEFAULTS));
        assertEquals("QUOTA", LeavePlanService.modeOf(paid, LeavePlanDtos.RuleLimits.DEFAULTS));
        when(typeRepo.findById(compOff.getId())).thenReturn(Optional.of(compOff));
        // A seeded Comp-Off rule (EARNED_ONLY, days 0) re-saves without days.
        assertEquals(1, service.validateRules(List.of(new TypeRuleRequest(compOff.getId(), null, null, false, null, null, null, null,
                limits(null, null, "EARNED_ONLY", null, null, false, null)))).size());
    }

    @Test
    void savingLimits_writesThemAndTheClubbing_andAChangedLimitIsANewVersion() {
        version(1, jan1(), null, "15");
        var l = limits(null, new BigDecimal("3"), null, List.of(unpaid.getId()), null, false, " PDF,.jpg ");
        service.saveVersion(plan.getId(), new SaveVersionRequest(LocalDate.of(year, 7, 1),
                List.of(new TypeRuleRequest(paid.getId(), new BigDecimal("15"), "YEARLY", false, null, null, null, null, l)), false),
                "hr@test.com");

        LeavePlanVersion v2 = versions.stream().filter(v -> v.getVersion() == 2).findFirst().orElseThrow();
        LeavePlanTypeRule saved = rules.stream().filter(r -> r.getVersionId().equals(v2.getId())).findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("3").compareTo(saved.getMaxDaysPerRequest()));
        assertEquals("pdf,jpg", saved.getAttachmentAllowedTypes());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.nforce.onehr.entity.LeavePlanTypeClubbing>> clubbing = ArgumentCaptor.forClass(List.class);
        verify(clubbingRepo, atLeastOnce()).saveAll(clubbing.capture());
        assertEquals(unpaid.getId(), clubbing.getAllValues().stream().flatMap(List::stream).findFirst().orElseThrow().getBlockedLeaveTypeId());
    }

    @Test
    void accrualSettings_areSavedForCreditedTypes_ignoredForUnpaid_andAChangeIsANewVersion() {
        version(1, jan1(), null, "15");
        var accrualSettings = new LeavePlanDtos.AccrualSettings("END", new BigDecimal("3"), null);
        service.saveVersion(plan.getId(), new SaveVersionRequest(LocalDate.of(year, 7, 1), List.of(
                new TypeRuleRequest(paid.getId(), new BigDecimal("15"), "QUARTERLY", false, null, null, null, null, null, accrualSettings),
                new TypeRuleRequest(unpaid.getId(), null, "QUARTERLY", false, null, null, null, null, null, accrualSettings)), false),
                "hr@test.com");

        LeavePlanVersion v2 = versions.stream().filter(v -> v.getVersion() == 2).findFirst().orElseThrow();
        LeavePlanTypeRule savedPaid = rules.stream().filter(r -> r.getVersionId().equals(v2.getId()) && r.getLeaveTypeId().equals(paid.getId()))
                .findFirst().orElseThrow();
        assertEquals("QUARTERLY", savedPaid.getCreditFrequency());
        assertEquals("END", savedPaid.getCreditTiming());
        assertEquals(0, new BigDecimal("3").compareTo(savedPaid.getAccrualPauseLopOverDays()));
        assertNull(savedPaid.getAccrualPauseUnpaidOverDays());
        LeavePlanTypeRule savedUnpaid = rules.stream().filter(r -> r.getVersionId().equals(v2.getId()) && r.getLeaveTypeId().equals(unpaid.getId()))
                .findFirst().orElseThrow();
        assertEquals("YEARLY", savedUnpaid.getCreditFrequency());
        assertEquals("START", savedUnpaid.getCreditTiming());
        assertNull(savedUnpaid.getAccrualPauseLopOverDays());
    }

    @Test
    void yearEndSettings_areSaved_andMustMakeSense() {
        version(1, jan1(), null, "15");
        var ye = new LeavePlanDtos.YearEndSettings(new BigDecimal("50"), 3, 31, true, new BigDecimal("5"), "BASIC_DA", 26);
        service.saveVersion(plan.getId(), new SaveVersionRequest(LocalDate.of(year, 7, 1), List.of(
                new TypeRuleRequest(paid.getId(), new BigDecimal("15"), "YEARLY", true, new BigDecimal("10"), null, null, null, null, null, ye)),
                false), "hr@test.com");
        LeavePlanVersion v2 = versions.stream().filter(v -> v.getVersion() == 2).findFirst().orElseThrow();
        LeavePlanTypeRule saved = rules.stream().filter(r -> r.getVersionId().equals(v2.getId())).findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("50").compareTo(saved.getCarryForwardMaxPercent()));
        assertEquals(3, saved.getCarryForwardExpiryMonth());
        assertEquals(31, saved.getCarryForwardExpiryDay());
        assertTrue(saved.isEncashEnabled());
        assertEquals("BASIC_DA", saved.getEncashBasis());
        assertEquals(26, saved.getEncashDivisor());

        // a fixed date and "after N months" together, or a date that doesn't exist, are refused
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(new TypeRuleRequest(paid.getId(),
                new BigDecimal("15"), "YEARLY", true, null, 3, null, null, null, null, ye))));
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(new TypeRuleRequest(paid.getId(),
                new BigDecimal("15"), "YEARLY", true, null, null, null, null, null, null,
                new LeavePlanDtos.YearEndSettings(null, 2, 30, false, null, null, null)))));
        // without carry-forward the percent cap and the fixed date are not kept
        assertNull(LeavePlanService.yearEndOf(paid, new TypeRuleRequest(paid.getId(), new BigDecimal("15"), "YEARLY", false, null, null,
                null, null, null, null, ye), "QUOTA").carryForwardMaxPercent());
    }

    @Test
    void changingTheProration_recreditsThisYear_andAnUnchangedOneDoesNot() {
        service.update(plan.getId(), new LeavePlanDtos.UpdatePlanRequest(plan.getName(), null, 1, null), "hr@test.com");
        verify(accrual, never()).reconcile(any(), any(), anyBoolean());

        service.update(plan.getId(), new LeavePlanDtos.UpdatePlanRequest(plan.getName(), null, 1,
                new LeavePlanDtos.Proration("MONTHS", 15, "DOWN_HALF")), "hr@test.com");
        assertEquals(15, plan.getProrationCutoffDay());
        assertEquals("DOWN_HALF", plan.getProrationRounding());
        verify(accrual).reconcile(null, jan1(), false);
        verify(audit).log(eq(hr.getId()), eq("LEAVE_PLAN_UPDATED"), eq(plan.getId()), any(), any());

        // A cut-off day means nothing for calendar days.
        service.update(plan.getId(), new LeavePlanDtos.UpdatePlanRequest(plan.getName(), null, 1,
                new LeavePlanDtos.Proration("CALENDAR_DAYS", 15, null)), "hr@test.com");
        assertNull(plan.getProrationCutoffDay());
        assertEquals("NEAREST_HALF", plan.getProrationRounding());
    }

    @Test
    void theOrgDefault_cantBeDeactivatedOrDeleted() {
        assertThrows(IllegalArgumentException.class, () -> service.setActive(plan.getId(), false, "hr@test.com"));
        assertThrows(IllegalArgumentException.class, () -> service.delete(plan.getId(), "hr@test.com"));
        verify(planRepo, never()).delete(any());
    }

    @Test
    void aPlanThatWasEverAssigned_cantBeDeleted_onlyDeactivated() {
        LeavePlan interns = LeavePlan.builder().id(UUID.randomUUID()).name("Interns").build();
        when(planRepo.findById(interns.getId())).thenReturn(Optional.of(interns));
        when(allocationRepo.countByPlanId(interns.getId())).thenReturn(1L);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.delete(interns.getId(), "hr@test.com"));
        assertTrue(e.getMessage().contains("Deactivate"));

        when(allocationRepo.countByPlanId(interns.getId())).thenReturn(0L);
        service.delete(interns.getId(), "hr@test.com");
        verify(planRepo).delete(interns);
        verify(audit).log(eq(hr.getId()), eq("LEAVE_PLAN_DELETED"), eq(interns.getId()), any(), isNull());
    }

    @Test
    void deactivatingAPlan_movesItsEmployees_soCreditsAreReconciled() {
        LeavePlan interns = LeavePlan.builder().id(UUID.randomUUID()).name("Interns").build();
        when(planRepo.findById(interns.getId())).thenReturn(Optional.of(interns));
        when(planRepo.findAllByOrderByNameAsc()).thenReturn(List.of(plan, interns));
        service.setActive(interns.getId(), false, "hr@test.com");
        assertFalse(interns.isActive());
        verify(accrual).reconcile(isNull(), any(), eq(false));
        verify(audit).log(eq(hr.getId()), eq("LEAVE_PLAN_STATUS_CHANGED"), eq(interns.getId()), any(), any());
    }

    @Test
    void creating_rejectsADuplicateName_andANonJanuaryLeaveYear() {
        when(planRepo.existsByNameIgnoreCase("Interns")).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> service.create(new CreatePlanRequest("Interns", null, 1, List.of()), "hr@test.com"));
        when(planRepo.existsByNameIgnoreCase("Apprentices")).thenReturn(false);
        assertThrows(IllegalArgumentException.class, () -> service.create(new CreatePlanRequest("Apprentices", null, 4, List.of()), "hr@test.com"));
        verify(planRepo, never()).save(any());
    }

    @Test
    void rules_negativeBalance_onlyForRegularPaidLeaveWithDays() {
        // LV-15: unpaid leave has no balance to go below zero.
        LeavePlanDtos.RuleLimits negative = new LeavePlanDtos.RuleLimits("QUOTA", null, null, null, null, null, null, null,
                true, false, null, null, null, null, List.of(), false, "BOTH", null, false, null, new BigDecimal("2"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(
                new TypeRuleRequest(unpaid.getId(), null, null, false, null, null, null, null, negative))));
        assertTrue(e.getMessage().contains("negative balance"), e.getMessage());
        assertEquals(1, service.validateRules(List.of(
                new TypeRuleRequest(paid.getId(), BigDecimal.TEN, "MONTHLY", false, null, null, null, null, negative))).size());
    }

    @Test
    void rules_belowZero_onlyInQuarterDaySteps() {
        java.util.function.Function<String, LeavePlanDtos.RuleLimits> below = v -> new LeavePlanDtos.RuleLimits("QUOTA", null,
                null, null, null, null, null, null, true, false, null, null, null, null, List.of(), false, "BOTH", null, false,
                null, new BigDecimal(v));
        for (String bad : new String[] { "0.3", "1.1", "2.37", "0.1" }) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(
                    new TypeRuleRequest(paid.getId(), new BigDecimal("12"), "MONTHLY", false, null, null, null, null, below.apply(bad)))),
                    bad);
            assertTrue(e.getMessage().contains("\"below zero\" days must be in steps of 0.25"), e.getMessage());
        }
        for (String ok : new String[] { "0", "0.25", "0.5", "0.75", "1", "2.50", "11" }) {
            assertEquals(1, service.validateRules(List.of(
                    new TypeRuleRequest(paid.getId(), new BigDecimal("12"), "MONTHLY", false, null, null, null, null, below.apply(ok)))).size(),
                    ok);
        }
    }

    @Test
    void rules_belowZero_notForAllAtOnce_andNeverMoreThanTheQuota() {
        // V365: "below zero" takes credits still to come this year in advance.
        LeavePlanDtos.RuleLimits two = new LeavePlanDtos.RuleLimits("QUOTA", null, null, null, null, null, null, null,
                true, false, null, null, null, null, List.of(), false, "BOTH", null, false, null, new BigDecimal("2"));
        LeavePlanDtos.AccrualSettings atEnd = new LeavePlanDtos.AccrualSettings("END", null, null);

        // All at once (yearly, at the start; also the default when no frequency is given): nothing is left to come.
        for (String yearly : new String[] { "YEARLY", null }) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(
                    new TypeRuleRequest(paid.getId(), BigDecimal.TEN, yearly, false, null, null, null, null, two))));
            assertTrue(e.getMessage().contains("credited all at once"), e.getMessage());
        }
        // Yearly but credited at the end of the year: every day is still to come, so a limit makes sense.
        assertEquals(1, service.validateRules(List.of(
                new TypeRuleRequest(paid.getId(), BigDecimal.TEN, "YEARLY", false, null, null, null, null, two, atEnd))).size());

        // Never more than the credits still to come after the first credit (1.5 quarterly: 1.5 - 0.38 = 1.12), shown
        // as the largest quarter-day step allowed (1).
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(
                new TypeRuleRequest(paid.getId(), new BigDecimal("1.5"), "QUARTERLY", false, null, null, null, null, two))));
        assertTrue(e.getMessage().contains("can't be more than 1 day (the credits still to come after the first credit)"),
                e.getMessage());
        // 2 days half-yearly: 1 is credited on day one, so only 1 is still to come.
        e = assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(
                new TypeRuleRequest(paid.getId(), new BigDecimal("2"), "HALF_YEARLY", false, null, null, null, null, two))));
        assertTrue(e.getMessage().contains("can't be more than 1 day (the credits still to come"), e.getMessage());
        // Exactly the ceiling saves; at the end of each period the whole year is still to come.
        assertEquals(1, service.validateRules(List.of(
                new TypeRuleRequest(paid.getId(), new BigDecimal("4"), "HALF_YEARLY", false, null, null, null, null, two))).size());
        assertEquals(1, service.validateRules(List.of(
                new TypeRuleRequest(paid.getId(), new BigDecimal("2"), "HALF_YEARLY", false, null, null, null, null, two, atEnd))).size());
        e = assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of(
                new TypeRuleRequest(paid.getId(), new BigDecimal("1.5"), "MONTHLY", false, null, null, null, null, two, atEnd))));
        assertTrue(e.getMessage().contains("can't be more than 1.5 days (the year's days, all still to come)"), e.getMessage());
    }

    @Test
    void advanceCeiling_isTheCreditsStillToComeAfterTheFirstCredit() {
        BigDecimal fifteen = new BigDecimal("15");
        assertEquals(0, new BigDecimal("13.75").compareTo(LeavePlanService.advanceCeiling(fifteen, "MONTHLY", false)));
        assertEquals(0, new BigDecimal("11.25").compareTo(LeavePlanService.advanceCeiling(fifteen, "QUARTERLY", false)));
        assertEquals(0, new BigDecimal("7.5").compareTo(LeavePlanService.advanceCeiling(fifteen, "HALF_YEARLY", false)));
        assertEquals(0, BigDecimal.ZERO.compareTo(LeavePlanService.advanceCeiling(fifteen, "YEARLY", false)));
        assertEquals(0, BigDecimal.ZERO.compareTo(LeavePlanService.advanceCeiling(fifteen, null, false)));
        assertEquals(0, new BigDecimal("11").compareTo(LeavePlanService.advanceCeiling(new BigDecimal("12"), "MONTHLY", false)));
        // The first credit is rounded half up to 2 decimals, like the credit schedule: 10 / 12 = 0.83.
        assertEquals(0, new BigDecimal("9.17").compareTo(LeavePlanService.advanceCeiling(BigDecimal.TEN, "MONTHLY", false)));
        for (String f : new String[] { "MONTHLY", "QUARTERLY", "HALF_YEARLY", "YEARLY" }) {
            assertEquals(0, fifteen.compareTo(LeavePlanService.advanceCeiling(fifteen, f, true)), f);
        }
    }

    @Test
    void rules_aPlanNeedsAtLeastOneLeaveType() {
        // Employees on a plan can only apply for its types; create and save-version both validate through here.
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.validateRules(List.of()));
        assertEquals("Select at least one leave type for this plan.", e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(null));
        when(planRepo.existsByNameIgnoreCase("Test Plan")).thenReturn(false);
        assertEquals("Select at least one leave type for this plan.", assertThrows(IllegalArgumentException.class,
                () -> service.create(new CreatePlanRequest("Test Plan", null, 1, List.of()), "hr@test.com")).getMessage());
        verify(planRepo, never()).save(any());
    }

    @Test
    void rules_attachmentFileTypes_onlyTheSupportedOnes() {
        java.util.function.Function<String, List<TypeRuleRequest>> paidWith = types -> List.of(
                new TypeRuleRequest(paid.getId(), BigDecimal.TEN, null, false, null, null, null, null,
                        limits(null, null, null, null, null, false, types)));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.validateRules(paidWith.apply("abc, xyz")));
        assertTrue(e.getMessage().contains("\"abc\" isn't a supported file type"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> service.validateRules(paidWith.apply("pdf, exe")));
        assertEquals(1, service.validateRules(paidWith.apply("PDF, .docx,jpeg,png,xlsx")).size());
        // Older free-text values: unknown extensions are dropped when read back; none left = any file.
        assertEquals("pdf,jpg", LeavePlanService.supportedExtensions(" PDF, abc, .jpg"));
        assertNull(LeavePlanService.supportedExtensions("abc, xyz"));
    }
}
