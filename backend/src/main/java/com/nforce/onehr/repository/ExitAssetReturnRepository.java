package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitAssetReturn;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
public interface ExitAssetReturnRepository extends JpaRepository<ExitAssetReturn, UUID> {
    List<ExitAssetReturn> findByCaseIdOrderByUpdatedAtAsc(UUID caseId);

    Optional<ExitAssetReturn> findByCaseIdAndAssetId(UUID caseId, Long assetId);

    long countByCaseIdAndStatus(UUID caseId, String status);
}
