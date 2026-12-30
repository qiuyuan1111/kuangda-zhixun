package cn.edu.cumt.campus.search.acceptance;

import cn.edu.cumt.campus.search.api.AgentChatController;
import cn.edu.cumt.campus.search.api.AsrController;
import cn.edu.cumt.campus.search.api.GlobalExceptionHandler;
import cn.edu.cumt.campus.search.application.AgentChatService;
import cn.edu.cumt.campus.search.application.AsrTranscriptionService;
import cn.edu.cumt.campus.search.application.CandidateQueryService;
import cn.edu.cumt.campus.search.application.NearbySearchService;
import cn.edu.cumt.campus.search.domain.exception.AsrInvalidAudioException;
import cn.edu.cumt.campus.search.domain.exception.AsrUnavailableException;
import cn.edu.cumt.campus.search.domain.model.AsrAudio;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import cn.edu.cumt.campus.search.domain.model.agent.AgentAuditRecord;
import cn.edu.cumt.campus.search.domain.port.AsrPort;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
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
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * US-C-007 / TC-C-011 验收用例：普通话语音寻座与回退（FR-C-010 / IF-C-03 → IF-C-02）。
 *
 * <p>范围：MockMvc standaloneSetup 串联真实 AsrController → AsrTranscriptionService → 可替换 AsrPort（内存 Fake）
 * 以及真实 AgentChatController → AgentChatService → DeterministicIntentParser；候选查询以 Mock 返回固定
 * 工具结果（J1-305，4 个可推荐空座），不访问真实网络、真实 ASR / LLM 服务、真实 MySQL / Redis。</p>
 *
 * <p>覆盖用户任务要求的三类场景：
 * 1）正常普通话：合法 16 kHz 单声道 WAV 转写成功，仅回显不自动发起寻座；学生确认转写文本后调用 IF-C-02，
 * 查询结果与同条件直接文字输入一致（候选、文案、排序一致，不产生接口结果之外的数值）。
 * 2）嘈杂 / 无效音频：非音频、超过 10 s、无法识别文本均返回 400/40001 且 data=null，不调用寻座工具、
 * 不编造转写或候选；学生可切换为文字输入完成查询。
 * 3）ASR 服务失败：适配器超时/不可用返回 503/50301，仅提示回退文字输入或普通筛选，不返回编造结果；
 * 普通文字寻座保持可用，失败不被幂等缓存，恢复后同键可重试成功。</p>
 *
 * <p>未执行（依赖真实环境/前端，本模块无法本地验证）：真实普通话测试集 CER 与 P95 时延（API-C-T037 / NFR-C-007/008，
 * 由 NFR 任务评测）；真实 ASR 上游联调；浏览器录音控件、低置信度提示、确认/重录界面与 SSE 渲染（前端仓库无代码）；
 * 真实 MySQL / Redis 持久化幂等。</p>
 */
class AsrVoiceSearchAcceptanceTest {

    private static final String TRACE_ID = "7f2c1a2b-3d4e-4f5a-8b9c-0d1e2f3a4b5c";
    private static final String STUDENT_TOKEN = "test-student-token";
    private static final String TRANSCRIPT = "明天 S3 教1楼 至少3个空座";
    private static final String SORT_RULE = "可推荐空座数降序；并列按教学楼编码、房间号升序；未知置末";

    private FakeAsrPort asrPort;
    private ResourceQueryPort resourceQueryPort;
    private MonitorQueryPort monitorQueryPort;
    private GovernanceQueryPort governanceQueryPort;
    private CandidateQueryService candidateQueryService;
    private AgentChatService agentChatService;
    private AsrTranscriptionService asrService;
    private SearchProperties properties;
    private ObjectMapper objectMapper;
    private MockMvc mockMvc;
    private List<AgentAuditRecord> audits;

