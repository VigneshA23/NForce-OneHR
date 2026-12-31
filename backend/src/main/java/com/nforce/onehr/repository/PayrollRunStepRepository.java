package com.nforce.onehr.repository;

import com.nforce.onehr.entity.PayrollRunStep;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PayrollRunStepRepository extends JpaRepository<PayrollRunStep, UUID> {

    List<PayrollRunStep> findByPayrollRunId(UUID payrollRunId);

    Optional<PayrollRunStep> findByPayrollRunIdAndStepKey(UUID payrollRunId, String stepKey);
}
