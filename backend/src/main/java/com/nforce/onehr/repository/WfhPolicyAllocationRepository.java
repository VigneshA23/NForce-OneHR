package com.nforce.onehr.repository;

import com.nforce.onehr.entity.WfhPolicyAllocation;
import com.nforce.onehr.service.AllocationRanges;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface WfhPolicyAllocationRepository extends JpaRepository<WfhPolicyAllocation, UUID> {

    List<WfhPolicyAllocation> findByEmployeeUserIdOrderByEffectiveFromDesc(UUID employeeUserId);

    List<WfhPolicyAllocation> findByEmployeeUserIdIn(Collection<UUID> employeeUserIds);

    boolean existsByPolicyId(UUID policyId);

    long countByPolicyId(UUID policyId);

    /** The allocation covering {@code date} for one employee (the exclusion constraint guarantees at most one). */
    @Query("SELECT a FROM WfhPolicyAllocation a WHERE a.employeeUserId = :employeeUserId "
            + "AND a.effectiveFrom <= :date AND (a.effectiveTo IS NULL OR a.effectiveTo >= :date)")
    List<WfhPolicyAllocation> findEffectiveAt(@Param("employeeUserId") UUID employeeUserId, @Param("date") LocalDate date);

    /** Every allocation covering {@code date}, for bulk screens and policy employee counts. */
    @Query("SELECT a FROM WfhPolicyAllocation a WHERE a.effectiveFrom <= :date "
            + "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :date)")
    List<WfhPolicyAllocation> findAllEffectiveAt(@Param("date") LocalDate date);

    /**
     * The employee's other rows overlapping [from, to] (a null {@code to} = open-ended), for rejecting a
     * write that would give one employee two policies on a date. Same contract as
     * {@link LeavePlanAllocationRepository#findOverlapping}.
     */
    @Query("SELECT a FROM WfhPolicyAllocation a WHERE a.employeeUserId = :employeeUserId "
            + "AND (:excludeId IS NULL OR a.id <> :excludeId) "
            + "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :from) "
            + "AND a.effectiveFrom <= :to "
            + "ORDER BY a.effectiveFrom")
    List<WfhPolicyAllocation> findOverlappingUntil(@Param("employeeUserId") UUID employeeUserId,
                                              @Param("from") LocalDate from,
                                              @Param("to") LocalDate to,
                                              @Param("excludeId") UUID excludeId);

    /** {@link #findOverlappingUntil} with a null {@code to} (open-ended) as {@link AllocationRanges#OPEN_END}. */
    default List<WfhPolicyAllocation> findOverlapping(UUID employeeUserId, LocalDate from, LocalDate to, UUID excludeId) {
        return findOverlappingUntil(employeeUserId, from, to == null ? AllocationRanges.OPEN_END : to, excludeId);
    }
}
