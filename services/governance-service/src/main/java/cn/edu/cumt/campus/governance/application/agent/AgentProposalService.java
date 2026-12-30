package cn.edu.cumt.campus.governance.application.agent;

import cn.edu.cumt.campus.governance.application.RelationService;
import cn.edu.cumt.campus.governance.application.ReportService;
import cn.edu.cumt.campus.governance.application.TicketWorkflowService;
import cn.edu.cumt.campus.governance.domain.AgentActionProposal;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.infrastructure.agent.JdbcAgentRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * 治理效能 Agent 动作提案的人工确认与执行服务。
 */
@Service
public class AgentProposalService {

    /** 提案状态常量。 */
    public static final String STATUS_PENDING = "PENDING";
    /** 执行认领中状态。 */
    public static final String STATUS_EXECUTING = "EXECUTING";
    /** 已拒绝状态。 */
    public static final String STATUS_REJECTED = "REJECTED";
    /** 已执行状态。 */
    public static final String STATUS_EXECUTED = "EXECUTED";
    /** 已过期状态。 */
    public static final String STATUS_EXPIRED = "EXPIRED";
    /** 执行失败状态。 */
    public static final String STATUS_FAILED = "FAILED";

    private static final Logger log = LoggerFactory.getLogger(AgentProposalService.class);
    private static final Duration EXECUTION_CLAIM_TIMEOUT = Duration.ofSeconds(30);

