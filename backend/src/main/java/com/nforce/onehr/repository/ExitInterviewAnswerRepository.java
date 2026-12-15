package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitInterviewAnswer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
public interface ExitInterviewAnswerRepository extends JpaRepository<ExitInterviewAnswer, UUID> {
    List<ExitInterviewAnswer> findByResponseId(UUID responseId);

    List<ExitInterviewAnswer> findByResponseIdIn(Collection<UUID> responseIds);
}
