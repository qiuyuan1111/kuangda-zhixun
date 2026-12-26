package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 健康异常/恢复信号入参。
 */
public record HealthSignal(
        String sourceModule,
        String healthType,
        String scopeKey,
        String scopeJson,
        String roomId,
        String severity,
        Instant occurredAt,
        Instant lastValidAt,
        Instant recoveredAt,
        String traceId
) {
}
