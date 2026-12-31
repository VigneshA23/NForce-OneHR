package com.nforce.onehr.repository;

import com.nforce.onehr.entity.PayrollRunPayAction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PayrollRunPayActionRepository extends JpaRepository<PayrollRunPayAction, UUID> {

    List<PayrollRunPayAction> findByPayrollRunId(UUID payrollRunId);

    Optional<PayrollRunPayAction> findByPayrollRunIdAndEmployeeId(UUID payrollRunId, UUID employeeId);
}