    private final JdbcAgentRepository repository;
    private final StudentAuthenticator authenticator;
    private final TicketWorkflowService ticketWorkflowService;
    private final RelationService relationService;
    private final ReportService reportService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * 创建 {@link AgentProposalService} 实例并注入所需依赖。
     *
     * @param repository             Agent 仓储
     * @param authenticator          认证器
     * @param ticketWorkflowService  工单流程服务
     * @param relationService        关联服务
     * @param reportService          报告服务
     * @param objectMapper           JSON 序列化器
     * @param clock                  时钟
     */
    public AgentProposalService(JdbcAgentRepository repository, StudentAuthenticator authenticator,
                                TicketWorkflowService ticketWorkflowService, RelationService relationService,
                                ReportService reportService, ObjectMapper objectMapper, Clock clock) {
        this.repository = repository;
        this.authenticator = authenticator;
        this.ticketWorkflowService = ticketWorkflowService;
        this.relationService = relationService;
        this.reportService = reportService;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 管理员确认动作提案并调用既有 E 写接口执行。
     *
     * @param authorization Authorization 请求头
     * @param proposalId    提案编号
     * @param traceId       追踪标识
     * @return 更新后的提案
     * @throws ApiException 鉴权、状态或业务校验失败时抛出
     */
    public AgentActionProposal confirm(String authorization, String proposalId, String traceId) {
        StudentPrincipal admin = requireAdmin(authorization);
        AgentActionProposal proposal = loadOwnedProposal(proposalId, admin);
        Instant now = clock.instant();
        ensureExecutableAndFresh(proposal, now);
        JsonNode params = parseParams(proposal.paramsJson());
        Instant staleBefore = now.minus(EXECUTION_CLAIM_TIMEOUT);
        if (!repository.claimProposalForExecution(proposalId, admin.userId(), now, staleBefore)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        Object result;
        try {
            result = execute(proposal.action(), authorization, params, proposalId, traceId);
        } catch (ApiException exception) {
            Instant failedAt = clock.instant();
            String errorJson = toJson(Map.of(
                    "code", exception.errorCode().code(), "message", exception.errorCode().message()));
            repository.completeProposalExecution(proposalId, STATUS_FAILED, failedAt, admin.userId(), errorJson);
            repository.insertAudit(proposal.sessionId(), admin.userId(), "PROPOSAL_FAILED",
                    toJson(Map.of("proposalId", proposalId, "code", exception.errorCode().code())),
                    traceId, failedAt);
            log.warn("event=agent_proposal_failed proposalId={} action={} code={} traceId={}",
                    proposalId, proposal.action(), exception.errorCode().code(), traceId);
            throw exception;
        }
        String resultJson = toJson(result);
        Instant doneAt = clock.instant();
        int completed = repository.completeProposalExecution(
                proposalId, STATUS_EXECUTED, doneAt, admin.userId(), resultJson);
        if (completed != 1) {
            AgentActionProposal latest = repository.findProposal(proposalId).orElse(proposal);
            if (!STATUS_EXECUTED.equals(latest.status())) {
                throw new ApiException(ErrorCode.CONFLICT);
            }
            return latest;
        }
        repository.insertAudit(proposal.sessionId(), admin.userId(), "PROPOSAL_EXECUTED",
                toJson(Map.of("proposalId", proposalId, "action", proposal.action())), traceId, doneAt);
        return repository.findProposal(proposalId).orElse(proposal);
    }

    /**
     * 管理员否决动作提案。
     *
     * @param authorization Authorization 请求头
     * @param proposalId    提案编号
     * @param traceId       追踪标识
     * @return 更新后的提案
     * @throws ApiException 鉴权、状态或业务校验失败时抛出
     */
    public AgentActionProposal reject(String authorization, String proposalId, String traceId) {
        StudentPrincipal admin = requireAdmin(authorization);
        AgentActionProposal proposal = loadOwnedProposal(proposalId, admin);
        Instant now = clock.instant();
        ensurePendingAndFresh(proposal, now);
        int updated = repository.updatePendingProposalStatus(
                proposalId, STATUS_REJECTED, now, admin.userId(), null);
        if (updated != 1) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        repository.insertAudit(proposal.sessionId(), admin.userId(), "PROPOSAL_REJECTED",
                toJson(Map.of("proposalId", proposalId, "action", proposal.action())), traceId, now);
        return repository.findProposal(proposalId).orElse(proposal);
    }

    /**
     * 校验管理员身份并返回主体。
     *
     * @param authorization Authorization 请求头
     * @return 管理员主体
     */
    public StudentPrincipal requireAdmin(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!GovernanceConstants.ROLE_GOVERNANCE_ADMIN.equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private AgentActionProposal loadOwnedProposal(String proposalId, StudentPrincipal admin) {
        if (proposalId == null || proposalId.isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        AgentActionProposal proposal = repository.findProposal(proposalId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!admin.userId().equals(proposal.operatorId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return proposal;
    }

    private void ensureExecutableAndFresh(AgentActionProposal proposal, Instant now) {
        String status = proposal.status();
        if (!STATUS_PENDING.equals(status) && !STATUS_EXECUTING.equals(status)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (proposal.expiresAt() != null && !proposal.expiresAt().isAfter(now)) {
            repository.updatePendingProposalStatus(
                    proposal.proposalId(), STATUS_EXPIRED, now, proposal.operatorId(), null);
            throw new ApiException(ErrorCode.CONFLICT);
        }
    }

    private void ensurePendingAndFresh(AgentActionProposal proposal, Instant now) {
        if (!STATUS_PENDING.equals(proposal.status())) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (proposal.expiresAt() != null && !proposal.expiresAt().isAfter(now)) {
            repository.updatePendingProposalStatus(
                    proposal.proposalId(), STATUS_EXPIRED, now, proposal.operatorId(), null);
            throw new ApiException(ErrorCode.CONFLICT);
        }
    }

    private Object execute(String action, String authorization, JsonNode params, String proposalId, String traceId) {
        String idem = "agent-" + proposalId;
        return switch (action) {
            case "ACCEPT" -> ticketWorkflowService.accept(
                    authorization, idem, requireText(params, "ticketNo"), requireLong(params, "version"), traceId);
            case "VERIFY" -> ticketWorkflowService.verify(
                    authorization, idem, requireText(params, "ticketNo"), requireLong(params, "version"),
                    params.path("affectsUse").asBoolean(true),
                    textOrDefault(params, "conclusion", "经核实影响座位正常使用"),
                    textOrDefault(params, "evidence", "管理员通过治理助手确认"),
                    traceId);
            case "REPAIR" -> ticketWorkflowService.repair(
                    authorization, idem, requireText(params, "ticketNo"), requireLong(params, "version"),
                    requireText(params, "conditionId"),
                    textOrDefault(params, "evidence", "管理员通过治理助手确认修复"),
                    textOrDefault(params, "conclusion", "故障已修复"),
                    traceId);
            case "CLOSE" -> ticketWorkflowService.close(
                    authorization, idem, requireText(params, "ticketNo"), requireLong(params, "version"),
                    textOrDefault(params, "conclusion", "处理完成"),
                    textOrDefault(params, "closeReason", "已解决"),
                    traceId);
            case "HANDOVER" -> ticketWorkflowService.handover(
                    authorization, idem, requireText(params, "ticketNo"), requireLong(params, "version"),
                    requireText(params, "noticeVersion"), requireText(params, "dateText"),
                    requireText(params, "slot"), textOrDefault(params, "evidence", "管理员通过治理助手确认移交"),
                    traceId);
            case "RELATION_CONFIRM", "RELATION_REJECT" -> relationService.decide(
                    authorization, idem, requireText(params, "relationId"),
                    "RELATION_CONFIRM".equals(action) ? "CONFIRM" : "REJECT",
                    textOrDefault(params, "reason", "管理员通过治理助手确认关联处置"),
                    traceId);
            case "CREATE_REPORT" -> reportService.createReport(
                    authorization, idem,
                    textOrNull(params, "from"), textOrNull(params, "to"),
                    textOrNull(params, "roomId"), textOrNull(params, "prompt"), traceId);
            default -> throw new ApiException(ErrorCode.BAD_REQUEST);
        };
    }

    private JsonNode parseParams(String json) {
        try {
            JsonNode node = json == null || json.isBlank() ? null : objectMapper.readTree(json);
            return node == null ? objectMapper.createObjectNode() : node;
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private String requireText(JsonNode params, String field) {
        String value = textOrNull(params, field);
        if (value == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return value;
    }

    private long requireLong(JsonNode params, String field) {
        JsonNode node = params.get(field);
        if (node == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (node.isIntegralNumber()) {
            return node.asLong();
        }
        if (node.isTextual()) {
            try {
                return Long.parseLong(node.asText().trim());
            } catch (NumberFormatException e) {
                throw new ApiException(ErrorCode.BAD_REQUEST);
            }
        }
        throw new ApiException(ErrorCode.BAD_REQUEST);
    }

    private String textOrNull(JsonNode params, String field) {
        JsonNode node = params.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText().trim();
        return text.isEmpty() ? null : text;
    }

    private String textOrDefault(JsonNode params, String field, String fallback) {
        String value = textOrNull(params, field);
        return value == null ? fallback : value;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }
}
