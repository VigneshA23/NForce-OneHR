package com.nforce.onehr.service;

import com.nforce.onehr.dto.CreateHolidayRequest;
import com.nforce.onehr.dto.HolidayResponse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Holiday;
import com.nforce.onehr.entity.Location;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.HolidayRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LocationRepository;
import com.nforce.onehr.repository.NotificationRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class HolidayService {

    private final HolidayRepository holidayRepository;
    private final LocationRepository locationRepository;
    private final EmployeeRepository employeeRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    private static final String HOLIDAYS_LINK = "/leave?tab=holidays";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);

    private static final Set<String> ACTIVE_REQUEST = Set.of("PENDING", "APPROVED");

    /**
     * HR Admin + Super Admin. Creates a holiday for a specific location.
     * Restricted to today or a future date — editing an existing (possibly
     * already-past) holiday is a separate path (updateHoliday) and is
     * deliberately not subject to this check, so historical records stay
     * correctable.
     */
    @Transactional
    public HolidayResponse createHoliday(CreateHolidayRequest req, String actorEmail) {
        if (req.getHolidayDate().isBefore(LocalDate.now())) {
            throw new IllegalArgumentException("Holiday date cannot be in the past");
        }

        Location location = locationRepository.findById(req.getLocationId())
                .orElseThrow(() -> new IllegalArgumentException("Location not found"));

        String name = req.getHolidayName().trim();

        if (holidayRepository.existsByHolidayNameAndHolidayDateAndLocation_IdAndActiveTrue(name, req.getHolidayDate(), location.getId())) {
            throw new IllegalArgumentException(
                    "A holiday named '" + name + "' already exists for this location on " + req.getHolidayDate());
        }

        Holiday holiday = Holiday.builder()
                .holidayName(name)
                .holidayDate(req.getHolidayDate())
                .location(location)
                .optional(Boolean.TRUE.equals(req.getOptional()))
                .build();

        holiday = holidayRepository.save(holiday);
        UUID actorId = actorId(actorEmail);
        auditService.log(actorId, "HOLIDAY_CREATED", holiday.getId(), null, auditSnapshot.toJson(snapshot(holiday)));
        announceAdded(holiday, actorId);
        return toResponse(holiday);
    }

    /**
     * HR Admin + Super Admin. Updates an existing holiday's name/date/location.
     */
    @Transactional
    public HolidayResponse updateHoliday(UUID id, CreateHolidayRequest req, String actorEmail) {
        Holiday holiday = holidayRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Holiday not found"));
        Location location = locationRepository.findById(req.getLocationId())
                .orElseThrow(() -> new IllegalArgumentException("Location not found"));

        String name = req.getHolidayName().trim();

        if (holidayRepository.existsByHolidayNameAndHolidayDateAndLocation_IdAndActiveTrueAndIdNot(
                name, req.getHolidayDate(), location.getId(), id)) {
            throw new IllegalArgumentException(
                    "A holiday named '" + name + "' already exists for this location on " + req.getHolidayDate());
        }

        boolean optional = req.getOptional() == null ? holiday.isOptional() : req.getOptional();
        // LV-14: employees have chosen this optional holiday by its date and location; changing those (or making it a
        // holiday for everyone) would leave their requests pointing at something else.
        if (holiday.isOptional() && (optional != holiday.isOptional() || !req.getHolidayDate().equals(holiday.getHolidayDate())
                || !Objects.equals(location.getId(), holiday.getLocation() == null ? null : holiday.getLocation().getId()))) {
            requireNotBooked(holiday, "changing its date, location or type");
        }

        Map<String, Object> before = snapshot(holiday);
        String wasCalled = describe(holiday);
        LocalDate wasOn = holiday.getHolidayDate();
        Location wasAt = holiday.getLocation();

        holiday.setHolidayName(name);
        holiday.setHolidayDate(req.getHolidayDate());
        holiday.setLocation(location);
        holiday.setOptional(optional);

        holiday = holidayRepository.save(holiday);
        Map<String, Object> after = snapshot(holiday);
        if (!after.equals(before)) {
            UUID actorId = actorId(actorEmail);
            auditService.log(actorId, "HOLIDAY_UPDATED", holiday.getId(), auditSnapshot.toJson(before), auditSnapshot.toJson(after));
            announceChanged(wasCalled + " is now " + describe(holiday) + ".", Holiday.builder().holidayDate(wasOn).location(wasAt).build(),
                    holiday, actorId);
        }
        return toResponse(holiday);
    }

    /**
     * HR Admin + Super Admin. Soft-deletes a holiday (active = false) — same
     * pattern as every other entity in this codebase; never a hard delete.
     */
    @Transactional
    public void deleteHoliday(UUID id, String actorEmail) {
        Holiday holiday = holidayRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Holiday not found"));
        if (holiday.isOptional()) requireNotBooked(holiday, "deleting it");
        if (!holiday.isActive()) return; // already removed
        holiday.setActive(false);
        holidayRepository.save(holiday);
        UUID actorId = actorId(actorEmail);
        auditService.log(actorId, "HOLIDAY_DELETED", holiday.getId(), auditSnapshot.toJson(snapshot(holiday)), null);
        announceChanged(describe(holiday) + " is no longer a holiday.", holiday, holiday, actorId);
    }

    private UUID actorId(String email) {
        return userRepository.findByEmail(email).map(User::getId)
                .orElseThrow(() -> new IllegalStateException("Actor not found: " + email));
    }

    private static Map<String, Object> snapshot(Holiday h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("holidayName", h.getHolidayName());
        m.put("holidayDate", h.getHolidayDate().toString());
        m.put("location", h.getLocation() == null ? null : h.getLocation().getName());
        m.put("optional", h.isOptional());
        return m;
    }

    /** e.g. "Diwali (Sun 8 Nov 2026, Hyderabad)". */
    private static String describe(Holiday h) {
        return h.getHolidayName() + " (" + h.getHolidayDate().format(DAY)
                + (h.getLocation() == null ? "" : ", " + h.getLocation().getName()) + (h.isOptional() ? ", optional" : "") + ")";
    }

    /**
     * Tells the location's employees about a new holiday, at most once a day: a year's list is entered one holiday at
     * a time, so the first one of the day points them to the Holidays tab for the rest.
     */
    private void announceAdded(Holiday holiday, UUID actorId) {
        if (holiday.getHolidayDate().isBefore(LocalDate.now()) || holiday.getLocation() == null) return;
        List<UUID> people = affected(Set.of(holiday.getLocation().getId()), actorId);
        if (people.isEmpty() || notificationRepository.existsByUserIdAndTypeAndCreatedAtAfter(people.get(0), "HOLIDAY_ADDED",
                LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant())) return;
        String message = describe(holiday) + " has been added to your holidays. More may be added today; see the Holidays tab for the full list.";
        AuditService.afterCommit(() -> notificationService.sendToAll(people, "HOLIDAY_ADDED", "Holiday Calendar Updated", message, HOLIDAYS_LINK));
    }

    /** Tells the employees of the old and new location when a holiday that is (or was) still to come changes. */
    private void announceChanged(String message, Holiday was, Holiday now, UUID actorId) {
        LocalDate today = LocalDate.now();
        if (was.getHolidayDate().isBefore(today) && now.getHolidayDate().isBefore(today)) return;
        Set<UUID> locations = Stream.of(was.getLocation(), now.getLocation()).filter(Objects::nonNull)
                .map(Location::getId).collect(Collectors.toSet());
        if (locations.isEmpty()) return;
        List<UUID> people = affected(locations, actorId);
        AuditService.afterCommit(() -> notificationService.sendToAll(people, "HOLIDAY_CHANGED", "Holiday Changed", message, HOLIDAYS_LINK));
    }

    private List<UUID> affected(Set<UUID> locationIds, UUID actorId) {
        return employeeRepository.findActiveUserIdsByLocationIds(locationIds).stream().filter(id -> !id.equals(actorId)).toList();
    }

    /** LV-14: an optional holiday employees have asked for or taken keeps its date, location and type. */
    private void requireNotBooked(Holiday holiday, String change) {
        long booked = leaveRequestRepository.countByHolidayIdAndStatusIn(holiday.getId(), ACTIVE_REQUEST);
        if (booked > 0) {
            throw new IllegalStateException(booked + (booked == 1 ? " employee has" : " employees have") + " asked for or taken "
                    + "the optional holiday '" + holiday.getHolidayName() + "'. Their requests must be withdrawn or cancelled "
                    + "before " + change + ".");
        }
    }

    /**
     * Returns active holidays for the given location, date-ascending (Jan -> Dec).
     * Empty list if none exist.
     */
    @Transactional(readOnly = true)
    public List<HolidayResponse> getHolidaysByLocation(UUID locationId) {
        return holidayRepository.findByLocation_IdAndActiveTrueOrderByHolidayDateAsc(locationId).stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    /**
     * HR Admin + Super Admin. Returns active holidays across every location,
     * date-ascending. Used when no specific locationId is requested — an HR
     * Admin's own Employee.location (if any) should not limit what they can see.
     */
    @Transactional(readOnly = true)
    public List<HolidayResponse> listAllHolidays() {
        return holidayRepository.findByActiveTrueOrderByHolidayDateAsc().stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    /**
     * Any authenticated employee. Resolves the caller's own location from their
     * Employee record and returns that location's active holidays that apply to them: every
     * mandatory holiday, and (LV-14) only the optional holidays they have taken (approved). The
     * other optional holidays are listed by /api/holidays/optional/mine.
     */
    @Transactional(readOnly = true)
    public List<HolidayResponse> getHolidaysForMyLocation(String email) {
        Employee employee = employeeRepository.findByUser_Email(email)
                .orElseThrow(() -> new IllegalArgumentException("No employee record found for the current user"));
        if (employee.getLocation() == null) {
            return List.of();
        }
        List<Holiday> holidays = holidayRepository.findByLocation_IdAndActiveTrueOrderByHolidayDateAsc(employee.getLocation().getId());
        Set<LocalDate> taken = holidays.stream().anyMatch(Holiday::isOptional) ? takenOptionalDates(employee.getUserId(), holidays) : Set.of();
        return holidays.stream()
                .filter(h -> !h.isOptional() || taken.contains(h.getHolidayDate()))
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    private Set<LocalDate> takenOptionalDates(java.util.UUID employeeUserId, List<Holiday> holidays) {
        LocalDate from = holidays.get(0).getHolidayDate();
        LocalDate to = holidays.get(holidays.size() - 1).getHolidayDate();
        return leaveRequestRepository.findActiveInRange(employeeUserId, Set.of("APPROVED"), from, to).stream()
                .filter(r -> r.getLeaveType().isOptionalHoliday())
                .map(com.nforce.onehr.entity.LeaveRequest::getStartDate)
                .collect(Collectors.toSet());
    }

    private HolidayResponse toResponse(Holiday holiday) {
        return HolidayResponse.builder()
                .id(holiday.getId())
                .holidayName(holiday.getHolidayName())
                .holidayDate(holiday.getHolidayDate())
                .locationId(holiday.getLocation().getId().toString())
                .locationName(holiday.getLocation().getName())
                .active(holiday.isActive())
                .optional(holiday.isOptional())
                .build();
    }
}
