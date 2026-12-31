package com.nforce.onehr.repository;

import com.nforce.onehr.entity.HelpContentApproval;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface HelpContentApprovalRepository extends JpaRepository<HelpContentApproval, UUID> {

    long countByContentId(UUID contentId);

    Optional<HelpContentApproval> findByContentIdAndStatus(UUID contentId, String status);

    Optional<HelpContentApproval> findByContentIdAndAttemptNumber(UUID contentId, int attemptNumber);

    List<HelpContentApproval> findByContentIdOrderByAttemptNumberDesc(UUID contentId);

    List<HelpContentApproval> findByApproverIdAndStatus(UUID approverId, String status);

    List<HelpContentApproval> findByStatus(String status);

    /** HR Revert: the row locked for the rest of the revert transaction. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT x FROM HelpContentApproval x WHERE x.id = :id")
    java.util.Optional<HelpContentApproval> findLockedById(@org.springframework.data.repository.query.Param("id") java.util.UUID id);
}
