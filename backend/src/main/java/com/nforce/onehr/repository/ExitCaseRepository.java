package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitCase;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExitCaseRepository extends JpaRepository<ExitCase, UUID> {

    List<ExitCase> findByEmployeeUserIdOrderByCreatedAtDesc(UUID employeeUserId);

    Optional<ExitCase> findFirstByEmployeeUserIdAndStatusIn(UUID employeeUserId, Collection<String> statuses);

    List<ExitCase> findByEmployeeUserIdInOrderByCreatedAtDesc(Collection<UUID> employeeUserIds);

    List<ExitCase> findAllByOrderByCreatedAtDesc();

    List<ExitCase> findByStatus(String status);

    List<ExitCase> findByStatusIn(Collection<String> statuses);

    long countByStatus(String status);
}
