package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitFnf;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExitFnfRepository extends JpaRepository<ExitFnf, UUID> {
    Optional<ExitFnf> findByCaseId(UUID caseId);

    List<ExitFnf> findByPayrollRunId(UUID payrollRunId);

    List<ExitFnf> findByCaseIdIn(Collection<UUID> caseIds);
}
