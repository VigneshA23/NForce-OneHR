package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "policies")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Policy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, length = 20)
    private String version;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false, name = "scope", length = 200)
    @Builder.Default
    private String audience = "All Employees";

    @Column(nullable = false)
    @Builder.Default
    private boolean required = true;

    @Column(name = "published_at", nullable = false, columnDefinition = "TIMESTAMPTZ")
    @Builder.Default
    private Instant publishedAt = Instant.now();

    @Column(name = "published_by")
    private UUID publishedBy;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    // Version chain, for the explicit "Publish New Version" action (distinct from the
    // metadata-only edit) — every version is its own row; previousVersionId links to the row it
    // superseded. Every existing/first-published policy is version 1 of its own chain.
    @Column(name = "version_number", nullable = false)
    @Builder.Default
    private Integer versionNumber = 1;

    @Column(name = "previous_version_id")
    private Long previousVersionId;

    // Optional attachment (image/PDF/Word) — mirrors HelpdeskReply's inline attachment columns.
    // Backed by V200__add_policy_attachment.sql (attachment_name/type/size/data); attachmentType
    // and attachmentSize aren't exposed on the DTO (see PolicyResponse) but drive the correct
    // Content-Type on download (see PolicyController#getAttachment).
    @Column(name = "attachment_name", length = 255)
    private String attachmentName;

    @Column(name = "attachment_type", length = 100)
    private String attachmentType;

    @Column(name = "attachment_size")
    private Long attachmentSize;

    @Column(name = "attachment_data", columnDefinition = "BYTEA")
    private byte[] attachmentData;

    // V349 / D7: DELETE archives instead of removing the row. Archived rows (and their acknowledgments) are kept;
    // every list query filters them out, and HR Revert can unarchive.
    @Column(name = "archived_at", columnDefinition = "TIMESTAMPTZ")
    private Instant archivedAt;

    @Column(name = "archived_by")
    private UUID archivedBy;

    @Column(name = "archive_reason", columnDefinition = "TEXT")
    private String archiveReason;
}
