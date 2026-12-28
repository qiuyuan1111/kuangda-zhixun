package cn.edu.cumt.campus.resource.agent.application;

import cn.edu.cumt.campus.resource.agent.domain.AgentModels;
import cn.edu.cumt.campus.resource.agent.domain.AgentPlannerPort;
import cn.edu.cumt.campus.resource.agent.domain.AgentSafetyGuard;
import cn.edu.cumt.campus.resource.agent.domain.AgentSessionState;
import cn.edu.cumt.campus.resource.agent.domain.AgentSessionStorePort;
import cn.edu.cumt.campus.resource.agent.infrastructure.DeterministicRulePlanner;
import cn.edu.cumt.campus.resource.agent.infrastructure.OpenAiCompatiblePlannerAdapter;
import cn.edu.cumt.campus.resource.application.NoticeReviewUseCase;
import cn.edu.cumt.campus.resource.application.NoticeUploadUseCase;
import cn.edu.cumt.campus.resource.application.ResourceManagementUseCase;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.AcademicCalendarRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模块 A 专属智能体编排服务（ResourceCopilot Agent — State/FSM + Pipeline + Strategy + HITL）。
 * 严格遵循：
 * 1）仅 RESOURCE_ADMIN 可调用；
 * 2）诊断阶段严格零写入，仅通过白名单只读工具取数；
 * 3）所有写操作必须生成 ActionProposal，等待管理员人工确认后才委托既有冻结 UseCase 执行。
 */
@Service
public class ResourceCopilotOrchestrator {

    private static final ZoneOffset CAMPUS_OFFSET = ZoneOffset.ofHours(8);
    private static final String ROLE_RESOURCE_ADMIN = "RESOURCE_ADMIN";
    private static final String STATUS_PENDING_CONFIRM = "PENDING_CONFIRM";
    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final String STATUS_REJECTED = "REJECTED";
    private static final String DEFAULT_TERM_CODE = "2026-2027-1";
    private static final int DEFAULT_ACADEMIC_WEEK = 16;
    private static final int MAX_PATROL_NOTICE_PROPOSALS = 3;
    private static final int MAX_PATROL_TOTAL_PROPOSALS = 4;
    private static final Pattern SCHEDULE_DATE_WINDOW_PATTERN = Pattern.compile(
            "(明早|明晚|明天|明日|后天|今晚|今早|下周|本周[一二三四五六日天]|周[一二三四五六日天]|星期[一二三四五六日天]"
                    + "|20\\d{2}-\\d{2}-\\d{2}|\\d{1,2}月\\d{1,2}[日号])"
    );
    private static final Pattern SCHEDULE_PERIOD_WINDOW_PATTERN = Pattern.compile(
            "(第?\\s*\\d{1,2}\\s*[-—~至到、]\\s*\\d{1,2}\\s*节"
                    + "|第\\s*\\d{1,2}\\s*节"
                    + "|第?\\s*(?:一二|三四|五六|七八|九十|十一十二"
                    + "|[一二三四五六七八九十]+[-—~至到、][一二三四五六七八九十]+)\\s*节"
                    + "|第\\s*[一二三四五六七八九十]+\\s*节"
                    + "|(?<!\\d)(?:[01]?\\d|2[0-3])[:：][0-5]\\d(?!\\d)"
                    + "|(?<!\\d)(?:[01]?\\d|2[0-3])\\s*点(?:半|[0-5]?\\d分?)?"
                    + "|(?:上午|下午|晚上|晚间|午间|中午|凌晨))"
    );

    private final ResourceProperties properties;
    private final DeterministicRulePlanner rulePlanner;
    private final OpenAiCompatiblePlannerAdapter llmPlanner;
    private final AgentToolRegistry toolRegistry;
    private final AgentSessionStorePort sessionStore;
    private final NoticeReviewUseCase noticeReviewUseCase;
    private final NoticeUploadUseCase noticeUploadUseCase;
    private final ResourceManagementUseCase resourceManagementUseCase;
    private final AcademicExcelProcessor excelProcessor;
    private final AcademicCalendarRepository calendarRepository;
    private final BuildingRepository buildingRepository;
    private final NoticeRepository noticeRepository;
    private final ResourceAuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;
    private final Object proposalLock = new Object();

    public ResourceCopilotOrchestrator(ResourceProperties properties,
                                       DeterministicRulePlanner rulePlanner,
                                       OpenAiCompatiblePlannerAdapter llmPlanner,
                                       AgentToolRegistry toolRegistry,
                                       AgentSessionStorePort sessionStore,
                                       NoticeReviewUseCase noticeReviewUseCase,
                                       NoticeUploadUseCase noticeUploadUseCase,
                                       ResourceManagementUseCase resourceManagementUseCase,
                                       AcademicExcelProcessor excelProcessor,
                                       AcademicCalendarRepository calendarRepository,
                                       BuildingRepository buildingRepository,
                                       NoticeRepository noticeRepository,
                                       ResourceAuditLogRepository auditLogRepository,
                                       ObjectMapper objectMapper) {
        this.properties = properties;
        this.rulePlanner = rulePlanner;
        this.llmPlanner = llmPlanner;
        this.toolRegistry = toolRegistry;
        this.sessionStore = sessionStore;
        this.noticeReviewUseCase = noticeReviewUseCase;
        this.noticeUploadUseCase = noticeUploadUseCase;
        this.resourceManagementUseCase = resourceManagementUseCase;
        this.excelProcessor = excelProcessor;
        this.calendarRepository = calendarRepository;
        this.buildingRepository = buildingRepository;
        this.noticeRepository = noticeRepository;
        this.auditLogRepository = auditLogRepository;
        this.objectMapper = objectMapper;
    }

    /** 返回 Agent 能力元信息（不含任何敏感 Key）。 */
    public Map<String, Object> getCapabilities() {
        requireAdmin();
        Map<String, Object> caps = new LinkedHashMap<>();
        caps.put("enabled", properties.getAgent().isEnabled());
        caps.put("agentName", "矿大资源公告核验与调度助手（ResourceCopilot Agent）");
        caps.put("module", "A");
        caps.put("promptVersion", properties.getAgent().getPromptVersion());
        caps.put("defaultPlanner", properties.getAgent().getDefaultPlanner());
        caps.put("llmServerConfigured", llmPlanner.isConfigured(null));
        caps.put("defaultModel", properties.getAgent().getLlmModel());
        caps.put("timeoutMs", properties.getAgent().getTimeoutMs());
        caps.put("maxSteps", properties.getAgent().getMaxSteps());
        caps.put("allowedTools", toolRegistry.allowedTools());
        caps.put("fsmStates", List.of(AgentSessionState.values()));
        caps.put("humanConfirmationRequired", true);
        caps.put("supportedModes", List.of("AUTO", "PATROL", "DIAGNOSE_NOTICE", "SCHEDULE_PARSE", "NOTICE_INGEST"));
        return caps;
    }

