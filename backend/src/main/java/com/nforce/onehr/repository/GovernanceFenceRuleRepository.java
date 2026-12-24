package com.nforce.onehr.repository;

import com.nforce.onehr.entity.GovernanceFenceRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface GovernanceFenceRuleRepository extends JpaRepository<GovernanceFenceRule, Integer> {

    @Query("SELECT r FROM GovernanceFenceRule r JOIN FETCH r.fence JOIN FETCH r.permission p JOIN FETCH p.module")
    List<GovernanceFenceRule> findAllWithPermission();
}
