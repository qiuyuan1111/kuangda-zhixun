package cn.edu.cumt.campus.resource.agent.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 模块 A 专属智能体领域数据模型（对齐 3NF 会话、轨迹、提案实体结构）。
 */
public final class AgentModels {

    private AgentModels() {
    }

    /** FSM 单次状态迁移记录。 */
    public record AgentStateTransition(
            String fromState,
            String toState,
            String event,
            String timestamp,
            String detail
    ) {
    }

    /** 单步工具或决策执行轨迹记录。 */
    public record AgentStepTrace(
            int stepNo,
            String phase,
            String toolName,
            String inputSummary,
            String outputSummary,
            long durationMs,
            String status
    ) {
    }

    /** 待管理员人工确认的建议提案（HITL 核心载体，Agent 绝不越权自动写库）。 */
    public record AgentActionProposal(
            String proposalId,
            String actionType,
            String title,
            String targetType,
            String targetId,
            String riskLevel,
            double confidence,
            String rationale,
            Map<String, Object> payload,
            String status,
            String decidedBy,
            String decidedAt,
            String decisionNote,
            Map<String, Object> executionResult
    ) {
        public AgentActionProposal withDecision(String newStatus,
                                                String actor,
                                                String timestamp,
                                                String note,
                                                Map<String, Object> execResult) {
            return new AgentActionProposal(
                    proposalId, actionType, title, targetType, targetId, riskLevel, confidence, rationale,
                    payload, newStatus, actor, timestamp, note, execResult
            );
        }
    }

    /** Agent 完整诊断会话快照（持久化至 AgentSessionStorePort）。 */
    public record AgentSessionRecord(
            String sessionId,
            String mode,
            String operatorId,
            String instruction,
            AgentSessionState state,
            String plannerMode,
            String plannerUsed,
            String modelName,
            String promptVersion,
            boolean degraded,
            String degradeReason,
            String riskLevel,
            String diagnosisSummary,
            Map<String, Object> extractedNoticeDraft,
            List<AgentStateTransition> stateTransitions,
            List<AgentStepTrace> stepTraces,
            List<AgentActionProposal> proposals,
            String createdAt,
            String updatedAt,
            long totalDurationMs
    ) {
    }

    /** 触发一次 Agent 会话的输入命令（不含任何需落盘的外部 API Key）。 */
    public record AgentRunCommand(
            String mode,
            String instruction,
            String noticeId,
            LocalDate targetDate,
            String buildingId,
            String periodPair,
            String rawNoticeText,
            String imageBase64,
            String imageMimeType,
            String plannerPreference,
            boolean simulateTimeout,
            String runtimeLlmKey,
            String runtimeLlmBaseUrl,
            String runtimeLlmModel
    ) {
    }

    /** 规划器输出的下一步工具执行计划（受白名单约束）。 */
    public record PlannerPlan(
            String resolvedMode,
            List<String> plannedTools,
            String plannerNotes,
            Map<String, Object> structuredHints
    ) {
    }

    /** 传递给规划器的脱敏上下文。 */
    public record AgentPlanContext(
            String requestedMode,
            String instruction,
            String noticeId,
            LocalDate targetDate,
            String buildingId,
            String periodPair,
            String rawNoticeText,
            String imageBase64,
            String imageMimeType,
            List<String> allowedTools,
            Map<String, Object> perceptionSummary,
            String runtimeLlmKey,
            String runtimeLlmBaseUrl,
            String runtimeLlmModel
    ) {
    }
}
