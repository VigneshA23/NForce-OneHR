package com.nforce.onehr.exception;

import org.springframework.security.access.AccessDeniedException;

/** The sender may not appreciate this person. A 403 like any other, but its message is meant for the sender and is returned. */
public class KudosNotAllowedException extends AccessDeniedException {
    public KudosNotAllowedException(String message) {
        super(message);
    }
}
