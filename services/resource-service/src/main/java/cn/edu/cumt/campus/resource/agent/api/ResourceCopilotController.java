package cn.edu.cumt.campus.resource.agent.api;

import cn.edu.cumt.campus.resource.agent.application.ResourceCopilotOrchestrator;
import cn.edu.cumt.campus.resource.agent.domain.AgentModels;
import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * 模块 A 专属管理端智能体接口（ResourceCopilot Agent，仅 RESOURCE_ADMIN 可访问）。
 */
@RestController
@RequestMapping("/api/v1/resource/copilot")
public class ResourceCopilotController {

    private final ResourceCopilotOrchestrator orchestrator;

    public ResourceCopilotController(ResourceCopilotOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public record RunSessionRequest(
            String mode,
            String instruction,
            String noticeId,
            String targetDate,
            String buildingId,
            String periodPair,
            String rawNoticeText,
            String imageBase64,
            String imageMimeType,
            String plannerPreference,
            Boolean simulateTimeout
    ) {
    }

    public record ConfirmProposalRequest(
            String note,
            Map<String, Object> overrides
    ) {
    }

    public record RejectProposalRequest(
            String reason
    ) {
    }

    /** 查询智能体能力、状态机状态、白名单工具与运行配置（不含任何密钥）。 */
    @GetMapping("/capabilities")
    public ApiResponse<Map<String, Object>> capabilities() {
        AuthContext.Principal p = AuthContext.get();
        return ApiResponse.ok(p.traceId(), orchestrator.getCapabilities());
    }

    /** 触发一次智能体感知-规划-工具执行-校验闭环（只读诊断，不自动写库）。 */
    @PostMapping("/sessions")
    public ApiResponse<AgentModels.AgentSessionRecord> runSession(
            @RequestBody(required = false) RunSessionRequest body,
            @RequestHeader(value = "X-Agent-Llm-Key", required = false) String runtimeLlmKey,
            @RequestHeader(value = "X-Agent-Llm-Base-Url", required = false) String runtimeLlmBaseUrl,
            @RequestHeader(value = "X-Agent-Llm-Model", required = false) String runtimeLlmModel) {
        AuthContext.Principal p = AuthContext.get();
        RunSessionRequest req = body != null ? body : new RunSessionRequest(
                "AUTO", null, null, null, null, null, null, null, null, "AUTO", false);
        LocalDate parsedDate = parseOptionalDate(req.targetDate());
        AgentModels.AgentRunCommand cmd = new AgentModels.AgentRunCommand(
                req.mode(),
                req.instruction(),
                req.noticeId(),
                parsedDate,
                req.buildingId(),
                req.periodPair(),
                req.rawNoticeText(),
                req.imageBase64(),
                req.imageMimeType(),
                req.plannerPreference(),
                Boolean.TRUE.equals(req.simulateTimeout()),
                runtimeLlmKey,
                runtimeLlmBaseUrl,
                runtimeLlmModel
        );
        return ApiResponse.ok(p.traceId(), orchestrator.runSession(cmd));
    }

    /** 查询最近智能体会话记录。 */
    @GetMapping("/sessions")
    public ApiResponse<Map<String, Object>> listSessions(
            @RequestParam(value = "limit", defaultValue = "20") int limit) {
        AuthContext.Principal p = AuthContext.get();
        List<AgentModels.AgentSessionRecord> items = orchestrator.listSessions(limit);
        return ApiResponse.ok(p.traceId(), Map.of("items", items, "total", items.size()));
    }

    /** 查询单个会话详情、FSM 迁移轨迹、工具日志与建议提案。 */
    @GetMapping("/sessions/{sessionId}")
    public ApiResponse<AgentModels.AgentSessionRecord> getSession(@PathVariable("sessionId") String sessionId) {
        AuthContext.Principal p = AuthContext.get();
        return ApiResponse.ok(p.traceId(), orchestrator.getSession(sessionId));
    }

    /** 人工确认并执行指定建议提案（强制 Idempotency-Key）。 */
    @PostMapping("/sessions/{sessionId}/proposals/{proposalId}/confirm")
    public ApiResponse<AgentModels.AgentSessionRecord> confirmProposal(
            @PathVariable("sessionId") String sessionId,
            @PathVariable("proposalId") String proposalId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) ConfirmProposalRequest body) {
        AuthContext.Principal p = AuthContext.get();
        String note = body != null ? body.note() : null;
        Map<String, Object> overrides = body != null ? body.overrides() : null;
        return ApiResponse.ok(p.traceId(),
                orchestrator.confirmProposal(sessionId, proposalId, idempotencyKey, note, overrides));
    }

    /** 人工拒绝采纳指定建议提案（零业务写库）。 */
    @PostMapping("/sessions/{sessionId}/proposals/{proposalId}/reject")
    public ApiResponse<AgentModels.AgentSessionRecord> rejectProposal(
            @PathVariable("sessionId") String sessionId,
            @PathVariable("proposalId") String proposalId,
            @RequestBody(required = false) RejectProposalRequest body) {
        AuthContext.Principal p = AuthContext.get();
        String reason = body != null ? body.reason() : null;
        return ApiResponse.ok(p.traceId(), orchestrator.rejectProposal(sessionId, proposalId, reason));
    }

    private static LocalDate parseOptionalDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "targetDate 日期格式非法（应为 YYYY-MM-DD）");
        }
    }
}
