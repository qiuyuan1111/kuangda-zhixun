package cn.edu.cumt.seatmap.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** AsyncAPI V0.2 中 D 消费的四类上游事件。 */
public sealed interface ProjectionEvent permits ProjectionEvent.SeatFrame,
        ProjectionEvent.MonitorInvalid, ProjectionEvent.LayoutChanged, ProjectionEvent.RestrictionChanged {
    UUID eventId();

    String eventType();

    int schemaVersion();

    String sourceModule();

    String aggregateKey();

    long aggregateVersion();

    Instant occurredAt();

    UUID traceId();

    enum SeatState { AVAILABLE, OCCUPIED, UNKNOWN, RESERVED_BY_ITEM }

    enum Source { SIMULATED, REPLAY, LIVE }

    enum InvalidType { PAUSED, STREAM_LOST, INFERENCE_FAILED, STALE }

    record SeatUpdate(String posId, SeatState state, boolean valid) {
        public SeatUpdate {
            text(posId, 64, "posId");
            if (state == null || (!valid && state != SeatState.UNKNOWN)) {
                throw new IllegalArgumentException("无效的座位状态");
            }
        }
    }

    record SeatFrame(UUID eventId, String eventType, int schemaVersion, String sourceModule, String aggregateKey,
                     long aggregateVersion, Instant occurredAt, UUID traceId,
                     String roomId, long layoutVersion, String cameraId, String sessionId,
                     Instant captureTime, Instant publishTime, Source source, String modelVersion,
                     List<SeatUpdate> seats) implements ProjectionEvent {
        public SeatFrame {
            envelope(eventId, eventType, schemaVersion, sourceModule, aggregateKey, aggregateVersion,
                    occurredAt, traceId);
            text(roomId, 64, "roomId");
            text(cameraId, 64, "cameraId");
            text(sessionId, 64, "sessionId");
            text(modelVersion, 64, "modelVersion");
            if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL || captureTime == null || publishTime == null
                    || publishTime.isBefore(captureTime) || source == null || seats == null || seats.isEmpty()) {
                throw new IllegalArgumentException("帧字段无效");
            }
            occurredAt = millis(occurredAt);
            captureTime = millis(captureTime);
            publishTime = millis(publishTime);
            seats = List.copyOf(seats);
            Set<String> ids = new HashSet<>();
            for (SeatUpdate seat : seats) {
                if (!ids.add(seat.posId())) {
                    throw new IllegalArgumentException("帧包含重复位置");
                }
            }
        }
    }

    record MonitorInvalid(UUID eventId, String eventType, int schemaVersion, String sourceModule,
                          String aggregateKey, long aggregateVersion, Instant occurredAt, UUID traceId,
                          String roomId, String cameraId, InvalidType type, Instant lastValidCaptureTime,
                          Instant signalOccurredAt, Instant recoveredAt) implements ProjectionEvent {
        public MonitorInvalid {
            envelope(eventId, eventType, schemaVersion, sourceModule, aggregateKey, aggregateVersion,
                    occurredAt, traceId);
            text(roomId, 64, "roomId");
            text(cameraId, 64, "cameraId");
            if (type == null || signalOccurredAt == null) {
                throw new IllegalArgumentException("失效信号字段无效");
            }
            occurredAt = millis(occurredAt);
            signalOccurredAt = millis(signalOccurredAt);
            if (lastValidCaptureTime != null) {
                lastValidCaptureTime = millis(lastValidCaptureTime);
                if (lastValidCaptureTime.isAfter(signalOccurredAt)) {
                    throw new IllegalArgumentException("最后有效采集时间晚于失效信号");
                }
            }
            if (recoveredAt != null) {
                recoveredAt = millis(recoveredAt);
                if (recoveredAt.isBefore(signalOccurredAt)) {
                    throw new IllegalArgumentException("恢复时间早于失效信号");
                }
            }
        }
    }

    record LayoutChanged(UUID eventId, String eventType, int schemaVersion, String sourceModule,
                         String aggregateKey, long aggregateVersion, Instant occurredAt, UUID traceId,
                         String roomId, long layoutVersion) implements ProjectionEvent {
        public LayoutChanged {
            envelope(eventId, eventType, schemaVersion, sourceModule, aggregateKey, aggregateVersion,
                    occurredAt, traceId);
            text(roomId, 64, "roomId");
            if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL) {
                throw new IllegalArgumentException("布局版本无效");
            }
            occurredAt = millis(occurredAt);
        }
    }

    record RestrictionChanged(UUID eventId, String eventType, int schemaVersion, String sourceModule,
                              String aggregateKey, long aggregateVersion, Instant occurredAt, UUID traceId,
                              String roomId, String posId, long layoutVersion, boolean restricted,
                              String reason, Instant verifiedAt, Instant repairedAt, String ticketNo,
                              long snapshotVersion) implements ProjectionEvent {
        public RestrictionChanged {
            envelope(eventId, eventType, schemaVersion, sourceModule, aggregateKey, aggregateVersion,
                    occurredAt, traceId);
            text(roomId, 64, "roomId");
            text(posId, 64, "posId");
            text(reason, 256, "reason");
            text(ticketNo, 64, "ticketNo");
            if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL || snapshotVersion < 1) {
                throw new IllegalArgumentException("限制事件版本无效");
            }
            if (restricted ? verifiedAt == null : repairedAt == null) {
                throw new IllegalArgumentException("限制事件缺少核验或修复时间");
            }
            occurredAt = millis(occurredAt);
            if (verifiedAt != null) {
                verifiedAt = millis(verifiedAt);
            }
            if (repairedAt != null) {
                repairedAt = millis(repairedAt);
            }
        }
    }

    private static void envelope(UUID eventId, String eventType, int schemaVersion, String sourceModule,
                                 String aggregateKey, long aggregateVersion, Instant occurredAt, UUID traceId) {
        if (eventId == null || traceId == null || occurredAt == null || eventType == null || eventType.isBlank()
                || schemaVersion < 1 || sourceModule == null || sourceModule.isBlank()
                || aggregateKey == null || aggregateKey.isBlank() || aggregateKey.length() > 256
                || aggregateVersion < 1) {
            throw new IllegalArgumentException("事件信封无效");
        }
    }

    private static void text(String value, int max, String name) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > max) {
            throw new IllegalArgumentException(name + " 无效");
        }
    }

    private static Instant millis(Instant value) {
        return value.truncatedTo(ChronoUnit.MILLIS);
    }
}
