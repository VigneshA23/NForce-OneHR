package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.OptionalHolidayDtos;
import com.nforce.onehr.dto.OptionalHolidayDtos.Choice;
import com.nforce.onehr.dto.OptionalHolidayDtos.Options;
import com.nforce.onehr.dto.OptionalHolidayDtos.Settings;
import com.nforce.onehr.dto.OptionalHolidayDtos.YearUse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Holiday;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.Location;
import com.nforce.onehr.entity.LocationOptionalHolidaySettings;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.HolidayRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.LocationOptionalHolidaySettingsRepository;
import com.nforce.onehr.repository.LocationRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * LV-14 (optional / restricted holidays). HR marks holidays optional; each location allows up to N of them per employee
 * per calendar year, with or without manager approval. An employee takes one through the leave flow with the built-in
 * Optional Holiday leave type: the request is for one optional holiday of their current location, on its date, and
 * counts against that year's allowance while pending or approved. Once approved it is approved leave, so attendance and
 * penalization treat the day as a day off; everywhere else an optional holiday is an ordinary working day.
 */
@Service
@RequiredArgsConstructor
public class OptionalHolidayService {

    static final Set<String> ACTIVE = Set.of("PENDING", "APPROVED");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("d MMM yyyy");

    private final HolidayRepository holidayRepository;
    private final LocationOptionalHolidaySettingsRepository settingsRepository;
    private final LocationRepository locationRepository;
    private final EmployeeRepository employeeRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final LeaveTypeRepository leaveTypeRepository;
    private final UserRepository userRepository;
    private final LeaveCalendar calendar;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final AttendanceProperties attendanceProperties;

    public LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    /** The built-in Optional Holiday leave type, if it exists and is active. */
    public Optional<LeaveType> type() {
        return leaveTypeRepository.findByCode(LeaveType.OPTIONAL_HOLIDAY_CODE).filter(LeaveType::isActive);
    }

    /** A location's allowance; a location HR never set up allows none (and would need approval). */
    public LocationOptionalHolidaySettings settingsOf(UUID locationId) {
        return settingsRepository.findById(locationId).orElseGet(() -> LocationOptionalHolidaySettings.builder()
                .locationId(locationId).perYear(0).needsApproval(true).build());
    }

    // ── HR ──────────────────────────────────────────────────────────────────────────────────────

    /** Every active location's allowance, with how many optional holidays it has from today to the end of next year. */
    @Transactional(readOnly = true)
    public List<Settings> listSettings() {
        LocalDate today = today();
        LocalDate until = LeaveBalanceService.yearEnd(LeaveBalanceService.leaveYearOf(today) + 1);
        return locationRepository.findAll().stream()
                .filter(Location::isActive)
                .sorted(Comparator.comparing(Location::getName, String.CASE_INSENSITIVE_ORDER))
                .map(l -> toSettings(l, settingsOf(l.getId()), holidayRepository
                        .findByLocation_IdAndActiveTrueAndOptionalTrueAndHolidayDateBetweenOrderByHolidayDateAsc(l.getId(), today, until).size()))
                .toList();
    }

    @Transactional
    public Settings updateSettings(UUID locationId, OptionalHolidayDtos.SettingsRequest req, String actorEmail) {
        User actor = userRepository.findByEmail(actorEmail).orElseThrow(() -> new IllegalStateException("Actor not found"));
        Location location = locationRepository.findById(locationId)
                .orElseThrow(() -> new NoSuchElementException("Location not found"));
        LocationOptionalHolidaySettings s = settingsOf(locationId);
        String before = auditSnapshot.toJson(Map.of("perYear", s.getPerYear(), "needsApproval", s.isNeedsApproval()));
        s.setPerYear(req.perYear());
        s.setNeedsApproval(req.needsApproval());
        s.setUpdatedBy(actor.getId());
        s.setUpdatedAt(Instant.now());
        s = settingsRepository.save(s);
        auditService.log(actor.getId(), "OPTIONAL_HOLIDAY_SETTINGS_UPDATED", locationId, before, auditSnapshot.toJson(Map.of(
                "location", location.getName(), "perYear", s.getPerYear(), "needsApproval", s.isNeedsApproval())));
        LocalDate today = today();
        return toSettings(location, s, holidayRepository.findByLocation_IdAndActiveTrueAndOptionalTrueAndHolidayDateBetweenOrderByHolidayDateAsc(
                locationId, today, LeaveBalanceService.yearEnd(LeaveBalanceService.leaveYearOf(today) + 1)).size());
    }

