package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExpenseClaim;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Repository
public interface ExpenseClaimRepository extends JpaRepository<ExpenseClaim, UUID> {

    List<ExpenseClaim> findByEmployeeUserIdOrderByCreatedAtDesc(UUID employeeUserId);

    // ── Summary projections (every column except the potentially multi-MB receiptUrl) ──
    // Used by every LIST endpoint (My Claims, pending-for-manager, pending-for-final-approver,
    // cleared-for-payroll, team claims) — see ExpenseClaimSummary's Javadoc. The single-claim
    // methods above still return full entities: approve/reject/markPaid etc. need the real
    // entity to mutate and save, and there's only ever one row in flight there, not N.

    @Query("SELECT new com.nforce.onehr.repository.ExpenseClaimSummary(c.id, c.employeeUserId, "
         + "c.categoryId, c.amount, c.expenseDate, c.businessPurpose, c.status, c.managerDecidedBy, "
         + "c.managerDecidedAt, c.managerRejectionReason, c.managerApprovedByRole, c.finalDecidedBy, c.finalDecidedAt, "
         + "c.finalRejectionReason, c.paidAt, c.createdAt, c.requiresSecondApproval, c.pendingFinalStage) "
         + "FROM ExpenseClaim c WHERE c.employeeUserId = :employeeUserId ORDER BY c.createdAt DESC")
    List<ExpenseClaimSummary> findSummaryByEmployeeUserIdOrderByCreatedAtDesc(@Param("employeeUserId") UUID employeeUserId);

    @Query("SELECT new com.nforce.onehr.repository.ExpenseClaimSummary(c.id, c.employeeUserId, "
         + "c.categoryId, c.amount, c.expenseDate, c.businessPurpose, c.status, c.managerDecidedBy, "
         + "c.managerDecidedAt, c.managerRejectionReason, c.managerApprovedByRole, c.finalDecidedBy, c.finalDecidedAt, "
         + "c.finalRejectionReason, c.paidAt, c.createdAt, c.requiresSecondApproval, c.pendingFinalStage) "
         + "FROM ExpenseClaim c WHERE c.employeeUserId IN :employeeUserIds AND c.status = :status")
    List<ExpenseClaimSummary> findSummaryByEmployeeUserIdInAndStatus(@Param("employeeUserIds") List<UUID> employeeUserIds, @Param("status") String status);

    @Query("SELECT new com.nforce.onehr.repository.ExpenseClaimSummary(c.id, c.employeeUserId, "
         + "c.categoryId, c.amount, c.expenseDate, c.businessPurpose, c.status, c.managerDecidedBy, "
         + "c.managerDecidedAt, c.managerRejectionReason, c.managerApprovedByRole, c.finalDecidedBy, c.finalDecidedAt, "
         + "c.finalRejectionReason, c.paidAt, c.createdAt, c.requiresSecondApproval, c.pendingFinalStage) "
         + "FROM ExpenseClaim c WHERE c.employeeUserId IN :employeeUserIds ORDER BY c.createdAt DESC")
    List<ExpenseClaimSummary> findSummaryByEmployeeUserIdInOrderByCreatedAtDesc(@Param("employeeUserIds") List<UUID> employeeUserIds);

    @Query("SELECT new com.nforce.onehr.repository.ExpenseClaimSummary(c.id, c.employeeUserId, "
         + "c.categoryId, c.amount, c.expenseDate, c.businessPurpose, c.status, c.managerDecidedBy, "
         + "c.managerDecidedAt, c.managerRejectionReason, c.managerApprovedByRole, c.finalDecidedBy, c.finalDecidedAt, "
         + "c.finalRejectionReason, c.paidAt, c.createdAt, c.requiresSecondApproval, c.pendingFinalStage) "
         + "FROM ExpenseClaim c JOIN User u ON u.id = c.employeeUserId "
         + "WHERE c.status = :status AND u.deletedAt IS NULL")
    List<ExpenseClaimSummary> findSummaryByStatus(@Param("status") String status);

    @Query("SELECT new com.nforce.onehr.repository.ExpenseClaimSummary(c.id, c.employeeUserId, "
         + "c.categoryId, c.amount, c.expenseDate, c.businessPurpose, c.status, c.managerDecidedBy, "
         + "c.managerDecidedAt, c.managerRejectionReason, c.managerApprovedByRole, c.finalDecidedBy, c.finalDecidedAt, "
         + "c.finalRejectionReason, c.paidAt, c.createdAt, c.requiresSecondApproval, c.pendingFinalStage) "
         + "FROM ExpenseClaim c JOIN User u ON u.id = c.employeeUserId "
         + "WHERE c.status IN :statuses AND u.deletedAt IS NULL")
    List<ExpenseClaimSummary> findSummaryByStatusIn(@Param("statuses") Collection<String> statuses);

