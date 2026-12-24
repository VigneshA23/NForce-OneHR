package com.nforce.onehr.service;

import com.nforce.onehr.dto.CreateHolidayRequest;
import com.nforce.onehr.dto.HolidayResponse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Holiday;
import com.nforce.onehr.entity.Location;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.HolidayRepository;
import com.nforce.onehr.repository.LocationRepository;
import com.nforce.onehr.repository.NotificationRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * Pure Mockito unit tests — see LeaveServiceTest for why this suite avoids
 * @SpringBootTest/H2 (citext-typed entities break H2 schema generation).
 *
 * Covers the "does an HR Admin edit/delete actually reach employees at that
 * location" question directly: updateHoliday/deleteHoliday mutate the same
 * row in place, and every read path (getHolidaysByLocation /
 * getHolidaysForMyLocation) re-queries live — there is no caching layer to
 * go stale.
 */
@ExtendWith(MockitoExtension.class)
class HolidayServiceTest {

    @Mock private HolidayRepository holidayRepository;
    @Mock private LocationRepository locationRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private com.nforce.onehr.repository.LeaveRequestRepository leaveRequestRepository;

    @Mock private UserRepository userRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private NotificationService notificationService;
    @Mock private AuditService auditService;

    private static final String HR = "hr@test.com";
    private final UUID hrId = UUID.randomUUID();

    private HolidayService holidayService;

    private final UUID holidayId = UUID.randomUUID();
    private final UUID hyderabadId = UUID.randomUUID();
    private final UUID bangaloreId = UUID.randomUUID();
    private Location hyderabad;
    private Location bangalore;

    // Relative to today so a "holiday date cannot be in the past" check never starts failing on its own.
    private static final LocalDate UPCOMING = LocalDate.now().plusMonths(1);
    private static final LocalDate LAST_YEAR = LocalDate.now().minusYears(1);

    @BeforeEach
    void setUp() {
        holidayService = new HolidayService(holidayRepository, locationRepository, employeeRepository, leaveRequestRepository,
                userRepository, notificationRepository, notificationService, auditService,
                new AuditSnapshotSerializer(new com.fasterxml.jackson.databind.ObjectMapper()));
        lenient().when(userRepository.findByEmail(HR)).thenReturn(Optional.of(com.nforce.onehr.entity.User.builder().id(hrId).build()));
        hyderabad = Location.builder().id(hyderabadId).name("Hyderabad").build();
        bangalore = Location.builder().id(bangaloreId).name("Bangalore Office").build();
    }

    @Test
    void createHoliday_savesAndReturnsResponse() {
        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName("  Diwali ");
        req.setHolidayDate(UPCOMING);
        req.setLocationId(hyderabadId);

        when(locationRepository.findById(hyderabadId)).thenReturn(Optional.of(hyderabad));
        when(holidayRepository.existsByHolidayNameAndHolidayDateAndLocation_IdAndActiveTrue(any(), any(), any())).thenReturn(false);
        when(holidayRepository.save(any(Holiday.class))).thenAnswer(inv -> {
            Holiday h = inv.getArgument(0);
            h.setId(holidayId);
            return h;
        });

        HolidayResponse resp = holidayService.createHoliday(req, HR);

        assertEquals("Diwali", resp.getHolidayName()); // trimmed
        assertEquals(hyderabadId.toString(), resp.getLocationId());
        assertTrue(resp.isActive());
    }

    @Test
    void createHoliday_duplicateActiveHoliday_throws() {
        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName("Diwali");
        req.setHolidayDate(UPCOMING);
        req.setLocationId(hyderabadId);

        when(locationRepository.findById(hyderabadId)).thenReturn(Optional.of(hyderabad));
        when(holidayRepository.existsByHolidayNameAndHolidayDateAndLocation_IdAndActiveTrue(any(), any(), any())).thenReturn(true);

        assertThrows(IllegalArgumentException.class, () -> holidayService.createHoliday(req, HR));
        verify(holidayRepository, never()).save(any());
    }

    @Test
    void createHoliday_pastDate_throwsAndNeverSaves() {
        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName("Diwali");
        req.setHolidayDate(LocalDate.now().minusDays(1));
        req.setLocationId(hyderabadId);

        assertThrows(IllegalArgumentException.class, () -> holidayService.createHoliday(req, HR));
        verify(locationRepository, never()).findById(any());
        verify(holidayRepository, never()).save(any());
    }

