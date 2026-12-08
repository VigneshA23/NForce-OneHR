package com.nforce.onehr.service;

import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.repository.EmployeeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

/** LV-13: a day of leave is the employee's shift length that day, else the configured default. */
@ExtendWith(MockitoExtension.class)
class LeaveShiftHoursTest {

    @Mock EmployeeRepository employeeRepository;
    @Mock ExpectedWorkHoursService expectedWorkHoursService;
    @InjectMocks LeaveShiftHours shiftHours;

    final UUID emp = UUID.randomUUID();
    final LocalDate day = LocalDate.of(2026, 12, 9);

    @Test
    void aShiftOf9h30_isADayOf9Point5Hours() {
        Employee e = Employee.builder().userId(emp).build();
        when(employeeRepository.findById(emp)).thenReturn(Optional.of(e));
        when(expectedWorkHoursService.shiftMinutes(e, day)).thenReturn(570L);

        assertEquals(new BigDecimal("9.50"), shiftHours.hoursPerDay(emp, day));
    }

    @Test
    void noShift_fallsBackTo8Hours() {
        Employee e = Employee.builder().userId(emp).build();
        when(employeeRepository.findById(emp)).thenReturn(Optional.of(e));
        when(expectedWorkHoursService.shiftMinutes(e, day)).thenReturn(null);

        assertEquals(new BigDecimal("8"), shiftHours.hoursPerDay(emp, day));
    }

    @Test
    void hoursToDays_andQuarterHours() {
        assertEquals(new BigDecimal("0.33"), LeaveShiftHours.toDays(new BigDecimal("3"), new BigDecimal("9")));
        assertEquals(new BigDecimal("0.01"), LeaveShiftHours.toDays(new BigDecimal("0.01"), new BigDecimal("9")));
        assertEquals(new BigDecimal("2.25"), LeaveShiftHours.quarterHours(new BigDecimal("9.00")));
    }
}
