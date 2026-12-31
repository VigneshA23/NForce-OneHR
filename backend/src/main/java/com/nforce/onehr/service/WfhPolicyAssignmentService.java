package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.assignments.AssignmentBulkResultResponse;
import com.nforce.onehr.dto.penalization.EmployeeAllocationProjection;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.AllocateRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.AllocationDto;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.BulkAllocateRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.BulkRemoveRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.ConflictCheckRequest;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.EmployeeDetail;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.EmployeeRow;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.ResolutionDto;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.RuleStint;
import com.nforce.onehr.dto.wfh.WfhAssignmentDtos.UpdateAllocationRequest;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.entity.WfhPolicy;
import com.nforce.onehr.entity.WfhPolicyAllocation;
import com.nforce.onehr.repository.AssignmentRuleAssignmentRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.repository.WfhPolicyAllocationRepository;
import com.nforce.onehr.repository.WfhPolicyRepository;
import com.nforce.onehr.service.assignment.AssignmentDomain;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * WFH-02: assigning Work From Home policies to employees. Individually (an effective-dated allocation
 * that never overlaps another for the same employee), or by rule through the shared assignment engine
 * (PN-04, also used by leave plans). An allocation outranks a rule and a rule outranks the org default;
 * {@link WfhPolicyResolver} applies that order. History is kept: a past allocation is never edited or
 * removed, and an ended one stays in the employee's history.
 */
@Service
@RequiredArgsConstructor
public class WfhPolicyAssignmentService {

    private final WfhPolicyAllocationRepository allocationRepository;
    private final WfhPolicyRepository policyRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final WfhPolicyResolver resolver;
    private final AssignmentRuleAssignmentRepository ruleAssignmentRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final NotificationService notificationService;
    private final AttendanceProperties attendanceProperties;

    // ── reading ─────────────────────────────────────────────────────────────────────────────

