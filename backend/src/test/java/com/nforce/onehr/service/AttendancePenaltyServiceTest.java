package com.nforce.onehr.service;

import com.nforce.onehr.security.SeedMatrix;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.dto.attendance.AttendancePenaltyResponse;
import com.nforce.onehr.dto.attendance.PenaltyCancelResultResponse;
import com.nforce.onehr.entity.AttendanceException;
import com.nforce.onehr.entity.AttendancePenalty;
import com.nforce.onehr.entity.AttendancePenaltyStatus;
import com.nforce.onehr.entity.AttendanceRequest;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.LeaveRequest;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.RegularizationRequest;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AttendanceExceptionRepository;
import com.nforce.onehr.repository.AttendancePenaltyRepository;
import com.nforce.onehr.repository.AttendanceRequestRepository;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveRequestRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.RegularizationRequestRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import com.nforce.onehr.security.EffectivePermissionService;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Manager: Regularize & Cancel Penalties. Pure Mockito, same isolation approach as
 * AttendanceServiceTeamStatsTest — {@link AttendancePenaltyRepository#findAll(org.springframework.data.jpa.domain.Specification)}
 * is stubbed directly rather than exercising real Specification predicates (no DB in this test layer).
 */
@ExtendWith(MockitoExtension.class)
class AttendancePenaltyServiceTest {

    @Mock private AttendancePenaltyRepository attendancePenaltyRepository;
    @Mock private AttendanceExceptionRepository attendanceExceptionRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeManagerHistoryRepository managerHistoryRepository;
    @Mock private RegularizationRequestRepository regularizationRequestRepository;
    @Mock private AttendanceRequestRepository attendanceRequestRepository;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private AuditService auditService;
    @Mock private LeaveBalanceRepository leaveBalanceRepository;
    @Mock private LeaveTypeRepository leaveTypeRepository;
    @Mock private NotificationService notificationService;
    @Mock private EmployeeService employeeService;
    @Mock private UserRepository userRepository;
    @Mock private PenaltyDeductionService penaltyDeductionService;
    @Mock private com.nforce.onehr.service.revert.RevertJournal revertJournal;
    @Spy private ObjectMapper objectMapper = new ObjectMapper();
    @Spy private AuditSnapshotSerializer auditSnapshot = new AuditSnapshotSerializer(new ObjectMapper());
    // The REAL permission engine over the seeded matrix, plus custom roles for the V234 tests.
    @Spy private EffectivePermissionService effectivePermissionService = SeedMatrix.permissionService(java.util.Map.of(
            "CUSTOM_PENALTY_ADMIN", java.util.Map.of("attendance:VIEW", "ALL", "attendance:EDIT", "ALL"),
            "CUSTOM_PENALTY_VIEWER", java.util.Map.of("attendance:VIEW", "ALL", "attendance:EDIT", "TEAM")));

    @InjectMocks private AttendancePenaltyService service;

    private final UUID managerId = UUID.randomUUID();
    private final UUID empId = UUID.randomUUID();
    private final UUID otherEmpId = UUID.randomUUID();
    private final String managerEmail = "manager@test.com";
    private final LocalDate incidentDate = LocalDate.of(2026, 8, 3);
    private final LocalDate from = LocalDate.of(2026, 8, 1);
    private final LocalDate to = LocalDate.of(2026, 8, 10);

    private Employee manager;
    private Employee employee;

    @BeforeEach
    void setUp() {
        // V310: leave credit-back goes through the real balance engine over this test's mocked repositories.
        org.springframework.test.util.ReflectionTestUtils.setField(service, "leaveBalanceService",
                TestLeaveBalances.over(leaveTypeRepository, leaveBalanceRepository));
        manager = Employee.builder().userId(managerId).fullName("Manager One").build();
        employee = Employee.builder().userId(empId).fullName("Employee One").employeeCode("NF-1").build();
        lenient().when(employeeRepository.findByUser_Email(managerEmail)).thenReturn(Optional.of(manager));
        lenient().when(managerHistoryRepository.findCurrentDirectReportIds(managerId)).thenReturn(List.of(empId));
        lenient().when(employeeRepository.findAllByIdWithScheduleDetails(List.of(empId))).thenReturn(List.of(employee));
        lenient().when(regularizationRequestRepository.findByEmployeeUserIdInAndAttendanceDateBetween(any(), any(), any()))
                .thenReturn(List.of());
        lenient().when(attendanceRequestRepository.findByEmployeeUserIdInAndRequestTypeAndRequestDateBetween(any(), any(), any(), any()))
                .thenReturn(List.of());
        lenient().when(leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        any(), any(), any(), any()))
                .thenReturn(List.of());
        // Default: the conditional status transition succeeds (affects exactly one row) — tests
        // for the "lost the concurrency race" case override this explicitly to return 0.
        lenient().when(attendancePenaltyRepository.transitionStatus(any(), any(), any(), any(), any(), any())).thenReturn(1);
    }

    private AttendancePenalty penalty(String status) {
        return AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(empId)
                .incidentDate(incidentDate).discrepancyType("LATE_ARRIVAL").status(status)
                .evaluatedAt(LocalDateTime.now()).penalizedOn(LocalDateTime.now()).build();
    }

    @Test
    void list_hrAdmin_seesOrgWideScope_notLimitedToOwnDirectReports() {
        // HR_ADMIN with zero direct reports of their own (the common case) — before the fix this
        // would return an empty list even though the controller authorizes HR_ADMIN.
        Role hrAdminRole = Role.builder().code("HR_ADMIN").build();
        User hrAdminUser = User.builder().roles(java.util.Set.of(hrAdminRole)).build();
        Employee hrAdmin = Employee.builder().userId(managerId).fullName("HR One").user(hrAdminUser).build();
        when(employeeRepository.findByUser_Email(managerEmail)).thenReturn(Optional.of(hrAdmin));
        when(userRepository.findAttendancePolicySubjectIds()).thenReturn(java.util.Set.of(otherEmpId));
        when(employeeRepository.findAllByIdWithScheduleDetails(List.of(otherEmpId)))
                .thenReturn(List.of(Employee.builder().userId(otherEmpId).fullName("Other Employee").employeeCode("NF-2").build()));
        AttendancePenalty p = AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(otherEmpId)
                .incidentDate(incidentDate).discrepancyType("LATE_ARRIVAL").status(AttendancePenaltyStatus.PENDING_REVIEW)
                .evaluatedAt(LocalDateTime.now()).penalizedOn(LocalDateTime.now()).build();
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(p));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertEquals(1, result.size());
        assertEquals(otherEmpId, result.get(0).getEmployeeUserId());
        verify(managerHistoryRepository, org.mockito.Mockito.never()).findCurrentDirectReportIds(any());
    }

    @Test
    void cancelBulk_hrAdmin_canCancelOutsideOwnDirectReports() {
        Role hrAdminRole = Role.builder().code("SUPER_ADMIN").build();
        User hrAdminUser = User.builder().roles(java.util.Set.of(hrAdminRole)).build();
        Employee superAdmin = Employee.builder().userId(managerId).fullName("Super One").user(hrAdminUser).build();
        when(employeeRepository.findByUser_Email(managerEmail)).thenReturn(Optional.of(superAdmin));
        when(userRepository.findAttendancePolicySubjectIds()).thenReturn(java.util.Set.of(otherEmpId));
        AttendancePenalty p = AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(otherEmpId)
                .incidentDate(incidentDate).discrepancyType("LATE_ARRIVAL").status(AttendancePenaltyStatus.PENDING_REVIEW)
                .evaluatedAt(LocalDateTime.now()).penalizedOn(LocalDateTime.now()).build();
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));

        PenaltyCancelResultResponse result = service.cancelBulk(managerEmail, List.of(p.getId()), "policy waived");

        assertEquals(List.of(p.getId()), result.getSucceededIds());
        assertTrue(result.getFailed().isEmpty());
    }

    @Test
    void list_noDirectReports_returnsEmpty() {
        when(managerHistoryRepository.findCurrentDirectReportIds(managerId)).thenReturn(List.of());

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertTrue(result.isEmpty());
    }

    @Test
    void list_excludesPenaltiesWithAnActiveRegularization() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(p));
        when(regularizationRequestRepository.findByEmployeeUserIdInAndAttendanceDateBetween(List.of(empId), from, to))
                .thenReturn(List.of(RegularizationRequest.builder()
                        .employeeUserId(empId).attendanceDate(incidentDate).status("PENDING").reason("x").build()));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertTrue(result.isEmpty());
    }

    @Test
    void list_includesPenalty_whenNoActiveRegularizationExists() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(p));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertEquals(1, result.size());
        assertEquals(empId, result.get(0).getEmployeeUserId());
        assertTrue(result.get(0).isCancellable());
    }

    @Test
    void list_rejectedRegularization_doesNotBlockThePenalty() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(p));
        when(regularizationRequestRepository.findByEmployeeUserIdInAndAttendanceDateBetween(List.of(empId), from, to))
                .thenReturn(List.of(RegularizationRequest.builder()
                        .employeeUserId(empId).attendanceDate(incidentDate).status("REJECTED").reason("x").build()));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertEquals(1, result.size());
    }

    // ── Defect fix: Attendance Discrepancy list must also exclude approved Partial Day requests
    // ── and applicable approved Leave, the same way it already excludes active regularizations.

    @Test
    void list_excludesPenaltiesCoveredByAnApprovedPartialDayRequest() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(p));
        when(attendanceRequestRepository.findByEmployeeUserIdInAndRequestTypeAndRequestDateBetween(List.of(empId), "PARTIAL_DAY", from, to))
                .thenReturn(List.of(AttendanceRequest.builder()
                        .employeeUserId(empId).requestType("PARTIAL_DAY").requestDate(incidentDate).status("APPROVED").reason("x").build()));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertTrue(result.isEmpty());
    }

    @Test
    void list_pendingPartialDayRequest_doesNotBlockThePenalty() {
        // Only an APPROVED Partial Day request legitimately covers the discrepancy — a merely
        // submitted/pending one must not suppress it.
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(p));
        when(attendanceRequestRepository.findByEmployeeUserIdInAndRequestTypeAndRequestDateBetween(List.of(empId), "PARTIAL_DAY", from, to))
                .thenReturn(List.of(AttendanceRequest.builder()
                        .employeeUserId(empId).requestType("PARTIAL_DAY").requestDate(incidentDate).status("PENDING").reason("x").build()));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertEquals(1, result.size());
    }

    @Test
    void list_excludesPenaltiesCoveredByApplicableApprovedLeave() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(p));
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        List.of(empId), "APPROVED", to, from))
                .thenReturn(List.of(LeaveRequest.builder()
                        .employeeUserId(empId).startDate(incidentDate.minusDays(1)).endDate(incidentDate.plusDays(1))
                        .status("APPROVED").totalDays(new BigDecimal("3")).build()));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertTrue(result.isEmpty());
    }

    @Test
    void list_pendingLeave_doesNotBlockThePenalty() {
        // Only APPROVED leave legitimately covers the discrepancy — a pending/rejected leave
        // request must not suppress it (mirrors the regularization semantics above).
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(p));
        // A PENDING leave is never returned by the APPROVED-status query, same as production code.
        when(leaveRequestRepository.findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                        List.of(empId), "APPROVED", to, from))
                .thenReturn(List.of());

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertEquals(1, result.size());
    }

    @Test
    void list_returnsEmpty_whenPolicyProducedNoPenaltyForTheRange() {
        // No AttendancePenalty row exists at all — the configured Penalization Policy never
        // matched anything in range, so there is nothing to list, not a bug.
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of());

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertTrue(result.isEmpty());
    }

    private AttendanceException incident(String type) {
        return AttendanceException.builder().id(UUID.randomUUID()).employeeUserId(empId)
                .exceptionDate(incidentDate).exceptionType(type).build();
    }

    @Test
    void list_includesDetectedIncidentsThatWereNeverPenalized_asNotPenalized() {
        // e.g. still within the Late Arrival exempt count, or Early Departure (no policy section).
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of());
        when(attendanceExceptionRepository.findByEmployeeUserIdInAndExceptionDateBetweenOrderByExceptionDateDescCreatedAtDesc(
                List.of(empId), from, to))
                .thenReturn(List.of(incident("LATE_ARRIVAL"), incident("EARLY_DEPARTURE"), incident("MISSING_PUNCH"),
                        incident("NO_ATTENDANCE")));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertEquals(java.util.Set.of("LATE_ARRIVAL", "EARLY_DEPARTURE", "MISSING_PUNCH"),
                result.stream().map(AttendancePenaltyResponse::getDiscrepancyType).collect(java.util.stream.Collectors.toSet()));
        assertTrue(result.stream().allMatch(r -> "NOT_PENALIZED".equals(r.getStatus()) && !r.isCancellable()));
    }

    @Test
    void list_discrepancyFilter_returnsOnlyMatchingIncidents() {
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of());
        when(attendanceExceptionRepository.findByEmployeeUserIdInAndExceptionDateBetweenOrderByExceptionDateDescCreatedAtDesc(
                List.of(empId), from, to))
                .thenReturn(List.of(incident("LATE_ARRIVAL"), incident("EARLY_DEPARTURE")));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, "EARLY_DEPARTURE", null, null, null);

        assertEquals(1, result.size());
        assertEquals("EARLY_DEPARTURE", result.get(0).getDiscrepancyType());
    }

    @Test
    void list_penalizedIncident_isListedOnceAsThePenalty_notAgainAsNotPenalized() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(p));
        when(attendanceExceptionRepository.findByEmployeeUserIdInAndExceptionDateBetweenOrderByExceptionDateDescCreatedAtDesc(
                List.of(empId), from, to))
                .thenReturn(List.of(incident("LATE_ARRIVAL")));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertEquals(1, result.size());
        assertEquals(p.getId(), result.get(0).getId());
    }

    @Test
    void list_penaltyStatusFilter_excludesNotPenalizedIncidents() {
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of());

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to,
                AttendancePenaltyStatus.PENDING_REVIEW, null, null, null, null);

        assertTrue(result.isEmpty());
        verifyNoInteractions(attendanceExceptionRepository);
    }

    @Test
    void list_activeRegularization_hidesNotPenalizedIncidentToo() {
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of());
        when(attendanceExceptionRepository.findByEmployeeUserIdInAndExceptionDateBetweenOrderByExceptionDateDescCreatedAtDesc(
                List.of(empId), from, to))
                .thenReturn(List.of(incident("MISSING_PUNCH")));
        when(regularizationRequestRepository.findByEmployeeUserIdInAndAttendanceDateBetween(any(), any(), any()))
                .thenReturn(List.of(RegularizationRequest.builder().employeeUserId(empId)
                        .attendanceDate(incidentDate).status("PENDING").build()));

        List<AttendancePenaltyResponse> result = service.list(managerEmail, from, to, null, null, null, null, null);

        assertTrue(result.isEmpty());
    }

    @Test
    void cancelBulk_partialSuccess_oneInvalidStatusDoesNotBlockTheOther() {
        AttendancePenalty cancellable = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        AttendancePenalty alreadyCancelled = penalty(AttendancePenaltyStatus.CANCELLED);
        when(attendancePenaltyRepository.findById(cancellable.getId())).thenReturn(Optional.of(cancellable));
        when(attendancePenaltyRepository.findById(alreadyCancelled.getId())).thenReturn(Optional.of(alreadyCancelled));

        PenaltyCancelResultResponse result = service.cancelBulk(
                managerEmail, List.of(cancellable.getId(), alreadyCancelled.getId()), "policy waived");

        assertEquals(List.of(cancellable.getId()), result.getSucceededIds());
        assertEquals(1, result.getFailed().size());
        assertEquals(alreadyCancelled.getId(), result.getFailed().get(0).getId());
        assertEquals(AttendancePenaltyStatus.CANCELLED, cancellable.getStatus());
        assertEquals("policy waived", cancellable.getCancellationReason());
        assertEquals(managerId, cancellable.getCancelledBy());
    }

    @Test
    void cancelBulk_employeeNoLongerADirectReport_fails() {
        AttendancePenalty penaltyForOther = AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(otherEmpId)
                .incidentDate(incidentDate).discrepancyType("LATE_ARRIVAL").status(AttendancePenaltyStatus.PENDING_REVIEW)
                .evaluatedAt(LocalDateTime.now()).penalizedOn(LocalDateTime.now()).build();
        when(attendancePenaltyRepository.findById(penaltyForOther.getId())).thenReturn(Optional.of(penaltyForOther));

        PenaltyCancelResultResponse result = service.cancelBulk(managerEmail, List.of(penaltyForOther.getId()), "reason");

        assertTrue(result.getSucceededIds().isEmpty());
        assertEquals(1, result.getFailed().size());
    }

    @Test
    void cancelBulk_activeRegularizationExists_blocksCancellation() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(regularizationRequestRepository.findByEmployeeUserIdInAndAttendanceDateBetween(
                List.of(empId), incidentDate, incidentDate))
                .thenReturn(List.of(RegularizationRequest.builder()
                        .employeeUserId(empId).attendanceDate(incidentDate).status("APPROVED").reason("x").build()));

        PenaltyCancelResultResponse result = service.cancelBulk(managerEmail, List.of(p.getId()), "reason");

        assertTrue(result.getSucceededIds().isEmpty());
        assertEquals(1, result.getFailed().size());
        assertEquals(AttendancePenaltyStatus.PENDING_REVIEW, p.getStatus()); // unchanged
    }

    @Test
    void cancelBulk_penaltyNotFound_fails() {
        UUID missingId = UUID.randomUUID();
        when(attendancePenaltyRepository.findById(missingId)).thenReturn(Optional.empty());

        PenaltyCancelResultResponse result = service.cancelBulk(managerEmail, List.of(missingId), "reason");

        assertTrue(result.getSucceededIds().isEmpty());
        assertEquals(1, result.getFailed().size());
    }

    // ── Section 17: leave balance restoration on cancel/reverse ─────────────────────────────

    private AttendancePenalty paidLeavePenalty(String status) {
        AttendancePenalty p = penalty(status);
        p.setLeaveDeductionDays(new BigDecimal("1.5"));
        p.setLeaveBreakdown("{\"SICK\":1,\"CASUAL\":0.5}");
        return p;
    }

    @Test
    void cancelOne_paidLeavePenalty_restoresExactlyWhatWasDeducted_perLeaveType() {
        AttendancePenalty p = paidLeavePenalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        UUID sickTypeId = UUID.randomUUID();
        UUID casualTypeId = UUID.randomUUID();
        when(leaveTypeRepository.findByCode("SICK")).thenReturn(Optional.of(LeaveType.builder().id(sickTypeId).code("SICK").build()));
        when(leaveTypeRepository.findByCode("CASUAL")).thenReturn(Optional.of(LeaveType.builder().id(casualTypeId).code("CASUAL").build()));
        com.nforce.onehr.entity.LeaveBalance sickBalance = com.nforce.onehr.entity.LeaveBalance.builder()
                .employeeUserId(empId).year(incidentDate.getYear()).totalDays(new BigDecimal("10")).usedDays(new BigDecimal("3")).build();
        com.nforce.onehr.entity.LeaveBalance casualBalance = com.nforce.onehr.entity.LeaveBalance.builder()
                .employeeUserId(empId).year(incidentDate.getYear()).totalDays(new BigDecimal("5")).usedDays(new BigDecimal("2")).build();
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(empId, sickTypeId, incidentDate.getYear()))
                .thenReturn(Optional.of(sickBalance));
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(empId, casualTypeId, incidentDate.getYear()))
                .thenReturn(Optional.of(casualBalance));

        PenaltyCancelResultResponse result = service.cancelBulk(managerEmail, List.of(p.getId()), "waived");

        assertEquals(List.of(p.getId()), result.getSucceededIds());
        assertEquals(new BigDecimal("2"), sickBalance.getUsedDays(), "3 - 1 (exactly what was recorded as deducted)");
        assertEquals(new BigDecimal("1.5"), casualBalance.getUsedDays(), "2 - 0.5");
        verify(notificationService).send(eq(empId), eq("ATTENDANCE_PENALTY_CANCELLED"), any(), any(), any());
        // Gap-038: the audit trail must record exactly which leave types/amounts were restored,
        // not just the before/after status.
        org.mockito.ArgumentCaptor<String> afterCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(auditService).log(eq(managerId), eq("ATTENDANCE_PENALTY_CANCELLED"), eq(p.getId()), any(), afterCaptor.capture());
        assertTrue(afterCaptor.getValue().contains("\"leaveRestored\""));
        assertTrue(afterCaptor.getValue().contains("\"SICK\":1"));
        assertTrue(afterCaptor.getValue().contains("\"CASUAL\":0.5"));
    }

    @Test
    void cancelOne_lossOfPayPenalty_neverTouchesLeaveBalance() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW); // no leaveBreakdown
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));

        service.cancelBulk(managerEmail, List.of(p.getId()), "waived");

        verifyNoInteractions(leaveBalanceRepository);
    }

    @Test
    void cancelOne_neverRestoresBelowZero_defensiveFloor() {
        AttendancePenalty p = paidLeavePenalty(AttendancePenaltyStatus.PENDING_REVIEW);
        p.setLeaveBreakdown("{\"SICK\":5}");
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        UUID sickTypeId = UUID.randomUUID();
        when(leaveTypeRepository.findByCode("SICK")).thenReturn(Optional.of(LeaveType.builder().id(sickTypeId).code("SICK").build()));
        com.nforce.onehr.entity.LeaveBalance sickBalance = com.nforce.onehr.entity.LeaveBalance.builder()
                .employeeUserId(empId).year(incidentDate.getYear()).totalDays(new BigDecimal("10")).usedDays(new BigDecimal("2")).build();
        when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(empId, sickTypeId, incidentDate.getYear()))
                .thenReturn(Optional.of(sickBalance));

        service.cancelBulk(managerEmail, List.of(p.getId()), "waived");

        assertEquals(BigDecimal.ZERO, sickBalance.getUsedDays());
    }

    // ── Section 16/Gap-033/034: automatic reversal triggered per-penalty by the shared ────────
    // ── re-evaluation engine (ExceptionService#reevaluateAndReverseIfInvalid) ────────────────

    @Test
    void reverseIfActive_pendingReviewPenalty_reversesIt() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));

        service.reverseIfActive(p.getId(), managerId, "Attendance corrected via approved regularization", "ATTENDANCE_PENALTY_REVERSED");

        assertEquals(AttendancePenaltyStatus.REVERSED, p.getStatus());
        verify(attendancePenaltyRepository).transitionStatus(eq(p.getId()), eq(AttendancePenaltyStatus.REVERSED), eq(managerId), any(),
                eq("Attendance corrected via approved regularization"), any());
        // Gap-038: the audit afterState is now a JSON snapshot (status + reason + any leave/LOP
        // restoration detail), not the bare status string.
        org.mockito.ArgumentCaptor<String> afterCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(auditService).log(eq(managerId), eq("ATTENDANCE_PENALTY_REVERSED"), eq(p.getId()),
                eq("{\"status\":\"PENDING_REVIEW\"}"), afterCaptor.capture()); // jsonb column: JSON, never a bare string
        assertTrue(afterCaptor.getValue().contains("\"status\":\"REVERSED\""));
        assertTrue(afterCaptor.getValue().contains("Attendance corrected via approved regularization"));
    }

    @Test
    void reverseIfActive_alreadyTerminalPenalty_isANoOp() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.CANCELLED);
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));

        service.reverseIfActive(p.getId(), managerId, "reason", "ATTENDANCE_PENALTY_REVERSED");

        assertEquals(AttendancePenaltyStatus.CANCELLED, p.getStatus(), "already-terminal penalty is left untouched");
        verifyNoInteractions(auditService);
    }

    @Test
    void reverseIfActive_penaltyNotFound_isANoOp() {
        UUID missingId = UUID.randomUUID();
        when(attendancePenaltyRepository.findById(missingId)).thenReturn(Optional.empty());

        service.reverseIfActive(missingId, managerId, "reason", "ATTENDANCE_PENALTY_REVERSED");

        verifyNoInteractions(auditService);
    }

    // ── Concurrency: a lost race must skip all side effects, not partially apply them ────────

    @Test
    void cancelOne_concurrentTransitionAlreadyApplied_skipsLeaveBalanceRestorationAndNotification() {
        AttendancePenalty p = paidLeavePenalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        // Simulate another concurrent call having already transitioned this exact penalty —
        // the conditional UPDATE's WHERE clause no longer matches, so it affects zero rows.
        when(attendancePenaltyRepository.transitionStatus(eq(p.getId()), any(), any(), any(), any(), any())).thenReturn(0);

        PenaltyCancelResultResponse result = service.cancelBulk(managerEmail, List.of(p.getId()), "waived");

        assertEquals(List.of(p.getId()), result.getSucceededIds(),
                "losing the race is not an error from the caller's point of view — the penalty is already reversed");
        verifyNoInteractions(leaveBalanceRepository);
        verifyNoInteractions(notificationService);
        verifyNoInteractions(auditService);
    }

    @Test
    void reverseIfActive_concurrentTransitionAlreadyApplied_skipsSideEffectsSilently() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        // Simulate another concurrent call (a manual cancel, or another reversal) having already
        // transitioned this exact penalty — the conditional UPDATE's WHERE clause no longer
        // matches, so it affects zero rows.
        when(attendancePenaltyRepository.transitionStatus(eq(p.getId()), any(), any(), any(), any(), any())).thenReturn(0);

        service.reverseIfActive(p.getId(), managerId, "reason", "ATTENDANCE_PENALTY_REVERSED");

        assertEquals(AttendancePenaltyStatus.PENDING_REVIEW, p.getStatus(), "lost the race — left exactly as the winning call set it");
        verifyNoInteractions(auditService);
    }

    // ── Permission migration (V234): org-wide list = attendance:VIEW:ALL, org-wide cancel =
    //    attendance:EDIT:ALL (both seeded to exactly HR_ADMIN + SUPER_ADMIN). ──

    private void actorWithRole(String roleCode) {
        User user = User.builder().roles(java.util.Set.of(Role.builder().code(roleCode).build())).build();
        when(employeeRepository.findByUser_Email(managerEmail))
                .thenReturn(Optional.of(Employee.builder().userId(managerId).fullName("Actor").user(user).build()));
    }

    private AttendancePenalty outsideTeamPenalty() {
        AttendancePenalty p = AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(otherEmpId)
                .incidentDate(incidentDate).discrepancyType("LATE_ARRIVAL").status(AttendancePenaltyStatus.PENDING_REVIEW)
                .evaluatedAt(LocalDateTime.now()).penalizedOn(LocalDateTime.now()).build();
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        lenient().when(userRepository.findAttendancePolicySubjectIds()).thenReturn(java.util.Set.of(otherEmpId));
        return p;
    }

    @Test
    void cancelBulk_orgWide_forHrAdminSuperAdminAndCustomEditAll_teamOnlyForManagerAndCustomEditTeam() {
        for (String role : List.of("HR_ADMIN", "SUPER_ADMIN", "CUSTOM_PENALTY_ADMIN")) {
            actorWithRole(role);
            AttendancePenalty p = outsideTeamPenalty();
            assertEquals(List.of(p.getId()), service.cancelBulk(managerEmail, List.of(p.getId()), "waived").getSucceededIds(), role);
        }
        // CUSTOM_PENALTY_VIEWER sees org-wide (VIEW:ALL) but may only cancel for direct reports (EDIT:TEAM).
        for (String role : List.of("MANAGER", "CUSTOM_PENALTY_VIEWER")) {
            actorWithRole(role);
            AttendancePenalty p = outsideTeamPenalty();
            assertTrue(service.cancelBulk(managerEmail, List.of(p.getId()), "waived").getSucceededIds().isEmpty(), role);
        }
    }

    @Test
    void list_orgWide_forCustomViewAll_directReportsOnlyForManager() {
        when(userRepository.findAttendancePolicySubjectIds()).thenReturn(java.util.Set.of(otherEmpId));
        when(employeeRepository.findAllByIdWithScheduleDetails(List.of(otherEmpId)))
                .thenReturn(List.of(Employee.builder().userId(otherEmpId).fullName("Other").employeeCode("NF-2").build()));
        when(attendancePenaltyRepository.findAll((org.springframework.data.jpa.domain.Specification<AttendancePenalty>) any()))
                .thenReturn(List.of(AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(otherEmpId)
                        .incidentDate(incidentDate).discrepancyType("LATE_ARRIVAL").status(AttendancePenaltyStatus.PENDING_REVIEW)
                        .evaluatedAt(LocalDateTime.now()).penalizedOn(LocalDateTime.now()).build()));

        actorWithRole("CUSTOM_PENALTY_VIEWER");
        assertEquals(1, service.list(managerEmail, from, to, AttendancePenaltyStatus.PENDING_REVIEW, null, null, null, null).size());

        actorWithRole("MANAGER");
        service.list(managerEmail, from, to, AttendancePenaltyStatus.PENDING_REVIEW, null, null, null, null);
        verify(managerHistoryRepository).findCurrentDirectReportIds(managerId);
    }

    // ── HR Revert: reinstate / waive ─────────────────────────────────────────────────────────────

    @Test
    void reinstateForRevert_putsACancelledPenaltyBackInForce_reapplyingTheDeductionInTheSameLeaveOrder() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.CANCELLED);
        p.setDeductionMethod("PAID_LEAVE");
        p.setDeductionDays(new java.math.BigDecimal("1"));
        p.setLeaveBreakdown("{\"SL\":0.5,\"CL\":0.5}");
        p.setCancelledBy(managerId);
        p.setCancellationReason("Waived");
        when(attendancePenaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));

        service.reinstateForRevert(p.getId(), java.util.Set.of(AttendancePenaltyStatus.CANCELLED), managerId, "Cancelled by mistake");

        assertEquals(AttendancePenaltyStatus.PENDING_REVIEW, p.getStatus());
        org.junit.jupiter.api.Assertions.assertNull(p.getCancelledBy());
        org.junit.jupiter.api.Assertions.assertNull(p.getCancellationReason());
        verify(penaltyDeductionService).apply(p, "PAID_LEAVE", "SL,CL");
        verify(attendancePenaltyRepository).save(p);
        verify(auditService).log(eq(managerId), eq("ATTENDANCE_PENALTY_REINSTATED"), eq(p.getId()), any(), any());
        verify(notificationService).send(eq(empId), eq("ATTENDANCE_PENALTY_REINSTATED"), any(), any(), any());
    }

    @Test
    void reinstateForRevert_refusesAPenaltyNotInAnAllowedStatus() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () ->
                service.reinstateForRevert(p.getId(), java.util.Set.of(AttendancePenaltyStatus.CANCELLED), managerId, "x"));
        verify(penaltyDeductionService, org.mockito.Mockito.never()).apply(any(), any(), any());
    }

    // ── Partly-on-leave day: reduce a penalty in force ───────────────────────────────────────────

    @Test
    void reduceIfActive_cutsThePenaltyDown_inPlace_redeductingFromTheSameLeaveTypes() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        p.setDiscrepancyType("NO_ATTENDANCE");
        p.setDeductionMethod("PAID_LEAVE");
        p.setDeductionDays(new java.math.BigDecimal("1.00"));
        p.setLeaveDeductionDays(new java.math.BigDecimal("1.00"));
        p.setLopDays(java.math.BigDecimal.ZERO);
        p.setLeaveBreakdown("{\"CL\":1}");
        when(attendancePenaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));

        service.reduceIfActive(p.getId(), new java.math.BigDecimal("0.50"), managerId, "Leave approved for 3 Aug 2026");

        assertEquals(AttendancePenaltyStatus.PENDING_REVIEW, p.getStatus());
        assertEquals(new java.math.BigDecimal("0.50"), p.getDeductionDays());
        verify(penaltyDeductionService).apply(p, "PAID_LEAVE", "CL");
        verify(attendancePenaltyRepository).save(p);
        verify(attendancePenaltyRepository, org.mockito.Mockito.never()).transitionStatus(any(), any(), any(), any(), any(), any());
        verify(auditService).log(eq(managerId), eq("ATTENDANCE_PENALTY_REDUCED"), eq(p.getId()), any(), any());
        verify(notificationService).send(eq(empId), eq("ATTENDANCE_PENALTY_REDUCED"), any(), any(), any());
    }

    @Test
    void reduceIfActive_neverRaisesOrTouchesAPenalty_atOrBelowTheNewAmount_orNotInForce() {
        AttendancePenalty half = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        half.setDeductionDays(new java.math.BigDecimal("0.50"));
        when(attendancePenaltyRepository.findLockedById(half.getId())).thenReturn(Optional.of(half));
        service.reduceIfActive(half.getId(), new java.math.BigDecimal("0.50"), managerId, "x");
        service.reduceIfActive(half.getId(), java.math.BigDecimal.ONE, managerId, "x");

        AttendancePenalty reversed = penalty(AttendancePenaltyStatus.REVERSED);
        reversed.setDeductionDays(java.math.BigDecimal.ONE);
        when(attendancePenaltyRepository.findLockedById(reversed.getId())).thenReturn(Optional.of(reversed));
        service.reduceIfActive(reversed.getId(), new java.math.BigDecimal("0.50"), managerId, "x");

        assertEquals(new java.math.BigDecimal("0.50"), half.getDeductionDays());
        assertEquals(java.math.BigDecimal.ONE, reversed.getDeductionDays());
        verify(penaltyDeductionService, org.mockito.Mockito.never()).apply(any(), any(), any());
        verify(attendancePenaltyRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void reduceIfActive_toZero_reversesThePenalty() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        p.setDeductionDays(java.math.BigDecimal.ONE);
        when(attendancePenaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));

        service.reduceIfActive(p.getId(), java.math.BigDecimal.ZERO, managerId, "x");

        assertEquals(AttendancePenaltyStatus.REVERSED, p.getStatus());
        verify(penaltyDeductionService, org.mockito.Mockito.never()).apply(any(), any(), any());
    }

    // ── Leave cancelled: put back what leave reduced or reversed ─────────────────────────────────

    private AttendancePenalty noAttendance(String status, String days, String beforeLeave) {
        AttendancePenalty p = penalty(status);
        p.setDiscrepancyType("NO_ATTENDANCE");
        p.setDeductionMethod("PAID_LEAVE");
        p.setDeductionDays(new java.math.BigDecimal(days));
        p.setDeductionDaysBeforeLeave(beforeLeave == null ? null : new java.math.BigDecimal(beforeLeave));
        p.setLeaveBreakdown("{\"CL\":" + days + "}");
        return p;
    }

    @Test
    void reduceIfActive_remembersTheAmountBeforeLeave_onlyTheFirstTime() {
        AttendancePenalty p = noAttendance(AttendancePenaltyStatus.PENDING_REVIEW, "1.00", null);
        when(attendancePenaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));

        service.reduceIfActive(p.getId(), new java.math.BigDecimal("0.50"), managerId, "Leave approved for 3 Aug 2026");
        assertEquals(new java.math.BigDecimal("1.00"), p.getDeductionDaysBeforeLeave());

        service.reduceIfActive(p.getId(), new java.math.BigDecimal("0.25"), managerId, "Leave approved for 3 Aug 2026");
        assertEquals(new java.math.BigDecimal("1.00"), p.getDeductionDaysBeforeLeave(), "still the original amount");
    }

    @Test
    void reverseForLeave_remembersTheAmount_butAnyOtherReversalForgetsIt() {
        AttendancePenalty byLeave = noAttendance(AttendancePenaltyStatus.PENDING_REVIEW, "1.00", null);
        when(attendancePenaltyRepository.findById(byLeave.getId())).thenReturn(Optional.of(byLeave));
        service.reverseForLeave(byLeave.getId(), managerId, "Leave approved for 3 Aug 2026");
        assertEquals(AttendancePenaltyStatus.REVERSED, byLeave.getStatus());
        assertEquals(new java.math.BigDecimal("1.00"), byLeave.getDeductionDaysBeforeLeave());

        // Reduced by a half-day leave earlier, then reversed by a regularization: leave no longer explains it.
        AttendancePenalty byRegularization = noAttendance(AttendancePenaltyStatus.PENDING_REVIEW, "0.50", "1.00");
        when(attendancePenaltyRepository.findById(byRegularization.getId())).thenReturn(Optional.of(byRegularization));
        service.reverseIfActive(byRegularization.getId(), managerId, "Attendance corrected via approved regularization", "ATTENDANCE_PENALTY_REVERSED");
        org.junit.jupiter.api.Assertions.assertNull(byRegularization.getDeductionDaysBeforeLeave());
    }

    @Test
    void restoreAfterLeave_raisesAReducedPenaltyBack_andForgetsTheLeave() {
        AttendancePenalty p = noAttendance(AttendancePenaltyStatus.PENDING_REVIEW, "0.50", "1.00");
        when(attendancePenaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));

        service.restoreAfterLeave(p.getId(), new java.math.BigDecimal("1.00"), managerId, "Leave cancelled for 3 Aug 2026");

        assertEquals(AttendancePenaltyStatus.PENDING_REVIEW, p.getStatus());
        assertEquals(new java.math.BigDecimal("1.00"), p.getDeductionDays());
        org.junit.jupiter.api.Assertions.assertNull(p.getDeductionDaysBeforeLeave());
        verify(penaltyDeductionService).apply(p, "PAID_LEAVE", "CL");
        verify(attendancePenaltyRepository).save(p);
        verify(auditService).log(eq(managerId), eq("ATTENDANCE_PENALTY_RESTORED"), eq(p.getId()), any(), any());
        verify(notificationService).send(eq(empId), eq("ATTENDANCE_PENALTY_RESTORED"), any(), any(), any());
    }

    @Test
    void restoreAfterLeave_putsAReversedPenaltyBackInForce_neverAboveItsOriginalAmount() {
        AttendancePenalty p = noAttendance(AttendancePenaltyStatus.REVERSED, "1.00", "1.00");
        p.setCancelledBy(managerId);
        p.setCancellationReason("Leave approved for 3 Aug 2026");
        when(attendancePenaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));

        // The policy now charges 2 days for No Attendance; the penalty only ever goes back to what it was.
        service.restoreAfterLeave(p.getId(), new java.math.BigDecimal("2.00"), managerId, "Leave cancelled for 3 Aug 2026");

        assertEquals(AttendancePenaltyStatus.PENDING_REVIEW, p.getStatus());
        assertEquals(new java.math.BigDecimal("1.00"), p.getDeductionDays());
        org.junit.jupiter.api.Assertions.assertNull(p.getCancelledBy());
        org.junit.jupiter.api.Assertions.assertNull(p.getCancellationReason());
        verify(penaltyDeductionService).apply(p, "PAID_LEAVE", "CL");
    }

    @Test
    void restoreAfterLeave_partlyBack_whileOtherLeaveStillCoversTheDay_keepsTheCeiling() {
        // Both halves were on leave (reversed); the afternoon half is cancelled: half the day is charged again.
        AttendancePenalty p = noAttendance(AttendancePenaltyStatus.REVERSED, "1.00", "1.00");
        when(attendancePenaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));

        service.restoreAfterLeave(p.getId(), new java.math.BigDecimal("0.50"), managerId, "Leave cancelled for 3 Aug 2026");

        assertEquals(new java.math.BigDecimal("0.50"), p.getDeductionDays());
        assertEquals(new java.math.BigDecimal("1.00"), p.getDeductionDaysBeforeLeave());
    }

    @Test
    void restoreAfterLeave_leavesAloneWhatLeaveDidNotChange_orAManagerCancelled() {
        AttendancePenalty untouched = noAttendance(AttendancePenaltyStatus.REVERSED, "1.00", null);
        when(attendancePenaltyRepository.findLockedById(untouched.getId())).thenReturn(Optional.of(untouched));
        service.restoreAfterLeave(untouched.getId(), java.math.BigDecimal.ONE, managerId, "x");

        AttendancePenalty cancelled = noAttendance(AttendancePenaltyStatus.CANCELLED, "1.00", "1.00");
        when(attendancePenaltyRepository.findLockedById(cancelled.getId())).thenReturn(Optional.of(cancelled));
        service.restoreAfterLeave(cancelled.getId(), java.math.BigDecimal.ONE, managerId, "x");

        assertEquals(AttendancePenaltyStatus.REVERSED, untouched.getStatus());
        assertEquals(AttendancePenaltyStatus.CANCELLED, cancelled.getStatus());
        verify(penaltyDeductionService, org.mockito.Mockito.never()).apply(any(), any(), any());
        verify(attendancePenaltyRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void waiveForRevert_reversesAPenaltyInForce_andRefusesOneAlreadyWaived() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findLockedById(p.getId())).thenReturn(Optional.of(p));
        service.waiveForRevert(p.getId(), managerId, "Applied in error");
        assertEquals(AttendancePenaltyStatus.REVERSED, p.getStatus());
        verify(auditService).log(eq(managerId), eq("ATTENDANCE_PENALTY_REVERSED"), eq(p.getId()), any(), any());

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> service.waiveForRevert(p.getId(), managerId, "again"));
    }

    @Test
    void cancelBulk_journalsTheCancellation_forHrRevert() {
        AttendancePenalty p = penalty(AttendancePenaltyStatus.PENDING_REVIEW);
        when(attendancePenaltyRepository.findById(p.getId())).thenReturn(Optional.of(p));
        service.cancelBulk(managerEmail, List.of(p.getId()), "policy waived");
        verify(revertJournal).record(any());
    }
}
