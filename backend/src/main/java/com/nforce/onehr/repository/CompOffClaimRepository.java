package com.nforce.onehr.repository;

import com.nforce.onehr.entity.CompOffClaim;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CompOffClaimRepository extends JpaRepository<CompOffClaim, UUID> {
    /** Locked for the rest of the transaction, so two clicks can't settle one day both ways. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT c FROM CompOffClaim c WHERE c.id = :id")
    Optional<CompOffClaim> findLockedById(@org.springframework.data.repository.query.Param("id") UUID id);

    Optional<CompOffClaim> findByEmployeeUserIdAndWorkDate(UUID employeeUserId, LocalDate workDate);

    List<CompOffClaim> findByEmployeeUserIdOrderByWorkDateDesc(UUID employeeUserId);

    List<CompOffClaim> findByEmployeeUserIdInAndWorkDateBetween(Collection<UUID> employeeUserIds, LocalDate from, LocalDate to);

    List<CompOffClaim> findByWorkDateBetweenOrderByWorkDateDesc(LocalDate from, LocalDate to);
}
