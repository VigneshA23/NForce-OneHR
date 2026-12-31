package com.nforce.onehr.controller;

import com.nforce.onehr.dto.LeaveRequestResponse;
import com.nforce.onehr.dto.MyRequestItemDto;
import com.nforce.onehr.service.AttendanceRequestService;
import com.nforce.onehr.service.LeaveService;
import com.nforce.onehr.service.OvertimeRequestService;
import com.nforce.onehr.service.RegularizationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

/** The leave rows of My Requests carry the leave's own per-year split (the screen must not rebuild it from the dates). */
@ExtendWith(MockitoExtension.class)
class MyRequestsControllerTest {

    private static final String EMAIL = "emp@test.com";

    @Mock private LeaveService leaveService;
    @Mock private RegularizationService regularizationService;
    @Mock private AttendanceRequestService attendanceRequestService;
    @Mock private OvertimeRequestService overtimeRequestService;

    @InjectMocks private MyRequestsController controller;

    @Test
    void leaveItem_carriesThePerYearDaysActuallyCharged() {
        when(leaveService.listMyRequests(EMAIL)).thenReturn(List.of(
                LeaveRequestResponse.builder().id(UUID.randomUUID()).employeeUserId(UUID.randomUUID()).employeeName("Emp")
                        .leaveTypeName("Paid Leave").startDate(LocalDate.of(2026, 12, 24)).endDate(LocalDate.of(2027, 1, 2))
                        .totalDays(new BigDecimal("7"))
                        .daysByYear(new TreeMap<>(Map.of(2026, new BigDecimal("6"), 2027, BigDecimal.ONE))).build(),
                LeaveRequestResponse.builder().id(UUID.randomUUID()).employeeUserId(UUID.randomUUID()).employeeName("Emp")
                        .leaveTypeName("Paid Leave").startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2026, 12, 3))
                        .totalDays(new BigDecimal("3")).build()));

        List<MyRequestItemDto> items = controller.myRequests(() -> EMAIL);

        assertEquals(2, items.size());
        MyRequestItemDto cross = items.stream().filter(i -> i.getLeaveEndDate().getYear() == 2027).findFirst().orElseThrow();
        MyRequestItemDto single = items.stream().filter(i -> i.getLeaveEndDate().getYear() == 2026).findFirst().orElseThrow();
        assertEquals(Map.of(2026, new BigDecimal("6"), 2027, BigDecimal.ONE), cross.getLeaveDaysByYear());
        assertEquals(0, new BigDecimal("7").compareTo(cross.getLeaveTotalDays()));
        assertNull(single.getLeaveDaysByYear(), "a single-year request has no breakdown");
    }
}
