package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record HealthEvent(
        String eventId,
        String sourceModule,
        String healthType,
        String scopeKey,
        String scopeJson,
        String roomId,
        String severity,
        String status,
        Instant occurredAt,
        Instant detectedAt,
        Instant lastValidAt,
        Instant recoveredAt,
        String traceId,
        long version
) {

    public HealthEvent merged(
            String newScopeJson,
            String newRoomId,
            String newSeverity,
            Instant newLastValidAt,
            Instant now
    ) {
        Instant effectiveLastValid = lastValidAt;
        if (newLastValidAt != null && (effectiveLastValid == null || newLastValidAt.isAfter(effectiveLastValid))) {
            effectiveLastValid = newLastValidAt;
        }
        return new HealthEvent(eventId, sourceModule, healthType, scopeKey,
                newScopeJson != null ? newScopeJson : scopeJson,
                newRoomId != null ? newRoomId : roomId,
                newSeverity != null ? newSeverity : severity,
                status, occurredAt, detectedAt, effectiveLastValid, recoveredAt, traceId, version + 1);
    }

    public HealthEvent recovered(Instant newRecoveredAt, Instant newLastValidAt) {
        Instant effectiveLastValid = lastValidAt;
        if (newLastValidAt != null && (effectiveLastValid == null || newLastValidAt.isAfter(effectiveLastValid))) {
            effectiveLastValid = newLastValidAt;
        }
        return new HealthEvent(eventId, sourceModule, healthType, scopeKey, scopeJson, roomId, severity,
                "RECOVERED", occurredAt, detectedAt, effectiveLastValid, newRecoveredAt, traceId, version + 1);
    }
}
