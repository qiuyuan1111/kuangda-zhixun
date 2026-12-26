package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.OutboxEventRow;

import java.time.Instant;
import java.util.List;

public interface OutboxRelayRepository {

    List<OutboxEventRow> findDispatchable(Instant now, int limit);

    boolean claim(
            String eventId,
            String expectedStatus,
            int expectedRetryCount,
            Instant expectedLeaseUntil,
            Instant leaseUntil,
            String leaseToken,
            Instant now
    );

    boolean markPublished(String eventId, String leaseToken, Instant publishedAt);

    boolean markFailed(
            String eventId,
            String leaseToken,
            int expectedRetryCount,
            int newRetryCount,
            String newStatus,
            Instant nextRetryAt,
            String lastError
    );
}
