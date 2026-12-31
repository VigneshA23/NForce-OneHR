package com.nforce.onehr.service.revert;

import java.util.List;
import java.util.Map;

/**
 * A handler's verdict on a revert or redo, given the record's current state: what stops it (blockers),
 * what else the person should know (notes, e.g. "unpaid days go to the next payroll as arrears"), and the
 * state the record will be put into ({@code target}, compared field by field with the current state to
 * show "current -> restored").
 */
public record RevertAssessment(List<String> blockers, List<String> notes, Map<String, Object> target) {

    public static RevertAssessment of(Map<String, Object> target) {
        return new RevertAssessment(List.of(), List.of(), target);
    }

    public RevertAssessment withBlockers(List<String> more) {
        return new RevertAssessment(concat(blockers, more), notes, target);
    }

    public RevertAssessment withNotes(List<String> more) {
        return new RevertAssessment(blockers, concat(notes, more), target);
    }

    private static List<String> concat(List<String> a, List<String> b) {
        if (b == null || b.isEmpty()) return a;
        return java.util.stream.Stream.concat(a.stream(), b.stream()).distinct().toList();
    }
}
