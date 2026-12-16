package cn.edu.cumt.campus.resource.infrastructure.outbox;

import cn.edu.cumt.campus.resource.domain.port.EventPublisher;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 事务性发件箱发布器（对齐 SDD V0.13 ResourceOutbox 与 R04 冻结 Kafka 信封契约）：
 * - Topic 统一命名为 campus.<event>.v1；
 * - 统一事件信封：eventId / eventType / schemaVersion(整数 1) / sourceModule("A") /
 *   aggregateKey / aggregateVersion / occurredAt / traceId / payload。
 */
@Component
public class ResourceOutboxPublisher implements EventPublisher {

    public static final String TOPIC_ELIGIBILITY_CHANGED = "campus.room.eligibility.changed.v1";
    public static final String TOPIC_HEALTH_NOTICE = "campus.health.notice.v1";
    public static final String TOPIC_LAYOUT_CHANGED = "campus.layout.changed.v1";
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    public ResourceOutboxPublisher(OutboxEventRepository outboxEventRepository, ObjectMapper objectMapper) {
        this.outboxEventRepository = outboxEventRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public void publishRoomEligibilityChanged(String scopeType, String buildingId, String roomId,
                                              String campus, String venueCategory, LocalDate date,
                                              String periodPair, String noticeId, String noticeVersion,
                                              long aggregateVersion, String reason, Instant effectiveAt,
                                              String traceId) {
        String eventId = UUID.randomUUID().toString();
        String safeTraceId = (traceId != null && !traceId.isBlank()) ? traceId : UUID.randomUUID().toString();
        Instant now = (effectiveAt != null) ? effectiveAt : Instant.now();

        String aggregateKey = switch (scopeType) {
            case "ROOM" -> "ROOM:" + roomId;
            case "BUILDING" -> "BUILDING:" + buildingId;
            default -> String.format("scope:%s:%s:%s:%s:%s", campus, buildingId, venueCategory, date, periodPair);
        };

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("scopeKey", aggregateKey);
        payload.put("scopeType", scopeType);
        if (roomId != null) payload.put("roomId", roomId);
        if (buildingId != null) payload.put("buildingId", buildingId);
        if (campus != null) payload.put("campus", campus);
        if (venueCategory != null) payload.put("venueCategory", venueCategory);
        if (date != null) payload.put("date", date.toString());
        if (periodPair != null) payload.put("periodPair", periodPair);
        if (noticeId != null) payload.put("noticeId", noticeId);
        if (noticeVersion != null) payload.put("noticeVersion", noticeVersion);
        payload.put("version", aggregateVersion);
        payload.put("effectiveAt", toIso(now));
        payload.put("reason", reason);

        saveEnvelope(eventId, "room.eligibility.changed", TOPIC_ELIGIBILITY_CHANGED,
                aggregateKey, aggregateVersion, now, safeTraceId, payload);
    }

    @Override
    public void publishHealthNotice(String healthType, String campus, String buildingId,
                                    String venueCategory, LocalDate date, String periodPair,
                                    String scopeReason, String taskId, String noticeId,
                                    Instant occurredAt, Instant recoveredAt, String traceId) {
        String eventId = UUID.randomUUID().toString();
        String safeTraceId = (traceId != null && !traceId.isBlank()) ? traceId : UUID.randomUUID().toString();
        Instant now = (occurredAt != null) ? occurredAt : Instant.now();
        String scopeKey = String.format("scope:%s:%s:%s:%s:%s", campus, buildingId, venueCategory, date, periodPair);

        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("campus", campus);
        scope.put("buildingId", buildingId);
        scope.put("venueCategory", venueCategory);
        scope.put("date", date.toString());
        scope.put("periodPair", periodPair);
        scope.put("reason", scopeReason);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("healthType", healthType);
        payload.put("scopeKey", scopeKey);
        payload.put("scope", scope);
        payload.put("taskId", taskId);
        payload.put("noticeId", noticeId);
        payload.put("occurredAt", toIso(now));
        payload.put("recoveredAt", recoveredAt == null ? null : toIso(recoveredAt));

        saveEnvelope(eventId, "health.notice", TOPIC_HEALTH_NOTICE,
                scopeKey, System.currentTimeMillis(), now, safeTraceId, payload);
    }

    private void saveEnvelope(String eventId, String eventType, String topic,
                              String aggregateKey, long aggregateVersion, Instant occurredAt,
                              String traceId, Map<String, Object> payload) {
        try {
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("eventId", eventId);
            envelope.put("eventType", eventType);
            envelope.put("schemaVersion", 1); // R04 冻结：对外事件信封 schemaVersion 为整数 1
            envelope.put("sourceModule", "A");
            envelope.put("aggregateKey", aggregateKey);
            envelope.put("aggregateVersion", aggregateVersion);
            envelope.put("occurredAt", toIso(occurredAt));
            envelope.put("traceId", traceId);
            envelope.put("payload", payload);

            OutboxEventEntity evt = new OutboxEventEntity();
            evt.setEventId(eventId);
            evt.setEventType(eventType);
            evt.setSchemaVersion("1.0"); // DB 局部保留 "1.0"，外发映射为整数 1（AD §3.4）
            evt.setTopicName(topic);
            evt.setPartitionKey(aggregateKey.length() <= 64 ? aggregateKey : aggregateKey.substring(0, 64));
            evt.setBusinessKey(aggregateKey.length() <= 128 ? aggregateKey : aggregateKey.substring(0, 128));
            evt.setBusinessVersion(aggregateVersion);
            evt.setTraceId(traceId);
            evt.setOccurredAt(occurredAt);
            evt.setPayloadJson(objectMapper.writeValueAsString(envelope));
            outboxEventRepository.save(evt);
        } catch (Exception e) {
            throw new IllegalStateException("写入 Outbox 事件失败: " + eventType, e);
        }
    }

    private String toIso(Instant instant) {
        return instant.atZone(CAMPUS_ZONE).toOffsetDateTime().toString();
    }
}
