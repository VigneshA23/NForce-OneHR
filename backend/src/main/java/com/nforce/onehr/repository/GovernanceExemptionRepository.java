package com.nforce.onehr.repository;

import com.nforce.onehr.entity.GovernanceExemption;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface GovernanceExemptionRepository extends JpaRepository<GovernanceExemption, UUID> {

    @Query("SELECT g FROM GovernanceExemption g JOIN FETCH g.permission p JOIN FETCH p.module "
            + "WHERE g.userId = :userId AND g.revokedAt IS NULL")
    List<GovernanceExemption> findActiveByUserId(@Param("userId") UUID userId);

    @Query("SELECT g FROM GovernanceExemption g JOIN FETCH g.permission p JOIN FETCH p.module "
            + "WHERE g.revokedAt IS NULL ORDER BY g.grantedAt")
    List<GovernanceExemption> findAllActive();

    @Query("SELECT CASE WHEN COUNT(g) > 0 THEN true ELSE false END FROM GovernanceExemption g "
            + "WHERE g.userId = :userId AND g.revokedAt IS NULL")
    boolean hasActive(@Param("userId") UUID userId);
}
