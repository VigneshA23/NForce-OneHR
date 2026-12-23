package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/** US-E12: a generated exit document (relieving letter, experience letter, F&F statement), stored as a PDF. */
@Entity
@Table(name = "exit_documents")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitDocument {
    public static final String RELIEVING = "RELIEVING";
    public static final String EXPERIENCE = "EXPERIENCE";
    public static final String FNF_STATEMENT = "FNF_STATEMENT";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "case_id", nullable = false)
    private UUID caseId;

    @Column(name = "doc_type", nullable = false, length = 20)
    private String docType;

    @Column(name = "file_name", nullable = false, length = 200)
    private String fileName;

    @Basic(fetch = FetchType.LAZY)
    @Column(nullable = false)
    private byte[] content;

    /** Why HR generated an experience letter for an absconding or terminated employee. */
    @Column(name = "override_reason", columnDefinition = "TEXT")
    private String overrideReason;

    @Column(name = "generated_by")
    private UUID generatedBy;

    @Column(name = "generated_at", nullable = false)
    private LocalDateTime generatedAt;

    @Column(name = "emailed_at")
    private LocalDateTime emailedAt;

    @PrePersist
    protected void onCreate() {
        if (generatedAt == null) generatedAt = LocalDateTime.now();
    }
}