    @Test
    void createHoliday_todayIsAllowed() {
        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName("Diwali");
        req.setHolidayDate(LocalDate.now());
        req.setLocationId(hyderabadId);

        when(locationRepository.findById(hyderabadId)).thenReturn(Optional.of(hyderabad));
        when(holidayRepository.existsByHolidayNameAndHolidayDateAndLocation_IdAndActiveTrue(any(), any(), any())).thenReturn(false);
        when(holidayRepository.save(any(Holiday.class))).thenAnswer(inv -> inv.getArgument(0));

        assertDoesNotThrow(() -> holidayService.createHoliday(req, HR));
    }

    @Test
    void updateHoliday_pastDateOnExistingHoliday_stillAllowed() {
        // Historical holidays (already-past dates) must stay editable — e.g. fixing
        // a typo in the name — so this restriction is deliberately create-only.
        Holiday existing = Holiday.builder().id(holidayId).holidayName("New Year's Day").holidayDate(LAST_YEAR).location(hyderabad).active(true).build();

        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName("New Year's Day (corrected)");
        req.setHolidayDate(LAST_YEAR); // in the past whenever the suite runs
        req.setLocationId(hyderabadId);

        when(holidayRepository.findById(holidayId)).thenReturn(Optional.of(existing));
        when(locationRepository.findById(hyderabadId)).thenReturn(Optional.of(hyderabad));
        when(holidayRepository.existsByHolidayNameAndHolidayDateAndLocation_IdAndActiveTrueAndIdNot(any(), any(), any(), any())).thenReturn(false);
        when(holidayRepository.save(any(Holiday.class))).thenAnswer(inv -> inv.getArgument(0));

        HolidayResponse resp = assertDoesNotThrow(() -> holidayService.updateHoliday(holidayId, req, HR));
        assertEquals("New Year's Day (corrected)", resp.getHolidayName());
    }

    @Test
    void updateHoliday_movesHolidayToNewLocation() {
        Holiday existing = Holiday.builder().id(holidayId).holidayName("Diwali").holidayDate(UPCOMING).location(hyderabad).active(true).build();

        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName("Diwali");
        req.setHolidayDate(UPCOMING);
        req.setLocationId(bangaloreId); // moved from Hyderabad -> Bangalore

        when(holidayRepository.findById(holidayId)).thenReturn(Optional.of(existing));
        when(locationRepository.findById(bangaloreId)).thenReturn(Optional.of(bangalore));
        when(holidayRepository.existsByHolidayNameAndHolidayDateAndLocation_IdAndActiveTrueAndIdNot(any(), any(), any(), any())).thenReturn(false);
        when(holidayRepository.save(any(Holiday.class))).thenAnswer(inv -> inv.getArgument(0));

        HolidayResponse resp = holidayService.updateHoliday(holidayId, req, HR);

        assertEquals(bangaloreId.toString(), resp.getLocationId());
        assertEquals("Bangalore Office", resp.getLocationName());
        // Same row mutated in place — an employee re-querying Hyderabad won't see it;
        // an employee re-querying Bangalore will. No stale copy is left behind.
        assertEquals(bangalore, existing.getLocation());
    }

    @Test
    void updateHoliday_duplicateExcludingSelf_throws() {
        Holiday existing = Holiday.builder().id(holidayId).holidayName("Diwali").holidayDate(UPCOMING).location(hyderabad).active(true).build();

        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName("Diwali");
        req.setHolidayDate(UPCOMING);
        req.setLocationId(hyderabadId);

        when(holidayRepository.findById(holidayId)).thenReturn(Optional.of(existing));
        when(locationRepository.findById(hyderabadId)).thenReturn(Optional.of(hyderabad));
        when(holidayRepository.existsByHolidayNameAndHolidayDateAndLocation_IdAndActiveTrueAndIdNot(any(), any(), any(), any())).thenReturn(true);

        assertThrows(IllegalArgumentException.class, () -> holidayService.updateHoliday(holidayId, req, HR));
        verify(holidayRepository, never()).save(any());
    }

