package com.nforce.onehr.dto.helpdesk;

import lombok.Builder;
import lombok.Data;

import java.util.UUID;

@Data
@Builder
public class AssignableAgentDto {
    private UUID userId;
    private String name;
    private boolean active;
    /** Can be given a ticket today; false for someone listed only so their old tickets stay filterable. */
    private boolean assignable;
}
