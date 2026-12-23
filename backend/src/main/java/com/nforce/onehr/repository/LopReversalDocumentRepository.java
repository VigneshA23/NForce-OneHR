package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LopReversalDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface LopReversalDocumentRepository extends JpaRepository<LopReversalDocument, UUID> {
    List<LopReversalDocument> findByRequestIdOrderByUploadedAtAsc(UUID requestId);
}
