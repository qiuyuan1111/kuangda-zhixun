package cn.edu.cumt.campus.search.application;

/**
 * IF-C-02 请求入参（已由控制器完成参数形状校验）。
 */
public record AgentChatCommand(String message, String anonymousSessionId, String idempotencyKey) {
}
