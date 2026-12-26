package cn.edu.cumt.campus.governance.domain.port;

import java.time.Instant;

public interface InboxRepository {

    boolean markProcessed(
            String consumerGroup,
            String sourceModule,
            String eventId,
            String eventType,
            String aggregateKey,
            long aggregateVersion,
            Instant occurredAt,
            Instant processedAt
    );
}
