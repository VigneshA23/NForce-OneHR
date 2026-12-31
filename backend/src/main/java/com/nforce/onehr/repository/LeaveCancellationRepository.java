package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LeaveCancellation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface LeaveCancellationRepository extends JpaRepository<LeaveCancellation, UUID> {

    List<LeaveCancellation> findByLeaveRequestIdInOrderByRequestedAtAsc(Collection<UUID> leaveRequestIds);

    Optional<LeaveCancellation> findByLeaveRequestIdAndStatus(UUID leaveRequestId, String status);

    List<LeaveCancellation> findByStatusOrderByRequestedAtAsc(String status);

    /** HR Revert: the row locked for the rest of the revert transaction. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT x FROM LeaveCancellation x WHERE x.id = :id")
    java.util.Optional<LeaveCancellation> findLockedById(@org.springframework.data.repository.query.Param("id") java.util.UUID id);
}
