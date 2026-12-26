package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record OutboxEventRow(
        String eventId,
        String topic,
        String aggregateKey,
        String payload,
        String status,
        int retryCount,
        Instant nextRetryAt,
        Instant leaseUntil
) {
}
