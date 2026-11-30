package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ExitEventRepository extends JpaRepository<ExitEvent, UUID> {
    List<ExitEvent> findByCaseIdOrderByCreatedAtAsc(UUID caseId);
}
