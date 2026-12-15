package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.LopReversalDtos.InitiateRequest;
import com.nforce.onehr.dto.payroll.LopReversalDtos.ReversalDetail;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** LOP reversal: amount maths, the days limit, the maker-checker rule and the audit trail. */
@ExtendWith(MockitoExtension.class)
class LopReversalServiceTest {

    // ---------------------------------------------------------------- pure rules

    @Test
    void perDay_isProratedEarningsOverPaidDays() {
        // 30-day cycle, 2 LOP days, prorated earnings 28,000 -> 1,000 a day
        assertEquals(new BigDecimal("1000.00"), LopReversalService.perDayAmount(
                new BigDecimal("28000.00"), new BigDecimal("360000"), 30, 30, new BigDecimal("2.00")));
    }

    @Test
    void perDay_fallsBackToCtcWhenEveryDayWasLop() {
        assertEquals(new BigDecimal("1000.00"), LopReversalService.perDayAmount(
                BigDecimal.ZERO, new BigDecimal("360000"), 30, 30, new BigDecimal("30.00")));
    }

    @Test
    void amount_roundsToThePaisa() {
        assertEquals(new BigDecimal("1666.67"), LopReversalService.amountFor(new BigDecimal("3333.33"), new BigDecimal("0.50")));
    }

