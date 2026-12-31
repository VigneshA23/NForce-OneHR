package com.nforce.onehr.service;

import com.nforce.onehr.dto.attendance.OvertimeWindowResponse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.repository.EmployeeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * When a day opens for overtime requests: once that day's shift has ended, in the employee's own time zone. A weekly
 * off, a holiday or a day without a shift has no shift end to wait for, so it is open from the start of the day. A day
 * that has not come yet is never open.
 */
@Service
@RequiredArgsConstructor
public class OvertimeWindowService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);

    private final EmployeeRepository employeeRepository;
    private final AttendanceRulesService attendanceRulesService;
    private final EmployeeShiftAssignmentResolver employeeShiftAssignmentResolver;
    private final ShiftVersionResolver shiftVersionResolver;
    private final WorkingDayService workingDayService;
    private final Clock clock;

    @Transactional(readOnly = true)
    public OvertimeWindowResponse window(UUID employeeId) {
        Employee employee = employeeRepository.findById(employeeId).orElse(null);
        LocalDateTime now = now(employee);
        LocalDate today = now.toLocalDate();
        List<OvertimeWindowResponse.Waiting> waiting = new ArrayList<>();
        // Yesterday too: its night shift may still be running.
        for (LocalDate day : List.of(today.minusDays(1), today)) {
            waitingUntil(employee, day, now).ifPresent(end -> waiting.add(new OvertimeWindowResponse.Waiting(day, end)));
        }
        return new OvertimeWindowResponse(today, waiting);
    }

    @Transactional(readOnly = true)
    public void assertOpen(UUID employeeId, LocalDate workDate) {
        Employee employee = employeeRepository.findById(employeeId).orElse(null);
        LocalDateTime now = now(employee);
        LocalDate today = now.toLocalDate();
        if (workDate.isAfter(today)) {
            throw new IllegalArgumentException("Overtime cannot be requested for a future date");
        }
        waitingUntil(employee, workDate, now).ifPresent(end -> {
            throw new IllegalArgumentException("You can request overtime for "
                    + (workDate.equals(today) ? "today" : workDate.format(DATE))
                    + " after your shift ends at " + end.format(TIME)
                    + (end.toLocalDate().equals(today) ? "" : " on " + end.format(DATE)) + ".");
        });
    }

    private LocalDateTime now(Employee employee) {
        return LocalDateTime.ofInstant(clock.instant(), attendanceRulesService.resolveEmployeeZoneId(employee));
    }

    /** The shift end this day is still waiting for; empty when the day is open. */
    private Optional<LocalDateTime> waitingUntil(Employee employee, LocalDate day, LocalDateTime now) {
        // A shift ends on its own day or the next one, so an older day has nothing left to wait for.
        if (employee == null || day.isBefore(now.toLocalDate().minusDays(1))) return Optional.empty();
        return employeeShiftAssignmentResolver.resolveIfPresent(employee.getUserId(), day)
                .flatMap(a -> shiftVersionResolver.resolveIfPresent(a.getShift(), day))
                .map(version -> ClockedTimeService.shiftEndAt(day, version))
                .filter(now::isBefore)
                .filter(end -> workingDayService.isWorkingDay(employee, day));
    }
}
