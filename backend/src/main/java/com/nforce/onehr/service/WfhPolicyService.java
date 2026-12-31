package com.nforce.onehr.service;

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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;

/**
 * WFH-01 and WFH-02: the Work From Home policies. HR keeps several (one is the org default) and
 * edits them in Organization Masters. {@link #effectivePolicyFor} is the single place that says which
 * policy an employee is under on a date: an individual assignment, else a rule, else the default (see
 * {@link WfhPolicyResolver}).
 */
@Service
@RequiredArgsConstructor
public class WfhPolicyService {

    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final Set<String> PARTIAL_DAY_MODES = Set.of(WfhPolicy.PD_LATE_ARRIVE, WfhPolicy.PD_INTERVENING_TIMEOFF, WfhPolicy.PD_LEAVING_EARLY);
    private static final Set<String> MODES = Set.of(WfhPolicy.MODE_FULL_DAY, WfhPolicy.MODE_FIRST_HALF, WfhPolicy.MODE_SECOND_HALF);

    private final WfhPolicyRepository wfhPolicyRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    // WFH-02
    private final WfhPolicyResolver resolver;
    private final WfhPolicyAllocationRepository allocationRepository;
    private final AssignmentRuleRepository ruleRepository;
    private final AssignmentRuleAssignmentRepository ruleAssignmentRepository;
    private final EmployeeRepository employeeRepository;
    private final com.nforce.onehr.config.AttendanceProperties attendanceProperties;

    // ── which policy applies ────────────────────────────────────────────────────────────────

    /** The policy this employee's WFH requests for {@code date} are checked against. */
    @Transactional(readOnly = true)
    public WfhPolicy effectivePolicyFor(UUID employeeUserId, LocalDate date) {
        return resolver.resolve(employeeUserId, date).policy();
    }

    /** The same, with why: assigned to them, by a rule, or the default. */
    @Transactional(readOnly = true)
    public WfhPolicyResolver.Resolution resolutionFor(UUID employeeUserId, LocalDate date) {
        return resolver.resolve(employeeUserId, date);
    }

    // ── reading ─────────────────────────────────────────────────────────────────────────────

    /** Every policy with how many employees are on it today. */
    @Transactional(readOnly = true)
    public List<WfhPolicyDto> list() {
        List<UUID> employeeIds = employeeRepository.findDirectoryRows().stream().map(r -> (UUID) r[0]).toList();
        Map<UUID, Long> counts = resolver.countByPolicy(employeeIds, today());
        return wfhPolicyRepository.findAllByOrderByDefaultPolicyDescNameAsc().stream().map(p -> {
            WfhPolicyDto dto = toDto(p);
            dto.setEmployeeCount(counts.getOrDefault(p.getId(), 0L));
            return dto;
        }).toList();
    }

    @Transactional(readOnly = true)
    public WfhPolicyDto get(UUID id) {
        return toDto(require(id));
    }

    @Transactional(readOnly = true)
    public WfhPolicyDto getDefault() {
        return toDto(wfhPolicyRepository.findByDefaultPolicyTrue()
                .orElseThrow(() -> new IllegalStateException("No default Work From Home policy exists")));
    }

    // ── writing ─────────────────────────────────────────────────────────────────────────────

    @Transactional
    public WfhPolicyDto create(WfhPolicyDto dto, String actorEmail) {
        User actor = requireActor(actorEmail);
        validate(dto);
        requireUniqueName(dto.getName(), null);
        WfhPolicy policy = new WfhPolicy();
        policy.setDefaultPolicy(false);
        apply(policy, dto);
        policy.setUpdatedBy(actor.getId());
        WfhPolicy saved = wfhPolicyRepository.save(policy);
        auditService.log(actor.getId(), "WFH_POLICY_CREATED", saved.getId(), null, auditSnapshot.toJson(snapshot(saved)));
        return toDto(saved);
    }

    @Transactional
    public WfhPolicyDto update(UUID id, WfhPolicyDto dto, String actorEmail) {
        User actor = requireActor(actorEmail);
        validate(dto);
        WfhPolicy policy = require(id);
        requireUniqueName(dto.getName(), id);
        String before = auditSnapshot.toJson(snapshot(policy));
        apply(policy, dto);
        policy.setUpdatedBy(actor.getId());
        WfhPolicy saved = wfhPolicyRepository.save(policy);
        auditService.log(actor.getId(), "WFH_POLICY_UPDATED", saved.getId(), before, auditSnapshot.toJson(snapshot(saved)));
        return toDto(saved);
    }

