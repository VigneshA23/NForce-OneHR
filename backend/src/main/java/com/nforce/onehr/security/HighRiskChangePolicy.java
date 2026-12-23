package com.nforce.onehr.security;

import com.nforce.onehr.exception.HighRiskConfirmationRequiredException;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException.Item;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Backend half of the "confirm high-risk changes" rule (V346). A change is high-risk when it touches a
 * permission on a HIGH-sensitivity catalogue node (payroll, user management, roles, sensitive employee data,
 * audit/security, documents, ...), a permission an Account Owner fence governs, the Super Admin role, or any
 * governance setting. Such a request must carry {@code confirmHighRisk: true} and a reason of at least
 * {@link #MIN_REASON} characters, otherwise {@link HighRiskConfirmationRequiredException} (428) is thrown and
 * nothing is written. This sits on top of authorization; it never replaces it.
 */
@Component
@RequiredArgsConstructor
public class HighRiskChangePolicy {

    public static final int MIN_REASON = 10;
    public static final int MAX_REASON = 500;

    private final PermissionCatalogue permissionCatalogue;
    private final GovernanceFenceService fences;

    /** The high-risk items among these authorities ("module:ACTION:SCOPE" or "module:ACTION"). */
    public List<Item> classify(Collection<String> authorities) {
        List<Item> items = new ArrayList<>();
        for (String authority : new LinkedHashSet<>(authorities)) {
            String[] parts = authority.split(":");
            if (parts.length < 2) continue;
            String moduleAction = parts[0] + ":" + parts[1];
            if (fences.isFenced(moduleAction)) {
                items.add(new Item(authority, label(parts), "FENCED"));
            } else if (permissionCatalogue.leaf(parts[0]).map(PermissionCatalogue.Node::high).orElse(false)) {
                items.add(new Item(authority, label(parts), "HIGH_SENSITIVITY"));
            }
        }
        return items;
    }

    /**
     * Throws 428 when {@code items} is non-empty and the request is not confirmed with a reason; throws 400 for
     * a confirmed request whose reason is too short or too long.
     */
    public static void requireConfirmed(List<Item> items, Boolean confirmHighRisk, String reason) {
        if (items.isEmpty()) return;
        if (!Boolean.TRUE.equals(confirmHighRisk) || reason == null || reason.isBlank()) {
            throw new HighRiskConfirmationRequiredException(items);
        }
        validateReason(reason);
    }

    /** A mandatory reason: trimmed, {@value #MIN_REASON}..{@value #MAX_REASON} characters. Returns it trimmed. */
    public static String validateReason(String reason) {
        String r = reason == null ? "" : reason.trim();
        if (r.length() < MIN_REASON)
            throw new IllegalArgumentException("Give a reason of at least " + MIN_REASON + " characters.");
        if (r.length() > MAX_REASON)
            throw new IllegalArgumentException("The reason can be at most " + MAX_REASON + " characters.");
        return r;
    }

    private String label(String[] parts) {
        String name = permissionCatalogue.leaf(parts[0]).map(PermissionCatalogue.Node::name).orElse(parts[0]);
        return name + " · " + parts[1] + (parts.length > 2 ? " (" + parts[2] + ")" : "");
    }
}
