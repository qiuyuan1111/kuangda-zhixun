package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.ReportIdempotency;
import cn.edu.cumt.campus.governance.domain.ReportTask;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface ReportRepository {

    Optional<ReportTask> findById(String reportId);

    void insertTask(ReportTask task);

    void insertSnapshot(
            String reportId,
            Instant snapshotAt,
            String statisticsJson,
            String sourceRecordsJson,
            String missingDataNotesJson,
            String snapshotHash,
            Instant createdAt
    );

    boolean claimPending(String reportId, Instant startedAt);

    boolean completeSuccess(String reportId, Instant snapshotAt, String objectKey, String fileHash, Instant finishedAt);

    boolean completeFailed(String reportId, String errorMessage, Instant finishedAt);

    int resetStaleRunning(Instant startedBefore);

    List<String> findPendingIds(int limit);

    boolean hasSnapshot(String reportId);

    Optional<ReportIdempotency> findIdempotency(String callerId, String operation, String idempotencyKey);

    void insertIdempotency(
            String callerId,
            String operation,
            String idempotencyKey,
            String requestHash,
            String responseJson,
            Instant createdAt
    );

    long countTickets(Instant from, Instant to, String roomId);

    Map<String, Long> countTicketsBy(String column, Instant from, Instant to, String roomId);

    List<String> findTicketNumbers(Instant from, Instant to, String roomId);

    long countHealthEvents(Instant from, Instant to, String roomId);

    Map<String, Long> countHealthEventsBy(String column, Instant from, Instant to, String roomId);

    List<String> findHealthEventIds(Instant from, Instant to, String roomId);
}
