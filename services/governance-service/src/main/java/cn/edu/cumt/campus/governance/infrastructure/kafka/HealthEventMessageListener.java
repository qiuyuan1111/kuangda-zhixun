package cn.edu.cumt.campus.governance.infrastructure.kafka;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthSignal;
import cn.edu.cumt.campus.governance.domain.port.InboxRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 消费 A health.notice 与 B monitor.invalid 事件，写入 E 健康诊断事件（含 inbox 去重）。
 * inbox 去重与健康事件落库在同一事务内完成；处理异常向上抛出以触发 Kafka 重试/DLT。
 */
@Component
@ConditionalOnProperty(prefix = "campus.governance.health", name = "kafka-enabled", havingValue = "true")
public class HealthEventMessageListener {

    private static final Logger log = LoggerFactory.getLogger(HealthEventMessageListener.class);
    private static final String CONSUMER_GROUP_EXPRESSION =
            "${campus.governance.health.consumer-group:"
                    + "${spring.kafka.consumer.group-id:campus-e-governance-v1}}";
    private static final String HEALTH_NOTICE_EVENT_TYPE = "health.notice";
    private static final String MONITOR_INVALID_EVENT_TYPE = "monitor.invalid";
    private static final String SOURCE_A = "A";
    private static final String SOURCE_B = "B";
    private static final long DEFAULT_AGGREGATE_VERSION = 1L;

    private final ObjectMapper objectMapper;
    private final HealthDiagnosisService healthDiagnosisService;
    private final InboxRepository inboxRepository;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final String consumerGroup;

    /**
     * 创建 {@link HealthEventMessageListener} 实例并注入所需依赖。
     *
     * @param objectMapper 入参 {@code objectMapper}
     * @param healthDiagnosisService 入参 {@code healthDiagnosisService}
     * @param inboxRepository 入参 {@code inboxRepository}
     * @param transactionTemplate 入参 {@code transactionTemplate}
     * @param clock 入参 {@code clock}
     * @param consumerGroup 入参 {@code consumerGroup}
     */
    public HealthEventMessageListener(
            ObjectMapper objectMapper,
            HealthDiagnosisService healthDiagnosisService,
            InboxRepository inboxRepository,
            TransactionTemplate transactionTemplate,
            Clock clock,
            @Value(CONSUMER_GROUP_EXPRESSION)
            String consumerGroup
    ) {
        this.objectMapper = objectMapper;
        this.healthDiagnosisService = healthDiagnosisService;
        this.inboxRepository = inboxRepository;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.consumerGroup = consumerGroup;
    }

    /**
     * 消费 A health.notice 事件并执行解析、去重与落库。
     *
     * @param message Kafka 消息原文
     */
    @KafkaListener(
            id = "governance-health-notice",
            topics = "${campus.governance.health.topics.health-notice:campus.health.notice.v1}",
            groupId = CONSUMER_GROUP_EXPRESSION
    )
    public void onHealthNotice(String message) {
        process(message, HEALTH_NOTICE_EVENT_TYPE, SOURCE_A);
    }

    /**
     * 消费 B monitor.invalid 事件并执行解析、去重与落库。
     *
     * @param message Kafka 消息原文
     */
    @KafkaListener(
            id = "governance-monitor-invalid",
            topics = "${campus.governance.health.topics.monitor-invalid:campus.monitor.invalid.v1}",
            groupId = CONSUMER_GROUP_EXPRESSION
    )
    public void onMonitorInvalid(String message) {
        process(message, MONITOR_INVALID_EVENT_TYPE, SOURCE_B);
    }

