package com.nforce.onehr.repository;

import com.nforce.onehr.entity.ExitDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExitDocumentRepository extends JpaRepository<ExitDocument, UUID> {
    List<ExitDocument> findByCaseIdOrderByGeneratedAtAsc(UUID caseId);

    Optional<ExitDocument> findByCaseIdAndDocType(UUID caseId, String docType);
}