    @Test
    void updateHoliday_notFound_throws() {
        when(holidayRepository.findById(holidayId)).thenReturn(Optional.empty());

        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName("Diwali");
        req.setHolidayDate(UPCOMING);
        req.setLocationId(hyderabadId);

        assertThrows(IllegalArgumentException.class, () -> holidayService.updateHoliday(holidayId, req, HR));
    }

    @Test
    void deleteHoliday_softDeletesRatherThanRemoving() {
        Holiday existing = Holiday.builder().id(holidayId).holidayName("Diwali").holidayDate(UPCOMING).location(hyderabad).active(true).build();
        when(holidayRepository.findById(holidayId)).thenReturn(Optional.of(existing));

        holidayService.deleteHoliday(holidayId, HR);

        ArgumentCaptor<Holiday> saved = ArgumentCaptor.forClass(Holiday.class);
        verify(holidayRepository).save(saved.capture());
        assertFalse(saved.getValue().isActive());
        assertEquals(holidayId, saved.getValue().getId()); // same row, not a new one
    }

    @Test
    void deleteHoliday_notFound_throws() {
        when(holidayRepository.findById(holidayId)).thenReturn(Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> holidayService.deleteHoliday(holidayId, HR));
    }

    @Test
    void getHolidaysByLocation_usesDateOrderedQuery_andPreservesThatOrder() {
        // Regression test for "holidays not shown Jan -> Dec": getHolidaysByLocation
        // must call the *OrderByHolidayDateAsc repository method (not the
        // unordered variant) and must not re-shuffle whatever order comes back.
        Holiday jan = Holiday.builder().id(UUID.randomUUID()).holidayName("New Year's Day").holidayDate(LocalDate.of(2026, 1, 1)).location(hyderabad).active(true).build();
        Holiday jun = Holiday.builder().id(UUID.randomUUID()).holidayName("Mid-Year Day").holidayDate(LocalDate.of(2026, 6, 15)).location(hyderabad).active(true).build();
        Holiday dec = Holiday.builder().id(UUID.randomUUID()).holidayName("Christmas").holidayDate(LocalDate.of(2026, 12, 25)).location(hyderabad).active(true).build();

        when(holidayRepository.findByLocation_IdAndActiveTrueOrderByHolidayDateAsc(hyderabadId))
                .thenReturn(List.of(jan, jun, dec)); // repository is the source of truth for order

        List<HolidayResponse> result = holidayService.getHolidaysByLocation(hyderabadId);

        assertEquals(List.of("New Year's Day", "Mid-Year Day", "Christmas"),
                result.stream().map(HolidayResponse::getHolidayName).toList());
    }

    @Test
    void getHolidaysForMyLocation_afterEdit_reflectsCurrentRowState() {
        // Simulates: HR Admin edited the holiday's name; employee at that
        // location re-fetches (e.g. on page revisit) and gets the live row —
        // no separate cache to invalidate, no redeploy needed.
        Holiday updated = Holiday.builder().id(holidayId).holidayName("Diwali (Updated)").holidayDate(UPCOMING.plusDays(1)).location(hyderabad).active(true).build();
        Employee employee = Employee.builder().location(hyderabad).build();

        when(employeeRepository.findByUser_Email("emp@test.com")).thenReturn(Optional.of(employee));
        when(holidayRepository.findByLocation_IdAndActiveTrueOrderByHolidayDateAsc(hyderabadId)).thenReturn(List.of(updated));

        List<HolidayResponse> result = holidayService.getHolidaysForMyLocation("emp@test.com");

        assertEquals(1, result.size());
        assertEquals("Diwali (Updated)", result.get(0).getHolidayName());
    }

    @Test
    void getHolidaysForMyLocation_afterDelete_holidayDisappears() {
        Employee employee = Employee.builder().location(hyderabad).build();
        when(employeeRepository.findByUser_Email("emp@test.com")).thenReturn(Optional.of(employee));
        // The repository's own AndActiveTrue filter is what makes a deleted
        // (active=false) holiday vanish — simulated here by returning empty.
        when(holidayRepository.findByLocation_IdAndActiveTrueOrderByHolidayDateAsc(hyderabadId)).thenReturn(List.of());

        List<HolidayResponse> result = holidayService.getHolidaysForMyLocation("emp@test.com");

        assertTrue(result.isEmpty());
    }

