package com.nforce.onehr.repository;

import com.nforce.onehr.entity.EmployeeCompensation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface EmployeeCompensationRepository extends JpaRepository<EmployeeCompensation, UUID> {

    // JOIN FETCH the structure — EmployeeCompensationService#toResponse always reads
    // structure.getName(), same N+1 rationale as SalaryStructureComponentRepository's own queries.
    @Query("SELECT c FROM EmployeeCompensation c JOIN FETCH c.structure WHERE c.employeeId = :employeeId AND c.effectiveTo IS NULL")
    Optional<EmployeeCompensation> findByEmployeeIdAndEffectiveToIsNull(@Param("employeeId") UUID employeeId);

    @Query("SELECT c FROM EmployeeCompensation c JOIN FETCH c.structure WHERE c.employeeId = :employeeId ORDER BY c.effectiveFrom DESC")
    List<EmployeeCompensation> findByEmployeeIdOrderByEffectiveFromDesc(@Param("employeeId") UUID employeeId);

    @Modifying
    @Query("UPDATE EmployeeCompensation c SET c.effectiveTo = :effectiveTo WHERE c.employeeId = :employeeId AND c.effectiveTo IS NULL")
    void closeCurrentEntry(@Param("employeeId") UUID employeeId, @Param("effectiveTo") LocalDate effectiveTo);

    // US-C08 — every employee's compensation row effective on a given date (point-in-time, not
    // "whatever's current now"), used to discover who's included in a run and with what
    // structure/CTC, correct even if generation happens well after the cycle closed.
    @Query("SELECT c FROM EmployeeCompensation c JOIN FETCH c.structure "
         + "WHERE c.effectiveFrom <= :date AND (c.effectiveTo IS NULL OR c.effectiveTo > :date)")
    List<EmployeeCompensation> findAllEffectiveAt(@Param("date") LocalDate date);

    // US-C27 — the single-employee version of findAllEffectiveAt, for rollbackEmployeePayslip's
    // targeted recompute (reads whatever compensation is effective NOW for this employee at the
    // run's own cycle end, same point-in-time reasoning as the bulk query above).
    @Query("SELECT c FROM EmployeeCompensation c JOIN FETCH c.structure "
         + "WHERE c.employeeId = :employeeId AND c.effectiveFrom <= :date AND (c.effectiveTo IS NULL OR c.effectiveTo > :date)")
    Optional<EmployeeCompensation> findByEmployeeIdAndEffectiveAt(@Param("employeeId") UUID employeeId, @Param("date") LocalDate date);

    // Every compensation row ever created, across every employee — the org-wide "who was revised
    // when" admin view (Keka's own Employee Compensation screen has no equivalent of this; it was
    // asked for directly). Newest first, same JOIN FETCH rationale as the other queries here.
    @Query("SELECT c FROM EmployeeCompensation c JOIN FETCH c.structure ORDER BY c.createdAt DESC")
    List<EmployeeCompensation> findAllByOrderByCreatedAtDesc();

    // Keka restyle — "Employee CTC Report" (§3.6), a chosen date range across every employee: any
    // row whose own effective window overlaps [start, end] at all (not just rows starting inside
    // it), same overlap test findAllEffectiveAt uses for a single instant.
    @Query("SELECT c FROM EmployeeCompensation c JOIN FETCH c.structure "
         + "WHERE c.effectiveFrom <= :end AND (c.effectiveTo IS NULL OR c.effectiveTo >= :start) "
         + "ORDER BY c.effectiveFrom DESC")
    List<EmployeeCompensation> findAllEffectiveBetween(@Param("start") LocalDate start, @Param("end") LocalDate end);

    /** Current (and future-dated) salaries on one structure. */
    @Query("SELECT c FROM EmployeeCompensation c WHERE c.structure.id = :structureId AND c.effectiveTo IS NULL")
    List<EmployeeCompensation> findCurrentByStructureId(@Param("structureId") UUID structureId);
}
