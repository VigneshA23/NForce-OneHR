package com.nforce.onehr.ai.contract;

import java.util.Arrays;
import java.util.Optional;

/**
 * The four standard UI roles, mirroring the frontend union in
 * {@code nav.config.ts} ({@code Employee | Manager | HR Admin | Super Admin}).
 *
 * <p><strong>Why this exists alongside {@link AudienceBucket}, which has the same four values:</strong>
 * they answer different questions and are not interchangeable.
 *
 * <ul>
 *   <li>{@link AudienceBucket} is a <em>set</em> derived from every role a user really holds
 *       ({@code RoleUtils.audienceBuckets}). An HR Admin genuinely holds HR <em>and</em> EMPLOYEE,
 *       so their bucket set is {@code {HR, EMPLOYEE\}}. That is the right filter for knowledge
 *       retrieval, because it mirrors how Help and Guidance decides who may read an article.</li>
 *   <li>{@code ShellRole} is a <em>single</em> value chosen by priority. It picks which wording of a
 *       page a user gets; the page itself opens on the user's permissions, as in the sidebar
 *       ({@code access.ts#visibleNavItems}).</li>
 * </ul>
 *
 * <p>So: retrieval filters on buckets; navigation uses {@code ShellRole} plus permissions - see
 * {@code PageRegistry#reachable}.
 */
public enum ShellRole {
    EMPLOYEE("Employee"),
    MANAGER("Manager"),
    HR_ADMIN("HR Admin"),
    SUPER_ADMIN("Super Admin");

    private final String label;

    ShellRole(String label) {
        this.label = label;
    }

    /** The role's name as the sidebar and the rest of OneHR write it. */
    public String label() {
        return label;
    }

    /**
     * Server-side mirror of {@code nav.config.ts#toShellRole}.
     *
     * <p>The input must be the same value the login response puts on the client auth store, which
     * {@code AuthService} builds with {@code RoleUtils.primaryRoleCode(user.getRoles(), "EMPLOYEE")}.
     * Deriving it any other way would let the backend and the sidebar disagree about which nav the
     * user is actually looking at.
     *
     * <p>LEADERSHIP, FINANCE and DELIVERY collapse to EMPLOYEE, exactly as the frontend does, and
     * an unknown or null code collapses the same way — failing closed to the least-privileged nav.
     */
    public static ShellRole fromPrimaryRoleCode(String primaryRoleCode) {
        if (primaryRoleCode == null) return EMPLOYEE;
        switch (primaryRoleCode.trim().toUpperCase()) {
            case "SUPER_ADMIN": return SUPER_ADMIN;
            case "HR_ADMIN":    return HR_ADMIN;
            case "MANAGER":     return MANAGER;
            default:            return EMPLOYEE;
        }
    }

    public static Optional<ShellRole> fromCode(String code) {
        if (code == null) return Optional.empty();
        return Arrays.stream(values())
                .filter(r -> r.name().equalsIgnoreCase(code.trim()))
                .findFirst();
    }
}
