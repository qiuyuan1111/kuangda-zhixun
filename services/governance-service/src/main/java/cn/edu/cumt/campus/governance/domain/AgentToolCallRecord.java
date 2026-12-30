package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 治理效能 Agent 工具调用审计记录。
 */
public record AgentToolCallRecord(
        long callId,
        String sessionId,
        String toolName,
        String paramsJson,
        String resultSummary,
        String status,
        long durationMs,
        Instant createdAt
) {
}
