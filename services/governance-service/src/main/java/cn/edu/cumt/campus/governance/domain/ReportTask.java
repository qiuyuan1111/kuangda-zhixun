package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 报告异步任务记录。
 */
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
