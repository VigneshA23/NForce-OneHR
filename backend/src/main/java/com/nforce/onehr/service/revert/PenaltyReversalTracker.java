package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.AttendancePenalty;
import com.nforce.onehr.repository.AttendancePenaltyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.*;

/**
 * Finds which attendance penalties an operation reversed as a side effect (a regularization or partial-day
 * approval re-checks the day and waives penalties that no longer hold), so the journal can record them and a
 * revert can reinstate exactly those. Take {@link #active} before the operation, {@link #reversedSince} after.
 */
@Component
@RequiredArgsConstructor
public class PenaltyReversalTracker {

    private final AttendancePenaltyRepository penaltyRepository;

    /** Ids of the employee's penalties on these dates that are not reversed or cancelled. */
    public Set<UUID> active(UUID employeeUserId, LocalDate from, LocalDate to) {
        Set<UUID> out = new LinkedHashSet<>();
        for (AttendancePenalty p : penaltyRepository.findByEmployeeUserIdAndIncidentDateBetween(employeeUserId, from, to)) {
            if (!"REVERSED".equals(p.getStatus()) && !"CANCELLED".equals(p.getStatus())) out.add(p.getId());
        }
        return out;
    }

    /** Of {@code before}, the ids now REVERSED. */
    public List<String> reversedSince(Set<UUID> before) {
        if (before.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        for (AttendancePenalty p : penaltyRepository.findAllById(before)) {
            if ("REVERSED".equals(p.getStatus())) out.add(p.getId().toString());
        }
        return out;
    }
}
