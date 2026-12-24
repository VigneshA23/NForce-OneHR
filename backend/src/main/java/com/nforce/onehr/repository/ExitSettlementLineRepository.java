package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitSettlementLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExitSettlementLineRepository extends JpaRepository<ExitSettlementLine, UUID> {
    Optional<ExitSettlementLine> findByCaseIdAndLineType(UUID caseId, String lineType);

    List<ExitSettlementLine> findByCaseId(UUID caseId);

    Optional<ExitSettlementLine> findByCaseIdAndLineTypeAndRefId(UUID caseId, String lineType, String refId);
}
