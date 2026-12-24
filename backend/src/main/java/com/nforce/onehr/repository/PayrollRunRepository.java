package com.nforce.onehr.repository;

import com.nforce.onehr.entity.PayrollRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PayrollRunRepository extends JpaRepository<PayrollRun, UUID> {

    Optional<PayrollRun> findByPayGroupIdAndCycleStartAndCycleEnd(UUID payGroupId, LocalDate cycleStart, LocalDate cycleEnd);

    List<PayrollRun> findByPayGroupIdOrderByCycleStartDesc(UUID payGroupId);

    /** The earliest run of a pay group in one of these statuses (the open month that blocks a cycle-day change). */
    Optional<PayrollRun> findFirstByPayGroupIdAndStatusInOrderByCycleStartAsc(UUID payGroupId, List<String> statuses);

    // US-C27's "rollback only allowed while the next cycle is not locked" guard — any run for the
    // same pay group with a later cycleStart that's already LOCKED blocks an unlock.
    @Query("SELECT r FROM PayrollRun r WHERE r.payGroupId = :payGroupId AND r.cycleStart > :cycleStart "
         + "AND r.status = 'LOCKED'")
    List<PayrollRun> findLaterLockedRuns(@Param("payGroupId") UUID payGroupId, @Param("cycleStart") LocalDate cycleStart);

    // US-C10 pre-approval summary — the most recent already-finalized cycle for this pay group, to
    // compare this run's totals/employees against. OPEN/PROCESSED runs are excluded: their totals
    // are still in flux and wouldn't be a meaningful "last month" baseline.
    @Query("SELECT r FROM PayrollRun r WHERE r.payGroupId = :payGroupId AND r.cycleStart < :cycleStart "
         + "AND r.status = 'LOCKED' ORDER BY r.cycleStart DESC LIMIT 1")
    Optional<PayrollRun> findPreviousFinalizedRun(@Param("payGroupId") UUID payGroupId, @Param("cycleStart") LocalDate cycleStart);
}
