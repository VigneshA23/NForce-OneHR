package com.nforce.onehr.exception;

/** 403 with a message the person needs (e.g. "You can't revert an operation on your own record"). */
public class RevertRefusedException extends RuntimeException {
    public RevertRefusedException(String message) {
        super(message);
    }
}
