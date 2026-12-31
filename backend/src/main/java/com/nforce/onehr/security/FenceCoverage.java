package com.nforce.onehr.security;

import java.util.Collection;
import java.util.List;

/**
 * What an Account Owner fence may hold (V366). A fence declares the catalogue <b>areas</b> it covers (node codes at
 * any level: {@code mod.payroll}, {@code sub.expenses}, {@code payroll}) and the <b>action types</b> it covers
 * ({@code REVERT}, {@code CONFIGURE}, ...). Empty areas means every area and empty actions means every action, but
 * never both at once: a fence must be about something.
 *
 * <p>A permission is inside a fence when its catalogue node, or one of that node's ancestors, is one of the fence's
 * areas, and its action is one of the fence's actions. Self-service permissions (catalogue maximum scope OWN: a
 * user's own records) are never fenceable.
 */
public final class FenceCoverage {

    private FenceCoverage() {}

    /** True when a permission whose node has {@code ancestry} (root → leaf codes) and this {@code action} is inside the fence. */
    public static boolean allows(Collection<String> areas, Collection<String> actions, List<String> ancestry, String action) {
        boolean inArea = areas == null || areas.isEmpty() || ancestry.stream().anyMatch(areas::contains);
        boolean inAction = actions == null || actions.isEmpty() || actions.contains(action);
        return inArea && inAction;
    }

    /** True when the fence is about every area and every action, which is not allowed. */
    public static boolean coversEverything(Collection<String> areas, Collection<String> actions) {
        return (areas == null || areas.isEmpty()) && (actions == null || actions.isEmpty());
    }

    /** A permission that only ever reaches the holder's own records can't be fenced: it is self-service. */
    public static boolean fenceable(PermissionCatalogue.ScopeRange range) {
        return range == null || !"OWN".equals(range.max());
    }
}
