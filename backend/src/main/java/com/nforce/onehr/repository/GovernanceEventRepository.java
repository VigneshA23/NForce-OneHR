package com.nforce.onehr.repository;

import com.nforce.onehr.entity.GovernanceEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface GovernanceEventRepository extends JpaRepository<GovernanceEvent, UUID>, JpaSpecificationExecutor<GovernanceEvent> {
}
