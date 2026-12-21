package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LeaveRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Repository
public interface LeaveRequestRepository extends JpaRepository<LeaveRequest, UUID> {

    // JOIN FETCH r.leaveType so LeaveService#listMyRequests's mapping of every row through
    // toRequestResponse (which reads r.getLeaveType().getCode()/getName()) doesn't lazily
    // hit the DB once per row — leaveType is @ManyToOne(LAZY) (see LeaveRequest.java).
    @Query("SELECT r FROM LeaveRequest r JOIN FETCH r.leaveType WHERE r.employeeUserId = :employeeUserId "
            + "ORDER BY r.createdAt DESC")
    List<LeaveRequest> findByEmployeeUserIdOrderByCreatedAtDesc(@Param("employeeUserId") UUID employeeUserId);

    // Backs audit-log target search — resolves which leave requests belong to a set of employees.
    /**
     * Leave plan versions: the requests of these employees and leave types, in this status, starting in [from, to] —
     * the leave a rule change may concern ("not recalculated"). Every parameter has a value (see the Postgres null gotcha).
     */
    @Query("SELECT COUNT(r) FROM LeaveRequest r WHERE r.employeeUserId IN :employeeUserIds AND r.leaveType.id IN :typeIds "
            + "AND r.status = :status AND r.startDate >= :from AND r.startDate <= :to")
    long countForPlanChange(@Param("employeeUserIds") Collection<UUID> employeeUserIds, @Param("typeIds") Collection<UUID> typeIds,
                            @Param("status") String status, @Param("from") LocalDate from, @Param("to") LocalDate to);

    @Query("SELECT r.id FROM LeaveRequest r WHERE r.employeeUserId IN :employeeUserIds")
    Set<UUID> findIdsByEmployeeUserIdIn(Collection<UUID> employeeUserIds);

    // JOIN FETCH r.leaveType — backs LeaveService#listPendingApprovals's non-override branch,
    // same N+1 rationale as findByEmployeeUserIdOrderByCreatedAtDesc above.
    @Query("SELECT r FROM LeaveRequest r JOIN FETCH r.leaveType WHERE r.employeeUserId IN :employeeUserIds "
            + "AND r.status = :status ORDER BY r.createdAt ASC")
    List<LeaveRequest> findByEmployeeUserIdInAndStatusOrderByCreatedAtAsc(
            @Param("employeeUserIds") Collection<UUID> employeeUserIds, @Param("status") String status);

