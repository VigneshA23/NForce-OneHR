package com.nforce.onehr.repository;

import com.nforce.onehr.entity.PayrollRunEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PayrollRunEventRepository extends JpaRepository<PayrollRunEvent, UUID> {

    List<PayrollRunEvent> findByPayrollRunIdOrderByCreatedAtDesc(UUID payrollRunId);

    List<PayrollRunEvent> findByPayrollRunIdAndEventTypeOrderByCreatedAtDesc(UUID payrollRunId, String eventType);

    boolean existsByPayrollRunIdAndEventTypeAndNote(UUID payrollRunId, String eventType, String note);
}
