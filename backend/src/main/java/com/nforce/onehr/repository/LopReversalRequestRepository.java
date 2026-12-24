package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LopReversalRequest;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

@Repository
public interface LopReversalRequestRepository extends JpaRepository<LopReversalRequest, UUID>,
        JpaSpecificationExecutor<LopReversalRequest> {

    /**
     * Every filter is optional; newest first. Built from the filters actually given: a {@code :param IS NULL} test
     * fails on Postgres ("could not determine data type of parameter").
     */
    default List<LopReversalRequest> search(UUID employeeId, LocalDate month, String status) {
        return findAll((r, query, cb) -> cb.and(Stream.of(
                        employeeId == null ? null : cb.equal(r.get("employeeId"), employeeId),
                        month == null ? null : cb.equal(r.get("payrollMonth"), month),
                        status == null ? null : cb.equal(r.get("status"), status))
                .filter(Objects::nonNull).toArray(Predicate[]::new)), Sort.by(Sort.Direction.DESC, "requestedAt"));
    }

    List<LopReversalRequest> findByPayslipIdIn(Collection<UUID> payslipIds);
}
