package com.nforce.onehr.repository;

import com.nforce.onehr.entity.GovernanceEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface GovernanceEventRepository extends JpaRepository<GovernanceEvent, UUID>, JpaSpecificationExecutor<GovernanceEvent> {

    /** True once History references the fence code, even after the fence is deleted: a new fence must not reuse it. */
    boolean existsByFenceCode(String fenceCode);

    List<GovernanceEvent> findByEventTypeAndFenceCodeInOrderByCreatedAtAsc(String eventType, Collection<String> fenceCodes);
}
