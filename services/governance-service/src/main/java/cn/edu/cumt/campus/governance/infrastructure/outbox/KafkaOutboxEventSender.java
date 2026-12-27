package cn.edu.cumt.campus.governance.infrastructure.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 基于 KafkaTemplate 的发件箱事件发送适配器，带发送超时。
 */
@Component
@ConditionalOnProperty(prefix = "campus.governance.outbox", name = "kafka-enabled", havingValue = "true")
public class KafkaOutboxEventSender implements OutboxEventSender {

    private static final long SEND_TIMEOUT_SECONDS = 5L;

    private final KafkaTemplate<String, String> kafkaTemplate;

    /**
     * 创建 {@link KafkaOutboxEventSender} 实例并注入所需依赖。
     *
     * @param kafkaTemplate 入参 {@code kafkaTemplate}
     */
    public KafkaOutboxEventSender(KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    /**
     * 将事件同步发送到指定 Kafka topic 并等待确认。
     *
     * @param topic Kafka topic
     * @param key 消息键
     * @param payload 事件载荷 JSON
     */
    @Override
    public void send(String topic, String key, String payload) {
        try {
            kafkaTemplate.send(topic, key, payload).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("kafka send interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("kafka send failed: " + cause.getMessage(), cause);
        } catch (TimeoutException e) {
            throw new IllegalStateException("kafka send timed out", e);
        }
    }
}
