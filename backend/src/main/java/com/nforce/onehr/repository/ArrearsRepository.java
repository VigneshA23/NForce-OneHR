package com.nforce.onehr.repository;

import com.nforce.onehr.entity.Arrears;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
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

    java.util.Optional<Arrears> findBySourceId(UUID sourceId);

    List<Arrears> findBySourceCycleStartAndSourceCycleEnd(java.time.LocalDate sourceCycleStart, java.time.LocalDate sourceCycleEnd);

    /** Takes a pending row for one run; 0 when another run already took it, so a row is never paid twice. */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Arrears a SET a.status = 'APPLIED', a.appliedToRunId = :runId WHERE a.id = :id AND a.status = 'PENDING'")
    int claim(@Param("id") UUID id, @Param("runId") UUID runId);

    /** Gives back everything a run took, before its payslips are calculated again. */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Arrears a SET a.status = 'PENDING', a.appliedToRunId = NULL WHERE a.appliedToRunId = :runId AND a.status = 'APPLIED'")
    int releaseRun(@Param("runId") UUID runId);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE Arrears a SET a.status = 'PENDING', a.appliedToRunId = NULL WHERE a.appliedToRunId = :runId AND a.status = 'APPLIED' AND a.employeeId = :employeeId")
    int releaseRunForEmployee(@Param("runId") UUID runId, @Param("employeeId") UUID employeeId);
}
