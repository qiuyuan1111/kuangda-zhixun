package cn.edu.cumt.campus.resource.infrastructure.outbox;

import cn.edu.cumt.campus.resource.domain.port.EventPublisher;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 事务性发件箱发布器（严格对齐 contracts/asyncapi/schemas/*.json 与 R04 冻结 Kafka 信封契约）：
 * - Topic 统一命名为 campus.<event>.v1；
 * - 统一事件信封：eventId / eventType / schemaVersion(整数 1) / sourceModule("A") /
 *   aggregateKey / aggregateVersion / occurredAt / traceId / payload；
 * - 严格遵守 additionalProperties: false，不输出契约外字段。
 */
@Component
public class ResourceOutboxPublisher implements EventPublisher {

    private static final Logger log = LoggerFactory.getLogger(ResourceOutboxPublisher.class);
    public static final String TOPIC_ELIGIBILITY_CHANGED = "campus.room.eligibility.changed.v1";
    public static final String TOPIC_HEALTH_NOTICE = "campus.health.notice.v1";
    public static final String TOPIC_LAYOUT_CHANGED = "campus.layout.changed.v1";

    private static final Set<String> VALID_SCOPE_TYPES = Set.of(
            "BUILDING", "ROOM", "NOTICE", "SOURCE", "RULE"
    );
    private static final Set<String> VALID_HEALTH_TYPES = Set.of(
            "NO_NOTICE", "EXPIRED", "FETCH_FAILED", "ROW_COUNT_MISMATCH",
            "PARSE_FAILED", "REVIEW_OVERDUE", "RECOVERED"
    );

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    public ResourceOutboxPublisher(OutboxEventRepository outboxEventRepository, ObjectMapper objectMapper) {
        this.outboxEventRepository = outboxEventRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public void publishRoomEligibilityChanged(String scopeType, String buildingId, String roomId,
                                              String campus, String venueCategory, LocalDate date,
                                              String periodPair, String ruleVersion,
                                              long aggregateVersion, String reason, Instant effectiveAt,
                                              String traceId) {
        if (scopeType == null || !VALID_SCOPE_TYPES.contains(scopeType)) {
            throw new IllegalArgumentException("非法 scopeType: " + scopeType);
        }
        String eventId = UUID.randomUUID().toString();
        String safeTraceId = normalizeUuid(traceId);
        Instant now = (effectiveAt != null) ? effectiveAt : Instant.now();
        long safeVersion = Math.max(1L, aggregateVersion);
        String safeReason = (reason != null && !reason.isBlank()) ? reason : "资格状态变更";
        if (safeReason.length() > 256) {
            safeReason = safeReason.substring(0, 256);
        }

        String scopeKey;
        Map<String, Object> payload = new LinkedHashMap<>();
        switch (scopeType) {
            case "BUILDING" -> {
                scopeKey = "BUILDING:" + buildingId;
                payload.put("scopeKey", scopeKey);
                payload.put("scopeType", "BUILDING");
                payload.put("buildingId", buildingId);
            }
            case "ROOM" -> {
                scopeKey = "ROOM:" + roomId;
                payload.put("scopeKey", scopeKey);
                payload.put("scopeType", "ROOM");
                payload.put("roomId", roomId);
                if (buildingId != null && !buildingId.isBlank()) {
                    payload.put("buildingId", buildingId);
                }
            }
            case "RULE" -> {
                scopeKey = "RULE:" + ruleVersion;
                payload.put("scopeKey", scopeKey);
                payload.put("scopeType", "RULE");
                payload.put("ruleVersion", ruleVersion);
            }
            default -> {
                // NOTICE / SOURCE
                scopeKey = String.format("scope:%s:%s:%s:%s:%s",
                        campus != null ? campus : "南湖校区",
                        buildingId,
                        venueCategory != null ? venueCategory : "公用多媒体",
                        date,
                        periodPair);
                payload.put("scopeKey", scopeKey);
                payload.put("scopeType", scopeType);
                if (buildingId != null && !buildingId.isBlank()) {
                    payload.put("buildingId", buildingId);
                }
                payload.put("date", date.toString());
                payload.put("slot", periodPair);
                payload.put("scope", scopeKey);
            }
        }
        payload.put("version", safeVersion);
        payload.put("effectiveAt", toIso(now));
        payload.put("reason", safeReason);

        saveEnvelope(eventId, "room.eligibility.changed", TOPIC_ELIGIBILITY_CHANGED,
                scopeKey, safeVersion, now, safeTraceId, payload);
    }

    @Override
    public void publishHealthNotice(String healthType, String campus, String buildingId,
                                    String venueCategory, LocalDate date, String periodPair,
                                    String scopeReason, String taskId, String noticeId,
                                    Instant occurredAt, Instant recoveredAt, String traceId) {
        if (healthType == null || !VALID_HEALTH_TYPES.contains(healthType)) {
            throw new IllegalArgumentException("非法 healthType（不在契约枚举内）: " + healthType);
        }
        String eventId = UUID.randomUUID().toString();
        String safeTraceId = normalizeUuid(traceId);
        Instant now = (occurredAt != null) ? occurredAt : Instant.now();
        String scopeKey = String.format("scope:%s:%s:%s:%s:%s", campus, buildingId, venueCategory, date, periodPair);

        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("campus", campus);
        scope.put("buildingId", buildingId);
        scope.put("venueCategory", venueCategory);
        scope.put("date", date.toString());
        scope.put("periodPair", periodPair);
        if (scopeReason != null && !scopeReason.isBlank()) {
            scope.put("reason", scopeReason);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("healthType", healthType);
        payload.put("taskId", taskId);
        payload.put("noticeId", noticeId);
        payload.put("scopeKey", scopeKey);
        payload.put("scope", scope);
        payload.put("occurredAt", toIso(now));
        payload.put("recoveredAt", recoveredAt == null ? null : toIso(recoveredAt));

        saveEnvelope(eventId, "health.notice", TOPIC_HEALTH_NOTICE,
                scopeKey, Math.max(1L, System.currentTimeMillis()), now, safeTraceId, payload);
    }

    @Override
    public void publishLayoutChanged(String roomId, int layoutVersion, Instant occurredAt, String traceId) {
        String eventId = UUID.randomUUID().toString();
        String safeTraceId = normalizeUuid(traceId);
        Instant now = (occurredAt != null) ? occurredAt : Instant.now();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("roomId", roomId);
        payload.put("layoutVersion", layoutVersion);

        saveEnvelope(eventId, "layout.changed", TOPIC_LAYOUT_CHANGED,
                roomId, layoutVersion, now, safeTraceId, payload);
    }

    protected void saveEnvelope(String eventId, String eventType, String topic,
                                String aggregateKey, long aggregateVersion, Instant occurredAt,
                                String traceId, Map<String, Object> payload) {
        try {
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("eventId", eventId);
            envelope.put("eventType", eventType);
            envelope.put("schemaVersion", 1);
            envelope.put("sourceModule", "A");
            envelope.put("aggregateKey", aggregateKey);
            envelope.put("aggregateVersion", aggregateVersion);
            envelope.put("occurredAt", toIso(occurredAt));
            envelope.put("traceId", traceId);
            envelope.put("payload", payload);

            OutboxEventEntity evt = new OutboxEventEntity();
            evt.setEventId(eventId);
            evt.setEventType(eventType);
            evt.setSchemaVersion("1");
            evt.setTopicName(topic);
            evt.setPartitionKey(aggregateKey.length() <= 64 ? aggregateKey : aggregateKey.substring(0, 64));
            evt.setBusinessKey(aggregateKey.length() <= 128 ? aggregateKey : aggregateKey.substring(0, 128));
            evt.setBusinessVersion(aggregateVersion);
            evt.setPayloadJson(objectMapper.writeValueAsString(envelope));
            evt.setTraceId(traceId);
            evt.setOccurredAt(occurredAt);
            evt.setPublishStatus("PENDING");
            evt.setRetryCount(0);
            evt.setNextRetryAt(occurredAt);
            outboxEventRepository.save(evt);
        } catch (Exception e) {
            throw new IllegalStateException("写入 Outbox 事件失败", e);
        }
    }

    private static String normalizeUuid(String raw) {
        if (raw != null && !raw.isBlank()) {
            try {
                return UUID.fromString(raw.trim()).toString();
            } catch (IllegalArgumentException ex) {
                log.debug("事件 traceId 非合法 UUID，回退生成新 traceId");
            }
        }
        return UUID.randomUUID().toString();
    }

    protected static String toIso(Instant instant) {
        return ApiTimeFormat.format(instant);
    }
}
