package com.nforce.onehr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.dto.attendance.WorkingDaySchedule;
import com.nforce.onehr.dto.payroll.OverrideLopRequest;
import com.nforce.onehr.dto.payroll.PayrollLopCalculationResponse;
import com.nforce.onehr.dto.payroll.RecomputeLopRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Pure Mockito unit tests — same approach as other payroll service tests this epic. */
@ExtendWith(MockitoExtension.class)
class PayrollLopCalculationServiceTest {

    @Mock private PayrollLopCalculationRepository payrollLopCalculationRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private PayGroupRepository payGroupRepository;
    @Mock private AttendanceRepository attendanceRepository;
    @Mock private AttendancePenaltyRepository attendancePenaltyRepository;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private WorkingDayService workingDayService;
    @Mock private LeaveBalanceAvailabilityService leaveBalanceAvailabilityService;
    @Mock private PayrollRunReviewItemRepository payrollRunReviewItemRepository;
    @Mock private LeaveDebtService leaveDebtService;
    @Mock private PayslipRepository payslipRepository;
    @Mock private ArrearsService arrearsService;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;

    private ObjectMapper objectMapper;
    private PayrollLopCalculationService service;

    private final UUID actorId = UUID.randomUUID();
    private final String actorEmail = "hr.admin@test.com";
    private final UUID employeeId = UUID.randomUUID();
    private final UUID payGroupId = UUID.randomUUID();

    // Same-month 28-day cycle (1st-28th), referenceDate well inside it — simplest possible window.
    private final LocalDate referenceDate = LocalDate.of(2026, 6, 15);
    private final LocalDate cycleStart = LocalDate.of(2026, 6, 1);
    private final LocalDate cycleEnd = LocalDate.of(2026, 6, 28);

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        service = new PayrollLopCalculationService(payrollLopCalculationRepository, employeeRepository,
                payGroupRepository, attendanceRepository, attendancePenaltyRepository, leaveRequestRepository,
                workingDayService, leaveBalanceAvailabilityService, payrollRunReviewItemRepository,
                leaveDebtService, payslipRepository, arrearsService, userRepository, objectMapper, auditService, auditSnapshot);

        // Arrears trigger 1 default: this cycle isn't part of any already-closed (APPROVED/
        // DISBURSED) run — individual override tests that care about the trigger override this.
        lenient().when(payslipRepository.findVisibleForEmployeeBetween(any(), any(), any(), any())).thenReturn(List.of());
        // V365: no leave debts marked loss of pay unless a test says so.
        lenient().when(leaveDebtService.lopDays(any(), any(), any())).thenReturn(java.math.BigDecimal.ZERO);

