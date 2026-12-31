package com.nforce.onehr.dto.payroll;

import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Builder
public class PayrollRunEventResponse {
    private UUID id;
    private String eventType;
    private UUID actorId;
    private String actorName;
    private String note;
    private LocalDateTime createdAt;
}
