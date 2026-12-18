package cn.edu.cumt.campus.search.domain.model.agent;

import java.time.OffsetDateTime;

/**
 * IF-C-02 脱敏审计记录（映射 search_audit_log 既有字段；detail 仅含动作与原因码，不含学生原文与个人信息）。
 */
public record AgentAuditRecord(
        String logId,
        String traceId,
        String eventType,
        String logLevel,
        String serviceVersion,
        String anonymousSessionId,
        String action,
        String reason,
        OffsetDateTime occurredAt
) {
}
