package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** Append-only probation history of an employee: SET, REVISED, EXTENDED, CONFIRMED, REMOVED. */
@Entity
@Table(name = "probation_events")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ProbationEvent {
    public static final String SET = "SET";
    public static final String REVISED = "REVISED";
    public static final String EXTENDED = "EXTENDED";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String AUTO_CONFIRMED = "AUTO_CONFIRMED";
    public static final String REMOVED = "REMOVED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "employee_user_id", nullable = false)
    private UUID employeeUserId;

    @Column(nullable = false, length = 30)
    private String event;

    @Column(name = "old_end_date")
    private LocalDate oldEndDate;

    @Column(name = "new_end_date")
    private LocalDate newEndDate;

    @Column(name = "confirmation_date")
    private LocalDate confirmationDate;

    private String note;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
