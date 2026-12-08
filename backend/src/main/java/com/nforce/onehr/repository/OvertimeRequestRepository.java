package com.nforce.onehr.repository;

import com.nforce.onehr.entity.OvertimeRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface OvertimeRequestRepository extends JpaRepository<OvertimeRequest, UUID> {

    List<OvertimeRequest> findByEmployeeUserIdOrderByCreatedAtDesc(UUID employeeUserId);

    // Backs OvertimeRequestService#listPendingForApprover's company-wide (not manager-scoped)
    // HR/Super Admin branch — joins User to exclude soft-deleted requesters' overtime requests.
    @Query("SELECT o FROM OvertimeRequest o JOIN User u ON u.id = o.employeeUserId "
         + "WHERE o.status = :status AND u.deletedAt IS NULL")
    List<OvertimeRequest> findByStatus(@Param("status") String status);

    // Backs the "Overtime Requests" report card (ONEHR-109) — a manager's team over a date range.
    List<OvertimeRequest> findByEmployeeUserIdInAndWorkDateBetween(
            Collection<UUID> employeeUserIds, LocalDate from, LocalDate to);

    /** HR Revert: the request row locked for the rest of the transaction. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT r FROM OvertimeRequest r WHERE r.id = :id")
    java.util.Optional<OvertimeRequest> findLockedById(@org.springframework.data.repository.query.Param("id") java.util.UUID id);
}
