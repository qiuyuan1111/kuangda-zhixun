package cn.edu.cumt.campus.search.infrastructure.kafka;

import cn.edu.cumt.campus.search.domain.model.TideFrameSample;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 解析并校验 B IF-B-01 事件（campus.seat.state.published.v1，schemaVersion=1）。
 * 非法事件返回 Optional.empty，由消费端记录告警并丢弃，不进入历史统计。
 */
@Component
public class SeatStatePublishedParser {

    public static final String EVENT_TYPE = "seat.state.published";
    public static final int SCHEMA_VERSION = 1;
    private static final Set<String> SEAT_STATES = Set.of(
            "AVAILABLE", "OCCUPIED", "UNKNOWN", "RESERVED_BY_ITEM");

    private final ObjectMapper objectMapper;

    public SeatStatePublishedParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Optional<TideFrameSample> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            String eventId = uuid(root, "eventId");
            String traceId = uuid(root, "traceId");
            JsonNode schemaVersion = root.get("schemaVersion");
            if (eventId == null || traceId == null
                    || !EVENT_TYPE.equals(text(root, "eventType"))
                    || schemaVersion == null || !schemaVersion.isIntegralNumber()
                    || schemaVersion.asInt(-1) != SCHEMA_VERSION
                    || !"B".equals(text(root, "sourceModule"))) {
                return Optional.empty();
            }
            Integer aggregateVersion = positiveInt(root, "aggregateVersion");
            Instant occurredAt = instant(root, "occurredAt");
            String aggregateKey = text(root, "aggregateKey");
            JsonNode payload = root.get("payload");
            if (aggregateVersion == null || occurredAt == null
                    || aggregateKey == null || aggregateKey.isBlank() || aggregateKey.length() > 256
                    || payload == null || !payload.isObject()) {
                return Optional.empty();
            }
            String roomId = text(payload, "roomId");
            String cameraId = text(payload, "cameraId");
            String sessionId = text(payload, "sessionId");
            Integer layoutVersion = positiveInt(payload, "layoutVersion");
            Instant captureTime = instant(payload, "captureTime");
            Instant publishTime = instant(payload, "publishTime");
            String source = text(payload, "source");
            String modelVersion = text(payload, "modelVersion");
            JsonNode seats = payload.get("seats");
            if (roomId == null || roomId.isBlank() || roomId.length() > 64
                    || cameraId == null || cameraId.isBlank() || cameraId.length() > 64
                    || sessionId == null || sessionId.isBlank() || sessionId.length() > 64
                    || layoutVersion == null
                    || captureTime == null || publishTime == null
                    || publishTime.isBefore(captureTime)
                    || !("SIMULATED".equals(source) || "LIVE".equals(source))
                    || modelVersion == null || modelVersion.isBlank() || modelVersion.length() > 64
                    || seats == null || !seats.isArray() || seats.isEmpty()) {
                return Optional.empty();
            }

            Set<String> posIds = new HashSet<>();
            int decidable = 0;
            int unknown = 0;
            int free = 0;
            for (JsonNode seat : seats) {
                if (seat == null || !seat.isObject()) {
                    return Optional.empty();
                }
                String posId = text(seat, "posId");
                String state = text(seat, "state");
                JsonNode validNode = seat.get("valid");
                if (posId == null || posId.isBlank() || posId.length() > 64
                        || state == null || !SEAT_STATES.contains(state)
                        || validNode == null || !validNode.isBoolean()
                        || !posIds.add(posId)) {
                    return Optional.empty();
                }
                boolean valid = validNode.booleanValue();
                if (!valid) {
                    if (!"UNKNOWN".equals(state)) {
                        return Optional.empty();
                    }
                    unknown++;
                } else if ("UNKNOWN".equals(state)) {
                    unknown++;
                } else {
                    decidable++;
                    if ("AVAILABLE".equals(state)) {
                        free++;
                    }
                }
            }
            return Optional.of(new TideFrameSample(
                    eventId, traceId, roomId, cameraId, sessionId,
                    layoutVersion, aggregateVersion, occurredAt, captureTime,
                    decidable, unknown, free));
        } catch (RuntimeException ex) {
            return Optional.empty();
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private static String uuid(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim()).toString();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Integer positiveInt(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 1) {
            return null;
        }
        return value.asInt();
    }

    private static Instant instant(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value.trim()).toInstant();
        } catch (DateTimeParseException ex) {
            try {
                return Instant.parse(value.trim());
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || !value.isTextual() ? null : value.asText();
    }
}