package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * V371: a change of the leave-year start month made after balances existed. Leave year {@code fromYear} and later start
 * in {@code startMonth}; {@code reshapedYear} (the year before) now ends on {@code newEnd} instead of {@code oldEnd}.
 */
@Entity
@Table(name = "leave_year_changes")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LeaveYearChange {

    public static final String APPLIED = "APPLIED";
    public static final String UNDONE = "UNDONE";

    @Id
    private UUID id;

    @Column(name = "from_year", nullable = false)
    private int fromYear;

    @Column(name = "start_month", nullable = false)
    private int startMonth;

    @Column(name = "previous_start_month", nullable = false)
    private int previousStartMonth;

    @Column(name = "reshaped_year", nullable = false)
    private int reshapedYear;

    @Column(name = "old_end", nullable = false)
    private LocalDate oldEnd;

    @Column(name = "new_end", nullable = false)
    private LocalDate newEnd;

    @Column(nullable = false, length = 10)
    @Builder.Default
    private String status = APPLIED;

    @Column(columnDefinition = "TEXT")
    private String reason;

    /** What the change did (counts), as JSON. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String summary;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "undone_by")
    private UUID undoneBy;

    @Column(name = "undone_at")
    private LocalDateTime undoneAt;
}