    @BeforeEach
    void setUp() {
        asrPort = new FakeAsrPort();
        resourceQueryPort = mock(ResourceQueryPort.class);
        monitorQueryPort = mock(MonitorQueryPort.class);
        governanceQueryPort = mock(GovernanceQueryPort.class);
        candidateQueryService = mock(CandidateQueryService.class);
        audits = new ArrayList<>();
        properties = new SearchProperties();
        properties.getOpenWeek().setEnabled(false); // 验收聚焦语音链路，开放周校验由其他验收覆盖
        SearchProperties.TokenPrincipal student = new SearchProperties.TokenPrincipal();
        student.setOperatorId("S-2026-001");
        student.setRole("STUDENT");
        properties.getAuth().getTokens().put(STUDENT_TOKEN, student);

        when(resourceQueryPort.listBuildings(TRACE_ID))
                .thenReturn(List.of(new BuildingBrief("J1", "教1楼", "TEACHING")));
        OffsetDateTime capture = OffsetDateTime.now(ZoneOffset.ofHours(8)).minusSeconds(5);
        RoomCandidate top = new RoomCandidate(
                "J1-305", "J1", 3, "305", "AVAILABLE", "S3", 4, capture, StaleState.FRESH, SORT_RULE);
        when(candidateQueryService.query(any(), anyString())).thenReturn(
                new RoomListResult(List.of(top), 1, 20, 1, SORT_RULE, List.of()));

        asrService = new AsrTranscriptionService(asrPort, properties, new InMemoryProjectionCacheFactory());
        agentChatService = new AgentChatService(new DeterministicIntentParser(), resourceQueryPort,
                candidateQueryService, mock(NearbySearchService.class), properties, audits::add,
                new InMemoryProjectionCacheFactory());

        objectMapper = new ObjectMapper().findAndRegisterModules();
        objectMapper.registerModule(new JavaTimeModule());
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        mockMvc = buildMvc(asrService, agentChatService);
    }