    @Test
    void getHolidaysForMyLocation_noLocationSet_returnsEmptyNotError() {
        Employee employee = Employee.builder().location(null).build();
        when(employeeRepository.findByUser_Email("emp@test.com")).thenReturn(Optional.of(employee));

        List<HolidayResponse> result = holidayService.getHolidaysForMyLocation("emp@test.com");

        assertTrue(result.isEmpty());
        verify(holidayRepository, never()).findByLocation_IdAndActiveTrueOrderByHolidayDateAsc(any());
    }

    // ── LV-14: optional holidays ──

    @Test
    void getHolidaysForMyLocation_listsOnlyTheOptionalHolidaysTheEmployeeTook() {
        UUID me = UUID.randomUUID();
        Employee employee = Employee.builder().userId(me).location(hyderabad).build();
        Holiday mandatory = Holiday.builder().id(UUID.randomUUID()).holidayName("Republic Day").holidayDate(UPCOMING).location(hyderabad).active(true).build();
        Holiday taken = Holiday.builder().id(UUID.randomUUID()).holidayName("Onam").holidayDate(UPCOMING.plusDays(5)).location(hyderabad).active(true).optional(true).build();
        Holiday notTaken = Holiday.builder().id(UUID.randomUUID()).holidayName("Karva Chauth").holidayDate(UPCOMING.plusDays(9)).location(hyderabad).active(true).optional(true).build();
        when(employeeRepository.findByUser_Email("emp@test.com")).thenReturn(Optional.of(employee));
        when(holidayRepository.findByLocation_IdAndActiveTrueOrderByHolidayDateAsc(hyderabadId)).thenReturn(List.of(mandatory, taken, notTaken));
        com.nforce.onehr.entity.LeaveType oh = com.nforce.onehr.entity.LeaveType.builder()
                .code(com.nforce.onehr.entity.LeaveType.OPTIONAL_HOLIDAY_CODE).build();
        when(leaveRequestRepository.findActiveInRange(eq(me), eq(java.util.Set.of("APPROVED")), any(), any())).thenReturn(List.of(
                com.nforce.onehr.entity.LeaveRequest.builder().leaveType(oh).startDate(taken.getHolidayDate()).build()));

        List<HolidayResponse> result = holidayService.getHolidaysForMyLocation("emp@test.com");

        assertEquals(List.of("Republic Day", "Onam"), result.stream().map(HolidayResponse::getHolidayName).toList());
        assertTrue(result.get(1).isOptional());
    }

    @Test
    void createHoliday_canMarkItOptional() {
        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName("Onam");
        req.setHolidayDate(UPCOMING);
        req.setLocationId(hyderabadId);
        req.setOptional(true);
        when(locationRepository.findById(hyderabadId)).thenReturn(Optional.of(hyderabad));
        when(holidayRepository.save(any(Holiday.class))).thenAnswer(inv -> inv.getArgument(0));

        assertTrue(holidayService.createHoliday(req, HR).isOptional());
    }

    @Test
    void aBookedOptionalHoliday_keepsItsDateAndType_andCantBeDeleted() {
        Holiday onam = Holiday.builder().id(holidayId).holidayName("Onam").holidayDate(UPCOMING).location(hyderabad).active(true).optional(true).build();
        when(holidayRepository.findById(holidayId)).thenReturn(Optional.of(onam));
        when(locationRepository.findById(hyderabadId)).thenReturn(Optional.of(hyderabad));
        when(leaveRequestRepository.countByHolidayIdAndStatusIn(eq(holidayId), any())).thenReturn(2L);
        CreateHolidayRequest moved = new CreateHolidayRequest();
        moved.setHolidayName("Onam");
        moved.setHolidayDate(UPCOMING.plusDays(1));
        moved.setLocationId(hyderabadId);

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> holidayService.updateHoliday(holidayId, moved, HR));
        assertTrue(e.getMessage().contains("2 employees have asked for or taken"), e.getMessage());
        assertThrows(IllegalStateException.class, () -> holidayService.deleteHoliday(holidayId, HR));

