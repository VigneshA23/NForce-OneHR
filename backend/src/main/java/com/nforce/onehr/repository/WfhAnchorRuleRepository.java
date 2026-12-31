package com.nforce.onehr.repository;

import com.nforce.onehr.entity.WfhAnchorRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface WfhAnchorRuleRepository extends JpaRepository<WfhAnchorRule, UUID> {
    Optional<WfhAnchorRule> findByScopeTypeAndScopeId(String scopeType, UUID scopeId);
}
