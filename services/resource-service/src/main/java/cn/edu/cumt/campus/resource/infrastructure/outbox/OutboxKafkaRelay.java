package cn.edu.cumt.campus.resource.infrastructure.outbox;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 事务性发件箱 Kafka 投递中继（满足 IF-A-05 / IF-A-06 ≤10s 事件投递与退避重试要求）。
 * 通过 campus.resource.outbox.kafka-enabled=true 启用。
 */
@Component
@ConditionalOnProperty(prefix = "campus.resource.outbox", name = "kafka-enabled", havingValue = "true")
public class OutboxKafkaRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxKafkaRelay.class);
    private static final int MAX_RETRIES = 10;

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    public OutboxKafkaRelay(OutboxEventRepository outboxEventRepository,
                            KafkaTemplate<String, String> kafkaTemplate) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
    }

    @Scheduled(fixedDelayString = "${campus.resource.outbox.poll-interval-ms:3000}")
    @Transactional
    public int pollAndDispatch() {
        Instant now = Instant.now();
        List<OutboxEventEntity> pending = outboxEventRepository
                .findTop50ByPublishStatusAndNextRetryAtLessThanEqualOrderByIdAsc("PENDING", now);
        int dispatched = 0;
        for (OutboxEventEntity evt : pending) {
            try {
                kafkaTemplate.send(evt.getTopicName(), evt.getPartitionKey(), evt.getPayloadJson())
                        .get(5, TimeUnit.SECONDS);
                evt.setPublishStatus("PUBLISHED");
                evt.setPublishedAt(Instant.now());
                evt.setLastError(null);
                outboxEventRepository.save(evt);
                dispatched++;
            } catch (Exception ex) {
                int retries = evt.getRetryCount() + 1;
                evt.setRetryCount(retries);
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                evt.setLastError(msg.length() <= 500 ? msg : msg.substring(0, 500));
                if (retries >= MAX_RETRIES) {
                    evt.setPublishStatus("DEAD");
                } else {
                    long backoffSec = Math.min(300L, 5L * (1L << Math.min(retries, 6)));
                    evt.setNextRetryAt(Instant.now().plusSeconds(backoffSec));
                }
                outboxEventRepository.save(evt);
                log.warn("Outbox Kafka dispatch failed eventId={} topic={} retry={}",
                        evt.getEventId(), evt.getTopicName(), retries, ex);
            }
        }
        return dispatched;
    }
}
