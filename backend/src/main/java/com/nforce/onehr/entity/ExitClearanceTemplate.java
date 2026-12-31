package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

/** One line of the clearance template every approved exit is created from. */
@Entity
@Table(name = "exit_clearance_template")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitClearanceTemplate {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 40)
    private String department;

    @Column(nullable = false, length = 200)
    private String title;

    /** The task is due this many days before the last working day. */
    @Column(name = "due_days_before_lwd", nullable = false)
    @Builder.Default
    private int dueDaysBeforeLwd = 3;

    @Column(name = "tracks_assets", nullable = false)
    private boolean tracksAssets;

    @Column(name = "auto_key", length = 30)
    private String autoKey;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;
}
