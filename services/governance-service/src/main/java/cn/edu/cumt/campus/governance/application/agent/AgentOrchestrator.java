package cn.edu.cumt.campus.governance.application.agent;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.application.RelationService;
import cn.edu.cumt.campus.governance.application.ReportService;
import cn.edu.cumt.campus.governance.application.StatisticsService;
import cn.edu.cumt.campus.governance.application.TicketWorkflowService;
import cn.edu.cumt.campus.governance.domain.AdminTicketPage;
import cn.edu.cumt.campus.governance.domain.AdminTicketSummary;
import cn.edu.cumt.campus.governance.domain.AgentActionProposal;
import cn.edu.cumt.campus.governance.domain.AgentMessageRecord;
import cn.edu.cumt.campus.governance.domain.AgentSessionRecord;
import cn.edu.cumt.campus.governance.domain.AgentToolCallRecord;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.HealthEventPage;
import cn.edu.cumt.campus.governance.domain.RelationItem;
import cn.edu.cumt.campus.governance.domain.RelationPreview;
import cn.edu.cumt.campus.governance.domain.ReportView;
import cn.edu.cumt.campus.governance.domain.StatisticsView;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.TicketDetailView;
import cn.edu.cumt.campus.governance.infrastructure.agent.AgentLlmClient;
import cn.edu.cumt.campus.governance.infrastructure.agent.JdbcAgentRepository;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 治理效能 Agent（GEA）编排：规则解析 → 只读工具 → 建议/动作提案 → 人工确认执行。
 */
