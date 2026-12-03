package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LopReversalRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface LopReversalRequestRepository extends JpaRepository<LopReversalRequest, UUID> {

    /** Every filter is optional; newest first. */
    @Query("SELECT r FROM LopReversalRequest r WHERE (:employeeId IS NULL OR r.employeeId = :employeeId) "
         + "AND (:month IS NULL OR r.payrollMonth = :month) "
         + "AND (:status IS NULL OR r.status = :status) ORDER BY r.requestedAt DESC")
    List<LopReversalRequest> search(@Param("employeeId") UUID employeeId, @Param("month") LocalDate month,
                                    @Param("status") String status);

    /** Reversal days already claimed against a payslip by requests in the given statuses. */
    @Query("SELECT COALESCE(SUM(r.reversalDays), 0) FROM LopReversalRequest r "
         + "WHERE r.payslipId = :payslipId AND r.status IN :statuses")
    BigDecimal sumDaysByPayslipAndStatusIn(@Param("payslipId") UUID payslipId,
                                           @Param("statuses") Collection<String> statuses);

    List<LopReversalRequest> findByPayslipIdIn(Collection<UUID> payslipIds);
}