    /**
     * A policy that anyone is, or ever was, assigned to is kept: assignment history refers to it. The
     * default cannot go until another policy takes its place.
     */
    @Transactional
    public void delete(UUID id, String actorEmail) {
        User actor = requireActor(actorEmail);
        WfhPolicy policy = require(id);
        if (policy.isDefaultPolicy()) {
            throw new IllegalStateException("The default policy cannot be deleted. Make another policy the default first.");
        }
        long assigned = allocationRepository.countByPolicyId(id);
        if (assigned > 0) {
            throw new IllegalStateException("This policy has " + assigned + " individual assignment(s). End or move them before deleting it.");
        }
        if (ruleRepository.existsByDomainAndTargetId(AssignmentDomain.WFH_POLICY, id)) {
            throw new IllegalStateException("An assignment rule points at this policy. Change or delete the rule first.");
        }
        if (ruleAssignmentRepository.existsByDomainAndTargetId(AssignmentDomain.WFH_POLICY, id)) {
            throw new IllegalStateException("Employees were assigned to this policy by a rule, and that history is kept. It cannot be deleted.");
        }
        String before = auditSnapshot.toJson(snapshot(policy));
        wfhPolicyRepository.delete(policy);
        auditService.log(actor.getId(), "WFH_POLICY_DELETED", id, before, null);
    }

    /** Moves the org default to this policy: everyone not assigned another policy now follows it. */
    @Transactional
    public WfhPolicyDto makeDefault(UUID id, String actorEmail) {
        User actor = requireActor(actorEmail);
        WfhPolicy next = require(id);
        if (next.isDefaultPolicy()) return toDto(next);
        wfhPolicyRepository.findByDefaultPolicyTrue().ifPresent(old -> {
            old.setDefaultPolicy(false);
            wfhPolicyRepository.saveAndFlush(old); // the unique index allows one default at a time
        });
        next.setDefaultPolicy(true);
        next.setUpdatedBy(actor.getId());
        WfhPolicy saved = wfhPolicyRepository.save(next);
        auditService.log(actor.getId(), "WFH_POLICY_DEFAULT_CHANGED", saved.getId(), null, auditSnapshot.toJson(snapshot(saved)));
        return toDto(saved);
    }

    // ── validation ──────────────────────────────────────────────────────────────────────────

    void validate(WfhPolicyDto dto) {
        for (BigDecimal limit : new BigDecimal[]{dto.getLimitPerWeek(), dto.getLimitPerMonth(), dto.getLimitPerYear()}) {
            if (limit != null && limit.remainder(HALF).signum() != 0) {
                throw new IllegalArgumentException("Limits are counted in days, and a half day counts 0.5, so use whole or half days");
            }
        }
        if (dto.getAllowedModes() == null || dto.getAllowedModes().isEmpty()) {
            throw new IllegalArgumentException("Allow at least one duration: full day, first half or second half");
        }
        for (String mode : dto.getAllowedModes()) {
            if (!MODES.contains(mode)) {
                throw new IllegalArgumentException("Unknown duration: " + mode);
            }
        }
        if (dto.getPartialDayAllowedModes() == null || dto.getPartialDayAllowedModes().isEmpty()) {
            throw new IllegalArgumentException("Allow at least one Partial Day mode: Late Arrive, Intervening Time-off or Leaving Early");
        }
        for (String mode : dto.getPartialDayAllowedModes()) {
            if (!PARTIAL_DAY_MODES.contains(mode)) {
                throw new IllegalArgumentException("Unknown Partial Day mode: " + mode);
            }
        }
        if (dto.getPartialDayMonthlyMinutes() != null && dto.getPartialDayMonthlyMinutes() < 0) {
            throw new IllegalArgumentException("Partial Day minutes cannot be negative");
        }
        // Blocking every working day would make the policy impossible to use; refuse it rather than ship a dead switch.
        if (parseWeekdays(dto.getRestrictedWeekdays()).size() >= 7) {
            throw new IllegalArgumentException("Restricting every day of the week would block all Work From Home");
        }
    }

    private void requireUniqueName(String name, UUID selfId) {
        wfhPolicyRepository.findByNameIgnoreCase(name.trim())
                .filter(p -> !p.getId().equals(selfId))
                .ifPresent(p -> {
                    throw new IllegalArgumentException("A Work From Home policy named \"" + p.getName() + "\" already exists");
                });
    }

    private static Set<DayOfWeek> parseWeekdays(List<String> names) {
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        if (names == null) return days;
        for (String n : names) {
            try {
                days.add(DayOfWeek.valueOf(n.trim().toUpperCase()));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown weekday: " + n);
            }
        }
        return days;
    }

