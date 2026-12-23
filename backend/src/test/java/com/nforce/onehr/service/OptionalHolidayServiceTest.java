package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.OptionalHolidayDtos;
import com.nforce.onehr.dto.OptionalHolidayDtos.Choice;
import com.nforce.onehr.dto.OptionalHolidayDtos.Options;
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
import com.nforce.onehr.repository.LocationOptionalHolidaySettingsRepository;
import com.nforce.onehr.repository.LocationRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OptionalHolidayServiceTest {

    @Mock private HolidayRepository holidayRepository;
    @Mock private LocationOptionalHolidaySettingsRepository settingsRepository;
    @Mock private LocationRepository locationRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private com.nforce.onehr.repository.LeaveTypeRepository leaveTypeRepository;
    @Mock private UserRepository userRepository;
    @Mock private LeaveCalendar calendar;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;
    @Mock private AttendanceProperties attendanceProperties;
    @InjectMocks private OptionalHolidayService service;

    private final UUID employeeId = UUID.randomUUID();
    private final Location hyderabad = Location.builder().id(UUID.randomUUID()).name("Hyderabad").build();
    private final LeaveType ohType = LeaveType.builder().id(UUID.randomUUID()).code(LeaveType.OPTIONAL_HOLIDAY_CODE).name("Optional Holiday").build();
    private final LocalDate today = LocalDate.of(2027, 3, 10);

    private Holiday holiday(String name, LocalDate date) {
        return Holiday.builder().id(UUID.randomUUID()).holidayName(name).holidayDate(date).location(hyderabad).optional(true).build();
    }

    private LeaveRequest request(Holiday h, String status) {
        return LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(ohType)
                .startDate(h.getHolidayDate()).endDate(h.getHolidayDate()).status(status).holidayId(h.getId()).build();
    }

    private static LocationOptionalHolidaySettings allowance(int perYear) {
        return LocationOptionalHolidaySettings.builder().perYear(perYear).needsApproval(true).build();
    }

    @BeforeEach
    void setUp() {
        lenient().when(attendanceProperties.getZone()).thenReturn(ZoneId.systemDefault().getId());
        lenient().when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(Employee.builder().userId(employeeId).location(hyderabad).build()));
    }

    @Test
    void options_showWhatIsTakenPendingPastAndStillAvailable_perYear() {
        Holiday holi = holiday("Holi", today.minusDays(5));          // gone, not taken
        Holiday onam = holiday("Onam", LocalDate.of(2027, 8, 26));    // taken
        Holiday eid = holiday("Eid", LocalDate.of(2027, 9, 15));      // asked for
        Holiday sat = holiday("Saturday fest", LocalDate.of(2027, 10, 2)); // on a weekly off
        Holiday pongal = holiday("Pongal", LocalDate.of(2028, 1, 14)); // next year: allowance untouched

        Options o = OptionalHolidayService.options(hyderabad, allowance(2), List.of(holi, onam, eid, sat, pongal),
                List.of(request(onam, "APPROVED"), request(eid, "PENDING")), today, d -> d.equals(sat.getHolidayDate()));

        assertEquals(List.of(OptionalHolidayDtos.PAST, OptionalHolidayDtos.TAKEN, OptionalHolidayDtos.PENDING,
                OptionalHolidayDtos.WEEKLY_OFF, OptionalHolidayDtos.AVAILABLE), o.holidays().stream().map(Choice::status).toList());
        assertEquals(2027, o.years().get(0).year());
        assertEquals(1, o.years().get(0).taken());
        assertEquals(1, o.years().get(0).pending());
        assertEquals(0, o.years().get(0).left());
        assertEquals(2, o.years().get(1).left());
    }

    @Test
    void options_onceTheYearsAllowanceIsUsed_theRestOfThatYearIsMarkedSo() {
        Holiday onam = holiday("Onam", LocalDate.of(2027, 8, 26));
        Holiday diwali = holiday("Diwali", LocalDate.of(2027, 11, 8));

        Options o = OptionalHolidayService.options(hyderabad, allowance(1), List.of(onam, diwali),
                List.of(request(onam, "PENDING")), today, d -> false);

        assertEquals(OptionalHolidayDtos.ALLOWANCE_USED, o.holidays().get(1).status());
    }

    @Test
    void requireTakeable_returnsTheLocationsOptionalHolidayOnThatDate() {
        Holiday onam = holiday("Onam", LocalDate.of(2027, 8, 26));
        when(holidayRepository.findByLocation_IdAndActiveTrueAndOptionalTrueAndHolidayDateBetweenOrderByHolidayDateAsc(
                hyderabad.getId(), onam.getHolidayDate(), onam.getHolidayDate())).thenReturn(List.of(onam));
        when(settingsRepository.findById(hyderabad.getId())).thenReturn(Optional.of(allowance(2)));
        when(leaveRequestRepository.findActiveInRange(eq(employeeId), any(), any(), any())).thenReturn(List.of());

        assertSame(onam, service.requireTakeable(employeeId, onam.getHolidayDate(), null, null));
    }

    @Test
    void requireTakeable_refusesADateThatIsntAnOptionalHolidayThere() {
        LocalDate plainDay = LocalDate.of(2027, 8, 27);
        when(holidayRepository.findByLocation_IdAndActiveTrueAndOptionalTrueAndHolidayDateBetweenOrderByHolidayDateAsc(
                hyderabad.getId(), plainDay, plainDay)).thenReturn(List.of());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.requireTakeable(employeeId, plainDay, null, null));
        assertEquals("27 Aug 2027 is not one of the optional holidays at Hyderabad.", e.getMessage());
    }

    @Test
    void requireTakeable_refusesOnceTheYearsAllowanceIsUsed_countingPendingRequests_butNotTheOneBeingApproved() {
        Holiday onam = holiday("Onam", LocalDate.of(2027, 8, 26));
        Holiday eid = holiday("Eid", LocalDate.of(2027, 9, 15));
        when(holidayRepository.findById(eid.getId())).thenReturn(Optional.of(eid));
        when(settingsRepository.findById(hyderabad.getId())).thenReturn(Optional.of(allowance(1)));
        LeaveRequest onamRequest = request(onam, "PENDING");
        LeaveRequest eidRequest = request(eid, "PENDING");
        when(leaveRequestRepository.findActiveInRange(eq(employeeId), any(), any(), any())).thenReturn(List.of(onamRequest, eidRequest));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.requireTakeable(employeeId, eid.getHolidayDate(), eid.getId(), eidRequest.getId()));
        assertTrue(e.getMessage().contains("already used your 1 optional holiday for 2027"), e.getMessage());

        when(leaveRequestRepository.findActiveInRange(eq(employeeId), any(), any(), any())).thenReturn(List.of(eidRequest));
        assertSame(eid, service.requireTakeable(employeeId, eid.getHolidayDate(), eid.getId(), eidRequest.getId()));
    }

    @Test
    void requireTakeable_refusesWhenTheLocationAllowsNone_orTheHolidayMoved() {
        Holiday onam = holiday("Onam", LocalDate.of(2027, 8, 26));
        when(holidayRepository.findById(onam.getId())).thenReturn(Optional.of(onam));
        when(settingsRepository.findById(hyderabad.getId())).thenReturn(Optional.empty()); // never set up: none allowed

        assertEquals("Hyderabad doesn't allow optional holidays.", assertThrows(IllegalArgumentException.class,
                () -> service.requireTakeable(employeeId, onam.getHolidayDate(), onam.getId(), null)).getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> service.requireTakeable(employeeId, onam.getHolidayDate().plusDays(1), onam.getId(), null));
    }

    @Test
    void updateSettings_savesAndAudits() {
        User hr = User.builder().id(UUID.randomUUID()).email("hr@x.com").build();
        when(userRepository.findByEmail("hr@x.com")).thenReturn(Optional.of(hr));
        when(locationRepository.findById(hyderabad.getId())).thenReturn(Optional.of(hyderabad));
        when(settingsRepository.findById(hyderabad.getId())).thenReturn(Optional.empty());
        when(settingsRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditSnapshot.toJson(any())).thenReturn("{}");

        OptionalHolidayDtos.Settings s = service.updateSettings(hyderabad.getId(), new OptionalHolidayDtos.SettingsRequest(3, false), "hr@x.com");

        assertEquals(3, s.perYear());
        assertFalse(s.needsApproval());
        verify(auditService).log(eq(hr.getId()), eq("OPTIONAL_HOLIDAY_SETTINGS_UPDATED"), eq(hyderabad.getId()), any(), any());
    }
}
