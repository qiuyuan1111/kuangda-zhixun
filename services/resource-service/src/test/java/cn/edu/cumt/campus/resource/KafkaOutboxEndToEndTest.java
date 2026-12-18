package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.infrastructure.outbox.OutboxKafkaRelay;
import cn.edu.cumt.campus.resource.infrastructure.outbox.ResourceOutboxPublisher;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实进程内 Kafka Broker（@EmbeddedKafka）端到端验证：
 * ResourceOutboxPublisher 写库 -> OutboxKafkaRelay 轮询投递 -> KafkaConsumer 真实消费并校验 R04 信封。
 */
@SpringBootTest
@ActiveProfiles("test")
@EmbeddedKafka(partitions = 1, topics = {
        ResourceOutboxPublisher.TOPIC_ELIGIBILITY_CHANGED,
        ResourceOutboxPublisher.TOPIC_LAYOUT_CHANGED,
        ResourceOutboxPublisher.TOPIC_HEALTH_NOTICE
})
@TestPropertySource(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "campus.resource.outbox.kafka-enabled=true",
        "campus.resource.outbox.poll-interval-ms=600000"
})
class KafkaOutboxEndToEndTest {

    @Autowired private ResourceOutboxPublisher outboxPublisher;
    @Autowired private OutboxKafkaRelay outboxKafkaRelay;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private EmbeddedKafkaBroker embeddedKafkaBroker;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void shouldDispatchOutboxEventToRealEmbeddedKafkaAndConsumeValidEnvelope() throws Exception {
        outboxEventRepository.deleteAll();

        String traceId = UUID.randomUUID().toString();
        outboxPublisher.publishRoomEligibilityChanged(
                "NOTICE", "B2", null, "南湖校区", "公用多媒体",
                LocalDate.of(2026, 12, 16), "3-4", null,
                1L, "Kafka端到端验证", Instant.now(), traceId
        );

        int dispatched = outboxKafkaRelay.pollAndDispatch();
        assertThat(dispatched).isEqualTo(1);

        List<OutboxEventEntity> saved = outboxEventRepository.findByEventType("room.eligibility.changed");
        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getPublishStatus()).isEqualTo("SENT");

        Map<String, Object> consumerProps = KafkaTestUtils.consumerProps(
                "module-a-e2e-group", "true", embeddedKafkaBroker);
        consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        DefaultKafkaConsumerFactory<String, String> cf = new DefaultKafkaConsumerFactory<>(
                consumerProps, new StringDeserializer(), new StringDeserializer());
        try (Consumer<String, String> consumer = cf.createConsumer()) {
            embeddedKafkaBroker.consumeFromAnEmbeddedTopic(consumer, ResourceOutboxPublisher.TOPIC_ELIGIBILITY_CHANGED);
            ConsumerRecord<String, String> record = KafkaTestUtils.getSingleRecord(
                    consumer, ResourceOutboxPublisher.TOPIC_ELIGIBILITY_CHANGED, Duration.ofSeconds(10));
            assertThat(record).isNotNull();
            JsonNode env = objectMapper.readTree(record.value());
            assertThat(env.path("eventType").asText()).isEqualTo("room.eligibility.changed");
            assertThat(env.path("schemaVersion").asInt()).isEqualTo(1);
            assertThat(env.path("sourceModule").asText()).isEqualTo("A");
            assertThat(env.path("traceId").asText()).isEqualTo(traceId);
            assertThat(env.path("payload").path("scopeType").asText()).isEqualTo("NOTICE");
            assertThat(env.path("payload").path("slot").asText()).isEqualTo("3-4");
        }
    }
}
