package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ApprovalRuleLevel;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface ApprovalRuleLevelRepository extends JpaRepository<ApprovalRuleLevel, UUID> {

    List<ApprovalRuleLevel> findByRuleIdOrderByLevelNoAsc(UUID ruleId);

    List<ApprovalRuleLevel> findByRuleIdInOrderByLevelNoAsc(Collection<UUID> ruleIds);

    @Modifying
    @Query("DELETE FROM ApprovalRuleLevel l WHERE l.ruleId = :ruleId")
    void deleteByRuleId(@Param("ruleId") UUID ruleId);
}
