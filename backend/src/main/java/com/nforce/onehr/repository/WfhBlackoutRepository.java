package com.nforce.onehr.repository;

import com.nforce.onehr.entity.WfhBlackout;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Repository
public interface WfhBlackoutRepository extends JpaRepository<WfhBlackout, UUID> {

    /** Blackouts that touch the window from..to. */
    List<WfhBlackout> findByEndDateGreaterThanEqualAndStartDateLessThanEqual(LocalDate from, LocalDate to);

    List<WfhBlackout> findAllByOrderByStartDateAsc();
}
