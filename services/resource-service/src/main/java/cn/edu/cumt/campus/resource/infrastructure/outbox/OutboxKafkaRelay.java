package cn.edu.cumt.campus.resource.infrastructure.outbox;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 事务性发件箱 Kafka 投递中继（满足 IF-A-05 / IF-A-06 ≤10s 至少一次投递要求）：
 * 1) 逐条原子 CAS 认领（携带 expectedNextRetryAt + expectedRetryCount，将 next_retry_at 推进至独立租约到期时间）；
 * 2) 事务外同步发送 Kafka（最多 20 条 × 5s < 120s 租约，且发送前校验租约安全余量），杜绝数据库长事务与租约过期并发竞争；
 * 3) 回写严格带 PENDING + claimedLeaseUntil + claimedRetryCount 条件更新，防止迟到失败覆盖已成功状态。
 */
@Component
@ConditionalOnProperty(prefix = "campus.resource.outbox", name = "kafka-enabled", havingValue = "true")
public class OutboxKafkaRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxKafkaRelay.class);
    private static final int MAX_RETRIES = 10;
    private static final long CLAIM_LEASE_SECONDS = 120L;
    private static final long SEND_TIMEOUT_SECONDS = 5L;
    private static final long LEASE_SAFETY_MARGIN_SECONDS = 5L;

    public record ClaimedEvent(OutboxEventEntity event, Instant leaseUntil, int claimedRetryCount) {
    }

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate txTemplate;
    private final long claimLeaseSeconds;
    private final Clock clock;

    @Autowired
    public OutboxKafkaRelay(OutboxEventRepository outboxEventRepository,
                            KafkaTemplate<String, String> kafkaTemplate,
                            PlatformTransactionManager transactionManager) {
        this(outboxEventRepository, kafkaTemplate, transactionManager, CLAIM_LEASE_SECONDS, Clock.systemUTC());
    }

    public OutboxKafkaRelay(OutboxEventRepository outboxEventRepository,
                            KafkaTemplate<String, String> kafkaTemplate,
                            PlatformTransactionManager transactionManager,
                            long claimLeaseSeconds,
                            Clock clock) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.txTemplate = new TransactionTemplate(transactionManager);
        this.claimLeaseSeconds = Math.max(1L, claimLeaseSeconds);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${campus.resource.outbox.poll-interval-ms:3000}")
    public int pollAndDispatch() {
        List<ClaimedEvent> claimed = claimBatch();
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }
        int dispatched = 0;
        for (ClaimedEvent item : claimed) {
            if (claimLeaseSeconds > LEASE_SAFETY_MARGIN_SECONDS
                    && clock.instant().isAfter(item.leaseUntil().minusSeconds(LEASE_SAFETY_MARGIN_SECONDS))) {
                log.warn("Outbox relay stopping batch early due to approaching lease expiry eventId={}",
                        item.event().getEventId());
                break;
            }
            OutboxEventEntity evt = item.event();
            try {
                // 在数据库事务之外执行外部 Kafka I/O，避免占用数据库连接池
                kafkaTemplate.send(evt.getTopicName(), evt.getPartitionKey(), evt.getPayloadJson())
                        .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (markSentIfClaimed(item)) {
                    dispatched++;
                } else {
                    log.warn("Outbox CAS markSent skipped (lease expired or updated by another instance) eventId={}",
                            evt.getEventId());
                }
            } catch (Exception ex) {
                boolean updated = markFailedIfClaimed(item, ex);
                if (!updated) {
                    log.warn("Outbox stale failure ignored (record already updated/sent) eventId={}",
                            evt.getEventId());
                } else {
                    log.warn("Outbox Kafka dispatch failed eventId={} topic={}",
                            evt.getEventId(), evt.getTopicName(), ex);
                }
            }
        }
        return dispatched;
    }

    private List<ClaimedEvent> claimBatch() {
        return txTemplate.execute(status -> {
            Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
            List<OutboxEventEntity> candidates = outboxEventRepository
                    .findTop20ByPublishStatusAndNextRetryAtLessThanEqualOrderByIdAsc("PENDING", now);
            List<ClaimedEvent> claimed = new ArrayList<>();
            for (OutboxEventEntity evt : candidates) {
                Instant expectedNextRetryAt = evt.getNextRetryAt() != null
                        ? evt.getNextRetryAt().truncatedTo(ChronoUnit.MILLIS)
                        : Instant.EPOCH;
                int expectedRetryCount = evt.getRetryCount();
                Instant candidateLease = now.plusSeconds(claimLeaseSeconds).truncatedTo(ChronoUnit.MILLIS);
                Instant leaseUntil = candidateLease.isAfter(expectedNextRetryAt)
                        ? candidateLease
                        : expectedNextRetryAt.plusMillis(Math.max(1L, claimLeaseSeconds * 1000L));
                int updated = outboxEventRepository.atomicClaim(
                        evt.getId(), now, expectedNextRetryAt, expectedRetryCount, leaseUntil);
                if (updated == 1) {
                    claimed.add(new ClaimedEvent(evt, leaseUntil, expectedRetryCount));
                }
            }
            return claimed;
        });
    }

    private boolean markSentIfClaimed(ClaimedEvent item) {
        Integer updated = txTemplate.execute(status -> outboxEventRepository.markSentIfClaimed(
                item.event().getId(),
                item.leaseUntil(),
                item.claimedRetryCount(),
                clock.instant().truncatedTo(ChronoUnit.MILLIS)
        ));
        return updated != null && updated == 1;
    }

    private boolean markFailedIfClaimed(ClaimedEvent item, Exception ex) {
        int nextRetries = item.claimedRetryCount() + 1;
        String nextStatus = (nextRetries >= MAX_RETRIES) ? "DEAD_LETTER" : "PENDING";
        String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
        String truncatedMsg = msg.length() <= 500 ? msg : msg.substring(0, 500);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Instant nextRetryAt = (nextRetries >= MAX_RETRIES)
                ? item.leaseUntil()
                : now.plusSeconds(Math.min(300L, 5L * (1L << Math.min(nextRetries, 6))))
                        .truncatedTo(ChronoUnit.MILLIS);
        Integer updated = txTemplate.execute(status -> outboxEventRepository.markFailedIfClaimed(
                item.event().getId(),
                item.leaseUntil(),
                item.claimedRetryCount(),
                nextRetries,
                nextStatus,
                nextRetryAt,
                truncatedMsg
        ));
        return updated != null && updated == 1;
    }
}
