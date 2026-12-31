package com.nforce.onehr.exception;

import java.util.List;

/**
 * A high-risk change (V346 governance) was submitted without {@code confirmHighRisk: true} and a reason.
 * Mapped to 428 Precondition Required with the list of what makes it high-risk, so the client can show a
 * confirmation step and resubmit. Nothing has been written when this is thrown.
 */
public class HighRiskConfirmationRequiredException extends RuntimeException {

    /** One reason the change is high-risk: the authority (or subject) and a human label. */
    public record Item(String key, String label, String kind) {}

    private final transient List<Item> items;

    public HighRiskConfirmationRequiredException(List<Item> items) {
        super("This is a high-risk change. Confirm it and give a reason (at least 10 characters).");
        this.items = List.copyOf(items);
    }

    public List<Item> getItems() {
        return items;
    }
}
