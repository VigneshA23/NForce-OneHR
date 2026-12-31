package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitClearanceTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;
public interface ExitClearanceTemplateRepository extends JpaRepository<ExitClearanceTemplate, UUID> {
    List<ExitClearanceTemplate> findByActiveTrueOrderBySortOrderAsc();

    List<ExitClearanceTemplate> findAllByOrderBySortOrderAsc();
}
