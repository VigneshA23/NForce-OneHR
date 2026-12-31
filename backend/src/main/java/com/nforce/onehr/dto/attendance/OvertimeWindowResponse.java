package com.nforce.onehr.dto.attendance;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** The days an employee can request overtime for right now: up to {@code today}, except the {@code waiting} ones. */
public record OvertimeWindowResponse(LocalDate today, List<Waiting> waiting) {

    /** A day whose shift is still running or yet to start: requests open at {@code shiftEndAt} (the employee's local time). */
    public record Waiting(LocalDate workDate, LocalDateTime shiftEndAt) {}
}
