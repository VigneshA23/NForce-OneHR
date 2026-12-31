package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.LeaveConfigDtos.EligibilityConfig;
import com.nforce.onehr.dto.LeaveEmployeeProfile;
import com.nforce.onehr.dto.LeavePlanDtos.ClonePlanRequest;
import com.nforce.onehr.dto.LeavePlanDtos.CreatePlanRequest;
import com.nforce.onehr.dto.LeavePlanDtos.PlanDetail;
import com.nforce.onehr.dto.LeavePlanDtos.PlanSummary;
import com.nforce.onehr.dto.LeavePlanDtos.LaterVersionChange;
import com.nforce.onehr.dto.LeavePlanDtos.RuleChange;
import com.nforce.onehr.dto.LeavePlanDtos.SaveVersionRequest;
import com.nforce.onehr.dto.LeavePlanDtos.VersionImpact;
import com.nforce.onehr.dto.LeavePlanDtos.AccrualSettings;
import com.nforce.onehr.dto.LeavePlanDtos.RuleLimits;
import com.nforce.onehr.dto.LeavePlanDtos.TypeRuleDto;
import com.nforce.onehr.dto.LeavePlanDtos.TypeRuleRequest;
import com.nforce.onehr.dto.LeavePlanDtos.UpdatePlanRequest;
import com.nforce.onehr.dto.LeavePlanDtos.VersionDetail;
import com.nforce.onehr.dto.LeavePlanDtos.VersionSummary;
import com.nforce.onehr.dto.LeavePlanDtos.YearEndSettings;
import com.nforce.onehr.entity.LeaveEntitlementPolicy;
import com.nforce.onehr.entity.LeavePlan;
import com.nforce.onehr.entity.LeavePlanTypeEligibility;
import com.nforce.onehr.entity.LeavePlanTypeOverride;
import com.nforce.onehr.entity.LeavePlanTypeClubbing;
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
import com.nforce.onehr.repository.LeavePlanTypeClubbingRepository;
import com.nforce.onehr.repository.LeavePlanTypeRuleRepository;
import com.nforce.onehr.repository.LeavePlanVersionRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.service.assignment.AssignmentDomain;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * LV-01: Leave Plans (Organization Masters > Leave > Leave Plans, permission {@code leave_configuration}).
 *
 * <p>A plan is a header (name, description, leave-year start month, active, org default) plus
 * effective-dated <b>versions</b>, each holding the plan's leave types and their rules — the
 * policy → version pattern of penalization policies. Saving rules either updates the version viewed (not a past
 * one) or starts a new version from a chosen date; versions never overlap and are numbered in date order, a change
 * is carried into later versions that hadn't changed that setting, a scheduled version can be deleted, and closed
 * leave years can't be changed. A save that changes nothing creates nothing.
 *
 * <p>Every change is audited. Changes that move employees between plans (deactivate, set default) and
 * rule changes saved with "re-credit" re-credit the months already credited ({@link LeaveAccrualService#reconcile}).
 */
@Service
@RequiredArgsConstructor
public class LeavePlanService {

    public static final String STATUS_PAST = "PAST";
    public static final String STATUS_CURRENT = "CURRENT";
    public static final String STATUS_SCHEDULED = "SCHEDULED";

    private final LeavePlanRepository planRepository;
    private final LeavePlanVersionRepository versionRepository;
    private final LeavePlanTypeRuleRepository ruleRepository;
    private final LeavePlanTypeClubbingRepository clubbingRepository;
    private final LeavePlanTypeEligibilityRepository eligibilityRepository;
    private final LeavePlanTypeOverrideRepository overrideRepository;
    private final LeavePlanAllocationRepository allocationRepository;
    private final AssignmentRuleRepository assignmentRuleRepository;
    private final AssignmentRuleAssignmentRepository ruleAssignmentRepository;
    private final LeaveTypeRepository leaveTypeRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final LeavePlanRuleService planRuleService;
    private final LeaveAccrualService accrualService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final AttendanceProperties attendanceProperties;
    private final LeaveRequestRepository leaveRequestRepository;

    // ── Reading ─────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<PlanSummary> list() {
        LocalDate today = today();
        LeavePlanCatalog catalog = planRuleService.catalogForAll();
        Map<UUID, Long> counts = new HashMap<>();
        for (LeaveEmployeeProfile p : employeeRepository.findLeaveProfiles()) {
            if (!p.employed()) continue;
            LeavePlanCatalog.PlanResolution r = catalog.planOf(p.userId(), today);
            if (r != null) counts.merge(r.planId(), 1L, Long::sum);
        }
        return planRepository.findAllByOrderByNameAsc().stream()
                .map(p -> summary(p, catalog, today, counts.getOrDefault(p.getId(), 0L)))
                .sorted(Comparator.comparing((PlanSummary s) -> !s.orgDefault()).thenComparing(s -> s.name().toLowerCase()))
                .toList();
    }

    @Transactional(readOnly = true)
    public PlanDetail detail(UUID planId) {
        LeavePlan plan = requirePlan(planId);
        List<PlanSummary> all = list();
        PlanSummary summary = all.stream().filter(s -> s.id().equals(planId)).findFirst().orElseThrow();
        List<LeavePlanVersion> versions = versionRepository.findByPlanIdOrderByEffectiveFromAsc(plan.getId());
        Map<UUID, String> names = userNames(versions.stream().map(LeavePlanVersion::getCreatedBy).filter(Objects::nonNull).collect(Collectors.toSet()));
        LocalDate today = today();
        List<VersionSummary> out = versions.stream().map(v -> versionSummary(v, today, names)).toList();
        return new PlanDetail(summary, out);
    }

    /** One version's leave types and rules. */
    @Transactional(readOnly = true)
    public VersionDetail version(UUID versionId) {
        LeavePlanVersion v = versionRepository.findById(versionId)
                .orElseThrow(() -> new NoSuchElementException("Leave plan version not found"));
        LeavePlan plan = requirePlan(v.getPlanId());
        Map<UUID, LeaveType> types = leaveTypeRepository.findAll().stream().collect(Collectors.toMap(LeaveType::getId, Function.identity()));
        List<TypeRuleDto> rules = ruleRepository.findByVersionId(v.getId()).stream()
                .filter(r -> types.containsKey(r.getLeaveTypeId()))
                .map(r -> toDto(r, types.get(r.getLeaveTypeId())))
                .sorted(Comparator.comparing(TypeRuleDto::leaveTypeName, String.CASE_INSENSITIVE_ORDER))
                .toList();
        Map<UUID, String> names = userNames(v.getCreatedBy() == null ? Set.of() : Set.of(v.getCreatedBy()));
        return new VersionDetail(plan.getId(), plan.getName(), versionSummary(v, today(), names), rules);
    }

    /** The version in effect today (or the first one, before any is in effect). */
    @Transactional(readOnly = true)
    public VersionDetail currentVersion(UUID planId) {
        requirePlan(planId);
        LeavePlanVersion v = planRuleService.catalog(List.of()).versionAt(planId, today())
                .orElseThrow(() -> new NoSuchElementException("This plan has no version in effect"));
        return version(v.getId());
    }

    // ── Plans ───────────────────────────────────────────────────────────────────────────────────

    @Transactional
    public PlanDetail create(CreatePlanRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        String name = req.name().trim();
        if (planRepository.existsByNameIgnoreCase(name)) {
            throw new IllegalArgumentException("A leave plan named \"" + name + "\" already exists");
        }
        requireCompanyLeaveYear(req.leaveYearStartMonth());
        Map<UUID, LeaveType> types = validateRules(req.rules());
        LeavePlan plan = LeavePlan.builder()
                .name(name)
                .description(blankToNull(req.description()))
                .createdBy(actor.getId())
                .build();
        applyProration(plan, req.proration());
        if (req.cancellationAutoApprove() != null) plan.setCancellationAutoApprove(req.cancellationAutoApprove());
        plan = planRepository.save(plan);
        // The first version covers the whole current leave year, so the plan works for any assignment from now on.
        LeavePlanVersion v = versionRepository.save(LeavePlanVersion.builder()
                .planId(plan.getId()).version(1)
                .effectiveFrom(LeaveBalanceService.yearStart(LeaveBalanceService.leaveYearOf(today())))
                .createdBy(actor.getId()).build());
        writeRules(v.getId(), req.rules(), types);
        planRuleService.invalidate();
        auditService.log(actor.getId(), "LEAVE_PLAN_CREATED", plan.getId(), null,
                auditSnapshot.toJson(planSnapshot(plan, rulesSnapshot(v.getId()))));
        return detail(plan.getId());
    }

    @Transactional
    public PlanDetail update(UUID planId, UpdatePlanRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeavePlan plan = requirePlan(planId);
        String name = req.name().trim();
        if (planRepository.existsByNameIgnoreCaseAndIdNot(name, planId)) {
            throw new IllegalArgumentException("A leave plan named \"" + name + "\" already exists");
        }
        requireCompanyLeaveYear(req.leaveYearStartMonth());
        String before = auditSnapshot.toJson(planSnapshot(plan, null));
        LeaveAccrualService.Proration prorationBefore = LeaveAccrualService.Proration.of(plan);
        boolean changed = !plan.getName().equals(name) || !Objects.equals(plan.getDescription(), blankToNull(req.description()));
        plan.setName(name);
        plan.setDescription(blankToNull(req.description()));
        applyProration(plan, req.proration());
        if (req.cancellationAutoApprove() != null && req.cancellationAutoApprove() != plan.isCancellationAutoApprove()) {
            plan.setCancellationAutoApprove(req.cancellationAutoApprove());
            changed = true;
        }
        boolean prorationChanged = !prorationBefore.equals(LeaveAccrualService.Proration.of(plan));
        if (changed || prorationChanged) {
            planRepository.save(plan);
            planRuleService.invalidate();
            Map<String, Object> after = planSnapshot(plan, null);
            after.put(AuditTargetResolver.AFFECTED_EMPLOYEE_IDS, sortedIds(employeesOnPlan(plan.getId(), today(), today())));
            auditService.log(actor.getId(), "LEAVE_PLAN_UPDATED", plan.getId(), before, auditSnapshot.toJson(after));
        }
        if (prorationChanged) {
            // Joining / exit months already credited this year follow the new proration (other months are unchanged).
            accrualService.reconcile(null, LeaveBalanceService.yearStart(LeaveBalanceService.leaveYearOf(today())), false);
        }
        return detail(planId);
    }

    /** A new plan with the rules of {@code planId}'s version in effect today; no assignments are copied. */
    @Transactional
    public PlanDetail clone(UUID planId, ClonePlanRequest req, String actorEmail) {
        requirePlan(planId);
        VersionDetail source = currentVersion(planId);
        List<TypeRuleRequest> rules = source.rules().stream().map(r -> new TypeRuleRequest(r.leaveTypeId(), r.days(),
                r.creditFrequency(), r.carryForwardEnabled(), r.carryForwardMaxDays(), r.carryForwardExpiryMonths(),
                r.carryForwardPriority(), r.eligibility(), r.limits(), r.accrual(), r.yearEnd())).toList();
        LeavePlan from = requirePlan(planId);
        PlanDetail created = create(new CreatePlanRequest(req.name(), from.getDescription(), null, rules,
                prorationDto(from), from.isCancellationAutoApprove()), actorEmail);
        User actor = requireActor(actorEmail);
        auditService.log(actor.getId(), "LEAVE_PLAN_CLONED", created.plan().id(), null,
                auditSnapshot.toJson(Map.of("clonedFrom", from.getName(), "name", created.plan().name())));
        return created;
    }

    /** Inactive plans are skipped when resolving: their employees move to their rule's plan or the org default. */
    @Transactional
    public PlanDetail setActive(UUID planId, boolean active, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeavePlan plan = requirePlan(planId);
        if (!active && plan.isOrgDefault()) {
            throw new IllegalArgumentException("\"" + plan.getName() + "\" is the organization default plan and can't be "
                    + "deactivated. Make another plan the default first.");
        }
        if (plan.isActive() != active) {
            // Deactivating moves the plan's employees off it (so who is on it now); activating moves them on (so after).
            Set<UUID> affected = active ? null : employeesOnPlan(plan.getId(), today(), today());
            plan.setStatus(active ? LeavePlan.ACTIVE : LeavePlan.INACTIVE);
            planRepository.save(plan);
            planRuleService.invalidate();
            if (affected == null) affected = employeesOnPlan(plan.getId(), today(), today());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("name", plan.getName());
            after.put("status", plan.getStatus());
            after.put(AuditTargetResolver.AFFECTED_EMPLOYEE_IDS, sortedIds(affected));
            auditService.log(actor.getId(), "LEAVE_PLAN_STATUS_CHANGED", plan.getId(),
                    auditSnapshot.toJson(Map.of("name", plan.getName(), "status", active ? LeavePlan.INACTIVE : LeavePlan.ACTIVE)),
                    auditSnapshot.toJson(after));
            accrualService.reconcile(null, today(), false);
        }
        return detail(planId);
    }

    /** The plan of every employee with no allocation and no matching rule (new joiners included). */
    @Transactional
    public PlanDetail setDefault(UUID planId, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeavePlan plan = requirePlan(planId);
        if (!plan.isActive()) {
            throw new IllegalArgumentException("Only an active plan can be the organization default.");
        }
        if (!plan.isOrgDefault()) {
            Set<UUID> onPlanBefore = employeesOnPlan(planId, today(), today());
            String previous = planRepository.findFirstByOrgDefaultTrue().map(LeavePlan::getName).orElse(null);
            planRepository.clearOrgDefault();
            plan = requirePlan(planId);
            plan.setOrgDefault(true);
            planRepository.save(plan);
            planRuleService.invalidate();
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("defaultPlan", previous);
            // Affected: the employees with no allocation or rule, who move onto this plan.
            Set<UUID> moved = new HashSet<>(employeesOnPlan(planId, today(), today()));
            moved.removeAll(onPlanBefore);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("defaultPlan", plan.getName());
            after.put(AuditTargetResolver.AFFECTED_EMPLOYEE_IDS, sortedIds(moved));
            auditService.log(actor.getId(), "LEAVE_PLAN_SET_AS_DEFAULT", plan.getId(), auditSnapshot.toJson(before),
                    auditSnapshot.toJson(after));
            accrualService.reconcile(null, today(), false);
        }
        return detail(planId);
    }

    /** Only a plan that never governed anyone can be deleted; otherwise deactivate it. */
    @Transactional
    public void delete(UUID planId, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeavePlan plan = requirePlan(planId);
        if (plan.isOrgDefault()) {
            throw new IllegalArgumentException("\"" + plan.getName() + "\" is the organization default plan and can't be deleted.");
        }
        if (allocationRepository.countByPlanId(planId) > 0
                || assignmentRuleRepository.existsByDomainAndTargetId(AssignmentDomain.LEAVE_PLAN, planId)
                || ruleAssignmentRepository.existsByDomainAndTargetId(AssignmentDomain.LEAVE_PLAN, planId)) {
            throw new IllegalStateException("\"" + plan.getName() + "\" has been assigned to employees (directly or by a rule), "
                    + "so it can't be deleted. Deactivate it instead.");
        }
        String before = auditSnapshot.toJson(planSnapshot(plan, null));
        planRepository.delete(plan); // versions, rules and "applies to" go with it (ON DELETE CASCADE)
        planRuleService.invalidate();
        auditService.log(actor.getId(), "LEAVE_PLAN_DELETED", planId, before, null);
    }

    // ── Versions ────────────────────────────────────────────────────────────────────────────────

    /** Saving a version: change the rules of the version viewed in place, or start a new version from a date. */
    public static final String MODE_UPDATE = "UPDATE";
    public static final String MODE_CREATE = "CREATE";

    /** What one save changes in a later version: its merged rules (null = nothing to write), and what was applied / kept. */
    private record LaterPlan(LeavePlanVersion version, List<TypeRuleRequest> rules, List<String> applied, List<String> kept,
                             String problem) {}

    /**
     * Everything a save will do, worked out before anything is written (the impact preview shows it, the save applies it).
     * {@code target}: the version updated (UPDATE) or null (CREATE: {@code covering} is split at {@code from}).
     */
    private record SavePlan(LeavePlan plan, String mode, LeavePlanVersion target, LeavePlanVersion covering, LocalDate from,
                            LocalDate to, List<TypeRuleRequest> rules, Map<UUID, LeaveType> types, String beforeRules,
                            String newRules, boolean nothingChanged, List<RuleChange> changes, Set<UUID> changedTypeIds,
                            List<LaterPlan> later) {
        boolean anyLaterChange() {
            return later.stream().anyMatch(l -> l.rules() != null);
        }
    }

    /**
     * Saves the plan's rules.
     * <ul>
     *   <li>UPDATE: the version viewed ({@code baseVersionId}) gets the rules; its dates stay. Not a past version: past
     *   versions are history (change the past with a new version from a past date).</li>
     *   <li>CREATE: a new version from {@code effectiveFrom} (not before the current leave year, not on a date a version
     *   already starts on); the version it starts in ends the day before, and it runs until the next version.</li>
     * </ul>
     * What changed since the base version is carried into every later version, setting by setting, unless that version
     * changed the same setting itself. Versions are then numbered in date order. Unchanged rules write nothing.
     * "Re-credit" recalculates the months already credited of this plan's employees only.
     */
    @Transactional
    public PlanDetail saveVersion(UUID planId, SaveVersionRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        SavePlan p = planSave(planId, req);
        if (p.nothingChanged()) return detail(planId);

        LeavePlanVersion target;
        if (MODE_UPDATE.equals(p.mode())) {
            target = p.target();
            replaceRules(target, p.rules(), p.types());
        } else {
            if (p.covering() != null) {
                p.covering().setEffectiveTo(p.from().minusDays(1));
                versionRepository.saveAndFlush(p.covering());
            }
            int number = versionRepository.findByPlanIdOrderByEffectiveFromAsc(planId).stream()
                    .mapToInt(LeavePlanVersion::getVersion).max().orElse(0) + 1;
            target = versionRepository.save(LeavePlanVersion.builder()
                    .planId(planId).version(number).effectiveFrom(p.from()).effectiveTo(p.to())
                    .createdBy(actor.getId()).build());
            writeRules(target.getId(), p.rules(), p.types());
        }
        target.setCreatedBy(actor.getId());
        versionRepository.save(target);
        List<Map<String, Object>> carried = new ArrayList<>();
        for (LaterPlan l : p.later()) {
            if (l.rules() == null) continue;
            replaceRules(l.version(), l.rules(), validateRules(l.rules()));
            carried.add(Map.of("from", l.version().getEffectiveFrom().toString(), "applied", l.applied(), "kept", l.kept()));
        }
        renumber(planId);
        planRuleService.invalidate();

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("plan", p.plan().getName());
        before.put("rules", p.beforeRules());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("plan", p.plan().getName());
        after.put("mode", p.mode());
        after.put("version", target.getVersion());
        after.put("effectiveFrom", p.from().toString());
        after.put("effectiveTo", p.to() == null ? null : p.to().toString());
        after.put("rules", p.newRules());
        after.put("carriedIntoLaterVersions", carried);
        after.put("recreditCredited", req.recreditCredited());
        int changedBalances = 0;
        if (req.recreditCredited()) {
            Set<UUID> employees = employeesOnPlan(planId, p.from(), today());
            if (!employees.isEmpty()) {
                changedBalances = accrualService.reconcile(employees, p.from(),
                        p.from().equals(LeaveBalanceService.yearStart(LeaveBalanceService.leaveYearOf(p.from()))));
            }
        }
        after.put("balancesUpdated", changedBalances);
        after.put(AuditTargetResolver.AFFECTED_EMPLOYEE_IDS, sortedIds(employeesGovernedBy(p)));
        auditService.log(actor.getId(), "LEAVE_PLAN_VERSION_SAVED", p.plan().getId(), auditSnapshot.toJson(before), auditSnapshot.toJson(after));
        return detail(planId);
    }

    /**
     * The employees a version save governs: those on the plan in the dates it covers, its own version's and on into
     * later versions it is carried into (up to 12 months ahead when open-ended). The impact review counts these, and
     * the audit entry records them as the affected employees.
     */
    private Set<UUID> employeesGovernedBy(SavePlan p) {
        LocalDate to = p.anyLaterChange() ? null : p.to();
        LocalDate checkUntil = to != null ? to : (p.from().isAfter(today()) ? p.from() : today()).plusMonths(12);
        return employeesOnPlan(p.plan().getId(), p.from(), checkUntil);
    }

    /** Ids in a stable order for an audit snapshot. */
    private static List<String> sortedIds(Set<UUID> ids) {
        return ids.stream().map(UUID::toString).sorted().toList();
    }

    /** What {@link #saveVersion} would do with {@code req}, without saving anything. */
    @Transactional(readOnly = true)
    public VersionImpact previewVersion(UUID planId, SaveVersionRequest req) {
        SavePlan p = planSave(planId, req);
        List<LaterVersionChange> later = p.later().stream().map(l -> new LaterVersionChange(l.version().getVersion(),
                l.version().getEffectiveFrom(), l.version().getEffectiveTo(), l.applied(), l.kept(), l.problem())).toList();
        long employees = 0, pending = 0, approved = 0;
        if (!p.nothingChanged()) {
            LocalDate to = p.anyLaterChange() ? null : p.to();
            Set<UUID> ids = employeesGovernedBy(p);
            employees = ids.size();
            if (!ids.isEmpty() && !p.changedTypeIds().isEmpty()) {
                LocalDate until = to != null ? to : LocalDate.of(9999, 12, 31);
                pending = leaveRequestRepository.countForPlanChange(ids, p.changedTypeIds(), "PENDING", p.from(), until);
                approved = leaveRequestRepository.countForPlanChange(ids, p.changedTypeIds(), "APPROVED", p.from(), until);
            }
        }
        return new VersionImpact(p.mode(), p.target() == null ? null : p.target().getVersion(), p.from(), p.to(),
                p.nothingChanged(), p.changes(), later, employees, pending, approved, !p.from().isAfter(today()));
    }

    /**
     * Deletes a scheduled (future) version: the version before it runs on in its place. A version in effect or past
     * stays — it governed (or governs) leave already.
     */
    @Transactional
    public PlanDetail deleteVersion(UUID versionId, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeavePlanVersion v = versionRepository.findById(versionId)
                .orElseThrow(() -> new NoSuchElementException("Leave plan version not found"));
        LeavePlan plan = requirePlan(v.getPlanId());
        if (!v.getEffectiveFrom().isAfter(today())) {
            throw new IllegalArgumentException("Only a scheduled version (one that starts after today) can be deleted. "
                    + "v" + v.getVersion() + " has already taken effect.");
        }
        List<LeavePlanVersion> versions = versionRepository.findByPlanIdOrderByEffectiveFromAsc(plan.getId());
        LeavePlanVersion previous = versions.stream().filter(x -> x.getEffectiveFrom().isBefore(v.getEffectiveFrom()))
                .max(Comparator.comparing(LeavePlanVersion::getEffectiveFrom)).orElse(null);
        if (previous == null) {
            throw new IllegalArgumentException("v" + v.getVersion() + " is the plan's first version, so it can't be deleted.");
        }
        String before = auditSnapshot.toJson(Map.of("plan", plan.getName(), "version", v.getVersion(),
                "effectiveFrom", v.getEffectiveFrom().toString(), "rules", rulesSnapshot(v.getId())));
        LocalDate end = v.getEffectiveTo();
        Set<UUID> affected = employeesOnPlan(plan.getId(), v.getEffectiveFrom(), end != null ? end : v.getEffectiveFrom().plusMonths(12));
        versionRepository.delete(v); // its rules go with it (ON DELETE CASCADE)
        versionRepository.flush();
        previous.setEffectiveTo(end);
        versionRepository.saveAndFlush(previous);
        renumber(plan.getId());
        planRuleService.invalidate();
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("plan", plan.getName());
        after.put("extendedVersion", previous.getVersion());
        after.put("extendedTo", end == null ? null : end.toString());
        after.put(AuditTargetResolver.AFFECTED_EMPLOYEE_IDS, sortedIds(affected));
        auditService.log(actor.getId(), "LEAVE_PLAN_VERSION_DELETED", plan.getId(), before, auditSnapshot.toJson(after));
        return detail(plan.getId());
    }

    /** Works out a save (see {@link #saveVersion}); refuses what it can't do. Writes nothing. */
    private SavePlan planSave(UUID planId, SaveVersionRequest req) {
        LeavePlan plan = requirePlan(planId);
        String mode = req.mode() == null ? MODE_CREATE : req.mode();
        LocalDate today = today();
        Map<UUID, LeaveType> types = validateRules(req.rules());
        List<LeavePlanVersion> versions = versionRepository.findByPlanIdOrderByEffectiveFromAsc(planId);
        LeavePlanVersion base = req.baseVersionId() == null ? null : versions.stream()
                .filter(v -> v.getId().equals(req.baseVersionId())).findFirst()
                .orElseThrow(() -> new NoSuchElementException("That version isn't part of this plan (it may have been deleted)."));

        LeavePlanVersion target = null;
        LeavePlanVersion covering = null;
        LocalDate from;
        LocalDate to;
        if (MODE_UPDATE.equals(mode)) {
            if (base == null) throw new IllegalArgumentException("Choose the version to update.");
            target = base;
            if (target.getEffectiveTo() != null && target.getEffectiveTo().isBefore(today)) {
                throw new IllegalArgumentException("v" + target.getVersion() + " is in the past and is kept as history. To change "
                        + "the rules for those dates, create a new version from the date the change should start.");
            }
            from = target.getEffectiveFrom();
            to = target.getEffectiveTo();
        } else {
            from = req.effectiveFrom();
            if (from == null) throw new IllegalArgumentException("Choose the date the new version takes effect from.");
            int currentYear = LeaveBalanceService.leaveYearOf(today);
            if (from.isBefore(LeaveBalanceService.yearStart(currentYear))) {
                throw new IllegalArgumentException("Rules can't take effect before " + fmt(LeaveBalanceService.yearStart(currentYear))
                        + ": earlier leave years are closed.");
            }
            LocalDate start = from;
            Optional<LeavePlanVersion> sameDay = versions.stream().filter(v -> v.getEffectiveFrom().equals(start)).findFirst();
            if (sameDay.isPresent()) {
                throw new IllegalArgumentException("v" + sameDay.get().getVersion() + " already starts on " + fmt(from)
                        + ". Open v" + sameDay.get().getVersion() + " and update it instead.");
            }
            covering = versions.stream().filter(v -> v.covers(start)).findFirst().orElse(null);
            to = versions.stream().map(LeavePlanVersion::getEffectiveFrom).filter(d -> d.isAfter(start))
                    .min(Comparator.naturalOrder()).map(d -> d.minusDays(1)).orElse(null);
            if (base == null) base = covering;
        }

        // "Nothing changed" is against what the dates have now: the version updated, or the one the new version splits.
        LeavePlanVersion now = target != null ? target : covering;
        String newRules = rulesSnapshotOf(req.rules());
        String beforeRules = now == null ? null : rulesSnapshotOf(requestsOf(now.getId()));
        boolean nothingChanged = newRules.equals(beforeRules);

        // What changed since the rules on screen were loaded, setting by setting.
        Map<UUID, List<TypeRuleRequest>> ruleCache = new HashMap<>();
        List<TypeRuleRequest> baseRules = base == null ? List.of() : ruleCache.computeIfAbsent(base.getId(), this::requestsOf);
        Map<UUID, Map<String, Object>> baseCanon = canonicalByType(baseRules);
        Map<UUID, Map<String, Object>> newCanon = canonicalByType(req.rules());
        Map<UUID, TypeRuleRequest> newById = byType(req.rules());
        List<RuleChange> changes = new ArrayList<>();
        Set<UUID> changedTypeIds = new HashSet<>();
        Map<UUID, List<RuleUnit>> changedUnits = new LinkedHashMap<>();
        Set<UUID> allTypes = new java.util.LinkedHashSet<>(baseCanon.keySet());
        allTypes.addAll(newCanon.keySet());
        for (UUID typeId : allTypes) {
            String typeName = typeName(typeId);
            Map<String, Object> b = baseCanon.get(typeId);
            Map<String, Object> n = newCanon.get(typeId);
            if (b == null || n == null) {
                changes.add(new RuleChange(typeName, "In this plan", b == null ? "No" : "Yes", n == null ? "No" : "Yes"));
                changedTypeIds.add(typeId);
                continue;
            }
            for (RuleUnit u : RULE_UNITS) {
                if (!u.sameIn(b, n)) {
                    changes.add(new RuleChange(typeName, u.label(), u.show(b), u.show(n)));
                    changedTypeIds.add(typeId);
                    changedUnits.computeIfAbsent(typeId, k -> new ArrayList<>()).add(u);
                }
            }
        }

        // Carried into every later version, where that version still has the base's value.
        List<LaterPlan> later = new ArrayList<>();
        LocalDate laterThan = from;
        UUID targetId = target == null ? null : target.getId();
        for (LeavePlanVersion l : versions) {
            if (!l.getEffectiveFrom().isAfter(laterThan) || l.getId().equals(targetId)) continue;
            if (changes.isEmpty()) {
                later.add(new LaterPlan(l, null, List.of(), List.of(), null));
                continue;
            }
            List<TypeRuleRequest> lRules = ruleCache.computeIfAbsent(l.getId(), this::requestsOf);
            later.add(carryInto(l, lRules, baseCanon, newCanon, newById, changedUnits));
        }
        return new SavePlan(plan, mode, target, covering, from, to, req.rules(), types, beforeRules, newRules, nothingChanged,
                changes, changedTypeIds, later);
    }

    /** One later version with the change carried in (see {@link #planSave}). */
    private LaterPlan carryInto(LeavePlanVersion l, List<TypeRuleRequest> lRules, Map<UUID, Map<String, Object>> baseCanon,
                                Map<UUID, Map<String, Object>> newCanon, Map<UUID, TypeRuleRequest> newById,
                                Map<UUID, List<RuleUnit>> changedUnits) {
        Map<UUID, Map<String, Object>> lCanon = canonicalByType(lRules);
        Map<UUID, TypeRuleRequest> merged = new LinkedHashMap<>(byType(lRules));
        String own = " (v" + l.getVersion() + " has its own)";
        List<String> applied = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        Set<UUID> allTypes = new java.util.LinkedHashSet<>(baseCanon.keySet());
        allTypes.addAll(newCanon.keySet());
        for (UUID typeId : allTypes) {
            String typeName = typeName(typeId);
            boolean inBase = baseCanon.containsKey(typeId), inNew = newCanon.containsKey(typeId), inLater = lCanon.containsKey(typeId);
            if (inBase && !inNew) { // removed from the plan
                if (inLater) {
                    merged.remove(typeId);
                    applied.add(typeName + ": removed from the plan");
                }
            } else if (!inBase && inNew) { // added to the plan
                if (!inLater) {
                    merged.put(typeId, newById.get(typeId));
                    applied.add(typeName + ": added to the plan");
                } else {
                    kept.add(typeName + ": its rules" + own);
                }
            } else if (inBase && inLater) {
                ObjectNode tree = null;
                for (RuleUnit u : changedUnits.getOrDefault(typeId, List.of())) {
                    if (u.sameIn(lCanon.get(typeId), baseCanon.get(typeId))) {
                        if (tree == null) tree = RULE_JSON.valueToTree(normalized(merged.get(typeId)));
                        ObjectNode source = RULE_JSON.valueToTree(normalized(newById.get(typeId)));
                        for (String path : u.paths()) copyPath(source, tree, path);
                        applied.add(typeName + ": " + u.label());
                    } else {
                        kept.add(typeName + ": " + u.label() + own);
                    }
                }
                if (tree != null) merged.put(typeId, RULE_JSON.convertValue(tree, TypeRuleRequest.class));
            } else if (inBase && !inLater && inNew && changedUnits.containsKey(typeId)) {
                kept.add(typeName + ": not in v" + l.getVersion());
            }
        }
        if (applied.isEmpty()) return new LaterPlan(l, null, List.of(), kept, null);
        List<TypeRuleRequest> rules = new ArrayList<>(merged.values());
        try {
            validateRules(rules);
        } catch (IllegalArgumentException | NoSuchElementException e) {
            return new LaterPlan(l, null, List.of(), kept, "Not carried into v" + l.getVersion() + ": " + e.getMessage());
        }
        return new LaterPlan(l, rules, applied, kept, null);
    }

    /** A version's rules replaced by {@code rules} (dates and number unchanged). */
    private void replaceRules(LeavePlanVersion v, List<TypeRuleRequest> rules, Map<UUID, LeaveType> types) {
        ruleRepository.deleteAll(ruleRepository.findByVersionId(v.getId()));
        ruleRepository.flush();
        writeRules(v.getId(), rules, types);
    }

    /**
     * Numbers the plan's versions 1, 2, 3 … in date order. Two passes, as (plan, version) is unique: first out of the
     * way, then the final numbers.
     */
    private void renumber(UUID planId) {
        List<LeavePlanVersion> versions = versionRepository.findByPlanIdOrderByEffectiveFromAsc(planId);
        boolean inOrder = true;
        for (int i = 0; i < versions.size(); i++) inOrder &= versions.get(i).getVersion() == i + 1;
        if (inOrder) return;
        for (LeavePlanVersion v : versions) {
            v.setVersion(v.getVersion() + RENUMBER_OFFSET);
            versionRepository.saveAndFlush(v);
        }
        for (int i = 0; i < versions.size(); i++) {
            versions.get(i).setVersion(i + 1);
            versionRepository.saveAndFlush(versions.get(i));
        }
    }

    private static final int RENUMBER_OFFSET = 100_000;

    /**
     * The employees whose plan is {@code planId} on {@code from} or on the 1st of any month after it up to {@code until}
     * (the days accrual looks at), whether by allocation, assignment rule or as the org default.
     */
    Set<UUID> employeesOnPlan(UUID planId, LocalDate from, LocalDate until) {
        List<LocalDate> dates = new ArrayList<>();
        dates.add(from);
        for (LocalDate d = from.withDayOfMonth(1).plusMonths(1); !d.isAfter(until) && dates.size() < 37; d = d.plusMonths(1)) {
            dates.add(d);
        }
        LeavePlanCatalog catalog = planRuleService.catalogForAll();
        Set<UUID> out = new HashSet<>();
        for (LeaveEmployeeProfile e : employeeRepository.findLeaveProfiles()) {
            for (LocalDate d : dates) {
                LeavePlanCatalog.PlanResolution r = catalog.planOf(e.userId(), d);
                if (r != null && planId.equals(r.planId())) {
                    out.add(e.userId());
                    break;
                }
            }
        }
        return out;
    }

    // ── Settings, for carrying a change into later versions ─────────────────────────────────────

    private static final ObjectMapper RULE_JSON = new ObjectMapper();

    /**
     * One setting of a leave type's rule as HR sees it: its keys in the canonical snapshot ({@link #rulesSnapshotOf})
     * and the fields of {@link TypeRuleRequest} that hold it. Changed (and carried) as a whole.
     */
    record RuleUnit(String label, List<String> keys, List<String> paths) {
        boolean sameIn(Map<String, Object> a, Map<String, Object> b) {
            for (String k : keys) if (!Objects.equals(a.get(k), b.get(k))) return false;
            return true;
        }

        String show(Map<String, Object> m) {
            if (keys.contains("days")) {
                Object mode = m.get("entitlementMode");
                if (mode != null && !LeavePlanTypeRule.MODE_QUOTA.equals(mode)) return mode.equals(LeavePlanTypeRule.MODE_UNLIMITED) ? "Unlimited" : "Earned only";
                return showValue(m.get("days"));
            }
            if (paths.equals(List.of("eligibility"))) return "Changed";
            if (keys.size() == 1) return showValue(m.get(keys.get(0)));
            // "On: max 5 days, expires after 3 months" — a setting switched off is just "Off".
            Object first = m.get(keys.get(0));
            if (Boolean.FALSE.equals(first)) return "Off";
            List<String> parts = new ArrayList<>();
            for (String k : keys.subList(first instanceof Boolean ? 1 : 0, keys.size())) {
                Object v = m.get(k);
                if (v == null || Boolean.FALSE.equals(v)) continue;
                String f = KEY_FORMATS.getOrDefault(k, "{v}");
                parts.add(f.replace("{v}", v instanceof Boolean ? "" : v.toString().toLowerCase(Locale.ROOT).replace('_', ' ')).trim());
            }
            if (first instanceof Boolean) return parts.isEmpty() ? "On" : "On: " + String.join(", ", parts);
            return parts.isEmpty() ? "—" : String.join(", ", parts);
        }

        private static final Map<String, String> KEY_FORMATS = Map.ofEntries(
                Map.entry("carryForwardMaxDays", "max {v} days"),
                Map.entry("carryForwardExpiryMonths", "expires after {v} months"),
                Map.entry("noticeDays", "{v} days' notice"),
                Map.entry("noticeAppliesOverDays", "for requests over {v} days"),
                Map.entry("sandwichAppliesTo", "{v}"),
                Map.entry("sandwichMinDays", "from {v} days"),
                Map.entry("sandwichAcrossRequests", "across requests"),
                Map.entry("accrualPauseLopOverDays", "pause over {v} days of loss of pay"),
                Map.entry("accrualPauseUnpaidOverDays", "pause over {v} days of unpaid leave"),
                Map.entry("carryForwardExpiryMonth", "month {v}"),
                Map.entry("carryForwardExpiryDay", "day {v}"),
                Map.entry("encashMaxDays", "max {v} days"),
                Map.entry("encashBasis", "on {v}"),
                Map.entry("encashDivisor", "÷ {v}"));

        private static String showValue(Object v) {
            if (v == null) return "—";
            if (v instanceof Boolean b) return b ? "On" : "Off";
            if (v instanceof List<?> l) return l.isEmpty() ? "None" : l.size() + " selected";
            return v.toString();
        }
    }

    /** Every setting of a rule (the canonical keys not listed are derived: leaveTypeCode, minHours). */
    static final List<RuleUnit> RULE_UNITS = List.of(
            unit("Days per year", List.of("days", "entitlementMode"), List.of("days", "limits.entitlementMode")),
            unit("Credit frequency", "creditFrequency", "creditFrequency"),
            unit("Carry forward", List.of("carryForwardEnabled", "carryForwardMaxDays", "carryForwardExpiryMonths"),
                    List.of("carryForwardEnabled", "carryForwardMaxDays", "carryForwardExpiryMonths")),
            unit("Carry-forward order", "carryForwardPriority", "carryForwardPriority"),
            unit("Who can take it", List.of("genders", "departmentIds", "locationIds", "employmentTypes", "includeEmployeeIds",
                    "excludeEmployeeIds", "maritalStatuses", "grades", "minTenureMonths", "allowedDuringProbation"), List.of("eligibility")),
            unit("Min days per request", "minDaysPerRequest", "limits.minDaysPerRequest"),
            unit("Max days per request", "maxDaysPerRequest", "limits.maxDaysPerRequest"),
            unit("Max requests per month", "maxRequestsPerMonth", "limits.maxRequestsPerMonth"),
            unit("Max days in a row", "maxConsecutiveDays", "limits.maxConsecutiveDays"),
            unit("Notice", List.of("noticeDays", "noticeAppliesOverDays"), List.of("limits.noticeDays", "limits.noticeAppliesOverDays")),
            unit("Half days", "allowHalfDay", "limits.allowHalfDay"),
            unit("Leave by the hour", "allowHourly", "limits.allowHourly"),
            unit("Attachment needed over", "attachmentRequiredOverDays", "limits.attachmentRequiredOverDays"),
            unit("Attachment file types", "attachmentAllowedTypes", "limits.attachmentAllowedTypes"),
            unit("Can't be taken next to", "notNextTo", "limits.notNextToTypeIds"),
            unit("Sandwich rule", List.of("sandwichEnabled", "sandwichAppliesTo", "sandwichMinDays", "sandwichAcrossRequests"),
                    List.of("limits.sandwichEnabled", "limits.sandwichAppliesTo", "limits.sandwichMinDays", "limits.sandwichAcrossRequests")),
            unit("Back-dating window", "backdateWindowDays", "limits.backdateWindowDays"),
            unit("Below zero up to", "negativeBalanceLimitDays", "limits.negativeBalanceLimitDays"),
            unit("Credit timing", "creditTiming", "accrual.timing"),
            unit("Accrual pause", List.of("accrualPauseLopOverDays", "accrualPauseUnpaidOverDays"),
                    List.of("accrual.pauseLopOverDays", "accrual.pauseUnpaidOverDays")),
            unit("Carry-forward limit (%)", "carryForwardMaxPercent", "yearEnd.carryForwardMaxPercent"),
            unit("Carry-forward expiry date", List.of("carryForwardExpiryMonth", "carryForwardExpiryDay"),
                    List.of("yearEnd.carryForwardExpiryMonth", "yearEnd.carryForwardExpiryDay")),
            unit("Encashment", List.of("encashEnabled", "encashMaxDays", "encashBasis", "encashDivisor"),
                    List.of("yearEnd.encashEnabled", "yearEnd.encashMaxDays", "yearEnd.encashBasis", "yearEnd.encashDivisor")));

    private static RuleUnit unit(String label, String key, String path) {
        return new RuleUnit(label, List.of(key), List.of(path));
    }

    private static RuleUnit unit(String label, List<String> keys, List<String> paths) {
        return new RuleUnit(label, keys, paths);
    }

    /** The rule with its limits / accrual / year-end settings filled in, so every path exists when copied. */
    private static TypeRuleRequest normalized(TypeRuleRequest r) {
        return new TypeRuleRequest(r.leaveTypeId(), r.days(), r.creditFrequency(), r.carryForwardEnabled(),
                r.carryForwardMaxDays(), r.carryForwardExpiryMonths(), r.carryForwardPriority(), r.eligibility(), limitsOf(r),
                r.accrual() == null ? AccrualSettings.DEFAULTS : r.accrual(),
                r.yearEnd() == null ? YearEndSettings.DEFAULTS : r.yearEnd());
    }

    /** Copies "a" or "a.b" from {@code source} into {@code target}. */
    private static void copyPath(ObjectNode source, ObjectNode target, String path) {
        int dot = path.indexOf('.');
        if (dot < 0) {
            target.set(path, source.get(path) == null ? NullNode.getInstance() : source.get(path).deepCopy());
            return;
        }
        String parent = path.substring(0, dot);
        JsonNode s = source.get(parent);
        if (!(s instanceof ObjectNode sObj)) return;
        JsonNode t = target.get(parent);
        ObjectNode tObj = t instanceof ObjectNode o ? o : target.putObject(parent);
        copyPath(sObj, tObj, path.substring(dot + 1));
    }

    private Map<UUID, TypeRuleRequest> byType(List<TypeRuleRequest> rules) {
        Map<UUID, TypeRuleRequest> out = new LinkedHashMap<>();
        for (TypeRuleRequest r : rules) out.put(r.leaveTypeId(), r);
        return out;
    }

    private String typeName(UUID typeId) {
        return leaveTypeRepository.findById(typeId).map(LeaveType::getName).orElse("A leave type");
    }

    private static String fmt(LocalDate d) {
        return d.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH));
    }

    // ── Rules ───────────────────────────────────────────────────────────────────────────────────

    /** Checks the rules and returns their leave types by id. A plan needs at least one leave type. */
    Map<UUID, LeaveType> validateRules(List<TypeRuleRequest> rules) {
        if (rules == null || rules.isEmpty()) {
            // Employees on a plan can only apply for its types, so an empty plan would leave them nothing.
            throw new IllegalArgumentException("Select at least one leave type for this plan.");
        }
        Map<UUID, LeaveType> types = new HashMap<>();
        Set<UUID> seen = new HashSet<>();
        for (TypeRuleRequest r : rules) {
            if (!seen.add(r.leaveTypeId())) {
                throw new IllegalArgumentException("A leave type can be in a plan only once.");
            }
            LeaveType type = leaveTypeRepository.findById(r.leaveTypeId())
                    .orElseThrow(() -> new NoSuchElementException("Leave type not found: " + r.leaveTypeId()));
            if (type.isOptionalHoliday()) {
                throw new IllegalArgumentException(type.getName() + " isn't part of a leave plan: each location's allowance "
                        + "is set on the Holidays page.");
            }
            types.put(type.getId(), type);
            RuleLimits l = limitsOf(r);
            String mode = modeOf(type, l);
            if (!LeavePlanTypeRule.MODE_QUOTA.equals(mode) && !type.isAnnualBalance() && !type.isCompOff()) {
                throw new IllegalArgumentException(type.getName() + ": only regular paid leave can be unlimited or earned-only.");
            }
            if (type.isPaid() && r.days() == null && LeavePlanTypeRule.MODE_QUOTA.equals(mode)) {
                throw new IllegalArgumentException(type.getName() + ": days are required for a paid leave type.");
            }
            if (r.carryForwardEnabled() && LeavePlanTypeRule.MODE_UNLIMITED.equals(mode)) {
                throw new IllegalArgumentException(type.getName() + ": unlimited leave has no balance to carry forward.");
            }
            validateLimits(type, l);
            validateAdvanceLimit(type, r, l);
            validateYearEnd(type, r);
            if (r.carryForwardEnabled() && !type.isAnnualBalance()) {
                throw new IllegalArgumentException(type.getName() + ": carry-forward is only available for regular paid leave "
                        + "(not unpaid or per-occurrence leave such as Maternity).");
            }
            EligibilityConfig e = r.eligibility();
            if (e != null) {
                for (String id : nullSafe(e.departmentIds())) parseUuid(id, "department");
                for (String id : nullSafe(e.locationIds())) parseUuid(id, "location");
            }
        }
        return types;
    }

    private void writeRules(UUID versionId, List<TypeRuleRequest> rules, Map<UUID, LeaveType> types) {
        for (TypeRuleRequest req : rules) {
            LeaveType type = types.get(req.leaveTypeId());
            boolean annual = type.isAnnualBalance();
            RuleLimits l = limitsOf(req);
            String mode = modeOf(type, l);
            boolean quota = LeavePlanTypeRule.MODE_QUOTA.equals(mode);
            LeavePlanTypeRule rule = ruleRepository.save(LeavePlanTypeRule.builder()
                    .versionId(versionId)
                    .leaveTypeId(type.getId())
                    .days(!type.isPaid() ? null : quota ? req.days() : BigDecimal.ZERO)
                    .entitlementMode(mode)
                    .minDaysPerRequest(l.minDaysPerRequest())
                    .maxDaysPerRequest(l.maxDaysPerRequest())
                    .maxRequestsPerMonth(l.maxRequestsPerMonth())
                    .maxRequestsPerYear(null) // no yearly cap: the leave year and its balance limit a year
                    .maxConsecutiveDays(l.maxConsecutiveDays())
                    .noticeDays(l.noticeDays())
                    .noticeAppliesOverDays(l.noticeDays() == null ? null : l.noticeAppliesOverDays())
                    .allowHalfDay(l.allowHalfDay() == null || l.allowHalfDay())
                    .allowHourly(l.allowHourly())
                    .minHours(l.allowHourly() ? l.minHours() : null)
                    .attachmentRequiredOverDays(l.attachmentRequiredOverDays())
                    .attachmentAllowedTypes(normalizedExtensions(l.attachmentAllowedTypes()))
                    .attachmentMaxMb(null) // always LeaveRuleValidator.ATTACHMENT_MAX_MB
                    .sandwichEnabled(sandwichOn(type, l))
                    .sandwichAppliesTo(sandwichAppliesTo(l))
                    .sandwichMinDays(sandwichOn(type, l) ? l.sandwichMinDays() : null)
                    .sandwichAcrossRequests(sandwichOn(type, l) && l.sandwichAcrossRequests())
                    .backdateWindowDays(backdateOf(l))
                    .negativeBalanceLimitDays(negativeOf(l))
                    .creditFrequency(annual && req.creditFrequency() != null ? req.creditFrequency() : LeaveEntitlementPolicy.YEARLY)
                    .creditTiming(accrualOf(type, req).timing())
                    .accrualPauseLopOverDays(accrualOf(type, req).pauseLopOverDays())
                    .accrualPauseUnpaidOverDays(accrualOf(type, req).pauseUnpaidOverDays())
                    .carryForwardMaxPercent(yearEndOf(type, req, modeOf(type, limitsOf(req))).carryForwardMaxPercent())
                    .carryForwardExpiryMonth(yearEndOf(type, req, modeOf(type, limitsOf(req))).carryForwardExpiryMonth())
                    .carryForwardExpiryDay(yearEndOf(type, req, modeOf(type, limitsOf(req))).carryForwardExpiryDay())
                    .encashEnabled(yearEndOf(type, req, modeOf(type, limitsOf(req))).encashEnabled())
                    .encashMaxDays(yearEndOf(type, req, modeOf(type, limitsOf(req))).encashMaxDays())
                    .encashBasis(yearEndOf(type, req, modeOf(type, limitsOf(req))).encashBasis())
                    .encashDivisor(yearEndOf(type, req, modeOf(type, limitsOf(req))).encashDivisor())
                    .carryForwardEnabled(annual && req.carryForwardEnabled())
                    .carryForwardMaxDays(annual && req.carryForwardEnabled() ? req.carryForwardMaxDays() : null)
                    .carryForwardExpiryMonths(annual && req.carryForwardEnabled() ? req.carryForwardExpiryMonths() : null)
                    .carryForwardPriority(req.carryForwardPriority() != null ? req.carryForwardPriority() : LeaveType.CF_FIRST)
                    .minTenureMonths(LeaveEligibilityService.clean(req.eligibility()).minTenureMonths())
                    .allowedDuringProbation(LeaveEligibilityService.clean(req.eligibility()).allowedDuringProbation())
                    .build());
            EligibilityConfig c = LeaveEligibilityService.clean(req.eligibility());
            List<LeavePlanTypeEligibility> values = new ArrayList<>();
            c.genders().forEach(v -> values.add(eligibility(rule.getId(), LeavePlanTypeEligibility.GENDER, v)));
            c.departmentIds().forEach(v -> values.add(eligibility(rule.getId(), LeavePlanTypeEligibility.DEPARTMENT, v)));
            c.locationIds().forEach(v -> values.add(eligibility(rule.getId(), LeavePlanTypeEligibility.LOCATION, v)));
            c.employmentTypes().forEach(v -> values.add(eligibility(rule.getId(), LeavePlanTypeEligibility.EMPLOYMENT_TYPE, v)));
            c.maritalStatuses().forEach(v -> values.add(eligibility(rule.getId(), LeavePlanTypeEligibility.MARITAL_STATUS, v)));
            c.grades().forEach(v -> values.add(eligibility(rule.getId(), LeavePlanTypeEligibility.GRADE, v)));
            eligibilityRepository.saveAll(values);
            List<LeavePlanTypeOverride> overrides = new ArrayList<>();
            c.includeEmployeeIds().forEach(id -> overrides.add(LeavePlanTypeOverride.builder()
                    .ruleId(rule.getId()).employeeUserId(id).mode(LeavePlanTypeOverride.INCLUDE).build()));
            c.excludeEmployeeIds().forEach(id -> overrides.add(LeavePlanTypeOverride.builder()
                    .ruleId(rule.getId()).employeeUserId(id).mode(LeavePlanTypeOverride.EXCLUDE).build()));
            overrideRepository.saveAll(overrides);
            clubbingRepository.saveAll(nullSafe(l.notNextToTypeIds()).stream().distinct()
                    .map(id -> LeavePlanTypeClubbing.builder().ruleId(rule.getId()).blockedLeaveTypeId(id).build()).toList());
        }
    }

    /** The entitlement mode to store: Comp-Off is always earned-only (its days come from the comp-off ledger). */
    static String modeOf(LeaveType type, RuleLimits l) {
        if (type.isCompOff()) return LeavePlanTypeRule.MODE_EARNED_ONLY;
        return l.entitlementMode() == null ? LeavePlanTypeRule.MODE_QUOTA : l.entitlementMode();
    }

    private static RuleLimits limitsOf(TypeRuleRequest r) {
        return r.limits() == null ? RuleLimits.DEFAULTS : r.limits();
    }

    /** 0.5, 1, 1.5, … (positive and a whole number of half hours). */
    static boolean isHalfHourStep(BigDecimal hours) {
        return hours.signum() > 0 && hours.multiply(BigDecimal.valueOf(2)).stripTrailingZeros().scale() <= 0;
    }

    /** 0, 0.25, 0.5, 0.75, 1, … ("below zero" days are in quarter-day steps, like the smallest leave). */
    static boolean isQuarterDayStep(BigDecimal days) {
        return days.multiply(BigDecimal.valueOf(4)).stripTrailingZeros().scale() <= 0;
    }

    /** The largest quarter-day step not above {@code days}: the most "below zero" can be set to. */
    static BigDecimal quarterDayFloor(BigDecimal days) {
        return days.multiply(BigDecimal.valueOf(4)).setScale(0, RoundingMode.FLOOR).divide(BigDecimal.valueOf(4));
    }

    /**
     * "Below zero up to" days: how much of the year's credits still to come may be taken in advance. Nothing is still to
     * come when the type is credited all at once (at the start of the year), and never more than {@link #advanceCeiling}.
     */
    static void validateAdvanceLimit(LeaveType type, TypeRuleRequest r, RuleLimits l) {
        BigDecimal limit = l.negativeBalanceLimitDays();
        if (limit == null || limit.signum() <= 0 || !type.isAnnualBalance()) return; // other types: validateLimits refuses it
        String frequency = r.creditFrequency() == null ? LeaveEntitlementPolicy.YEARLY : r.creditFrequency();
        boolean atEnd = LeavePlanTypeRule.TIMING_END.equals(accrualOf(type, r).timing());
        if (LeaveEntitlementPolicy.YEARLY.equals(frequency) && !atEnd) {
            throw new IllegalArgumentException(type.getName() + ": \"below zero\" isn't available when the leave is credited "
                    + "all at once: the whole year's days are credited at the start, so none can be taken in advance.");
        }
        if (r.days() == null) return;
        BigDecimal ceiling = advanceCeiling(r.days(), frequency, atEnd);
        if (limit.compareTo(ceiling) > 0) {
            // Shown as the largest quarter-day step allowed: 1.12 still to come means at most 1 can be set.
            BigDecimal most = quarterDayFloor(ceiling);
            String c = most.stripTrailingZeros().toPlainString();
            throw new IllegalArgumentException(type.getName() + ": \"below zero\" can't be more than " + c
                    + (most.compareTo(BigDecimal.ONE) == 0 ? " day" : " days")
                    + (atEnd ? " (the year's days, all still to come)." : " (the credits still to come after the first credit)."));
        }
    }

    /**
     * The most "below zero" can ever be: the year's credits still to come after the first credit, for an employee there
     * the whole year (the best case). Credited at the start of each period, the first period's share (2-decimal
     * schedule, as {@link LeaveAccrualService#monthShare}) arrives on day one; credited at the end, all of the year is
     * still to come. Mirrors advanceCeiling in the frontend's planRules.ts.
     */
    static BigDecimal advanceCeiling(BigDecimal days, String frequency, boolean atEnd) {
        if (atEnd) return days;
        int months = switch (frequency == null ? LeaveEntitlementPolicy.YEARLY : frequency) {
            case LeaveEntitlementPolicy.MONTHLY -> 1;
            case LeaveEntitlementPolicy.QUARTERLY -> 3;
            case LeaveEntitlementPolicy.HALF_YEARLY -> 6;
            default -> 12;
        };
        BigDecimal firstCredit = days.multiply(BigDecimal.valueOf(months)).divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP);
        return days.subtract(firstCredit).max(BigDecimal.ZERO);
    }

    /** LV-02: the limits must make sense together. */
    private void validateLimits(LeaveType type, RuleLimits l) {
        String n = type.getName() + ": ";
        if (l.minDaysPerRequest() != null && l.maxDaysPerRequest() != null && l.minDaysPerRequest().compareTo(l.maxDaysPerRequest()) > 0) {
            throw new IllegalArgumentException(n + "the minimum days per request can't be more than the maximum.");
        }
        if (l.maxDaysPerRequest() != null && l.maxConsecutiveDays() != null && l.maxConsecutiveDays().compareTo(l.maxDaysPerRequest()) < 0) {
            throw new IllegalArgumentException(n + "the maximum days in a row can't be less than the maximum days per request.");
        }
        if (l.minHours() != null && !l.allowHourly()) {
            throw new IllegalArgumentException(n + "minimum hours only applies when leave by the hour is allowed.");
        }
        // Leave by the hour always has a minimum, in 0.5-hour steps (requests are in 0.5-hour steps too).
        if (l.allowHourly() && l.minHours() == null) {
            throw new IllegalArgumentException(n + "set the minimum hours when leave by the hour is allowed.");
        }
        if (l.minHours() != null && !isHalfHourStep(l.minHours())) {
            throw new IllegalArgumentException(n + "minimum hours must be at least 0.5 and in steps of 0.5 (e.g. 1, 1.5, 2).");
        }
        if (l.negativeBalanceLimitDays() != null && !isQuarterDayStep(l.negativeBalanceLimitDays())) {
            throw new IllegalArgumentException(n + "\"below zero\" days must be in steps of 0.25 (e.g. 0.25, 0.5, 0.75, 1).");
        }
        if (l.negativeBalanceLimitDays() != null && l.negativeBalanceLimitDays().signum() > 0
                && (!type.isAnnualBalance() || !LeavePlanTypeRule.MODE_QUOTA.equals(modeOf(type, l)))) {
            throw new IllegalArgumentException(n + "a negative balance is only possible for regular paid leave with a number of days.");
        }
        if (l.noticeAppliesOverDays() != null && l.noticeDays() == null) {
            throw new IllegalArgumentException(n + "set the notice days for \"notice applies over\" to mean anything.");
        }
        String ext = l.attachmentAllowedTypes();
        if (ext != null && !ext.isBlank()) {
            for (String e : ext.split(",")) {
                String x = e.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\.", "");
                if (!x.isEmpty() && !ATTACHMENT_EXTENSIONS.contains(x)) {
                    throw new IllegalArgumentException(n + "\"" + e.trim() + "\" isn't a supported file type. Choose from "
                            + "PDF, Word documents (DOC, DOCX), images (JPG, JPEG, PNG) or Excel sheets (XLS, XLSX).");
                }
            }
        }
        for (UUID id : nullSafe(l.notNextToTypeIds())) {
            if (id.equals(type.getId())) {
                throw new IllegalArgumentException(n + "a leave type can't block itself; use the maximum days in a row.");
            }
            if (leaveTypeRepository.findById(id).isEmpty()) {
                throw new NoSuchElementException("Leave type not found: " + id);
            }
        }
    }

    /** LV-07: per-occurrence leave (Maternity) counts calendar days, so a sandwich rule means nothing for it. */
    private static boolean sandwichOn(LeaveType type, RuleLimits l) {
        return l.sandwichEnabled() && !type.isPerOccurrence();
    }

    private static String sandwichAppliesTo(RuleLimits l) {
        return l.sandwichAppliesTo() == null ? LeavePlanTypeRule.SANDWICH_BOTH : l.sandwichAppliesTo();
    }

    /**
     * The attachment file types a plan can allow (the editor's PDF / Word / Images / Excel checkboxes). None = any file.
     */
    static final List<String> ATTACHMENT_EXTENSIONS = List.of("pdf", "doc", "docx", "jpg", "jpeg", "png", "xls", "xlsx");

    /** A stored extension list without anything outside {@link #ATTACHMENT_EXTENSIONS} (older free-text values); null when none is left. */
    static String supportedExtensions(String csv) {
        String n = normalizedExtensions(csv);
        if (n == null) return null;
        String out = java.util.Arrays.stream(n.split(",")).filter(ATTACHMENT_EXTENSIONS::contains)
                .collect(java.util.stream.Collectors.joining(","));
        return out.isEmpty() ? null : out;
    }

    /** "PDF, .jpg " -> "pdf,jpg"; null when blank. */
    static String normalizedExtensions(String csv) {
        if (csv == null) return null;
        String out = java.util.Arrays.stream(csv.split(",")).map(e -> e.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\.", ""))
                .filter(e -> !e.isEmpty()).distinct().collect(java.util.stream.Collectors.joining(","));
        return out.isEmpty() ? null : out;
    }

    /** The stored rule's limits in request/response form. */
    private RuleLimits limitsDto(LeavePlanTypeRule r) {
        return new RuleLimits(r.getEntitlementMode(), r.getMinDaysPerRequest(), r.getMaxDaysPerRequest(),
                r.getMaxRequestsPerMonth(), null, r.getMaxConsecutiveDays(), r.getNoticeDays(),
                r.getNoticeAppliesOverDays(), r.isAllowHalfDay(), r.isAllowHourly(), r.getMinHours(),
                r.getAttachmentRequiredOverDays(), supportedExtensions(r.getAttachmentAllowedTypes()), null,
                planRuleService.clubbingOf(r.getId()), r.isSandwichEnabled(),
                r.getSandwichAppliesTo() == null ? LeavePlanTypeRule.SANDWICH_BOTH : r.getSandwichAppliesTo(),
                r.getSandwichMinDays(), r.isSandwichAcrossRequests(), r.getBackdateWindowDays(),
                r.getNegativeBalanceLimitDays());
    }

    /** LV-15: null is stored as 0 (no negative balance). */
    private static BigDecimal negativeOf(RuleLimits l) {
        return l.negativeBalanceLimitDays() == null ? BigDecimal.ZERO : l.negativeBalanceLimitDays().stripTrailingZeros();
    }

    /** LV-09: 0 is stored as null (not back-dated). */
    private static Integer backdateOf(RuleLimits l) {
        return l.backdateWindowDays() == null || l.backdateWindowDays() == 0 ? null : l.backdateWindowDays();
    }

    private static LeavePlanTypeEligibility eligibility(UUID ruleId, String type, String value) {
        return LeavePlanTypeEligibility.builder().ruleId(ruleId).ruleType(type).value(value).build();
    }

    /** A version's rules in request form, for comparing a save with what is already there. */
    private List<TypeRuleRequest> requestsOf(UUID versionId) {
        return ruleRepository.findByVersionId(versionId).stream().map(r -> new TypeRuleRequest(r.getLeaveTypeId(), r.getDays(),
                r.getCreditFrequency(), r.isCarryForwardEnabled(), r.getCarryForwardMaxDays(), r.getCarryForwardExpiryMonths(),
                r.getCarryForwardPriority(), planRuleService.eligibilityConfig(r.getId()), limitsDto(r), accrualDto(r),
                yearEndDto(r))).toList();
    }

    /** Canonical JSON of a rule set (sorted, normalised), used both for "unchanged?" and for the audit trail. */
    private String rulesSnapshotOf(List<TypeRuleRequest> rules) {
        List<Map<String, Object>> out = new ArrayList<>(canonicalByType(rules).values());
        out.sort(Comparator.comparing(m -> (String) m.get("leaveTypeCode")));
        return auditSnapshot.toJson(Map.of("types", out));
    }

    /**
     * Each leave type's rule in canonical form (what is stored, defaults applied, lists sorted), so two rule sets
     * compare equal exactly when saving them would store the same.
     */
    Map<UUID, Map<String, Object>> canonicalByType(List<TypeRuleRequest> rules) {
        Map<UUID, LeaveType> types = new HashMap<>();
        for (TypeRuleRequest r : rules) leaveTypeRepository.findById(r.leaveTypeId()).ifPresent(t -> types.put(t.getId(), t));
        Map<UUID, Map<String, Object>> out = new LinkedHashMap<>();
        for (TypeRuleRequest r : rules) {
            LeaveType t = types.get(r.leaveTypeId());
            if (t == null) continue;
            boolean annual = t.isAnnualBalance();
            boolean cf = annual && r.carryForwardEnabled();
            EligibilityConfig e = LeaveEligibilityService.clean(r.eligibility());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("leaveTypeCode", t.getCode());
            m.put("days", t.isPaid() && r.days() != null ? r.days().stripTrailingZeros().toPlainString() : null);
            m.put("creditFrequency", annual && r.creditFrequency() != null ? r.creditFrequency() : LeaveEntitlementPolicy.YEARLY);
            m.put("carryForwardEnabled", cf);
            m.put("carryForwardMaxDays", cf && r.carryForwardMaxDays() != null ? r.carryForwardMaxDays().stripTrailingZeros().toPlainString() : null);
            m.put("carryForwardExpiryMonths", cf ? r.carryForwardExpiryMonths() : null);
            m.put("carryForwardPriority", r.carryForwardPriority() != null ? r.carryForwardPriority() : LeaveType.CF_FIRST);
            m.put("genders", e.genders().stream().map(LeaveEligibilityService::norm).sorted().toList());
            m.put("departmentIds", e.departmentIds().stream().sorted().toList());
            m.put("locationIds", e.locationIds().stream().sorted().toList());
            m.put("employmentTypes", e.employmentTypes().stream().map(LeaveEligibilityService::norm).sorted().toList());
            m.put("includeEmployeeIds", e.includeEmployeeIds().stream().map(UUID::toString).sorted().toList());
            m.put("excludeEmployeeIds", e.excludeEmployeeIds().stream().map(UUID::toString).sorted().toList());
            m.put("maritalStatuses", e.maritalStatuses().stream().map(LeaveEligibilityService::norm).sorted().toList());
            m.put("grades", e.grades().stream().map(LeaveEligibilityService::norm).sorted().toList());
            m.put("minTenureMonths", e.minTenureMonths());
            m.put("allowedDuringProbation", e.allowedDuringProbation());
            RuleLimits l = limitsOf(r);
            String mode = modeOf(t, l);
            if (!LeavePlanTypeRule.MODE_QUOTA.equals(mode) && t.isPaid()) m.put("days", null);
            m.put("entitlementMode", mode);
            m.put("minDaysPerRequest", plain(l.minDaysPerRequest()));
            m.put("maxDaysPerRequest", plain(l.maxDaysPerRequest()));
            m.put("maxRequestsPerMonth", l.maxRequestsPerMonth());
            m.put("maxConsecutiveDays", plain(l.maxConsecutiveDays()));
            m.put("noticeDays", l.noticeDays());
            m.put("noticeAppliesOverDays", l.noticeDays() == null ? null : plain(l.noticeAppliesOverDays()));
            m.put("allowHalfDay", l.allowHalfDay() == null || l.allowHalfDay());
            m.put("allowHourly", l.allowHourly());
            m.put("minHours", l.allowHourly() ? plain(l.minHours()) : null);
            m.put("attachmentRequiredOverDays", plain(l.attachmentRequiredOverDays()));
            m.put("attachmentAllowedTypes", normalizedExtensions(l.attachmentAllowedTypes()));
            m.put("notNextTo", nullSafe(l.notNextToTypeIds()).stream().map(UUID::toString).distinct().sorted().toList());
            boolean sandwich = sandwichOn(t, l);
            m.put("sandwichEnabled", sandwich);
            m.put("sandwichAppliesTo", sandwich ? sandwichAppliesTo(l) : null);
            m.put("sandwichMinDays", sandwich ? plain(l.sandwichMinDays()) : null);
            m.put("sandwichAcrossRequests", sandwich && l.sandwichAcrossRequests());
            m.put("backdateWindowDays", backdateOf(l));
            m.put("negativeBalanceLimitDays", plain(negativeOf(l)));
            AccrualSettings a = accrualOf(t, r);
            m.put("creditTiming", a.timing());
            m.put("accrualPauseLopOverDays", plain(a.pauseLopOverDays()));
            m.put("accrualPauseUnpaidOverDays", plain(a.pauseUnpaidOverDays()));
            YearEndSettings y = yearEndOf(t, r, mode);
            m.put("carryForwardMaxPercent", plain(y.carryForwardMaxPercent()));
            m.put("carryForwardExpiryMonth", y.carryForwardExpiryMonth());
            m.put("carryForwardExpiryDay", y.carryForwardExpiryDay());
            m.put("encashEnabled", y.encashEnabled());
            m.put("encashMaxDays", plain(y.encashMaxDays()));
            m.put("encashBasis", y.encashBasis());
            m.put("encashDivisor", y.encashDivisor());
            out.put(t.getId(), m);
        }
        return out;
    }

    private static String plain(BigDecimal d) {
        return d == null ? null : d.stripTrailingZeros().toPlainString();
    }

    private String rulesSnapshot(UUID versionId) {
        return rulesSnapshotOf(requestsOf(versionId));
    }

    private TypeRuleDto toDto(LeavePlanTypeRule r, LeaveType t) {
        return new TypeRuleDto(t.getId(), t.getCode(), t.getName(), t.getClassification(),
                t.isPaid() ? t.getEntitlementBasis() : "UNLIMITED", t.isActive(), r.getDays(),
                t.isAnnualBalance() ? r.getCreditFrequency() : null, r.isCarryForwardEnabled(), r.getCarryForwardMaxDays(),
                r.getCarryForwardExpiryMonths(), r.getCarryForwardPriority(), planRuleService.eligibilityConfig(r.getId()),
                limitsDto(r), t.isAnnualBalance() ? accrualDto(r) : null, t.isAnnualBalance() ? yearEndDto(r) : null);
    }

    static YearEndSettings yearEndDto(LeavePlanTypeRule r) {
        return new YearEndSettings(r.getCarryForwardMaxPercent(), r.getCarryForwardExpiryMonth(), r.getCarryForwardExpiryDay(),
                r.isEncashEnabled(), r.getEncashMaxDays(),
                r.getEncashBasis() == null ? LeavePlanTypeRule.ENCASH_BASIC : r.getEncashBasis(),
                r.getEncashDivisor() == null ? 30 : r.getEncashDivisor());
    }

    /**
     * LV-05: the year-end settings to store. Only regular paid types with fixed days have a year-end; the percent cap
     * and the fixed expiry date only with carry-forward on; the encashment cap and basis only with encashment on.
     */
    static YearEndSettings yearEndOf(LeaveType type, TypeRuleRequest r, String mode) {
        YearEndSettings y = r.yearEnd();
        if (!type.isAnnualBalance() || y == null || LeavePlanTypeRule.MODE_UNLIMITED.equals(mode)) return YearEndSettings.DEFAULTS;
        boolean cf = r.carryForwardEnabled();
        boolean encash = y.encashEnabled();
        return new YearEndSettings(cf ? y.carryForwardMaxPercent() : null, cf ? y.carryForwardExpiryMonth() : null,
                cf ? y.carryForwardExpiryDay() : null, encash, encash ? y.encashMaxDays() : null,
                y.encashBasis() == null ? LeavePlanTypeRule.ENCASH_BASIC : y.encashBasis(),
                y.encashDivisor() == null ? 30 : y.encashDivisor());
    }

    /** LV-05: the year-end settings must make sense together. */
    static void validateYearEnd(LeaveType type, TypeRuleRequest r) {
        YearEndSettings y = r.yearEnd();
        if (y == null || !type.isAnnualBalance()) return;
        if ((y.carryForwardExpiryMonth() == null) != (y.carryForwardExpiryDay() == null)) {
            throw new IllegalArgumentException(type.getName() + ": a fixed expiry date needs both a day and a month");
        }
        if (y.carryForwardExpiryMonth() != null) {
            if (y.carryForwardExpiryDay() > java.time.Month.of(y.carryForwardExpiryMonth()).length(false)) {
                throw new IllegalArgumentException(type.getName() + ": the carry-forward expiry date doesn't exist");
            }
            if (r.carryForwardEnabled() && r.carryForwardExpiryMonths() != null) {
                throw new IllegalArgumentException(type.getName() + ": choose either an expiry after N months or a fixed date, not both");
            }
        }
        if (y.encashDivisor() != null && y.encashDivisor() != 26 && y.encashDivisor() != 30) {
            throw new IllegalArgumentException(type.getName() + ": the encashment divisor must be 26 or 30");
        }
    }

    static AccrualSettings accrualDto(LeavePlanTypeRule r) {
        return new AccrualSettings(r.getCreditTiming() == null ? LeavePlanTypeRule.TIMING_START : r.getCreditTiming(),
                r.getAccrualPauseLopOverDays(), r.getAccrualPauseUnpaidOverDays());
    }

    /** LV-03: the accrual settings to store — only regular paid (annual) types are credited, so only they have any. */
    static AccrualSettings accrualOf(LeaveType type, TypeRuleRequest r) {
        if (!type.isAnnualBalance() || r.accrual() == null) return AccrualSettings.DEFAULTS;
        AccrualSettings a = r.accrual();
        return new AccrualSettings(a.timing() == null ? LeavePlanTypeRule.TIMING_START : a.timing(),
                a.pauseLopOverDays(), a.pauseUnpaidOverDays());
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────────

    private PlanSummary summary(LeavePlan p, LeavePlanCatalog catalog, LocalDate today, long employees) {
        Optional<LeavePlanVersion> current = catalog.versionAt(p.getId(), today);
        int typeCount = current.map(v -> catalog.rulesOfVersion(v.getId()).size()).orElse(0);
        return new PlanSummary(p.getId(), p.getName(), p.getDescription(), LeaveYear.startMonth(), p.getStatus(),
                p.isOrgDefault(), current.map(LeavePlanVersion::getVersion).orElse(null),
                current.map(LeavePlanVersion::getEffectiveFrom).orElse(null), typeCount, employees, p.getUpdatedAt(),
                prorationDto(p), p.isCancellationAutoApprove());
    }

    private static com.nforce.onehr.dto.LeavePlanDtos.Proration prorationDto(LeavePlan p) {
        LeaveAccrualService.Proration r = LeaveAccrualService.Proration.of(p);
        return new com.nforce.onehr.dto.LeavePlanDtos.Proration(r.method(), r.cutoffDay(), r.rounding());
    }

    /** LV-04: null leaves the plan's proration as it is; a cut-off day only means something for MONTHS. */
    private static void applyProration(LeavePlan plan, com.nforce.onehr.dto.LeavePlanDtos.Proration p) {
        if (p == null) return;
        String method = p.method() == null ? LeavePlan.PRORATE_MONTHS : p.method();
        plan.setProrationMethod(method);
        plan.setProrationCutoffDay(LeavePlan.PRORATE_MONTHS.equals(method) ? p.cutoffDay() : null);
        plan.setProrationRounding(p.rounding() == null ? LeavePlan.ROUND_NEAREST_HALF : p.rounding());
    }

    private static VersionSummary versionSummary(LeavePlanVersion v, LocalDate today, Map<UUID, String> names) {
        String status = v.getEffectiveFrom().isAfter(today) ? STATUS_SCHEDULED
                : v.getEffectiveTo() != null && v.getEffectiveTo().isBefore(today) ? STATUS_PAST : STATUS_CURRENT;
        return new VersionSummary(v.getId(), v.getVersion(), v.getEffectiveFrom(), v.getEffectiveTo(), status,
                v.getCreatedBy() == null ? "System default" : names.getOrDefault(v.getCreatedBy(), "Unknown"), v.getCreatedAt());
    }

    private Map<UUID, String> userNames(Set<UUID> ids) {
        Map<UUID, String> names = new HashMap<>();
        if (!ids.isEmpty()) {
            for (Object[] row : employeeRepository.findNamesByUserIds(ids)) names.put((UUID) row[0], (String) row[1]);
        }
        return names;
    }

    private Map<String, Object> planSnapshot(LeavePlan p, String rules) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", p.getName());
        m.put("description", p.getDescription());
        m.put("leaveYearStartMonth", p.getLeaveYearStartMonth());
        m.put("status", p.getStatus());
        m.put("orgDefault", p.isOrgDefault());
        m.put("prorationMethod", p.getProrationMethod());
        m.put("prorationCutoffDay", p.getProrationCutoffDay());
        m.put("prorationRounding", p.getProrationRounding());
        m.put("cancellationAutoApprove", p.isCancellationAutoApprove());
        if (rules != null) m.put("rules", rules);
        return m;
    }

    /**
     * Plans follow the company's leave year (Org Masters → Leave → Year-End); a plan can't have its own. A request may
     * leave the month out or send the company's current one; anything else is refused. The plan column stays 1 (V321).
     */
    private static void requireCompanyLeaveYear(Integer month) {
        if (month != null && month != LeaveYear.startMonth()) {
            throw new IllegalArgumentException("Leave plans follow the company leave year, which starts in "
                    + LeaveYearSettingsService.monthName(LeaveYear.startMonth()) + ". It is set for the whole company in "
                    + "Org Masters → Leave → Year-End, not per plan.");
        }
    }

    private LeavePlan requirePlan(UUID id) {
        return planRepository.findById(id).orElseThrow(() -> new NoSuchElementException("Leave plan not found"));
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static <T> List<T> nullSafe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static void parseUuid(String value, String what) {
        if (value == null || value.isBlank()) return;
        try {
            UUID.fromString(value.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid " + what + " id: " + value);
        }
    }
}