    // Backs audit-log target search — resolves which expense claims belong to a set of employees.
    @Query("SELECT c.id FROM ExpenseClaim c WHERE c.employeeUserId IN :employeeUserIds")
    Set<UUID> findIdsByEmployeeUserIdIn(Collection<UUID> employeeUserIds);

    List<ExpenseClaim> findByEmployeeUserIdInAndStatus(List<UUID> employeeUserIds, String status);

    List<ExpenseClaim> findByEmployeeUserIdInOrderByCreatedAtDesc(List<UUID> employeeUserIds);

    // Both of the below back company-wide (not manager-scoped) HR/Finance queues — final-approver
    // pending, cleared-for-payroll, and the payroll-pending count — so, unlike the employeeUserId-
    // scoped queries above (which are reached only through an already-filtered report list),
    // these need their own User join to exclude soft-deleted requesters' claims.
    @Query("SELECT c FROM ExpenseClaim c JOIN User u ON u.id = c.employeeUserId "
         + "WHERE c.status = :status AND u.deletedAt IS NULL")
    List<ExpenseClaim> findByStatus(@Param("status") String status);

    @Query("SELECT c FROM ExpenseClaim c JOIN User u ON u.id = c.employeeUserId "
         + "WHERE c.status IN :statuses AND u.deletedAt IS NULL")
    List<ExpenseClaim> findByStatusIn(@Param("statuses") Collection<String> statuses);

    // What one person has claimed in a category for one expense date (the category's Daily Limit), leaving out
    // the given (rejected) statuses.
    @Query("SELECT COALESCE(SUM(c.amount), 0) FROM ExpenseClaim c WHERE c.employeeUserId = :userId "
         + "AND c.categoryId = :categoryId AND c.expenseDate = :date AND c.status NOT IN :excluded")
    BigDecimal sumClaimedOnDate(@Param("userId") UUID userId, @Param("categoryId") Integer categoryId,
                                @Param("date") LocalDate date, @Param("excluded") Collection<String> excluded);

    // Claims waiting at a stage named after one of these roles (a custom role as an approval stage).
    boolean existsByStatusAndPendingFinalStageIn(String status, Collection<String> stages);

    long countByEmployeeUserIdInAndStatus(List<UUID> employeeUserIds, String status);

    @Query("SELECT COALESCE(SUM(c.amount), 0) FROM ExpenseClaim c " +
           "WHERE c.employeeUserId IN :employeeIds AND c.status = :status")
    BigDecimal sumAmountByEmployeeUserIdInAndStatus(List<UUID> employeeIds, String status);

    @Query("SELECT COALESCE(SUM(c.amount), 0) FROM ExpenseClaim c WHERE c.status = :status")
    BigDecimal sumAmountByStatus(String status);

    // Claims the current user approved at manager stage within a month window
    @Query("SELECT c FROM ExpenseClaim c WHERE c.managerDecidedBy = :managerId " +
           "AND c.managerDecidedAt >= :from AND c.managerDecidedAt < :to")
    List<ExpenseClaim> findManagerApprovedInWindow(UUID managerId, Instant from, Instant to);

    // Employee "approved this month" tile: CLEARED_FOR_PAYROLL or PAID claims whose CLEARANCE falls in the
    // current month, whatever the expense date. The clearance date is what decides which payroll pays the
    // claim, so a 15 Oct expense cleared in November counts in November. The clearance moment is the final
    // (HR / Super Admin) decision, or the manager's decision when the manager alone clears the claim (no
    // second stage), where final_decided_at is never set.
    @Query("SELECT COALESCE(SUM(c.amount), 0) FROM ExpenseClaim c " +
           "WHERE c.employeeUserId = :userId " +
           "AND c.status IN ('CLEARED_FOR_PAYROLL', 'PAID') " +
           "AND COALESCE(c.finalDecidedAt, c.managerDecidedAt) >= :from " +
           "AND COALESCE(c.finalDecidedAt, c.managerDecidedAt) < :to")
    BigDecimal sumApprovedThisMonth(UUID userId, Instant from, Instant to);

    @Query("SELECT COUNT(c) FROM ExpenseClaim c " +
           "WHERE c.employeeUserId = :userId " +
           "AND c.status IN ('CLEARED_FOR_PAYROLL', 'PAID') " +
           "AND COALESCE(c.finalDecidedAt, c.managerDecidedAt) >= :from " +
           "AND COALESCE(c.finalDecidedAt, c.managerDecidedAt) < :to")
    long countApprovedThisMonth(UUID userId, Instant from, Instant to);

    /** HR Revert: the claim locked for the rest of the transaction. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM ExpenseClaim c WHERE c.id = :id")
    java.util.Optional<ExpenseClaim> findLockedById(@Param("id") UUID id);
}
