package com.nforce.onehr.service;

import com.nforce.onehr.dto.overtime.OtDtos.DecisionRequest;
import com.nforce.onehr.entity.CompOffClaim;
import com.nforce.onehr.entity.OtCalculation;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.CompOffClaimRepository;
import com.nforce.onehr.repository.OtAdjustmentRepository;
import com.nforce.onehr.repository.OtCalculationHistoryRepository;
import com.nforce.onehr.repository.OtCalculationRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** One worked day earns overtime or Comp-Off, never both, also when a rejected calculation is looked at again. */
@ExtendWith(MockitoExtension.class)
class OtCalculationDecisionTest {

    @Mock private OtCalculationRepository calculationRepository;
    @Mock private OtCalculationHistoryRepository historyRepository;
    @Mock private OtAdjustmentRepository adjustmentRepository;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private NotificationService notificationService;
    @Mock private CompOffClaimRepository compOffClaimRepository;
    @InjectMocks private OtCalculationService service;

    private final UUID employeeId = UUID.randomUUID();
    private final LocalDate day = LocalDate.of(2026, 12, 5);

    private OtCalculation rejected(String choice) {
        OtCalculation c = OtCalculation.builder().id(UUID.randomUUID()).employeeUserId(employeeId).workDate(day)
                .status(OtCalculation.REJECTED).build();
        lenient().when(userRepository.findByEmail("hr@test.com")).thenReturn(Optional.of(User.builder().id(UUID.randomUUID()).build()));
        when(calculationRepository.findAllById(any())).thenReturn(List.of(c));
        lenient().when(compOffClaimRepository.findByEmployeeUserIdInAndWorkDateBetween(any(), any(), any())).thenReturn(List.of(
                CompOffClaim.builder().employeeUserId(employeeId).workDate(day).choice(choice).build()));
        return c;
    }

    @Test
    void overtimeOfADayTakenAsCompOff_cannotBeApproved() {
        OtCalculation c = rejected(CompOffClaim.COMP_OFF);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.decide(new DecisionRequest(List.of(c.getId()), "APPROVE", null), "hr@test.com"));
        assertTrue(e.getMessage().contains("took Comp-Off"), e.getMessage());
        assertEquals(OtCalculation.REJECTED, c.getStatus());
    }

    @Test
    void overtimeOfADaySettledAsOvertime_canBeApproved() {
        OtCalculation c = rejected(CompOffClaim.OT);
        assertEquals(1, service.decide(new DecisionRequest(List.of(c.getId()), "APPROVE", null), "hr@test.com"));
        assertEquals(OtCalculation.APPROVED, c.getStatus());
    }
}
