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
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * WFH-06: blackout dates. HR blocks Work From Home on a date range for the whole organisation, a location or a
 * department. A request on such a date is refused (see AttendanceRequestService). Requests that were approved before
 * the blackout existed are flagged to their manager and are never cancelled automatically.
 */
@Service
@RequiredArgsConstructor
public class WfhBlackoutService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final String TYPE_WFH = "WFH";
    private static final String APPROVED = "APPROVED";
    private static final int MAX_NAMES_IN_NOTICE = 5;

    private final WfhBlackoutRepository blackoutRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final DepartmentRepository departmentRepository;
    private final LocationRepository locationRepository;
    private final EffectivePermissionService effectivePermissionService;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final AttendanceRequestRepository requestRepository;
    private final AttendanceProperties attendanceProps;
    private final AuditSnapshotSerializer auditSnapshot;

    // ---------------------------------------------------------------- the check used when a request is made

    /**
     * Which of the dates are blacked out for the employee, with the reason. A date inside several blackouts reports the
     * first one by start date. An empty map means none are blocked.
     */
    @Transactional(readOnly = true)
    public Map<LocalDate, String> blockedDates(Employee employee, Collection<LocalDate> dates) {
        Map<LocalDate, String> out = new LinkedHashMap<>();
        if (dates == null || dates.isEmpty()) return out;
        LocalDate from = dates.stream().min(LocalDate::compareTo).orElseThrow();
        LocalDate to = dates.stream().max(LocalDate::compareTo).orElseThrow();
        List<WfhBlackout> blackouts = applicable(employee, from, to);
        for (LocalDate d : dates.stream().sorted().toList()) {
            blackouts.stream().filter(b -> b.covers(d)).findFirst().ifPresent(b -> out.put(d, b.getReason()));
        }
        return out;
    }

    private List<WfhBlackout> applicable(Employee employee, LocalDate from, LocalDate to) {
        UUID dept = employee == null || employee.getDepartment() == null ? null : employee.getDepartment().getId();
        UUID loc = employee == null || employee.getLocation() == null ? null : employee.getLocation().getId();
        return blackoutRepository.findByEndDateGreaterThanEqualAndStartDateLessThanEqual(from, to).stream()
                .filter(b -> b.appliesTo(dept, loc))
                .sorted(Comparator.comparing(WfhBlackout::getStartDate))
                .toList();
    }

    /** The blackouts that apply to the caller in a window, for the request form to show and disable. */
    @Transactional(readOnly = true)
    public List<WfhBlackoutDtos.Window> mine(String actorEmail, LocalDate fromIn, LocalDate toIn) {
        User actor = requireActor(actorEmail);
        LocalDate from = fromIn == null ? today() : fromIn;
        LocalDate to = toIn == null ? from.plusDays(400) : toIn;
        Employee employee = employeeRepository.findById(actor.getId()).orElse(null);
        return applicable(employee, from, to).stream()
                .map(b -> new WfhBlackoutDtos.Window(b.getId(), b.getStartDate(), b.getEndDate(), b.getReason(), b.getScopeType(), scopeName(b)))
                .toList();
    }

    // ---------------------------------------------------------------- HR manages them

    private boolean isHr(User actor) {
        return effectivePermissionService.hasAuthority(actor, "attendance_requests:APPROVE:ALL")
                || effectivePermissionService.hasAuthority(actor, "organization_shifts:CONFIGURE:ALL");
    }

    private User requireHr(String actorEmail) {
        User actor = requireActor(actorEmail);
        if (!isHr(actor)) throw new AccessDeniedException("Only HR can manage Work From Home blackout dates.");
        return actor;
    }

    @Transactional(readOnly = true)
    public List<WfhBlackoutDtos.Blackout> list(String actorEmail) {
        requireHr(actorEmail);
        LocalDate today = today();
        return blackoutRepository.findAllByOrderByStartDateAsc().stream().map(b -> toDto(b, flaggedFor(b, today).size())).toList();
    }

    @Transactional
    public WfhBlackoutDtos.Blackout create(WfhBlackoutDtos.Save req, String actorEmail) {
        User actor = requireHr(actorEmail);
        WfhBlackout b = WfhBlackout.builder().createdBy(actor.getId()).build();
        apply(b, req, true);
        refuseDuplicate(b);
        b = blackoutRepository.save(b);
        auditService.log(actor.getId(), "WFH_BLACKOUT_CREATED", b.getId(), null, snapshot(b));
        return afterSave(b);
    }

    @Transactional
    public WfhBlackoutDtos.Blackout update(UUID id, WfhBlackoutDtos.Save req, String actorEmail) {
        User actor = requireHr(actorEmail);
        WfhBlackout b = blackoutRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("Blackout not found."));
        String before = snapshot(b);
        apply(b, req, false);
        refuseDuplicate(b);
        b.setUpdatedBy(actor.getId());
        b = blackoutRepository.save(b);
        auditService.log(actor.getId(), "WFH_BLACKOUT_UPDATED", b.getId(), before, snapshot(b));
        return afterSave(b);
    }

    @Transactional
    public void delete(UUID id, String actorEmail) {
        User actor = requireHr(actorEmail);
        WfhBlackout b = blackoutRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("Blackout not found."));
        blackoutRepository.delete(b);
        auditService.log(actor.getId(), "WFH_BLACKOUT_REMOVED", b.getId(), snapshot(b), null);
    }

    private void apply(WfhBlackout b, WfhBlackoutDtos.Save req, boolean creating) {
        if (req.endDate().isBefore(req.startDate())) throw new IllegalArgumentException("The end date cannot be before the start date.");
        if (creating && req.endDate().isBefore(today())) throw new IllegalArgumentException("A blackout has to end today or later.");
        String reason = req.reason() == null ? "" : req.reason().trim();
        if (reason.isEmpty()) throw new IllegalArgumentException("Give a reason, so people know why Work From Home is blocked.");
        String type = req.scopeType() == null ? "" : req.scopeType().trim().toUpperCase(Locale.ROOT);
        switch (type) {
            case WfhBlackout.ORGANISATION -> {
                b.setScopeId(null);
            }
            case WfhBlackout.LOCATION -> {
                if (req.scopeId() == null || !locationRepository.existsById(req.scopeId())) throw new IllegalArgumentException("Choose a location.");
                b.setScopeId(req.scopeId());
            }
            case WfhBlackout.DEPARTMENT -> {
                if (req.scopeId() == null || !departmentRepository.existsById(req.scopeId())) throw new IllegalArgumentException("Choose a department.");
                b.setScopeId(req.scopeId());
            }
            default -> throw new IllegalArgumentException("Choose the whole organisation, a location or a department.");
        }
        b.setScopeType(type);
        b.setStartDate(req.startDate());
        b.setEndDate(req.endDate());
        b.setReason(reason);
    }

    /** The same dates for the same scope are already blocked: a second entry would only repeat it (and notify managers twice). */
    private void refuseDuplicate(WfhBlackout b) {
        boolean exists = blackoutRepository.findByEndDateGreaterThanEqualAndStartDateLessThanEqual(b.getStartDate(), b.getEndDate()).stream()
                .anyMatch(o -> !Objects.equals(o.getId(), b.getId())
                        && o.getStartDate().equals(b.getStartDate()) && o.getEndDate().equals(b.getEndDate())
                        && o.getScopeType().equals(b.getScopeType()) && Objects.equals(o.getScopeId(), b.getScopeId()));
        if (exists) {
            throw new IllegalArgumentException("A blackout for these dates and this scope already exists.");
        }
    }

    private WfhBlackoutDtos.Blackout afterSave(WfhBlackout b) {
        List<AttendanceRequest> flagged = flaggedFor(b, today());
        notifyManagers(b, flagged);
        return toDto(b, flagged.size());
    }

    // ---------------------------------------------------------------- requests already approved on a blackout date

    /** Approved WFH requests from today on that fall in the blackout and belong to someone it covers. */
    private List<AttendanceRequest> flaggedFor(WfhBlackout b, LocalDate today) {
        LocalDate from = b.getStartDate().isBefore(today) ? today : b.getStartDate();
        if (b.getEndDate().isBefore(from)) return List.of();
        List<AttendanceRequest> rows = requestRepository.findByRequestTypeAndStatusAndRequestDateBetween(TYPE_WFH, APPROVED, from, b.getEndDate());
        if (rows.isEmpty()) return List.of();
        Map<UUID, Employee> people = employees(rows);
        return rows.stream().filter(r -> {
            Employee e = people.get(r.getEmployeeUserId());
            UUID dept = e == null || e.getDepartment() == null ? null : e.getDepartment().getId();
            UUID loc = e == null || e.getLocation() == null ? null : e.getLocation().getId();
            return b.appliesTo(dept, loc);
        }).toList();
    }

    private Map<UUID, Employee> employees(List<AttendanceRequest> rows) {
        List<UUID> ids = rows.stream().map(AttendanceRequest::getEmployeeUserId).distinct().toList();
        Map<UUID, Employee> map = new HashMap<>();
        for (Employee e : employeeRepository.findAllById(ids)) map.put(e.getUserId(), e);
        return map;
    }

    private Map<UUID, UUID> currentManagers() {
        Map<UUID, UUID> map = new HashMap<>();
        for (EmployeeManagerHistory h : historyRepository.findByEffectiveToIsNull()) map.put(h.getEmployeeUserId(), h.getManagerUserId());
        return map;
    }

    private UUID managerOf(AttendanceRequest r, Map<UUID, UUID> managers) {
        return r.getAssignedApproverId() != null ? r.getAssignedApproverId() : managers.get(r.getEmployeeUserId());
    }

    /** Tells each affected manager how many of their team's approved days now sit on a blackout. Nothing is cancelled. */
    private void notifyManagers(WfhBlackout b, List<AttendanceRequest> flagged) {
        if (flagged.isEmpty()) return;
        Map<UUID, UUID> managers = currentManagers();
        Map<UUID, Employee> people = employees(flagged);
        Map<UUID, List<AttendanceRequest>> byManager = new LinkedHashMap<>();
        for (AttendanceRequest r : flagged) {
            UUID m = managerOf(r, managers);
            if (m != null) byManager.computeIfAbsent(m, k -> new ArrayList<>()).add(r);
        }
        String span = b.getStartDate().equals(b.getEndDate()) ? b.getStartDate().format(DAY)
                : b.getStartDate().format(DAY) + " to " + b.getEndDate().format(DAY);
        byManager.forEach((manager, rows) -> {
            List<String> names = rows.stream().sorted(Comparator.comparing(AttendanceRequest::getRequestDate)).map(r -> {
                Employee e = people.get(r.getEmployeeUserId());
                return (e == null ? "A colleague" : e.getFullName()) + " (" + r.getRequestDate().format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)) + ")";
            }).toList();
            String shown = names.stream().limit(MAX_NAMES_IN_NOTICE).collect(Collectors.joining(", "))
                    + (names.size() > MAX_NAMES_IN_NOTICE ? " and " + (names.size() - MAX_NAMES_IN_NOTICE) + " more" : "");
            notificationService.send(manager, "ATTENDANCE", "Approved Work From Home on blackout dates",
                    rows.size() + " approved Work From Home " + (rows.size() == 1 ? "day" : "days") + " in your team now fall in a blackout ("
                            + span + ": " + b.getReason() + "): " + shown + ". They were not cancelled. Please check with them.",
                    "/approvals");
        });
    }

    /** What the Approval Center shows: approved requests on a date a blackout now blocks. HR sees all, a manager their team. */
    @Transactional(readOnly = true)
    public List<WfhBlackoutDtos.Flagged> flagged(String actorEmail) {
        User actor = requireActor(actorEmail);
        boolean hr = isHr(actor);
        LocalDate today = today();
        List<WfhBlackout> upcoming = blackoutRepository.findByEndDateGreaterThanEqualAndStartDateLessThanEqual(today, today.plusDays(400));
        if (upcoming.isEmpty()) return List.of();
        List<AttendanceRequest> rows = requestRepository.findByRequestTypeAndStatusAndRequestDateBetween(TYPE_WFH, APPROVED, today, today.plusDays(400));
        if (rows.isEmpty()) return List.of();
        Map<UUID, Employee> people = employees(rows);
        Map<UUID, UUID> managers = currentManagers();
        List<WfhBlackoutDtos.Flagged> out = new ArrayList<>();
        for (AttendanceRequest r : rows) {
            if (!hr && !actor.getId().equals(managerOf(r, managers))) continue;
            Employee e = people.get(r.getEmployeeUserId());
            UUID dept = e == null || e.getDepartment() == null ? null : e.getDepartment().getId();
            UUID loc = e == null || e.getLocation() == null ? null : e.getLocation().getId();
            upcoming.stream().filter(b -> b.covers(r.getRequestDate()) && b.appliesTo(dept, loc)).findFirst().ifPresent(b ->
                    out.add(new WfhBlackoutDtos.Flagged(r.getId(), r.getEmployeeUserId(), e == null ? "Unknown" : e.getFullName(), r.getRequestDate(),
                            r.getPartialDayMode(), r.getStatus(), b.getId(), b.getReason(), scopeName(b))));
        }
        out.sort(Comparator.comparing(WfhBlackoutDtos.Flagged::date).thenComparing(WfhBlackoutDtos.Flagged::employeeName, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    // ---------------------------------------------------------------- helpers

    private WfhBlackoutDtos.Blackout toDto(WfhBlackout b, int flagged) {
        return new WfhBlackoutDtos.Blackout(b.getId(), b.getStartDate(), b.getEndDate(), b.getReason(), b.getScopeType(), b.getScopeId(),
                scopeName(b), flagged, b.getUpdatedAt());
    }

    private String scopeName(WfhBlackout b) {
        return switch (b.getScopeType()) {
            case WfhBlackout.DEPARTMENT -> b.getScopeId() == null ? "Department" : departmentRepository.findById(b.getScopeId()).map(Department::getName).orElse("Department");
            case WfhBlackout.LOCATION -> b.getScopeId() == null ? "Location" : locationRepository.findById(b.getScopeId()).map(Location::getName).orElse("Location");
            default -> "Whole organisation";
        };
    }

    /** The audit log's before/after columns are JSONB, so the state has to be a JSON document, not free text. */
    private String snapshot(WfhBlackout b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("startDate", String.valueOf(b.getStartDate()));
        m.put("endDate", String.valueOf(b.getEndDate()));
        m.put("reason", b.getReason());
        m.put("scopeType", b.getScopeType());
        m.put("scopeId", b.getScopeId() == null ? null : b.getScopeId().toString());
        return auditSnapshot.toJson(m);
    }

    private LocalDate today() { return LocalDate.now(ZoneId.of(attendanceProps.getZone())); }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }
}