    // JOIN FETCH r.leaveType — backs LeaveService#listTeamLeave and #listPeerLeave, same N+1
    // rationale as findByEmployeeUserIdOrderByCreatedAtDesc above.
    @Query("SELECT r FROM LeaveRequest r JOIN FETCH r.leaveType WHERE r.employeeUserId IN :employeeUserIds "
            + "AND r.status = :status AND r.startDate <= :to AND r.endDate >= :from")
    List<LeaveRequest> findByEmployeeUserIdInAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
            @Param("employeeUserIds") Collection<UUID> employeeUserIds, @Param("status") String status,
            @Param("to") LocalDate to, @Param("from") LocalDate from);

    // Organization-wide equivalent of the above — no employeeUserId scoping. Backs the HR
    // dashboard's "On Leave" KPI (see LeaveService#listOrgLeave). JOIN FETCH r.leaveType for the
    // same N+1 reason as the other list-backing queries in this file. Joins User to exclude
    // soft-deleted requesters — org-wide views aren't scoped through EmployeeManagerHistoryRepository
    // (unlike the manager-scoped queries above), so this is the only place deleted employees'
    // leave requests get filtered out of the HR-wide view.
    @Query("SELECT r FROM LeaveRequest r JOIN FETCH r.leaveType JOIN User u ON u.id = r.employeeUserId "
            + "WHERE r.status = :status AND r.startDate <= :to AND r.endDate >= :from AND u.deletedAt IS NULL")
    List<LeaveRequest> findByStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
            @Param("status") String status, @Param("to") LocalDate to, @Param("from") LocalDate from);

    // Organization-wide pending queue, no employeeUserId scoping — backs HR_ADMIN/SUPER_ADMIN
    // visibility in Approval Center (see LeaveService#listPendingApprovals's override branch).
    // JOIN FETCH r.leaveType for the same N+1 reason as the other list-backing queries in this
    // file. Joins User to exclude soft-deleted requesters, same reasoning as the query above.
    @Query("SELECT r FROM LeaveRequest r JOIN FETCH r.leaveType JOIN User u ON u.id = r.employeeUserId "
            + "WHERE r.status = :status AND u.deletedAt IS NULL ORDER BY r.createdAt ASC")
    List<LeaveRequest> findByStatusOrderByCreatedAtAsc(@Param("status") String status);

    // Backs LeaveService#submitRequest's overlapping-request guard: true if the employee already
    // has a request in one of the given statuses (PENDING/APPROVED) whose date range overlaps the
    // new request's [startDate, endDate] (pass the new request's endDate as startDateAtOrBefore
    // and its startDate as endDateAtOrAfter — the standard range-overlap test). REJECTED is
    // deliberately excluded by the caller's status set, not by this query, so a rejected request
    // never blocks a new overlapping submission.
    boolean existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
            UUID employeeUserId, Collection<String> statuses, LocalDate startDateAtOrBefore, LocalDate endDateAtOrAfter);

    // Same overlap guard as above, used by LeaveService#update: excludes the request being edited
    // itself so editing a request's dates doesn't flag it as overlapping with its own prior range.
    boolean existsByEmployeeUserIdAndStatusInAndStartDateLessThanEqualAndEndDateGreaterThanEqualAndIdNot(
            UUID employeeUserId, Collection<String> statuses, LocalDate startDateAtOrBefore, LocalDate endDateAtOrAfter,
            UUID excludedId);

    /** LV-14: requests for one optional holiday in these statuses. */
    long countByHolidayIdAndStatusIn(UUID holidayId, java.util.Collection<String> statuses);

    // LV-02 rule checks: the employee's PENDING/APPROVED requests (any type) overlapping [from, to] —
    // request counts per month/year, adjacent leave for clubbing and consecutive-day limits.
    @Query("SELECT r FROM LeaveRequest r JOIN FETCH r.leaveType WHERE r.employeeUserId = :employeeUserId "
            + "AND r.status IN :statuses AND r.startDate <= :to AND r.endDate >= :from ORDER BY r.startDate")
    List<LeaveRequest> findActiveInRange(@Param("employeeUserId") UUID employeeUserId,
                                         @Param("statuses") Collection<String> statuses,
                                         @Param("from") LocalDate from, @Param("to") LocalDate to);

    // Backs LeaveBalanceService's pending reservations (V310): PENDING requests of one leave type
    // overlapping [from, to]. Reservations are split per leave year in Java, so a request spanning
    // Dec/Jan reserves its December days against one year and its January days against the next.
    @Query("SELECT r FROM LeaveRequest r WHERE r.employeeUserId = :employeeUserId AND r.leaveType.id = :leaveTypeId "
            + "AND r.status = 'PENDING' AND r.startDate <= :to AND r.endDate >= :from")
    List<LeaveRequest> findPendingOverlapping(@Param("employeeUserId") UUID employeeUserId,
                                              @Param("leaveTypeId") UUID leaveTypeId,
                                              @Param("from") LocalDate from,
                                              @Param("to") LocalDate to);

    // The same for every employee and leave type at once: the crediting preview works out the balance of every
    // line from one query instead of one per (employee, type).
    @Query("SELECT r FROM LeaveRequest r WHERE r.status = 'PENDING' AND r.startDate <= :to AND r.endDate >= :from")
    List<LeaveRequest> findAllPendingOverlapping(@Param("from") LocalDate from, @Param("to") LocalDate to);

    // Leave-year change (V371): every employee's requests in these statuses overlapping [from, to] — approved leave
    // whose dates move to another leave year, pending leave to re-check — with the leave type loaded.
    @Query("SELECT r FROM LeaveRequest r JOIN FETCH r.leaveType WHERE r.status IN :statuses "
            + "AND r.startDate <= :to AND r.endDate >= :from ORDER BY r.startDate")
    List<LeaveRequest> findAllInRange(@Param("statuses") Collection<String> statuses,
                                      @Param("from") LocalDate from, @Param("to") LocalDate to);

    // Backs ExpectedWorkHoursService#loadPartialHourLeaveByEmployeeDate: approved HOURLY/
    // QUARTER_DAY leave overlapping [from, to] for a set of employees.
    List<LeaveRequest> findByEmployeeUserIdInAndStatusAndDurationTypeInAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
            Collection<UUID> employeeUserIds, String status, Collection<String> durationTypes, LocalDate to, LocalDate from);

    // US-C04/US-C22 — the row-level counterpart to sumTotalDaysByEmployeeUserIdAndLeaveTypeIdIn...
    // above: the actual LeaveRequest rows behind that sum, needed by US-C22's review-item
    // generation (one row per qualifying request) as well as the sum itself (computed in Java now,
    // so a rejected request's id can be excluded — see PayrollLopCalculationService). JOIN FETCH
    // r.leaveType for the same N+1 reason as this file's other list-backing queries.
    @Query("SELECT r FROM LeaveRequest r JOIN FETCH r.leaveType WHERE r.employeeUserId = :employeeUserId "
            + "AND r.leaveType.id IN :leaveTypeIds AND r.status = :status AND r.startDate BETWEEN :startDate AND :endDate")
    List<LeaveRequest> findByEmployeeUserIdAndLeaveTypeIdInAndStatusAndStartDateBetween(
            @Param("employeeUserId") UUID employeeUserId,
            @Param("leaveTypeIds") Collection<UUID> leaveTypeIds,
            @Param("status") String status,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);

    /** HR Revert: the request row locked for the rest of the transaction. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT r FROM LeaveRequest r WHERE r.id = :id")
    java.util.Optional<LeaveRequest> findLockedById(@org.springframework.data.repository.query.Param("id") java.util.UUID id);

    /** PRK-03 Leave Applied: every leave overlapping the cycle for the run's employees, in the given statuses. */
    @Query("SELECT r FROM LeaveRequest r JOIN FETCH r.leaveType WHERE r.employeeUserId IN :employeeUserIds "
            + "AND r.status IN :statuses AND r.startDate <= :to AND r.endDate >= :from ORDER BY r.startDate, r.createdAt")
    List<LeaveRequest> findInCycle(@Param("employeeUserIds") java.util.Collection<UUID> employeeUserIds,
            @Param("statuses") java.util.Collection<String> statuses, @Param("from") LocalDate from, @Param("to") LocalDate to);
}
