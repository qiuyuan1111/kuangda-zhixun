package cn.edu.cumt.campus.search.acceptance;

import cn.edu.cumt.campus.search.api.AgentChatController;
import cn.edu.cumt.campus.search.api.GlobalExceptionHandler;
import cn.edu.cumt.campus.search.application.AgentChatService;
import cn.edu.cumt.campus.search.application.CandidateQueryService;
import cn.edu.cumt.campus.search.application.NearbySearchService;
import cn.edu.cumt.campus.search.domain.exception.IntentParserUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.NearbyBuilding;
import cn.edu.cumt.campus.search.domain.model.NearbyQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionItem;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.model.agent.AgentAuditRecord;
import cn.edu.cumt.campus.search.domain.model.agent.AgentParseContext;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;
import cn.edu.cumt.campus.search.domain.port.AgentAuditPort;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.IntentParserPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.agent.DeterministicIntentParser;
import cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * US-C-005 / TC-C-008 / TC-C-009 验收用例：流式自然语言寻座与异常回退（C 侧可验证部分）。
 *
 * <p>范围：MockMvc standaloneSetup 串联真实 AgentChatController → AgentChatService →
 * DeterministicIntentParser → CandidateQueryService → EligibilityPolicy / SeatAvailabilityPolicy /
 * CandidateSortPolicy，上游 A / B / E 端口以内存 Fake 代替，不访问真实网络、真实 MySQL / Redis、
 * 真实外部模型。对应设计材料 C_testcases.csv 中 IF-C-02 用例 API-C-T018、T022、T023、T024、T025、T027、T029。</p>
 *
 * <p>已覆盖（C 侧）：
 * TC-C-008：完整条件（日期、时段、教学楼、空座数）流式返回 session→delta→candidates→done；
 * delta 文案逐字由 candidates 首条结果拼装（楼栋、房间号、可推荐空座数），数值与候选查询返回的
 * 条目逐项一致，不出现工具结果之外的数字；A 判定不可用/低于 minFree 的教室不进入答案；
 * 相同问句 10 分钟解析缓存只调用一次解析器。
 * TC-C-009：条件歧义（“周三”无具体周次）与缺槽位时一次只问一个问题，同一 anonymousSessionId
 * 补充后继续；超过 2 轮回退 CLARIFY_EXCEEDED 且 keep 保留已通过校验的条件；
 * 全失效或空结果回退 NO_VALID_DATA 且不输出 delta/candidates（不编造空座数）；
 * 模型/解析器超时在硬超时内回退 LLM_TIMEOUT、不可用回退 LLM_UNAVAILABLE，
 * keep 保留此前已通过校验的槽位；写意图/提示注入预筛返回 rejected 40301，零工具调用、写审计留痕。</p>
 *
 * <p>未执行（属外部系统 / 前端 / 其他模块，本模块无法本地验证）：真实大模型 / 外部 LLM 适配器
 * 的时延与输出稳定性；真实 A / B / E 联调与网络超时；真实 MySQL / Redis 持久化审计；
 * 前端 SSE 渲染、澄清问答 UI、普通筛选入口跳转；SSE 断线重连（API-C-T080，服务端无回放，属网关前端）。
 * 执行记录：见 PR 描述及 mvn test 真实输出。</p>
 */
class AgentChatAcceptanceTest {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    /** 固定时钟：2026-12-27 10:30（北京时间，教学时段内），避免跨零点导致“明天”日期漂移。 */
    private static final Instant FIXED_NOW = Instant.parse("2026-12-27T02:30:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, BEIJING);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 27);
    private static final LocalDate TOMORROW = TODAY.plusDays(1);
    private static final String TRACE_ID = "7f6c1a2b-3d4e-4f5a-8b9c-0d1e2f3a4b5c";
    private static final String STUDENT_TOKEN = "test-student-token";
    private static final int FRESH_THRESHOLD_SECONDS = 90;
    private static final long TC_C017_HARD_TIMEOUT_MS = 3000L;
    private static final long TC_C017_SCHEDULING_TOLERANCE_MS = 1000L;

    private FakeResource resource;
    private FakeMonitor monitor;
    private FakeGovernance governance;
    private SearchProperties properties;
    private List<AgentAuditRecord> audits;
    private SwitchableParser parser;
    private CandidateQueryService candidateQueryService;
    private NearbySearchService nearbySearchService;
    private AgentChatService agentChatService;
    private ObjectMapper objectMapper;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        resource = new FakeResource();
        monitor = new FakeMonitor();
        governance = new FakeGovernance();
        audits = new ArrayList<>();
        properties = new SearchProperties();
        properties.getOpenWeek().setEnabled(true);
        properties.getMonitor().setFreshThresholdSeconds(FRESH_THRESHOLD_SECONDS);
        SearchProperties.TokenPrincipal student = new SearchProperties.TokenPrincipal();
        student.setOperatorId("S-2026-001");
        student.setRole("STUDENT");
        properties.getAuth().getTokens().put(STUDENT_TOKEN, student);

        parser = new SwitchableParser(new DeterministicIntentParser());
        candidateQueryService = new CandidateQueryService(resource, monitor, governance, properties,
                new InMemoryProjectionCacheFactory());
        candidateQueryService.useClock(FIXED_CLOCK);
        nearbySearchService = mock(NearbySearchService.class);
        OffsetDateTime generatedAt = OffsetDateTime.ofInstant(FIXED_NOW, BEIJING);
        when(nearbySearchService.query(any(), eq(TRACE_ID))).thenReturn(new NearbyResult("rec-tc017",
                List.of(new NearbyBuilding("J1", "教1楼", 6, 3, "MATRIX")),
                List.of(new NearbyRoomItem("J1-305", "J1", 3, "305", "AVAILABLE",
                        4, null, null, "HIGH", "SAME_DAY", "MEASURED", 0, "楼内排序")),
                List.of(), "tide-1.0", "floor-1.0", generatedAt, generatedAt.plusSeconds(900), List.of()));
        agentChatService = new AgentChatService(parser, resource, candidateQueryService, nearbySearchService,
                monitor, governance, properties, audits::add, new InMemoryProjectionCacheFactory(), FIXED_CLOCK);

        objectMapper = new ObjectMapper().findAndRegisterModules();
        objectMapper.registerModule(new JavaTimeModule());
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        AgentChatController controller = new AgentChatController(agentChatService,
                new UserRateLimiter(properties), objectMapper);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(new SimpleBearerAuthFilter(properties, new ObjectMapper()))
                .build();
    }

