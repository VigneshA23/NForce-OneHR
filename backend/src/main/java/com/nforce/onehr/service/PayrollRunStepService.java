package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.PayrollRunStepResponse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.PayrollRun;
import com.nforce.onehr.entity.PayrollRunEvent;
import com.nforce.onehr.entity.PayrollRunStatus;
import com.nforce.onehr.entity.PayrollRunStep;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.PayrollRunRepository;
import com.nforce.onehr.repository.PayrollRunStepRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * PRK-02 — completion tracking for the run's six guided input steps. Any change inside a step ({@link #touch}) puts it
 * (back) in progress and stamps "Last changes on … by …"; {@link #complete} is the optional "Mark as Complete".
 * Neither Process Payroll nor Lock is blocked by incomplete steps.
 */
@Service
@RequiredArgsConstructor
public class PayrollRunStepService {

    private final PayrollRunStepRepository stepRepository;
    private final PayrollRunRepository runRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final PayrollRunEventService eventService;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public List<PayrollRunStepResponse> list(UUID runId) {
        requireRun(runId);
        Map<String, PayrollRunStep> byKey = stepRepository.findByPayrollRunId(runId).stream()
                .collect(Collectors.toMap(PayrollRunStep::getStepKey, s -> s, (a, b) -> a));
        Set<UUID> actorIds = new HashSet<>();
        byKey.values().forEach(s -> { if (s.getLastChangedBy() != null) actorIds.add(s.getLastChangedBy()); if (s.getCompletedBy() != null) actorIds.add(s.getCompletedBy()); });
        Map<UUID, String> names = new HashMap<>();
        for (Employee e : employeeRepository.findAllById(actorIds)) names.put(e.getUserId(), e.getFullName());
        userRepository.findAllById(actorIds).forEach(u -> names.putIfAbsent(u.getId(), u.getEmail()));

        List<PayrollRunStepResponse> out = new ArrayList<>();
        for (String key : PayrollRunStep.KEYS) {
            PayrollRunStep s = byKey.get(key);
            out.add(PayrollRunStepResponse.builder()
                    .stepKey(key).label(PayrollRunStep.LABELS.get(key))
                    .status(s == null ? PayrollRunStep.NOT_STARTED : s.getStatus())
                    .lastChangedAt(s == null ? null : s.getLastChangedAt())
                    .lastChangedBy(s == null ? null : s.getLastChangedBy())
                    .lastChangedByName(s == null || s.getLastChangedBy() == null ? null : names.get(s.getLastChangedBy()))
                    .completedAt(s == null ? null : s.getCompletedAt())
                    .completedBy(s == null ? null : s.getCompletedBy())
                    .completedByName(s == null || s.getCompletedBy() == null ? null : names.get(s.getCompletedBy()))
                    .build());
        }
        return out;
    }

    /** A change was made in {@code stepKey}: it is in progress again (even if it had been completed) and "last changed" moves on. */
    @Transactional
    public void touch(UUID runId, String stepKey, UUID actorId) {
        requireKey(stepKey);
        PayrollRunStep step = stepRepository.findByPayrollRunIdAndStepKey(runId, stepKey)
                .orElseGet(() -> PayrollRunStep.builder().payrollRunId(runId).stepKey(stepKey).build());
        step.setStatus(PayrollRunStep.IN_PROGRESS);
        step.setLastChangedAt(LocalDateTime.now());
        step.setLastChangedBy(actorId);
        step.setCompletedAt(null);
        step.setCompletedBy(null);
        stepRepository.save(step);
    }

    @Transactional
    public void touchAs(UUID runId, String stepKey, String actorEmail) {
        PayrollRun run = requireRun(runId);
        requireEditable(run);
        touch(runId, stepKey, requireActor(actorEmail).getId());
    }

    @Transactional
    public PayrollRunStepResponse complete(UUID runId, String stepKey, String actorEmail) {
        requireKey(stepKey);
        PayrollRun run = requireRun(runId);
        requireEditable(run);
        User actor = requireActor(actorEmail);
        PayrollRunStep step = stepRepository.findByPayrollRunIdAndStepKey(runId, stepKey)
                .orElseGet(() -> PayrollRunStep.builder().payrollRunId(runId).stepKey(stepKey).build());
        step.setStatus(PayrollRunStep.COMPLETED);
        step.setCompletedAt(LocalDateTime.now());
        step.setCompletedBy(actor.getId());
        stepRepository.save(step);

        eventService.record(runId, PayrollRunEvent.STEP_COMPLETED, actor.getId(), PayrollRunStep.LABELS.get(stepKey));
        auditService.log(actor.getId(), "PAYROLL_RUN_STEP_COMPLETED", runId, null, "{\"step\":\"" + stepKey + "\"}");
        return list(runId).stream().filter(r -> r.getStepKey().equals(stepKey)).findFirst().orElseThrow();
    }

    private static void requireKey(String stepKey) {
        if (!PayrollRunStep.KEYS.contains(stepKey)) throw new IllegalArgumentException("Unknown payroll step: " + stepKey);
    }

    private void requireEditable(PayrollRun run) {
        if (!PayrollRunStatus.isEditable(run.getStatus())) {
            throw new IllegalStateException("This run is LOCKED — unlock it to change its steps");
        }
    }

    private PayrollRun requireRun(UUID runId) {
        return runRepository.findById(runId).orElseThrow(() -> new NoSuchElementException("Payroll run not found: " + runId));
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }
}
