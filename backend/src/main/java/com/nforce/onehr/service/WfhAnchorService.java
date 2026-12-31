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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

/**
 * WFH-05: hybrid roster. HR sets anchor days (the days people are expected in the office) for a department or
 * location; HR or a manager sets them for a team (the manager's direct reports). For an employee the most
 * specific rule wins: team, then department, then location. The work mode drives who is covered: REMOTE
 * employees are exempt, ONSITE and HYBRID employees follow the rule. A WFH request on an anchor day needs an
 * exception reason and is flagged to the approver (see AttendanceRequestService).
 */
@Service
@RequiredArgsConstructor
public class WfhAnchorService {

    static final String APPROVE_ALL = "attendance_requests:APPROVE:ALL";
    static final String APPROVE_TEAM = "attendance_requests:APPROVE:TEAM";
    public static final String MODE_REMOTE = "REMOTE";
    private static final String TYPE_WFH = "WFH";
    private static final String ALL = "ALL";

    private final WfhAnchorRuleRepository ruleRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final DepartmentRepository departmentRepository;
    private final LocationRepository locationRepository;
    private final EffectivePermissionService effectivePermissionService;
    private final AuditService auditService;
    private final WorkingDayService workingDayService;
    private final AttendanceRequestRepository requestRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final AuditSnapshotSerializer auditSnapshot;

    /** The rule that applies to one employee, and where it came from. */
    public record Resolved(Set<DayOfWeek> days, String scopeType, UUID scopeId) {}

    // ---------------------------------------------------------------- who is covered by which rule

    /** True for the work mode that is exempt from anchor days. */
    public static boolean isExempt(Employee employee) {
        return employee != null && MODE_REMOTE.equalsIgnoreCase(employee.getWorkMode());
    }

    @Transactional(readOnly = true)
    public Optional<Resolved> resolve(Employee employee) {
        UUID managerId = employee == null ? null : historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(employee.getUserId())
                .map(EmployeeManagerHistory::getManagerUserId).orElse(null);
        return resolve(employee, managerId, ruleRepository::findByScopeTypeAndScopeId);
    }

    private Optional<Resolved> resolve(Employee employee, UUID managerId,
                                       BiFunction<String, UUID, Optional<WfhAnchorRule>> lookup) {
        if (employee == null || isExempt(employee)) return Optional.empty();
        List<Optional<WfhAnchorRule>> order = new ArrayList<>();
        if (managerId != null) order.add(lookup.apply(WfhAnchorRule.TEAM, managerId));
        if (employee.getDepartment() != null) order.add(lookup.apply(WfhAnchorRule.DEPARTMENT, employee.getDepartment().getId()));
        if (employee.getLocation() != null) order.add(lookup.apply(WfhAnchorRule.LOCATION, employee.getLocation().getId()));
        return order.stream().flatMap(Optional::stream).filter(r -> !r.days().isEmpty()).findFirst()
                .map(r -> new Resolved(r.days(), r.getScopeType(), r.getScopeId()));
    }

    /** Whether the date is an office (anchor) day for the employee. False for REMOTE employees and when no rule applies. */
    @Transactional(readOnly = true)
    public boolean isAnchorDay(Employee employee, LocalDate date) {
        return resolve(employee).map(r -> r.days().contains(date.getDayOfWeek())).orElse(false);
    }

    /** Which of the dates are office days for the employee. */
    @Transactional(readOnly = true)
    public List<LocalDate> anchorDatesOf(Employee employee, Collection<LocalDate> dates) {
        Optional<Resolved> r = resolve(employee);
        if (r.isEmpty()) return List.of();
        return dates.stream().filter(d -> r.get().days().contains(d.getDayOfWeek())).sorted().toList();
    }

    /** The employee's anchor days as words, for messages: "Tuesday, Thursday". Null when none apply. */
    @Transactional(readOnly = true)
    public String anchorDayNames(Employee employee) {
        return resolve(employee).map(r -> dayNames(r.days())).orElse(null);
    }

    static String dayNames(Collection<DayOfWeek> days) {
        return days.stream().sorted().map(d -> d.getDisplayName(TextStyle.FULL, Locale.ENGLISH)).collect(Collectors.joining(", "));
    }

    // ---------------------------------------------------------------- the caller's own anchor days