    private static Settings toSettings(Location l, LocationOptionalHolidaySettings s, int upcoming) {
        return new Settings(l.getId(), l.getName(), s.getPerYear(), s.isNeedsApproval(), upcoming);
    }

    // ── Employee ────────────────────────────────────────────────────────────────────────────────

    private Optional<Location> locationOf(UUID employeeUserId) {
        return employeeRepository.findById(employeeUserId).map(Employee::getLocation);
    }

    /**
     * The employee's optional holidays this year and next, with their allowance per year; empty when they have no
     * location, the location allows none, or the Optional Holiday leave type is gone.
     */
    @Transactional(readOnly = true)
    public Optional<Options> optionsFor(UUID employeeUserId) {
        Optional<Location> location = locationOf(employeeUserId);
        if (location.isEmpty() || type().isEmpty()) return Optional.empty();
        LocationOptionalHolidaySettings s = settingsOf(location.get().getId());
        if (s.getPerYear() <= 0) return Optional.empty();
        LocalDate today = today();
        int year = LeaveBalanceService.leaveYearOf(today);
        List<Holiday> holidays = holidayRepository.findByLocation_IdAndActiveTrueAndOptionalTrueAndHolidayDateBetweenOrderByHolidayDateAsc(
                location.get().getId(), LeaveBalanceService.yearStart(year), LeaveBalanceService.yearEnd(year + 1));
        List<LeaveRequest> requests = activeRequests(employeeUserId, year, year + 1, null);
        LeaveCalendar.Days days = calendar.forEmployee(employeeUserId);
        return Optional.of(options(location.get(), s, holidays, requests, today, days::weeklyOff));
    }

    /** The caller's optional holidays; none (allowance 0, no choices) when there is nothing to choose from. */
    @Transactional(readOnly = true)
    public Options mine(String actorEmail) {
        User actor = userRepository.findByEmail(actorEmail).orElseThrow(() -> new IllegalStateException("Actor not found"));
        return optionsFor(actor.getId()).orElseGet(() -> new Options(null, null, 0, true, List.of(), List.of()));
    }

    /** The view itself, free of lookups (unit-tested directly). {@code requests}: active Optional Holiday requests. */
    static Options options(Location location, LocationOptionalHolidaySettings s, List<Holiday> holidays,
                           List<LeaveRequest> requests, LocalDate today, Predicate<LocalDate> weeklyOff) {
        Map<Integer, int[]> use = new LinkedHashMap<>(); // year -> {taken, pending}
        int current = LeaveBalanceService.leaveYearOf(today); // YE-06: the allowance is per leave year
        use.put(current, new int[2]);
        use.put(current + 1, new int[2]);
        Map<UUID, LeaveRequest> byHoliday = new HashMap<>();
        Map<LocalDate, LeaveRequest> byDate = new HashMap<>();
        for (LeaveRequest r : requests) {
            int[] u = use.computeIfAbsent(LeaveBalanceService.leaveYearOf(r.getStartDate()), y -> new int[2]);
            u["APPROVED".equals(r.getStatus()) ? 0 : 1]++;
            if (r.getHolidayId() != null) byHoliday.put(r.getHolidayId(), r);
            byDate.put(r.getStartDate(), r);
        }
        List<YearUse> years = new ArrayList<>();
        use.forEach((y, u) -> years.add(new YearUse(y, s.getPerYear(), u[0], u[1], LeaveBalanceService.yearLabel(y))));
        List<Choice> choices = new ArrayList<>();
        for (Holiday h : holidays) {
            LeaveRequest r = byHoliday.getOrDefault(h.getId(), byDate.get(h.getHolidayDate()));
            if (r != null && !h.getHolidayDate().equals(r.getStartDate())) r = null; // the holiday has moved since
            String status;
            if (r != null) {
                status = "APPROVED".equals(r.getStatus()) ? OptionalHolidayDtos.TAKEN : OptionalHolidayDtos.PENDING;
            } else if (h.getHolidayDate().isBefore(today)) {
                status = OptionalHolidayDtos.PAST;
            } else if (weeklyOff.test(h.getHolidayDate())) {
                status = OptionalHolidayDtos.WEEKLY_OFF;
            } else {
                int[] u = use.getOrDefault(LeaveBalanceService.leaveYearOf(h.getHolidayDate()), new int[2]);
                status = u[0] + u[1] >= s.getPerYear() ? OptionalHolidayDtos.ALLOWANCE_USED : OptionalHolidayDtos.AVAILABLE;
            }
            choices.add(new Choice(h.getId(), h.getHolidayName(), h.getHolidayDate(), status, r == null ? null : r.getId(),
                    LeaveBalanceService.leaveYearOf(h.getHolidayDate())));
        }
        return new Options(location.getId(), location.getName(), s.getPerYear(), s.isNeedsApproval(), years, choices);
    }

