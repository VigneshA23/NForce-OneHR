package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

/** One question of the configurable exit interview: a 1-5 rating (with a category) or open text. */
@Entity
@Table(name = "exit_interview_questions")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitInterviewQuestion {
    public static final String RATING = "RATING";
    public static final String TEXT = "TEXT";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private int position;

    @Column(nullable = false, length = 10)
    private String kind;

    /** MANAGER, GROWTH, COMPENSATION, CULTURE or any label HR chooses; rating questions only. */
    @Column(length = 20)
    private String category;

    @Column(nullable = false, length = 500)
    private String prompt;

    @Column(nullable = false)
    @Builder.Default
    private boolean required = true;

    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;
}
