package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/** PRK-07 — one bulk payslip download (who, when, how many files), kept so the same archive can be downloaded again. */
@Entity
@Table(name = "payslip_bulk_downloads")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PayslipBulkDownload {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "payroll_run_id", nullable = false)
    private UUID payrollRunId;

    @Column(name = "requested_by", nullable = false)
    private UUID requestedBy;

    @Column(name = "requested_at", nullable = false)
    private LocalDateTime requestedAt;

    @Column(name = "file_count", nullable = false)
    private int fileCount;

    @Column(name = "file_name", nullable = false, length = 200)
    private String fileName;

    @Column(name = "employee_ids", nullable = false, columnDefinition = "text")
    private String employeeIds;
}
