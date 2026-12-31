package com.nforce.onehr.dto.revert;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request and response bodies of /api/reverts. */
public final class RevertDtos {

    private RevertDtos() {}

    /** A journaled operation on a record, with what can be done with it now. */
    public record OperationView(UUID id, String module, String operationType, String targetType, String targetId,
                                String summary, Instant performedAt, UUID actorId, String actorName,
                                UUID subjectUserId, String subjectName, String status,
                                boolean revertable, boolean redoable, String unavailableReason) {}

    public record Change(String field, String label, Object current, Object restored) {}

    /** What a revert/redo would do right now. {@code stateHash} must be sent back with the request. */
    public record PreviewView(UUID operationId, String kind, String summary, boolean eligible, List<String> blockers,
                              List<Change> changes, List<String> notes, boolean redoAvailableAfter,
                              List<String> notifies, String stateHash) {}

    public record RevertRequest(@NotBlank @Size(min = 10, max = 500) String reason, String stateHash) {}

    public record ResultView(UUID transactionId, UUID operationId, String operationStatus, boolean redoAvailable) {}

    public record TransactionView(UUID id, UUID operationId, String module, String operationType, String summary,
                                  String kind, UUID actorId, String actorName, String reason, Instant createdAt,
                                  UUID subjectUserId, String subjectName, Map<String, Object> stateBefore,
                                  Map<String, Object> stateAfter, boolean redoAvailable) {}

    public record HistoryView(OperationView original, Map<String, Object> before, Map<String, Object> after,
                              List<TransactionView> transactions) {}

    public record Page<T>(List<T> content, int page, int size, long totalElements, int totalPages) {}
}
