package com.nforce.onehr.exception;

import java.util.List;

/** 409: the revert/redo can't go ahead; {@link #getBlockers()} says why, one line per problem. */
public class RevertBlockedException extends IllegalStateException {

    private final List<String> blockers;

    public RevertBlockedException(String message, List<String> blockers) {
        super(message);
        this.blockers = List.copyOf(blockers);
    }

    public List<String> getBlockers() {
        return blockers;
    }
}
