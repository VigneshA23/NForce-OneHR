package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitClearanceTask;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ExitClearanceTaskRepository extends JpaRepository<ExitClearanceTask, UUID> {
    List<ExitClearanceTask> findByCaseIdOrderByCreatedAtAsc(UUID caseId);
}
