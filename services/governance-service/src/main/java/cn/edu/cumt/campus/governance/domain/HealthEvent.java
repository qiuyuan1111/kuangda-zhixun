package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 健康事件领域记录，封装去重合并与恢复状态迁移。
 */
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

    /**
     * 返回合并最新信号后版本递增的事件副本（仅补齐非空字段）。
     *
     * @param newScopeJson 新的作用域 JSON
     * @param newRoomId 新的教室标识
     * @param newSeverity 新的严重度
     * @param newLastValidAt 新的最后有效时间
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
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

    /**
     * 返回置为 RECOVERED 状态并版本递增的事件副本。
     *
     * @param newRecoveredAt 恢复时间
     * @param newLastValidAt 新的最后有效时间
     * @return 处理结果或查询结果
     */
    public HealthEvent recovered(Instant newRecoveredAt, Instant newLastValidAt) {
        Instant effectiveLastValid = lastValidAt;
        if (newLastValidAt != null && (effectiveLastValid == null || newLastValidAt.isAfter(effectiveLastValid))) {
            effectiveLastValid = newLastValidAt;
        }
        return new HealthEvent(eventId, sourceModule, healthType, scopeKey, scopeJson, roomId, severity,
                HealthEventStatus.RECOVERED.name(), occurredAt, detectedAt,
                effectiveLastValid, newRecoveredAt, traceId, version + 1);
    }
}