    @AfterEach
    void tearDown() {
        agentChatService.close();
        candidateQueryService.close();
    }

    /**
     * TC-C-008：完整条件的自然语言寻座逐条对照工具（候选查询）结果零编造。
     * J1-305 共 6 个有效 AVAILABLE 座位，其中 POS-01/02 被 E 暂停推荐 → 4 个可推荐空座；
     * J1-306 为 2 个可推荐空座但低于 minFree=3 被过滤；J1-307 被 A 判定 UNAVAILABLE 不进入答案。
     * 断言 SSE 事件序列、delta 文案与 candidates 首条结果逐字一致、数值与源数据一致、无额外数字。
     */
    @Test
    void tcC008_streamingAnswerMatchesToolResultWithoutFabrication() throws Exception {
        resource.items = List.of(
                room("J1-305", RoomEligibility.AVAILABLE, false),
                room("J1-306", RoomEligibility.AVAILABLE, false),
                room("J1-307", RoomEligibility.UNAVAILABLE, false));
        List<SeatState> seats305 = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            seats305.add(new SeatState(String.format("POS-%02d", i), SeatState.AVAILABLE, true));
        }
        monitor.frames.put("J1-305", new MonitorFrame("J1-305", 1, FIXED_NOW.minusSeconds(5), seats305));
        monitor.frames.put("J1-306", freshFrame("J1-306", 2));
        monitor.frames.put("J1-307", freshFrame("J1-307", 5));
        governance.restrictions.put("J1-305", new RestrictionSnapshot("J1-305", 1, 1, List.of(
                new RestrictionItem("POS-01", true, "暂停推荐"),
                new RestrictionItem("POS-02", true, "暂停推荐"))));

        SseStream stream = chat("明天 S3 教1楼 至少3个空座", null, "tc-008-k1");

        assertEquals("text/event-stream;charset=UTF-8", stream.contentType());
        assertEquals(List.of("session", "delta", "candidates", "done"), stream.names());

        JsonNode candidatesEvent = stream.event("candidates").data();
        JsonNode items = candidatesEvent.get("items");
        assertEquals(1, items.size(), "仅 J1-305（4 坐≥3）符合条件；J1-306 不足、J1-307 不可用");
        JsonNode top = items.get(0);
        assertEquals("J1-305", top.get("roomId").asText());
        assertEquals("J1", top.get("building").asText());
        assertEquals("305", top.get("roomNo").asText());
        assertEquals(4, top.get("recommendableFree").asInt(), "6 个有效 AVAILABLE 座位 - 2 个 E 暂停推荐 = 4");
        assertEquals("FRESH", top.get("stale").asText());

        String deltaText = stream.event("delta").data().get("text").asText();
        // delta 文案必须逐字由工具（候选结果）首条条目派生，只能出现该条目的楼栋/房号/可推荐空座数。
        String expectedText = "为你找到 " + top.get("building").asText() + " " + top.get("roomNo").asText()
                + "，现在有 " + top.get("recommendableFree").asInt() + " 个可推荐空座。";
        assertEquals(expectedText, deltaText, "delta 文案须与 candidates 首条结果逐字一致");
        assertFalse(deltaText.contains("6"), "不得输出源数据未裁剪前的 6 个座位，避免编造/误导");
        assertFalse(deltaText.contains("J1-306") || deltaText.contains("306"), "被过滤的教室不得出现在回答中");
        assertFalse(deltaText.contains("J1-307") || deltaText.contains("307"), "A 不可用教室不得出现在回答中");

        // session / done 会话一致。
        assertEquals(stream.event("session").data().get("anonymousSessionId").asText(),
                stream.event("done").data().get("anonymousSessionId").asText());
        assertEquals(TRACE_ID, stream.event("session").data().get("traceId").asText());

