package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

@Entity
@Table(name = "attendance_exceptions")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class AttendanceException {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "employee_user_id", nullable = false)
    private UUID employeeUserId;

    @Column(name = "exception_date", nullable = false)
    private LocalDate exceptionDate;

    // Plain string, not a JPA enum — matches the codebase convention (role codes, work mode).
    @Column(name = "exception_type", nullable = false, length = 30)
    private String exceptionType;

    @Column(name = "expected_time")
    private LocalTime expectedTime;

    @Column(name = "actual_time")
    private LocalTime actualTime;

    @Column(name = "minutes_late")
    private Integer minutesLate;

    @Column(name = "status", nullable = false, length = 20)
    @Builder.Default
    private String status = "OPEN";

    @Column(name = "source", nullable = false, length = 30)
    @Builder.Default
    private String source = "SYSTEM";

    @Column(name = "detected_at", nullable = false)
    private LocalDateTime detectedAt;

    // Null until the employee has actually been emailed about this occurrence. Set exclusively by
    // ExceptionService#notifyUnnotifiedExceptions (the scheduled job) — never by the dashboard-load
    // detection path — so detection and notification are independent: an exception can be detected
    // (e.g. by an HR Admin opening the Exceptions dashboard) hours before the scheduled job is the
    // one that actually sends the email.
    @Column(name = "notified_at")
    private LocalDateTime notifiedAt;

    // Set when the policy held this occurrence's penalty back for its buffer period (BUFFER_PENDING):
    // the first day the penalty may apply. The nightly job re-evaluates it from then on and clears it.
    // Only buffer-held occurrences are re-evaluated - never ones the policy decided not to penalise.
    @Column(name = "penalty_due_on")
    private LocalDate penaltyDueOn;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        createdAt = now;
        if (detectedAt == null) detectedAt = now;
    }
}
