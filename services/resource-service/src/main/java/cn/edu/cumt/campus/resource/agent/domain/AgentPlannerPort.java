package cn.edu.cumt.campus.resource.agent.domain;

/**
 * 智能体决策规划器端口（Strategy + Adapter 模式）：
 * 支持在“外部 LLM 工具规划适配器”与“本地确定性规则引擎”之间无缝切换与超时降级。
 */
public interface AgentPlannerPort {

    /**
     * 根据脱敏上下文与允许的工具白名单生成有序工具执行计划。
     *
     * @param context 脱敏感知上下文
     * @return 工具调用计划与结构化提示
     * @throws PlannerUnavailableException 模型不可用、超时或返回非法结构时抛出，由编排器平滑降级
     */
    AgentModels.PlannerPlan plan(AgentModels.AgentPlanContext context) throws PlannerUnavailableException;

    /** 返回规划器引擎标识（如 RULES / LLM_OPENAI_COMPAT）。 */
    String engineName();

    /** 规划器不可用/超时/非法输出异常（触发 DEGRADED_FALLBACK）。 */
    class PlannerUnavailableException extends Exception {
        private final String reasonCode;

        public PlannerUnavailableException(String reasonCode, String message) {
            super(message);
            this.reasonCode = reasonCode;
        }

        public PlannerUnavailableException(String reasonCode, String message, Throwable cause) {
            super(message, cause);
            this.reasonCode = reasonCode;
        }

        public String getReasonCode() {
            return reasonCode;
        }
    }
}
