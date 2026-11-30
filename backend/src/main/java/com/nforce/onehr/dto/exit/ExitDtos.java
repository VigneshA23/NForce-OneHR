package com.nforce.onehr.dto.exit;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ExitDtos {
    private ExitDtos() {}

    // ---- requests
    public record ResignRequest(
            @NotBlank(message = "Reason category is required")
            @Pattern(regexp = "BETTER_OPPORTUNITY|HIGHER_STUDIES|RELOCATION|PERSONAL|HEALTH|OTHER", message = "Unknown reason category")
            String reasonCategory,
            @NotBlank(message = "Detailed reason is required") @Size(max = 4000) String reasonDetail,
            LocalDate requestedLwd,
            @NotBlank(message = "Personal email is required") @Email(message = "Enter a valid personal email") @Size(max = 255) String personalEmail,
            @NotBlank(message = "Phone is required")
            @Pattern(regexp = "^[0-9+()\\-\\s]{7,20}$", message = "Enter a valid phone number") String personalPhone) {}

    public record ManagerDecisionRequest(
            @NotBlank @Pattern(regexp = "APPROVE|HOLD|REJECT", message = "Action must be APPROVE, HOLD or REJECT") String action,
            @Size(max = 4000) String comment,
            LocalDate lwd,
            Boolean rehireEligible,
            @Pattern(regexp = "WAIVE|RECOVER|BUYOUT", message = "Shortfall must be WAIVE, RECOVER or BUYOUT") String shortfallRecommendation) {}

    public record HrApproveRequest(
            LocalDate finalLwd,
            @Pattern(regexp = "RESIGNATION|TERMINATION|ABSCONDING|RETIREMENT|CONTRACT_END|DEATH", message = "Unknown exit type") String exitType,
            @Size(max = 60) String reasonCode,
            @Pattern(regexp = "WAIVE|RECOVER|BUYOUT", message = "Shortfall must be WAIVE, RECOVER or BUYOUT") String shortfallDecision,
            @Size(max = 4000) String comment,
            boolean confirmPastLwd) {}

    public record CommentRequest(@NotBlank(message = "A comment is required") @Size(max = 4000) String comment) {}

    public record WithdrawRequest(@NotBlank(message = "A reason is required") @Size(max = 4000) String reason) {}

    public record WithdrawalDecisionRequest(boolean approve, @Size(max = 4000) String comment) {}

    public record InitiateRequest(
            @NotNull UUID employeeUserId,
            @NotBlank @Pattern(regexp = "RESIGNATION|TERMINATION|ABSCONDING|RETIREMENT|CONTRACT_END|DEATH") String exitType,
            @NotBlank @Size(max = 4000) String reasonDetail,
            @Size(max = 60) String reasonCode,
            @NotNull LocalDate lwd,
            @Pattern(regexp = "WAIVE|RECOVER|BUYOUT") String shortfallDecision,
            boolean confirmPastLwd) {}

    public record UpdateSettingsRequest(
            @Min(0) @Max(365) int noticeDaysConfirmed,
            @Min(0) @Max(365) int noticeDaysProbation,
            @Min(1) @Max(60) int managerSlaDays) {}

    // ---- responses
    public record SettingsDto(int noticeDaysConfirmed, int noticeDaysProbation, int managerSlaDays, LocalDateTime updatedAt) {}

    /** What the Resign form pre-fills from the employee's policy. */
    public record ResignPreview(LocalDate resignationDate, int noticeDays, boolean probation, LocalDate calculatedLwd,
                                String personalEmail, String personalPhone) {}

    public record EventDto(String event, String note, String actorName, LocalDateTime at) {}

    public record ClearanceTaskDto(UUID id, String department, String title, String status, LocalDateTime clearedAt) {}

    public record LeaveBalanceDto(String leaveType, BigDecimal total, BigDecimal used, BigDecimal remaining) {}

    public record ExitCaseDto(
            UUID id, UUID employeeUserId, String employeeCode, String employeeName, String departmentName,
            String managerName, String status, String exitType, String reasonCategory, String reasonDetail, String reasonCode,
            LocalDate resignationDate, boolean probation, int noticeDays, LocalDate calculatedLwd, LocalDate requestedLwd,
            LocalDate managerLwd, LocalDate finalLwd, boolean lwdLocked, long shortfallDays,
            String personalEmail, String personalPhone, String letterName,
            String managerDecision, String managerComment, Boolean rehireEligible, String shortfallRecommendation,
            String hrComment, String shortfallDecision, boolean escalated,
            String withdrawalStatus, String withdrawalReason, String withdrawalManagerComment, String withdrawalHrComment,
            List<String> actions, int clearanceTotal, int clearanceCleared, LocalDateTime createdAt) {}

    public record ExitCaseDetail(ExitCaseDto exitCase, List<EventDto> timeline, List<ClearanceTaskDto> clearance,
                                 List<LeaveBalanceDto> leaveBalances) {}

    public record MyExit(ExitCaseDetail active, List<ExitCaseDto> history, boolean canResign, ResignPreview preview) {}

    /** Where each role lands by default, and which exit views the caller may open. */
    public record ExitAccess(String defaultView, boolean me, boolean team, boolean org) {}

    public record Dashboard(long active, long pendingManager, long underDiscussion, long pendingHr, long serving,
                            long escalated, long withdrawalRequests, Map<String, Long> byStatus) {}
}
