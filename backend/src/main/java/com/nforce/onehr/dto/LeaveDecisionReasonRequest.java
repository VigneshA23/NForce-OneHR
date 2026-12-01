package com.nforce.onehr.dto;

import jakarta.validation.constraints.Size;

/** LV-08: an optional note with a decision (a rejection of a cancellation needs one, checked in the service). */
public record LeaveDecisionReasonRequest(@Size(max = 1000) String reason) {}
