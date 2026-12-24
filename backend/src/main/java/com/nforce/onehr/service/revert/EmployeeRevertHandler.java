package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.RevertableOperation;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.service.UserManagementService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Employee Master REVERT (employees:REVERT:ALL):
 * <ul>
 *   <li>{@code EMPLOYEE_FIELDS_UPDATED} — only the fields that edit changed (name, email, employment type, work mode,
 *       business unit, department, designation, reporting manager) go back, after the same validation an edit gets
 *       (active department/designation that match, an eligible manager with no reporting cycle, a free email). A
 *       manager change goes through the effective-dated history. Role and shift changes are not part of it (roles have
 *       their own versioning; shifts are effective-dated assignments), nor is the joining date.</li>
 *   <li>{@code EMPLOYEE_DEACTIVATED} — reactivates the account; refused for an exit-processed employee.</li>
 *   <li>{@code EMPLOYEE_DELETED} — undeletes it (active flag as before), re-linking the previous manager only when
 *       still eligible; refused if another account now uses the email.</li>
 * </ul>
 * All are redoable once. Reverting needs the right to manage that account (privilege ceiling, Account Owner
 * protection) on top of the REVERT permission, and nobody reverts changes to their own record.
 */
@Component
@RequiredArgsConstructor
public class EmployeeRevertHandler implements RevertHandler {

