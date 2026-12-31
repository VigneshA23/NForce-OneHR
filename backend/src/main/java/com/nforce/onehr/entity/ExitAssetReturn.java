package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** US-E09: where one asset held by the exiting employee stands - pending, returned, lost or damaged. */
@Entity
@Table(name = "exit_asset_returns")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitAssetReturn {
    public static final String PENDING = "PENDING";
    public static final String RETURNED = "RETURNED";
    public static final String LOST = "LOST";
    public static final String DAMAGED = "DAMAGED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "case_id", nullable = false)
    private UUID caseId;

    @Column(name = "asset_id", nullable = false)
    private Long assetId;

    @Column(name = "assignment_id")
    private Long assignmentId;

    @Column(nullable = false, length = 12)
    @Builder.Default
    private String status = PENDING;

    @Column(name = "return_condition", length = 20)
    private String returnCondition;

    @Column(name = "returned_on")
    private LocalDate returnedOn;

    /** Mandatory for LOST and DAMAGED; goes to the final settlement as a deduction. */
    @Column(name = "recovery_amount")
    private BigDecimal recoveryAmount;

    private String remarks;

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