    @Test
    void checkDays_rejectsZeroMoreThanOriginalAndMoreThanWhatIsLeft() {
        BigDecimal original = new BigDecimal("3.00");
        assertThrows(IllegalArgumentException.class, () -> LopReversalService.checkDays(BigDecimal.ZERO, original, BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> LopReversalService.checkDays(new BigDecimal("3.50"), original, BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> LopReversalService.checkDays(new BigDecimal("2.00"), original, new BigDecimal("2.00")));
        assertDoesNotThrow(() -> LopReversalService.checkDays(new BigDecimal("3.00"), original, BigDecimal.ZERO));
        assertDoesNotThrow(() -> LopReversalService.checkDays(new BigDecimal("1.00"), original, new BigDecimal("2.00")));
    }

    // ---------------------------------------------------------------- life cycle

    @Mock LopReversalRequestRepository requestRepository;
    @Mock LopReversalEventRepository eventRepository;
    @Mock LopReversalDocumentRepository documentRepository;
    @Mock PayslipRepository payslipRepository;
    @Mock PayslipLineItemRepository lineItemRepository;
    @Mock EmployeeRepository employeeRepository;
    @Mock UserRepository userRepository;
    @Mock AuditService auditService;
    @Mock NotificationService notificationService;
    @InjectMocks LopReversalService service;

    private final UUID hr = UUID.randomUUID();
    private final UUID approver = UUID.randomUUID();
    private final UUID employee = UUID.randomUUID();
    private Payslip payslip;
    private final List<LopReversalEvent> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        PayrollRun run = PayrollRun.builder().id(UUID.randomUUID()).status(PayrollRunStatus.LOCKED)
                .cycleStart(LocalDate.of(2026, 10, 1)).cycleEnd(LocalDate.of(2026, 10, 31)).build();
        payslip = Payslip.builder().id(UUID.randomUUID()).payrollRun(run).employeeId(employee)
                .ctc(new BigDecimal("360000")).cycleDays(31).employedDays(31).lopDays(new BigDecimal("3.00")).build();
        lenient().when(payslipRepository.findById(payslip.getId())).thenReturn(Optional.of(payslip));
        lenient().when(lineItemRepository.findByPayslipId(payslip.getId())).thenReturn(List.of(
                PayslipLineItem.builder().componentType(SalaryComponentType.EARNING).prorated(true)
                        .amount(new BigDecimal("28000.00")).build()));
        lenient().when(requestRepository.sumDaysByPayslipAndStatusIn(eq(payslip.getId()), anyCollection())).thenReturn(BigDecimal.ZERO);
        lenient().when(userRepository.findByEmail("hr@x.com")).thenReturn(Optional.of(User.builder().id(hr).email("hr@x.com").build()));
        lenient().when(userRepository.findByEmail("boss@x.com")).thenReturn(Optional.of(User.builder().id(approver).email("boss@x.com").build()));
        lenient().when(requestRepository.save(any(LopReversalRequest.class))).thenAnswer(i -> {
            LopReversalRequest r = i.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
        lenient().when(eventRepository.save(any(LopReversalEvent.class))).thenAnswer(i -> { events.add(i.getArgument(0)); return i.getArgument(0); });
        lenient().when(eventRepository.findByRequestIdOrderByCreatedAtAsc(any())).thenAnswer(i -> events);
        lenient().when(documentRepository.findByRequestIdOrderByUploadedAtAsc(any())).thenReturn(List.of());
        lenient().when(employeeRepository.findAllById(any())).thenReturn(List.of());
        lenient().when(userRepository.findAllById(any())).thenReturn(List.of());
    }

    private LopReversalRequest pending(UUID requestedBy) {
        LopReversalRequest r = LopReversalRequest.builder().id(UUID.randomUUID()).payslipId(payslip.getId())
                .payrollRunId(payslip.getPayrollRun().getId()).employeeId(employee).payrollMonth(LocalDate.of(2026, 10, 1))
                .originalLopDays(new BigDecimal("3.00")).reversalDays(new BigDecimal("2.00"))
                .perDayAmount(new BigDecimal("1000.00")).reversalAmount(new BigDecimal("2000.00")).reason("wrong")
                .status(LopReversalRequest.PENDING).requestedBy(requestedBy).build();
        when(requestRepository.findById(r.getId())).thenReturn(Optional.of(r));
        return r;
    }

    @Test
    void initiate_computesAmount_storesDocument_andRecordsInitiatedEvent() {
        MockMultipartFile doc = new MockMultipartFile("documents", "proof.pdf", "application/pdf", new byte[]{1, 2});
        ReversalDetail d = service.initiate(new InitiateRequest(payslip.getId(), new BigDecimal("2"), " wrongly marked absent "), List.of(doc), "hr@x.com");
        assertEquals("PENDING", d.summary().status());
        assertEquals(new BigDecimal("2000.00"), d.summary().reversalAmount());
        assertEquals(LocalDate.of(2026, 10, 1), d.summary().payrollMonth());
        assertEquals("wrongly marked absent", d.summary().reason());
        verify(documentRepository).save(any(LopReversalDocument.class));
        assertEquals(1, events.size());
        assertEquals("INITIATED", events.get(0).getEventType());
        assertEquals(hr, events.get(0).getActorId());
    }

    @Test
    void initiate_refusesMoreDaysThanOriginal_unprocessedCycle_andBadDocuments() {
        assertThrows(IllegalArgumentException.class, () ->
                service.initiate(new InitiateRequest(payslip.getId(), new BigDecimal("3.5"), "x"), null, "hr@x.com"));
        MockMultipartFile exe = new MockMultipartFile("documents", "a.exe", "application/octet-stream", new byte[]{1});
        assertThrows(IllegalArgumentException.class, () ->
                service.initiate(new InitiateRequest(payslip.getId(), BigDecimal.ONE, "x"), List.of(exe), "hr@x.com"));
        payslip.getPayrollRun().setStatus(PayrollRunStatus.PROCESSED);
        assertThrows(IllegalStateException.class, () ->
                service.initiate(new InitiateRequest(payslip.getId(), BigDecimal.ONE, "x"), null, "hr@x.com"));
        verify(requestRepository, never()).save(any());
    }

    @Test
    void initiate_countsDaysAlreadyClaimedByOtherRequests() {
        when(requestRepository.sumDaysByPayslipAndStatusIn(eq(payslip.getId()), anyCollection())).thenReturn(new BigDecimal("2.00"));
        assertThrows(IllegalArgumentException.class, () ->
                service.initiate(new InitiateRequest(payslip.getId(), new BigDecimal("1.5"), "x"), null, "hr@x.com"));
    }

    @Test
    void approve_updatesStatus_notifiesRequester_andLogsEvent() {
        LopReversalRequest r = pending(hr);
        ReversalDetail d = service.approve(r.getId(), "ok", "boss@x.com");
        assertEquals("APPROVED", d.summary().status());
        assertEquals(approver, r.getDecidedBy());
        verify(notificationService).send(eq(hr), eq("LOP_REVERSAL_APPROVED"), anyString(), anyString(), anyString());
        assertEquals("APPROVED", events.get(0).getEventType());
        assertEquals("ok", events.get(0).getComments());
    }

    @Test
    void reject_needsComments_andNotifiesRequester() {
        LopReversalRequest r = pending(hr);
        assertThrows(IllegalArgumentException.class, () -> service.reject(r.getId(), " ", "boss@x.com"));
        assertEquals("PENDING", r.getStatus());
        service.reject(r.getId(), "not valid", "boss@x.com");
        assertEquals("REJECTED", r.getStatus());
        verify(notificationService).send(eq(hr), eq("LOP_REVERSAL_REJECTED"), anyString(), anyString(), anyString());
    }

    @Test
    void requesterCannotDecideTheirOwnRequest_andDecidedRequestsAreFinal() {
        LopReversalRequest r = pending(hr);
        assertThrows(IllegalStateException.class, () -> service.approve(r.getId(), null, "hr@x.com"));
        service.approve(r.getId(), null, "boss@x.com");
        assertThrows(IllegalStateException.class, () -> service.reject(r.getId(), "late", "boss@x.com"));
    }

    @Test
    void process_onlyAfterApproval_andRecordsProcessedEvent() {
        LopReversalRequest r = pending(hr);
        assertThrows(IllegalStateException.class, () -> service.process(r.getId(), null, "boss@x.com"));
        service.approve(r.getId(), null, "boss@x.com");
        ReversalDetail d = service.process(r.getId(), "paid in Nov payroll", "hr@x.com");
        assertEquals("PROCESSED", d.summary().status());
        assertEquals(List.of("APPROVED", "PROCESSED"), events.stream().map(LopReversalEvent::getEventType).toList());
        assertEquals(new BigDecimal("2000.00"), events.get(1).getAdjustmentAmount());
    }

    @Test
    void list_rejectsAnUnknownStatus() {
        assertThrows(IllegalArgumentException.class, () -> service.list(null, null, "BOGUS"));
    }
}