    /** Stored without trailing zeros noise, so 2.00 and 2 are the same limit. */
    private static BigDecimal normalise(BigDecimal v) {
        return v == null ? null : v.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    // ── mapping ─────────────────────────────────────────────────────────────────────────────

    private void apply(WfhPolicy policy, WfhPolicyDto dto) {
        policy.setName(dto.getName().trim());
        policy.setLimitPerWeek(normalise(dto.getLimitPerWeek()));
        policy.setLimitPerMonth(normalise(dto.getLimitPerMonth()));
        policy.setLimitPerYear(normalise(dto.getLimitPerYear()));
        policy.setNoticeDays(dto.getNoticeDays());
        policy.setNoticeDayType(dto.getNoticeDayType());
        policy.setBackDatedDays(dto.getBackDatedDays());
        policy.setAllowFullDay(dto.getAllowedModes().contains(WfhPolicy.MODE_FULL_DAY));
        policy.setAllowFirstHalf(dto.getAllowedModes().contains(WfhPolicy.MODE_FIRST_HALF));
        policy.setAllowSecondHalf(dto.getAllowedModes().contains(WfhPolicy.MODE_SECOND_HALF));
        policy.setPartialDayMonthlyMinutes(dto.getPartialDayMonthlyMinutes());
        policy.setAllowLateArrive(dto.getPartialDayAllowedModes().contains(WfhPolicy.PD_LATE_ARRIVE));
        policy.setAllowInterveningTimeoff(dto.getPartialDayAllowedModes().contains(WfhPolicy.PD_INTERVENING_TIMEOFF));
        policy.setAllowLeavingEarly(dto.getPartialDayAllowedModes().contains(WfhPolicy.PD_LEAVING_EARLY));
        policy.setPartialDayNoticeDays(dto.getPartialDayNoticeDays());
        policy.setApprovalMode(dto.getApprovalMode());
        policy.setRestrictedWeekdaySet(parseWeekdays(dto.getRestrictedWeekdays()));
        policy.setRestrictDayBeforeHoliday(dto.isRestrictDayBeforeHoliday());
        policy.setRestrictDayAfterHoliday(dto.isRestrictDayAfterHoliday());
        policy.setOverLimitBehaviour(dto.getOverLimitBehaviour());
    }

    static WfhPolicyDto toDto(WfhPolicy p) {
        WfhPolicyDto dto = new WfhPolicyDto();
        dto.setId(p.getId());
        dto.setName(p.getName());
        dto.setLimitPerWeek(p.getLimitPerWeek());
        dto.setLimitPerMonth(p.getLimitPerMonth());
        dto.setLimitPerYear(p.getLimitPerYear());
        dto.setNoticeDays(p.getNoticeDays());
        dto.setNoticeDayType(p.getNoticeDayType());
        dto.setBackDatedDays(p.getBackDatedDays());
        dto.setAllowedModes(List.copyOf(p.allowedModes()));
        dto.setPartialDayMonthlyMinutes(p.getPartialDayMonthlyMinutes());
        dto.setPartialDayAllowedModes(List.copyOf(p.partialDayModes()));
        dto.setPartialDayNoticeDays(p.getPartialDayNoticeDays());
        dto.setApprovalMode(p.getApprovalMode());
        dto.setRestrictedWeekdays(p.restrictedWeekdaySet().stream().map(Enum::name).toList());
        dto.setRestrictDayBeforeHoliday(p.isRestrictDayBeforeHoliday());
        dto.setRestrictDayAfterHoliday(p.isRestrictDayAfterHoliday());
        dto.setOverLimitBehaviour(p.getOverLimitBehaviour());
        dto.setDefaultPolicy(p.isDefaultPolicy());
        dto.setUpdatedAt(p.getUpdatedAt());
        return dto;
    }

    private Map<String, Object> snapshot(WfhPolicy p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", p.getName());
        m.put("default", p.isDefaultPolicy());
        m.put("limitPerWeek", p.getLimitPerWeek());
        m.put("limitPerMonth", p.getLimitPerMonth());
        m.put("limitPerYear", p.getLimitPerYear());
        m.put("noticeDays", p.getNoticeDays());
        m.put("noticeDayType", p.getNoticeDayType());
        m.put("backDatedDays", p.getBackDatedDays());
        m.put("allowedModes", String.join(",", p.allowedModes()));
        m.put("partialDayMonthlyMinutes", p.getPartialDayMonthlyMinutes());
        m.put("partialDayModes", String.join(",", p.partialDayModes()));
        m.put("partialDayNoticeDays", p.getPartialDayNoticeDays());
        m.put("approvalMode", p.getApprovalMode());
        m.put("restrictedWeekdays", p.getRestrictedWeekdays());
        m.put("restrictDayBeforeHoliday", p.isRestrictDayBeforeHoliday());
        m.put("restrictDayAfterHoliday", p.isRestrictDayAfterHoliday());
        m.put("overLimitBehaviour", p.getOverLimitBehaviour());
        return m;
    }

    private WfhPolicy require(UUID id) {
        return wfhPolicyRepository.findById(id).orElseThrow(() -> new NoSuchElementException("Work From Home policy not found"));
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }
}