    /**
     * The optional holiday a request for {@code date} takes, refused when it can't be taken: the date must be one of the
     * employee's location's optional holidays, and the year's allowance must have room ({@code excludeRequestId}: the
     * request itself, when it is being approved). Returns the holiday.
     */
    @Transactional(readOnly = true)
    public Holiday requireTakeable(UUID employeeUserId, LocalDate date, UUID holidayId, UUID excludeRequestId) {
        Location location = locationOf(employeeUserId).orElseThrow(() -> new IllegalArgumentException(
                "You have no work location on record, so there are no optional holidays to choose from."));
        Holiday holiday = (holidayId != null ? holidayRepository.findById(holidayId)
                .filter(h -> h.isActive() && h.isOptional() && h.getLocation() != null
                        && h.getLocation().getId().equals(location.getId()) && h.getHolidayDate().equals(date))
                : holidayRepository.findByLocation_IdAndActiveTrueAndOptionalTrueAndHolidayDateBetweenOrderByHolidayDateAsc(
                        location.getId(), date, date).stream().findFirst())
                .orElseThrow(() -> new IllegalArgumentException(date.format(DATE_FMT) + " is not one of the optional holidays at "
                        + location.getName() + "."));
        LocationOptionalHolidaySettings s = settingsOf(location.getId());
        if (s.getPerYear() <= 0) {
            throw new IllegalArgumentException(location.getName() + " doesn't allow optional holidays.");
        }
        int leaveYear = LeaveBalanceService.leaveYearOf(date);
        int used = activeRequests(employeeUserId, leaveYear, leaveYear, excludeRequestId).size();
        if (used >= s.getPerYear()) {
            throw new IllegalArgumentException("You've already used your " + s.getPerYear() + " optional "
                    + (s.getPerYear() == 1 ? "holiday" : "holidays") + " for " + LeaveBalanceService.yearLabel(leaveYear)
                    + " (pending requests count too).");
        }
        return holiday;
    }

    /** How many optional holidays the employee's location allows per leave year (0 without a location). */
    @Transactional(readOnly = true)
    public int allowancePerYear(UUID employeeUserId) {
        return locationOf(employeeUserId).map(l -> settingsOf(l.getId()).getPerYear()).orElse(0);
    }

    /** Whether the employee's location wants a manager to approve an optional holiday (yes when unknown). */
    @Transactional(readOnly = true)
    public boolean needsApproval(UUID employeeUserId) {
        return locationOf(employeeUserId).map(l -> settingsOf(l.getId()).isNeedsApproval()).orElse(true);
    }

    /** Holiday names by id, for showing which optional holiday a request is for. */
    @Transactional(readOnly = true)
    public Map<UUID, String> names(Collection<UUID> holidayIds) {
        Map<UUID, String> out = new HashMap<>();
        if (holidayIds.isEmpty()) return out;
        holidayRepository.findAllById(holidayIds).forEach(h -> out.put(h.getId(), h.getHolidayName()));
        return out;
    }

    /** Pending and approved Optional Holiday requests starting in [fromYear, toYear]. */
    private List<LeaveRequest> activeRequests(UUID employeeUserId, int fromYear, int toYear, UUID excludeRequestId) {
        return leaveRequestRepository.findActiveInRange(employeeUserId, ACTIVE,
                        LeaveBalanceService.yearStart(fromYear), LeaveBalanceService.yearEnd(toYear)).stream()
                .filter(r -> r.getLeaveType().isOptionalHoliday())
                .filter(r -> LeaveBalanceService.leaveYearOf(r.getStartDate()) >= fromYear
                        && LeaveBalanceService.leaveYearOf(r.getStartDate()) <= toYear)
                .filter(r -> !r.getId().equals(excludeRequestId))
                .toList();
    }
}
