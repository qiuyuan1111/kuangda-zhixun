package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.domain.InvalidProjectionEventException;
import cn.edu.cumt.seatmap.domain.ProjectionEvent;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.InvalidType;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.MonitorInvalid;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.RestrictionChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

import static com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS;

/** 按 V0.2 AsyncAPI 严格解析事件；未知字段、越界和非法日期均拒绝。 */
public final class EventJsonParser {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final Set<String> ENVELOPE = Set.of("eventId", "eventType", "schemaVersion", "sourceModule",
            "aggregateKey", "aggregateVersion", "occurredAt", "traceId", "payload");
    private static final Set<String> FRAME = Set.of("roomId", "layoutVersion", "cameraId", "sessionId",
            "captureTime", "publishTime", "source", "modelVersion", "seats");
    private static final Set<String> INVALID = Set.of("roomId", "cameraId", "type", "lastValidCaptureTime",
            "occurredAt", "recoveredAt");
    private static final Set<String> LAYOUT = Set.of("roomId", "layoutVersion");
    private static final Set<String> RESTRICTION = Set.of("roomId", "posId", "layoutVersion", "restricted", "reason",
            "verifiedAt", "repairedAt", "ticketNo", "snapshotVersion");
    private static final Set<String> RESTRICTION_REQUIRED = Set.of("roomId", "posId", "layoutVersion", "restricted",
            "reason", "ticketNo", "snapshotVersion");

    private static JsonNode envelope(String message) {
        if (message == null || message.isBlank()) {
            throw new InvalidProjectionEventException("事件为空");
        }
        final JsonNode root;
        try {
            root = JSON.readTree(message);
        } catch (Exception malformed) {
            throw new InvalidProjectionEventException("事件 JSON 无法解析");
        }
        if (root == null || !root.isObject() || !ENVELOPE.equals(fieldNames(root))) {
            throw new InvalidProjectionEventException("事件信封字段无效");
        }
        return root;
    }

    private static final Set<String> ELIGIBILITY = Set.of("scopeKey", "scopeType", "buildingId", "roomId",
            "date", "slot", "scope", "version", "effectiveAt", "reason", "ruleVersion");

    /** 资格失效通知不携带座位观测，不进入投影事件存储。 */
    public record EligibilityChange(UUID eventId, String type, String room, String building,
                                    java.time.LocalDate day, String slot) {}

    public EligibilityChange eligibilityChange(String key, String message) {
        var root = envelope(message);
        UUID id = uuid(root.get("eventId"));
        uuid(root.get("traceId"));
        instant(root.get("occurredAt"));
        requireInt(root.get("schemaVersion"), 1, 1);
        require("room.eligibility.changed".equals(text(root.get("eventType"), 64, "eventType"))
                && "A".equals(text(root.get("sourceModule"), 1, "sourceModule")), "资格通知类型或来源无效");
        var data = root.get("payload");
        require(data.isObject() && ELIGIBILITY.containsAll(fieldNames(data)), "资格通知字段无效");
        String scopeKey = text(data.get("scopeKey"), 256, "scopeKey");
        require(scopeKey.equals(key) && scopeKey.equals(text(root.get("aggregateKey"), 256, "aggregateKey")),
                "资格通知分区键不匹配");
        require(positiveLong(data.get("version")) == positiveLong(root.get("aggregateVersion")), "资格通知版本不匹配");
        instant(data.get("effectiveAt"));
        text(data.get("reason"), 256, "reason");
        String type = text(data.get("scopeType"), 16, "scopeType");
        String room = optional(data, "roomId", 64);
        String building = optional(data, "buildingId", 64);
        String slot = optional(data, "slot", 64);
        String scope = optional(data, "scope", 256);
        String rule = optional(data, "ruleVersion", 24);
        java.time.LocalDate day = null;
        if (data.has("date")) {
            try {
                day = java.time.LocalDate.parse(text(data.get("date"), 10, "date"));
            } catch (DateTimeParseException invalid) {
                throw new InvalidProjectionEventException("资格日期无效");
            }
        }
        boolean valid = switch (type) {
            case "ROOM" -> room != null;
            case "BUILDING" -> building != null;
            case "NOTICE", "SOURCE" -> day != null && slot != null && scope != null;
            case "RULE" -> rule != null;
            default -> false;
        };
        require(valid, "资格变更缺少必要的范围字段");
        return new EligibilityChange(id, type, room, building, day, slot);
    }

    private static String optional(JsonNode data, String name, int max) {
        return data.has(name) ? text(data.get(name), max, name) : null;
    }

