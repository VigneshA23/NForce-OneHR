package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LeaveRequestApproval;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface LeaveRequestApprovalRepository extends JpaRepository<LeaveRequestApproval, UUID> {

    List<LeaveRequestApproval> findByLeaveRequestIdOrderByLevelNoAsc(UUID leaveRequestId);

    List<LeaveRequestApproval> findByLeaveRequestIdInOrderByLevelNoAsc(Collection<UUID> leaveRequestIds);

    boolean existsByLeaveRequestId(UUID leaveRequestId);

    /** Current levels (PENDING) naming one of these approvers. */
    List<LeaveRequestApproval> findByStatusAndApproverUserIdIn(String status, Collection<UUID> approverUserIds);

    /** PENDING levels whose SLA has passed, on requests still pending — the escalation job's work list. */
    @Query("""
            SELECT a.id FROM LeaveRequestApproval a, LeaveRequest r
            WHERE r.id = a.leaveRequestId AND r.status = 'PENDING'
              AND a.status = 'PENDING' AND a.dueAt IS NOT NULL AND a.dueAt < :now
            ORDER BY a.dueAt ASC
            """)
    List<UUID> findOverdueIds(@Param("now") Instant now);

    @Query("SELECT DISTINCT a.leaveRequestId FROM LeaveRequestApproval a WHERE a.leaveRequestId IN :ids")
    List<UUID> findChainedRequestIds(@Param("ids") Collection<UUID> ids);

    @Modifying
    @Query("DELETE FROM LeaveRequestApproval a WHERE a.leaveRequestId = :requestId")
    void deleteByLeaveRequestId(@Param("requestId") UUID requestId);
}
