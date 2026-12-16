package com.nforce.onehr.repository;

import com.nforce.onehr.entity.PayslipBulkDownload;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PayslipBulkDownloadRepository extends JpaRepository<PayslipBulkDownload, UUID> {
    List<PayslipBulkDownload> findByPayrollRunIdOrderByRequestedAtDesc(UUID payrollRunId);
}
