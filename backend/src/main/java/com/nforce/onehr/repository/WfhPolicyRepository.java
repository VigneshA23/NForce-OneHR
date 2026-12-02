package com.nforce.onehr.repository;

import com.nforce.onehr.entity.WfhPolicy;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WfhPolicyRepository extends JpaRepository<WfhPolicy, UUID> {

    /** The one policy flagged as the default (V335 guarantees exactly one). */
    Optional<WfhPolicy> findByDefaultPolicyTrue();

    /** The default first, then by name. */
    List<WfhPolicy> findAllByOrderByDefaultPolicyDescNameAsc();

    Optional<WfhPolicy> findByNameIgnoreCase(String name);
}
