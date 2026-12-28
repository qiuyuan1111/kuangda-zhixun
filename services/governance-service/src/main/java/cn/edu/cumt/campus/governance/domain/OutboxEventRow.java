package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 事务性发件箱待投递事件记录。
 */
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
