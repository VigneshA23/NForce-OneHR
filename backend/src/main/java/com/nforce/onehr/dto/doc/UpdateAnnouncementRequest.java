package com.nforce.onehr.dto.doc;

import lombok.Data;

import java.time.Instant;

@Data
public class UpdateAnnouncementRequest {
    private String title;
    private String body;
    private String audience;
    /** New publishing time for one that is not published yet. */
    private Instant scheduledFor;
    /** True to take the publishing time off, leaving a plain draft. */
    private boolean clearSchedule = false;
}
