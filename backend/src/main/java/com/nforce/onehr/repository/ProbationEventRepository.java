package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ProbationEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ProbationEventRepository extends JpaRepository<ProbationEvent, UUID> {
    List<ProbationEvent> findByEmployeeUserIdOrderByCreatedAtDesc(UUID employeeUserId);
}
