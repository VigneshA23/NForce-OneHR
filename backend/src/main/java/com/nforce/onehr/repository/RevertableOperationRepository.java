package com.nforce.onehr.repository;

import com.nforce.onehr.entity.RevertableOperation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RevertableOperationRepository extends JpaRepository<RevertableOperation, UUID> {

    List<RevertableOperation> findByModuleAndTargetTypeAndTargetIdOrderByPerformedAtDesc(String module, String targetType, String targetId);

    List<RevertableOperation> findByModuleAndTargetTypeAndTargetIdInOrderByPerformedAtDesc(String module, String targetType, Collection<String> targetIds);

    /** The newest journaled operations of the given types (e.g. the Approval Center's "decided" list). */
    List<RevertableOperation> findByModuleAndOperationTypeInAndStatusAndPerformedAtAfterOrderByPerformedAtDesc(
            String module, Collection<String> operationTypes, String status, java.time.Instant after);

    /** A module's newest journaled operations (the "Recent changes" panel), capped at 200. */
    List<RevertableOperation> findTop200ByModuleAndPerformedAtAfterOrderByPerformedAtDesc(String module, java.time.Instant after);

    /** The newest operation on a record, so a revert can refuse when a later operation exists. */
    Optional<RevertableOperation> findFirstByTargetTypeAndTargetIdOrderByPerformedAtDesc(String targetType, String targetId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM RevertableOperation o WHERE o.id = :id")
    Optional<RevertableOperation> findLockedById(@Param("id") UUID id);
}
