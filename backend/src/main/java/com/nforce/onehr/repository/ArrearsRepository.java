package com.nforce.onehr.repository;

import com.nforce.onehr.entity.Arrears;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface ArrearsRepository extends JpaRepository<Arrears, UUID> {

    List<Arrears> findByEmployeeIdAndStatus(UUID employeeId, String status);

    List<Arrears> findByEmployeeIdIn(List<UUID> employeeIds);

    List<Arrears> findByEmployeeIdAndSourceTypeAndSourceCycleStartAndSourceCycleEnd(UUID employeeId, String sourceType,
            java.time.LocalDate sourceCycleStart, java.time.LocalDate sourceCycleEnd);

    List<Arrears> findByEmployeeIdAndAppliedToRunId(UUID employeeId, UUID appliedToRunId);

    // US-C10 pre-approval summary — every arrears row actually applied to this run, regardless of
    // employee, so the variance list can flag "Arrears" as a driver without one lookup per employee.
    List<Arrears> findByAppliedToRunId(UUID appliedToRunId);
}