@Service
public class AgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AgentOrchestrator.class);
    private static final int MAX_MESSAGE_LENGTH = 1000;
    private static final int MAX_SUMMARY_LENGTH = 2000;
    private static final String ROLE_USER = "USER";
    private static final String ROLE_ASSISTANT = "ASSISTANT";

    private final JdbcAgentRepository repository;
    private final AgentProposalService proposalService;
    private final TicketWorkflowService ticketWorkflowService;
    private final StatisticsService statisticsService;
    private final HealthDiagnosisService healthDiagnosisService;
    private final RelationService relationService;
    private final ReportService reportService;
    private final GovernanceProperties properties;
    private final ObjectMapper objectMapper;
    private final AgentLlmClient llmClient;
    private final Clock clock;

    /**
     * 创建 {@link AgentOrchestrator} 实例并注入所需依赖。
     *
     * @param repository               Agent 仓储
     * @param proposalService          提案服务
     * @param ticketWorkflowService    工单流程服务
     * @param statisticsService        统计服务
     * @param healthDiagnosisService   健康诊断服务
     * @param relationService          关联服务
     * @param reportService            报告服务
     * @param properties               治理配置
     * @param objectMapper             JSON 序列化器
     * @param llmClient                可选 LLM 适配器
     */
    public AgentOrchestrator(JdbcAgentRepository repository, AgentProposalService proposalService,
                             TicketWorkflowService ticketWorkflowService, StatisticsService statisticsService,
                             HealthDiagnosisService healthDiagnosisService, RelationService relationService,
                             ReportService reportService, GovernanceProperties properties,
                             ObjectMapper objectMapper, AgentLlmClient llmClient) {
        this.repository = repository;
        this.proposalService = proposalService;
        this.ticketWorkflowService = ticketWorkflowService;
        this.statisticsService = statisticsService;
        this.healthDiagnosisService = healthDiagnosisService;
        this.relationService = relationService;
        this.reportService = reportService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.llmClient = llmClient;
        this.clock = Clock.systemUTC();
    }

    /**
     * 创建会话。
     *
     * @param authorization Authorization 请求头
     * @param traceId       追踪标识
     * @return 会话编号
     */
    public String createSession(String authorization, String traceId) {
        StudentPrincipal admin = proposalService.requireAdmin(authorization);
        ensureEnabled();
        String sessionId = "S-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20).toUpperCase();
        Instant now = clock.instant();
        repository.insertSession(sessionId, admin.userId(), now);
        repository.insertAudit(sessionId, admin.userId(), "SESSION_CREATED", "{}", traceId, now);
        return sessionId;
    }

    /**
     * 处理管理员消息：解析意图、调用只读工具、生成回复与动作提案。
     *
     * @param authorization Authorization 请求头
     * @param sessionId     会话编号
     * @param message       消息内容
     * @param traceId       追踪标识
     * @return 处理结果
     */
    public AgentMessageResult sendMessage(String authorization, String sessionId, String message, String traceId) {
        StudentPrincipal admin = proposalService.requireAdmin(authorization);
        ensureEnabled();
        AgentSessionRecord session = loadOwnedSession(sessionId, admin);
        String text = message == null ? "" : message.trim();
        if (text.isEmpty() || text.length() > MAX_MESSAGE_LENGTH) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        Instant now = clock.instant();
        repository.insertMessage(sessionId, ROLE_USER, text, null, false, now);
        AgentIntent intent = AgentIntentParser.parse(text);
        List<Map<String, Object>> tools = new ArrayList<>();
        AgentActionProposal proposal = null;
        String reply;
        switch (intent.intent()) {
            case AgentIntentParser.INTENT_TICKET_LIST -> {
                AdminTicketPage page = callTool(tools, sessionId, "ticket_list",
                        params("status", intent.status(), "roomId", intent.roomId(), "type", intent.type()),
                        () -> ticketWorkflowService.listTickets(authorization, 1, 20,
                                intent.roomId(), intent.status(), intent.type(), traceId));
                reply = summarizeTickets(page, intent);
            }
            case AgentIntentParser.INTENT_TICKET_DETAIL -> {
                TicketDetailView detail = callTool(tools, sessionId, "ticket_detail",
                        params("ticketNo", intent.ticketNo()),
                        () -> ticketWorkflowService.getTicket(authorization, intent.ticketNo(), traceId));
                reply = summarizeDetail(detail);
            }
            case AgentIntentParser.INTENT_TICKET_STATS -> {
                StatisticsView view = callTool(tools, sessionId, "ticket_stats",
                        params("groupBy", intent.groupBy(), "roomId", intent.roomId()),
                        () -> statisticsService.statistics(authorization, intent.groupBy(), intent.roomId(),
                                null, null, traceId));
                reply = summarizeStats(view, intent.groupBy());
            }
            case AgentIntentParser.INTENT_HEALTH_EVENTS -> {
                HealthEventPage page = callTool(tools, sessionId, "health_events",
                        params("status", intent.status(), "roomId", intent.roomId()),
                        () -> healthDiagnosisService.listEvents(authorization, 1, 20,
                                intent.roomId(), intent.status(), traceId));
                reply = summarizeHealth(page);
            }
            case AgentIntentParser.INTENT_RELATION_CANDIDATES -> {
                RelationPreview preview = callTool(tools, sessionId, "relation_candidates",
                        params("ticketNo", intent.ticketNo()),
                        () -> relationService.previewRelations(authorization, intent.ticketNo(), traceId));
                reply = summarizeRelations(preview, intent.ticketNo());
                proposal = proposalFromRelations(sessionId, admin, intent.ticketNo(), preview.items());
                if (proposal != null) {
                    reply = reply + "\n已生成关联处置提案，确认后执行。";
                }
            }
            case AgentIntentParser.INTENT_REPORT_STATUS -> {
                ReportView view = callTool(tools, sessionId, "report_status",
                        params("reportId", intent.reportId()),
                        () -> reportService.getReport(authorization, intent.reportId(), traceId));
                reply = "报告 " + view.reportId() + " 状态：" + view.status() + "（创建时间 " + view.createdAt() + "）";
            }
            case AgentIntentParser.INTENT_CREATE_REPORT -> {
                proposal = proposalFromReport(sessionId, admin, intent);
                reply = proposal == null
                        ? "生成运营报告需要日期（如 2026-12-27）或教室（如 B2-B204），请补充范围后重试。"
                        : "已生成报告创建提案：范围 教室=" + orDefault(intent.roomId(), "全部")
                        + "，日期=" + orDefault(intent.date(), "未指定")
                        + "。请确认后创建报告任务（异步生成，可下载 DOCX）。";
            }
            case AgentIntentParser.INTENT_ACTION -> {
                TicketDetailView detail = callTool(tools, sessionId, "ticket_detail",
                        params("ticketNo", intent.ticketNo()),
                        () -> ticketWorkflowService.getTicket(authorization, intent.ticketNo(), traceId));
                proposal = proposalFromAction(sessionId, admin, intent, detail);
                reply = proposal == null
                        ? "无法生成该动作提案（缺少必要参数或状态不允许），请补充参数（如 conditionId=...）。"
                        : "已生成 " + proposal.action() + " 动作提案（工单 " + intent.ticketNo()
                        + "，版本 " + detail.ticket().version() + "）。确认后才会执行。";
            }
            case AgentIntentParser.INTENT_EFFICIENCY -> {
                AdminTicketPage pending = callTool(tools, sessionId, "ticket_list",
                        params("status", "PENDING"),
                        () -> ticketWorkflowService.listTickets(authorization, 1, 20, null, "PENDING", null, traceId));
                StatisticsView stats = callTool(tools, sessionId, "ticket_stats",
                        params("groupBy", "type"),
                        () -> statisticsService.statistics(authorization, "type", null, null, null, traceId));
                HealthEventPage health = callTool(tools, sessionId, "health_events",
                        params(),
                        () -> healthDiagnosisService.listEvents(authorization, 1, 20, null, null, traceId));
                reply = summarizeEfficiency(pending, stats, health);
            }
            default -> reply = helpText();
        }
        boolean degraded = false;
        GovernanceProperties.Agent agent = properties.getAgent();
        if (agent.isLlmEnabled()) {
            Optional<String> llm = llmClient.chat(
                    "你是校园智能寻座平台 E 模块（反馈与治理）的治理效能助手，只依据给定数据作答，不编造数据。",
                    "管理员问题：" + text + "\n规则回复：" + reply);
            if (llm.isPresent()) {
                reply = reply + "\n\nAI 解读：" + llm.get();
            } else {
                degraded = true;
            }
        }
        Instant doneAt = clock.instant();
        repository.insertMessage(sessionId, ROLE_ASSISTANT, reply, intent.intent(), degraded, doneAt);
        repository.touchSession(sessionId, doneAt);
        repository.insertAudit(sessionId, admin.userId(), "MESSAGE_HANDLED",
                json(Map.of("intent", intent.intent(), "degraded", degraded)), traceId, doneAt);
        log.info("event=agent_message sessionId={} intent={} degraded={} traceId={}",
                sessionId, intent.intent(), degraded, traceId);
        return new AgentMessageResult(sessionId, intent.intent(), reply, degraded, tools, proposal);
    }

    /**
     * 查询会话消息、工具调用与提案。
     *
     * @param authorization Authorization 请求头
     * @param sessionId     会话编号
     * @return 会话详情
     */
    public Map<String, Object> getSession(String authorization, String sessionId) {
        StudentPrincipal admin = proposalService.requireAdmin(authorization);
        ensureEnabled();
        AgentSessionRecord session = loadOwnedSession(sessionId, admin);
        List<AgentMessageRecord> messages = repository.listMessages(sessionId);
        List<AgentToolCallRecord> toolCalls = repository.listToolCalls(sessionId);
        List<AgentActionProposal> proposals = repository.listProposals(sessionId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", session.sessionId());
        result.put("createdAt", session.createdAt().toString());
        result.put("messages", messages);
        result.put("toolCalls", toolCalls);
        result.put("proposals", proposals);
        return result;
    }

    /**
     * 列出可用只读工具。
     *
     * @param authorization Authorization 请求头
     * @return 工具清单
     */
    public List<Map<String, Object>> listTools(String authorization) {
        proposalService.requireAdmin(authorization);
        ensureEnabled();
        return List.of(
                tool("ticket_list", "分页查询工单", "page/pageSize/roomId/status/type"),
                tool("ticket_detail", "查询工单详情、审计与证据", "ticketNo"),
                tool("ticket_stats", "按教室/类型/状态统计工单", "groupBy(roomId/type/status), roomId"),
                tool("health_events", "分页查询健康事件", "page/pageSize/roomId/status"),
                tool("relation_candidates", "只读查询重复反馈候选工单与已有/历史关联记录（不写入关联记录）", "ticketNo"),
                tool("report_status", "查询报告任务状态", "reportId"));
    }

    private Map<String, Object> tool(String name, String description, String params) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("description", description);
        item.put("params", params);
        return item;
    }

    private void ensureEnabled() {
        if (!properties.getAgent().isEnabled()) {
            throw new ApiException(ErrorCode.DEPENDENCY_UNAVAILABLE);
        }
    }

    private AgentSessionRecord loadOwnedSession(String sessionId, StudentPrincipal admin) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        AgentSessionRecord session = repository.findSession(sessionId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!admin.userId().equals(session.operatorId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return session;
    }

    private <T> T callTool(List<Map<String, Object>> tools, String sessionId, String toolName,
                           Map<String, Object> params, Supplier<T> supplier) {
        long start = System.nanoTime();
        try {
            T result = supplier.get();
            long durationMs = (System.nanoTime() - start) / 1_000_000L;
            String summary = truncate(json(result), MAX_SUMMARY_LENGTH);
            repository.insertToolCall(sessionId, toolName, json(params), summary, "SUCCESS",
                    durationMs, clock.instant());
            tools.add(toolCallView(toolName, params, "SUCCESS", durationMs, summary));
            return result;
        } catch (RuntimeException exception) {
            long durationMs = (System.nanoTime() - start) / 1_000_000L;
            String summary = exception instanceof ApiException api
                    ? api.errorCode().message() : exception.getClass().getSimpleName();
            repository.insertToolCall(sessionId, toolName, json(params), summary, "FAILED",
                    durationMs, clock.instant());
            tools.add(toolCallView(toolName, params, "FAILED", durationMs, summary));
            throw exception;
        }
    }

    private Map<String, Object> toolCallView(String toolName, Map<String, Object> params,
                                             String status, long durationMs, String summary) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("tool", toolName);
        item.put("params", params);
        item.put("status", status);
        item.put("durationMs", durationMs);
        item.put("summary", truncate(summary, 300));
        return item;
    }

    private String summarizeTickets(AdminTicketPage page, AgentIntent intent) {
        StringBuilder sb = new StringBuilder();
        sb.append("共 ").append(page.total()).append(" 条工单");
        if (intent.status() != null) {
            sb.append("（状态 ").append(intent.status()).append("）");
        }
        if (intent.roomId() != null) {
            sb.append("（教室 ").append(intent.roomId()).append("）");
        }
        sb.append("：");
        if (page.items().isEmpty()) {
            sb.append("暂无符合条件的工单。");
            return sb.toString();
        }
        for (AdminTicketSummary item : page.items().stream().limit(10).toList()) {
            sb.append("\n- ").append(item.ticketNo()).append(" [").append(item.status()).append("/")
                    .append(item.type()).append("] ").append(item.roomId()).append("-").append(item.posId())
                    .append("：").append(truncate(item.description(), 40));
        }
        sb.append("\n建议：优先处理 PENDING 工单并尽快核实；可输入“核实 <工单号>”生成核实提案。");
        return sb.toString();
    }

    private String summarizeDetail(TicketDetailView detail) {
        AdminTicketSummary ticket = detail.ticket();
        return "工单 " + ticket.ticketNo() + "：" + ticket.status() + " / " + ticket.type()
                + "，教室 " + ticket.roomId() + "-" + ticket.posId() + "，版本 " + ticket.version()
                + "，描述：" + ticket.description()
                + "；审计 " + detail.audit().size() + " 条，证据 " + detail.evidence().size() + " 条。"
                + nextStepHint(ticket.ticketNo(), ticket.status());
    }

    private String nextStepHint(String ticketNo, String status) {
        return switch (status) {
            case "PENDING" -> "建议下一步：受理（发送“受理 " + ticketNo + "”）。";
            case "PROCESSING", "MANUAL_REVIEW" -> "建议下一步：核实（核实 <工单号> affectsUse=true/false）。";
            case "REPAIRED" -> "建议下一步：关闭（关闭 <工单号>）。";
            default -> "工单已关闭。";
        };
    }

    private String summarizeStats(StatisticsView view, String groupBy) {
        String items = view.items().stream()
                .map(i -> i.key() + "=" + i.count())
                .collect(Collectors.joining("，"));
        return "统计（按 " + groupBy + "）：" + (items.isEmpty() ? "无数据" : items);
    }

    private String summarizeHealth(HealthEventPage page) {
        StringBuilder sb = new StringBuilder("健康事件共 ").append(page.total()).append(" 条");
        for (var item : page.items().stream().limit(10).toList()) {
            sb.append("\n- ").append(item.eventId()).append(" [").append(item.healthType()).append("/")
                    .append(item.status()).append("] 来源 ").append(item.sourceModule())
                    .append("，发生 ").append(item.occurredAt());
        }
        return sb.toString();
    }

    private String summarizeRelations(RelationPreview preview, String ticketNo) {
        if (preview.items().isEmpty() && preview.candidateTicketNos().isEmpty()) {
            return "工单 " + ticketNo + " 暂无重复反馈关联候选。";
        }
        Map<String, RelationItem> existing = preview.items().stream()
                .collect(Collectors.toMap(RelationItem::relatedTicketNo, item -> item, (first, second) -> first));
        StringBuilder sb = new StringBuilder("工单 ").append(ticketNo).append(" 的重复反馈候选（只读）：");
        List<String> listed = new ArrayList<>();
        for (String candidate : preview.candidateTicketNos()) {
            listed.add(candidate);
            RelationItem relation = existing.get(candidate);
            sb.append("\n- ").append(candidate);
            if (relation == null) {
                sb.append("（候选，未建立关联记录）");
            } else {
                sb.append("（").append(relation.status()).append("，关联 ").append(relation.relationId()).append("）");
            }
        }
        for (RelationItem item : preview.items()) {
            if (!listed.contains(item.relatedTicketNo())) {
                sb.append("\n- ").append(item.relatedTicketNo())
                        .append("（").append(item.status()).append("，关联 ").append(item.relationId()).append("）");
            }
        }
        return sb.toString();
    }

    private String summarizeEfficiency(AdminTicketPage pending, StatisticsView stats, HealthEventPage health) {
        return "效能摘要：待受理工单 " + pending.total() + " 条；分类统计 "
                + stats.items().stream().map(i -> i.key() + "=" + i.count()).collect(Collectors.joining("，"))
                + "；健康事件 " + health.total() + " 条（OPEN 优先处理）。"
                + "建议：先处理待受理积压与 OPEN 健康事件。";
    }

    private String helpText() {
        return "我是 E 模块治理效能助手（GEA），支持："
                + "1) 查询工单（如“今天有哪些待受理工单”“教室 B2-B204 的工单”）；"
                + "2) 工单详情与处置建议（“FB-... 现在什么状态”）；"
                + "3) 分类统计（“按类型统计”）；4) 健康事件（“健康事件”）；"
                + "5) 重复反馈关联（“FB-... 有没有重复反馈”）；"
                + "6) 运营报告（“导出 2026-12-27 教室 B2-B204 的运营报告”）；"
                + "7) 处置动作提案（“受理 FB-...”“核实 FB-... affectsUse=true”“关闭 FB-...”），写操作需人工确认后执行。";
    }

    private AgentActionProposal proposalFromReport(String sessionId, StudentPrincipal admin, AgentIntent intent) {
        if (intent.date() == null && intent.roomId() == null) {
            return null;
        }
        Map<String, String> params = new LinkedHashMap<>();
        if (intent.roomId() != null) {
            params.put("roomId", intent.roomId());
        }
        if (intent.date() != null) {
            params.put("from", intent.date() + "T00:00:00Z");
            params.put("to", intent.date() + "T23:59:59Z");
        }
        params.put("prompt", intent.date() != null && intent.roomId() != null
                ? intent.date() + " 教室 " + intent.roomId() : intent.date() != null ? intent.date() : intent.roomId());
        return createProposal(sessionId, admin, "CREATE_REPORT", orDefault(intent.roomId(), "ALL"),
                params, "管理员请求生成运营报告（范围解析自消息）", "确认后异步生成 DOCX 报告，可在运营报告页下载");
    }

    private AgentActionProposal proposalFromRelations(String sessionId, StudentPrincipal admin,
                                                      String ticketNo, List<RelationItem> items) {
        Optional<RelationItem> pending = items.stream()
                .filter(i -> "PENDING".equals(i.status())).findFirst();
        if (pending.isEmpty()) {
            return null;
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("relationId", pending.get().relationId());
        params.put("reason", "同教室同布局版本同内部位置同类问题，管理员确认关联");
        return createProposal(sessionId, admin, "RELATION_CONFIRM", ticketNo, params,
                "重复反馈关联候选 " + pending.get().relationId() + " ↔ " + pending.get().relatedTicketNo(),
                "确认后将合并关联记录，不改变工单状态");
    }

    private AgentActionProposal proposalFromAction(String sessionId, StudentPrincipal admin,
                                                   AgentIntent intent, TicketDetailView detail) {
        String ticketNo = intent.ticketNo();
        long version = detail.ticket().version();
        String action = intent.action();
        Map<String, String> params = new LinkedHashMap<>(intent.params());
        params.put("ticketNo", ticketNo);
        params.putIfAbsent("version", String.valueOf(version));
        if ("REPAIR".equals(action) && !params.containsKey("conditionId")) {
            return null;
        }
        if ("HANDOVER".equals(action) && (!params.containsKey("noticeVersion")
                || !params.containsKey("dateText") || !params.containsKey("slot"))) {
            return null;
        }
        if ("RELATION_CONFIRM".equals(action) || "RELATION_REJECT".equals(action)) {
            if (!params.containsKey("relationId")) {
                return null;
            }
        }
        return createProposal(sessionId, admin, action, ticketNo, params,
                "管理员对工单 " + ticketNo + " 发起 " + action + " 动作", "确认后调用既有工单接口，沿用幂等与版本校验");
    }

    private AgentActionProposal createProposal(String sessionId, StudentPrincipal admin, String action,
                                               String targetRef, Map<String, String> params,
                                               String reason, String riskNote) {
        Instant now = clock.instant();
        String proposalId = "PROP-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
        Instant expiresAt = now.plus(properties.getAgent().getProposalTtl());
        AgentActionProposal proposal = new AgentActionProposal(
                proposalId, sessionId, admin.userId(), action, targetRef, json(params), reason, riskNote,
                AgentProposalService.STATUS_PENDING, expiresAt, now, null, null, null);
        repository.insertProposal(proposal);
        repository.insertAudit(sessionId, admin.userId(), "PROPOSAL_CREATED",
                json(Map.of("proposalId", proposalId, "action", action)), null, now);
        return proposal;
    }

    private Map<String, Object> params(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                map.put(String.valueOf(pairs[i]), pairs[i + 1]);
            }
        }
        return map;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "...";
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
