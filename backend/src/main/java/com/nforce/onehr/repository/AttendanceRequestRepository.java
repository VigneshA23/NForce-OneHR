package com.nforce.onehr.repository;

import com.nforce.onehr.entity.AttendanceRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface AttendanceRequestRepository extends JpaRepository<AttendanceRequest, UUID> {

    List<AttendanceRequest> findByEmployeeUserIdOrderByCreatedAtDesc(UUID employeeUserId);

    // Backs AttendanceRequestService#listPendingForApprover's company-wide (not manager-scoped)
    // HR/Super Admin branch — joins User to exclude soft-deleted requesters' WFH/Partial Day
    // requests.
    @Query("SELECT r FROM AttendanceRequest r JOIN User u ON u.id = r.employeeUserId "
         + "WHERE r.status = :status AND u.deletedAt IS NULL")
    List<AttendanceRequest> findByStatus(@Param("status") String status);

    // Backs the Partial Day monthly-hours cap — see AttendanceRequestService.resolvePartialDayHours.
    List<AttendanceRequest> findByEmployeeUserIdAndRequestTypeAndRequestDateBetween(
            UUID employeeUserId, String requestType, LocalDate from, LocalDate to);

    // Backs the WFH one-request-per-date rule — see AttendanceRequestService.submit. Partial Day
    // deliberately has no equivalent: multiple same-day Partial Day requests are fine as long as
    // their combined minutes stay within the monthly cap (see partialDayHoursUsedInMonth).
    List<AttendanceRequest> findByEmployeeUserIdAndRequestTypeAndRequestDate(
            UUID employeeUserId, String requestType, LocalDate requestDate);

    // WFH-04: the Approval Center's withdrawn / cancelled list, and the approved requests HR can still cancel.
    List<AttendanceRequest> findByStatusAndCancelledAtAfter(String status, java.time.LocalDateTime since);

    List<AttendanceRequest> findByRequestDateGreaterThanEqualAndStatus(LocalDate from, String status);

    // WFH-03: every day of one multi-day request.
    List<AttendanceRequest> findByRequestGroupId(java.util.UUID requestGroupId);

    // Backs the "Partial Day Requests" / "Working Remotely (WFH/OD) Requests" report cards
    // (ONEHR-109) — a manager's team, one request type, over a date range.
    List<AttendanceRequest> findByEmployeeUserIdInAndRequestTypeAndRequestDateBetween(
            Collection<UUID> employeeUserIds, String requestType, LocalDate from, LocalDate to);

    // My Team's "WFH / On duty" card and calendar — approved requests only.
    List<AttendanceRequest> findByEmployeeUserIdInAndRequestTypeAndStatusAndRequestDateBetween(
            Collection<UUID> employeeUserIds, String requestType, String status, LocalDate from, LocalDate to);

    // The AI assistant's organisation-wide "who is working from home" for HR/Super Admin.
    List<AttendanceRequest> findByRequestTypeAndStatusAndRequestDateBetween(
            String requestType, String status, LocalDate from, LocalDate to);

    /** HR Revert: the request row locked for the rest of the transaction. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT r FROM AttendanceRequest r WHERE r.id = :id")
    java.util.Optional<AttendanceRequest> findLockedById(@org.springframework.data.repository.query.Param("id") java.util.UUID id);
}