    private MockMvc buildMvc(AsrTranscriptionService asr, AgentChatService chat) {
        AsrController asrController = new AsrController(asr, new UserRateLimiter(properties), properties);
        AgentChatController agentController = new AgentChatController(chat,
                new UserRateLimiter(properties), objectMapper);
        return MockMvcBuilders.standaloneSetup(asrController, agentController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .addFilters(new SimpleBearerAuthFilter(properties, new ObjectMapper()))
                .build();
    }

    @AfterEach
    void tearDown() {
        agentChatService.close();
    }

    /**
     * TC-C-011 场景 1（正常普通话）：转写仅回显不自动寻座；学生确认文本后经 IF-C-02 查询，
     * 与同条件直接文字输入返回的候选和文案一致、零编造。
     */
    @Test
    void tcC011_normalMandarinTranscriptionConfirmedQueryMatchesTextQuery() throws Exception {
        MvcResult asrResult = uploadWav(validWav(), "tc011-asr-ok");

        assertEquals(200, asrResult.getResponse().getStatus());
        JsonNode asr = objectMapper.readTree(asrResult.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, asr.get("code").asInt());
        assertEquals(TRANSCRIPT, asr.get("data").get("text").asText());
        assertEquals(0.93, asr.get("data").get("confidence").asDouble());
        assertEquals(3200, asr.get("data").get("durationMs").asInt());
        assertFalse(asr.get("data").has("candidates"), "转写接口只回显文本，不返回候选");
        assertFalse(asr.get("data").has("tide"), "转写接口不返回潮汐/预测数据");
        assertEquals(1, asrPort.calls, "成功转写调用一次可替换 ASR 端口");
        verify(candidateQueryService, never()).query(any(), anyString());
        assertTrue(audits.isEmpty(), "IF-C-03 不自动触发 IF-C-02 寻座与 Agent 审计");

        String confirmed = asr.get("data").get("text").asText();
        SseStream byVoice = chat(confirmed, "tc011-session-1", "tc011-chat-voice");
        SseStream byText = chat(TRANSCRIPT, "tc011-session-1", "tc011-chat-text");

        assertEquals(List.of("session", "delta", "candidates", "done"), byVoice.names());
        assertEquals(byText.names(), byVoice.names());
        assertEquals(byText.event("delta").data().get("text").asText(),
                byVoice.event("delta").data().get("text").asText(),
                "语音确认后的 delta 文案须与直接文字输入一致");
        assertEquals(byText.event("candidates").data().get("items"),
                byVoice.event("candidates").data().get("items"),
                "语音确认后的候选列表须与直接文字输入一致");

        JsonNode items = byVoice.event("candidates").data().get("items");
        assertEquals(1, items.size());
        assertEquals("J1-305", items.get(0).get("roomId").asText());
        assertEquals(4, items.get(0).get("recommendableFree").asInt());
        String delta = byVoice.event("delta").data().get("text").asText();
        assertEquals("为你找到 J1 305，现在有 4 个可推荐空座。", delta, "文案数值逐项来自候选结果，零编造");
        assertFalse(delta.contains("5 个") || delta.contains("6 个"), "不得出现候选结果之外的座位数");
        ArgumentCaptor<CandidateQuery> queryCaptor = ArgumentCaptor.forClass(CandidateQuery.class);
        verify(candidateQueryService, times(2)).query(queryCaptor.capture(), eq(TRACE_ID));
        LocalDate expectedDate = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
        assertEquals(2, queryCaptor.getAllValues().size());
        for (CandidateQuery query : queryCaptor.getAllValues()) {
            assertEquals(expectedDate, query.date(), "语音确认文本解析的日期应为明天");
            assertEquals("S3", query.slot(), "应解析出 S3 时段");
            assertEquals("J1", query.building(), "教1楼应映射为楼栋 J1");
            assertEquals(3, query.minFree(), "应解析至少 3 个空座");
            assertEquals("FREE_DESC", query.sort());
            assertEquals(1, query.page());
            assertEquals(20, query.pageSize());
        }
        assertTrue(audits.stream().anyMatch(a -> "AGENT_SEARCH".equals(a.action()) && "OK".equals(a.reason())));
    }

    /**
     * TC-C-011 场景 2（嘈杂/无效音频）：非音频、超过 10 s、无法识别文本均 400/40001，不调用寻座、不编造；
     * 学生可切换文字输入完成同一查询。
     */
    @Test
    void tcC011_noisyOrInvalidAudioFallsBackToTextWithoutFabrication() throws Exception {
        MvcResult noise = uploadBytes("this is noisy audio, not wav".getBytes(StandardCharsets.UTF_8), "tc011-noise");
        assertEquals(400, noise.getResponse().getStatus());
        JsonNode noiseJson = objectMapper.readTree(noise.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(40001, noiseJson.get("code").asInt());
        assertTrue(noiseJson.get("data").isNull(), "失败响应不得携带编造的转写数据");
        assertEquals(0, asrPort.calls);

        MvcResult tooLong = uploadWav(validWavWithDataBytes(320_002), "tc011-long");
        assertEquals(400, tooLong.getResponse().getStatus());
        assertEquals(40001, objectMapper.readTree(tooLong.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("code").asInt());
        assertEquals(0, asrPort.calls, "超过 10 s 在业务层拦截，不调用 ASR");

        asrPort.mode = AsrMode.EMPTY_TEXT;
        MvcResult empty = uploadWav(validWav(), "tc011-empty");
        assertEquals(400, empty.getResponse().getStatus());
        JsonNode emptyJson = objectMapper.readTree(empty.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(40001, emptyJson.get("code").asInt());
        assertTrue(emptyJson.get("data").isNull());
        verify(candidateQueryService, never()).query(any(), anyString());

        // 学生切换为文字输入：普通寻座仍可用且只输出真实工具结果。
        SseStream fallback = chat(TRANSCRIPT, "tc011-session-2", "tc011-text-fallback");
        assertEquals(List.of("session", "delta", "candidates", "done"), fallback.names());
        JsonNode items = fallback.event("candidates").data().get("items");
        assertEquals(1, items.size());
        assertEquals(4, items.get(0).get("recommendableFree").asInt());
        assertEquals("为你找到 J1 305，现在有 4 个可推荐空座。",
                fallback.event("delta").data().get("text").asText());
        verify(candidateQueryService, times(1)).query(any(), eq(TRACE_ID));
    }

    /**
     * TC-C-011 场景 3（ASR 服务失败）：503/50301 提示回退文字输入或普通筛选，不编造结果；
     * 失败不缓存，普通寻座可用，ASR 恢复后同键可重试成功。
     */
    @Test
    void tcC011_asrServiceFailureFallsBackAndRetryWorksWithoutFabrication() throws Exception {
        asrPort.mode = AsrMode.UNAVAILABLE;
        MvcResult failed = uploadWav(validWav(), "tc011-asr-down");

        assertEquals(503, failed.getResponse().getStatus());
        JsonNode failedJson = objectMapper.readTree(failed.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(50301, failedJson.get("code").asInt());
        assertTrue(failedJson.get("data").isNull(), "ASR 失败不得返回编造的转写文本");
        assertTrue(failedJson.get("message").asText().contains("文字输入")
                || failedJson.get("message").asText().contains("普通筛选"));
        assertEquals(1, asrPort.calls);
        verify(candidateQueryService, never()).query(any(), anyString());

        // 回退普通文字寻座可用。
        SseStream fallback = chat(TRANSCRIPT, "tc011-session-3", "tc011-text-after-down");
        assertEquals(List.of("session", "delta", "candidates", "done"), fallback.names());
        assertEquals("为你找到 J1 305，现在有 4 个可推荐空座。",
                fallback.event("delta").data().get("text").asText());
        assertEquals(1, fallback.event("candidates").data().get("items").size());
        verify(candidateQueryService, times(1)).query(any(), eq(TRACE_ID));

        // ASR 恢复后同幂等键重试成功（失败结果未被缓存）。
        asrPort.mode = AsrMode.SUCCESS;
        MvcResult retried = uploadWav(validWav(), "tc011-asr-down");
        assertEquals(200, retried.getResponse().getStatus());
        JsonNode retriedJson = objectMapper.readTree(
                retried.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, retriedJson.get("code").asInt());
        assertEquals(TRANSCRIPT, retriedJson.get("data").get("text").asText());
        assertEquals(2, asrPort.calls);
    }

    @Test
    void tcC011_noisyAudioRejectedByAsrAdapterIs40001WithoutQuery() throws Exception {
        asrPort.mode = AsrMode.INVALID_AUDIO;
        MvcResult result = uploadWav(validWav(), "tc011-adapter-invalid");

        assertEquals(400, result.getResponse().getStatus());
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(40001, json.get("code").asInt());
        assertTrue(json.get("data").isNull());
        assertEquals(1, asrPort.calls);
        verify(candidateQueryService, never()).query(any(), anyString());
    }

    /**
     * TC-C-011 正常链路补充：确认后的转写文本经真实 CandidateQueryService + 假上游端口完成
     * IF-C-01 解析/资格过滤/逐座计算，证明语音链路与文字查询共用同一候选计算，而非固定 Mock 返回。
     */
    @Test
    void tcC011_confirmedTextQueryRunsRealCandidateCalculationWithParsedFilters() throws Exception {
        LocalDate tomorrow = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
        when(resourceQueryPort.listRoomEligibility(eq(tomorrow), eq("S3"), eq("J1"), eq(TRACE_ID)))
                .thenReturn(new EligibilitySnapshot(List.of(new RoomEligibility(
                        "J1-305", "J1", "教1楼", 3, "305", "公用多媒体",
                        RoomEligibility.AVAILABLE, null, false, "NTC-1", "RULE-1",
                        "2026-12-17T08:00:00+08:00", "2026-12-17T22:00:00+08:00")),
                        List.of(), "SNAP-1"));
        when(resourceQueryPort.getOpeningSlotMapping(TRACE_ID)).thenReturn(OpeningSlotMapping.defaults());
        when(monitorQueryPort.getLatestState("J1-305", TRACE_ID))
                .thenReturn(Optional.of(freshFrame("J1-305", 4)));
        when(governanceQueryPort.getRestrictionSnapshot("J1-305", 1, TRACE_ID))
                .thenReturn(new RestrictionSnapshot("J1-305", 1, 1, List.of()));

        CandidateQueryService realCandidateService = new CandidateQueryService(
                resourceQueryPort, monitorQueryPort, governanceQueryPort, properties,
                new InMemoryProjectionCacheFactory());
        AgentChatService realChatService = new AgentChatService(new DeterministicIntentParser(),
                resourceQueryPort, realCandidateService, mock(NearbySearchService.class), properties, audits::add,
                new InMemoryProjectionCacheFactory());
        try {
            MockMvc realMvc = buildMvc(asrService, realChatService);
            MvcResult asrResult = uploadWav(validWav(), "tc011-real-asr");
            assertEquals(200, asrResult.getResponse().getStatus());
            String confirmed = objectMapper.readTree(asrResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .get("data").get("text").asText();

            SseStream voice = chat(realMvc, confirmed, "tc011-real-session", "tc011-real-voice");
            SseStream text = chat(realMvc, TRANSCRIPT, "tc011-real-session", "tc011-real-text");

            assertEquals(List.of("session", "delta", "candidates", "done"), voice.names());
            assertEquals(text.event("candidates").data().get("items"),
                    voice.event("candidates").data().get("items"));
            JsonNode items = voice.event("candidates").data().get("items");
            assertEquals(1, items.size());
            assertEquals("J1-305", items.get(0).get("roomId").asText());
            assertEquals(4, items.get(0).get("recommendableFree").asInt());
            assertEquals("为你找到 J1 305，现在有 4 个可推荐空座。",
                    voice.event("delta").data().get("text").asText());
            verify(resourceQueryPort, times(1)).listRoomEligibility(tomorrow, "S3", "J1", TRACE_ID);
            verify(monitorQueryPort, times(1)).getLatestState("J1-305", TRACE_ID);
            verify(governanceQueryPort, times(1)).getRestrictionSnapshot("J1-305", 1, TRACE_ID);
        } finally {
            realChatService.close();
            realCandidateService.close();
        }
    }

    private static MonitorFrame freshFrame(String roomId, int available) {
        List<SeatState> seats = new ArrayList<>();
        for (int i = 0; i < available; i++) {
            seats.add(new SeatState("POS-" + i, SeatState.AVAILABLE, true));
        }
        seats.add(new SeatState("POS-OCC", SeatState.OCCUPIED, true));
        return new MonitorFrame(roomId, 1, Instant.now().minusSeconds(5), seats);
    }

    private MvcResult uploadWav(byte[] wav, String idempotencyKey) throws Exception {
        return uploadBytes(wav, idempotencyKey);
    }

    private MvcResult uploadBytes(byte[] bytes, String idempotencyKey) throws Exception {
        MockMultipartFile file = new MockMultipartFile("audio", "voice.wav", "audio/wav", bytes);
        return mockMvc.perform(multipart("/api/v1/search/asr")
                        .file(file)
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", idempotencyKey)
                        .header("X-Trace-Id", TRACE_ID))
                .andExpect(header().string("X-Trace-Id", TRACE_ID))
                .andReturn();
    }

    private SseStream chat(String message, String sessionId, String idempotencyKey) throws Exception {
        return chat(mockMvc, message, sessionId, idempotencyKey);
    }

    private SseStream chat(MockMvc mvc, String message, String sessionId, String idempotencyKey) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("anonymousSessionId", sessionId);
        MvcResult result = mvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", idempotencyKey)
                        .header("X-Trace-Id", TRACE_ID)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/event-stream;charset=UTF-8"))
                .andReturn();
        result.getAsyncResult(5000);
        mvc.perform(asyncDispatch(result)).andExpect(status().isOk());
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
            String eventName = null;
            String data = null;
            for (String line : trimmed.split("\n")) {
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

    private static byte[] validWav() {
        return validWavWithDataBytes(102_400); // 16 kHz mono 16-bit PCM -> 3200 ms
    }

    private static byte[] validWavWithDataBytes(int dataBytes) {
        ByteBuffer buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(36 + dataBytes);
        buffer.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        buffer.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(16);
        buffer.putShort((short) 1);
        buffer.putShort((short) 1);
        buffer.putInt(16_000);
        buffer.putInt(32_000);
        buffer.putShort((short) 2);
        buffer.putShort((short) 16);
        buffer.put("data".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(dataBytes);
        return buffer.array();
    }

    private enum AsrMode {SUCCESS, EMPTY_TEXT, INVALID_AUDIO, UNAVAILABLE}

    private static class FakeAsrPort implements AsrPort {
        int calls;
        AsrMode mode = AsrMode.SUCCESS;

        @Override
        public AsrTranscript transcribe(AsrAudio audio, String traceId) {
            calls++;
            return switch (mode) {
                case SUCCESS -> new AsrTranscript(TRANSCRIPT, 0.934, audio.durationMs());
                case EMPTY_TEXT -> new AsrTranscript("   ", 0.20, audio.durationMs());
                case INVALID_AUDIO -> throw new AsrInvalidAudioException("noisy audio");
                case UNAVAILABLE -> throw new AsrUnavailableException("ASR timeout/unavailable");
            };
        }
    }

    private record SseEvent(String name, JsonNode data) {
    }

    private record SseStream(List<SseEvent> events, String raw, String contentType) {

        List<String> names() {
            return events.stream().map(SseEvent::name).toList();
        }

        SseEvent event(String name) {
            return events.stream().filter(e -> e.name().equals(name)).findFirst()
                    .orElseThrow(() -> new AssertionError("缺少 SSE 事件: " + name + " in " + raw));
        }
    }
}