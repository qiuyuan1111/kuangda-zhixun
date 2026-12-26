package cn.edu.cumt.campus.governance.domain;

/**
 * 报告生成产物，含统计快照、来源记录、缺失说明与文件摘要。
 */
public record GeneratedReport(
        String statisticsJson,
        String sourceRecordsJson,
        String missingDataNotesJson,
        String snapshotHash,
        String objectKey,
        String fileHash
) {
}
