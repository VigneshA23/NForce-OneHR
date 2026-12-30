package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.Formula;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "project_allocations")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ProjectAllocation {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "employee_user_id", nullable = false)
    private UUID employeeUserId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "capacity_percent", nullable = false)
    private Integer capacityPercent;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    /** Null = no end date of its own: it runs to the project's end date, or is ongoing if the project has none. */
    @Column(name = "end_date")
    private LocalDate endDate;

    /** Read-only copy of the project's end date, so a later change to the project is followed. */
    @Formula("(SELECT p.end_date FROM projects p WHERE p.id = project_id)")
    private LocalDate projectEndDate;

    /** Set when the allocation ends before its planned endDate; null = still running to plan. */
    @Column(name = "actual_end_date")
    private LocalDate actualEndDate;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMPTZ")
    @Builder.Default
    private Instant createdAt = Instant.now();

    /** Stands in for "no end date" wherever dates are compared. */
    public static final LocalDate NO_END = LocalDate.of(9999, 12, 31);

    /** The planned end to show: its own, else the project's; null = ongoing. */
    public LocalDate shownEnd() {
        return endDate != null ? endDate : projectEndDate;
    }

    /** The planned end for comparisons: never null. */
    public LocalDate plannedEnd() {
        LocalDate end = shownEnd();
        return end != null ? end : NO_END;
    }

    /** The day the allocation really ends: the release date if released early, else the planned end. Never null. */
    public LocalDate effectiveEnd() {
        return actualEndDate != null ? actualEndDate : plannedEnd();
    }
}
