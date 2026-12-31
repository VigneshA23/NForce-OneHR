package com.nforce.onehr.repository;

import com.nforce.onehr.entity.*;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.*;

@Repository
public interface InternalOpportunityRepository extends JpaRepository<InternalOpportunity, UUID> {
    /** Locks the row, so two people cannot fill the last position (or assign and close) at once. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM InternalOpportunity o WHERE o.id = :id")
    Optional<InternalOpportunity> findByIdForUpdate(@Param("id") UUID id);

    List<InternalOpportunity> findAllByOrderByCreatedAtDesc();

    List<InternalOpportunity> findByStatusOrderByCreatedAtDesc(OpportunityStatus status);
}
