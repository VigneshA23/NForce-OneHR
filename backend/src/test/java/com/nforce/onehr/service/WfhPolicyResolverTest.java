package com.nforce.onehr.service;

import com.nforce.onehr.entity.AssignmentRuleAssignment;
import com.nforce.onehr.entity.WfhPolicy;
import com.nforce.onehr.entity.WfhPolicyAllocation;
import com.nforce.onehr.repository.WfhPolicyAllocationRepository;
import com.nforce.onehr.repository.WfhPolicyRepository;
import com.nforce.onehr.service.assignment.AssignmentDomain;
import com.nforce.onehr.service.assignment.AssignmentRuleEngine;
import com.nforce.onehr.service.assignment.WfhPolicyAssignmentTarget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** WFH-02: an individual assignment beats a rule, a rule beats the default, and it all depends on the date. */
@ExtendWith(MockitoExtension.class)
class WfhPolicyResolverTest {

    @Mock private WfhPolicyRepository policyRepository;
    @Mock private WfhPolicyAllocationRepository allocationRepository;
    @Mock private AssignmentRuleEngine ruleEngine;

    private WfhPolicyResolver resolver;
    private final UUID employee = UUID.randomUUID();
    private final LocalDate date = LocalDate.of(2026, 12, 10);
    private WfhPolicy defaultPolicy;
    private WfhPolicy indiaPolicy;
    private WfhPolicy contractorPolicy;

    private static WfhPolicy policy(String name, boolean isDefault) {
        WfhPolicy p = WfhPolicy.legacyDefault();
        p.setId(UUID.randomUUID());
        p.setName(name);
        p.setDefaultPolicy(isDefault);
        return p;
    }

