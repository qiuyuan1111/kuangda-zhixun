package cn.edu.cumt.campus.governance.domain;

public record GeneratedReport(
        String statisticsJson,
        String sourceRecordsJson,
        String missingDataNotesJson,
        String snapshotHash,
        String objectKey,
        String fileHash
) {
}
