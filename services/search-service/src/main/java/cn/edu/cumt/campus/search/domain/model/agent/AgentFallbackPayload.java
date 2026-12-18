package cn.edu.cumt.campus.search.domain.model.agent;

public record AgentFallbackPayload(FallbackReason reason, String message, AgentKeep keep) {
}