    @Transactional(readOnly = true)
    public WfhAnchorDtos.Mine mine(String actorEmail) {
        User actor = requireActor(actorEmail);
        Employee employee = employeeRepository.findById(actor.getId()).orElse(null);
        String mode = employee == null || employee.getWorkMode() == null ? "ONSITE" : employee.getWorkMode();
        if (employee == null || isExempt(employee)) {
            return new WfhAnchorDtos.Mine(mode, isExempt(employee), List.of(), null, null);
        }
        Optional<Resolved> r = resolve(employee);
        return r.map(x -> new WfhAnchorDtos.Mine(mode, false, x.days().stream().sorted().map(DayOfWeek::name).toList(),
                        x.scopeType(), scopeName(x.scopeType(), x.scopeId())))
                .orElseGet(() -> new WfhAnchorDtos.Mine(mode, false, List.of(), null, null));
    }

    // ---------------------------------------------------------------- setting the rules

    /**
     * HR: approves Work From Home for everyone. Only this opens every team, department and location. Configuring
     * shifts (organization_shifts:CONFIGURE:ALL) used to count too, which let a manager who was also given shift
     * administration see and change every team's office days; the Hybrid Roster follows the approval scope instead.
     */
    private boolean isHr(User actor) {
        return effectivePermissionService.hasAuthority(actor, APPROVE_ALL);
    }

