package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

@Entity
@Table(name = "exit_interview_answers")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitInterviewAnswer {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "response_id", nullable = false)
    private UUID responseId;

    @Column(name = "question_id", nullable = false)
    private UUID questionId;

    private Integer rating;

    @Column(name = "answer_text")
    private String answerText;
}
