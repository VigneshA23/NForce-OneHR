package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LeaveSettings;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface LeaveSettingsRepository extends JpaRepository<LeaveSettings, Short> {

    /** The settings row, locked until the transaction ends: one leave-year change (or start-month save) at a time. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM LeaveSettings s WHERE s.id = :id")
    Optional<LeaveSettings> lockById(@Param("id") Short id);
}