    @Transactional(readOnly = true)
    public List<WfhAnchorDtos.Rule> list(String actorEmail) {
        User actor = requireActor(actorEmail);
        boolean hr = isHr(actor);
        Map<UUID, UUID> managerOf = currentManagers();
        List<Employee> all = employeeRepository.findAllActiveWithDetails();
        return ruleRepository.findAll().stream()
                .filter(r -> hr || (WfhAnchorRule.TEAM.equals(r.getScopeType()) && actor.getId().equals(r.getScopeId())))
                .map(r -> toDto(r, all, managerOf))
                .sorted(Comparator.comparing(WfhAnchorDtos.Rule::scopeType).thenComparing(WfhAnchorDtos.Rule::scopeName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @Transactional(readOnly = true)
    public WfhAnchorDtos.Scopes scopes(String actorEmail) {
        User actor = requireActor(actorEmail);
        boolean hr = isHr(actor);
        Map<UUID, UUID> managerOf = currentManagers();
        List<Employee> all = employeeRepository.findAllActiveWithDetails();
        Map<UUID, Long> reports = managerOf.values().stream().collect(Collectors.groupingBy(m -> m, Collectors.counting()));
        List<WfhAnchorDtos.ScopeOption> teams = new ArrayList<>();
        if (hr) {
            reports.forEach((mgr, n) -> teams.add(new WfhAnchorDtos.ScopeOption(mgr, teamName(mgr), n.intValue())));
        } else {
            teams.add(new WfhAnchorDtos.ScopeOption(actor.getId(), teamName(actor.getId()), reports.getOrDefault(actor.getId(), 0L).intValue()));
        }
        teams.sort(Comparator.comparing(WfhAnchorDtos.ScopeOption::name, String.CASE_INSENSITIVE_ORDER));
        if (!hr) return new WfhAnchorDtos.Scopes(teams, List.of(), List.of(), false);
        List<WfhAnchorDtos.ScopeOption> depts = departmentRepository.findAll().stream()
                .map(d -> new WfhAnchorDtos.ScopeOption(d.getId(), d.getName(),
                        (int) all.stream().filter(e -> e.getDepartment() != null && d.getId().equals(e.getDepartment().getId())).count()))
                .sorted(Comparator.comparing(WfhAnchorDtos.ScopeOption::name, String.CASE_INSENSITIVE_ORDER)).toList();
        List<WfhAnchorDtos.ScopeOption> locs = locationRepository.findAll().stream()
                .map(l -> new WfhAnchorDtos.ScopeOption(l.getId(), l.getName(),
                        (int) all.stream().filter(e -> e.getLocation() != null && l.getId().equals(e.getLocation().getId())).count()))
                .sorted(Comparator.comparing(WfhAnchorDtos.ScopeOption::name, String.CASE_INSENSITIVE_ORDER)).toList();
        return new WfhAnchorDtos.Scopes(teams, depts, locs, true);
    }

    @Transactional
    public WfhAnchorDtos.Rule save(WfhAnchorDtos.SaveRule req, String actorEmail) {
        User actor = requireActor(actorEmail);
        String type = req.scopeType() == null ? "" : req.scopeType().trim().toUpperCase(Locale.ROOT);
        authorizeScope(actor, type, req.scopeId());
        Set<DayOfWeek> days = parseDays(req.days());
        if (!scopeExists(type, req.scopeId())) {
            throw new IllegalArgumentException("That " + type.toLowerCase(Locale.ROOT) + " was not found.");
        }
        WfhAnchorRule rule = ruleRepository.findByScopeTypeAndScopeId(type, req.scopeId()).orElse(null);
        String before = rule == null ? null : rule.getAnchorDays();
        if (rule == null) {
            rule = WfhAnchorRule.builder().scopeType(type).scopeId(req.scopeId()).createdBy(actor.getId()).build();
        }
        rule.setAnchorDays(WfhAnchorRule.join(days));
        rule.setUpdatedBy(actor.getId());
        rule = ruleRepository.save(rule);
        auditService.log(actor.getId(), "WFH_ANCHOR_RULE_SAVED", rule.getId(), anchorSnapshot(before), anchorSnapshot(rule.getAnchorDays()));
        return toDto(rule, employeeRepository.findAllActiveWithDetails(), currentManagers());
    }

    /** The audit log's before/after columns are JSONB, so the office days go in as a JSON document, not free text. */
    private String anchorSnapshot(String anchorDays) {
        if (anchorDays == null) return null;
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("anchorDays", anchorDays);
        return auditSnapshot.toJson(m);
    }

    @Transactional
    public void delete(UUID ruleId, String actorEmail) {
        User actor = requireActor(actorEmail);
        WfhAnchorRule rule = ruleRepository.findById(ruleId).orElseThrow(() -> new IllegalArgumentException("Rule not found."));
        authorizeScope(actor, rule.getScopeType(), rule.getScopeId());
        ruleRepository.delete(rule);
        auditService.log(actor.getId(), "WFH_ANCHOR_RULE_REMOVED", rule.getId(), anchorSnapshot(rule.getAnchorDays()), null);
    }

    /** HR may set any scope; a manager only their own team. */
    private void authorizeScope(User actor, String type, UUID scopeId) {
        if (!WfhAnchorRule.TEAM.equals(type) && !WfhAnchorRule.DEPARTMENT.equals(type) && !WfhAnchorRule.LOCATION.equals(type)) {
            throw new IllegalArgumentException("Choose a team, a department or a location.");
        }
        if (isHr(actor)) return;
        if (WfhAnchorRule.TEAM.equals(type) && actor.getId().equals(scopeId)
                && effectivePermissionService.hasAuthority(actor, APPROVE_TEAM)) return;
        throw new IllegalArgumentException("You can set office days for your own team only. Ask HR for a department or location.");
    }

    private boolean scopeExists(String type, UUID id) {
        return switch (type) {
            case WfhAnchorRule.TEAM -> userRepository.existsById(id);
            case WfhAnchorRule.DEPARTMENT -> departmentRepository.existsById(id);
            default -> locationRepository.existsById(id);
        };
    }

    static Set<DayOfWeek> parseDays(List<String> raw) {
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        for (String s : raw == null ? List.<String>of() : raw) {
            try {
                days.add(DayOfWeek.valueOf(s.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException | NullPointerException e) {
                throw new IllegalArgumentException("'" + s + "' is not a day of the week.");
            }
        }
        if (days.isEmpty()) throw new IllegalArgumentException("Pick at least one office day.");
        if (days.size() > 6) throw new IllegalArgumentException("Pick at most six office days.");
        return days;
    }

    private WfhAnchorDtos.Rule toDto(WfhAnchorRule r, List<Employee> all, Map<UUID, UUID> managerOf) {
        int members = (int) all.stream().filter(e -> covers(r, e, managerOf.get(e.getUserId()))).count();
        return new WfhAnchorDtos.Rule(r.getId(), r.getScopeType(), r.getScopeId(), scopeName(r.getScopeType(), r.getScopeId()),
                r.days().stream().sorted().map(DayOfWeek::name).toList(), members, r.getUpdatedAt());
    }

    private static boolean covers(WfhAnchorRule r, Employee e, UUID managerId) {
        return switch (r.getScopeType()) {
            case WfhAnchorRule.TEAM -> r.getScopeId().equals(managerId);
            case WfhAnchorRule.DEPARTMENT -> e.getDepartment() != null && r.getScopeId().equals(e.getDepartment().getId());
            default -> e.getLocation() != null && r.getScopeId().equals(e.getLocation().getId());
        };
    }

    private String scopeName(String type, UUID id) {
        return switch (type) {
            case WfhAnchorRule.TEAM -> teamName(id);
            case WfhAnchorRule.DEPARTMENT -> departmentRepository.findById(id).map(Department::getName).orElse("Department");
            default -> locationRepository.findById(id).map(Location::getName).orElse("Location");
        };
    }

    private String teamName(UUID managerUserId) {
        String name = employeeRepository.findById(managerUserId).map(Employee::getFullName).orElse("Manager");
        return name + "'s team";
    }

    private Map<UUID, UUID> currentManagers() {
        Map<UUID, UUID> map = new HashMap<>();
        for (EmployeeManagerHistory h : historyRepository.findByEffectiveToIsNull()) map.put(h.getEmployeeUserId(), h.getManagerUserId());
        return map;
    }

    // ---------------------------------------------------------------- the weekly roster

    /**
     * The week (Monday to Sunday) for a team, department, location or everyone: for each member and day, whether they
     * are planned in the office, working from home, on leave, off, or remote; and the headcount per day. A manager sees
     * their own team only; HR sees any scope. Pending WFH counts as office until it is approved.
     */
    @Transactional(readOnly = true)
    public WfhAnchorDtos.Roster roster(LocalDate weekStartIn, String scopeTypeIn, UUID scopeIdIn, String actorEmail) {
        User actor = requireActor(actorEmail);
        boolean hr = isHr(actor);
        String type = scopeTypeIn == null || scopeTypeIn.isBlank() ? (hr ? ALL : WfhAnchorRule.TEAM) : scopeTypeIn.trim().toUpperCase(Locale.ROOT);
        UUID scopeId = scopeIdIn;
        if (!hr) {
            if (!WfhAnchorRule.TEAM.equals(type) || (scopeId != null && !actor.getId().equals(scopeId))) {
                throw new IllegalArgumentException("You can see the roster of your own team only.");
            }
            scopeId = actor.getId();
        } else if (!ALL.equals(type) && scopeId == null) {
            throw new IllegalArgumentException("Choose which team, department or location to show.");
        }
        LocalDate weekStart = (weekStartIn == null ? LocalDate.now() : weekStartIn).minusDays((weekStartIn == null ? LocalDate.now() : weekStartIn).getDayOfWeek().getValue() - 1L);
        LocalDate weekEnd = weekStart.plusDays(6);

        Map<UUID, UUID> managerOf = currentManagers();
        final UUID sid = scopeId;
        final String stype = type;
        List<Employee> members = employeeRepository.findAllActiveWithDetails().stream()
                .filter(e -> switch (stype) {
                    case WfhAnchorRule.TEAM -> sid.equals(managerOf.get(e.getUserId()));
                    case WfhAnchorRule.DEPARTMENT -> e.getDepartment() != null && sid.equals(e.getDepartment().getId());
                    case WfhAnchorRule.LOCATION -> e.getLocation() != null && sid.equals(e.getLocation().getId());
                    default -> true;
                })
                .sorted(Comparator.comparing(Employee::getFullName, String.CASE_INSENSITIVE_ORDER))
                .toList();
        List<UUID> ids = members.stream().map(Employee::getUserId).toList();

        Map<UUID, WorkingDaySchedule> schedules = ids.isEmpty() ? Map.of() : workingDayService.computeExpectedWorkingDaysBulk(members, weekStart, weekEnd);
        Map<String, AttendanceRequest> wfh = new HashMap<>();
        Set<String> onLeave = new LinkedHashSet<>();
        if (!ids.isEmpty()) {
            for (AttendanceRequest r : requestRepository.findByEmployeeUserIdInAndRequestTypeAndRequestDateBetween(ids, TYPE_WFH, weekStart, weekEnd)) {
                if (!"APPROVED".equals(r.getStatus()) && !"PENDING".equals(r.getStatus())) continue;
                wfh.merge(r.getEmployeeUserId() + "|" + r.getRequestDate(), r, (a, b) -> "APPROVED".equals(a.getStatus()) ? a : b);
            }
            for (LeaveRequest l : leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(ids, "APPROVED", weekEnd, weekStart)) {
                for (LocalDate d = l.getStartDate(); !d.isAfter(l.getEndDate()); d = d.plusDays(1)) onLeave.add(l.getEmployeeUserId() + "|" + d);
            }
        }

        Map<String, WfhAnchorRule> rules = ruleRepository.findAll().stream()
                .collect(Collectors.toMap(r -> r.getScopeType() + "|" + r.getScopeId(), r -> r, (a, b) -> a));
        BiFunction<String, UUID, Optional<WfhAnchorRule>> lookup = (t, id) -> Optional.ofNullable(rules.get(t + "|" + id));

        List<WfhAnchorDtos.Member> out = new ArrayList<>();
        Set<DayOfWeek> anyAnchor = EnumSet.noneOf(DayOfWeek.class);
        for (Employee e : members) {
            Set<DayOfWeek> anchor = resolve(e, managerOf.get(e.getUserId()), lookup).map(Resolved::days).orElse(Set.of());
            anyAnchor.addAll(anchor);
            WorkingDaySchedule sch = schedules.get(e.getUserId());
            List<WfhAnchorDtos.Cell> cells = new ArrayList<>();
            for (LocalDate d = weekStart; !d.isAfter(weekEnd); d = d.plusDays(1)) {
                boolean working = sch != null && sch.getWorkingDates().contains(d);
                AttendanceRequest req = wfh.get(e.getUserId() + "|" + d);
                BigDecimal fraction = BigDecimal.ONE;
                String status;
                if (!working) {
                    status = onLeave.contains(e.getUserId() + "|" + d) ? "LEAVE" : "OFF";
                } else if (req != null) {
                    status = "APPROVED".equals(req.getStatus()) ? "WFH" : "WFH_PENDING";
                    if (req.getWfhDayFraction() != null) fraction = req.getWfhDayFraction();
                } else {
                    status = isExempt(e) ? "REMOTE" : "OFFICE";
                }
                cells.add(new WfhAnchorDtos.Cell(d, status, working && anchor.contains(d.getDayOfWeek()), fraction));
            }
            out.add(new WfhAnchorDtos.Member(e.getUserId(), e.getFullName(), e.getEmployeeCode(),
                    e.getWorkMode() == null ? "ONSITE" : e.getWorkMode(), cells));
        }

        List<WfhAnchorDtos.RosterDay> days = new ArrayList<>();
        List<WfhAnchorDtos.Occupancy> occupancy = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            LocalDate d = weekStart.plusDays(i);
            final int idx = i;
            boolean anchorDay = out.stream().anyMatch(m -> m.cells().get(idx).anchor());
            days.add(new WfhAnchorDtos.RosterDay(d, d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH), anchorDay));
            BigDecimal office = BigDecimal.ZERO;
            BigDecimal home = BigDecimal.ZERO;
            int leave = 0, off = 0, remote = 0;
            for (WfhAnchorDtos.Member m : out) {
                WfhAnchorDtos.Cell c = m.cells().get(idx);
                switch (c.status()) {
                    case "OFFICE", "WFH_PENDING" -> office = office.add(BigDecimal.ONE);
                    case "WFH" -> { home = home.add(c.fraction()); office = office.add(BigDecimal.ONE.subtract(c.fraction())); }
                    case "LEAVE" -> leave++;
                    case "REMOTE" -> remote++;
                    default -> off++;
                }
            }
            occupancy.add(new WfhAnchorDtos.Occupancy(d, office, home, leave, off, remote, out.size()));
        }

        String scopeName = ALL.equals(type) ? "Everyone" : scopeName(type, scopeId);
        return new WfhAnchorDtos.Roster(weekStart, weekEnd, type, scopeId, scopeName,
                anyAnchor.stream().sorted().map(DayOfWeek::name).toList(), days, out, occupancy);
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }
}