    public ProjectionEvent parse(String message) {
        JsonNode root = envelope(message);
        UUID eventId = uuid(root.get("eventId"));
        String eventType = text(root.get("eventType"), 64, "eventType");
        requireInt(root.get("schemaVersion"), 1, 1);
        String sourceModule = text(root.get("sourceModule"), 64, "sourceModule");
        String aggregateKey = text(root.get("aggregateKey"), 256, "aggregateKey");
        long aggregateVersion = positiveLong(root.get("aggregateVersion"));
        Instant occurredAt = instant(root.get("occurredAt"));
        UUID traceId = uuid(root.get("traceId"));
        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            throw new InvalidProjectionEventException("事件载荷无效");
        }
        try {
            return switch (eventType) {
                case "seat.state.published" -> seatFrame(eventId, eventType, sourceModule, aggregateKey,
                        aggregateVersion, occurredAt, traceId, payload);
                case "monitor.invalid" -> monitorInvalid(eventId, eventType, sourceModule, aggregateKey,
                        aggregateVersion, occurredAt, traceId, payload);
                case "layout.changed" -> layoutChanged(eventId, eventType, sourceModule, aggregateKey,
                        aggregateVersion, occurredAt, traceId, payload);
                case "restriction.changed" -> restrictionChanged(eventId, eventType, sourceModule, aggregateKey,
                        aggregateVersion, occurredAt, traceId, payload);
                default -> throw new InvalidProjectionEventException("未订阅的事件类型");
            };
        } catch (InvalidProjectionEventException rejected) {
            throw rejected;
        } catch (RuntimeException invalid) {
            throw new InvalidProjectionEventException("事件不符合冻结契约");
        }
    }

    private static SeatFrame seatFrame(UUID eventId, String eventType, String sourceModule, String aggregateKey,
                                      long aggregateVersion, Instant occurredAt, UUID traceId, JsonNode payload) {
        require("B".equals(sourceModule), "seat.state.published 来源无效");
        if (!FRAME.equals(fieldNames(payload))) {
            throw new InvalidProjectionEventException("帧载荷字段无效");
        }
        String roomId = text(payload.get("roomId"), 64, "roomId");
        long layoutVersion = positiveLong(payload.get("layoutVersion"));
        String cameraId = text(payload.get("cameraId"), 64, "cameraId");
        String sessionId = text(payload.get("sessionId"), 64, "sessionId");
        Instant captureTime = instant(payload.get("captureTime"));
        Instant publishTime = instant(payload.get("publishTime"));
        require(!publishTime.isBefore(captureTime), "帧发布时间早于采集时间");
        Source source = enumValue(Source.class, payload.get("source"), "source");
        String modelVersion = text(payload.get("modelVersion"), 64, "modelVersion");
        JsonNode seats = payload.get("seats");
        if (seats == null || !seats.isArray() || seats.isEmpty()) {
            throw new InvalidProjectionEventException("帧座位列表无效");
        }
        var updates = new ArrayList<SeatUpdate>(seats.size());
        for (JsonNode seat : seats) {
            if (!seat.isObject() || !Set.of("posId", "state", "valid").equals(fieldNames(seat))) {
                throw new InvalidProjectionEventException("帧座位字段无效");
            }
            String posId = text(seat.get("posId"), 64, "posId");
            SeatState state = enumValue(SeatState.class, seat.get("state"), "state");
            if (!seat.get("valid").isBoolean()) {
                throw new InvalidProjectionEventException("座位有效位无效");
            }
            boolean valid = seat.get("valid").booleanValue();
            if (!valid && state != SeatState.UNKNOWN) {
                throw new InvalidProjectionEventException("无效帧只能是 UNKNOWN");
            }
            updates.add(new SeatUpdate(posId, state, valid));
        }
        return new SeatFrame(eventId, eventType, 1, sourceModule, aggregateKey, aggregateVersion, occurredAt,
                traceId, roomId, layoutVersion, cameraId, sessionId, captureTime, publishTime, source,
                modelVersion, updates);
    }

    private static MonitorInvalid monitorInvalid(UUID eventId, String eventType, String sourceModule,
                                                 String aggregateKey, long aggregateVersion, Instant occurredAt,
                                                 UUID traceId, JsonNode payload) {
        require("B".equals(sourceModule), "monitor.invalid 来源无效");
        if (!INVALID.containsAll(fieldNames(payload)) || !fieldNames(payload).containsAll(
                Set.of("roomId", "cameraId", "type", "lastValidCaptureTime", "occurredAt"))) {
            throw new InvalidProjectionEventException("失效载荷字段无效");
        }
        String roomId = text(payload.get("roomId"), 64, "roomId");
        String cameraId = text(payload.get("cameraId"), 64, "cameraId");
        InvalidType type = enumValue(InvalidType.class, payload.get("type"), "type");
        JsonNode lastValid = payload.get("lastValidCaptureTime");
        if (lastValid == null || !(lastValid.isNull() || lastValid.isTextual())) {
            throw new InvalidProjectionEventException("最后有效采集时间无效");
        }
        Instant lastValidCaptureTime = lastValid.isNull() ? null : instant(lastValid);
        Instant signalOccurredAt = instant(payload.get("occurredAt"));
        require(lastValidCaptureTime == null || !lastValidCaptureTime.isAfter(signalOccurredAt),
                "最后有效采集时间晚于失效信号");
        Instant recoveredAt = null;
        if (payload.has("recoveredAt")) {
            recoveredAt = instant(payload.get("recoveredAt"));
            require(!recoveredAt.isBefore(signalOccurredAt), "恢复时间早于失效信号");
        }
        return new MonitorInvalid(eventId, eventType, 1, sourceModule, aggregateKey, aggregateVersion, occurredAt,
                traceId, roomId, cameraId, type, lastValidCaptureTime, signalOccurredAt, recoveredAt);
    }

    private static LayoutChanged layoutChanged(UUID eventId, String eventType, String sourceModule,
                                              String aggregateKey, long aggregateVersion, Instant occurredAt,
                                              UUID traceId, JsonNode payload) {
        require("A".equals(sourceModule), "layout.changed 来源无效");
        if (!LAYOUT.equals(fieldNames(payload))) {
            throw new InvalidProjectionEventException("布局事件字段无效");
        }
        return new LayoutChanged(eventId, eventType, 1, sourceModule, aggregateKey, aggregateVersion, occurredAt,
                traceId, text(payload.get("roomId"), 64, "roomId"), positiveLong(payload.get("layoutVersion")));
    }

    private static RestrictionChanged restrictionChanged(UUID eventId, String eventType, String sourceModule,
                                                         String aggregateKey, long aggregateVersion,
                                                         Instant occurredAt, UUID traceId, JsonNode payload) {
        require("E".equals(sourceModule), "restriction.changed 来源无效");
        Set<String> fields = fieldNames(payload);
        if (!RESTRICTION.containsAll(fields) || !fields.containsAll(RESTRICTION_REQUIRED)) {
            throw new InvalidProjectionEventException("限制事件字段无效");
        }
        String roomId = text(payload.get("roomId"), 64, "roomId");
        String posId = text(payload.get("posId"), 64, "posId");
        long layoutVersion = positiveLong(payload.get("layoutVersion"));
        if (layoutVersion > 0xffff_ffffL) {
            throw new InvalidProjectionEventException("布局版本无效");
        }
        JsonNode flag = payload.get("restricted");
        if (flag == null || !flag.isBoolean()) {
            throw new InvalidProjectionEventException("限制标志无效");
        }
        boolean restricted = flag.booleanValue();
        String reason = text(payload.get("reason"), 256, "reason");
        require(!restricted || payload.has("verifiedAt"), "受限事件缺少核验时间");
        require(restricted || payload.has("repairedAt"), "解除事件缺少修复时间");
        Instant verifiedAt = payload.has("verifiedAt") ? instant(payload.get("verifiedAt")) : null;
        Instant repairedAt = payload.has("repairedAt") ? instant(payload.get("repairedAt")) : null;
        String ticketNo = text(payload.get("ticketNo"), 64, "ticketNo");
        long snapshotVersion = positiveLong(payload.get("snapshotVersion"));
        return new RestrictionChanged(eventId, eventType, 1, sourceModule, aggregateKey, aggregateVersion, occurredAt,
                traceId, roomId, posId, layoutVersion, restricted, reason, verifiedAt, repairedAt, ticketNo,
                snapshotVersion);
    }

    private static Set<String> fieldNames(JsonNode object) {
        var names = new java.util.HashSet<String>();
        object.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static UUID uuid(JsonNode node) {
        if (node == null || !node.isTextual()) {
            throw new InvalidProjectionEventException("事件 UUID 无效");
        }
        try {
            UUID id = UUID.fromString(node.textValue());
            if (!id.toString().equalsIgnoreCase(node.textValue())) {
                throw new InvalidProjectionEventException("事件 UUID 无效");
            }
            return id;
        } catch (IllegalArgumentException invalid) {
            throw new InvalidProjectionEventException("事件 UUID 无效");
        }
    }

    private static String text(JsonNode node, int max, String name) {
        if (node == null || !node.isTextual() || node.textValue().isBlank()
                || node.textValue().codePointCount(0, node.textValue().length()) > max) {
            throw new InvalidProjectionEventException(name + " 无效");
        }
        return node.textValue();
    }

    private static long positiveLong(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToLong()
                || node.longValue() < 1) {
            throw new InvalidProjectionEventException("数值字段无效");
        }
        return node.longValue();
    }

    private static void requireInt(JsonNode node, long min, long max) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToLong()
                || node.longValue() < min || node.longValue() > max) {
            throw new InvalidProjectionEventException("版本字段无效");
        }
    }

    private static Instant instant(JsonNode node) {
        if (node == null || !node.isTextual()) {
            throw new InvalidProjectionEventException("时间字段无效");
        }
        try {
            return OffsetDateTime.parse(node.textValue()).toInstant();
        } catch (DateTimeParseException invalid) {
            throw new InvalidProjectionEventException("时间字段无效");
        }
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, JsonNode node, String name) {
        if (node == null || !node.isTextual()) {
            throw new InvalidProjectionEventException(name + " 无效");
        }
        try {
            return Enum.valueOf(type, node.textValue());
        } catch (IllegalArgumentException invalid) {
            throw new InvalidProjectionEventException(name + " 无效");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new InvalidProjectionEventException(message);
        }
    }
}
