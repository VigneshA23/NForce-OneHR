package com.nforce.onehr.service;

import com.nforce.onehr.dto.CreateHolidayRequest;
import com.nforce.onehr.dto.HolidayResponse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Holiday;
import com.nforce.onehr.entity.Location;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.HolidayRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LocationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class HolidayService {

    private final HolidayRepository holidayRepository;
    private final LocationRepository locationRepository;
    private final EmployeeRepository employeeRepository;
    private final LeaveRequestRepository leaveRequestRepository;

    private static final Set<String> ACTIVE_REQUEST = Set.of("PENDING", "APPROVED");

    /**
     * HR Admin + Super Admin. Creates a holiday for a specific location.
     * Restricted to today or a future date — editing an existing (possibly
     * already-past) holiday is a separate path (updateHoliday) and is
     * deliberately not subject to this check, so historical records stay
     * correctable.
     */
    @Transactional
    public HolidayResponse createHoliday(CreateHolidayRequest req) {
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
        return toResponse(holiday);
    }

    /**
     * HR Admin + Super Admin. Updates an existing holiday's name/date/location.
     */
    @Transactional
    public HolidayResponse updateHoliday(UUID id, CreateHolidayRequest req) {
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

        holiday.setHolidayName(name);
        holiday.setHolidayDate(req.getHolidayDate());
        holiday.setLocation(location);
        holiday.setOptional(optional);

        holiday = holidayRepository.save(holiday);
        return toResponse(holiday);
    }

    /**
     * HR Admin + Super Admin. Soft-deletes a holiday (active = false) — same
     * pattern as every other entity in this codebase; never a hard delete.
     */
    @Transactional
    public void deleteHoliday(UUID id) {
        Holiday holiday = holidayRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Holiday not found"));
        if (holiday.isOptional()) requireNotBooked(holiday, "deleting it");
        holiday.setActive(false);
        holidayRepository.save(holiday);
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
