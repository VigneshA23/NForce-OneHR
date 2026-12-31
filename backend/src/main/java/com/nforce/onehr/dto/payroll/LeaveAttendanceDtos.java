package com.nforce.onehr.dto.payroll;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** PRK-03 — payloads of the Leave, Attendance &amp; Payable Units step. */
public final class LeaveAttendanceDtos {

    private LeaveAttendanceDtos() {}

    /** One line of the Leave Applied table: a leave request, or a leave deduction made by an attendance penalty policy. */
    @Getter @Builder
    public static class LeaveAppliedRow {
        /** LEAVE or PENALTY. */
        private String kind;
        /** The leave request id (LEAVE) or the review item id (PENALTY) — what the decide call takes. */
        private UUID id;
        private UUID employeeId;
        private String employeeName;
        private String employeeCode;
        private LocalDate startDate;
        private LocalDate endDate;
        private boolean halfDay;
        private BigDecimal totalDays;
        private String leaveType;
        /** PAID or UNPAID; null for a penalty line. */
        private String classification;
        /** PENDING, PARTIALLY_APPROVED, APPROVED or REJECTED. */
        private String status;
        /** A person, or "Attendance Penalisation Policy". */
        private String approver;
        /** True when the row can still be approved/rejected from here. */
        private boolean actionable;
        private String decisionReason;
    }

    @Getter @Setter
    public static class DecideLeaveAppliedRequest {
        private List<UUID> leaveRequestIds;
        private List<UUID> penaltyItemIds;
        @NotBlank @Pattern(regexp = "APPROVED|REJECTED", message = "decision must be APPROVED or REJECTED")
        private String decision;
        /** Required when rejecting. */
        private String reason;
    }

    @Getter @Builder
    public static class DecideLeaveAppliedResponse {
        private List<UUID> succeeded;
        private List<Failure> failed;

        @Getter @Builder
        public static class Failure {
            private UUID id;
            private String kind;
            private String reason;
        }
    }

    /** One employee of the LOP Summary. */
    @Getter @Builder
    public static class LopSummaryRow {
        private UUID employeeId;
        private String employeeName;
        private String employeeCode;
        private BigDecimal unpaidLeaveDays;
        private BigDecimal penaltyLopDays;
        private BigDecimal noAttendanceLopDays;
        private BigDecimal computedLopDays;
        private BigDecimal overrideLopDays;
        private String overrideReason;
        private String overriddenByName;
        private LocalDateTime overriddenAt;
        /** The override when there is one, otherwise the computed days. */
        private BigDecimal finalLopDays;
    }
}
