package cn.edu.cumt.campus.resource.infrastructure.outbox;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 事务性发件箱 Kafka 投递中继（满足 IF-A-05 / IF-A-06 ≤10s 至少一次投递要求）：
 * 1) 短事务租约认领（将 next_retry_at 前推 30s 降低多实例重复拉取竞争）；
 * 2) 事务外同步发送 Kafka，杜绝数据库长事务；
 * 3) 逐条短事务更新状态为 SENT（对齐 MySQL chk_outbox_status）或指数退避 / DEAD_LETTER。
 */
@Component
@ConditionalOnProperty(prefix = "campus.resource.outbox", name = "kafka-enabled", havingValue = "true")
public class OutboxKafkaRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxKafkaRelay.class);
    private static final int MAX_RETRIES = 10;
    private static final long CLAIM_LEASE_SECONDS = 30L;

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate txTemplate;

    public OutboxKafkaRelay(OutboxEventRepository outboxEventRepository,
                            KafkaTemplate<String, String> kafkaTemplate,
                            PlatformTransactionManager transactionManager) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${campus.resource.outbox.poll-interval-ms:3000}")
    public int pollAndDispatch() {
        List<OutboxEventEntity> claimed = claimBatch();
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }
        int dispatched = 0;
        for (OutboxEventEntity evt : claimed) {
            try {
                // 在数据库事务之外执行外部 Kafka I/O，避免占用数据库连接池
                kafkaTemplate.send(evt.getTopicName(), evt.getPartitionKey(), evt.getPayloadJson())
                        .get(5, TimeUnit.SECONDS);
                markSent(evt.getId());
                dispatched++;
            } catch (Exception ex) {
                markFailed(evt.getId(), ex);
                log.warn("Outbox Kafka dispatch failed eventId={} topic={}",
                        evt.getEventId(), evt.getTopicName(), ex);
            }
        }
        return dispatched;
    }

    private List<OutboxEventEntity> claimBatch() {
        return txTemplate.execute(status -> {
            Instant now = Instant.now();
            List<OutboxEventEntity> pending = outboxEventRepository
                    .findTop50ByPublishStatusAndNextRetryAtLessThanEqualOrderByIdAsc("PENDING", now);
            Instant leaseUntil = now.plusSeconds(CLAIM_LEASE_SECONDS);
            for (OutboxEventEntity evt : pending) {
                evt.setNextRetryAt(leaseUntil);
            }
            if (!pending.isEmpty()) {
                outboxEventRepository.saveAll(pending);
            }
            return pending;
        });
    }

    private void markSent(Long id) {
        txTemplate.executeWithoutResult(status -> outboxEventRepository.findById(id).ifPresent(evt -> {
            evt.setPublishStatus("SENT");
            evt.setPublishedAt(Instant.now());
            evt.setLastError(null);
            outboxEventRepository.save(evt);
        }));
    }

    private void markFailed(Long id, Exception ex) {
        txTemplate.executeWithoutResult(status -> outboxEventRepository.findById(id).ifPresent(evt -> {
            int retries = evt.getRetryCount() + 1;
            evt.setRetryCount(retries);
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            evt.setLastError(msg.length() <= 500 ? msg : msg.substring(0, 500));
            if (retries >= MAX_RETRIES) {
                evt.setPublishStatus("DEAD_LETTER");
            } else {
                long backoffSec = Math.min(300L, 5L * (1L << Math.min(retries, 6)));
                evt.setNextRetryAt(Instant.now().plusSeconds(backoffSec));
            }
            outboxEventRepository.save(evt);
        }));
    }
}
