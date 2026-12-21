package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record ReportTask(
        String reportId,
        String requesterId,
        String reportScopeJson,
        String templateVersion,
        String status,
        Instant snapshotAt,
        String objectKey,
        String fileHash,
        String errorMessage,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        long version
) {
}
