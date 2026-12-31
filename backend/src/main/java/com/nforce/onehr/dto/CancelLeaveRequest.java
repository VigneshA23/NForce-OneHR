package com.nforce.onehr.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * LV-08: cancel an approved request. {@code from} / {@code to} null = every day; otherwise the days cancelled,
 * which must start on the leave's first day or end on its last (the rest stays one leave).
 */
public record CancelLeaveRequest(LocalDate from, LocalDate to, @NotBlank @Size(max = 1000) String reason) {}
