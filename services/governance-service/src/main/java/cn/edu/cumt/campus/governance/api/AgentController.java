package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.agent.AgentMessageResult;
import cn.edu.cumt.campus.governance.application.agent.AgentOrchestrator;
import cn.edu.cumt.campus.governance.application.agent.AgentProposalService;
import cn.edu.cumt.campus.governance.domain.AgentActionProposal;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 治理效能 Agent（GEA）会话、消息、动作提案与工具接口（E-API-22~27 草案）。
 */
@RestController
@RequestMapping("/api/v1/governance/agent")
public class AgentController {

    private final AgentOrchestrator orchestrator;
    private final AgentProposalService proposalService;

    /**
     * 创建 {@link AgentController} 实例并注入所需依赖。
     *
     * @param orchestrator     Agent 编排器
     * @param proposalService  提案服务
     */
    public AgentController(AgentOrchestrator orchestrator, AgentProposalService proposalService) {
        this.orchestrator = orchestrator;
        this.proposalService = proposalService;
    }

    /**
     * 创建会话请求体。
     *
     * @param message 预留字段（未使用）
     */
    public record SessionRequest(String message) {
    }

    /**
     * 发送消息请求体。
     *
     * @param message 管理员消息
     */
    public record MessageRequest(String message) {
    }

    /**
     * 创建 Agent 会话（E-API-22 草案）。
     *
     * @param authorization Authorization 请求头
     * @param servletRequest 当前 HTTP 请求
     * @return 会话编号
     */
    @PostMapping(path = "/sessions", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Map<String, String>>> createSession(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        String sessionId = orchestrator.createSession(authorization, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, Map.of("sessionId", sessionId)));
    }

    /**
     * 发送消息并获取回复、工具调用与动作提案（E-API-23 草案）。
     *
     * @param authorization  Authorization 请求头
     * @param sessionId      会话编号
     * @param request        消息请求体
     * @param servletRequest 当前 HTTP 请求
     * @return 处理结果
     */
    @PostMapping(path = "/sessions/{sessionId}/messages", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AgentMessageResult>> sendMessage(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("sessionId") String sessionId,
            @RequestBody(required = false) MessageRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        AgentMessageResult result = orchestrator.sendMessage(authorization, sessionId, request.message(), traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }

    /**
     * 查询会话消息、工具调用与提案（E-API-24 草案）。
     *
     * @param authorization Authorization 请求头
     * @param sessionId     会话编号
     * @param servletRequest 当前 HTTP 请求
     * @return 会话详情
     */
    @GetMapping(path = "/sessions/{sessionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Map<String, Object>>> getSession(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("sessionId") String sessionId,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, orchestrator.getSession(authorization, sessionId)));
    }

    /**
     * 确认动作提案并执行（E-API-25 草案）。
     *
     * @param authorization Authorization 请求头
     * @param proposalId    提案编号
     * @param servletRequest 当前 HTTP 请求
     * @return 更新后的提案
     */
    @PostMapping(path = "/proposals/{proposalId}/confirm", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AgentActionProposal>> confirm(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("proposalId") String proposalId,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        AgentActionProposal proposal = proposalService.confirm(authorization, proposalId, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, proposal));
    }

    /**
     * 否决动作提案（E-API-26 草案）。
     *
     * @param authorization Authorization 请求头
     * @param proposalId    提案编号
     * @param servletRequest 当前 HTTP 请求
     * @return 更新后的提案
     */
    @PostMapping(path = "/proposals/{proposalId}/reject", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AgentActionProposal>> reject(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("proposalId") String proposalId,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        AgentActionProposal proposal = proposalService.reject(authorization, proposalId, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, proposal));
    }

    /**
     * 列出可用只读工具（E-API-27 草案）。
     *
     * @param authorization Authorization 请求头
     * @param servletRequest 当前 HTTP 请求
     * @return 工具清单
     */
    @GetMapping(path = "/tools", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> tools(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, orchestrator.listTools(authorization)));
    }
}