    /**
     * 执行一次完整的“感知 → 规划 → 白名单只读工具执行 → 校验 → 待人工确认”闭环。
     * 正常诊断全程零业务写入（仅提示注入拦截时写一条 SECURITY 审计日志）。
     */
    public AgentModels.AgentSessionRecord runSession(AgentModels.AgentRunCommand cmd) {
        AuthContext.Principal principal = requireAdmin();
        requireAgentEnabled();
        long startNs = System.nanoTime();
        Instant now = Instant.now();
        String sessionId = "AG-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase(Locale.ROOT);

        String instruction = AgentSafetyGuard.sanitizeInstruction(cmd.instruction());
        String rawNoticeText = AgentSafetyGuard.sanitizeRawNoticeText(cmd.rawNoticeText());
        AgentSafetyGuard.validateImageAttachment(cmd.imageBase64(), cmd.imageMimeType());

        List<AgentModels.AgentStateTransition> transitions = new ArrayList<>();
        List<AgentModels.AgentStepTrace> traces = new ArrayList<>();
        AgentSessionState state = AgentSessionState.IDLE;

        state = transit(transitions, state, AgentSessionState.PERCEIVING, "SESSION_STARTED",
                "接收管理员输入与多模态附件，执行安全与上下文感知");

        // 1. 提示注入与越权指令拦截（OWASP LLM01 / 规范 12.3）
        Optional<String> injectionHit = AgentSafetyGuard.detectPromptInjection(instruction, rawNoticeText);
        if (injectionHit.isPresent()) {
            String reason = injectionHit.get();
            traces.add(new AgentModels.AgentStepTrace(
                    1, "SAFETY_GUARD", "prompt_injection_guard",
                    "检测用户输入与公告文本安全边界", reason, elapsedMs(startNs), "BLOCKED"));
            state = transit(transitions, state, AgentSessionState.REJECTED, "PROMPT_INJECTION_BLOCKED", reason);
            writeAudit("SECURITY", "AGENT_PROMPT_INJECTION_BLOCKED", "SCOPE", sessionId,
                    cmd.noticeId(), null, 40301, principal, Map.of("reason", reason));

            AgentModels.AgentSessionRecord blocked = new AgentModels.AgentSessionRecord(
                    sessionId, normalizeMode(cmd.mode()), principal.operatorId(),
                    instruction == null ? "" : instruction,
                    state, normalizePlannerPref(cmd.plannerPreference()), "SAFETY_GUARD",
                    null, properties.getAgent().getPromptVersion(),
                    false, null, "HIGH",
                    "安全拦截：" + reason + "。未调用任何业务工具，未修改任何数据。",
                    null, transitions, traces, List.of(),
                    ApiTimeFormat.format(now), ApiTimeFormat.format(Instant.now()), elapsedMs(startNs)
            );
            sessionStore.save(blocked);
            return blocked;
        }

        // 2. 感知当前待审/采集摘要作为规划器脱敏上下文
        long pendingCount = noticeRepository.findAll().stream()
                .filter(n -> "PENDING_REVIEW".equals(n.getStatus())).count();
        Map<String, Object> perceptionSummary = Map.of(
                "pendingNoticeCount", pendingCount,
                "hasImageAttachment", cmd.imageBase64() != null && !cmd.imageBase64().isBlank(),
                "hasRawNoticeText", rawNoticeText != null && !rawNoticeText.isBlank()
        );

        AgentModels.AgentPlanContext planCtx = new AgentModels.AgentPlanContext(
                normalizeMode(cmd.mode()),
                instruction,
                cmd.noticeId(),
                cmd.targetDate(),
                cmd.buildingId(),
                cmd.periodPair(),
                rawNoticeText,
                cmd.imageBase64(),
                cmd.imageMimeType(),
                toolRegistry.allowedTools(),
                perceptionSummary,
                cmd.runtimeLlmKey(),
                cmd.runtimeLlmBaseUrl(),
                cmd.runtimeLlmModel()
        );

        // 3. 决策规划阶段（Strategy + Adapter + 3s 硬超时自动降级）
        state = transit(transitions, state, AgentSessionState.PLANNING, "CONTEXT_PERCEIVED",
                "待审公告=" + pendingCount + "，开始决策工具链");

        String plannerPref = normalizePlannerPref(cmd.plannerPreference());
        boolean degraded = false;
        String degradeReason = null;
        String plannerUsed = rulePlanner.engineName();
        String modelName = null;
        AgentModels.PlannerPlan plan;

        long planStartNs = System.nanoTime();
        if (cmd.simulateTimeout()) {
            degraded = true;
            degradeReason = "模拟外部 LLM 超过 " + properties.getAgent().getTimeoutMs()
                    + "ms 硬超时（规范 12.4），自动平滑降级至本地确定性规则引擎";
            state = transit(transitions, state, AgentSessionState.DEGRADED_FALLBACK, "LLM_TIMEOUT_SIMULATED",
                    degradeReason);
            plan = rulePlanner.plan(planCtx);
            plannerUsed = rulePlanner.engineName() + " (DEGRADED)";
        } else if ("LLM".equals(plannerPref) || ("AUTO".equals(plannerPref) && llmPlanner.isConfigured(planCtx))) {
            try {
                plan = llmPlanner.plan(planCtx);
                plannerUsed = llmPlanner.engineName();
                modelName = llmPlanner.resolveModel(planCtx);
            } catch (AgentPlannerPort.PlannerUnavailableException ex) {
                degraded = true;
                degradeReason = ex.getReasonCode() + ": " + ex.getMessage();
                state = transit(transitions, state, AgentSessionState.DEGRADED_FALLBACK, ex.getReasonCode(),
                        degradeReason);
                plan = rulePlanner.plan(planCtx);
                plannerUsed = rulePlanner.engineName() + " (DEGRADED)";
            }
        } else {
            if ("NOTICE_INGEST".equals(normalizeMode(cmd.mode()))
                    && cmd.imageBase64() != null && !cmd.imageBase64().isBlank()
                    && (rawNoticeText == null || rawNoticeText.isBlank())) {
                degraded = true;
                degradeReason = "已上传公告图片但未配置多模态大模型 Key，降级为规则辅助模式（请补充粘贴文本或配置视觉模型 Key）";
                state = transit(transitions, state, AgentSessionState.DEGRADED_FALLBACK, "VISION_KEY_MISSING",
                        degradeReason);
            }
            plan = rulePlanner.plan(planCtx);
            plannerUsed = degraded ? rulePlanner.engineName() + " (DEGRADED)" : rulePlanner.engineName();
        }

        traces.add(new AgentModels.AgentStepTrace(
                traces.size() + 1, "PLANNING", plannerUsed,
                "mode=" + planCtx.requestedMode() + ", toolsAllowed=" + toolRegistry.allowedTools().size(),
                "resolvedMode=" + plan.resolvedMode() + ", plan=" + plan.plannedTools(),
                elapsedMs(planStartNs), degraded ? "DEGRADED" : "OK"
        ));

        // 4. 白名单只读工具顺序执行阶段
        state = transit(transitions, state, AgentSessionState.EXECUTING_TOOL, "PLAN_READY",
                "顺序执行 " + plan.plannedTools().size() + " 项白名单只读工具");

        Map<String, Map<String, Object>> toolOutputs = new LinkedHashMap<>();
        Map<String, Object> sharedArgs = buildSharedToolArgs(cmd, plan, planCtx);
        int maxSteps = Math.max(1, properties.getAgent().getMaxSteps());
        int executed = 0;

        for (String toolName : plan.plannedTools()) {
            if (executed >= maxSteps) {
                break;
            }
            long tStart = System.nanoTime();
            Map<String, Object> output = toolRegistry.execute(toolName, sharedArgs);
            toolOutputs.put(toolName, output);
            executed++;
            enrichSharedArgs(sharedArgs, toolName, output);
            traces.add(new AgentModels.AgentStepTrace(
                    traces.size() + 1, "TOOL", toolName,
                    summarizeMap(sharedArgs, 140),
                    summarizeMap(output, 180),
                    elapsedMs(tStart), "OK"
            ));
        }

        // 5. 结果校验与待人工确认提案生成阶段（严格不写业务表）
        state = transit(transitions, state, AgentSessionState.VERIFYING, "TOOLS_COMPLETED",
                "核对工具证据并生成风险评级与待人工确认提案");

        List<AgentModels.AgentActionProposal> proposals = new ArrayList<>();
        StringBuilder summary = new StringBuilder();
        String riskLevel = "LOW";
        Map<String, Object> extractedDraft = null;

        switch (plan.resolvedMode()) {
            case "DIAGNOSE_NOTICE" -> {
                riskLevel = buildDiagnoseProposals(toolOutputs, proposals, summary);
            }
            case "SCHEDULE_PARSE" -> {
                riskLevel = buildScheduleProposals(cmd, instruction, toolOutputs, proposals, summary);
            }
            case "NOTICE_INGEST" -> {
                extractedDraft = extractDraftResult(cmd, plan, planCtx, toolOutputs);
                riskLevel = buildNoticeIngestProposals(extractedDraft, toolOutputs, proposals, summary);
            }
            default -> {
                riskLevel = buildPatrolProposals(toolOutputs, proposals, summary);
            }
        }

        if (degraded && degradeReason != null) {
            summary.append(" [降级说明：").append(degradeReason).append("]");
        }

        if (!proposals.isEmpty()) {
            state = transit(transitions, state, AgentSessionState.AWAITING_HUMAN_CONFIRM, "PROPOSALS_GENERATED",
                    "已生成 " + proposals.size() + " 项待人工确认建议（Agent 不自动写库）");
        } else if (degraded) {
            state = transit(transitions, state, AgentSessionState.DEGRADED_FALLBACK, "COMPLETED_WITH_DEGRADATION",
                    "本次只读诊断已在降级模式下完成，无需人工变更操作");
        } else {
            state = transit(transitions, state, AgentSessionState.COMPLETED, "NO_WRITE_ACTION_NEEDED",
                    "本次只读诊断已完成，无需人工变更操作");
        }

        AgentModels.AgentSessionRecord session = new AgentModels.AgentSessionRecord(
                sessionId, plan.resolvedMode(), principal.operatorId(),
                instruction == null ? "" : instruction,
                state, plannerPref, plannerUsed, modelName,
                properties.getAgent().getPromptVersion(),
                degraded, degradeReason, riskLevel,
                summary.toString(), extractedDraft,
                transitions, traces, proposals,
                ApiTimeFormat.format(now), ApiTimeFormat.format(Instant.now()), elapsedMs(startNs)
        );
        sessionStore.save(session);
        return session;
    }