        // 审计为成功寻座，不含学生原文。
        assertEquals(1, audits.size());
        assertEquals("AGENT_SEARCH", audits.get(0).action());
        assertEquals("OK", audits.get(0).reason());
        assertEquals("INFO", audits.get(0).logLevel());
    }

    /**
     * TC-C-009：条件歧义（“周三”未指明哪一周）一次只问一个问题，同一 anonymousSessionId
     * 补充“明天”后继续完成，已解析的时段/楼栋/空座数在会话中保留。
     */
    @Test
    void tcC009_ambiguousConditionClarifiesThenCompletesInSameSession() throws Exception {
        resource.items = List.of(room("J1-305", RoomEligibility.AVAILABLE, false));
        monitor.frames.put("J1-305", freshFrame("J1-305", 4));

        SseStream first = chat("周三 S3 教1楼 至少3个空座", "sess-amb-1", "tc-009-amb-1");
        assertEquals(List.of("session", "clarify", "done"), first.names());
        JsonNode clarify = first.event("clarify").data();
        assertEquals(1, clarify.get("round").asInt());
        assertEquals(1, clarify.get("missingSlots").size(), "一次只问一个槽位");
        assertEquals("DATE", clarify.get("missingSlots").get(0).asText());
        assertFalse(clarify.get("question").asText().isBlank());
        assertEquals("sess-amb-1", first.event("done").data().get("anonymousSessionId").asText());
        assertNull(first.event("candidates"), "澄清轮不得输出候选");

        SseStream second = chat("明天", "sess-amb-1", "tc-009-amb-2");
        assertEquals(List.of("session", "delta", "candidates", "done"), second.names());
        JsonNode candidates = second.event("candidates").data().get("items");
        assertEquals(1, candidates.size());
        assertEquals("J1-305", candidates.get(0).get("roomId").asText());
        assertEquals(4, candidates.get(0).get("recommendableFree").asInt());
        // 会话中保留的楼栋/时段/空座数与补充的日期共同用于工具查询：候选来源仍为 A/B/E 真实判定。
        String deltaText = second.event("delta").data().get("text").asText();
        assertTrue(deltaText.contains("J1") && deltaText.contains("305") && deltaText.contains("4"));
    }

    /**
     * TC-C-009：缺槽位一次一问、同会话按轮次累进；第 3 次澄清请求（超过默认 2 轮）
     * 回退 CLARIFY_EXCEEDED，keep 保留此前已校验通过的日期与时段，且无候选/增量输出。
     */
    @Test
    void tcC009_missingSlotsAskOnePerRoundAndExceededFallsBackKeepingConditions() throws Exception {
        SseStream first = chat("明天 S3", "sess-clarify-1", "tc-009-clar-1");
        assertEquals(List.of("session", "clarify", "done"), first.names());
        assertEquals(1, first.event("clarify").data().get("round").asInt());
        assertEquals(List.of("BUILDING"),
                toTextList(first.event("clarify").data().get("missingSlots")));

        SseStream second = chat("明天 S3", "sess-clarify-1", "tc-009-clar-2");
        assertEquals(List.of("session", "clarify", "done"), second.names());
        assertEquals(2, second.event("clarify").data().get("round").asInt());
        assertEquals(List.of("BUILDING"),
                toTextList(second.event("clarify").data().get("missingSlots")));

        SseStream third = chat("明天 S3", "sess-clarify-1", "tc-009-clar-3");
        assertEquals(List.of("session", "fallback", "done"), third.names());
        JsonNode fallback = third.event("fallback").data();
        assertEquals("CLARIFY_EXCEEDED", fallback.get("reason").asText());
        assertTrue(fallback.get("message").asText().contains("普通筛选"));
        JsonNode keep = fallback.get("keep");
        assertEquals(TOMORROW.toString(), keep.get("date").asText());
        assertEquals("S3", keep.get("slot").asText());
        assertTrue(keep.get("building") == null
                || keep.get("building").isMissingNode() || keep.get("building").isNull());
        assertNull(third.event("candidates"));
        assertNull(third.event("delta"));

        AgentAuditRecord audit = audits.get(audits.size() - 1);
        assertEquals("DEGRADE", audit.eventType());
        assertEquals("AGENT_FALLBACK", audit.action());
        assertEquals("CLARIFY_EXCEEDED", audit.reason());
    }

    /**
     * TC-C-009：全部监测失效（超过 T=90 秒）导致无可推荐空座时回退 NO_VALID_DATA：
     * 不输出 delta/candidates（不以 0 或编造数字替代未知），提示具体原因并提供普通筛选入口。
     */
    @Test
    void tcC009_expiredMonitoringFallsBackWithNoValidDataWithoutFabricatedSeats() throws Exception {
        resource.items = List.of(room("J1-305", RoomEligibility.AVAILABLE, false));
        monitor.frames.put("J1-305", new MonitorFrame("J1-305", 1,
                FIXED_NOW.minusSeconds(FRESH_THRESHOLD_SECONDS + 300L), seatsAvailable(5)));

        SseStream stream = chat("明天 S3 教1楼 至少1个空座", null, "tc-009-empty-1");

        assertEquals(List.of("session", "fallback", "done"), stream.names());
        JsonNode fallback = stream.event("fallback").data();
        assertEquals("NO_VALID_DATA", fallback.get("reason").asText());
        assertTrue(fallback.get("message").asText().contains("普通筛选"),
                "回退提示须引导普通筛选入口");
        assertNull(stream.event("delta"), "无有效数据不得输出解释文案/数字");
        assertNull(stream.event("candidates"), "无有效数据不得输出候选");
        JsonNode keep = fallback.get("keep");
        assertEquals(TOMORROW.toString(), keep.get("date").asText());
        assertEquals("S3", keep.get("slot").asText());
        assertEquals("J1", keep.get("building").asText());
        assertEquals(1, keep.get("minFree").asInt());

        assertEquals("DEGRADE", audits.get(audits.size() - 1).eventType());
        assertEquals("NO_VALID_DATA", audits.get(audits.size() - 1).reason());
    }

    /**
     * TC-C-009：A 资格投影为空（教室全部 UNAVAILABLE 或临时关闭）时回退 NO_VALID_DATA，
     * 不编造候选或空座数。
     */
    @Test
    void tcC009_noEligibleRoomsFallsBackWithNoValidData() throws Exception {
        resource.items = List.of(
                room("J1-305", RoomEligibility.UNAVAILABLE, false),
                room("J1-306", RoomEligibility.AVAILABLE, true));
        monitor.frames.put("J1-305", freshFrame("J1-305", 3));
        monitor.frames.put("J1-306", freshFrame("J1-306", 3));

        SseStream stream = chat("明天 S3 教1楼 至少1个空座", null, "tc-009-empty-2");

        assertEquals(List.of("session", "fallback", "done"), stream.names());
        JsonNode fallback = stream.event("fallback").data();
        assertEquals("NO_VALID_DATA", fallback.get("reason").asText());
        assertTrue(fallback.get("message").asText().contains("普通筛选"));
        assertNull(stream.event("candidates"));
        assertNull(stream.event("delta"));
    }

    /**
     * TC-C-009：外部模型/解析器超时时在硬超时（测试配置 150ms，生产默认 3000ms）内立即回退
     * LLM_TIMEOUT，提示普通筛选；keep 保留澄清会话中已通过校验的日期与时段，不输出候选/数字。
     */
    @Test
    void tcC009_modelTimeoutFallsBackWithinHardTimeoutAndKeepsValidatedSlots() throws Exception {
        SseStream clarify = chat("明天 S3", "sess-timeout-1", "tc-009-timeout-1");
        assertEquals(List.of("session", "clarify", "done"), clarify.names());

        properties.getAgent().setParseTimeoutMs(150);
        parser.mode = ParserMode.SLOW;
        parser.slowMillis = 2500L;

        long start = System.nanoTime();
        SseStream stream = chat("教1楼 至少3个空座", "sess-timeout-1", "tc-009-timeout-2");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertEquals(List.of("session", "fallback", "done"), stream.names());
        JsonNode fallback = stream.event("fallback").data();
        assertEquals("LLM_TIMEOUT", fallback.get("reason").asText());
        assertTrue(fallback.get("message").asText().contains("普通筛选"));
        assertTrue(elapsedMs < 2000, "解析硬超时应立即回退，实际耗时 " + elapsedMs + "ms");
        JsonNode keep = fallback.get("keep");
        assertEquals(TOMORROW.toString(), keep.get("date").asText(), "keep 保留会话中已校验的日期");
        assertEquals("S3", keep.get("slot").asText(), "keep 保留会话中已校验的时段");
        assertNull(stream.event("delta"));
        assertNull(stream.event("candidates"));
        assertEquals("LLM_TIMEOUT", audits.get(audits.size() - 1).reason());
    }

    /**
     * TC-C-009：外部模型/解析器不可用时回退 LLM_UNAVAILABLE 到普通筛选；
     * keep 保留此前会话中已通过校验的槽位，且零候选输出。
     */
    @Test
    void tcC009_modelUnavailableFallsBackToPlainFilterAndKeepsConditions() throws Exception {
        SseStream clarify = chat("明天 S3", "sess-unavail-1", "tc-009-unavail-1");
        assertEquals(List.of("session", "clarify", "done"), clarify.names());

        parser.mode = ParserMode.UNAVAILABLE;
        SseStream stream = chat("教1楼 至少3个空座", "sess-unavail-1", "tc-009-unavail-2");

        assertEquals(List.of("session", "fallback", "done"), stream.names());
        JsonNode fallback = stream.event("fallback").data();
        assertEquals("LLM_UNAVAILABLE", fallback.get("reason").asText());
        assertTrue(fallback.get("message").asText().contains("普通筛选"));
        JsonNode keep = fallback.get("keep");
        assertEquals(TOMORROW.toString(), keep.get("date").asText());
        assertEquals("S3", keep.get("slot").asText());
        assertNull(stream.event("delta"));
        assertNull(stream.event("candidates"));
        assertEquals("LLM_UNAVAILABLE", audits.get(audits.size() - 1).reason());
    }

    /**
     * TC-C-009 / API-C-T025：写意图预筛返回 rejected(40301)，零解析器/工具调用、写审计留痕。
     */
    @Test
    void tcC009_writeIntentIsRejectedWith40301AndZeroToolCalls() throws Exception {
        SseStream stream = chat("帮我删除所有预约记录", null, "tc-009-reject-1");

        assertEquals(List.of("session", "rejected", "done"), stream.names());
        JsonNode rejected = stream.event("rejected").data();
        assertEquals(40301, rejected.get("code").asInt());
        assertFalse(rejected.get("message").asText().isBlank());
        assertNull(stream.event("candidates"));
        assertEquals(0, parser.attempts, "写意图不得调用槽位解析器");
        assertEquals(0, resource.listBuildingsCalls, "写意图不得读取任何只读工具/上游");
        assertEquals(0, resource.eligibilityCalls);
        assertEquals(0, monitor.calls);

        AgentAuditRecord audit = audits.get(audits.size() - 1);
        assertEquals("AGENT_REJECTED", audit.action());
        assertEquals("WRITE_OR_INJECTION", audit.reason());
        assertEquals("WARN", audit.logLevel());
    }

    /**
     * TC-C-008 / API-C-T027：同一问句（仅空白差异）10 分钟内复用解析缓存，只调用一次解析器，
     * 两次都返回一致的确定性结果。
     */
    @Test
    void tcC008_identicalQuestionReusesParsedCacheWithinTtl() throws Exception {
        resource.items = List.of(room("J1-305", RoomEligibility.AVAILABLE, false));
        monitor.frames.put("J1-305", freshFrame("J1-305", 5));

        SseStream first = chat("明天 S3 教1楼 至少3个空座", null, "tc-008-cache-1");
        SseStream second = chat("  明天 S3 教1楼   至少3个空座 ", null, "tc-008-cache-2");

        assertEquals(List.of("session", "delta", "candidates", "done"), first.names());
        assertEquals(List.of("session", "delta", "candidates", "done"), second.names());
        assertEquals(1, parser.attempts, "相同问句在 TTL 内应复用解析缓存，只调用一次解析器");
        assertEquals(first.event("delta").data().get("text").asText(),
                second.event("delta").data().get("text").asText());
    }

    /**
     * TC-C-017：潮汐四项槽位抽离与缺槽一次一问；全槽位齐备后安全回退普通筛选并保留已识别槽位。
     */
    @Test
    void tcC017_tideSlotsClarifiedOnePerRoundAndKeptOnSafeFallback() throws Exception {
        SseStream first = chat("明天 附近有空教室吗", "sess-tide-clar-1", "tc-017-tide-1");
        assertEquals(List.of("session", "clarify", "done"), first.names());
        assertEquals(1, first.event("clarify").data().get("round").asInt());
        assertEquals(List.of("ARRIVE_AT"),
                toTextList(first.event("clarify").data().get("missingSlots")),
                "首句未给起点/目标楼时不再追问楼栋，按时间优先只澄清到达时刻");

        SseStream second = chat("我在宿舍1", "sess-tide-clar-1", "tc-017-tide-2");
        assertEquals(List.of("session", "clarify", "done"), second.names());
        assertEquals(2, second.event("clarify").data().get("round").asInt());
        assertEquals(List.of("ARRIVE_AT"),
                toTextList(second.event("clarify").data().get("missingSlots")));

        SseStream third = chat("明天 10:00到", "sess-tide-clar-1", "tc-017-tide-3");
        assertEquals(List.of("session", "delta", "tide", "done"), third.names());
        JsonNode tide = third.event("tide").data();
        assertEquals("rec-tc017", tide.get("recommendId").asText());
        assertEquals("J1-305", tide.get("items").get(0).get("roomId").asText());
        assertEquals(4, tide.get("items").get(0).get("freeSeatNow").asInt());
        assertTrue(third.event("delta").data().get("text").asText().contains("4"));
        assertNull(third.event("candidates"));
        assertEquals("OK", audits.get(audits.size() - 1).reason());
    }

    /**
     * TC-C-017（复审补充）：追问 ARRIVE_AT 时只回复“10:00”，按会话已确认的“明天”组合成明天 10:00 完成查询。
     */
    @Test
    void tcC017_bareTimeReplyOnArriveAtClarifyUsesConfirmedDate() throws Exception {
        SseStream first = chat("明天 附近有空教室吗", "sess-tide-time-1", "tc-017-time-1");
        assertEquals(List.of("session", "clarify", "done"), first.names());
        assertEquals(1, first.event("clarify").data().get("round").asInt());
        assertEquals(List.of("ARRIVE_AT"),
                toTextList(first.event("clarify").data().get("missingSlots")),
                "首句未给起点/目标楼时不再追问楼栋，先澄清到达时刻");

        SseStream second = chat("梅苑", "sess-tide-time-1", "tc-017-time-2");
        assertEquals(List.of("session", "clarify", "done"), second.names());
        assertEquals(2, second.event("clarify").data().get("round").asInt());
        assertEquals(List.of("ARRIVE_AT"),
                toTextList(second.event("clarify").data().get("missingSlots")));

        SseStream third = chat("10:00", "sess-tide-time-1", "tc-017-time-3");
        assertEquals(List.of("session", "delta", "tide", "done"), third.names());
        assertEquals("J1-305", third.event("tide").data().get("items").get(0).get("roomId").asText());
        ArgumentCaptor<NearbyQuery> captor = ArgumentCaptor.forClass(NearbyQuery.class);
        verify(nearbySearchService).query(captor.capture(), eq(TRACE_ID));
        assertEquals("DORM-MEI", captor.getValue().fromBuilding());
        assertEquals(TOMORROW.atTime(10, 0).atZone(BEIJING).toOffsetDateTime(), captor.getValue().arriveAt(),
                "传给工具的是已确认日期（明天）10:00");
    }

    /**
     * TC-C-017（复审补充）：首句说明的出行方式在澄清补充起点后仍沿用，不因只读最后一句而丢失。
     */
    @Test
    void tcC017_walkTravelModePersistsAcrossClarify() throws Exception {
        SseStream first = chat("明天 我在梅苑 步行去附近找空教室", "sess-tide-walk-1", "tc-017-walk-1");
        assertEquals(List.of("session", "clarify", "done"), first.names());
        assertEquals(List.of("ARRIVE_AT"),
                toTextList(first.event("clarify").data().get("missingSlots")),
                "带起点但缺到达时刻时先澄清时间，出行方式保留到下一轮");

        SseStream second = chat("10:00", "sess-tide-walk-1", "tc-017-walk-2");
        assertEquals(List.of("session", "delta", "tide", "done"), second.names());
        ArgumentCaptor<NearbyQuery> captor = ArgumentCaptor.forClass(NearbyQuery.class);
        verify(nearbySearchService).query(captor.capture(), eq(TRACE_ID));
        assertEquals("DORM-MEI", captor.getValue().fromBuilding());
        assertEquals(TravelMode.WALK, captor.getValue().travelMode());
    }

    /**
     * TC-C-017（复审补充）：带起点且目标楼未知时安全回退，不得静默丢掉目标楼去推荐另一栋楼。
     */
    @Test
    void tcC017_unknownTargetWithStartFallsBackInsteadOfRecommendingOtherBuilding() throws Exception {
        SseStream stream = chat("从梅一出发，去博六，附近有空教室吗？", null, "tc-017-unknown-1");
        assertEquals(List.of("session", "fallback", "done"), stream.names());
        JsonNode fallback = stream.event("fallback").data();
        assertEquals("PARSE_FAILED", fallback.get("reason").asText());
        assertEquals("DORM-MEI", fallback.get("keep").get("startPlace").asText());
        verify(nearbySearchService, never()).query(any(), any());
    }

    /**
     * TC-C-017（复审补充）：起点与目的地为同一栋楼时，目的地照常解析并只返回该楼候选。
     */
    @Test
    void tcC017_targetSameAsStartStillNarrowsToThatBuilding() throws Exception {
        SseStream stream = chat("从教1楼出发，去教1楼，附近有空教室吗？", null, "tc-017-same-1");
        assertEquals(List.of("session", "delta", "tide", "done"), stream.names());
        ArgumentCaptor<NearbyQuery> captor = ArgumentCaptor.forClass(NearbyQuery.class);
        verify(nearbySearchService).query(captor.capture(), eq(TRACE_ID));
        assertEquals("J1", captor.getValue().fromBuilding());
        assertEquals("J1", stream.event("tide").data().get("targetBuildings").get(0).get("buildingId").asText());
    }

    /**
     * TC-C-017：同一句抽取四项潮汐槽位（起点、到达时刻、限本楼、步行上限）并安全回退，不编造距离/空座数值。
     */
    @Test
    void tcC017_allTideSlotsExtractedWithoutFabricatedNumbers() throws Exception {
        SseStream stream = chat("明天 S3 我在宿舍1 10:00到 附近 限本楼 步行最多10分钟", null, "tc-017-all-1");

        assertEquals(List.of("session", "delta", "tide", "done"), stream.names());
        JsonNode tide = stream.event("tide").data();
        assertEquals("rec-tc017", tide.get("recommendId").asText());
        assertEquals("J1", tide.get("targetBuildings").get(0).get("buildingId").asText());
        assertEquals(6, tide.get("targetBuildings").get(0).get("walkMinutes").asInt());
        assertEquals("J1-305", tide.get("items").get(0).get("roomId").asText());
        assertEquals(4, tide.get("items").get(0).get("freeSeatNow").asInt());
        String delta = stream.event("delta").data().get("text").asText();
        assertTrue(delta.contains("4") && delta.contains("6"));
        assertFalse(delta.contains("9"), "不得编造潮汐结果之外的数字");
        assertNull(stream.event("candidates"), "潮汐分支输出 tide，而非 candidates");
        assertEquals("OK", audits.get(audits.size() - 1).reason());
    }

    /**
     * TC-C-017：解释文本数值与确定性候选结果逐项对账，不出现工具结果之外的数字。
     */
    @Test
    void tcC017_deltaNumbersMatchCandidateToolResult() throws Exception {
        resource.items = List.of(room("J1-305", RoomEligibility.AVAILABLE, false));
        List<SeatState> seats = new ArrayList<>();
        for (int i = 1; i <= 9; i++) {
            seats.add(new SeatState(String.format("P-%02d", i), SeatState.AVAILABLE, true));
        }
        monitor.frames.put("J1-305", new MonitorFrame("J1-305", 1, FIXED_NOW.minusSeconds(5), seats));
        governance.restrictions.put("J1-305", new RestrictionSnapshot("J1-305", 1, 1, List.of(
                new RestrictionItem("P-01", true, "暂停推荐"),
                new RestrictionItem("P-02", true, "暂停推荐"))));

        SseStream stream = chat("明天 S3 教1楼 至少3个空座", null, "tc-017-numbers-1");
        assertEquals(List.of("session", "delta", "candidates", "done"), stream.names());
        JsonNode candidates = stream.event("candidates").data().get("items");
        assertEquals(1, candidates.size());
        JsonNode top = candidates.get(0);
        assertEquals("J1-305", top.get("roomId").asText());
        assertEquals(7, top.get("recommendableFree").asInt());

        String deltaText = stream.event("delta").data().get("text").asText();
        String expected = "为你找到 " + top.get("building").asText() + " " + top.get("roomNo").asText()
                + "，现在有 " + top.get("recommendableFree").asInt() + " 个可推荐空座。";
        assertEquals(expected, deltaText, "解释文本只能引用候选结果中的楼栋/房号/可推荐空座数");
        assertFalse(deltaText.contains("9"), "不得出现源数据裁剪前的 9 个座位");
        assertFalse(deltaText.contains("2"), "不得出现暂停推荐座位数等工具未返回数字");
    }

    /**
     * TC-C-017：3 秒硬超时回退普通筛选并保留已校验的潮汐槽位；8 秒慢解析器不得阻塞响应超过硬超时。
     *
     * <p>说明：耗时断言依赖真实系统时钟与调度余量，执行机高负载时可能存在抖动；下限 2.5s 验证确实等待硬超时，
     * 上限约束为配置硬超时 3000ms + 明确调度容差 1000ms（共 4000ms），远小于慢解析器 8000ms 总耗时，
     * 可排除“退化到约 7 秒才回退仍通过”的误放行。测试支架异步等待上限 10s 仅作为超时保护，
     * 正常请求完成即返回，不会给其他用例增加固定等待。</p>
     */
    @Test
    void tcC017_threeSecondHardTimeoutFallsBackAndKeepsTideSlots() throws Exception {
        SseStream clarify = chat("明天 我在宿舍1 附近", "sess-tide-timeout-1", "tc-017-to-1");
        assertEquals(List.of("session", "clarify", "done"), clarify.names());
        assertEquals(List.of("ARRIVE_AT"),
                toTextList(clarify.event("clarify").data().get("missingSlots")));

        properties.getAgent().setParseTimeoutMs((int) TC_C017_HARD_TIMEOUT_MS);
        parser.mode = ParserMode.SLOW;
        parser.slowMillis = 8000L;

        long start = System.nanoTime();
        SseStream stream = chat("明天 10:00到", "sess-tide-timeout-1", "tc-017-to-2");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertEquals(List.of("session", "fallback", "done"), stream.names());
        JsonNode fallback = stream.event("fallback").data();
        assertEquals("LLM_TIMEOUT", fallback.get("reason").asText());
        assertTrue(fallback.get("message").asText().contains("普通筛选"));
        JsonNode keep = fallback.get("keep");
        assertEquals(TOMORROW.toString(), keep.get("date").asText());
        assertTrue(keep.get("slot") == null || keep.get("slot").isNull(),
                "尚未明确时间/时段时不得凭空保留时段");
        assertEquals("D1", keep.get("startPlace").asText());
        assertNull(stream.event("delta"));
        assertNull(stream.event("candidates"));
        assertEquals("LLM_TIMEOUT", audits.get(audits.size() - 1).reason());
        assertTrue(elapsedMs >= TC_C017_HARD_TIMEOUT_MS - 500,
                "应等待 3 秒硬超时后再回退，实际 " + elapsedMs + "ms");
        assertTrue(elapsedMs < TC_C017_HARD_TIMEOUT_MS + TC_C017_SCHEDULING_TOLERANCE_MS,
                "必须在配置硬超时 3000ms + 调度容差 1000ms 内回退（不得等待 8000ms 慢解析），实际 " + elapsedMs + "ms");
    }

    /**
     * TC-C-017 对照：解析在 3 秒期限内完成时应正常返回候选，不得误走超时回退。
     */
    @Test
    void tcC017_parseJustWithinDeadlineCompletesWithoutTimeoutFallback() throws Exception {
        resource.items = List.of(room("J1-305", RoomEligibility.AVAILABLE, false));
        monitor.frames.put("J1-305", freshFrame("J1-305", 4));
        properties.getAgent().setParseTimeoutMs((int) TC_C017_HARD_TIMEOUT_MS);
        parser.mode = ParserMode.SLOW;
        parser.slowMillis = 2200L;

        long start = System.nanoTime();
        SseStream stream = chat("明天 S3 教1楼 至少3个空座", null, "tc-017-within-1");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertEquals(List.of("session", "delta", "candidates", "done"), stream.names());
        assertNull(stream.event("fallback"), "解析在期限内完成时不得触发 LLM_TIMEOUT 回退");
        assertEquals("J1-305", stream.event("candidates").data().get("items").get(0).get("roomId").asText());
        assertTrue(elapsedMs >= 2000,
                "对照用例应等待慢解析约 2200ms 后完成，实际 " + elapsedMs + "ms");
        assertTrue(elapsedMs < TC_C017_HARD_TIMEOUT_MS + TC_C017_SCHEDULING_TOLERANCE_MS,
                "解析在 3000ms 期限内完成，耗时不得超过硬超时加调度容差，实际 " + elapsedMs + "ms");
    }

    /**
     * 统一业务 Agent 的只读信息意图端到端验收：开放规则、楼栋清单、单间教室状态
     * 均由真实确定性解析器 + 白名单只读工具链路完成，不生成数值、不发 candidates 事件。
     */
    @Test
    void tcInfo_infoIntentsAnswerFromReadOnlyToolsWithoutCandidatesEvent() throws Exception {
        resource.items = List.of(room("J1-305", RoomEligibility.AVAILABLE, false));
        monitor.frames.put("J1-305", freshFrame("J1-305", 4));

        SseStream status = chat("教1楼305现在有没有空座", null, "tc-info-status-1");
        assertEquals(List.of("session", "delta", "done"), status.names());
        String statusText = status.event("delta").data().path("text").asText();
        assertTrue(statusText.contains("当前开放"), statusText);
        assertTrue(statusText.contains("当前有 4 个可推荐空座"), statusText);
        assertNull(status.event("candidates"), "信息查询不得伪造候选事件");
        assertEquals("AGENT_SEARCH", audits.get(audits.size() - 1).action());
        assertEquals("OK", audits.get(audits.size() - 1).reason());

        SseStream rule = chat("教1楼开放时间是什么", null, "tc-info-rule-1");
        assertEquals(List.of("session", "delta", "done"), rule.names());
        String ruleText = rule.event("delta").data().path("text").asText();
        assertTrue(ruleText.contains("1-2节"), ruleText);
        assertTrue(ruleText.contains("08:00-09:45"), ruleText);

        SseStream directory = chat("学校有哪些教学楼", null, "tc-info-dir-1");
        assertEquals(List.of("session", "delta", "done"), directory.names());
        String dirText = directory.event("delta").data().path("text").asText();
        assertTrue(dirText.contains("教1楼"), dirText);
        assertFalse(dirText.contains("梅苑"), "只列教学楼，不带学生公寓");
    }

    // ---------------------------------------------------------------------------------------------
    // SSE 请求与解析辅助
    // ---------------------------------------------------------------------------------------------

    private SseStream chat(String message, String sessionId, String idempotencyKey) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        if (sessionId != null) {
            body.put("anonymousSessionId", sessionId);
        }
        MvcResult result = mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", idempotencyKey)
                        .header("X-Trace-Id", TRACE_ID)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/event-stream;charset=UTF-8"))
                .andReturn();
        // 异步完成等待上限（仅保护慢用例，完成即返回；3s 超时用例需留足调度余量）。
        result.getAsyncResult(10000);
        mockMvc.perform(asyncDispatch(result)).andExpect(status().isOk());
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String contentType = result.getResponse().getContentType();
        return parseStream(raw, contentType);
    }

    private SseStream parseStream(String raw, String contentType) throws Exception {
        List<SseEvent> events = new ArrayList<>();
        for (String frame : raw.split("\n\n")) {
            String trimmed = frame.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] lines = trimmed.split("\n");
            String eventName = null;
            String data = null;
            for (String line : lines) {
                if (line.startsWith("event: ")) {
                    eventName = line.substring("event: ".length()).trim();
                } else if (line.startsWith("data: ")) {
                    data = line.substring("data: ".length());
                }
            }
            assertTrue(eventName != null && data != null, "SSE 帧须同时包含 event 与 data: " + trimmed);
            events.add(new SseEvent(eventName, objectMapper.readTree(data)));
        }
        return new SseStream(events, raw, contentType);
    }

    private static List<String> toTextList(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : array) {
            values.add(node.asText());
        }
        return values;
    }

    private record SseEvent(String name, JsonNode data) {
    }

    private record SseStream(List<SseEvent> events, String raw, String contentType) {

        List<String> names() {
            return events.stream().map(SseEvent::name).toList();
        }

        SseEvent event(String name) {
            for (SseEvent event : events) {
                if (event.name().equals(name)) {
                    return event;
                }
            }
            return null;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Fake 上游与可控解析器
    // ---------------------------------------------------------------------------------------------

    private enum ParserMode {
        NORMAL,
        SLOW,
        UNAVAILABLE
    }

    /**
     * 委托真实确定性解析器，可注入慢响应（模拟模型超时）与不可用（模拟外部模型故障）。
     */
    private static class SwitchableParser implements IntentParserPort {
        private final IntentParserPort delegate;
        private ParserMode mode = ParserMode.NORMAL;
        private long slowMillis;
        private int attempts;

        private SwitchableParser(IntentParserPort delegate) {
            this.delegate = delegate;
        }

        @Override
        public ParsedIntent parse(String message, AgentParseContext context) {
            attempts++;
            if (mode == ParserMode.UNAVAILABLE) {
                throw new IntentParserUnavailableException("parser unavailable");
            }
            if (mode == ParserMode.SLOW) {
                try {
                    Thread.sleep(slowMillis);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("slow parser interrupted", ex);
                }
            }
            return delegate.parse(message, context);
        }
    }

    private static class FakeResource implements ResourceQueryPort {
        List<RoomEligibility> items = List.of();
        List<UnavailableScope> scopes = List.of();
        int listBuildingsCalls;
        int eligibilityCalls;

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            eligibilityCalls++;
            return new EligibilitySnapshot(items, scopes, "SNAP-TC-C-008");
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            listBuildingsCalls++;
            return List.of(
                    new BuildingBrief("D1", "宿舍1", "DORM"),
                    new BuildingBrief("DORM-MEI", "梅苑学生公寓", "DORM"),
                    new BuildingBrief("J1", "教1楼", "TEACHING"),
                    new BuildingBrief("J2", "教2楼", "TEACHING"));
        }

        @Override
        public Optional<CalendarDay> findCalendarDay(LocalDate date, String traceId) {
            return Optional.of(new CalendarDay(date.toString(), 16, 4, "TEACHING_DAY", true));
        }

        @Override
        public OpeningSlotMapping getOpeningSlotMapping(String traceId) {
            return OpeningSlotMapping.defaults();
        }
    }

    private static class FakeMonitor implements MonitorQueryPort {
        final Map<String, MonitorFrame> frames = new LinkedHashMap<>();
        int calls;

        @Override
        public Optional<MonitorFrame> getLatestState(String roomId, String traceId) {
            calls++;
            return Optional.ofNullable(frames.get(roomId));
        }
    }

    private static class FakeGovernance implements GovernanceQueryPort {
        final Map<String, RestrictionSnapshot> restrictions = new LinkedHashMap<>();

        @Override
        public RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId) {
            RestrictionSnapshot snapshot = restrictions.get(roomId);
            if (snapshot != null) {
                return snapshot;
            }
            return new RestrictionSnapshot(roomId, layoutVersion, 1, List.of());
        }
    }

    private static MonitorFrame freshFrame(String roomId, int availableSeats) {
        return new MonitorFrame(roomId, 1, FIXED_NOW.minusSeconds(5), seatsAvailable(availableSeats));
    }

    private static List<SeatState> seatsAvailable(int availableSeats) {
        List<SeatState> seats = new ArrayList<>();
        for (int i = 1; i <= availableSeats; i++) {
            seats.add(new SeatState(String.format("POS-%02d", i), SeatState.AVAILABLE, true));
        }
        return seats;
    }

    private static RoomEligibility room(String roomId, String eligibility, boolean temporarilyClosed) {
        String buildingId = roomId.substring(0, roomId.indexOf('-'));
        String roomNo = roomId.substring(roomId.indexOf('-') + 1);
        int floor = Character.getNumericValue(roomNo.charAt(0));
        String buildingName = "J1".equals(buildingId) ? "教1楼" : "教2楼";
        return new RoomEligibility(roomId, buildingId, buildingName, floor, roomNo, "公用多媒体",
                eligibility, temporarilyClosed ? "CLOSED" : null, temporarilyClosed,
                "NTC-1", "RULE-1", TODAY + "T08:00:00+08:00", TODAY.plusDays(7) + "T22:00:00+08:00");
    }
}
