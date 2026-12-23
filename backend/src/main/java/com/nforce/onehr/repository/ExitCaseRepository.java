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

    /** PRK-04: exits whose last working day falls in a payroll cycle, for the given employees. */
    @org.springframework.data.jpa.repository.Query("SELECT c FROM ExitCase c WHERE c.employeeUserId IN :ids AND c.finalLwd BETWEEN :from AND :to AND c.status IN :statuses")
    List<ExitCase> findInCycle(@org.springframework.data.repository.query.Param("ids") Collection<UUID> ids,
            @org.springframework.data.repository.query.Param("from") java.time.LocalDate from,
            @org.springframework.data.repository.query.Param("to") java.time.LocalDate to,
            @org.springframework.data.repository.query.Param("statuses") Collection<String> statuses);

    List<ExitCase> findByStatusIn(Collection<String> statuses);

    long countByStatus(String status);
}