        CreateHolidayRequest renamed = new CreateHolidayRequest(); // a new name is fine
        renamed.setHolidayName("Thiruvonam");
        renamed.setHolidayDate(UPCOMING);
        renamed.setLocationId(hyderabadId);
        when(holidayRepository.save(any(Holiday.class))).thenAnswer(inv -> inv.getArgument(0));
        assertEquals("Thiruvonam", holidayService.updateHoliday(holidayId, renamed, HR).getHolidayName());
    }

    // ── audit and notifications ──

    private final UUID asha = UUID.randomUUID();
    private final UUID ravi = UUID.randomUUID();

    private CreateHolidayRequest request(String name, LocalDate date, UUID locationId) {
        CreateHolidayRequest req = new CreateHolidayRequest();
        req.setHolidayName(name);
        req.setHolidayDate(date);
        req.setLocationId(locationId);
        return req;
    }

    private Holiday existing(LocalDate date) {
        Holiday h = Holiday.builder().id(holidayId).holidayName("Diwali").holidayDate(date).location(hyderabad).active(true).build();
        lenient().when(holidayRepository.findById(holidayId)).thenReturn(Optional.of(h));
        lenient().when(holidayRepository.save(any(Holiday.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(locationRepository.findById(hyderabadId)).thenReturn(Optional.of(hyderabad));
        lenient().when(locationRepository.findById(bangaloreId)).thenReturn(Optional.of(bangalore));
        return h;
    }

    @Test
    void movingAComingHoliday_isAudited_andTellsBothLocationsInOneBulkSend() {
        existing(UPCOMING);
        when(employeeRepository.findActiveUserIdsByLocationIds(java.util.Set.of(hyderabadId, bangaloreId))).thenReturn(List.of(asha, ravi, hrId));

        holidayService.updateHoliday(holidayId, request("Diwali", UPCOMING.plusDays(1), bangaloreId), HR);

        verify(auditService).log(eq(hrId), eq("HOLIDAY_UPDATED"), eq(holidayId), contains("Hyderabad"), contains("Bangalore Office"));
        verify(notificationService, times(1)).sendToAll(eq(List.of(asha, ravi)), eq("HOLIDAY_CHANGED"), any(), contains("is now Diwali"), any());
    }

    @Test
    void savingWithoutAChange_orCorrectingAPastHoliday_tellsNobody() {
        existing(UPCOMING);
        holidayService.updateHoliday(holidayId, request("Diwali", UPCOMING, hyderabadId), HR);
        verifyNoInteractions(auditService, notificationService);

        existing(LAST_YEAR);
        holidayService.updateHoliday(holidayId, request("Deepavali", LAST_YEAR, hyderabadId), HR);
        verify(auditService).log(eq(hrId), eq("HOLIDAY_UPDATED"), eq(holidayId), any(), any());
        verifyNoInteractions(notificationService);
    }

    @Test
    void deletingAComingHoliday_isAudited_andTold() {
        existing(UPCOMING);
        when(employeeRepository.findActiveUserIdsByLocationIds(java.util.Set.of(hyderabadId))).thenReturn(List.of(asha));

        holidayService.deleteHoliday(holidayId, HR);

        verify(auditService).log(eq(hrId), eq("HOLIDAY_DELETED"), eq(holidayId), contains("Diwali"), isNull());
        verify(notificationService).sendToAll(eq(List.of(asha)), eq("HOLIDAY_CHANGED"), any(), contains("no longer a holiday"), any());
    }

    @Test
    void addingAYearsHolidaysOneByOne_auditsEach_butTellsTheLocationOnceADay() {
        existing(UPCOMING);
        when(employeeRepository.findActiveUserIdsByLocationIds(java.util.Set.of(hyderabadId))).thenReturn(List.of(asha, ravi));
        when(notificationRepository.existsByUserIdAndTypeAndCreatedAtAfter(eq(asha), eq("HOLIDAY_ADDED"), any())).thenReturn(false, true);

        holidayService.createHoliday(request("Holi", UPCOMING, hyderabadId), HR);
        holidayService.createHoliday(request("Ugadi", UPCOMING.plusDays(9), hyderabadId), HR);

        verify(auditService, times(2)).log(eq(hrId), eq("HOLIDAY_CREATED"), any(), isNull(), any());
        verify(notificationService, times(1)).sendToAll(eq(List.of(asha, ravi)), eq("HOLIDAY_ADDED"), any(), contains("Holi"), any());
    }
}
