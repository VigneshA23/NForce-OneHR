package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/** Singleton (id = 1): notice periods and the manager SLA. */
@Entity
@Table(name = "exit_settings")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitSettings {
    public static final short SINGLETON_ID = 1;

    @Id
    @Builder.Default
    private short id = SINGLETON_ID;

    @Column(name = "notice_days_confirmed", nullable = false)
    @Builder.Default
    private int noticeDaysConfirmed = 60;

    @Column(name = "notice_days_probation", nullable = false)
    @Builder.Default
    private int noticeDaysProbation = 30;

    @Column(name = "manager_sla_days", nullable = false)
    @Builder.Default
    private int managerSlaDays = 3;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    protected void touch() {
        updatedAt = LocalDateTime.now();
    }
}
