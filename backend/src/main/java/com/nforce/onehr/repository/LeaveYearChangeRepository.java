package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LeaveYearChange;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface LeaveYearChangeRepository extends JpaRepository<LeaveYearChange, UUID> {

    /** The changes in force, oldest leave year first. */
    List<LeaveYearChange> findByStatusOrderByFromYearAsc(String status);

    /** Every change, newest first (the history). */
    List<LeaveYearChange> findAllByOrderByCreatedAtDesc();
}
