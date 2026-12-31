package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitClearanceTask;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ExitClearanceTaskRepository extends JpaRepository<ExitClearanceTask, UUID> {
    List<ExitClearanceTask> findByCaseIdOrderByCreatedAtAsc(UUID caseId);

    List<ExitClearanceTask> findByCaseIdIn(Collection<UUID> caseIds);

    List<ExitClearanceTask> findByDepartmentInAndStatusIn(Collection<String> departments, Collection<String> statuses);

    List<ExitClearanceTask> findByStatusInAndDueDateBefore(Collection<String> statuses, LocalDate date);
}