        User actor = User.builder().id(actorId).email(actorEmail).build();
        lenient().when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(actor));
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");

        Employee employee = Employee.builder().userId(employeeId).build();
        lenient().when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee));

        PayGroup payGroup = PayGroup.builder().id(payGroupId).cycleStartDay(1).cycleEndDay(28).build();
        lenient().when(payGroupRepository.findById(payGroupId)).thenReturn(Optional.of(payGroup));

        // Defaults for a "nothing happened" cycle — individual tests override what they need.
        lenient().when(workingDayService.computeExpectedWorkingDays(any(), eq(cycleStart), eq(cycleEnd)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of()).build());
        lenient().when(attendancePenaltyRepository.findByEmployeeUserIdAndIncidentDateBetweenAndStatus(
                eq(employeeId), eq(cycleStart), eq(cycleEnd), eq(AttendancePenaltyStatus.PENDING_REVIEW)))
                .thenReturn(List.of());
        lenient().when(leaveRequestRepository.findActiveInRange(any(), any(), any(), any())).thenReturn(List.of());
        lenient().when(leaveBalanceAvailabilityService.availablePaidDays(eq(employeeId), any(Integer.class))).thenReturn(BigDecimal.ZERO);
        lenient().when(payrollRunReviewItemRepository.findRejectedLeaveRequestIds(any(), any())).thenReturn(Set.of());
        lenient().when(payrollRunReviewItemRepository.findByPayrollRunIdAndEmployeeId(any(), any())).thenReturn(List.of());
        lenient().when(payrollLopCalculationRepository.save(any(PayrollLopCalculation.class))).thenAnswer(inv -> {
            PayrollLopCalculation c = inv.getArgument(0);
            if (c.getId() == null) c.setId(UUID.randomUUID());
            return c;
        });
    }

    private LeaveType leaveType(String classification) {
        return LeaveType.builder().id(UUID.randomUUID()).code(classification).classification(classification).build();
    }

    private PayrollRunReviewItem noAttendance(LocalDate date, String decision) {
        return PayrollRunReviewItem.builder().id(UUID.randomUUID()).employeeId(employeeId)
                .stepType(PayrollRunReviewStepType.NO_ATTENDANCE).itemDate(date).decision(decision).build();
    }

    private RecomputeLopRequest recomputeReq() {
        RecomputeLopRequest req = new RecomputeLopRequest();
        req.setEmployeeId(employeeId);
        req.setPayGroupId(payGroupId);
        req.setReferenceDate(referenceDate);
        return req;
    }

    @Test
    void recompute_noInputData_computesZero() {
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());

        PayrollLopCalculationResponse resp = service.recompute(recomputeReq(), actorEmail);

        assertEquals(cycleStart, resp.getCycleStart());
        assertEquals(cycleEnd, resp.getCycleEnd());
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getComputedLopDays()));
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getEffectiveLopDays()));
        assertTrue(resp.getNeedsManualReviewDates().isEmpty());
        verify(auditService).log(eq(actorId), eq("PAYROLL_LOP_COMPUTED"), any(), isNull(), any());
    }

    @Test
    void recompute_unpaidLeave_countsFully() {
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());
        LeaveRequest request = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(leaveType("UNPAID")).startDate(cycleStart).endDate(cycleStart).totalDays(new BigDecimal("2"))
                .status("APPROVED").build();
        when(leaveRequestRepository.findActiveInRange(employeeId, List.of("APPROVED"), cycleStart, cycleEnd))
                .thenReturn(List.of(request));

        PayrollLopCalculationResponse resp = service.recompute(recomputeReq(), actorEmail);

        assertEquals(0, new BigDecimal("2").compareTo(resp.getUnpaidLeaveDays()));
        assertEquals(0, new BigDecimal("2").compareTo(resp.getComputedLopDays()));
    }

    @Test
    void recompute_rejectedLeaveReviewItem_excludedFromSum() {
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());
        UUID requestId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        LeaveRequest request = LeaveRequest.builder().id(requestId).employeeUserId(employeeId)
                .leaveType(leaveType("UNPAID")).startDate(cycleStart).endDate(cycleStart).totalDays(new BigDecimal("2"))
                .status("APPROVED").build();
        when(leaveRequestRepository.findActiveInRange(employeeId, List.of("APPROVED"), cycleStart, cycleEnd))
                .thenReturn(List.of(request));
        when(payrollRunReviewItemRepository.findRejectedLeaveRequestIds(runId, employeeId)).thenReturn(Set.of(requestId));

        RecomputeLopRequest req = recomputeReq();
        req.setRunId(runId);
        PayrollLopCalculationResponse resp = service.recompute(req, actorEmail);

        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getUnpaidLeaveDays()));
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getComputedLopDays()));
    }

    @Test
    void recompute_markLopNoAttendanceDecision_addsExtraDay() {
        LocalDate missingDate = LocalDate.of(2026, 6, 5);
        UUID runId = UUID.randomUUID();
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());
        when(workingDayService.computeExpectedWorkingDays(any(), eq(cycleStart), eq(cycleEnd)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of(missingDate)).build());
        when(attendanceRepository.findByEmployeeUserIdAndWorkDateBetweenOrderByWorkDateDesc(employeeId, cycleStart, cycleEnd)).thenReturn(List.of());
        when(leaveBalanceAvailabilityService.availablePaidDays(employeeId, 2026)).thenReturn(new BigDecimal("5"));
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndEmployeeId(runId, employeeId)).thenReturn(List.of(noAttendance(missingDate, NoAttendanceReviewDecision.MARK_LOP)));

        RecomputeLopRequest req = recomputeReq();
        req.setRunId(runId);
        PayrollLopCalculationResponse resp = service.recompute(req, actorEmail);

        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getAutoLopNoAttendanceDays()));
        assertEquals(0, new BigDecimal("1").compareTo(resp.getComputedLopDays()));
        assertEquals(List.of(missingDate), resp.getNeedsManualReviewDates());
    }

    @Test
    void recompute_penaltyLopDays_countsFully() {
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());
        AttendancePenalty penalty = AttendancePenalty.builder()
                .employeeUserId(employeeId).incidentDate(LocalDate.of(2026, 6, 10))
                .status(AttendancePenaltyStatus.PENDING_REVIEW).lopDays(new BigDecimal("0.50")).build();
        when(attendancePenaltyRepository.findByEmployeeUserIdAndIncidentDateBetweenAndStatus(
                employeeId, cycleStart, cycleEnd, AttendancePenaltyStatus.PENDING_REVIEW))
                .thenReturn(List.of(penalty));

        PayrollLopCalculationResponse resp = service.recompute(recomputeReq(), actorEmail);

        assertEquals(0, new BigDecimal("0.50").compareTo(resp.getPenaltyLopDays()));
        assertEquals(0, new BigDecimal("0.50").compareTo(resp.getComputedLopDays()));
    }

    @Test
    void recompute_noAttendanceWithZeroPaidBalance_autoCountsAsLop() {
        LocalDate missingDate = LocalDate.of(2026, 6, 5);
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());
        when(workingDayService.computeExpectedWorkingDays(any(), eq(cycleStart), eq(cycleEnd)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of(missingDate)).build());
        when(attendanceRepository.findByEmployeeUserIdAndWorkDateBetweenOrderByWorkDateDesc(employeeId, cycleStart, cycleEnd)).thenReturn(List.of());
        when(leaveBalanceAvailabilityService.availablePaidDays(employeeId, 2026)).thenReturn(BigDecimal.ZERO);

        PayrollLopCalculationResponse resp = service.recompute(recomputeReq(), actorEmail);

        assertEquals(0, new BigDecimal("1").compareTo(resp.getAutoLopNoAttendanceDays()));
        assertEquals(0, new BigDecimal("1").compareTo(resp.getComputedLopDays()));
        assertTrue(resp.getNeedsManualReviewDates().isEmpty());
    }

    @Test
    void recompute_noAttendanceWithAvailablePaidBalance_goesToManualReview_notCounted() {
        LocalDate missingDate = LocalDate.of(2026, 6, 5);
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());
        when(workingDayService.computeExpectedWorkingDays(any(), eq(cycleStart), eq(cycleEnd)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of(missingDate)).build());
        when(attendanceRepository.findByEmployeeUserIdAndWorkDateBetweenOrderByWorkDateDesc(employeeId, cycleStart, cycleEnd)).thenReturn(List.of());
        when(leaveBalanceAvailabilityService.availablePaidDays(employeeId, 2026)).thenReturn(new BigDecimal("5"));

        PayrollLopCalculationResponse resp = service.recompute(recomputeReq(), actorEmail);

        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getAutoLopNoAttendanceDays()));
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getComputedLopDays()));
        assertEquals(List.of(missingDate), resp.getNeedsManualReviewDates());
    }

    @Test
    void recompute_attendedDate_excludedFromNoAttendanceCount() {
        LocalDate attendedDate = LocalDate.of(2026, 6, 5);
        LocalDate missingDate = LocalDate.of(2026, 6, 6);
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());
        when(workingDayService.computeExpectedWorkingDays(any(), eq(cycleStart), eq(cycleEnd)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of(attendedDate, missingDate)).build());
        Attendance attendance = Attendance.builder().employeeUserId(employeeId).workDate(attendedDate).build();
        when(attendanceRepository.findByEmployeeUserIdAndWorkDateBetweenOrderByWorkDateDesc(employeeId, cycleStart, cycleEnd))
                .thenReturn(List.of(attendance));
        when(leaveBalanceAvailabilityService.availablePaidDays(employeeId, 2026)).thenReturn(new BigDecimal("5"));

        PayrollLopCalculationResponse resp = service.recompute(recomputeReq(), actorEmail);

        assertEquals(List.of(missingDate), resp.getNeedsManualReviewDates());
    }

    @Test
    void recompute_penalizedDate_excludedFromNoAttendanceCount() {
        LocalDate penalizedDate = LocalDate.of(2026, 6, 5);
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());
        when(workingDayService.computeExpectedWorkingDays(any(), eq(cycleStart), eq(cycleEnd)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of(penalizedDate)).build());
        AttendancePenalty penalty = AttendancePenalty.builder()
                .employeeUserId(employeeId).incidentDate(penalizedDate)
                .status(AttendancePenaltyStatus.PENDING_REVIEW).lopDays(new BigDecimal("1")).build();
        when(attendancePenaltyRepository.findByEmployeeUserIdAndIncidentDateBetweenAndStatus(
                employeeId, cycleStart, cycleEnd, AttendancePenaltyStatus.PENDING_REVIEW))
                .thenReturn(List.of(penalty));

        PayrollLopCalculationResponse resp = service.recompute(recomputeReq(), actorEmail);

        // Only counted once (via penaltyLopDays), not double-counted as a separate no-attendance day.
        assertEquals(0, new BigDecimal("1").compareTo(resp.getComputedLopDays()));
    }

    @Test
    void recompute_existingRow_updatesComputedFields_preservesOverride() {
        PayrollLopCalculation existing = PayrollLopCalculation.builder()
                .id(UUID.randomUUID()).employeeId(employeeId).cycleStart(cycleStart).cycleEnd(cycleEnd)
                .unpaidLeaveDays(BigDecimal.ZERO).penaltyLopDays(BigDecimal.ZERO).autoLopNoAttendanceDays(BigDecimal.ZERO)
                .computedLopDays(BigDecimal.ZERO).needsManualReviewDates("[]").computedAt(LocalDateTime.now().minusDays(1))
                .overrideLopDays(new BigDecimal("3")).overrideReason("earlier manual fix")
                .overriddenBy(UUID.randomUUID()).overriddenAt(LocalDateTime.now().minusDays(1))
                .build();
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.of(existing));
        LeaveRequest request = LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId)
                .leaveType(leaveType("UNPAID")).startDate(cycleStart).endDate(cycleStart).totalDays(new BigDecimal("1"))
                .status("APPROVED").build();
        when(leaveRequestRepository.findActiveInRange(employeeId, List.of("APPROVED"), cycleStart, cycleEnd))
                .thenReturn(List.of(request));

        PayrollLopCalculationResponse resp = service.recompute(recomputeReq(), actorEmail);

        assertEquals(0, new BigDecimal("1").compareTo(resp.getComputedLopDays()));
        assertEquals(0, new BigDecimal("3").compareTo(resp.getOverrideLopDays()));
        assertEquals(0, new BigDecimal("3").compareTo(resp.getEffectiveLopDays()));
        assertEquals("earlier manual fix", resp.getOverrideReason());
        verify(auditService).log(eq(actorId), eq("PAYROLL_LOP_COMPUTED"), any(), eq("{}"), any());
    }

    @Test
    void override_withoutExistingCalculation_throwsIllegalState() {
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());

        OverrideLopRequest req = new OverrideLopRequest();
        req.setEmployeeId(employeeId);
        req.setPayGroupId(payGroupId);
        req.setReferenceDate(referenceDate);
        req.setOverrideLopDays(new BigDecimal("2"));
        req.setOverrideReason("correction");

        assertThrows(IllegalStateException.class, () -> service.override(req, actorEmail));
    }

    @Test
    void override_setsFieldsAndAudits_neverTouchesComputedLopDays() {
        PayrollLopCalculation existing = PayrollLopCalculation.builder()
                .id(UUID.randomUUID()).employeeId(employeeId).cycleStart(cycleStart).cycleEnd(cycleEnd)
                .unpaidLeaveDays(BigDecimal.ZERO).penaltyLopDays(BigDecimal.ZERO).autoLopNoAttendanceDays(new BigDecimal("4"))
                .computedLopDays(new BigDecimal("4")).needsManualReviewDates("[]").computedAt(LocalDateTime.now())
                .build();
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.of(existing));

        OverrideLopRequest req = new OverrideLopRequest();
        req.setEmployeeId(employeeId);
        req.setPayGroupId(payGroupId);
        req.setReferenceDate(referenceDate);
        req.setOverrideLopDays(BigDecimal.ZERO);
        req.setOverrideReason("intern should not be charged — see investigation");

        PayrollLopCalculationResponse resp = service.override(req, actorEmail);

        assertEquals(0, new BigDecimal("4").compareTo(resp.getComputedLopDays())); // untouched
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getOverrideLopDays()));
        assertEquals(0, BigDecimal.ZERO.compareTo(resp.getEffectiveLopDays()));
        assertEquals("intern should not be charged — see investigation", resp.getOverrideReason());
        assertEquals(actorId, resp.getOverriddenBy());
        verify(auditService).log(eq(actorId), eq("PAYROLL_LOP_OVERRIDDEN"), eq(existing.getId()), any(), any());
    }

    @Test
    void get_unknownCombination_throwsNoSuchElement() {
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd))
                .thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> service.get(employeeId, payGroupId, referenceDate));
    }

    // ── Item 2: a No Attendance decision survives and counts once ──

    @Test
    void recompute_noBalanceLeft_keepsWhatHrDecidedAndDeductsOnlyTheOtherDates() {
        LocalDate excused = LocalDate.of(2026, 6, 5);
        LocalDate markedLop = LocalDate.of(2026, 6, 8);
        LocalDate undecided = LocalDate.of(2026, 6, 9);
        UUID runId = UUID.randomUUID();
        when(workingDayService.computeExpectedWorkingDays(any(), eq(cycleStart), eq(cycleEnd)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of(excused, markedLop, undecided)).build());
        when(payrollRunReviewItemRepository.findByPayrollRunIdAndEmployeeId(runId, employeeId)).thenReturn(List.of(
                noAttendance(excused, NoAttendanceReviewDecision.NO_ACTION), noAttendance(markedLop, NoAttendanceReviewDecision.MARK_LOP)));

        RecomputeLopRequest req = recomputeReq();
        req.setRunId(runId);
        PayrollLopCalculationService.RecomputeResult result = service.recomputeWithDetails(req, actorEmail);

        assertEquals(0, new BigDecimal("2").compareTo(result.response().getComputedLopDays()));
        assertEquals(Set.of(markedLop, undecided), result.lopByDate().keySet());
        assertEquals(List.of(excused, markedLop), result.response().getNeedsManualReviewDates());
    }

    // ── Item 12: unpaid leave over two cycles. Pay group from the 26th to the 25th: May cycle 26 May - 25 Jun 2026, next 26 Jun - 25 Jul ──

    private final LocalDate firstStart = LocalDate.of(2026, 5, 26);
    private final LocalDate firstEnd = LocalDate.of(2026, 6, 25);
    private final LocalDate secondStart = LocalDate.of(2026, 6, 26);
    private final LocalDate secondEnd = LocalDate.of(2026, 7, 25);

    /** Tue 23 Jun to Mon 29 Jun 2026: five working days, three before the cycle change and two after it. */
    private LeaveRequest leaveOverTwoCycles(String dayCounts) {
        return LeaveRequest.builder().id(UUID.randomUUID()).employeeUserId(employeeId).leaveType(leaveType("UNPAID"))
                .startDate(LocalDate.of(2026, 6, 23)).endDate(LocalDate.of(2026, 6, 29)).totalDays(new BigDecimal("5"))
                .dayCounts(dayCounts).status("APPROVED").build();
    }

    private static final String FIVE_DAYS = "{\"working\":{\"2026-06-23\":1,\"2026-06-24\":1,\"2026-06-25\":1,\"2026-06-26\":1,\"2026-06-29\":1},\"sandwiched\":{}}";

    private PayrollLopCalculationService.RecomputeResult charge(LeaveRequest leave, LocalDate start, LocalDate end) {
        lenient().when(payGroupRepository.findById(payGroupId)).thenReturn(Optional.of(
                PayGroup.builder().id(payGroupId).cycleStartDay(26).cycleEndDay(25).build()));
        lenient().when(workingDayService.computeExpectedWorkingDays(any(), eq(start), eq(end)))
                .thenReturn(WorkingDaySchedule.builder().employeeUserId(employeeId).workingDates(Set.of()).build());
        lenient().when(leaveRequestRepository.findActiveInRange(employeeId, List.of("APPROVED"), start, end)).thenReturn(List.of(leave));
        RecomputeLopRequest req = recomputeReq();
        req.setReferenceDate(start);
        return service.recomputeWithDetails(req, actorEmail);
    }

    private Payslip firstCyclePayslip(String lopDays, String details) {
        PayrollRun run = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(payGroupId).cycleStart(firstStart).cycleEnd(firstEnd)
                .status(PayrollRunStatus.LOCKED).build();
        Payslip slip = Payslip.builder().id(UUID.randomUUID()).payrollRun(run).employeeId(employeeId).cycleDays(31).employedDays(31)
                .lopDays(new BigDecimal(lopDays)).calculationDetails(details).build();
        when(payslipRepository.findVisibleForEmployeeBetween(eq(employeeId), eq(LocalDate.of(2026, 6, 23)), eq(firstEnd), any()))
                .thenReturn(List.of(slip));
        return slip;
    }

    private static void assertDays(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void unpaidLeaveOverTwoCycles_eachCycleDeductsOnlyItsOwnDays() {
        LeaveRequest leave = leaveOverTwoCycles(FIVE_DAYS);

        PayrollLopCalculationService.RecomputeResult first = charge(leave, firstStart, firstEnd);
        assertDays("3", first.response().getUnpaidLeaveDays());

        firstCyclePayslip("3", new PayslipCalculationDetails(List.of(), java.util.Map.of(),
                java.util.Map.of(leave.getId().toString(), new BigDecimal("3"))).toJson());
        PayrollLopCalculationService.RecomputeResult second = charge(leave, secondStart, secondEnd);
        assertDays("2", second.response().getUnpaidLeaveDays());
        assertEquals(Set.of(LocalDate.of(2026, 6, 26), LocalDate.of(2026, 6, 29)), second.lopByDate().keySet());
    }

    @Test
    void unpaidLeaveOverTwoCycles_chargedInFullByAnOldPayslip_isNotChargedAgain() {
        LeaveRequest leave = leaveOverTwoCycles(FIVE_DAYS);
        firstCyclePayslip("5", null); // the old rule deducted all five days here

        assertDays("0", charge(leave, secondStart, secondEnd).response().getUnpaidLeaveDays());
    }

    @Test
    void unpaidLeaveOverTwoCycles_oldPayslipDeductedOnlyFour_theFifthIsStillDue() {
        LeaveRequest leave = leaveOverTwoCycles(FIVE_DAYS);
        firstCyclePayslip("4", null); // HR had lowered the loss of pay to four days: 3 of its own + 1 ahead

        PayrollLopCalculationService.RecomputeResult second = charge(leave, secondStart, secondEnd);

        assertDays("1", second.response().getUnpaidLeaveDays());
        assertEquals(Set.of(LocalDate.of(2026, 6, 29)), second.lopByDate().keySet());
    }

    @Test
    void unpaidLeaveOverTwoCycles_approvedAfterTheFirstCycleWasLocked_secondCycleStillDeductsItsOwnDays() {
        LeaveRequest leave = leaveOverTwoCycles(FIVE_DAYS);
        firstCyclePayslip("0", null);

        assertDays("2", charge(leave, secondStart, secondEnd).response().getUnpaidLeaveDays());
    }

    @Test
    void unpaidLeave_halfDaysOnEitherSideOfTheCycleChange_stayInTheirOwnCycle() {
        LeaveRequest leave = leaveOverTwoCycles("{\"working\":{\"2026-06-25\":0.5,\"2026-06-26\":0.25},\"sandwiched\":{}}");
        leave.setStartDate(LocalDate.of(2026, 6, 25));
        leave.setEndDate(LocalDate.of(2026, 6, 26));
        leave.setTotalDays(new BigDecimal("0.75"));

        assertDays("0.5", charge(leave, firstStart, firstEnd).response().getUnpaidLeaveDays());
        assertDays("0.25", charge(leave, secondStart, secondEnd).response().getUnpaidLeaveDays());
    }

    @Test
    void unpaidLeave_daysAfterTheLastWorkingDay_areNotDeducted() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(
                Employee.builder().userId(employeeId).lastWorkingDay(LocalDate.of(2026, 6, 26)).build()));

        assertDays("1", charge(leaveOverTwoCycles(FIVE_DAYS), secondStart, secondEnd).response().getUnpaidLeaveDays());
    }

    // ── Items 5 and 12: correcting a locked cycle ──

    private OverrideLopRequest overrideTo(String days) {
        OverrideLopRequest req = new OverrideLopRequest();
        req.setEmployeeId(employeeId);
        req.setPayGroupId(payGroupId);
        req.setReferenceDate(referenceDate);
        req.setOverrideLopDays(new BigDecimal(days));
        req.setOverrideReason("correction");
        return req;
    }

    private Payslip lockedPayslipWithFourLopDays() {
        when(payrollLopCalculationRepository.findByEmployeeIdAndCycleStartAndCycleEnd(employeeId, cycleStart, cycleEnd)).thenReturn(Optional.of(
                PayrollLopCalculation.builder().id(UUID.randomUUID()).employeeId(employeeId).cycleStart(cycleStart).cycleEnd(cycleEnd)
                        .unpaidLeaveDays(BigDecimal.ZERO).penaltyLopDays(BigDecimal.ZERO).autoLopNoAttendanceDays(new BigDecimal("4"))
                        .computedLopDays(new BigDecimal("4")).needsManualReviewDates("[]").computedAt(LocalDateTime.now()).build()));
        Payslip slip = Payslip.builder().id(UUID.randomUUID()).employeeId(employeeId)
                .payrollRun(PayrollRun.builder().id(UUID.randomUUID()).payGroupId(payGroupId).cycleStart(cycleStart).cycleEnd(cycleEnd)
                        .status(PayrollRunStatus.LOCKED).build())
                .cycleDays(28).employedDays(28).lopDays(new BigDecimal("4")).grossPay(new BigDecimal("24000.00")).build();
        when(payslipRepository.findVisibleForEmployeeBetween(any(), any(), any(), any())).thenReturn(List.of(slip));
        return slip;
    }

    @Test
    void override_lockedCycle_raisesArrearsWithTheDaysGivenBack() {
        lockedPayslipWithFourLopDays();

        service.override(overrideTo("1"), actorEmail);

        // 24,000 / 28 days x 3 days
        verify(arrearsService).createPending(eq(employeeId), eq(payGroupId), eq(new BigDecimal("2571.43")), any(), eq(ArrearsSourceType.LOP_REVERSAL),
                eq(cycleStart), eq(cycleEnd), isNull(), eq(new BigDecimal("3")), eq(actorEmail));
    }

    @Test
    void override_lockedCycle_daysAlreadyGivenBackByAReversal_refused() {
        Payslip slip = lockedPayslipWithFourLopDays();
        when(arrearsService.lopDaysGivenBack(List.of(slip))).thenReturn(java.util.Map.of(slip.getId(), new BigDecimal("2")));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.override(overrideTo("1"), actorEmail));

        assertTrue(e.getMessage().startsWith("Only 2 loss of pay day(s) are left"), e.getMessage());
        verify(arrearsService, never()).createPending(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(payrollLopCalculationRepository, never()).save(any());
    }
}
