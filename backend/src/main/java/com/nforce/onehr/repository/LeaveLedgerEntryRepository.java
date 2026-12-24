package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LeaveLedgerEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface LeaveLedgerEntryRepository extends JpaRepository<LeaveLedgerEntry, UUID> {

    List<LeaveLedgerEntry> findByEmployeeUserIdAndYearOrderByEntryDateAscCreatedAtAsc(UUID employeeUserId, int year);

    /** Everything one cause (e.g. a payroll run) wrote, across employees. */
    List<LeaveLedgerEntry> findBySourceTypeAndSourceId(String sourceType, UUID sourceId);

    /** employee, leave type, year, sum of days — every balance's ledger total for a year. */
    @Query("SELECT e.employeeUserId, e.leaveTypeId, e.year, SUM(e.days) FROM LeaveLedgerEntry e WHERE e.year = :year "
            + "GROUP BY e.employeeUserId, e.leaveTypeId, e.year")
    List<Object[]> totalsForYear(@Param("year") int year);
}
