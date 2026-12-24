package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ProfileChangeRequest;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ProfileChangeRequestRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.ProfileChangeRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Approvals REVERT (approvals:REVERT:ALL) of a decision on an employee's bank / government-ID change: the request goes
 * back to Pending in HR's queue, and an approved change is taken off the profile again (the employee's previous values,
 * kept on the request itself, are written back). Needs the right to decide such changes as well
 * ({@code employee_sensitive:APPROVE:ALL}).
 *
 * <p>No raw value is journaled: the recorded state holds the fields masked as everywhere outside the audited detail
 * view, plus {@code profileMatches} — whether the profile still holds the values the decision left — so a later edit of
 * the same details (by the employee's next request or by HR) refuses the recall instead of being overwritten.
 * Not redoable: the request is decided again.
 */
@Component
@RequiredArgsConstructor
public class ProfileChangeRecallHandler implements RevertHandler {

    public static final String PROFILE_CHANGE_DECISION = "PROFILE_CHANGE_DECISION";
    static final String MATCHES = "profileMatches";

    private final ProfileChangeRequestRepository requestRepository;
    private final EmployeeRepository employeeRepository;
    private final ProfileChangeRequestService profileChangeRequestService;
    private final EffectivePermissionService permissions;
    private final AuditService auditService;

    /**
     * The journaled picture: the request's decision fields, each requested field as it stands on the profile (masked),
     * and whether the profile holds the values this status implies — the new values once approved, else the values the
     * employee had when they asked.
     */
    public static Map<String, Object> state(ProfileChangeRequest r, Employee emp) {
        Map<String, Object> out = RevertStates.state("status", r.getStatus(), "reviewedBy", r.getReviewedBy(),
                "reviewedAt", RevertStates.time(r.getReviewedAt()), "reviewComment", r.getReviewComment());
        Map<String, String> expected = "APPROVED".equals(r.getStatus()) ? r.getNewValues() : r.getOldValues();
        boolean matches = emp != null;
        for (String field : r.getNewValues().keySet()) {
            String now = emp == null ? null : ProfileChangeRequestService.currentValue(emp, field);
            out.put(field, ProfileChangeRequestService.masked(field, now));
            if (!Objects.equals(blankToNull(now), blankToNull(expected == null ? null : expected.get(field)))) matches = false;
        }
        out.put(MATCHES, matches);
        return out;
    }

    @Override public String module() { return "approvals"; }

    @Override public Set<String> operationTypes() { return Set.of(PROFILE_CHANGE_DECISION); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        ProfileChangeRequest r = load(op, lock);
        return state(r, employeeRepository.findById(r.getEmployeeUserId()).orElse(null));
    }

    @Override
    public void authorize(RevertableOperation op, User actor) {
        if (!permissions.hasAuthority(actor, ProfileChangeRequestService.APPROVE_AUTHORITY))
            throw new AccessDeniedException("Recalling a bank / ID details decision also needs the right to decide them ("
                    + ProfileChangeRequestService.APPROVE_AUTHORITY + ").");
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        ProfileChangeRequest r = load(op, false);
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (profileChangeRequestService.hasOtherPending(r.getEmployeeUserId(), r.getId()))
            blockers.add("The employee has a newer bank / ID change waiting for approval. Decide it first.");
        if ("APPROVED".equals(r.getStatus()))
            notes.add("The employee's previous bank / ID details are put back on the profile until the change is approved again.");
        notes.add("The request goes back to HR's approval queue.");
        Map<String, Object> target = RevertStates.read(op.getBeforeState());
        target.remove(MATCHES);
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        ProfileChangeRequest r = load(op, false);
        String was = r.getStatus();
        if ("APPROVED".equals(was)) {
            Employee emp = employeeRepository.findById(r.getEmployeeUserId())
                    .orElseThrow(() -> new IllegalStateException("The employee record no longer exists."));
            r.getNewValues().keySet().forEach(field -> ProfileChangeRequestService.applyField(emp, field, r.getOldValues().get(field)));
            employeeRepository.save(emp);
        }
        Map<String, Object> before = RevertStates.read(op.getBeforeState());
        r.setStatus(RevertStates.string(before.get("status")));
        r.setReviewedBy(RevertStates.uuid(before.get("reviewedBy")));
        r.setReviewedAt(RevertStates.localDateTime(before.get("reviewedAt")));
        r.setReviewComment(RevertStates.string(before.get("reviewComment")));
        requestRepository.save(r);
        ApprovalRecallHandler.auditRecall(auditService, ctx, "PROFILE_SENSITIVE_CHANGE_RECALLED", r.getEmployeeUserId(), r.getId(), was, r.getStatus());
    }

    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        Set<UUID> out = new LinkedHashSet<>();
        if (op.getSubjectUserId() != null) out.add(op.getSubjectUserId());
        if (op.getActorId() != null) out.add(op.getActorId());
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/profile"; }

    @Override
    public String label(String field) {
        return switch (field) {
            case "status" -> "Status";
            case "reviewedBy" -> "Reviewed by";
            case "reviewedAt" -> "Reviewed at";
            case "reviewComment" -> "Review comment";
            case MATCHES -> "Bank / ID details on the profile";
            default -> ProfileChangeRequestService.fieldLabel(field);
        };
    }

    private ProfileChangeRequest load(RevertableOperation op, boolean lock) {
        UUID id = UUID.fromString(op.getTargetId());
        return (lock ? requestRepository.findLockedById(id) : requestRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The bank / ID change request no longer exists."));
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }
}
