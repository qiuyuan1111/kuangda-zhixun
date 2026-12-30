package cn.edu.cumt.campus.search.domain.model;

import java.time.Instant;

/**
 * C 消费 B IF-B-01 后解析并校验通过的整帧座位聚合值（已结合 A 资格前的原始帧计数）。
 * 不包含座位级轨迹或任何个人字段。
 */
public record TideFrameSample(
        String eventId,
        String traceId,
        String roomId,
        String cameraId,
        String sessionId,
        int layoutVersion,
        int aggregateVersion,
        Instant occurredAt,
        Instant captureTime,
        int decidableSeats,
        int unknownSeats,
        int recommendableFree
) {
    public TideFrameSample {
        decidableSeats = Math.max(0, decidableSeats);
        unknownSeats = Math.max(0, unknownSeats);
        recommendableFree = Math.max(0, recommendableFree);
    }
}