package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitClearanceOwner;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
public interface ExitClearanceOwnerRepository extends JpaRepository<ExitClearanceOwner, UUID> {
    List<ExitClearanceOwner> findByDepartment(String department);

    List<ExitClearanceOwner> findByUserId(UUID userId);

    boolean existsByDepartmentInAndUserId(Collection<String> departments, UUID userId);
}