    /**
     * 解析事件、inbox 去重并在本地事务内写入健康事件。
     *
     * @param message Kafka 消息原文
     * @param expectedEventType 期望的事件类型
     * @param expectedSource 期望的来源模块
     * @return 处理结果或查询结果
     */
    public Optional<HealthEvent> process(String message, String expectedEventType, String expectedSource) {
        long startedNanos = System.nanoTime();
        ParsedEvent parsed;
        try {
            parsed = parse(message, expectedEventType, expectedSource);
        } catch (JsonProcessingException e) {
            log.warn("Health event parse failed eventType={} error={}",
                    expectedEventType, e.getClass().getSimpleName());
            return Optional.empty();
        }
        if (parsed == null) {
            return Optional.empty();
        }
        try {
            Optional<HealthEvent> result = transactionTemplate.execute(status -> {
                Instant processedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
                boolean first = inboxRepository.markProcessed(
                        consumerGroup, parsed.sourceModule(), parsed.eventId(), parsed.eventType(),
                        parsed.aggregateKey(), parsed.aggregateVersion(), parsed.occurredAt(), processedAt);
                if (!first) {
                    log.info("Health event duplicate skipped eventId={} source={}",
                            parsed.eventId(), parsed.sourceModule());
                    return Optional.<HealthEvent>empty();
                }
                Optional<HealthEvent> event = healthDiagnosisService.recordSignalInTransaction(parsed.signal());
                log.info("event=health_kafka_consumed eventType={} source={} eventId={} traceId={} "
                                + "durationMs={} outcome=SUCCESS",
                        parsed.eventType(), parsed.sourceModule(), parsed.eventId(), parsed.traceId(),
                        elapsedMs(startedNanos));
                return event;
            });
            return result == null ? Optional.empty() : result;
        } catch (DuplicateKeyException duplicate) {
            log.info("Health event duplicate skipped eventId={} source={}", parsed.eventId(), parsed.sourceModule());
            return Optional.empty();
        } catch (ApiException e) {
            if (e.errorCode() == ErrorCode.BAD_REQUEST) {
                log.warn("Health event rejected eventType={} code={}", expectedEventType, e.errorCode().code());
                return Optional.empty();
            }
            log.warn("Health event processing failed, will retry eventType={} code={}",
                    expectedEventType, e.errorCode().code());
            throw e;
        } catch (RuntimeException e) {
            log.warn("Health event processing failed, will retry eventType={} durationMs={} error={}",
                    expectedEventType, elapsedMs(startedNanos), e.getClass().getSimpleName());
            throw e;
        }
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    private ParsedEvent parse(String message, String expectedEventType, String expectedSource)
            throws JsonProcessingException {
        JsonNode root = objectMapper.readTree(message);
        if (root == null || !root.isObject()) {
            log.warn("Health event ignored: not object eventType={}", expectedEventType);
            return null;
        }
        String eventType = text(root, "eventType");
        String sourceModule = text(root, "sourceModule");
        String eventId = text(root, "eventId");
        String traceId = text(root, "traceId");
        String aggregateKey = text(root, "aggregateKey");
        JsonNode payload = root.get("payload");
        if (!expectedEventType.equals(eventType) || !expectedSource.equals(sourceModule)
                || eventId == null || traceId == null || aggregateKey == null
                || payload == null || !payload.isObject()) {
            log.warn("Health event ignored: invalid envelope eventType={} source={}", eventType, sourceModule);
            return null;
        }
        long aggregateVersion = root.path("aggregateVersion").isIntegralNumber()
                ? root.path("aggregateVersion").asLong() : DEFAULT_AGGREGATE_VERSION;
        Instant envelopeOccurredAt = parseInstant(text(root, "occurredAt"));
        HealthSignal signal;
        Instant occurredAt;
        if (SOURCE_A.equals(sourceModule)) {
            String healthType = text(payload, "healthType");
            String scopeKey = text(payload, "scopeKey");
            JsonNode scope = payload.get("scope");
            occurredAt = parseInstant(text(payload, "occurredAt"));
            if (occurredAt == null) {
                occurredAt = envelopeOccurredAt;
            }
            if (healthType == null || scopeKey == null || scope == null || !scope.isObject() || occurredAt == null) {
                log.warn("A health.notice ignored: missing fields eventId={}", eventId);
                return null;
            }
            signal = new HealthSignal(
                    SOURCE_A,
                    healthType,
                    scopeKey,
                    objectMapper.writeValueAsString(scope),
                    null,
                    GovernanceConstants.DEFAULT_SEVERITY,
                    occurredAt,
                    null,
                    parseInstant(text(payload, "recoveredAt")),
                    traceId);
        } else {
            String roomId = text(payload, "roomId");
            String cameraId = text(payload, "cameraId");
            String healthType = text(payload, "type");
            occurredAt = parseInstant(text(payload, "occurredAt"));
            if (occurredAt == null) {
                occurredAt = envelopeOccurredAt;
            }
            if (roomId == null || cameraId == null || healthType == null || occurredAt == null) {
                log.warn("B monitor.invalid ignored: missing fields eventId={}", eventId);
                return null;
            }
            Map<String, Object> scope = new LinkedHashMap<>();
            scope.put("roomId", roomId);
            scope.put("cameraId", cameraId);
            signal = new HealthSignal(
                    SOURCE_B,
                    healthType,
                    aggregateKey,
                    objectMapper.writeValueAsString(scope),
                    roomId,
                    GovernanceConstants.DEFAULT_SEVERITY,
                    occurredAt,
                    parseInstant(text(payload, "lastValidCaptureTime")),
                    parseInstant(text(payload, "recoveredAt")),
                    traceId);
        }
        if (occurredAt == null) {
            log.warn("Health event ignored: occurredAt missing eventId={}", eventId);
            return null;
        }
        return new ParsedEvent(
                eventId, eventType, sourceModule, traceId, aggregateKey,
                aggregateVersion, occurredAt, signal);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual() || value.asText().isBlank()) {
            return null;
        }
        return value.asText();
    }

    private static Instant parseInstant(String value) {
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private record ParsedEvent(
            String eventId,
            String eventType,
            String sourceModule,
            String traceId,
            String aggregateKey,
            long aggregateVersion,
            Instant occurredAt,
            HealthSignal signal
    ) {
    }
}
