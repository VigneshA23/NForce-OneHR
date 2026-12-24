package com.nforce.onehr.dto.payroll;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Request/response shapes for the LOP reversal feature. */
public final class LopReversalDtos {
    private LopReversalDtos() {}

    /** One employee's LOP in one processed payroll cycle (a payslip with LOP days). */
    public record HistoricalLopRecord(UUID payslipId, UUID payrollRunId, UUID employeeId, String employeeName,
                                      String employeeCode, LocalDate payrollMonth, LocalDate cycleStart,
                                      LocalDate cycleEnd, BigDecimal lopDays, BigDecimal lopAmount,
                                      BigDecimal perDayAmount, String payrollStatus, BigDecimal reversedDays,
                                      BigDecimal reversibleDays) {}

    public record InitiateRequest(@NotNull UUID payslipId,
                                  @NotNull @DecimalMin(value = "0", inclusive = false, message = "reversalDays must be greater than zero") BigDecimal reversalDays,
                                  @NotBlank @Size(max = 2000) String reason) {}

    public record PreviewResponse(UUID payslipId, BigDecimal originalLopDays, BigDecimal alreadyClaimedDays,
                                  BigDecimal reversibleDays, BigDecimal reversalDays, BigDecimal perDayAmount,
                                  BigDecimal reversalAmount) {}

    public record DecisionRequest(@Size(max = 2000) String comments) {}

    public record DocumentDto(UUID id, String fileName, String contentType, UUID uploadedBy, String uploadedByName,
                              LocalDateTime uploadedAt) {}

    /** One audit row: who did what, when, with which reason/comments and adjustment amount. */
    public record EventDto(UUID id, String eventType, UUID actorId, String actorName, String reason, String comments,
                           BigDecimal reversalDays, BigDecimal adjustmentAmount, LocalDateTime createdAt) {}

    public record ReversalSummary(UUID id, UUID employeeId, String employeeName, String employeeCode,
                                  LocalDate payrollMonth, BigDecimal originalLopDays, BigDecimal reversalDays,
                                  BigDecimal reversalAmount, String reason, String status, UUID requestedBy,
                                  String requestedByName, LocalDateTime requestedAt, String decidedByName,
                                  LocalDateTime decidedAt, String decisionComments) {}

    /** {@code arrearsStatus}: PENDING / APPLIED when payroll pays this reversal as arrears; null when it does not. */
    public record ReversalDetail(ReversalSummary summary, BigDecimal perDayAmount, LocalDate cycleStart,
                                 LocalDate cycleEnd, String processedByName, LocalDateTime processedAt,
                                 String processingComments, String arrearsStatus, List<DocumentDto> documents,
                                 List<EventDto> history) {}
}
