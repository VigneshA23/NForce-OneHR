package com.nforce.onehr.dto;

import jakarta.validation.constraints.NotNull;

/** The signed-in person's notification switches; true = on. */
public record NotificationPreferencesDto(
        @NotNull Boolean emailCopies,
        @NotNull Boolean hrAnnouncements,
        @NotNull Boolean leaveUpdates,
        @NotNull Boolean approvalUpdates,
        @NotNull Boolean documentReminders) {
}
