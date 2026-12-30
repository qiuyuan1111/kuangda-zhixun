package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 治理效能 Agent 会话记录。
 */
public record AgentSessionRecord(String sessionId, String operatorId, Instant createdAt, Instant updatedAt) {
}
