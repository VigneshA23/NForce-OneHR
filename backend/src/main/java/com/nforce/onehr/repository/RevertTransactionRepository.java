package com.nforce.onehr.repository;

import com.nforce.onehr.entity.RevertTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface RevertTransactionRepository extends JpaRepository<RevertTransaction, UUID> {

    List<RevertTransaction> findByOperationIdOrderByCreatedAtAsc(UUID operationId);

    List<RevertTransaction> findByOperationIdInOrderByCreatedAtAsc(Collection<UUID> operationIds);

    boolean existsByOperationIdAndKind(UUID operationId, String kind);

    /**
     * Organisation-wide revert history, newest first. Filters are never null (Postgres can't type a null
     * parameter in "? IS NULL"): module "" and anyActor = true mean "all".
     */
    @Query("""
            SELECT t FROM RevertTransaction t, RevertableOperation o
            WHERE o.id = t.operationId
              AND (:module = '' OR o.module = :module)
              AND (:anyActor = TRUE OR t.actorId = :actorId)
              AND t.createdAt >= :from AND t.createdAt < :to
            ORDER BY t.createdAt DESC
            """)
    Page<RevertTransaction> search(@Param("module") String module, @Param("anyActor") boolean anyActor, @Param("actorId") UUID actorId,
                                   @Param("from") Instant from, @Param("to") Instant to, Pageable pageable);
}
