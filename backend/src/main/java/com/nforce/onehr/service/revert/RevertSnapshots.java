package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.AttendanceRequest;
import com.nforce.onehr.entity.OvertimeRequest;
import com.nforce.onehr.entity.RegularizationRequest;

import java.util.Map;

import static com.nforce.onehr.service.revert.RevertStates.state;
import static com.nforce.onehr.service.revert.RevertStates.time;

/**
 * The decision fields of each request type, as journaled at decision time and read back by the revert handlers —
 * one definition per type so the recorded and current states always have the same shape.
 */
public final class RevertSnapshots {

    private RevertSnapshots() {}

    public static Map<String, Object> decision(AttendanceRequest r) {
        return state("status", r.getStatus(), "reviewedBy", r.getReviewedBy(), "reviewedAt", time(r.getReviewedAt()),
                "reviewComment", r.getReviewComment());
    }

    public static Map<String, Object> decision(OvertimeRequest r) {
        return state("status", r.getStatus(), "reviewedBy", r.getReviewedBy(), "reviewedAt", time(r.getReviewedAt()),
                "reviewComment", r.getReviewComment());
    }

    public static Map<String, Object> decision(RegularizationRequest r) {
        return state("status", r.getStatus(), "reviewedBy", r.getReviewedBy(), "reviewedAt", time(r.getReviewedAt()),
                "reviewComment", r.getReviewComment());
    }
}
