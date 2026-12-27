package cn.edu.cumt.campus.resource.agent.domain;

/**
 * 模块 A 专属智能体（ResourceCopilot Agent）有限状态机状态定义。
 * 严格体现“感知输入 → 决策规划 → 工具执行 → 风险校验 → 人工确认 → 完成/降级/拒绝”闭环。
 */
public enum AgentSessionState {
    IDLE,
    PERCEIVING,
    PLANNING,
    EXECUTING_TOOL,
    VERIFYING,
    AWAITING_HUMAN_CONFIRM,
    COMPLETED,
    DEGRADED_FALLBACK,
    REJECTED
}
