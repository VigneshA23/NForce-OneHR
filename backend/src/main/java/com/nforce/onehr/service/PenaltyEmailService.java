package com.nforce.onehr.service;

import com.nforce.onehr.dto.EmployeeResponse;
import com.nforce.onehr.entity.AttendancePenalty;
import com.nforce.onehr.entity.AttendancePenaltyStatus;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.repository.AttendancePenaltyRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Emails employees about their attendance penalties from the nightly job (PenaltyEvaluationScheduler),
 * instead of the moment each penalty is created. Sends one at a time with a gap, so a catch-up of
 * hundreds of penalties stays under Resend's rate limit, and one email per employee: their single
 * penalty's usual email, or a summary when several are waiting. A refused send leaves the penalties
 * un-notified, to be retried on the next nightly run for {@link #RETRY_WINDOW_DAYS} days.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PenaltyEmailService {

    /** Same as the exception emails (ExceptionService#notifyUnnotifiedExceptions). */
    static final int RETRY_WINDOW_DAYS = 7;
    /** Pause after each email so the job stays under Resend's 10 requests/second limit. */
    static final long SEND_GAP_MS = 120;

    private final AttendancePenaltyRepository attendancePenaltyRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeService employeeService;
    private final EmailService emailService;
    private final PlatformTransactionManager transactionManager;

    /** One employee's email: who it goes to and the penalties it covers. A null {@code toEmail} means nobody to email. */
    record Batch(UUID employeeUserId, String toEmail, String ccEmail, String fullName, List<AttendancePenalty> penalties) {}

    public void sendPending() {
        List<Batch> batches = new TransactionTemplate(transactionManager).execute(s -> loadBatches());
        if (batches == null || batches.isEmpty()) {
            return;
        }
        int failed = 0;
        for (Batch batch : batches) {
            boolean sent;
            try {
                sent = batch.toEmail() == null || send(batch).join();
            } catch (RuntimeException e) {
                log.error("Penalty email for employee {} failed — will retry on the next run", batch.employeeUserId(), e);
                sent = false;
            }
            if (sent) {
                markNotified(batch.penalties());
            } else {
                failed++;
            }
            if (batch.toEmail() != null) {
                try {
                    Thread.sleep(SEND_GAP_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break; // the rest stay un-notified and retry on the next run
                }
            }
        }
        if (failed > 0) {
            log.warn("{} of {} penalty email(s) were not sent — they retry on the next nightly run (for {} days)",
                    failed, batches.size(), RETRY_WINDOW_DAYS);
        }
    }

    private List<Batch> loadBatches() {
        List<AttendancePenalty> pending = attendancePenaltyRepository
                .findByNotifiedAtIsNullAndStatusAndCreatedAtGreaterThanEqualOrderByIncidentDateAsc(
                        AttendancePenaltyStatus.PENDING_REVIEW, LocalDateTime.now().minusDays(RETRY_WINDOW_DAYS));
        if (pending.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<AttendancePenalty>> byEmployee = new LinkedHashMap<>();
        for (AttendancePenalty penalty : pending) {
            byEmployee.computeIfAbsent(penalty.getEmployeeUserId(), id -> new ArrayList<>()).add(penalty);
        }
        Map<UUID, EmployeeResponse.ManagerRef> managers =
                employeeService.findCurrentManagersBulk(new ArrayList<>(byEmployee.keySet()));
        List<Batch> batches = new ArrayList<>();
        byEmployee.forEach((employeeId, penalties) -> {
            Employee employee = employeeRepository.findById(employeeId).orElse(null);
            String email = employee != null && employee.getUser() != null ? employee.getUser().getEmail() : null;
            EmployeeResponse.ManagerRef manager = managers.get(employeeId);
            batches.add(new Batch(employeeId, email, manager != null ? manager.getEmail() : null,
                    employee != null ? employee.getFullName() : null, penalties));
        });
        return batches;
    }

    private CompletableFuture<Boolean> send(Batch batch) {
        if (batch.penalties().size() == 1) {
            AttendancePenalty p = batch.penalties().get(0);
            return emailService.sendPenaltyEmail(batch.toEmail(), batch.ccEmail(), batch.fullName(), p.getIncidentDate(),
                    AttendancePenaltyEvaluationService.humanizeDiscrepancyType(p.getDiscrepancyType()),
                    p.getDeductionDays(), p.getLopDays(), p.getLeaveDeductionDays());
        }
        List<EmailService.PenaltyLine> lines = batch.penalties().stream()
                .map(p -> new EmailService.PenaltyLine(p.getIncidentDate(),
                        AttendancePenaltyEvaluationService.humanizeDiscrepancyType(p.getDiscrepancyType()),
                        p.getDeductionDays(), p.getLopDays(), p.getLeaveDeductionDays()))
                .toList();
        return emailService.sendPenaltySummaryEmail(batch.toEmail(), batch.ccEmail(), batch.fullName(), lines);
    }

    private void markNotified(List<AttendancePenalty> penalties) {
        attendancePenaltyRepository.markNotified(penalties.stream().map(AttendancePenalty::getId).toList(), LocalDateTime.now());
    }
}
