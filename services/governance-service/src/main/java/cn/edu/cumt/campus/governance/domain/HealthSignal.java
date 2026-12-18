package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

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