    public static final String FIELDS_UPDATED = "EMPLOYEE_FIELDS_UPDATED";
    public static final String DEACTIVATED = "EMPLOYEE_DEACTIVATED";
    public static final String DELETED = "EMPLOYEE_DELETED";

    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("fullName", "Name"), Map.entry("email", "Email"), Map.entry("employmentType", "Employment type"),
            Map.entry("workMode", "Work mode"), Map.entry("businessUnitId", "Business unit"), Map.entry("departmentId", "Department"),
            Map.entry("designationId", "Designation"), Map.entry("managerUserId", "Reporting manager"),
            Map.entry("active", "Active"), Map.entry("deleted", "Deleted"));

    private final UserManagementService users;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository managerHistory;

    // Only for showing ids as names in the preview; field-injected so the constructor stays as it is.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.nforce.onehr.repository.DepartmentRepository departments;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.nforce.onehr.repository.DesignationRepository designations;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.nforce.onehr.repository.BusinessUnitRepository businessUnits;

    /** Every revertible Employee Master field, by id (never display names). */
    public static Map<String, Object> fields(Employee e, User u, UUID managerUserId) {
        return RevertStates.state("fullName", e.getFullName(), "email", u == null ? null : u.getEmail(),
                "employmentType", e.getEmploymentType(), "workMode", e.getWorkMode(),
                "businessUnitId", e.getBusinessUnit() == null ? null : e.getBusinessUnit().getId(),
                "departmentId", e.getDepartment() == null ? null : e.getDepartment().getId(),
                "designationId", e.getDesignation() == null ? null : e.getDesignation().getId(),
                "managerUserId", managerUserId);
    }

    /** {@code [before, after]} restricted to the fields that differ; both empty when nothing revertible changed. */
    public static List<Map<String, Object>> changed(Map<String, Object> before, Map<String, Object> after) {
        Map<String, Object> b = new LinkedHashMap<>();
        Map<String, Object> a = new LinkedHashMap<>();
        Map<String, Object> nb = RevertStates.normalize(before);
        Map<String, Object> na = RevertStates.normalize(after);
        for (String k : after.keySet()) {
            if (!RevertStates.same(nb.get(k), na.get(k))) {
                b.put(k, before.get(k));
                a.put(k, after.get(k));
            }
        }
        return List.of(b, a);
    }

    @Override public String module() { return "employees"; }

    @Override public Set<String> operationTypes() { return Set.of(FIELDS_UPDATED, DEACTIVATED, DELETED); }

    @Override
    public Map<String, Object> currentState(RevertableOperation op, boolean lock) {
        UUID id = subject(op);
        User u = (lock ? userRepository.findLockedById(id) : userRepository.findById(id))
                .orElseThrow(() -> new NoSuchElementException("The user no longer exists."));
        UUID manager = managerHistory.findByEmployeeUserIdAndEffectiveToIsNull(id).map(EmployeeManagerHistory::getManagerUserId).orElse(null);
        return switch (op.getOperationType()) {
            case FIELDS_UPDATED -> {
                Employee e = employeeRepository.findById(id).orElseThrow(() -> new NoSuchElementException("The employee no longer exists."));
                Map<String, Object> all = fields(e, u, manager);
                Map<String, Object> out = new LinkedHashMap<>();
                for (String k : RevertStates.read(op.getAfterState()).keySet()) out.put(k, all.get(k));
                yield out;
            }
            case DEACTIVATED -> RevertStates.state("active", u.isActive());
            case DELETED -> RevertStates.state("deleted", u.getDeletedAt() != null, "active", u.isActive(), "managerUserId", manager);
            default -> throw new IllegalStateException("Unsupported operation " + op.getOperationType());
        };
    }

    @Override
    public void authorize(RevertableOperation op, User actor) {
        users.assertCanManageForRevert(actor, subject(op));
    }

    @Override
    public RevertAssessment assess(RevertableOperation op, RevertKind kind, Map<String, Object> current) {
        UUID id = subject(op);
        Map<String, Object> target = RevertStates.read(kind == RevertKind.REVERT ? op.getBeforeState() : op.getAfterState());
        List<String> blockers = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        switch (op.getOperationType()) {
            case FIELDS_UPDATED -> {
                blockers.addAll(users.restoreFieldBlockers(id, target));
                notes.add("Only the fields this edit changed are " + (kind == RevertKind.REVERT ? "restored" : "set again")
                        + "; anything else edited since is kept. The employee is signed out so the change takes effect.");
                if (target.containsKey("managerUserId"))
                    notes.add("The reporting-line change is recorded in the manager history from today; earlier history is kept.");
            }
            case DEACTIVATED -> {
                if (kind == RevertKind.REVERT) {
                    blockers.addAll(users.reactivateBlockers(id));
                    notes.add("The account is active again and the employee can sign in.");
                } else {
                    blockers.addAll(users.deactivateBlockers(id));
                    notes.add("The account is deactivated again.");
                }
            }
            case DELETED -> {
                if (kind == RevertKind.REVERT) {
                    blockers.addAll(users.undeleteBlockers(id));
                    UUID manager = RevertStates.uuid(target.get("managerUserId"));
                    notes.add(Boolean.TRUE.equals(target.get("active")) ? "The account is restored and active." : "The account is restored (it was inactive).");
                    if (manager != null) {
                        String problem = users.managerProblem(id, manager);
                        notes.add(problem == null ? "The previous reporting manager is linked again."
                                : "The previous reporting manager is not linked again: " + problem + " Assign a manager after restoring.");
                        if (problem != null) target.put("managerUserId", null);
                    }
                } else {
                    blockers.addAll(users.deactivateBlockers(id));
                    notes.add("The account is deleted again and its reporting line closed.");
                }
            }
            default -> blockers.add("Unsupported operation.");
        }
        return new RevertAssessment(blockers, notes, target);
    }

    @Override
    public void revert(RevertableOperation op, RevertContext ctx) {
        apply(op, ctx, RevertStates.read(op.getBeforeState()), RevertKind.REVERT);
    }

    @Override
    public void redo(RevertableOperation op, RevertContext ctx) {
        apply(op, ctx, RevertStates.read(op.getAfterState()), RevertKind.REDO);
    }

    private void apply(RevertableOperation op, RevertContext ctx, Map<String, Object> target, RevertKind kind) {
        UUID id = subject(op);
        switch (op.getOperationType()) {
            case FIELDS_UPDATED -> users.restoreFieldsForRevert(id, target, ctx.actor(), ctx.reason());
            case DEACTIVATED -> users.setActiveForRevert(id, kind == RevertKind.REVERT, ctx.actor(), ctx.reason());
            case DELETED -> {
                if (kind == RevertKind.REVERT)
                    users.undeleteForRevert(id, Boolean.TRUE.equals(target.get("active")), RevertStates.uuid(target.get("managerUserId")),
                            ctx.actor(), ctx.reason());
                else users.softDeleteForRevert(id, ctx.actor(), ctx.reason());
            }
            default -> throw new IllegalStateException("Unsupported operation " + op.getOperationType());
        }
    }

    @Override
    public Set<UUID> recipients(RevertableOperation op, RevertKind kind) {
        Set<UUID> out = new LinkedHashSet<>();
        out.add(subject(op));
        if (op.getActorId() != null) out.add(op.getActorId());
        for (String state : new String[]{op.getBeforeState(), op.getAfterState()}) {
            UUID m = RevertStates.uuid(RevertStates.read(state).get("managerUserId"));
            if (m != null) out.add(m);
        }
        return out;
    }

    @Override public String link(RevertableOperation op) { return "/employees"; }

    @Override public String label(String field) { return LABELS.getOrDefault(field, RevertStates.humanize(field)); }

    @Override
    public Object display(String field, Object value) {
        UUID id;
        try {
            id = value instanceof String v && v.length() == 36 ? UUID.fromString(v) : null;
        } catch (IllegalArgumentException e) {
            id = null;
        }
        if (id == null) return value;
        Optional<String> name = switch (field) {
            case "departmentId" -> departments == null ? Optional.empty() : departments.findById(id).map(d -> d.getName());
            case "designationId" -> designations == null ? Optional.empty() : designations.findById(id).map(d -> d.getTitle());
            case "businessUnitId" -> businessUnits == null ? Optional.empty() : businessUnits.findById(id).map(b -> b.getName());
            default -> Optional.empty();
        };
        return name.<Object>map(n -> n).orElse(value);
    }

    private static UUID subject(RevertableOperation op) {
        return UUID.fromString(op.getTargetId());
    }
}
