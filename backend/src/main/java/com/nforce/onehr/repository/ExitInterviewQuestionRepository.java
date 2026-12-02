package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitInterviewQuestion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;
public interface ExitInterviewQuestionRepository extends JpaRepository<ExitInterviewQuestion, UUID> {
    List<ExitInterviewQuestion> findByActiveTrueOrderByPositionAsc();

    List<ExitInterviewQuestion> findAllByOrderByPositionAsc();
}
