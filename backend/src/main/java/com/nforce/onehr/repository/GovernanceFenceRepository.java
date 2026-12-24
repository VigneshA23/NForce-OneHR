package com.nforce.onehr.repository;

import com.nforce.onehr.entity.GovernanceFence;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface GovernanceFenceRepository extends JpaRepository<GovernanceFence, Integer> {

    Optional<GovernanceFence> findByCode(String code);

    @Query("SELECT DISTINCT f FROM GovernanceFence f LEFT JOIN FETCH f.rules r LEFT JOIN FETCH r.permission p "
            + "LEFT JOIN FETCH p.module ORDER BY f.id")
    List<GovernanceFence> findAllWithRules();
}
