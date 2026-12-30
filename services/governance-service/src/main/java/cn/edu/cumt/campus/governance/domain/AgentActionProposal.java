package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 治理效能 Agent 动作提案（写操作需人工确认后执行）。
 */
public record AgentActionProposal(
        String proposalId,
        String sessionId,
        String operatorId,
        String action,
        String targetRef,
        String paramsJson,
        String reason,
        String riskNote,
        String status,
        Instant expiresAt,
        Instant createdAt,
        Instant decidedAt,
        String decidedBy,
        String resultJson
) {
}
