package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ApprovalDelegation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface ApprovalDelegationRepository extends JpaRepository<ApprovalDelegation, UUID> {

    /** Not revoked and covering {@code date}, handed over by one of {@code delegators}. */
    @Query("""
            SELECT d FROM ApprovalDelegation d
            WHERE d.delegatorUserId IN :delegators AND d.requestType = :type AND d.revokedAt IS NULL
              AND d.startDate <= :date AND d.endDate >= :date
            """)
    List<ApprovalDelegation> findActiveFrom(@Param("delegators") Collection<UUID> delegators, @Param("type") String type,
                                            @Param("date") LocalDate date);

    /** Not revoked and covering {@code date}, handed to {@code delegateUserId}. */
    @Query("""
            SELECT d FROM ApprovalDelegation d
            WHERE d.delegateUserId = :delegate AND d.requestType = :type AND d.revokedAt IS NULL
              AND d.startDate <= :date AND d.endDate >= :date
            """)
    List<ApprovalDelegation> findActiveTo(@Param("delegate") UUID delegateUserId, @Param("type") String type,
                                          @Param("date") LocalDate date);

    /** Not revoked and not yet over (current and upcoming), given or received by {@code userId}. */
    @Query("""
            SELECT d FROM ApprovalDelegation d
            WHERE (d.delegatorUserId = :user OR d.delegateUserId = :user) AND d.requestType = :type
              AND d.revokedAt IS NULL AND d.endDate >= :today
            ORDER BY d.startDate ASC
            """)
    List<ApprovalDelegation> findCurrentFor(@Param("user") UUID userId, @Param("type") String type,
                                            @Param("today") LocalDate today);

    /** The delegator's live delegations overlapping [start, end]. */
    @Query("""
            SELECT d FROM ApprovalDelegation d
            WHERE d.delegatorUserId = :delegator AND d.requestType = :type AND d.revokedAt IS NULL
              AND d.startDate <= :end AND d.endDate >= :start
            """)
    List<ApprovalDelegation> findOverlapping(@Param("delegator") UUID delegatorUserId, @Param("type") String type,
                                             @Param("start") LocalDate start, @Param("end") LocalDate end);
}
