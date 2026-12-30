package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 治理效能 Agent 会话消息记录。
 */
public record AgentMessageRecord(
        long messageId,
        String sessionId,
        String role,
        String content,
        String intent,
        boolean degraded,
        Instant createdAt
) {
}
