package com.nforce.onehr.repository;

import com.nforce.onehr.entity.BenchStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BenchStatusRepository extends JpaRepository<BenchStatus, UUID> {

    boolean existsByEmployeeUserIdAndActiveTrue(UUID employeeUserId);

    Optional<BenchStatus> findByEmployeeUserIdAndActiveTrue(UUID employeeUserId);

    /** US-A02: the active bench rows for an already-scoped set of employees. */
    List<BenchStatus> findByActiveTrueAndEmployeeUserIdIn(Collection<UUID> employeeUserIds);

    /** Utilization report: every bench episode (closed ones included) for these employees, since a
     *  past period's bench exclusion depends on whether they were on bench AT that period's date,
     *  not on whether they're on bench right now. */
    List<BenchStatus> findByEmployeeUserIdIn(Collection<UUID> employeeUserIds);

    /** Every active episode: the nightly job, the HR list, the dashboard and the cost view all start here. */
    List<BenchStatus> findByActiveTrue();

    long countByActiveTrue();

    /**
     * Active episodes whose employee is still active and not deleted: what the headcount, bench %
     * and aggregate cost count. An episode left open when its employee was made inactive stays in
     * {@link #findByActiveTrue()} (so HR can still see and end it) but is no longer on the books.
     */
    @Query("SELECT b FROM BenchStatus b WHERE b.active = true AND EXISTS (SELECT 1 FROM Employee e "
            + "WHERE e.userId = b.employeeUserId AND e.user.deletedAt IS NULL AND e.user.active = true)")
    List<BenchStatus> findActiveForActiveEmployees();

    @Query("SELECT COUNT(b) FROM BenchStatus b WHERE b.active = true AND EXISTS (SELECT 1 FROM Employee e "
            + "WHERE e.userId = b.employeeUserId AND e.user.deletedAt IS NULL AND e.user.active = true)")
    long countActiveForActiveEmployees();

    /** Ended episodes, most recently ended first (US-A06 reporting history). */
    List<BenchStatus> findByActiveFalseOrderByEndDateDescStartDateDesc();
}
