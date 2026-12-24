package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.CreatePayGroupRequest;
import com.nforce.onehr.dto.payroll.PayGroupResponse;
import com.nforce.onehr.dto.payroll.UpdatePayGroupRequest;
import com.nforce.onehr.entity.PayGroup;
import com.nforce.onehr.entity.PayrollRunStatus;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.PayGroupRepository;
import com.nforce.onehr.repository.PayrollRunRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * US-C19 — Pay Group and pay schedule. Multiple pay groups are supported (per this story's own
 * dev notes) though only one ("Default pay group," seeded by V252) is used today.
 *
 * <p>The cycle days cannot change while one of the group's months is open or processed but not locked: the run keeps
 * the dates it was opened with, so new days would leave payroll and the group's calendar on different cycles.
 */
@Service
@RequiredArgsConstructor
public class PayGroupService {

    private final PayGroupRepository payGroupRepository;
    private final PayrollRunRepository payrollRunRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    @Transactional
    public PayGroupResponse create(CreatePayGroupRequest req, String actorEmail) {
        PayGroup group = PayGroup.builder()
                .name(req.getName().trim())
                .legalEntity(req.getLegalEntity() != null ? req.getLegalEntity().trim() : null)
                .address(req.getAddress() != null ? req.getAddress().trim() : null)
                .frequency(req.getFrequency())
                .currency(req.getCurrency())
                .cycleStartDay(req.getCycleStartDay())
                .cycleEndDay(req.getCycleEndDay())
                .processingDay(req.getProcessingDay())
                .build();
        group = payGroupRepository.save(group);

        User actor = requireActor(actorEmail);
        String after = auditSnapshot.toJson(snapshot(group));
        auditService.log(actor.getId(), "PAY_GROUP_CREATED", group.getId(), null, after);

        return toResponse(group);
    }

    @Transactional
    public PayGroupResponse update(UUID id, UpdatePayGroupRequest req, String actorEmail) {
        PayGroup group = payGroupRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Pay group not found: " + id));

        assertCycleDaysMayChange(group, req);

        String before = auditSnapshot.toJson(snapshot(group));

        if (req.getName() != null && !req.getName().isBlank()) group.setName(req.getName().trim());
        if (req.getLegalEntity() != null) group.setLegalEntity(req.getLegalEntity().trim());
        if (req.getAddress() != null) group.setAddress(req.getAddress().trim());
        if (req.getFrequency() != null) group.setFrequency(req.getFrequency());
        if (req.getCurrency() != null) group.setCurrency(req.getCurrency());
        if (req.getCycleStartDay() != null) group.setCycleStartDay(req.getCycleStartDay());
        if (req.getCycleEndDay() != null) group.setCycleEndDay(req.getCycleEndDay());
        if (req.getProcessingDay() != null) group.setProcessingDay(req.getProcessingDay());
        if (req.getActive() != null) group.setActive(req.getActive());
        group = payGroupRepository.save(group);

        User actor = requireActor(actorEmail);
        String after = auditSnapshot.toJson(snapshot(group));
        auditService.log(actor.getId(), "PAY_GROUP_UPDATED", group.getId(), before, after);

        return toResponse(group);
    }

    @Transactional(readOnly = true)
    public List<PayGroupResponse> list() {
        return payGroupRepository.findAllByOrderByNameAsc().stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public PayGroupResponse get(UUID id) {
        return payGroupRepository.findById(id)
                .map(this::toResponse)
                .orElseThrow(() -> new NoSuchElementException("Pay group not found: " + id));
    }

    /** Only an actual change of the cycle days is refused: the edit form resends every field, and the rest may change. */
    private void assertCycleDaysMayChange(PayGroup group, UpdatePayGroupRequest req) {
        boolean changes = (req.getCycleStartDay() != null && req.getCycleStartDay() != group.getCycleStartDay())
                || (req.getCycleEndDay() != null && req.getCycleEndDay() != group.getCycleEndDay());
        if (!changes) return;
        payrollRunRepository.findFirstByPayGroupIdAndStatusInOrderByCycleStartAsc(group.getId(),
                List.of(PayrollRunStatus.OPEN, PayrollRunStatus.PROCESSED)).ifPresent(run -> {
            throw new IllegalArgumentException("The cycle days cannot be changed while the "
                    + YearMonth.from(run.getCycleEnd()).format(MONTH) + " payroll is open. Lock that month first.");
        });
    }

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

    private User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private Map<String, Object> snapshot(PayGroup g) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", g.getName());
        snapshot.put("legalEntity", g.getLegalEntity());
        snapshot.put("address", g.getAddress());
        snapshot.put("frequency", g.getFrequency());
        snapshot.put("currency", g.getCurrency());
        snapshot.put("cycleStartDay", g.getCycleStartDay());
        snapshot.put("cycleEndDay", g.getCycleEndDay());
        snapshot.put("processingDay", g.getProcessingDay());
        snapshot.put("active", g.isActive());
        return snapshot;
    }

    private PayGroupResponse toResponse(PayGroup g) {
        return PayGroupResponse.builder()
                .id(g.getId())
                .name(g.getName())
                .legalEntity(g.getLegalEntity())
                .address(g.getAddress())
                .frequency(g.getFrequency())
                .currency(g.getCurrency())
                .cycleStartDay(g.getCycleStartDay())
                .cycleEndDay(g.getCycleEndDay())
                .processingDay(g.getProcessingDay())
                .active(g.isActive())
                .build();
    }
}
