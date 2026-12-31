package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LeaveDebtSettlement;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LeaveDebtSettlementRepository extends JpaRepository<LeaveDebtSettlement, UUID> {

    List<LeaveDebtSettlement> findByPayrollRunId(UUID payrollRunId);

    List<LeaveDebtSettlement> findByPayrollRunIdAndEmployeeUserId(UUID payrollRunId, UUID employeeUserId);

    Optional<LeaveDebtSettlement> findByPayrollRunIdAndEmployeeUserIdAndLeaveTypeIdAndYear(UUID payrollRunId, UUID employeeUserId,
                                                                                          UUID leaveTypeId, Integer year);

    /** Decided in another run that isn't locked yet: those days are spoken for, but still on the balance. */
    @Query("SELECT COALESCE(SUM(s.days), 0) FROM LeaveDebtSettlement s WHERE s.employeeUserId = :employeeUserId "
            + "AND s.leaveTypeId = :leaveTypeId AND s.year = :year AND s.payrollRunId <> :runId AND s.appliedAt IS NULL")
    BigDecimal sumUnappliedElsewhere(@Param("employeeUserId") UUID employeeUserId, @Param("leaveTypeId") UUID leaveTypeId,
                                     @Param("year") Integer year, @Param("runId") UUID runId);

    /** Loss-of-pay days HR marked for this employee in this run. */
    @Query("SELECT COALESCE(SUM(s.days), 0) FROM LeaveDebtSettlement s WHERE s.payrollRunId = :runId "
            + "AND s.employeeUserId = :employeeUserId AND s.decision = 'MARK_LOP'")
    BigDecimal sumLopDays(@Param("runId") UUID runId, @Param("employeeUserId") UUID employeeUserId);
}
