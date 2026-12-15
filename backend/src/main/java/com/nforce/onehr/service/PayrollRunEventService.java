package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.PayrollRunEventResponse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.PayrollRunEvent;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.PayrollRunEventRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/** PRK-01 — the Activity panel: open, process, step-complete, lock and unlock events of a payroll run. */
@Service
@RequiredArgsConstructor
public class PayrollRunEventService {

    private final PayrollRunEventRepository eventRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;

    @Transactional
    public void record(UUID runId, String eventType, UUID actorId, String note) {
        eventRepository.save(PayrollRunEvent.builder().payrollRunId(runId).eventType(eventType).actorId(actorId).note(note).build());
    }

    /** Records a "step complete" once per step until something else happens to the run (idempotent for repeated decisions). */
    @Transactional
    public void recordStepCompleted(UUID runId, UUID actorId, String stepLabel) {
        if (!eventRepository.existsByPayrollRunIdAndEventTypeAndNote(runId, PayrollRunEvent.STEP_COMPLETED, stepLabel)) {
            record(runId, PayrollRunEvent.STEP_COMPLETED, actorId, stepLabel);
        }
    }

    @Transactional(readOnly = true)
    public List<PayrollRunEventResponse> list(UUID runId) {
        return toResponses(eventRepository.findByPayrollRunIdOrderByCreatedAtDesc(runId));
    }

    @Transactional(readOnly = true)
    public List<PayrollRunEventResponse> listUnlocks(UUID runId) {
        return toResponses(eventRepository.findByPayrollRunIdAndEventTypeOrderByCreatedAtDesc(runId, PayrollRunEvent.UNLOCKED));
    }

    private List<PayrollRunEventResponse> toResponses(List<PayrollRunEvent> events) {
        Set<UUID> actorIds = events.stream().map(PayrollRunEvent::getActorId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, String> names = new HashMap<>();
        for (Employee e : employeeRepository.findAllById(actorIds)) names.put(e.getUserId(), e.getFullName());
        userRepository.findAllById(actorIds).forEach(u -> names.putIfAbsent(u.getId(), u.getEmail()));
        return events.stream().map(e -> PayrollRunEventResponse.builder()
                .id(e.getId()).eventType(e.getEventType()).actorId(e.getActorId())
                .actorName(e.getActorId() == null ? null : names.get(e.getActorId()))
                .note(e.getNote()).createdAt(e.getCreatedAt()).build()).toList();
    }
}