    public List<AgentModels.AgentSessionRecord> listSessions(int limit) {
        requireAdmin();
        return sessionStore.listRecent(limit);
    }

    public AgentModels.AgentSessionRecord getSession(String sessionId) {
        requireAdmin();
        return sessionStore.findById(sessionId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "智能体会话不存在: " + sessionId));
    }

    /**
     * 人工确认并执行提案（HITL 核心闭环）：委托既有冻结 UseCase 执行并留痕审计。
     */
    public AgentModels.AgentSessionRecord confirmProposal(String sessionId,
                                                          String proposalId,
                                                          String idempotencyKey,
                                                          String note,
                                                          Map<String, Object> overrides) {
        AuthContext.Principal principal = requireAdmin();
        requireAgentEnabled();
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "人工确认执行必须携带 Idempotency-Key");
        }

        synchronized (proposalLock) {
            AgentModels.AgentSessionRecord session = getSession(sessionId);
            AgentModels.AgentActionProposal target = session.proposals().stream()
                    .filter(p -> p.proposalId().equals(proposalId))
                    .findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "建议提案不存在: " + proposalId));

            if (!STATUS_PENDING_CONFIRM.equals(target.status())) {
                throw new BizException(ErrorCode.CONFLICT, "该建议已处置（当前状态=" + target.status() + "）");
            }

            Map<String, Object> payload = new LinkedHashMap<>(target.payload());
            if (overrides != null) {
                payload.putAll(overrides);
            }

            String effectiveNote = (note != null && !note.isBlank()) ? note.trim() : "管理员经智能助手人工确认执行";
            Map<String, Object> execResult = executeApprovedProposal(
                    target, payload, idempotencyKey, effectiveNote, principal);

            // 若同会话中存在指向同一公告的其余待确认提案，在 PATCH_NOTICE_ROW 推进 reviewVersion 后同步刷新版本号，避免连续确认触发 40901
            Integer refreshedNoticeVersion = null;
            String refreshedNoticeId = null;
            if ("PATCH_NOTICE_ROW".equals(target.actionType())
                    && execResult != null
                    && execResult.get("reviewVersion") instanceof Number num) {
                refreshedNoticeVersion = num.intValue();
                refreshedNoticeId = payload.get("noticeId") == null ? null : String.valueOf(payload.get("noticeId"));
            }
            final Integer nextVer = refreshedNoticeVersion;
            final String targetNoticeId = refreshedNoticeId;

            Instant now = Instant.now();
            String nowIso = ApiTimeFormat.format(now);
            List<AgentModels.AgentActionProposal> updatedProposals = session.proposals().stream()
                    .map(p -> {
                        if (p.proposalId().equals(proposalId)) {
                            return p.withDecision(
                                    STATUS_CONFIRMED, principal.operatorId(), nowIso, effectiveNote, execResult);
                        }
                        if (nextVer != null && targetNoticeId != null
                                && STATUS_PENDING_CONFIRM.equals(p.status())
                                && "NOTICE".equals(p.targetType())
                                && targetNoticeId.equals(p.targetId())
                                && p.payload() != null && p.payload().containsKey("reviewVersion")) {
                            Map<String, Object> syncedPayload = new LinkedHashMap<>(p.payload());
                            syncedPayload.put("reviewVersion", nextVer);
                            return new AgentModels.AgentActionProposal(
                                    p.proposalId(), p.actionType(), p.title(), p.targetType(), p.targetId(),
                                    p.riskLevel(), p.confidence(), p.rationale(), syncedPayload,
                                    p.status(), p.decidedBy(), p.decidedAt(), p.decisionNote(), p.executionResult()
                            );
                        }
                        return p;
                    })
                    .toList();

            List<AgentModels.AgentStateTransition> transitions = new ArrayList<>(session.stateTransitions());
            boolean allDecided = updatedProposals.stream()
                    .noneMatch(p -> STATUS_PENDING_CONFIRM.equals(p.status()));
            AgentSessionState nextState = allDecided
                    ? AgentSessionState.COMPLETED
                    : AgentSessionState.AWAITING_HUMAN_CONFIRM;
            transitions.add(new AgentModels.AgentStateTransition(
                    session.state().name(), nextState.name(), "HUMAN_CONFIRMED", nowIso,
                    "管理员确认执行提案 " + proposalId + "（" + target.actionType() + "）"
            ));

            AgentModels.AgentSessionRecord updated = new AgentModels.AgentSessionRecord(
                    session.sessionId(), session.mode(), session.operatorId(), session.instruction(),
                    nextState, session.plannerMode(), session.plannerUsed(), session.modelName(),
                    session.promptVersion(), session.degraded(), session.degradeReason(),
                    session.riskLevel(), session.diagnosisSummary(), session.extractedNoticeDraft(),
                    transitions, session.stepTraces(), updatedProposals,
                    session.createdAt(), nowIso, session.totalDurationMs()
            );
            sessionStore.save(updated);
            return updated;
        }
    }

    /**
     * 人工拒绝提案（零业务写库，仅留痕审计）。
     */
    public AgentModels.AgentSessionRecord rejectProposal(String sessionId, String proposalId, String reason) {
        AuthContext.Principal principal = requireAdmin();
        requireAgentEnabled();
        synchronized (proposalLock) {
            AgentModels.AgentSessionRecord session = getSession(sessionId);
            AgentModels.AgentActionProposal target = session.proposals().stream()
                    .filter(p -> p.proposalId().equals(proposalId))
                    .findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "建议提案不存在: " + proposalId));

            if (!STATUS_PENDING_CONFIRM.equals(target.status())) {
                throw new BizException(ErrorCode.CONFLICT, "该建议已处置（当前状态=" + target.status() + "）");
            }

            String effectiveReason = (reason != null && !reason.isBlank()) ? reason.trim() : "管理员人工拒绝采纳建议";
            Instant now = Instant.now();
            String nowIso = ApiTimeFormat.format(now);

            List<AgentModels.AgentActionProposal> updatedProposals = session.proposals().stream()
                    .map(p -> p.proposalId().equals(proposalId)
                            ? p.withDecision(
                                    STATUS_REJECTED, principal.operatorId(), nowIso,
                                    effectiveReason, Map.of("applied", false))
                            : p)
                    .toList();

            List<AgentModels.AgentStateTransition> transitions = new ArrayList<>(session.stateTransitions());
            boolean allDecided = updatedProposals.stream()
                    .noneMatch(p -> STATUS_PENDING_CONFIRM.equals(p.status()));
            AgentSessionState nextState = allDecided
                    ? AgentSessionState.COMPLETED
                    : AgentSessionState.AWAITING_HUMAN_CONFIRM;
            transitions.add(new AgentModels.AgentStateTransition(
                    session.state().name(), nextState.name(), "HUMAN_REJECTED", nowIso,
                    "管理员拒绝提案 " + proposalId + "：" + effectiveReason
            ));

            Map<String, Object> auditPayload = Map.of(
                    "proposalId", proposalId,
                    "actionType", target.actionType(),
                    "reason", effectiveReason
            );
            writeAudit("NOTICE_REVIEW", "AGENT_PROPOSAL_REJECTED", "SCOPE", sessionId,
                    "NOTICE".equals(target.targetType()) ? target.targetId() : null, null,
                    0, principal, auditPayload);

            AgentModels.AgentSessionRecord updated = new AgentModels.AgentSessionRecord(
                    session.sessionId(), session.mode(), session.operatorId(), session.instruction(),
                    nextState, session.plannerMode(), session.plannerUsed(), session.modelName(),
                    session.promptVersion(), session.degraded(), session.degradeReason(),
                    session.riskLevel(), session.diagnosisSummary(), session.extractedNoticeDraft(),
                    transitions, session.stepTraces(), updatedProposals,
                    session.createdAt(), nowIso, session.totalDurationMs()
            );
            sessionStore.save(updated);
            return updated;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> executeApprovedProposal(AgentModels.AgentActionProposal proposal,
                                                        Map<String, Object> payload,
                                                        String idempotencyKey,
                                                        String note,
                                                        AuthContext.Principal principal) {
        return switch (proposal.actionType()) {
            case "PATCH_NOTICE_ROW" -> {
                String noticeId = String.valueOf(payload.get("noticeId"));
                String rowId = String.valueOf(payload.get("rowId"));
                int reviewVersion = ((Number) payload.get("reviewVersion")).intValue();
                String matchedRoomId = payload.get("matchedRoomId") == null
                        ? null : payload.get("matchedRoomId").toString();
                String draftVenueName = payload.get("draftVenueName") == null
                        ? null : payload.get("draftVenueName").toString();
                NoticeReviewUseCase.PatchRowRequest patchReq = new NoticeReviewUseCase.PatchRowRequest(
                        reviewVersion, note, draftVenueName, matchedRoomId, null);
                NoticeReviewUseCase.PatchRowResponse resp = noticeReviewUseCase.patchNoticeRow(
                        noticeId, rowId, patchReq,
                        idempotencyKey, principal.operatorId(), ROLE_RESOURCE_ADMIN, principal.traceId());
                yield objectMapper.convertValue(resp, Map.class);
            }
            case "CONFIRM_NOTICE", "REJECT_NOTICE" -> {
                String noticeId = String.valueOf(payload.get("noticeId"));
                Map<String, Object> verifyBody = new LinkedHashMap<>();
                verifyBody.put("action", "CONFIRM_NOTICE".equals(proposal.actionType()) ? "CONFIRM" : "REJECT");
                verifyBody.put("reviewVersion", ((Number) payload.get("reviewVersion")).intValue());
                verifyBody.put("remark", note);
                if ("CONFIRM_NOTICE".equals(proposal.actionType())) {
                    verifyBody.put("comparedNoticeVersion", payload.get("comparedNoticeVersion"));
                }
                NoticeReviewUseCase.VerifyResponse resp = noticeReviewUseCase.verifyNotice(
                        noticeId, objectMapper.valueToTree(verifyBody),
                        idempotencyKey, principal.operatorId(), "RESOURCE_ADMIN", principal.traceId());
                yield objectMapper.convertValue(resp, Map.class);
            }
            case "PATCH_ROOM_STATUS" -> {
                String roomId = String.valueOf(payload.get("roomId"));
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("version", ((Number) payload.get("version")).longValue());
                body.put("temporarilyClosed", Boolean.TRUE.equals(payload.get("temporarilyClosed")));
                body.put("closeReason", payload.get("closeReason"));
                yield resourceManagementUseCase.patchRoomStatus(roomId, body, idempotencyKey);
            }
            case "PATCH_BUILDING_STATUS" -> {
                String buildingId = String.valueOf(payload.get("buildingId"));
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("version", ((Number) payload.get("version")).longValue());
                body.put("enabled", Boolean.TRUE.equals(payload.get("enabled")));
                body.put("reason", payload.get("reason") != null ? payload.get("reason") : note);
                yield resourceManagementUseCase.patchBuildingStatus(buildingId, body, idempotencyKey);
            }
            case "CREATE_NOTICE_DRAFT" -> {
                String buildingId = String.valueOf(payload.get("buildingId"));
                LocalDate targetDate = LocalDate.parse(String.valueOf(payload.get("targetDate")));
                String periodPair = String.valueOf(payload.get("periodPair"));
                String venueCategory = payload.get("venueCategory") == null
                        ? "公用多媒体" : String.valueOf(payload.get("venueCategory"));
                List<Map<String, Object>> rooms = (List<Map<String, Object>>) payload.getOrDefault("rooms", List.of());

                BuildingEntity building = buildingRepository.findByBuildingId(buildingId)
                        .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "楼栋不存在: " + buildingId));
                List<AcademicExcelProcessor.SampleRoomRow> sampleRows = rooms.stream()
                        .map(r -> new AcademicExcelProcessor.SampleRoomRow(
                                String.valueOf(r.get("academicVenueName")),
                                String.valueOf(r.getOrDefault("seatCount", 60)),
                                "",
                                r.get("floorNo") instanceof Number n ? n.intValue() : 1
                        ))
                        .toList();
                byte[] xlsxBytes = excelProcessor.buildStandardSampleWorkbook(
                        building.getCampus(),
                        building.getAcademicBuildingCode() != null ? building.getAcademicBuildingCode() : buildingId,
                        venueCategory,
                        sampleRows
                );
                Optional<AcademicCalendarEntity> cal = calendarRepository.findByCalendarDate(targetDate);
                String termCode = cal.map(AcademicCalendarEntity::getTermCode).orElse(DEFAULT_TERM_CODE);
                int academicWeek = cal.map(AcademicCalendarEntity::getAcademicWeek).orElse(DEFAULT_ACADEMIC_WEEK);
                int weekday = cal.map(AcademicCalendarEntity::getWeekday)
                        .orElse(targetDate.getDayOfWeek().getValue());
                CollectionScope scope = new CollectionScope(
                        termCode,
                        building.getCampus(),
                        academicWeek,
                        weekday,
                        buildingId,
                        venueCategory,
                        CollectionScope.parsePeriodPair(periodPair)
                );
                NoticeUploadUseCase.UploadResult uploaded = noticeUploadUseCase.uploadAndIngest(
                        new NoticeUploadUseCase.UploadCommand(
                                xlsxBytes,
                                "copilot_draft_" + targetDate + "_" + buildingId + "_" + periodPair + ".xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                null, null, null,
                                "ACADEMIC_EXCEL",
                                targetDate,
                                OffsetDateTime.now(CAMPUS_OFFSET),
                                scope,
                                null,
                                "COPILOT-" + targetDate.toString().replace("-", ""),
                                sampleRows.size(),
                                idempotencyKey,
                                principal.operatorId(),
                                "RESOURCE_ADMIN",
                                principal.traceId()
                        )
                );
                yield objectMapper.convertValue(uploaded, Map.class);
            }
            case "RECOLLECT_HINT" -> {
                writeAudit("COLLECTION", "AGENT_RECOLLECT_ACK", "TASK", proposal.targetId(),
                        null, proposal.targetId(), 0, principal,
                        Map.of("proposalId", proposal.proposalId(), "note", note));
                yield Map.of("acknowledged", true, "taskId", proposal.targetId(), "note", note);
            }
            default -> throw new BizException(ErrorCode.BAD_REQUEST, "不支持执行的提案类型: " + proposal.actionType());
        };
    }

    @SuppressWarnings("unchecked")
    private String buildDiagnoseProposals(Map<String, Map<String, Object>> outputs,
                                          List<AgentModels.AgentActionProposal> proposals,
                                          StringBuilder summary) {
        Map<String, Object> diag = outputs.getOrDefault(AgentToolRegistry.TOOL_DIAGNOSE_NOTICE_ANOMALIES, Map.of());
        if (!Boolean.TRUE.equals(diag.get("found"))) {
            summary.append("当前无待审公告，无需处置。");
            return "LOW";
        }
        String noticeId = String.valueOf(diag.get("noticeId"));
        String noticeStatus = String.valueOf(diag.get("status"));
        String buildingId = String.valueOf(diag.get("buildingId"));
        if (!"PENDING_REVIEW".equals(noticeStatus)) {
            summary.append(String.format("只读核查完成：公告 %s（范围 %s）当前状态为 %s，非待审状态，不生成重复审批或修正提案。",
                    noticeId, buildingId, noticeStatus));
            return "LOW";
        }
        int reviewVersion = ((Number) diag.get("reviewVersion")).intValue();
        Object comparedVer = diag.get("comparedNoticeVersion");
        int errorRowCount = ((Number) diag.get("errorRowCount")).intValue();
        boolean wrongBuilding = Boolean.TRUE.equals(diag.get("suspectedWrongBuildingUpload"));

        if (wrongBuilding) {
            String otherB = String.valueOf(diag.get("dominantOtherBuilding"));
            int otherCount = ((Number) diag.get("dominantOtherBuildingCount")).intValue();
            summary.append(String.format("诊断完成：公告 %s（范围 %s）共有 %d 条异常行，其中 %d 条场地属于 %s，疑似选错教学楼上传，强烈建议整份驳回后重新选择 %s 上传。",
                    noticeId, buildingId, errorRowCount, otherCount, otherB, otherB));
            proposals.add(newProposal(
                    "REJECT_NOTICE",
                    "整份驳回疑似选错教学楼的公告 " + noticeId,
                    "NOTICE", noticeId, "HIGH", 0.96,
                    String.format("%d/%d 条异常行场地名归属 %s，与当前楼栋 %s 不符，逐行修正风险高，建议整份驳回。",
                            otherCount, errorRowCount, otherB, buildingId),
                    Map.of("noticeId", noticeId, "reviewVersion", reviewVersion)
            ));
            return "HIGH";
        }

        if (errorRowCount > 0) {
            List<Map<String, Object>> errDiags = (List<Map<String, Object>>) diag
                    .getOrDefault("errorDiagnostics", List.of());
            int matchable = 0;
            for (Map<String, Object> row : errDiags) {
                Object sugRoom = row.get("suggestedRoomId");
                if (sugRoom != null) {
                    matchable++;
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("noticeId", noticeId);
                    p.put("rowId", row.get("rowId"));
                    p.put("reviewVersion", reviewVersion);
                    p.put("matchedRoomId", sugRoom);
                    p.put("draftVenueName", row.get("suggestedVenueName"));
                    proposals.add(newProposal(
                            "PATCH_NOTICE_ROW",
                            String.format("修正第 %s 行「%s」→ %s", row.get("rowNo"), row.get("rawVenueName"), sugRoom),
                            "NOTICE", noticeId, "MEDIUM", 0.92,
                            "在当前楼栋与场地类别台账中命中唯一房间号候选，修正后可消除 VENUE_NAME 异常。",
                            p
                    ));
                }
            }
            summary.append(String.format("诊断完成：公告 %s 存在 %d 条异常行，其中 %d 条已找到台账候选教室，待管理员核对确认；若确认整份文件有误也可选择驳回。",
                    noticeId, errorRowCount, matchable));
            if (matchable == 0) {
                proposals.add(newProposal(
                        "REJECT_NOTICE",
                        "整份驳回无法匹配的异常公告 " + noticeId,
                        "NOTICE", noticeId, "HIGH", 0.85,
                        "异常行在当前楼栋台账中均无合法候选教室，建议整份驳回核对原件。",
                        Map.of("noticeId", noticeId, "reviewVersion", reviewVersion)
                ));
                return "HIGH";
            }
            return "MEDIUM";
        }

        Map<String, Object> capOut = outputs.getOrDefault(AgentToolRegistry.TOOL_ANALYZE_CAPACITY_DRIFT, Map.of());
        int driftCount = capOut.get("driftCount") instanceof Number n ? n.intValue() : 0;
        boolean isZero = Boolean.TRUE.equals(diag.get("isZeroEmptyList"));
        String risk = isZero ? "HIGH" : (driftCount > 0 ? "MEDIUM" : "LOW");
        summary.append(String.format("诊断完成：公告 %s 无未解决错误行（容量差 %d 处，%s），满足发布前置条件，已生成确认发布提案供人工拍板。",
                noticeId, driftCount, isZero ? "注意：0间空表将撤下本范围开放资格" : "非空表"));

        Map<String, Object> confirmPayload = new LinkedHashMap<>();
        confirmPayload.put("noticeId", noticeId);
        confirmPayload.put("reviewVersion", reviewVersion);
        confirmPayload.put("comparedNoticeVersion", comparedVer);
        proposals.add(newProposal(
                "CONFIRM_NOTICE",
                "确认发布待审公告 " + noticeId + (isZero ? "（0间空表）" : ""),
                "NOTICE", noticeId, risk, 0.95,
                isZero ? "该公告为合法 0 间空表，发布后将撤下本范围开放记录，请人工重点复核原件。"
                        : "明细行全部有效，容量差按 BR-A-016 仅提醒不阻断。",
                confirmPayload
        ));
        return risk;
    }

    @SuppressWarnings("unchecked")
    private String buildScheduleProposals(AgentModels.AgentRunCommand cmd,
                                          String instruction,
                                          Map<String, Map<String, Object>> outputs,
                                          List<AgentModels.AgentActionProposal> proposals,
                                          StringBuilder summary) {
        Optional<String> unsupportedWindow = detectUnsupportedScheduleWindow(cmd, instruction);
        if (unsupportedWindow.isPresent()) {
            summary.append(String.format(
                    "检测到定时/时段范围「%s」：IF-A-08（楼栋启停）与 IF-A-09（教室临关/恢复）仅支持立即生效，"
                            + "不支持预约未来日期或指定双节段。已拦截生成提案，请改写为即时指令后再提交确认。",
                    unsupportedWindow.get()));
            return "MEDIUM";
        }

        Map<String, Object> cat = outputs.getOrDefault(AgentToolRegistry.TOOL_RESOLVE_CLASSROOM_CATALOG, Map.of());
        List<Map<String, Object>> buildings = (List<Map<String, Object>>) cat
                .getOrDefault("matchedBuildings", List.of());
        List<Map<String, Object>> rooms = (List<Map<String, Object>>) cat.getOrDefault("matchedRooms", List.of());
        List<String> unmatched = new ArrayList<>((List<String>) cat.getOrDefault("unmatchedTokens", List.of()));

        String risk = "LOW";
        int skippedInvalid = 0;
        for (Map<String, Object> b : buildings) {
            if (!(b.get("requestedEnabled") instanceof Boolean reqEnabled)) {
                skippedInvalid++;
                continue;
            }
            String bid = String.valueOf(b.get("buildingId"));
            long roomCount = ((Number) b.get("roomCount")).longValue();
            if (!reqEnabled) {
                risk = "HIGH";
            }
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("buildingId", bid);
            p.put("version", b.get("version"));
            p.put("enabled", reqEnabled);
            p.put("reason", b.get("reason"));
            proposals.add(newProposal(
                    "PATCH_BUILDING_STATUS",
                    (reqEnabled ? "重新启用教学楼 " : "整楼停用教学楼 ") + bid + "（影响 " + roomCount + " 间教室）",
                    "BUILDING", bid, reqEnabled ? "MEDIUM" : "HIGH", 0.94,
                    "依据自然语言调度指令解析并已核验楼栋当前乐观锁版本 version=" + b.get("version") + "，停用将短路覆盖全楼开放资格（IF-A-08）。",
                    p
            ));
        }

        for (Map<String, Object> r : rooms) {
            if (!(r.get("requestedTemporarilyClosed") instanceof Boolean reqClose)) {
                skippedInvalid++;
                continue;
            }
            String rid = String.valueOf(r.get("roomId"));
            if (!"HIGH".equals(risk)) {
                risk = "MEDIUM";
            }
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("roomId", rid);
            p.put("version", r.get("version"));
            p.put("temporarilyClosed", reqClose);
            p.put("closeReason", r.get("closeReason"));
            proposals.add(newProposal(
                    "PATCH_ROOM_STATUS",
                    (reqClose ? "临时关闭教室 " : "恢复开放教室 ") + rid,
                    "CLASSROOM", rid, "MEDIUM", 0.95,
                    "已核验教室台账与版本 version=" + r.get("version") + "，原因："
                            + (r.get("closeReason") != null ? r.get("closeReason") : "解除临时关闭") + "（IF-A-09）。",
                    p
            ));
        }

        if (proposals.isEmpty()) {
            summary.append("未能从调度指令中匹配到有效楼栋或教室");
            if (!unmatched.isEmpty()) {
                summary.append("（未匹配标识：").append(String.join("、", unmatched)).append("）");
            }
            if (skippedInvalid > 0) {
                summary.append("（忽略 ").append(skippedInvalid).append(" 项缺少布尔启停标志的动作）");
            }
            summary.append("，请明确教学楼号或房间号后重试。");
            return "LOW";
        }
        summary.append(String.format("已解析突发调度指令并匹配台账：生成 %d 项待人工确认变更提案（楼栋 %d 项、教室 %d 项）",
                proposals.size(), buildings.size(), rooms.size()));
        if (!unmatched.isEmpty()) {
            summary.append("；另有未匹配标识：").append(String.join("、", unmatched));
        }
        if (skippedInvalid > 0) {
            summary.append("；已忽略 ").append(skippedInvalid).append(" 项字段不完整动作");
        }
        summary.append("。所有变更均需管理员人工确认后才会生效。");
        return risk;
    }

    private static Optional<String> detectUnsupportedScheduleWindow(AgentModels.AgentRunCommand cmd,
                                                                      String instruction) {
        if (cmd.targetDate() != null) {
            return Optional.of(cmd.targetDate().toString());
        }
        if (cmd.periodPair() != null && !cmd.periodPair().isBlank()) {
            return Optional.of(cmd.periodPair().trim() + "节");
        }
        if (instruction == null || instruction.isBlank()) {
            return Optional.empty();
        }
        Matcher dm = SCHEDULE_DATE_WINDOW_PATTERN.matcher(instruction);
        if (dm.find()) {
            return Optional.of(dm.group(1));
        }
        Matcher pm = SCHEDULE_PERIOD_WINDOW_PATTERN.matcher(instruction);
        if (pm.find()) {
            return Optional.of(pm.group(1));
        }
        return Optional.empty();
    }

    @SuppressWarnings("unchecked")
    private String buildNoticeIngestProposals(Map<String, Object> draft,
                                              Map<String, Map<String, Object>> outputs,
                                              List<AgentModels.AgentActionProposal> proposals,
                                              StringBuilder summary) {
        List<Map<String, Object>> matchedRooms = (List<Map<String, Object>>) draft
                .getOrDefault("matchedRooms", List.of());
        List<String> unmatched = new ArrayList<>((List<String>) draft.getOrDefault("unmatchedTokens", List.of()));
        String buildingId = String.valueOf(draft.get("buildingId"));
        String targetDate = String.valueOf(draft.get("targetDate"));
        String periodPair = String.valueOf(draft.get("periodPair"));
        String scopeConflict = draft.get("scopeBuildingConflict") == null
                ? null : String.valueOf(draft.get("scopeBuildingConflict"));

        // 提案生成前二次校验每个房间归属楼栋，严禁生成楼栋与明细不一致的草稿
        List<Map<String, Object>> verifiedRooms = new ArrayList<>();
        for (Map<String, Object> room : matchedRooms) {
            Object roomBuildingObj = room.get("buildingId");
            String roomBuilding = roomBuildingObj == null ? "" : String.valueOf(roomBuildingObj).trim();
            if (!buildingId.equalsIgnoreCase(roomBuilding)) {
                String rid = room.get("roomId") == null ? String.valueOf(room.get("rawToken"))
                        : String.valueOf(room.get("roomId"));
                unmatched.add(rid + "（归属" + roomBuilding + "，非目标楼栋" + buildingId + "）");
                continue;
            }
            verifiedRooms.add(room);
        }

        if (verifiedRooms.isEmpty()) {
            summary.append(String.format("未能从输入公告中解析出 %s 的有效实体教室（日期 %s、%s 节）",
                    buildingId, targetDate, periodPair));
            if (scopeConflict != null && !scopeConflict.isBlank()) {
                summary.append("；").append(scopeConflict);
            }
            if (!unmatched.isEmpty()) {
                summary.append("，未匹配/跨楼栋项：").append(String.join("、", unmatched));
            }
            summary.append("。请核对所选教学楼或补充文本后重试。");
            return "MEDIUM";
        }

        Map<String, Object> capOut = outputs.getOrDefault(AgentToolRegistry.TOOL_ANALYZE_CAPACITY_DRIFT, Map.of());
        int driftCount = capOut.get("driftCount") instanceof Number n ? n.intValue() : 0;
        boolean hasWarning = !unmatched.isEmpty() || driftCount > 0 || scopeConflict != null;
        String risk = hasWarning ? "MEDIUM" : "LOW";

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("buildingId", buildingId);
        payload.put("targetDate", targetDate);
        payload.put("periodPair", periodPair);
        payload.put("venueCategory", draft.getOrDefault("venueCategory", "公用多媒体"));
        payload.put("rooms", verifiedRooms);

        proposals.add(newProposal(
                "CREATE_NOTICE_DRAFT",
                String.format("生成 %s %s（%s 节）待审公告草稿（%d 间教室）",
                        targetDate, buildingId, periodPair, verifiedRooms.size()),
                "NOTICE", buildingId + ":" + targetDate + ":" + periodPair, risk,
                unmatched.isEmpty() && scopeConflict == null ? 0.94 : 0.80,
                String.format("已从非结构化公告抽取并台账对齐 %d 间教室（未匹配 %d 项，布局容量差 %d 处）；"
                                + "人工确认后将走 IF-A-07a 生成待审草稿（不会跳过终审直接发布）。",
                        verifiedRooms.size(), unmatched.size(), driftCount),
                payload
        ));

        summary.append(String.format("多模态/文本公告解析完成：识别范围 %s %s %s 节，成功对齐 %d 间台账教室",
                targetDate, buildingId, periodPair, verifiedRooms.size()));
        if (scopeConflict != null && !scopeConflict.isBlank()) {
            summary.append("；").append(scopeConflict);
        }
        if (!unmatched.isEmpty()) {
            summary.append("（未匹配疑点：").append(String.join("、", unmatched)).append("）");
        }
        summary.append("，已生成草稿建单提案等待人工确认。");
        return risk;
    }

    @SuppressWarnings("unchecked")
    private String buildPatrolProposals(Map<String, Map<String, Object>> outputs,
                                        List<AgentModels.AgentActionProposal> proposals,
                                        StringBuilder summary) {
        Map<String, Object> queue = outputs.getOrDefault(AgentToolRegistry.TOOL_INSPECT_PENDING_QUEUE, Map.of());
        Map<String, Object> health = outputs.getOrDefault(AgentToolRegistry.TOOL_INSPECT_COLLECTION_HEALTH, Map.of());

        int pendingTotal = queue.get("pendingTotal") instanceof Number n ? n.intValue() : 0;
        int overdueCount = queue.get("overdueCount") instanceof Number n ? n.intValue() : 0;
        int withErrorCount = queue.get("withErrorCount") instanceof Number n ? n.intValue() : 0;
        int failedTasks = health.get("failedTaskCount") instanceof Number n ? n.intValue() : 0;

        boolean hasHighRisk = overdueCount > 0 || withErrorCount > 0 || failedTasks > 0;
        String risk = hasHighRisk ? "HIGH" : (pendingTotal > 0 ? "MEDIUM" : "LOW");

        List<Map<String, Object>> pendingItems = (List<Map<String, Object>>) queue.getOrDefault("items", List.of());
        for (Map<String, Object> item : pendingItems) {
            if (proposals.size() >= MAX_PATROL_NOTICE_PROPOSALS) {
                break;
            }
            String noticeId = String.valueOf(item.get("noticeId"));
            int errCnt = ((Number) item.get("unresolvedErrorCount")).intValue();
            int rev = ((Number) item.get("reviewVersion")).intValue();
            if (errCnt == 0) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("noticeId", noticeId);
                p.put("reviewVersion", rev);
                p.put("comparedNoticeVersion", item.get("comparedNoticeVersion"));
                String confirmTitle = String.format("确认发布待审公告 %s（%s %s %s节）",
                        noticeId, item.get("date"), item.get("buildingId"), item.get("periodPair"));
                proposals.add(newProposal(
                        "CONFIRM_NOTICE",
                        confirmTitle,
                        "NOTICE", noticeId, Boolean.TRUE.equals(item.get("overdue")) ? "HIGH" : "LOW", 0.93,
                        Boolean.TRUE.equals(item.get("overdue"))
                                ? "该公告已超过 60 分钟核验截止时间且无异常行，建议尽快复核确认发布。"
                                : "明细行全部有效，无错误行。",
                        p
                ));
            } else {
                proposals.add(newProposal(
                        "REJECT_NOTICE",
                        String.format("驳回含 %d 行异常的待审公告 %s", errCnt, noticeId),
                        "NOTICE", noticeId, "HIGH", 0.82,
                        "该待审公告含未解决错误行，按 BR-A-008 禁止直接发布；可选择驳回或切至「异常公告诊断」逐行修正。",
                        Map.of("noticeId", noticeId, "reviewVersion", rev)
                ));
            }
        }

        List<Map<String, Object>> failedList = (List<Map<String, Object>>) health
                .getOrDefault("failedTasks", List.of());
        if (!failedList.isEmpty() && proposals.size() < MAX_PATROL_TOTAL_PROPOSALS) {
            Map<String, Object> firstFail = failedList.get(0);
            String tid = String.valueOf(firstFail.get("taskId"));
            String recollectTitle = String.format("登记失败采集任务 %s（%s %s节）人工补传跟进",
                    tid, firstFail.get("buildingId"), firstFail.get("periodPair"));
            Map<String, Object> recollectPayload = Map.of(
                    "taskId", tid,
                    "stage", firstFail.get("stage"),
                    "fallbackStrategy", firstFail.get("fallbackStrategy")
            );
            proposals.add(newProposal(
                    "RECOLLECT_HINT",
                    recollectTitle,
                    "TASK", tid, "HIGH", 0.90,
                    "任务当前阶段=" + firstFail.get("stage") + "，兜底策略=" + firstFail.get("fallbackStrategy")
                            + "，建议前往「教务采集」或「公告核验」人工补传。",
                    recollectPayload
            ));
        }

        summary.append(String.format("全局巡检完成：待审公告 %d 份（逾期 %d 份、含异常行 %d 份），失败采集任务 %d 条。",
                pendingTotal, overdueCount, withErrorCount, failedTasks));
        if (proposals.isEmpty()) {
            summary.append("当前所有公告与采集链路运行健康，无需处置。");
        } else {
            summary.append("已按优先级生成 ").append(proposals.size()).append(" 项待人工确认提案。");
        }
        return risk;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> extractDraftResult(AgentModels.AgentRunCommand cmd,
                                                   AgentModels.PlannerPlan plan,
                                                   AgentModels.AgentPlanContext planCtx,
                                                   Map<String, Map<String, Object>> outputs) {
        Map<String, Object> base = new LinkedHashMap<>();
        Map<String, Object> fallback = rulePlanner.extractNoticeDraftFromText(planCtx);
        base.putAll(fallback);

        Map<String, Object> hintNotice = resolveExtractedNoticeHints(plan.structuredHints());
        String modelBuildingId = null;
        if (hintNotice != null) {
            for (String key : List.of("targetDate", "buildingId", "periodPair", "venueCategory", "extractedRooms")) {
                Object val = hintNotice.get(key);
                if (val != null && !(val instanceof String s && s.isBlank())) {
                    if ("buildingId".equals(key)) {
                        modelBuildingId = String.valueOf(val).trim();
                    }
                    base.put(key, val);
                }
            }
        }
        if (cmd.targetDate() != null) {
            base.put("targetDate", cmd.targetDate().toString());
        }
        String explicitBuildingId = (cmd.buildingId() != null && !cmd.buildingId().isBlank())
                ? cmd.buildingId().trim() : null;
        if (explicitBuildingId != null) {
            base.put("buildingId", explicitBuildingId);
            if (modelBuildingId != null && !explicitBuildingId.equalsIgnoreCase(modelBuildingId)) {
                base.put("scopeBuildingConflict", String.format(
                        "楼栋范围冲突：管理员指定 %s，模型识别为 %s，已按指定楼栋 %s 过滤并请人工核对",
                        explicitBuildingId, modelBuildingId, explicitBuildingId));
            }
        }
        if (cmd.periodPair() != null && !cmd.periodPair().isBlank()) {
            base.put("periodPair", cmd.periodPair().trim());
        }

        String targetBuilding = String.valueOf(base.get("buildingId"));
        Map<String, Object> cat = outputs.getOrDefault(AgentToolRegistry.TOOL_RESOLVE_CLASSROOM_CATALOG, Map.of());
        List<Map<String, Object>> rawMatched = (List<Map<String, Object>>) cat
                .getOrDefault("matchedRooms", List.of());
        List<String> unmatchedTokens = new ArrayList<>((List<String>) cat
                .getOrDefault("unmatchedTokens", List.of()));
        List<Map<String, Object>> validRooms = new ArrayList<>();
        for (Map<String, Object> room : rawMatched) {
            String roomBid = room.get("buildingId") == null ? "" : String.valueOf(room.get("buildingId")).trim();
            if (!targetBuilding.equalsIgnoreCase(roomBid)) {
                String label = room.get("roomId") == null ? String.valueOf(room.get("rawToken"))
                        : String.valueOf(room.get("roomId"));
                unmatchedTokens.add(label + "（归属" + roomBid + "，非目标楼栋" + targetBuilding + "）");
                continue;
            }
            validRooms.add(room);
        }
        base.put("matchedRooms", validRooms);
        base.put("unmatchedTokens", unmatchedTokens);
        return base;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> buildSharedToolArgs(AgentModels.AgentRunCommand cmd,
                                                    AgentModels.PlannerPlan plan,
                                                    AgentModels.AgentPlanContext planCtx) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (cmd.noticeId() != null && !cmd.noticeId().isBlank()) {
            args.put("noticeId", cmd.noticeId().trim());
        }
        if (cmd.targetDate() != null) {
            args.put("targetDate", cmd.targetDate());
        }
        if (cmd.buildingId() != null && !cmd.buildingId().isBlank()) {
            args.put("buildingId", cmd.buildingId().trim());
        }
        if (cmd.periodPair() != null && !cmd.periodPair().isBlank()) {
            args.put("periodPair", cmd.periodPair().trim());
        }
        if (plan.structuredHints() != null) {
            if (plan.structuredHints().containsKey("scheduleActions")) {
                args.put("scheduleActions", plan.structuredHints().get("scheduleActions"));
            }
            Map<String, Object> m = resolveExtractedNoticeHints(plan.structuredHints());
            if (m != null) {
                // 显式表单范围优先，禁止模型识别结果覆盖管理员已选 buildingId / targetDate / periodPair
                if (m.get("buildingId") != null && !String.valueOf(m.get("buildingId")).isBlank()) {
                    args.putIfAbsent("buildingId", String.valueOf(m.get("buildingId")).trim());
                }
                if (m.get("targetDate") != null && !String.valueOf(m.get("targetDate")).isBlank()) {
                    args.putIfAbsent("targetDate", m.get("targetDate"));
                }
                if (m.get("periodPair") != null && !String.valueOf(m.get("periodPair")).isBlank()) {
                    args.putIfAbsent("periodPair", m.get("periodPair"));
                }
                if (m.get("extractedRooms") != null) {
                    args.put("extractedRooms", m.get("extractedRooms"));
                }
            }
        }
        // 当 LLM 仅完成工具规划未返回结构化抽取字段时，自动用本地规则抽取器兜底补齐，防止空结果
        if ("SCHEDULE_PARSE".equals(plan.resolvedMode()) && !args.containsKey("scheduleActions")) {
            args.put("scheduleActions", rulePlanner.extractScheduleActions(planCtx.instruction()));
        }
        if ("NOTICE_INGEST".equals(plan.resolvedMode()) && !args.containsKey("extractedRooms")) {
            Map<String, Object> ruleDraft = rulePlanner.extractNoticeDraftFromText(planCtx);
            args.putIfAbsent("buildingId", ruleDraft.get("buildingId"));
            args.putIfAbsent("targetDate", ruleDraft.get("targetDate"));
            args.putIfAbsent("periodPair", ruleDraft.get("periodPair"));
            args.put("extractedRooms", ruleDraft.get("extractedRooms"));
        }
        return args;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> resolveExtractedNoticeHints(Map<String, Object> hints) {
        if (hints == null || hints.isEmpty()) {
            return null;
        }
        if (hints.get("extractedNotice") instanceof Map<?, ?> nested) {
            Map<String, Object> out = new LinkedHashMap<>();
            nested.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        if (hints.containsKey("extractedRooms") || hints.containsKey("buildingId") || hints.containsKey("targetDate")) {
            return hints;
        }
        return null;
    }

    private void enrichSharedArgs(Map<String, Object> sharedArgs, String toolName, Map<String, Object> output) {
        if (AgentToolRegistry.TOOL_DIAGNOSE_NOTICE_ANOMALIES.equals(toolName)
                && Boolean.TRUE.equals(output.get("found"))) {
            sharedArgs.put("noticeId", output.get("noticeId"));
            sharedArgs.put("buildingId", output.get("buildingId"));
            sharedArgs.put("targetDate", output.get("date"));
            sharedArgs.put("periodPair", output.get("periodPair"));
        }
        if (AgentToolRegistry.TOOL_RESOLVE_CLASSROOM_CATALOG.equals(toolName)
                && output.get("matchedRooms") != null) {
            sharedArgs.put("resolvedRooms", output.get("matchedRooms"));
        }
    }

    private static AgentModels.AgentActionProposal newProposal(String actionType,
                                                               String title,
                                                               String targetType,
                                                               String targetId,
                                                               String riskLevel,
                                                               double confidence,
                                                               String rationale,
                                                               Map<String, Object> payload) {
        return new AgentModels.AgentActionProposal(
                "PROP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT),
                actionType, title, targetType, targetId, riskLevel, confidence, rationale,
                payload, "PENDING_CONFIRM", null, null, null, null
        );
    }

    private static AgentSessionState transit(List<AgentModels.AgentStateTransition> transitions,
                                             AgentSessionState from,
                                             AgentSessionState to,
                                             String event,
                                             String detail) {
        transitions.add(new AgentModels.AgentStateTransition(
                from.name(), to.name(), event, ApiTimeFormat.format(Instant.now()), detail));
        return to;
    }

    private void writeAudit(String category, String actionType, String targetType, String targetId,
                            String noticeId, String taskId, int resultCode,
                            AuthContext.Principal principal, Object afterObj) {
        try {
            ResourceAuditLogEntity logEntity = new ResourceAuditLogEntity();
            logEntity.setAuditId(UUID.randomUUID().toString());
            logEntity.setEventCategory(category);
            logEntity.setActionType(actionType);
            logEntity.setTargetType(targetType);
            logEntity.setTargetId(targetId);
            logEntity.setNoticeId(noticeId);
            logEntity.setTaskId(taskId);
            logEntity.setAfterSnapshot(objectMapper.writeValueAsString(afterObj));
            logEntity.setResultCode(resultCode);
            logEntity.setOperatorId(principal.operatorId());
            logEntity.setOperatorRole("RESOURCE_ADMIN");
            logEntity.setTraceId(principal.traceId() != null ? principal.traceId() : UUID.randomUUID().toString());
            logEntity.setClientIp(principal.clientIp() != null ? principal.clientIp() : "127.0.0.1");
            auditLogRepository.save(logEntity);
        } catch (Exception ex) {
            throw new IllegalStateException("写入 Agent 审计日志失败", ex);
        }
    }

    private void requireAgentEnabled() {
        if (properties.getAgent() != null && !properties.getAgent().isEnabled()) {
            throw new BizException(ErrorCode.FORBIDDEN, "模块 A 智能核验助手已通过配置禁用");
        }
    }

    private static AuthContext.Principal requireAdmin() {
        AuthContext.Principal p = AuthContext.get();
        if (p == null || !p.hasRole("RESOURCE_ADMIN")) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅 RESOURCE_ADMIN 可使用模块 A 智能核验助手（40301）");
        }
        return p;
    }

    private static String normalizeMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return "AUTO";
        }
        return raw.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizePlannerPref(String raw) {
        if (raw == null || raw.isBlank()) {
            return "AUTO";
        }
        String u = raw.trim().toUpperCase(Locale.ROOT);
        return ("LLM".equals(u) || "RULES".equals(u)) ? u : "AUTO";
    }

    private static long elapsedMs(long startNs) {
        return Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
    }

    private static String summarizeMap(Map<String, Object> map, int maxLen) {
        if (map == null || map.isEmpty()) {
            return "{}";
        }
        String text = map.toString();
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }
}
