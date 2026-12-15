package com.nforce.onehr.service;

import com.nforce.onehr.repository.EmployeeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.UUID;

/**
 * LV-13: how many hours make one day of leave for an employee on a date — the length of their shift that day (the
 * shift assignment and shift version in effect, as attendance uses them, minus the shift's allowed break), so hours
 * convert to days on the employee's own working day: 09:00-18:00 with a 60-minute break is 8 h, so 2 h = 0.25 day. With no shift assigned, {@code app.leave.hours-per-day} (default 8).
 */
@Component
@RequiredArgsConstructor
public class LeaveShiftHours {

    private final EmployeeRepository employeeRepository;
    private final ExpectedWorkHoursService expectedWorkHoursService;

    @Value("${app.leave.hours-per-day:8}")
    private BigDecimal defaultHoursPerDay = new BigDecimal("8");

    /** Hours in one day of leave for {@code employeeUserId} on {@code date} (2 decimals). */
    public BigDecimal hoursPerDay(UUID employeeUserId, LocalDate date) {
        if (employeeUserId == null || date == null) return defaultHoursPerDay;
        Long minutes = employeeRepository.findById(employeeUserId)
                .map(e -> expectedWorkHoursService.shiftMinutes(e, date))
                .orElse(null);
        if (minutes == null || minutes <= 0) return defaultHoursPerDay;
        return BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
    }

    /** Days for {@code hours} of leave at {@code hoursPerDay} (2 decimals, at least 0.01). */
    public static BigDecimal toDays(BigDecimal hours, BigDecimal hoursPerDay) {
        BigDecimal days = hours.divide(hoursPerDay, 2, RoundingMode.HALF_UP);
        return days.signum() > 0 ? days : new BigDecimal("0.01");
    }

    /** A quarter of the day's hours (2 decimals). */
    public static BigDecimal quarterHours(BigDecimal hoursPerDay) {
        return hoursPerDay.divide(BigDecimal.valueOf(4), 2, RoundingMode.HALF_UP);
    }
}
