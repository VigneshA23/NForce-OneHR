package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitInterviewResponse;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
public interface ExitInterviewResponseRepository extends JpaRepository<ExitInterviewResponse, UUID> {
    Optional<ExitInterviewResponse> findByCaseId(UUID caseId);

    boolean existsByCaseId(UUID caseId);
}
