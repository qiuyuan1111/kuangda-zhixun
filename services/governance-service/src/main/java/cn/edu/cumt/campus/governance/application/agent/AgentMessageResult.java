package cn.edu.cumt.campus.governance.application.agent;

import cn.edu.cumt.campus.governance.domain.AgentActionProposal;

import java.util.List;
import java.util.Map;

/**
 * 治理效能 Agent 消息处理结果。
 */
public record AgentMessageResult(
        String sessionId,
        String intent,
        String reply,
        boolean degraded,
        List<Map<String, Object>> toolCalls,
        AgentActionProposal proposal
) {
}
