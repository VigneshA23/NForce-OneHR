package com.nforce.onehr.service;

import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.util.RoleUtils;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The one notification an employee gets when somebody else edits their record, whichever screen the edit came from
 * (User Management or Employee Master). Take a {@link #snapshot} before and after the edit; every difference goes into a
 * single message with its new value. A field added to {@link #snapshot} is therefore announced by both screens.
 *
 * <p>Personal details (date of birth, marital status...) are not here on purpose: ProfileService names those without
 * their values.
 */
final class ProfileChangeNotice {

    static final String TITLE = "Your profile was updated";
    static final String SHIFT = "Shift";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy");

    /** Compared by {@code key} (an id where there is one); {@code shown} is only read for a field that changed. */
    record Field(Object key, Supplier<String> shown) {}

    private ProfileChangeNotice() {}

    /** The announced fields in the order they are listed, access first. */
    static Map<String, Field> snapshot(Employee emp, User user, UUID managerId, Supplier<String> managerName) {
        Map<String, Field> f = new LinkedHashMap<>();
        String roleCode = RoleUtils.primaryRoleCode(user.getRoles(), "EMPLOYEE");
        String roleName = roleName(user, roleCode);
        f.put("Role", new Field(roleCode, () -> roleName));
        var designation = emp.getDesignation();
        f.put("Designation", new Field(designation == null ? null : designation.getId(), () -> designation.getTitle()));
        var department = emp.getDepartment();
        f.put("Department", new Field(department == null ? null : department.getId(), () -> department.getName()));
        var unit = emp.getBusinessUnit();
        f.put("Business unit", new Field(unit == null ? null : unit.getId(), () -> unit.getName()));
        f.put("Reporting manager", new Field(managerId, managerName));
        String employmentType = emp.getEmploymentType();
        f.put("Employment type", new Field(employmentType, () -> humanize(employmentType)));
        String workMode = emp.getWorkMode();
        f.put("Work mode", new Field(workMode, () -> humanize(workMode)));
        LocalDate joining = emp.getJoiningDate();
        f.put("Joining date", new Field(joining, () -> joining.format(DATE)));
        String name = emp.getFullName();
        f.put("Name", new Field(name, () -> name));
        String email = user.getEmail();
        f.put("Email", new Field(email, () -> email));
        return f;
    }

    /** A shift starts on a date of its own, so the caller adds it to the "after" snapshot when it assigned one. */
    static Field shift(UUID shiftId, String shiftName, LocalDate effectiveFrom) {
        return new Field(List.of(shiftId, effectiveFrom), () -> shiftName + " from " + effectiveFrom.format(DATE));
    }

    /** Sends one notification listing what differs. Nothing for an unchanged record, or for somebody editing their own. */
    static void send(NotificationService notifications, UUID actorId, UUID employeeId,
                     Map<String, Field> before, Map<String, Field> after) {
        if (Objects.equals(actorId, employeeId)) return;
        List<String> changes = new ArrayList<>();
        after.forEach((label, now) -> {
            Field was = before.get(label);
            if (was != null && Objects.equals(was.key(), now.key())) return;
            String value = now.key() == null ? null : now.shown().get();
            changes.add(label + ": " + (value == null || value.isBlank() ? "none" : value));
        });
        if (changes.isEmpty()) return;
        notifications.send(employeeId, "ACCOUNT", TITLE, String.join(". ", changes) + ".", "/profile");
    }

    private static String roleName(User user, String code) {
        return user.getRoles() == null ? humanize(code) : user.getRoles().stream()
                .filter(r -> code.equals(r.getCode())).map(Role::getDisplayName)
                .filter(n -> n != null && !n.isBlank()).findFirst().orElseGet(() -> humanize(code));
    }

    /** "FULL_TIME" becomes "Full time". */
    private static String humanize(String code) {
        String s = code.replace('_', ' ').toLowerCase();
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
