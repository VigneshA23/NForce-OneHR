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
            boolean confirmPastLwd,
            @Size(max = 1000) String waiverReason,
            Boolean adjustLeave) {}

    /** HR revisits the shortfall after approval: waive (with a reason), or recover; leave adjustment on or off. */
    public record ShortfallRequest(
            @NotBlank @Pattern(regexp = "WAIVE|RECOVER|BUYOUT", message = "Shortfall must be WAIVE, RECOVER or BUYOUT") String decision,
            @Size(max = 1000) String waiverReason,
            Boolean adjustLeave) {}

    public record CommentRequest(@NotBlank(message = "A comment is required") @Size(max = 4000) String comment) {}

    public record WithdrawRequest(@NotBlank(message = "A reason is required") @Size(max = 4000) String reason) {}

    public record WithdrawalDecisionRequest(boolean approve, @Size(max = 4000) String comment) {}

    public record InitiateRequest(
            @NotNull UUID employeeUserId,
            @NotBlank @Pattern(regexp = "RESIGNATION|TERMINATION|ABSCONDING|RETIREMENT|CONTRACT_END|DEATH") String exitType,
            @NotBlank @Size(max = 4000) String reasonDetail,
            @Size(max = 60) String reasonCode,
            LocalDate lwd,
            LocalDate noticeDate,
            boolean immediateEffect,
            LocalDate absentSince,
            List<LocalDate> noticesSentDates,
            @Pattern(regexp = "WAIVE|RECOVER|BUYOUT") String shortfallDecision,
            boolean confirmPastLwd) {}

    public record UpdateSettingsRequest(
            @Min(0) @Max(365) int noticeDaysConfirmed,
            @Min(0) @Max(365) int noticeDaysProbation,
            @Min(1) @Max(60) int managerSlaDays,
            @Pattern(regexp = "BASIC|GROSS", message = "Buyout basis must be BASIC or GROSS") String buyoutBasis,
            boolean allowLeaveAdjustment,
            UUID leaveAdjustTypeId,
            @Min(40) @Max(80) Integer retirementAge,
            @Min(0) @Max(60) Integer interviewWindowDays) {}

    // ---- responses
    public record SettingsDto(int noticeDaysConfirmed, int noticeDaysProbation, int managerSlaDays, String buyoutBasis,
                              boolean allowLeaveAdjustment, UUID leaveAdjustTypeId, int retirementAge,
                              int interviewWindowDays, LocalDateTime updatedAt) {}

    /** Notice served, shortfall and the buyout / recovery that goes to Final Settlement (US-E06). */
    public record NoticeSettlementDto(int servedDays, int policyNoticeDays, int shortfallDays, BigDecimal leaveAdjustedDays,
                                      BigDecimal netShortfallDays, String basis, BigDecimal perDayPay, BigDecimal recoveryAmount,
                                      boolean waived, String waiverReason, String waivedBy, LocalDateTime waivedAt,
                                      boolean payMissing) {}

    /** What the Resign form pre-fills from the employee's policy. */
    public record ResignPreview(LocalDate resignationDate, int noticeDays, boolean probation, LocalDate calculatedLwd,
                                String personalEmail, String personalPhone) {}

    public record EventDto(String event, String note, String actorName, LocalDateTime at) {}

    public record ClearanceTaskDto(UUID id, String department, String title, String status, LocalDateTime clearedAt,
                                String ownerName, LocalDate dueDate, boolean overdue, String remarks, BigDecimal duesAmount,
                                boolean tracksAssets) {}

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
            List<String> actions, int clearanceTotal, int clearanceCleared, LocalDateTime createdAt,
            NoticeSettlementDto notice,
            boolean initiatedByHr, boolean immediate, boolean immediateEffect, LocalDate absentSince,
            List<LocalDate> noticesSentDates, boolean fnfHold, String fnfHoldReason, LocalDateTime fnfReleasedAt,
            String fnfReleaseComment, LocalDate accessRevokeOn, LocalDateTime clearanceCompletedAt) {}

    public record ExitCaseDetail(ExitCaseDto exitCase, List<EventDto> timeline, List<ClearanceTaskDto> clearance,
                                 List<LeaveBalanceDto> leaveBalances) {}

    public record MyExit(ExitCaseDetail active, List<ExitCaseDto> history, boolean canResign, ResignPreview preview) {}

    /** Where each role lands by default, and which exit views the caller may open. */
    public record ExitAccess(String defaultView, boolean me, boolean team, boolean org) {}

    public record Dashboard(long active, long pendingManager, long underDiscussion, long pendingHr, long serving,
                            long escalated, long withdrawalRequests, Map<String, Long> byStatus) {}
    // ---- US-E07: HR-initiated exits
    public record FnfReleaseRequest(@NotBlank(message = "A comment is required") @Size(max = 4000) String comment) {}

    public record RetirementDate(LocalDate dateOfBirth, int retirementAge, LocalDate retirementDate) {}

    // ---- US-E08: clearance
    public record ClearanceUpdateRequest(
            @NotBlank @Pattern(regexp = "PENDING|CLEARED|DUES_FOUND", message = "Status must be PENDING, CLEARED or DUES_FOUND") String status,
            @Size(max = 2000) String remarks,
            BigDecimal duesAmount) {}

    /** A clearance task on someone else's exit that the caller owns. */
    public record MyClearanceTask(ClearanceTaskDto task, UUID caseId, String employeeName, String employeeCode, LocalDate lastWorkingDay) {}

    public record ClearanceTemplateItem(
            UUID id,
            @NotBlank @Pattern(regexp = "[A-Z_]{2,40}", message = "Department must be upper-case letters and underscores") String department,
            @NotBlank @Size(max = 200) String title,
            @Min(0) @Max(365) int dueDaysBeforeLwd,
            boolean tracksAssets,
            @Size(max = 30) String autoKey,
            boolean active) {}

    public record ClearanceOwnerDto(String department, UUID userId, String userName) {}

    public record ClearanceOwnerInput(@NotBlank @Pattern(regexp = "[A-Z_]{2,40}") String department, @NotNull UUID userId) {}

    // ---- US-E09: assets
    public record AssetReturnDto(UUID id, Long assetId, String assetTag, String category, String brand, String model,
                                 String serialNumber, String status, String returnCondition, LocalDate returnedOn,
                                 BigDecimal recoveryAmount, String remarks) {}

    public record AssetReturnRequest(
            @NotBlank @Pattern(regexp = "RETURNED|LOST|DAMAGED", message = "Status must be RETURNED, LOST or DAMAGED") String status,
            @Pattern(regexp = "GOOD|FAIR", message = "Condition must be GOOD or FAIR") String condition,
            LocalDate returnedOn,
            BigDecimal recoveryAmount,
            @Size(max = 1000) String remarks) {}

    // ---- US-E10: exit interview
    public record QuestionDto(UUID id, int position, String kind, String category, String prompt, boolean required, boolean active) {}

    public record QuestionInput(
            UUID id,
            @NotBlank @Pattern(regexp = "RATING|TEXT") String kind,
            @Size(max = 20) String category,
            @NotBlank @Size(max = 500) String prompt,
            boolean required,
            boolean active) {}

    /** state: UNAVAILABLE (no approved exit), NOT_OPEN, OPEN or SUBMITTED. */
    public record InterviewState(String state, LocalDate opensOn, LocalDateTime submittedAt, List<QuestionDto> questions) {}

    public record AnswerInput(@NotNull UUID questionId, @Min(1) @Max(5) Integer rating, @Size(max = 4000) String text) {}

    public record SubmitInterviewRequest(@NotNull List<@jakarta.validation.Valid AnswerInput> answers) {}

    public record AnsweredQuestion(String prompt, String kind, String category, Integer rating, String text) {}

    public record InterviewResponseDto(LocalDateTime submittedAt, List<AnsweredQuestion> answers) {}

    /** Aggregated across all interviews, with no names or case ids. */
    public record QuestionSummary(String prompt, String kind, String category, long answered, Double average,
                                  Map<Integer, Long> distribution, List<String> comments) {}

    public record InterviewSummary(long responses, List<QuestionSummary> questions) {}
}
