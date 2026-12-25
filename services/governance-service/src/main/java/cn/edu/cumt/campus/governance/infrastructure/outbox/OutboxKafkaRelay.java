package cn.edu.cumt.campus.governance.infrastructure.outbox;

import cn.edu.cumt.campus.governance.domain.OutboxEventRow;
import cn.edu.cumt.campus.governance.domain.port.OutboxRelayRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * 治理服务事务性发件箱 Kafka 投递中继：轮询 outbox_event 并投递 restriction.changed 至 C/D。
 * 使用租约 + CAS 防止多实例重复发送/迟到回写；外部 I/O 不持有数据库事务。
 */
@Component
@ConditionalOnProperty(prefix = "campus.governance.outbox", name = "kafka-enabled", havingValue = "true")
public class OutboxKafkaRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxKafkaRelay.class);

    private final OutboxRelayRepository repository;
    private final OutboxEventSender sender;
    private final Clock clock;
    private final int batchSize;
    private final long claimLeaseSeconds;
    private final int maxRetries;

    public OutboxKafkaRelay(
            OutboxRelayRepository repository,
            OutboxEventSender sender,
            Clock clock,
            @Value("${campus.governance.outbox.batch-size:20}") int batchSize,
            @Value("${campus.governance.outbox.claim-lease-seconds:30}") long claimLeaseSeconds,
            @Value("${campus.governance.outbox.max-retries:10}") int maxRetries
    ) {
        this.repository = repository;
        this.sender = sender;
        this.clock = clock;
        this.batchSize = Math.max(1, batchSize);
        this.claimLeaseSeconds = Math.max(1L, claimLeaseSeconds);
        this.maxRetries = Math.max(1, maxRetries);
    }

    @Scheduled(fixedDelayString = "${campus.governance.outbox.poll-interval-ms:1000}")
    public int pollAndDispatch() {
        Instant now = now();
        List<OutboxEventRow> due = repository.findDispatchable(now, batchSize);
        int dispatched = 0;
        for (OutboxEventRow row : due) {
            String leaseToken = UUID.randomUUID().toString();
            Instant leaseUntil = now.plusSeconds(claimLeaseSeconds);
            if (!repository.claim(row.eventId(), row.status(), row.retryCount(), row.leaseUntil(),
                    leaseUntil, leaseToken, now)) {
                continue;
            }
            try {
                sender.send(row.topic(), row.aggregateKey(), row.payload());
                if (repository.markPublished(row.eventId(), leaseToken, now())) {
                    dispatched++;
                } else {
                    log.warn("Outbox markPublished skipped (lease expired or taken over) eventId={}", row.eventId());
                }
            } catch (Exception ex) {
                int newRetryCount = row.retryCount() + 1;
                boolean exhausted = newRetryCount >= maxRetries;
                String newStatus = exhausted ? "FAILED" : "PENDING";
                Instant nextRetryAt = exhausted
                        ? leaseUntil
                        : now().plusSeconds(Math.min(300L, 5L * (1L << Math.min(newRetryCount, 6))));
                String error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                String truncated = error.length() <= 500 ? error : error.substring(0, 500);
                if (!repository.markFailed(row.eventId(), leaseToken, row.retryCount(), newRetryCount,
                        newStatus, nextRetryAt, truncated)) {
                    log.warn("Outbox stale failure ignored (record already updated) eventId={}", row.eventId());
                } else {
                    log.warn("Outbox Kafka dispatch failed eventId={} topic={} retry={} status={}",
                            row.eventId(), row.topic(), newRetryCount, newStatus, ex);
                }
            }
        }
        return dispatched;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
