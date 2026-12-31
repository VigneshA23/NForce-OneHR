package com.nforce.onehr.exception;

import org.springframework.security.access.AccessDeniedException;

import java.util.List;

/**
 * Refused because the change would cross the Account Owner's security boundary (V346): assigning a fenced
 * permission without delegation authority, managing an Account Owner's account, and similar. A 403 like any
 * other access denial, but its message is returned to the client (the generic handler hides messages).
 */
public class GovernanceBoundaryException extends AccessDeniedException {

    /** The fenced authorities that were missing a delegation, when that is the reason (else empty). */
    private final List<String> authorities;

    public GovernanceBoundaryException(String message) {
        this(message, List.of());
    }

    public GovernanceBoundaryException(String message, List<String> authorities) {
        super(message);
        this.authorities = authorities == null ? List.of() : List.copyOf(authorities);
    }

    public List<String> getAuthorities() {
        return authorities;
    }
}