    @BeforeEach
    void setUp() {
        resolver = new WfhPolicyResolver(policyRepository, allocationRepository, ruleEngine);
        defaultPolicy = policy("Default", true);
        indiaPolicy = policy("Full-time India", false);
        contractorPolicy = policy("Contractors", false);
        lenient().when(policyRepository.findByDefaultPolicyTrue()).thenReturn(Optional.of(defaultPolicy));
        for (WfhPolicy p : List.of(defaultPolicy, indiaPolicy, contractorPolicy)) {
            lenient().when(policyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        }
        lenient().when(policyRepository.findAll()).thenReturn(List.of(defaultPolicy, indiaPolicy, contractorPolicy));
        lenient().when(allocationRepository.findEffectiveAt(any(), any())).thenReturn(List.of());
        lenient().when(ruleEngine.resolveAt(any(), any(), any())).thenReturn(Optional.empty());
    }

    private WfhPolicyAllocation allocation(WfhPolicy p, LocalDate from, LocalDate to) {
        return WfhPolicyAllocation.builder().employeeUserId(employee).policyId(p.getId()).effectiveFrom(from).effectiveTo(to).build();
    }

    private AssignmentRuleAssignment byRule(WfhPolicy p, String ruleName) {
        return AssignmentRuleAssignment.builder().domain(AssignmentDomain.WFH_POLICY).employeeUserId(employee)
                .targetId(p.getId()).ruleName(ruleName).effectiveFrom(date.minusDays(30)).build();
    }

    @Test
    void noAssignmentAtAll_isTheOrgDefault() {
        var r = resolver.resolve(employee, date);

        assertEquals(defaultPolicy, r.policy());
        assertEquals(WfhPolicyResolver.SOURCE_DEFAULT, r.source());
    }

    @Test
    void aRuleOutcome_beatsTheDefault_andNamesTheRule() {
        when(ruleEngine.resolveAt(AssignmentDomain.WFH_POLICY, employee, date)).thenReturn(Optional.of(byRule(contractorPolicy, "Contractors")));

        var r = resolver.resolve(employee, date);

        assertEquals(contractorPolicy, r.policy());
        assertEquals(WfhPolicyResolver.SOURCE_RULE, r.source());
        assertEquals("Contractors", r.ruleName());
    }

    @Test
    void anIndividualAssignment_overridesARule() {
        when(allocationRepository.findEffectiveAt(employee, date)).thenReturn(List.of(allocation(indiaPolicy, date.minusDays(5), null)));
        lenient().when(ruleEngine.resolveAt(AssignmentDomain.WFH_POLICY, employee, date)).thenReturn(Optional.of(byRule(contractorPolicy, "Contractors")));

        var r = resolver.resolve(employee, date);

        assertEquals(indiaPolicy, r.policy());
        assertEquals(WfhPolicyResolver.SOURCE_ALLOCATION, r.source());
    }

    @Test
    void theOutcomeDependsOnTheDate_soEachRequestUsesThePolicyInEffectThen() {
        LocalDate before = date.minusDays(20);
        LocalDate after = date.plusDays(20);
        // individually assigned to the India policy from the 10th, until the 31st; before that the rule applies
        when(allocationRepository.findEffectiveAt(employee, date)).thenReturn(List.of(allocation(indiaPolicy, date, date.plusDays(21))));
        when(ruleEngine.resolveAt(AssignmentDomain.WFH_POLICY, employee, before)).thenReturn(Optional.of(byRule(contractorPolicy, "Contractors")));

        assertEquals(contractorPolicy, resolver.resolve(employee, before).policy(), "before the assignment: the rule");
        assertEquals(indiaPolicy, resolver.resolve(employee, date).policy(), "during it: the individual assignment");
        assertEquals(defaultPolicy, resolver.resolve(employee, after).policy(), "after it ends, with no rule: the default");
    }

    @Test
    void anAssignmentToAPolicyThatNoLongerExists_fallsThroughInsteadOfBreaking() {
        WfhPolicy gone = policy("Gone", false);
        when(allocationRepository.findEffectiveAt(employee, date)).thenReturn(List.of(allocation(gone, date.minusDays(1), null)));
        when(policyRepository.findById(gone.getId())).thenReturn(Optional.empty());

        assertEquals(defaultPolicy, resolver.resolve(employee, date).policy());
    }

    @Test
    void resolveAll_appliesTheSamePrecedenceToEveryEmployee() {
        UUID byAllocation = UUID.randomUUID(), byRuleEmployee = UUID.randomUUID(), plain = UUID.randomUUID();
        when(allocationRepository.findAllEffectiveAt(date)).thenReturn(List.of(
                WfhPolicyAllocation.builder().employeeUserId(byAllocation).policyId(indiaPolicy.getId()).effectiveFrom(date).build()));
        AssignmentRuleAssignment rule = byRule(contractorPolicy, "Contractors");
        rule.setEmployeeUserId(byRuleEmployee);
        AssignmentRuleAssignment shadowed = byRule(contractorPolicy, "Contractors");
        shadowed.setEmployeeUserId(byAllocation);
        when(ruleEngine.allEffectiveAt(AssignmentDomain.WFH_POLICY, date)).thenReturn(Map.of(byRuleEmployee, rule, byAllocation, shadowed));

        Map<UUID, WfhPolicyResolver.Resolution> all = resolver.resolveAll(List.of(byAllocation, byRuleEmployee, plain), date);

        assertEquals(indiaPolicy, all.get(byAllocation).policy(), "the allocation outranks the rule for the same person");
        assertEquals(contractorPolicy, all.get(byRuleEmployee).policy());
        assertEquals(defaultPolicy, all.get(plain).policy());
        Map<UUID, Long> counts = resolver.countByPolicy(List.of(byAllocation, byRuleEmployee, plain), date);
        assertEquals(1L, counts.get(indiaPolicy.getId()));
        assertEquals(1L, counts.get(defaultPolicy.getId()));
    }

    @Test
    void theWfhTarget_plugsIntoTheSharedEngineWithTheAttendanceRulesPermission() {
        WfhPolicyAssignmentTarget target = new WfhPolicyAssignmentTarget(policyRepository);

        assertEquals(AssignmentDomain.WFH_POLICY, target.domain());
        assertEquals("organization_shifts", target.permissionModule());
        for (String action : List.of("VIEW", "CREATE", "EDIT", "DELETE")) {
            assertEquals("CONFIGURE", target.permissionAction(action));
        }
        when(policyRepository.existsById(indiaPolicy.getId())).thenReturn(true);
        assertTrue(target.isUsable(indiaPolicy.getId()));
        assertFalse(target.isUsable(UUID.randomUUID()));
        assertEquals(Optional.of("Full-time India"), target.targetName(indiaPolicy.getId()));
    }
}
