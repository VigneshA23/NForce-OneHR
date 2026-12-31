package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.AttendancePenalty;
import com.nforce.onehr.entity.AttendancePenaltyStatus;
import com.nforce.onehr.repository.AttendancePenaltyRepository;
import com.nforce.onehr.repository.PayslipRepository;
import com.nforce.onehr.service.AttendancePenaltyService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Puts back in force the attendance penalties an operation waived as a side effect (an approved regularization or
 * partial-day request re-checks the day and reverses penalties that no longer hold). Shared by the regularization
 * revert and the approvals recall: only the penalties the journal recorded are touched, on their own rows, through
 * {@link AttendancePenaltyService#reinstateForRevert} — the deduction is applied again exactly as the evaluator does.
 * A penalty whose payroll is locked (an approved or disbursed payslip covers its date) blocks, since payroll counts
 * penalties by incident date and a processed run is never edited.
 */
@Component
@RequiredArgsConstructor
public class PenaltyReinstateSupport {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy");

    private final AttendancePenaltyRepository penaltyRepository;
    private final AttendancePenaltyService penaltyService;
    private final PayslipRepository payslipRepository;

    /** What reinstating these penalties would do, and what stops it. */
    public RevertAssessment check(Collection<String> penaltyIds) {
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (AttendancePenalty p : load(penaltyIds)) {
            String what = describe(p);
            if (AttendancePenaltyStatus.PENDING_REVIEW.equals(p.getStatus())) {
                notes.add(what + " is already in force; nothing changes for it.");
            } else if (AttendancePenaltyStatus.CANCELLED.equals(p.getStatus())) {
                notes.add(what + " was cancelled since, so it stays cancelled.");
            } else if (payslipRepository.existsLockedPayslipCovering(p.getEmployeeUserId(), p.getIncidentDate())) {
                blockers.add(what + " was waived, and payroll covering " + p.getIncidentDate().format(DATE)
                        + " is already approved or paid, so it can't be put back in force.");
            } else {
                notes.add(what + " is put back in force: " + deductionNote(p));
            }
        }
        return new RevertAssessment(blockers, notes, Map.of());
    }

    /** Reinstates those of {@code penaltyIds} that are still waived; returns the ids reinstated. */
    public List<String> reinstate(Collection<String> penaltyIds, UUID actorId, String reason) {
        List<String> done = new ArrayList<>();
        for (AttendancePenalty p : load(penaltyIds)) {
            if (!AttendancePenaltyStatus.REVERSED.equals(p.getStatus())) continue;
            penaltyService.reinstateForRevert(p.getId(), Set.of(AttendancePenaltyStatus.REVERSED), actorId, reason);
            done.add(p.getId().toString());
        }
        return done;
    }

    public static String describe(AttendancePenalty p) {
        return "The " + RevertStates.humanize(Objects.toString(p.getDiscrepancyType(), "attendance")).toLowerCase(Locale.ROOT)
                + " penalty for " + p.getIncidentDate().format(DATE);
    }

    private static String deductionNote(AttendancePenalty p) {
        BigDecimal days = p.getDeductionDays() == null ? BigDecimal.ZERO : p.getDeductionDays().stripTrailingZeros();
        if (!"PAID_LEAVE".equals(p.getDeductionMethod()))
            return days.toPlainString() + " day(s) Loss of Pay.";
        return days.toPlainString() + " day(s), deducted from leave again where available; the rest becomes Loss of Pay.";
    }

    private List<AttendancePenalty> load(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        List<UUID> uuids = ids.stream().map(UUID::fromString).toList();
        return penaltyRepository.findAllById(uuids).stream()
                .sorted(Comparator.comparing(AttendancePenalty::getIncidentDate)).toList();
    }

    /** The penalty ids recorded under {@code reversedPenaltyIds} in an operation's side effects. */
    @SuppressWarnings("unchecked")
    public static List<String> reversedIds(Map<String, Object> sideEffects) {
        Object v = sideEffects == null ? null : sideEffects.get("reversedPenaltyIds");
        if (!(v instanceof Collection<?> c)) return List.of();
        return c.stream().map(String::valueOf).toList();
    }
}
