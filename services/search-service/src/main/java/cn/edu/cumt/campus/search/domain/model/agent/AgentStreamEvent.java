package cn.edu.cumt.campus.search.domain.model.agent;

/**
 * 一次 IF-C-02 流式响应中的单个 SSE 事件（事件名 + 领域载荷，序列化在 API 层完成）。
 */
public record AgentStreamEvent(AgentEventName name, Object payload) {
}