    /** Every non-deleted employee with the policy they are on today and why. Filtering happens in the browser. */
    @Transactional(readOnly = true)
    public List<EmployeeRow> employees() {
        LocalDate today = today();
        List<UUID> ids = employeeRepository.findDirectoryRows().stream().map(r -> (UUID) r[0]).toList();
        if (ids.isEmpty()) return List.of();
        Map<UUID, WfhPolicy> policies = policyRepository.findAll().stream().collect(Collectors.toMap(WfhPolicy::getId, p -> p));
        Map<UUID, WfhPolicyResolver.Resolution> resolved = resolver.resolveAll(ids, today);
        Map<UUID, List<WfhPolicyAllocation>> allocations = allocationRepository.findByEmployeeUserIdIn(ids).stream()
                .collect(Collectors.groupingBy(WfhPolicyAllocation::getEmployeeUserId));
        return employeeRepository.findAllocationProjectionsByIds(ids).stream()
                .map(p -> row(p, resolved.get(p.getEmployeeUserId()), allocations.getOrDefault(p.getEmployeeUserId(), List.of()), policies, today))
                .sorted(Comparator.comparing(EmployeeRow::fullName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .toList();
    }

    @Transactional(readOnly = true)
    public EmployeeDetail employee(UUID employeeUserId) {
        LocalDate today = today();
        EmployeeAllocationProjection p = employeeRepository.findAllocationProjectionsByIds(List.of(employeeUserId)).stream()
                .findFirst().orElseThrow(() -> new NoSuchElementException("Employee not found"));
        Map<UUID, WfhPolicy> policies = policyRepository.findAll().stream().collect(Collectors.toMap(WfhPolicy::getId, x -> x));
        List<WfhPolicyAllocation> history = allocationRepository.findByEmployeeUserIdOrderByEffectiveFromDesc(employeeUserId);
        List<RuleStint> ruleHistory = ruleAssignmentRepository
                .findByDomainAndEmployeeUserIdOrderByEffectiveFromDescCreatedAtDesc(AssignmentDomain.WFH_POLICY, employeeUserId).stream()
                .map(a -> new RuleStint(a.getTargetId(), name(policies, a.getTargetId()), a.getRuleName(), a.getEffectiveFrom(), a.getEffectiveTo()))
                .toList();
        return new EmployeeDetail(row(p, resolver.resolve(employeeUserId, today), history, policies, today),
                history.stream().map(a -> dto(a, name(policies, a.getPolicyId()), today)).toList(), ruleHistory);
    }

    /** Which policy applies to the employee on {@code date}, and why: the basis of "the policy in effect on the requested date". */
    @Transactional(readOnly = true)
    public ResolutionDto resolve(UUID employeeUserId, LocalDate date) {
        requireEmployee(employeeUserId);
        WfhPolicyResolver.Resolution r = resolver.resolve(employeeUserId, date);
        return new ResolutionDto(date, r.policy().getId(), r.policy().getName(), r.source(), r.ruleName());
    }

    // ── individual writes ───────────────────────────────────────────────────────────────────

    @Transactional
    public AllocationDto allocate(AllocateRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        requireEmployee(req.employeeUserId());
        WfhPolicy policy = requirePolicy(req.policyId());
        AllocationRanges.validate(req.effectiveFrom(), req.effectiveTo());
        checkOverlap(req.employeeUserId(), req.effectiveFrom(), req.effectiveTo(), null);
        WfhPolicyAllocation a = allocationRepository.save(WfhPolicyAllocation.builder()
                .employeeUserId(req.employeeUserId()).policyId(policy.getId())
                .effectiveFrom(req.effectiveFrom()).effectiveTo(req.effectiveTo())
                .createdBy(actor.getId()).build());
        auditService.log(actor.getId(), "WFH_POLICY_ALLOCATION_ASSIGNED", a.getEmployeeUserId(), null, snapshot(a, policy.getName()));
        notifyAssigned(a, policy);
        return dto(a, policy.getName(), today());
    }

    @Transactional
    public AllocationDto update(UUID allocationId, UpdateAllocationRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        WfhPolicyAllocation a = requireAllocation(allocationId);
        LocalDate today = today();
        if (AllocationRanges.HISTORICAL.equals(AllocationRanges.status(a.getEffectiveFrom(), a.getEffectiveTo(), today))) {
            throw new IllegalStateException("A historical allocation record cannot be edited.");
        }
        WfhPolicy policy = requirePolicy(req.policyId());
        AllocationRanges.validate(req.effectiveFrom(), req.effectiveTo());
        checkOverlap(a.getEmployeeUserId(), req.effectiveFrom(), req.effectiveTo(), allocationId);
        boolean unchanged = policy.getId().equals(a.getPolicyId()) && req.effectiveFrom().equals(a.getEffectiveFrom())
                && Objects.equals(req.effectiveTo(), a.getEffectiveTo());
        if (unchanged) return dto(a, policy.getName(), today);

        String before = snapshot(a, policyName(a.getPolicyId()));
        a.setPolicyId(policy.getId());
        a.setEffectiveFrom(req.effectiveFrom());
        a.setEffectiveTo(req.effectiveTo());
        a.setUpdatedBy(actor.getId());
        a = allocationRepository.save(a);
        auditService.log(actor.getId(), "WFH_POLICY_ALLOCATION_UPDATED", a.getEmployeeUserId(), before, snapshot(a, policy.getName()));
        notifyAssigned(a, policy);
        return dto(a, policy.getName(), today);
    }

    @Transactional
    public void remove(UUID allocationId, String actorEmail) {
        User actor = requireActor(actorEmail);
        WfhPolicyAllocation a = requireAllocation(allocationId);
        LocalDate today = today();
        if (AllocationRanges.HISTORICAL.equals(AllocationRanges.status(a.getEffectiveFrom(), a.getEffectiveTo(), today))) {
            throw new IllegalStateException("A historical allocation record cannot be removed.");
        }
        String name = policyName(a.getPolicyId());
        String before = snapshot(a, name);
        boolean truncated = removeOrTruncate(a, actor.getId(), today);
        auditService.log(actor.getId(), "WFH_POLICY_ALLOCATION_REMOVED", a.getEmployeeUserId(), before, truncated ? snapshot(a, name) : null);
        notifyRemoved(a.getEmployeeUserId(), today);
    }

    // ── bulk writes ─────────────────────────────────────────────────────────────────────────

    /** Each employee on their own: some may fail (e.g. an overlapping allocation) while the rest succeed. */
    @Transactional
    public AssignmentBulkResultResponse bulkAllocate(BulkAllocateRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        WfhPolicy policy = requirePolicy(req.policyId());
        AllocationRanges.validate(req.effectiveFrom(), req.effectiveTo());
        List<UUID> succeeded = new ArrayList<>();
        List<AssignmentBulkResultResponse.FailureDto> failed = new ArrayList<>();
        for (UUID employeeUserId : req.employeeUserIds().stream().distinct().toList()) {
            try {
                requireEmployee(employeeUserId);
                checkOverlap(employeeUserId, req.effectiveFrom(), req.effectiveTo(), null);
                WfhPolicyAllocation a = allocationRepository.save(WfhPolicyAllocation.builder()
                        .employeeUserId(employeeUserId).policyId(policy.getId())
                        .effectiveFrom(req.effectiveFrom()).effectiveTo(req.effectiveTo())
                        .createdBy(actor.getId()).build());
                notifyAssigned(a, policy);
                succeeded.add(employeeUserId);
            } catch (IllegalStateException | IllegalArgumentException | NoSuchElementException e) {
                failed.add(AssignmentBulkResultResponse.FailureDto.builder().employeeUserId(employeeUserId).reason(e.getMessage()).build());
            }
        }
        auditService.log(actor.getId(), "WFH_POLICY_ALLOCATION_BULK_ASSIGNED", policy.getId(), null, bulkSnapshot(policy.getName(), succeeded, failed));
        return AssignmentBulkResultResponse.builder().succeededIds(succeeded).failed(failed).build();
    }

    /** Ends each employee's current allocation (they fall back to their rule or the org default). */
    @Transactional
    public AssignmentBulkResultResponse bulkRemove(BulkRemoveRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        LocalDate today = today();
        List<UUID> succeeded = new ArrayList<>();
        List<AssignmentBulkResultResponse.FailureDto> failed = new ArrayList<>();
        for (UUID employeeUserId : req.employeeUserIds().stream().distinct().toList()) {
            Optional<WfhPolicyAllocation> current = allocationRepository.findByEmployeeUserIdOrderByEffectiveFromDesc(employeeUserId)
                    .stream().filter(a -> a.covers(today)).findFirst();
            if (current.isEmpty()) {
                failed.add(AssignmentBulkResultResponse.FailureDto.builder().employeeUserId(employeeUserId)
                        .reason("No current allocation to remove").build());
                continue;
            }
            removeOrTruncate(current.get(), actor.getId(), today);
            notifyRemoved(employeeUserId, today);
            succeeded.add(employeeUserId);
        }
        auditService.log(actor.getId(), "WFH_POLICY_ALLOCATION_BULK_REMOVED", null, null, bulkSnapshot(null, succeeded, failed));
        return AssignmentBulkResultResponse.builder().succeededIds(succeeded).failed(failed).build();
    }

    /** Read-only preview of the overlap check: only employees that would conflict are returned. */
    @Transactional(readOnly = true)
    public Map<UUID, AllocationDto> checkConflicts(ConflictCheckRequest req) {
        LocalDate today = today();
        Map<UUID, AllocationDto> out = new LinkedHashMap<>();
        for (UUID employeeUserId : req.employeeUserIds()) {
            findConflict(employeeUserId, req.effectiveFrom(), req.effectiveTo(), req.excludeAllocationId())
                    .ifPresent(c -> out.put(employeeUserId, dto(c, policyName(c.getPolicyId()), today)));
        }
        return out;
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────

    private void checkOverlap(UUID employeeUserId, LocalDate from, LocalDate to, UUID excludeId) {
        findConflict(employeeUserId, from, to, excludeId).ifPresent(c -> {
            throw new IllegalStateException("This employee already has an assignment to \"" + policyName(c.getPolicyId())
                    + "\" covering " + c.getEffectiveFrom()
                    + (c.getEffectiveTo() != null ? " to " + c.getEffectiveTo() : " onward (no end date)")
                    + ". Edit or remove that assignment first.");
        });
    }

    private Optional<WfhPolicyAllocation> findConflict(UUID employeeUserId, LocalDate from, LocalDate to, UUID excludeId) {
        return allocationRepository.findOverlapping(employeeUserId, from, to, excludeId).stream().findFirst();
    }

    /** A current allocation ends yesterday (history kept); one starting today or later is deleted. True = ended. */
    private boolean removeOrTruncate(WfhPolicyAllocation a, UUID actorId, LocalDate today) {
        if (a.getEffectiveFrom().isBefore(today)) {
            a.setEffectiveTo(today.minusDays(1));
            a.setUpdatedBy(actorId);
            allocationRepository.save(a);
            return true;
        }
        allocationRepository.delete(a);
        return false;
    }

    private EmployeeRow row(EmployeeAllocationProjection p, WfhPolicyResolver.Resolution r, List<WfhPolicyAllocation> allocations,
                            Map<UUID, WfhPolicy> policies, LocalDate today) {
        WfhPolicyAllocation current = allocations.stream().filter(a -> a.covers(today)).findFirst().orElse(null);
        WfhPolicyAllocation upcoming = allocations.stream().filter(a -> a.getEffectiveFrom().isAfter(today))
                .min(Comparator.comparing(WfhPolicyAllocation::getEffectiveFrom)).orElse(null);
        return new EmployeeRow(p.getEmployeeUserId(), p.getEmployeeCode(), p.getFullName(), p.isActive(),
                p.getDepartmentId(), p.getDepartmentName(), p.getLocationId(), p.getLocationName(),
                r != null ? r.policy().getId() : null, r != null ? r.policy().getName() : null,
                r != null ? r.source() : null, r != null ? r.ruleName() : null,
                current != null ? dto(current, name(policies, current.getPolicyId()), today) : null,
                upcoming != null ? dto(upcoming, name(policies, upcoming.getPolicyId()), today) : null);
    }

    private static AllocationDto dto(WfhPolicyAllocation a, String policyName, LocalDate today) {
        return new AllocationDto(a.getId(), a.getEmployeeUserId(), a.getPolicyId(), policyName, a.getEffectiveFrom(), a.getEffectiveTo(),
                AllocationRanges.status(a.getEffectiveFrom(), a.getEffectiveTo(), today), a.getCreatedAt());
    }

    private static String name(Map<UUID, WfhPolicy> policies, UUID id) {
        WfhPolicy p = policies.get(id);
        return p != null ? p.getName() : "Unknown policy";
    }

    private String snapshot(WfhPolicyAllocation a, String policyName) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policy", policyName);
        m.put("effectiveFrom", a.getEffectiveFrom());
        m.put("effectiveTo", a.getEffectiveTo());
        return auditSnapshot.toJson(m);
    }

    private String bulkSnapshot(String policyName, List<UUID> succeeded, List<AssignmentBulkResultResponse.FailureDto> failed) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (policyName != null) m.put("policy", policyName);
        m.put("employeeCount", succeeded.size());
        m.put("succeededEmployeeIds", succeeded);
        m.put("failed", failed.stream().map(f -> Map.of("employeeUserId", f.getEmployeeUserId(), "reason", String.valueOf(f.getReason()))).toList());
        return auditSnapshot.toJson(m);
    }

    private void notifyAssigned(WfhPolicyAllocation a, WfhPolicy policy) {
        notificationService.send(a.getEmployeeUserId(), "WFH_POLICY_CHANGED", "Work From Home Policy Updated",
                "Your Work From Home policy is \"" + policy.getName() + "\" from " + a.getEffectiveFrom()
                        + (a.getEffectiveTo() != null ? " to " + a.getEffectiveTo() : "") + ".", "/attendance");
    }

    private void notifyRemoved(UUID employeeUserId, LocalDate today) {
        String now = resolver.resolve(employeeUserId, today).policy().getName();
        notificationService.send(employeeUserId, "WFH_POLICY_CHANGED", "Work From Home Policy Updated",
                "Your specific Work From Home policy assignment has been removed. You are now on \"" + now + "\".", "/attendance");
    }

    private String policyName(UUID policyId) {
        return policyRepository.findById(policyId).map(WfhPolicy::getName).orElse("Unknown policy");
    }

    private void requireEmployee(UUID employeeUserId) {
        if (!employeeRepository.existsById(employeeUserId)) throw new NoSuchElementException("Employee not found");
    }

    private WfhPolicy requirePolicy(UUID id) {
        return policyRepository.findById(id).orElseThrow(() -> new NoSuchElementException("Work From Home policy not found"));
    }

    private WfhPolicyAllocation requireAllocation(UUID id) {
        return allocationRepository.findById(id).orElseThrow(() -> new NoSuchElementException("Assignment not found"));
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }
}
