package com.nforce.onehr.repository;

import com.nforce.onehr.entity.GovernanceDelegation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface GovernanceDelegationRepository extends JpaRepository<GovernanceDelegation, UUID> {

    @Query("SELECT g FROM GovernanceDelegation g JOIN FETCH g.permission p JOIN FETCH p.module "
            + "WHERE g.userId = :userId AND g.revokedAt IS NULL")
    List<GovernanceDelegation> findActiveByUserId(@Param("userId") UUID userId);

    @Query("SELECT g FROM GovernanceDelegation g JOIN FETCH g.permission p JOIN FETCH p.module "
            + "WHERE g.revokedAt IS NULL ORDER BY g.grantedAt")
    List<GovernanceDelegation> findAllActive();

    @Query("SELECT CASE WHEN COUNT(g) > 0 THEN true ELSE false END FROM GovernanceDelegation g "
            + "WHERE g.userId = :userId AND g.revokedAt IS NULL")
    boolean hasActive(@Param("userId") UUID userId);
}
