package com.nforce.onehr.service;

import com.nforce.onehr.entity.AssignmentRuleAssignment;
import com.nforce.onehr.entity.WfhPolicy;
import com.nforce.onehr.entity.WfhPolicyAllocation;
import com.nforce.onehr.repository.WfhPolicyAllocationRepository;
import com.nforce.onehr.repository.WfhPolicyRepository;
import com.nforce.onehr.service.assignment.AssignmentDomain;
import com.nforce.onehr.service.assignment.AssignmentRuleEngine;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * WFH-02: which Work From Home policy an employee is under on a date. The same precedence as leave
 * plans (LV-01) and penalization (PN-04): an individual, effective-dated assignment first, else what
 * the shared assignment rules recorded for that date, else the org default. Reading is by date, so a
 * request is always checked against the policy in effect on the day it is for.
 */
@Service
@RequiredArgsConstructor
public class WfhPolicyResolver {

    public static final String SOURCE_ALLOCATION = "ALLOCATION";
    public static final String SOURCE_RULE = "RULE";
    public static final String SOURCE_DEFAULT = "DEFAULT";

    /** The policy and why: ALLOCATION (assigned to them), RULE (named in {@code ruleName}) or DEFAULT. */
    public record Resolution(WfhPolicy policy, String source, String ruleName) {}

    private final WfhPolicyRepository policyRepository;
    private final WfhPolicyAllocationRepository allocationRepository;
    private final AssignmentRuleEngine ruleEngine;

    @Transactional(readOnly = true)
    public Resolution resolve(UUID employeeUserId, LocalDate date) {
        Optional<WfhPolicyAllocation> allocation = allocationRepository.findEffectiveAt(employeeUserId, date).stream().findFirst();
        if (allocation.isPresent()) {
            Optional<WfhPolicy> policy = policyRepository.findById(allocation.get().getPolicyId());
            if (policy.isPresent()) return new Resolution(policy.get(), SOURCE_ALLOCATION, null);
        }
        Optional<AssignmentRuleAssignment> byRule = ruleEngine.resolveAt(AssignmentDomain.WFH_POLICY, employeeUserId, date);
        if (byRule.isPresent()) {
            Optional<WfhPolicy> policy = policyRepository.findById(byRule.get().getTargetId());
            if (policy.isPresent()) return new Resolution(policy.get(), SOURCE_RULE, byRule.get().getRuleName());
        }
        return new Resolution(defaultPolicy(), SOURCE_DEFAULT, null);
    }

    /** The same answer for many employees at once (three queries, not three per employee), for the screens. */
    @Transactional(readOnly = true)
    public Map<UUID, Resolution> resolveAll(Collection<UUID> employeeUserIds, LocalDate date) {
        Map<UUID, WfhPolicy> policies = policyRepository.findAll().stream().collect(Collectors.toMap(WfhPolicy::getId, Function.identity()));
        WfhPolicy fallback = defaultPolicy();
        Map<UUID, WfhPolicyAllocation> allocations = new HashMap<>();
        for (WfhPolicyAllocation a : allocationRepository.findAllEffectiveAt(date)) allocations.put(a.getEmployeeUserId(), a);
        Map<UUID, AssignmentRuleAssignment> rules = ruleEngine.allEffectiveAt(AssignmentDomain.WFH_POLICY, date);

        Map<UUID, Resolution> out = new HashMap<>();
        for (UUID id : employeeUserIds) {
            WfhPolicyAllocation a = allocations.get(id);
            if (a != null && policies.containsKey(a.getPolicyId())) {
                out.put(id, new Resolution(policies.get(a.getPolicyId()), SOURCE_ALLOCATION, null));
                continue;
            }
            AssignmentRuleAssignment r = rules.get(id);
            if (r != null && policies.containsKey(r.getTargetId())) {
                out.put(id, new Resolution(policies.get(r.getTargetId()), SOURCE_RULE, r.getRuleName()));
                continue;
            }
            out.put(id, new Resolution(fallback, SOURCE_DEFAULT, null));
        }
        return out;
    }

    /** How many of these employees are on each policy on {@code date}. */
    @Transactional(readOnly = true)
    public Map<UUID, Long> countByPolicy(List<UUID> employeeUserIds, LocalDate date) {
        return resolveAll(employeeUserIds, date).values().stream()
                .collect(Collectors.groupingBy(r -> r.policy().getId(), Collectors.counting()));
    }

    private WfhPolicy defaultPolicy() {
        return policyRepository.findByDefaultPolicyTrue()
                .orElseThrow(() -> new IllegalStateException("No default Work From Home policy exists"));
    }
}
