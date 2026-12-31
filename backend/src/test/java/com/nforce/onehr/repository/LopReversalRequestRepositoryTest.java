package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LopReversalRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The LOP reversal list: each filter on its own, all together and none. */
@SpringBootTest
@Transactional
class LopReversalRequestRepositoryTest {

    private static final LocalDate JULY = LocalDate.of(2026, 7, 1);
    private static final LocalDate AUGUST = LocalDate.of(2026, 8, 1);

    @Autowired private LopReversalRequestRepository repository;

    @Test
    void search_appliesOnlyTheFiltersGiven_newestFirst() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        UUID first = save(a, JULY, LopReversalRequest.PENDING, 1);
        UUID second = save(a, AUGUST, LopReversalRequest.APPROVED, 2);
        UUID third = save(b, AUGUST, LopReversalRequest.PENDING, 3);

        assertEquals(List.of(third, second, first), ids(null, null, null));
        assertEquals(List.of(second, first), ids(a, null, null));
        assertEquals(List.of(third, second), ids(null, AUGUST, null));
        assertEquals(List.of(third, first), ids(null, null, LopReversalRequest.PENDING));
        assertEquals(List.of(first), ids(a, JULY, LopReversalRequest.PENDING));
        assertEquals(List.of(), ids(b, JULY, null));
    }

    private List<UUID> ids(UUID employeeId, LocalDate month, String status) {
        return repository.search(employeeId, month, status).stream().map(LopReversalRequest::getId).toList();
    }

    private UUID save(UUID employeeId, LocalDate month, String status, int day) {
        return repository.saveAndFlush(LopReversalRequest.builder().payslipId(UUID.randomUUID()).payrollRunId(UUID.randomUUID())
                .employeeId(employeeId).payrollMonth(month).originalLopDays(new BigDecimal("2")).reversalDays(BigDecimal.ONE)
                .perDayAmount(BigDecimal.TEN).reversalAmount(BigDecimal.TEN).reason("test").status(status)
                .requestedBy(UUID.randomUUID()).requestedAt(LocalDateTime.of(2026, 9, day, 10, 0)).build()).getId();
    }
}
