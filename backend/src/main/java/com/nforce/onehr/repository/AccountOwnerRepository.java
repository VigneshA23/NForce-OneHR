package com.nforce.onehr.repository;

import com.nforce.onehr.entity.AccountOwner;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AccountOwnerRepository extends JpaRepository<AccountOwner, UUID> {

    @Query("SELECT o FROM AccountOwner o WHERE o.revokedAt IS NULL ORDER BY o.slot")
    List<AccountOwner> findActive();

    /** Locks the active owner rows so two concurrent nominations can't both see a free slot. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM AccountOwner o WHERE o.revokedAt IS NULL ORDER BY o.slot")
    List<AccountOwner> findActiveForUpdate();

    @Query("SELECT o FROM AccountOwner o WHERE o.userId = :userId AND o.revokedAt IS NULL")
    Optional<AccountOwner> findActiveByUserId(@Param("userId") UUID userId);

    /** Owners whose user account is still active and not deleted — the ones who can actually act. */
    @Query("SELECT o FROM AccountOwner o, User u WHERE u.id = o.userId AND o.revokedAt IS NULL "
            + "AND u.active = true AND u.deletedAt IS NULL ORDER BY o.slot")
    List<AccountOwner> findActiveWithActiveUser();

    @Query("SELECT CASE WHEN COUNT(o) > 0 THEN true ELSE false END FROM AccountOwner o "
            + "WHERE o.userId = :userId AND o.revokedAt IS NULL")
    boolean isActiveOwner(@Param("userId") UUID userId);
}
