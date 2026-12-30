package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.IntentParserUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.NearbyBuilding;
import cn.edu.cumt.campus.search.domain.model.NearbyQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionItem;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.SlotWindow;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.agent.AgentAuditRecord;
import cn.edu.cumt.campus.search.domain.model.agent.AgentCandidatesPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentClarifyPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentDeltaPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentEventName;
import cn.edu.cumt.campus.search.domain.model.agent.AgentFallbackPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentIntent;
import cn.edu.cumt.campus.search.domain.model.agent.AgentKeep;
import cn.edu.cumt.campus.search.domain.model.agent.AgentRejectedPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentStreamEvent;
import cn.edu.cumt.campus.search.domain.model.agent.AgentTidePayload;
import cn.edu.cumt.campus.search.domain.model.agent.FallbackReason;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;
import cn.edu.cumt.campus.search.domain.model.agent.SlotName;
import cn.edu.cumt.campus.search.domain.port.AgentAuditPort;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.IntentParserPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.agent.DeterministicIntentParser;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * IF-C-02 应用层契约验证（API-C-T018/T022/T023/T024/T025/T027/T028）：
 * SSE 事件顺序、澄清会话、解析超时与不可用回退、无有效数据回退、写意图拒绝、解析缓存与解析档限流。
 */
class AgentChatServiceTest {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    /** 固定业务时钟：2026-12-27 07:00（北京时间，非教学时段），避免跨零点导致日期断言漂移。 */
    private static final Instant FIXED_NOW = Instant.parse("2026-12-26T23:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, BEIJING);
    private static final OffsetDateTime FIXED_LOCAL_NOW = OffsetDateTime.ofInstant(FIXED_NOW, BEIJING);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 27);
    private static final LocalDate TOMORROW = TODAY.plusDays(1);
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655440000";
    private static final String OPERATOR = "stu-1";
    private static final List<BuildingBrief> BUILDINGS = List.of(
            new BuildingBrief("J1", "教1楼", "TEACHING"));

    private IntentParserPort intentParser;
    private ResourceQueryPort resourceQuery;
    private CandidateQueryService candidateQueryService;
    private NearbySearchService nearbySearchService;
    private SearchProperties properties;
    private List<AgentAuditRecord> audits;
    private AgentChatService service;

    @BeforeEach
    void setUp() {
        intentParser = mock(IntentParserPort.class);
        resourceQuery = mock(ResourceQueryPort.class);
        candidateQueryService = mock(CandidateQueryService.class);
        nearbySearchService = mock(NearbySearchService.class);
        audits = new ArrayList<>();
        AgentAuditPort auditPort = audits::add;
        properties = new SearchProperties();
        properties.getOpenWeek().setEnabled(false);
        when(resourceQuery.listBuildings(TRACE)).thenReturn(BUILDINGS);
        service = new AgentChatService(intentParser, resourceQuery, candidateQueryService, nearbySearchService,
                properties, auditPort, new InMemoryProjectionCacheFactory(), FIXED_CLOCK);
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    private void rebuildService() {
        service.close();
        service = new AgentChatService(intentParser, resourceQuery, candidateQueryService, nearbySearchService,
                properties, audits::add, new InMemoryProjectionCacheFactory(), FIXED_CLOCK);
    }

    @Test
    void successFlowEmitsSessionDeltaCandidatesDoneWithDeterministicValues() {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J1", 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 7, StaleState.FRESH),
                        candidate("r-306", "306", 2, StaleState.EXPIRED)),
                1, 20, 2, "FREE_DESC", List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天第3节教1楼至少5个空座", null, "k-1"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.CANDIDATES, AgentEventName.DONE), names(events));
        AgentDeltaPayload delta = (AgentDeltaPayload) events.get(1).payload();
        assertTrue(delta.text().contains("305"), "解释文案应来自确定性结果");
        assertTrue(delta.text().contains("7"));
        AgentCandidatesPayload candidates = (AgentCandidatesPayload) events.get(2).payload();
        assertEquals(2, candidates.items().size());
        assertEquals("FREE_DESC", candidates.sortRule());
        assertEquals(7, candidates.items().get(0).recommendableFree());
        verify(candidateQueryService).query(
                new CandidateQuery(TOMORROW, "S3", "J1", 5, "FREE_DESC", 1, 20), TRACE);
        assertEquals(1, audits.size());
        assertEquals("AGENT_SEARCH", audits.get(0).action());
        assertEquals("OK", audits.get(0).reason());
        assertEquals("INFO", audits.get(0).logLevel());
    }

    @Test
    void writeIntentIsRejectedWithoutCallingParserOrTools() {
        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("帮我删除所有预约记录", null, "k-2"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.REJECTED,
                AgentEventName.DONE), names(events));
        AgentRejectedPayload rejected = (AgentRejectedPayload) events.get(1).payload();
        assertEquals(ErrorCode.FORBIDDEN.getCode(), rejected.code());
        verifyNoInteractions(intentParser, candidateQueryService, resourceQuery);
        assertEquals(1, audits.size());
        assertEquals("AGENT_REJECTED", audits.get(0).action());
        assertEquals("WRITE_OR_INJECTION", audits.get(0).reason());
        assertEquals("WARN", audits.get(0).logLevel());
    }

    @Test
    void missingSlotsClarifyOneAtATimeAndContinueSession() {
        when(intentParser.parse(eq("明天 S3"), any())).thenReturn(intent(TOMORROW, "S3", null, null));
        when(intentParser.parse(eq("教1楼，至少5个空座"), any())).thenReturn(intent(null, null, "J1", 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 6, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天 S3", "sess-1", "k-3"), OPERATOR, TRACE);
        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.CLARIFY,
                AgentEventName.DONE), names(first));
        AgentClarifyPayload clarify = (AgentClarifyPayload) first.get(1).payload();
        assertEquals(1, clarify.round());
        assertEquals(List.of(SlotName.BUILDING), clarify.missingSlots());
        assertTrue(clarify.question().contains("楼"));

        List<AgentStreamEvent> second = service.chat(
                new AgentChatCommand("教1楼，至少5个空座", "sess-1", "k-4"), OPERATOR, TRACE);
        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.CANDIDATES, AgentEventName.DONE), names(second));
        verify(candidateQueryService).query(
                new CandidateQuery(TOMORROW, "S3", "J1", 5, "FREE_DESC", 1, 20), TRACE);
    }

    @Test
    void clarifyIsOneQuestionPerRound() {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, null, null, null));

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天有教室吗", "sess-2", "k-5"), OPERATOR, TRACE);
        AgentClarifyPayload clarify = (AgentClarifyPayload) first.get(1).payload();
        assertEquals(1, clarify.round());
        assertEquals(1, clarify.missingSlots().size());
        assertEquals(SlotName.SLOT, clarify.missingSlots().get(0));
    }

    @Test
    void thirdClarifyRequestFallsBackWithClarifyExceededAndKeepsConditions() {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", null, null));

        for (String key : List.of("k-6", "k-7")) {
            service.chat(new AgentChatCommand("明天 S3 有空座", "sess-3", key), OPERATOR, TRACE);
        }
        List<AgentStreamEvent> third = service.chat(
                new AgentChatCommand("明天 S3 有空座", "sess-3", "k-8"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK,
                AgentEventName.DONE), names(third));
        AgentFallbackPayload fallback = (AgentFallbackPayload) third.get(1).payload();
        assertEquals(FallbackReason.CLARIFY_EXCEEDED, fallback.reason());
        AgentKeep keep = fallback.keep();
        assertEquals(TOMORROW, keep.date());
        assertEquals("S3", keep.slot());
        assertNull(keep.building());
        AgentAuditRecord audit = audits.get(audits.size() - 1);
        assertEquals("DEGRADE", audit.eventType());
        assertEquals("AGENT_FALLBACK", audit.action());
        assertEquals("CLARIFY_EXCEEDED", audit.reason());
    }

    @Test
    void parserUnavailableFallsBackWithLlmUnavailable() {
        when(intentParser.parse(anyString(), any()))
                .thenThrow(new IntentParserUnavailableException("parser down"));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少3个空座", null, "k-9"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK,
                AgentEventName.DONE), names(events));
        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.LLM_UNAVAILABLE, fallback.reason());
        assertTrue(fallback.message().contains("普通筛选"));
        assertNotNull(fallback.keep());
        assertEquals("LLM_UNAVAILABLE", audits.get(0).reason());
        verify(candidateQueryService, never()).query(any(), anyString());
    }

    @Test
    void parserTimeoutFallsBackWithinHardTimeout() {
        properties.getAgent().setParseTimeoutMs(80);
        when(intentParser.parse(anyString(), any())).thenAnswer(invocation -> {
            Thread.sleep(2500);
            return ParsedIntent.empty();
        });

        long start = System.nanoTime();
        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少3个空座", null, "k-10"), OPERATOR, TRACE);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK,
                AgentEventName.DONE), names(events));
        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.LLM_TIMEOUT, fallback.reason());
        assertTrue(elapsedMs < 2000, "硬超时应立即回退，实际耗时 " + elapsedMs + "ms");
    }

    @Test
    void repeatedParserTimeoutsOpenCircuitAndShortCircuitFollowingCalls() {
        properties.getAgent().setParseTimeoutMs(80);
        properties.getAgent().setParseCircuitFailureThreshold(1);
        properties.getAgent().setParseCircuitOpenMs(30_000);
        rebuildService();
        when(intentParser.parse(anyString(), any())).thenAnswer(invocation -> {
            try {
                Thread.sleep(2500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return ParsedIntent.empty();
        });

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-cb-1"), OPERATOR, TRACE);
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) first.get(1).payload()).reason());

        long start = System.nanoTime();
        List<AgentStreamEvent> second = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少6个空座", null, "k-cb-2"), OPERATOR, TRACE);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK,
                AgentEventName.DONE), names(second));
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) second.get(1).payload()).reason());
        assertTrue(elapsedMs < 500, "熔断打开后应立即快速回退，实际耗时 " + elapsedMs + "ms");
        verify(intentParser, times(1)).parse(anyString(), any());
    }

    @Test
    void unavailableParserOpensCircuitWithUnavailableFallback() {
        properties.getAgent().setParseCircuitFailureThreshold(1);
        properties.getAgent().setParseCircuitOpenMs(30_000);
        rebuildService();
        when(intentParser.parse(anyString(), any()))
                .thenThrow(new IntentParserUnavailableException("parser down"));

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-cbu-1"), OPERATOR, TRACE);
        assertEquals(FallbackReason.LLM_UNAVAILABLE,
                ((AgentFallbackPayload) first.get(1).payload()).reason());

        long start = System.nanoTime();
        List<AgentStreamEvent> second = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少6个空座", null, "k-cbu-2"), OPERATOR, TRACE);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertEquals(FallbackReason.LLM_UNAVAILABLE,
                ((AgentFallbackPayload) second.get(1).payload()).reason());
        assertTrue(elapsedMs < 500, "不可用熔断后应立即快速回退，实际耗时 " + elapsedMs + "ms");
        verify(intentParser, times(1)).parse(anyString(), any());
    }

    @Test
    void circuitHalfOpenProbeSuccessClosesCircuit() throws Exception {
        properties.getAgent().setParseTimeoutMs(60);
        properties.getAgent().setParseCircuitFailureThreshold(1);
        properties.getAgent().setParseCircuitOpenMs(40);
        rebuildService();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        when(intentParser.parse(anyString(), any())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                try {
                    Thread.sleep(2500);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return ParsedIntent.empty();
            }
            return intent(TOMORROW, "S3", "J1", 5);
        });
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 7, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少1个空座", null, "k-cbh-1"), OPERATOR, TRACE);
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) first.get(1).payload()).reason());

        List<AgentStreamEvent> open = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少2个空座", null, "k-cbh-2"), OPERATOR, TRACE);
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) open.get(1).payload()).reason());
        assertEquals(1, calls.get());

        Thread.sleep(70L);
        List<AgentStreamEvent> probe = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少3个空座", null, "k-cbh-3"), OPERATOR, TRACE);
        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.CANDIDATES, AgentEventName.DONE), names(probe));
        assertEquals(2, calls.get(), "冷却结束后应放行一个半开探测");

        List<AgentStreamEvent> afterClose = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少4个空座", null, "k-cbh-4"), OPERATOR, TRACE);
        assertEquals(3, calls.get(), "探测成功后熔断关闭，后续解析恢复正常");
        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.CANDIDATES, AgentEventName.DONE), names(afterClose));
    }

    @Test
    void circuitOpensOnlyAfterConsecutiveTimeoutsReachThreshold() {
        properties.getAgent().setParseTimeoutMs(60);
        properties.getAgent().setParseCircuitFailureThreshold(2);
        properties.getAgent().setParseCircuitOpenMs(30_000);
        rebuildService();
        AtomicInteger calls = new AtomicInteger();
        when(intentParser.parse(anyString(), any())).thenAnswer(invocation -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(2500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return ParsedIntent.empty();
        });

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少1个空座", null, "k-cbt-1"), OPERATOR, TRACE);
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) first.get(1).payload()).reason());
        assertEquals(1, calls.get(), "第 1 次超时未达阈值 2 时不得提前熔断");

        List<AgentStreamEvent> second = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少2个空座", null, "k-cbt-2"), OPERATOR, TRACE);
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) second.get(1).payload()).reason());
        assertEquals(2, calls.get(), "第 2 次连续超时达到阈值，触发熔断");

        long start = System.nanoTime();
        List<AgentStreamEvent> third = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少3个空座", null, "k-cbt-3"), OPERATOR, TRACE);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) third.get(1).payload()).reason());
        assertEquals(2, calls.get(), "熔断打开后不再调用解析器");
        assertTrue(elapsedMs < 500, "熔断打开后应立即快速回退，实际耗时 " + elapsedMs + "ms");
    }

    @Test
    void halfOpenProbeOrdinaryParseFailureReopensCircuit() throws Exception {
        properties.getAgent().setParseTimeoutMs(60);
        properties.getAgent().setParseCircuitFailureThreshold(1);
        properties.getAgent().setParseCircuitOpenMs(500);
        rebuildService();
        AtomicInteger calls = new AtomicInteger();
        when(intentParser.parse(anyString(), any())).thenAnswer(invocation -> {
            int n = calls.incrementAndGet();
            if (n == 1) {
                try {
                    Thread.sleep(2500);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return ParsedIntent.empty();
            }
            throw new IllegalStateException("ordinary parse error");
        });

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少1个空座", null, "k-cbo-1"), OPERATOR, TRACE);
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) first.get(1).payload()).reason());

        Thread.sleep(550L); // 越过冷却窗口，放行半开探测
        List<AgentStreamEvent> probe = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少2个空座", null, "k-cbo-2"), OPERATOR, TRACE);
        assertEquals(FallbackReason.PARSE_FAILED,
                ((AgentFallbackPayload) probe.get(1).payload()).reason());
        assertEquals(2, calls.get());

        long start = System.nanoTime();
        List<AgentStreamEvent> afterProbeFailure = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少3个空座", null, "k-cbo-3"), OPERATOR, TRACE);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) afterProbeFailure.get(1).payload()).reason(),
                "半开探测普通异常后应重新打开熔断而非关闭");
        assertEquals(2, calls.get(), "重新冷却窗口内不得再次调用解析器");
        assertTrue(elapsedMs < 400, "重新打开后应快速回退，实际耗时 " + elapsedMs + "ms");
    }

    @Test
    void rejectedSubmitDuringHalfOpenProbeReleasesProbeSlotAndKeepsCircuitOpen() throws Exception {
        properties.getAgent().setParseTimeoutMs(60);
        properties.getAgent().setParseCircuitFailureThreshold(1);
        properties.getAgent().setParseCircuitOpenMs(500);
        rebuildService();
        when(intentParser.parse(anyString(), any())).thenAnswer(invocation -> {
            try {
                Thread.sleep(2500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return ParsedIntent.empty();
        });

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少1个空座", null, "k-cbs-1"), OPERATOR, TRACE);
        assertEquals(FallbackReason.LLM_TIMEOUT,
                ((AgentFallbackPayload) first.get(1).payload()).reason());

        Thread.sleep(550L); // 放行半开探测
        service.close(); // 解析线程池已关闭：submit 将抛 RejectedExecutionException

        List<AgentStreamEvent> probe = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少2个空座", null, "k-cbs-2"), OPERATOR, TRACE);
        assertEquals(FallbackReason.LLM_UNAVAILABLE,
                ((AgentFallbackPayload) probe.get(1).payload()).reason(),
                "提交被拒绝不得让半开探测槽位泄漏，应按解析器不可用回退");

        long start = System.nanoTime();
        List<AgentStreamEvent> next = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少3个空座", null, "k-cbs-3"), OPERATOR, TRACE);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertEquals(FallbackReason.LLM_UNAVAILABLE,
                ((AgentFallbackPayload) next.get(1).payload()).reason(),
                "提交失败后熔断保持打开并快速拒绝，不得再次卡在半开探测");
        assertTrue(elapsedMs < 400, "应快速回退，实际耗时 " + elapsedMs + "ms");
        verify(intentParser, times(1)).parse(anyString(), any());
    }

    @Test
    void allExpiredOrEmptyItemsFallBackWithNoValidData() {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J1", 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 0, StaleState.EXPIRED),
                        candidate("r-306", "306", null, StaleState.UNKNOWN)),
                1, 20, 2, "FREE_DESC", List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-11"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK,
                AgentEventName.DONE), names(events));
        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.NO_VALID_DATA, fallback.reason());
        assertEquals("NO_VALID_DATA", audits.get(0).reason());
    }

    @Test
    void parseCacheReusesResultForSameQuestionWithinTtl() {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J1", 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 6, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-12"), OPERATOR, TRACE);
        List<AgentStreamEvent> second = service.chat(
                new AgentChatCommand("  明天 S3 教1楼   至少5个空座 ", null, "k-13"), OPERATOR, TRACE);

        verify(intentParser, times(1)).parse(anyString(), any());
        assertEquals(names(first), names(second));
    }

    @Test
    void idempotencyKeyReplaysSameEventsAndRejectsChangedContent() {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J1", 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 6, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-14"), OPERATOR, TRACE);
        List<AgentStreamEvent> replay = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-14"), OPERATOR, TRACE);

        assertEquals(first, replay);
        verify(candidateQueryService, times(1)).query(any(), eq(TRACE));

        BizException conflict = assertThrows(BizException.class, () -> service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少6个空座", null, "k-14"), OPERATOR, TRACE));
        assertEquals(ErrorCode.CONFLICT, conflict.getErrorCode());
    }

    @Test
    void parseTierQpsLimitRejectsBeforeStreaming() {
        properties.getAgent().setParseQps(2);
        service.chat(new AgentChatCommand("删除所有数据", null, "q-1"), OPERATOR, TRACE);
        service.chat(new AgentChatCommand("删除所有数据", null, "q-2"), OPERATOR, TRACE);

        BizException ex = assertThrows(BizException.class, () -> service.chat(
                new AgentChatCommand("删除所有数据", null, "q-3"), OPERATOR, TRACE));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, ex.getErrorCode());
        assertEquals(429, ex.getErrorCode().getHttpStatus());
    }

    @Test
    void unknownBuildingFallsBackWithParseFailedAndDropsInvalidSlot() {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J9", 5));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天 S3 教9楼 至少5个空座", null, "k-15"), OPERATOR, TRACE);

        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.PARSE_FAILED, fallback.reason());
        assertNull(fallback.keep().building());
        assertEquals("S3", fallback.keep().slot());
        assertNull(events.stream().filter(e -> e.name() == AgentEventName.CANDIDATES)
                .findFirst().orElse(null));
    }

    @Test
    void dateOutsideOpenWeekFallsBackWithParseFailedAndDropsDate() {
        properties.getOpenWeek().setEnabled(true);
        when(resourceQuery.findCalendarDay(eq(TOMORROW), eq(TRACE))).thenReturn(Optional.empty());
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J1", 5));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-16"), OPERATOR, TRACE);

        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.PARSE_FAILED, fallback.reason());
        assertNull(fallback.keep().date());
        assertTrue(fallback.message().contains("开放周"));
    }

    @Test
    void openWeekDatePresentPassesValidation() {
        properties.getOpenWeek().setEnabled(true);
        when(resourceQuery.findCalendarDay(eq(TOMORROW), eq(TRACE)))
                .thenReturn(Optional.of(new CalendarDay("2026-12-18", 16, 5, "WORKDAY", true)));
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J1", 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 6, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-17"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.CANDIDATES, AgentEventName.DONE), names(events));
    }

    @Test
    void arriveAtInPastFallsBackWithParseFailed() {
        OffsetDateTime past = FIXED_LOCAL_NOW.minusHours(2);
        when(intentParser.parse(anyString(), any())).thenReturn(new ParsedIntent(
                TOMORROW, "S3", null, 1, "J1", past, null, null, true, Set.of(), Set.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("从教1楼出发，早点到", null, "k-18"), OPERATOR, TRACE);

        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.PARSE_FAILED, fallback.reason());
        assertNull(fallback.keep().arriveAt());
        assertEquals("J1", fallback.keep().startPlace());
    }

    @Test
    void tideConditionCallsNearbyToolAndEmitsMatchingDeltaAndPayload() {
        OffsetDateTime future = FIXED_LOCAL_NOW.plusHours(2);
        when(intentParser.parse(anyString(), any())).thenReturn(new ParsedIntent(
                TOMORROW, "S3", null, 1, "J1", future, Boolean.TRUE, 10, true,
                Set.of(), Set.of()));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 6, 3, "MATRIX")),
                List.of(nearbyItem("J1-305", "J1", 7, null, null, "HIGH")), List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("从教1楼出发10分钟内到，只在本楼", "tide-session", "k-19"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.TIDE, AgentEventName.DONE), names(events));
        AgentDeltaPayload delta = (AgentDeltaPayload) events.get(1).payload();
        assertTrue(delta.text().contains("305"));
        assertTrue(delta.text().contains("7"));
        assertTrue(delta.text().contains("6"));
        AgentTidePayload tide = (AgentTidePayload) events.get(2).payload();
        assertEquals(7, tide.items().get(0).freeSeatNow());
        assertEquals("tide-1.0", tide.tideRuleVersion());
        verify(nearbySearchService).query(new NearbyQuery(
                "J1", future, TravelMode.WALK, true, "tide-session"), TRACE);
        verify(candidateQueryService, never()).query(any(), anyString());
    }

    @Test
    void studentDormAndBoAliasesResolveToCanonicalIdsInTideFlow() {
        service.close();
        List<BuildingBrief> aliasBuildings = List.of(
                new BuildingBrief("B1", "博学楼1号楼", "TEACHING"),
                new BuildingBrief("B2", "博学楼2号楼", "TEACHING"),
                new BuildingBrief("DORM-MEI", "梅苑学生公寓", "DORM"));
        when(resourceQuery.listBuildings(TRACE)).thenReturn(aliasBuildings);
        service = new AgentChatService(new DeterministicIntentParser(), resourceQuery, candidateQueryService,
                nearbySearchService, properties, audits::add, new InMemoryProjectionCacheFactory(), FIXED_CLOCK);
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(new NearbyBuilding("B2", "博学楼2号楼", 8, 4, "MATRIX")),
                List.of(nearbyItem("B2-305", "B2", 7, null, null, "HIGH")), List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("从梅一出发，去博二，附近有空教室吗？", null, "k-alias"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.TIDE, AgentEventName.DONE), names(events));
        AgentTidePayload tide = (AgentTidePayload) events.get(2).payload();
        assertEquals(List.of("B2"), tide.targetBuildings().stream().map(NearbyBuilding::buildingId).toList());
        ArgumentCaptor<NearbyQuery> queryCaptor = ArgumentCaptor.forClass(NearbyQuery.class);
        verify(nearbySearchService).query(queryCaptor.capture(), eq(TRACE));
        assertEquals("DORM-MEI", queryCaptor.getValue().fromBuilding());
    }

    @Test
    void slotOutsideOpeningRuleMappingFallsBackAndDropsSlotFromKeep() {
        when(resourceQuery.getOpeningSlotMapping(TRACE)).thenReturn(OpeningSlotMapping.defaults());
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S11", "J1", 5));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天 S11 教1楼 至少5个空座", null, "k-20"), OPERATOR, TRACE);

        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.PARSE_FAILED, fallback.reason());
        assertNull(fallback.keep().slot(), "映射外的时段不得残留到 keep");
        assertEquals(TOMORROW, fallback.keep().date());
        assertEquals("J1", fallback.keep().building());
        assertEquals(Integer.valueOf(5), fallback.keep().minFree());
        verify(candidateQueryService, never()).query(any(), anyString());
    }

    @Test
    void slotDefinedByOpeningRuleMappingPassesValidation() {
        when(resourceQuery.getOpeningSlotMapping(TRACE))
                .thenReturn(new OpeningSlotMapping(Map.of("S11", "11-12")));
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S11", "J1", 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 6, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天 S11 教1楼 至少5个空座", null, "k-21"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.CANDIDATES, AgentEventName.DONE), names(events));
        verify(candidateQueryService).query(
                new CandidateQuery(TOMORROW, "S11", "J1", 5, "FREE_DESC", 1, 20), TRACE);
    }

    @Test
    void slotMappingUnavailableFallsBackWithoutKeepingUnvalidatedSlot() {
        when(resourceQuery.getOpeningSlotMapping(TRACE))
                .thenThrow(new UpstreamUnavailableException("opening rules down"));
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J1", 5));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-22"), OPERATOR, TRACE);

        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.LLM_UNAVAILABLE, fallback.reason());
        assertNull(fallback.keep().slot());
        assertEquals(TOMORROW, fallback.keep().date());
        verifyNoInteractions(candidateQueryService);
    }

    @Test
    void idempotencyLockRetryAfterFailureDoesNotRunConcurrentDoChat() throws Exception {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J1", 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 6, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        CountDownLatch thirdEntered = new CountDownLatch(1);
        when(resourceQuery.listBuildings(TRACE)).thenAnswer(invocation -> {
            int n = calls.incrementAndGet();
            if (n == 1) {
                firstEntered.countDown();
                releaseFirst.await(2, TimeUnit.SECONDS);
                throw new IllegalStateException("simulated first doChat failure");
            }
            if (n == 2) {
                secondEntered.countDown();
                releaseSecond.await(2, TimeUnit.SECONDS);
                return BUILDINGS;
            }
            thirdEntered.countDown();
            return BUILDINGS;
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<List<AgentStreamEvent>> first = pool.submit(() -> service.chat(
                    new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-race"), OPERATOR, TRACE));
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS));

            Thread[] waiterThread = new Thread[1];
            Future<List<AgentStreamEvent>> second = pool.submit(() -> {
                waiterThread[0] = Thread.currentThread();
                return service.chat(
                        new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-race"), OPERATOR, TRACE);
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (waiterThread[0] == null || waiterThread[0].getState() != Thread.State.BLOCKED) {
                if (System.nanoTime() > deadline) {
                    break;
                }
                Thread.sleep(10);
            }
            releaseFirst.countDown();
            ExecutionException firstFailure = assertThrows(ExecutionException.class,
                    () -> first.get(2, TimeUnit.SECONDS));
            assertTrue(firstFailure.getCause() instanceof IllegalStateException);

            assertTrue(secondEntered.await(2, TimeUnit.SECONDS), "等待旧锁的调用方应重新获取新锁并执行");
            Future<List<AgentStreamEvent>> third = pool.submit(() -> service.chat(
                    new AgentChatCommand("明天 S3 教1楼 至少5个空座", null, "k-race"), OPERATOR, TRACE));
            assertFalse(thirdEntered.await(300, TimeUnit.MILLISECONDS),
                    "首个 doChat 异常后，新请求不得与等待重试的请求并发执行 doChat");
            releaseSecond.countDown();
            List<AgentStreamEvent> secondEvents = second.get(2, TimeUnit.SECONDS);
            List<AgentStreamEvent> thirdEvents = third.get(2, TimeUnit.SECONDS);
            assertEquals(secondEvents, thirdEvents);
            assertEquals(2, calls.get(), "失败请求 + 一次成功执行，第三次应幂等重放");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentSameSessionRequestsWithDifferentIdempotencyKeysStaySerialized() throws Exception {
        when(intentParser.parse(eq("明天 S3"), any())).thenReturn(intent(TOMORROW, "S3", null, null));
        when(intentParser.parse(eq("教1楼"), any())).thenReturn(intent(null, null, "J1", null));
        when(intentParser.parse(eq("至少5个空座"), any())).thenReturn(intent(null, null, null, 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 6, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));

        AtomicInteger buildingCalls = new AtomicInteger();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        CountDownLatch thirdEntered = new CountDownLatch(1);
        when(resourceQuery.listBuildings(TRACE)).thenAnswer(invocation -> {
            int n = buildingCalls.incrementAndGet();
            if (n == 1) {
                firstEntered.countDown();
                releaseFirst.await(2, TimeUnit.SECONDS);
                return BUILDINGS;
            }
            if (n == 2) {
                secondEntered.countDown();
                releaseSecond.await(2, TimeUnit.SECONDS);
                return BUILDINGS;
            }
            thirdEntered.countDown();
            return BUILDINGS;
        });

        String session = "sess-serial";
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<List<AgentStreamEvent>> first = pool.submit(() -> service.chat(
                    new AgentChatCommand("明天 S3", session, "k-s1"), OPERATOR, TRACE));
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS));

            Thread[] secondThread = new Thread[1];
            Future<List<AgentStreamEvent>> second = pool.submit(() -> {
                secondThread[0] = Thread.currentThread();
                return service.chat(new AgentChatCommand("教1楼", session, "k-s2"), OPERATOR, TRACE);
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (secondThread[0] == null || secondThread[0].getState() != Thread.State.BLOCKED) {
                if (System.nanoTime() > deadline) {
                    break;
                }
                Thread.sleep(10);
            }
            assertEquals(1, buildingCalls.get(), "同会话第二请求须等待首个请求释放会话锁");

            releaseFirst.countDown();
            assertTrue(secondEntered.await(2, TimeUnit.SECONDS));

            Thread[] thirdThread = new Thread[1];
            Future<List<AgentStreamEvent>> third = pool.submit(() -> {
                thirdThread[0] = Thread.currentThread();
                return service.chat(new AgentChatCommand("至少5个空座", session, "k-s3"), OPERATOR, TRACE);
            });
            long thirdDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (thirdThread[0] == null || thirdThread[0].getState() != Thread.State.BLOCKED) {
                if (System.nanoTime() > thirdDeadline) {
                    break;
                }
                Thread.sleep(10);
            }
            assertFalse(thirdEntered.await(300, TimeUnit.MILLISECONDS),
                    "首请求退出后，第三请求不得绕过仍在执行的同会话第二请求");
            assertEquals(2, buildingCalls.get());
            releaseSecond.countDown();

            List<AgentStreamEvent> e1 = first.get(3, TimeUnit.SECONDS);
            List<AgentStreamEvent> e2 = second.get(3, TimeUnit.SECONDS);
            List<AgentStreamEvent> e3 = third.get(3, TimeUnit.SECONDS);
            assertEquals(List.of(AgentEventName.SESSION, AgentEventName.CLARIFY, AgentEventName.DONE), names(e1));
            assertEquals(List.of(AgentEventName.SESSION, AgentEventName.CLARIFY, AgentEventName.DONE), names(e2));
            AgentClarifyPayload clarify1 = (AgentClarifyPayload) e1.get(1).payload();
            AgentClarifyPayload clarify2 = (AgentClarifyPayload) e2.get(1).payload();
            assertEquals(1, clarify1.round());
            assertEquals(List.of(SlotName.BUILDING), clarify1.missingSlots());
            assertEquals(2, clarify2.round());
            assertEquals(List.of(SlotName.MIN_FREE), clarify2.missingSlots());
            assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                    AgentEventName.CANDIDATES, AgentEventName.DONE), names(e3));
            verify(candidateQueryService).query(
                    new CandidateQuery(TOMORROW, "S3", "J1", 5, "FREE_DESC", 1, 20), TRACE);
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void differentSessionsAreNotBlockedByHeldSessionLock() throws Exception {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TOMORROW, "S3", "J1", 5));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 6, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));

        AtomicInteger buildingCalls = new AtomicInteger();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        when(resourceQuery.listBuildings(TRACE)).thenAnswer(invocation -> {
            if (buildingCalls.incrementAndGet() == 1) {
                firstEntered.countDown();
                releaseFirst.await(2, TimeUnit.SECONDS);
            }
            return BUILDINGS;
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<List<AgentStreamEvent>> first = pool.submit(() -> service.chat(
                    new AgentChatCommand("明天 S3 教1楼 至少5个空座", "sess-A", "k-a"), OPERATOR, TRACE));
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS));

            Future<List<AgentStreamEvent>> second = pool.submit(() -> service.chat(
                    new AgentChatCommand("明天 S3 教1楼 至少5个空座", "sess-B", "k-b"), OPERATOR, TRACE));
            List<AgentStreamEvent> secondEvents = second.get(1, TimeUnit.SECONDS);
            assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                    AgentEventName.CANDIDATES, AgentEventName.DONE), names(secondEvents));

            releaseFirst.countDown();
            List<AgentStreamEvent> firstEvents = first.get(2, TimeUnit.SECONDS);
            assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                    AgentEventName.CANDIDATES, AgentEventName.DONE), names(firstEvents));
            assertEquals(2, buildingCalls.get());
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void tideTargetBuildingNarrowsBuildingsAndItems() {
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, "J1", "J1", null, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 5, 2, "MATRIX"), nearbyBuilding("J2", 8, 4, "FALLBACK")),
                List.of(nearbyItem("J1-305", "J1", 4, null, null, "HIGH"),
                        nearbyItem("J2-201", "J2", 9, null, null, "HIGH")), List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("从J1出发，去J1，附近", "target-hit", "tide-target-hit"), OPERATOR, TRACE);

        AgentTidePayload tide = (AgentTidePayload) events.get(2).payload();
        assertEquals(List.of("J1"), tide.targetBuildings().stream().map(NearbyBuilding::buildingId).toList());
        assertEquals(List.of("J1-305"), tide.items().stream().map(NearbyRoomItem::roomId).toList());
        assertEquals("tide-1.0", tide.tideRuleVersion());
    }

    @Test
    void tideTargetBuildingMissingOrWithoutCandidatesFallsBack() {
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, "J1", "J1", null, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J2", 8, 4, "MATRIX")),
                List.of(nearbyItem("J2-201", "J2", 9, null, null, "HIGH")), List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("从J1出发，去J1，附近", "target-miss", "tide-target-miss"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK, AgentEventName.DONE), names(events));
        assertEquals(FallbackReason.NO_VALID_DATA,
                ((AgentFallbackPayload) events.get(1).payload()).reason());
    }

    @Test
    void tideWalkLimitFiltersBuildingsAndTheirItems() {
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, null, "J1", null, 10));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 5, 2, "MATRIX"), nearbyBuilding("J2", 15, 4, "FALLBACK")),
                List.of(nearbyItem("J1-305", "J1", 4, null, null, "HIGH"),
                        nearbyItem("J2-201", "J2", 9, null, null, "HIGH")), List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("从J1出发，步行最多10分钟", "walk-filter", "tide-walk-filter"), OPERATOR, TRACE);

        AgentTidePayload tide = (AgentTidePayload) events.get(2).payload();
        assertEquals(List.of("J1"), tide.targetBuildings().stream().map(NearbyBuilding::buildingId).toList());
        assertEquals(List.of("J1-305"), tide.items().stream().map(NearbyRoomItem::roomId).toList());
        verify(nearbySearchService).query(new NearbyQuery(
                "J1", null, TravelMode.WALK, false, "walk-filter"), TRACE);
    }

    @Test
    void tideTravelModeInferenceIsDeterministicAndDefaultsToNull() {
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, null, "J1", null, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 5, 2, "MATRIX")),
                List.of(nearbyItem("J1-305", "J1", null, null, null, "INSUFFICIENT")),
                List.of("NO_SAMPLE", "NO_LIVE_STATE")));

        List<AgentStreamEvent> ride = service.chat(
                new AgentChatCommand("从J1骑车出发，附近", "ride-mode", "tide-ride"), OPERATOR, TRACE);
        List<AgentStreamEvent> now = service.chat(
                new AgentChatCommand("从J1出发，附近", "default-mode", "tide-default"), OPERATOR, TRACE);

        verify(nearbySearchService).query(new NearbyQuery("J1", null, TravelMode.RIDE, false, "ride-mode"), TRACE);
        verify(nearbySearchService).query(new NearbyQuery("J1", null, null, false, "default-mode"), TRACE);
        String delta = ((AgentDeltaPayload) now.get(1).payload()).text();
        assertTrue(delta.contains("当前暂无有效实时空座数据"));
        assertFalse(delta.contains("样本不足"), "当前实时查询不输出未来预测样本话术");
        assertTrue(delta.contains("步行 5 分钟，骑行 2 分钟"), "带起点时仍展示路线耗时");
        assertFalse(delta.contains("0 个可推荐空座"));
        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.TIDE, AgentEventName.DONE), names(ride));
    }

    @Test
    void tideWithoutOriginOrTargetAggregatesCampusTopThreeByProbability() {
        OffsetDateTime arrival = TOMORROW.atTime(14, 0).atZone(BEIJING).toOffsetDateTime();
        when(resourceQuery.listBuildings(TRACE)).thenReturn(List.of(
                new BuildingBrief("J1", "教1楼", "TEACHING"),
                new BuildingBrief("J2", "教2楼", "TEACHING")));
        when(intentParser.parse(anyString(), any())).thenReturn(
                tideIntent(TOMORROW, "S5", null, null, arrival, null));
        when(nearbySearchService.query(
                eq(new NearbyQuery("J1", arrival, null, true, "campus-top3")), eq(TRACE)))
                .thenReturn(nearbyResult(
                        List.of(nearbyBuilding("J1", 0, 0, "FALLBACK")),
                        List.of(nearbyItem("J1-305", "J1", 4, null, null, "HIGH"),
                                nearbyItem("J1-101", "J1", 8, null, null, "MEDIUM")), List.of()));
        when(nearbySearchService.query(
                eq(new NearbyQuery("J2", arrival, null, true, "campus-top3")), eq(TRACE)))
                .thenReturn(nearbyResult(
                        List.of(nearbyBuilding("J2", 0, 0, "FALLBACK")),
                        List.of(nearbyItem("J2-201", "J2", 2, null, null, "HIGH"),
                                nearbyItem("J2-202", "J2", 9, null, null, "HIGH"),
                                nearbyItem("J2-203", "J2", 1, null, null, "LOW")), List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天下午2点哪里有空教室", "campus-top3", "campus-top3"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.TIDE, AgentEventName.DONE), names(events));
        AgentTidePayload tide = (AgentTidePayload) events.get(2).payload();
        // 按到座概率档降序 → 当前可推荐空座降序，取前 3 间；跨楼混排但不重复。
        assertEquals(List.of("J2-202", "J1-305", "J2-201"),
                tide.items().stream().map(NearbyRoomItem::roomId).toList());
        assertEquals(List.of("J2", "J1"),
                tide.targetBuildings().stream().map(NearbyBuilding::buildingId).toList());
        String delta = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(delta.contains("全校范围按到座概率为你预测"), delta);
        assertTrue(delta.contains("共为你推荐 3 间教室"), delta);
        verify(nearbySearchService).query(
                new NearbyQuery("J1", arrival, null, true, "campus-top3"), TRACE);
        verify(nearbySearchService).query(
                new NearbyQuery("J2", arrival, null, true, "campus-top3"), TRACE);
    }

    @Test
    void tideCampusWideEmptyUsesCampusScopeInsteadOfBuildingWording() {
        OffsetDateTime arrival = TOMORROW.atTime(14, 0).atZone(BEIJING).toOffsetDateTime();
        when(intentParser.parse(anyString(), any())).thenReturn(
                tideIntent(TOMORROW, "S5", null, null, arrival, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(), List.of(), List.of("NO_NOTICE")));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天下午2点哪里有空教室", "campus-empty", "campus-empty"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK, AgentEventName.DONE), names(events));
        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertTrue(fallback.message().contains("全校范围在" + TOMORROW + " 14:00"), fallback.message());
        assertFalse(fallback.message().contains("该楼栋"), fallback.message());
    }

    @Test
    void tideWithoutOriginPredictsTargetBuildingDirectly() {
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, "J1", null, null, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 0, 0, "FALLBACK")),
                List.of(nearbyItem("J1-201", "J1", 7, null, null, "HIGH")), List.of("NO_SAMPLE")));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("博二现在大概多少人？", "predict-no-origin", "tide-predict"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.TIDE, AgentEventName.DONE), names(events));
        verify(nearbySearchService).query(new NearbyQuery(
                "J1", null, null, true, "predict-no-origin"), TRACE);
        String delta = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(delta.contains("未提供出发地，为你查询"));
        assertTrue(delta.contains("J1 201"));
        assertTrue(delta.contains("现在有 7 个可推荐空座"));
        assertFalse(delta.contains("步行"));
        assertFalse(delta.contains("样本不足"), "当前实时查询不输出未来预测样本不足提示");
        assertFalse(delta.contains("没有坐标"), "纯人数查询不输出无关的路线坐标提示");
    }

    @Test
    void tideWithoutOriginAndExplicitFutureUsesFutureWording() {
        OffsetDateTime future = FIXED_LOCAL_NOW.plusHours(1).withNano(0);
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, "J1", null, future, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 0, 0, "FALLBACK")),
                List.of(nearbyItem("J1-201", "J1", 7, null, null, "INSUFFICIENT")),
                List.of("NO_SAMPLE", "NO_COORD")));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("博二1小时后大概多少人？", "predict-future", "tide-future"), OPERATOR, TRACE);

        verify(nearbySearchService).query(new NearbyQuery(
                "J1", future, null, true, "predict-future"), TRACE);
        String delta = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(delta.contains("未提供出发地，直接为你预测"));
        assertTrue(delta.contains("到达时空座区间样本不足，当前参考有 7 个可推荐空座"));
        assertTrue(delta.contains("样本不足，暂无法判断到座概率"));
        assertTrue(delta.contains("历史样本不足"));
        assertFalse(delta.contains("模拟历史样本"), "默认真实模式不得标注模拟数据");
        assertFalse(delta.contains("没有坐标"), "纯人数预测不输出无关的路线坐标提示");
    }

    @Test
    void tideFutureWithSimulatedHistoryExplicitlyMarksSimulatedData() {
        properties.getTide().getHistory().setMode("simulated");
        rebuildService();
        OffsetDateTime future = FIXED_LOCAL_NOW.plusHours(1).withNano(0);
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, "J1", null, future, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 0, 0, "FALLBACK")),
                List.of(nearbyItem("J1-201", "J1", 7, 12, 18, "HIGH")),
                List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("博二1小时后大概多少人？", "predict-simulated", "tide-simulated"),
                OPERATOR, TRACE);

        String delta = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(delta.contains("到达时预计有 12~18 个可推荐空座"));
        assertTrue(delta.contains("当前使用测试环境模拟历史样本，仅用于展示预测，非真实统计"));
    }

    @Test
    void tideFutureDateOrSlotWithoutArrivalMapsSlotToArrivalTime() {
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(TOMORROW, "S3", null, "J1", null, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 5, 2, "MATRIX")),
                List.of(nearbyItem("J1-305", "J1", 4, null, null, "HIGH")), List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天第3-4节从J1出发，附近", "missing-arrival", "tide-missing-arrival"),
                OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.TIDE, AgentEventName.DONE), names(events));
        verify(nearbySearchService).query(new NearbyQuery("J1",
                TOMORROW.atTime(10, 15).atZone(BEIJING).toOffsetDateTime(), null, false,
                "missing-arrival"), TRACE);
    }

    @Test
    void arrivalTimeWithoutSlotMapsToSlotAndDateBeforeCandidateSearch() {
        OffsetDateTime arrival = TOMORROW.atTime(10, 10).atZone(BEIJING).toOffsetDateTime();
        when(intentParser.parse(anyString(), any())).thenReturn(
                new ParsedIntent(null, null, "J1", 1, null, arrival, null, null,
                        false, Set.of(), Set.of()));
        when(candidateQueryService.query(any(), eq(TRACE))).thenReturn(new RoomListResult(
                List.of(candidate("r-305", "305", 7, StaleState.FRESH)),
                1, 20, 1, "FREE_DESC", List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天10:10去教1楼，至少1个空座", "time-first", "time-first-1"),
                OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.CANDIDATES, AgentEventName.DONE), names(events));
        verify(candidateQueryService).query(
                new CandidateQuery(TOMORROW, "S3", "J1", 1, "FREE_DESC", 1, 20), TRACE);
    }

    @Test
    void slotClarifyQuestionUsesTimeAndPeriodInsteadOfInternalCodes() {
        when(intentParser.parse(anyString(), any())).thenReturn(intent(TODAY, null, "J1", null));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("今天去教1楼有空座吗", "slot-question", "slot-question-1"), OPERATOR, TRACE);

        AgentClarifyPayload clarify = (AgentClarifyPayload) events.get(1).payload();
        assertEquals(List.of(SlotName.SLOT), clarify.missingSlots());
        assertTrue(clarify.question().contains("具体时间"), clarify.question());
        assertTrue(clarify.question().contains("第几节课"), clarify.question());
        assertFalse(clarify.question().contains("S1"), clarify.question());
        assertFalse(clarify.question().contains("S3"), clarify.question());
    }

    @Test
    void tideEmptyCandidatesFallBackWithoutTideEvent() {
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, null, "J1", null, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 5, 2, "MATRIX")), List.of(), List.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("从J1出发，附近", "empty-tide", "tide-empty"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK, AgentEventName.DONE), names(events));
        assertEquals(FallbackReason.NO_VALID_DATA, ((AgentFallbackPayload) events.get(1).payload()).reason());
        assertEquals("J1", ((AgentFallbackPayload) events.get(1).payload()).keep().startPlace());
    }

    @Test
    void tideEmptyNowMessageMapsTimeAndNeverExposesInternalSlotCode() {
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, "J1", null, null, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 0, 0, "FALLBACK")), List.of(), List.of("NO_NOTICE")));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("教1楼现在有空座吗？", "tide-empty-now", "tide-empty-now-1"),
                OPERATOR, TRACE);

        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.NO_VALID_DATA, fallback.reason());
        assertTrue(fallback.message().contains("教1楼"), fallback.message());
        assertTrue(fallback.message().contains("当前时间"), fallback.message());
        assertFalse(fallback.message().contains("最近时段"), fallback.message());
        assertFalse(fallback.message().contains("第9-10节"), fallback.message());
        assertFalse(fallback.message().contains("人数"), fallback.message());
        assertFalse(fallback.message().contains("空教室"), fallback.message());
        assertFalse(fallback.message().contains("没有找到符合条件的教室"), fallback.message());
        assertFalse(fallback.message().matches(".*\\bS\\d+\\b.*"), fallback.message());
    }

    @Test
    void tideEmptyFutureMessageKeepsAskedTimeInsteadOfExposingMappedPeriod() {
        OffsetDateTime arriveAt = TOMORROW.atTime(10, 30).atZone(BEIJING).toOffsetDateTime();
        when(intentParser.parse(anyString(), any())).thenReturn(
                new ParsedIntent(null, null, "J1", null, null, arriveAt, null, null,
                        true, Set.of(), Set.of()));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 0, 0, "FALLBACK")), List.of(), List.of("NO_NOTICE")));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("明天10:30去教1楼有空座吗？", "tide-empty-future", "tide-empty-future-1"),
                OPERATOR, TRACE);

        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.NO_VALID_DATA, fallback.reason());
        assertTrue(fallback.message().contains(TOMORROW + " 10:30"), fallback.message());
        assertFalse(fallback.message().contains("第3-4节"), fallback.message());
        assertFalse(fallback.message().contains("10:15-12:00"), fallback.message());
        assertFalse(fallback.message().contains("人数"), fallback.message());
        assertFalse(fallback.message().contains("空教室"), fallback.message());
        // 内部仍按时间映射出的时段查询，并保留给普通筛选页跳转。
        verify(nearbySearchService).query(new NearbyQuery("J1", arriveAt, null, true, "tide-empty-future"), TRACE);
        assertEquals("S3", fallback.keep().slot());
        assertEquals(arriveAt, fallback.keep().arriveAt());
    }

    @Test
    void tideToolFailuresMapToSpecifiedFallbackReasons() {
        when(intentParser.parse(anyString(), any())).thenReturn(tideIntent(null, null, null, "J1", null, null));
        when(nearbySearchService.query(any(), eq(TRACE)))
                .thenThrow(new BizException(ErrorCode.SERVICE_UNAVAILABLE, "down"))
                .thenThrow(new UpstreamUnavailableException("upstream down"))
                .thenThrow(new BizException(ErrorCode.BAD_REQUEST, "bad arrival"))
                .thenThrow(new IllegalStateException("unexpected"));

        List<FallbackReason> reasons = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            List<AgentStreamEvent> events = service.chat(new AgentChatCommand(
                    "从J1出发，附近", "tide-error-" + i, "tide-error-key-" + i), OPERATOR, TRACE);
            assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK, AgentEventName.DONE), names(events));
            reasons.add(((AgentFallbackPayload) events.get(1).payload()).reason());
        }
        assertEquals(List.of(FallbackReason.LLM_UNAVAILABLE, FallbackReason.LLM_UNAVAILABLE,
                FallbackReason.PARSE_FAILED, FallbackReason.PARSE_FAILED), reasons);
    }

    @Test
    void tideBareTimeReplyCombinesWithConfirmedFutureDate() {
        when(intentParser.parse(eq("明天从J1出发，附近"), any()))
                .thenReturn(tideIntent(TOMORROW, null, null, "J1", null, null));
        when(intentParser.parse(eq("10:00"), any()))
                .thenReturn(tideIntent(null, null, null, null, null, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 5, 2, "MATRIX")),
                List.of(nearbyItem("J1-305", "J1", 4, null, null, "HIGH")), List.of()));

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天从J1出发，附近", "bare-time", "bare-time-1"), OPERATOR, TRACE);
        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.CLARIFY, AgentEventName.DONE), names(first));
        assertEquals(List.of(SlotName.ARRIVE_AT),
                ((AgentClarifyPayload) first.get(1).payload()).missingSlots());

        List<AgentStreamEvent> second = service.chat(
                new AgentChatCommand("10:00", "bare-time", "bare-time-2"), OPERATOR, TRACE);
        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.TIDE, AgentEventName.DONE), names(second));
        verify(nearbySearchService).query(new NearbyQuery("J1",
                TOMORROW.atTime(10, 0).atZone(BEIJING).toOffsetDateTime(), null, false, "bare-time"), TRACE);
    }

    @Test
    void tideTravelModePersistsAcrossClarifyAndUpdatesWhenExplicitlyChanged() {
        when(intentParser.parse(eq("明天步行去附近找空教室"), any()))
                .thenReturn(tideIntent(TOMORROW, null, null, "J1", null, null));
        when(intentParser.parse(eq("明天骑车去附近找空教室"), any()))
                .thenReturn(tideIntent(TOMORROW, null, null, "J1", null, null));
        when(intentParser.parse(eq("10:00"), any()))
                .thenReturn(tideIntent(null, null, null, null, null, null));
        when(nearbySearchService.query(any(), eq(TRACE))).thenReturn(nearbyResult(
                List.of(nearbyBuilding("J1", 5, 2, "MATRIX")),
                List.of(nearbyItem("J1-305", "J1", 4, null, null, "HIGH")), List.of()));

        List<AgentStreamEvent> first = service.chat(
                new AgentChatCommand("明天步行去附近找空教室", "mode-keep", "mode-keep-1"), OPERATOR, TRACE);
        assertEquals(List.of(SlotName.ARRIVE_AT),
                ((AgentClarifyPayload) first.get(1).payload()).missingSlots());
        List<AgentStreamEvent> second = service.chat(
                new AgentChatCommand("10:00", "mode-keep", "mode-keep-2"), OPERATOR, TRACE);
        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.TIDE, AgentEventName.DONE), names(second));
        verify(nearbySearchService).query(new NearbyQuery("J1",
                TOMORROW.atTime(10, 0).atZone(BEIJING).toOffsetDateTime(), TravelMode.WALK, false, "mode-keep"), TRACE);

        List<AgentStreamEvent> change1 = service.chat(
                new AgentChatCommand("明天骑车去附近找空教室", "mode-change", "mode-change-1"), OPERATOR, TRACE);
        assertEquals(List.of(SlotName.ARRIVE_AT),
                ((AgentClarifyPayload) change1.get(1).payload()).missingSlots());
        List<AgentStreamEvent> change2 = service.chat(
                new AgentChatCommand("10:00", "mode-change", "mode-change-2"), OPERATOR, TRACE);
        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA,
                AgentEventName.TIDE, AgentEventName.DONE), names(change2));
        verify(nearbySearchService).query(new NearbyQuery("J1",
                TOMORROW.atTime(10, 0).atZone(BEIJING).toOffsetDateTime(), TravelMode.RIDE, false, "mode-change"), TRACE);
    }

    @Test
    void openRuleIntentRendersScheduleFromOpeningRuleToolWithoutCandidateSearch() {
        when(intentParser.parse(anyString(), any())).thenReturn(
                infoIntent(AgentIntent.OPEN_RULE, null, null));
        when(resourceQuery.getOpeningSlotMapping(TRACE)).thenReturn(new OpeningSlotMapping(
                Map.of("S1", "1-2", "S2", "1-2", "S3", "3-4"),
                Map.of("1-2", new SlotWindow(LocalTime.of(8, 0), LocalTime.of(9, 40)))));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("教1楼开放时间是什么", null, "k-open-rule"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA, AgentEventName.DONE), names(events));
        String text = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(text.contains("第1-2节 08:00-09:40"), text);
        assertTrue(text.contains("第3-4节 10:15-12:00"), text);
        assertFalse(text.contains("S1"), "面向用户不展示内部时段编号 S1/S2");
        assertFalse(text.contains("S3"), "面向用户不展示内部时段编号 S3");
        assertEquals("AGENT_SEARCH", audits.get(0).action());
        assertEquals("OK", audits.get(0).reason());
        verify(candidateQueryService, never()).query(any(), anyString());
        verifyNoInteractions(nearbySearchService);
    }

    @Test
    void roomInfoWithoutBuildingListsTeachingBuildingsFromDirectoryTool() {
        when(intentParser.parse(anyString(), any())).thenReturn(
                infoIntent(AgentIntent.ROOM_INFO, null, null));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("学校有哪些教学楼", null, "k-room-info-dir"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA, AgentEventName.DONE), names(events));
        String text = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(text.contains("教1楼"), text);
        assertTrue(text.contains("J1"), text);
        verify(candidateQueryService, never()).query(any(), anyString());
    }

    @Test
    void roomInfoWithBuildingListsRoomsFromEligibilityTool() {
        when(intentParser.parse(anyString(), any())).thenReturn(
                infoIntent(AgentIntent.ROOM_INFO, "J1", null));
        when(resourceQuery.listRoomEligibility(any(), anyString(), eq("J1"), eq(TRACE)))
                .thenReturn(new EligibilitySnapshot(List.of(
                        roomEligibility("J1-305", "305", RoomEligibility.AVAILABLE),
                        roomEligibility("J1-306", "306", RoomEligibility.UNAVAILABLE)), List.of(), "SNAP-1"));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("教1楼有哪些教室", null, "k-room-info-list"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA, AgentEventName.DONE), names(events));
        String text = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(text.contains("教1楼共有 2 间教室：305、306"), text);
        verify(candidateQueryService, never()).query(any(), anyString());
    }

    @Test
    void roomStatusCombinesEligibilityMonitorAndRestrictionsWithoutFabricating() {
        MonitorQueryPort monitor = mock(MonitorQueryPort.class);
        GovernanceQueryPort governance = mock(GovernanceQueryPort.class);
        useStatusDeps(monitor, governance);
        when(intentParser.parse(anyString(), any())).thenReturn(
                infoIntent(AgentIntent.ROOM_STATUS, "J1", "305"));
        when(resourceQuery.listRoomEligibility(any(), anyString(), eq("J1"), eq(TRACE)))
                .thenReturn(new EligibilitySnapshot(List.of(
                        roomEligibility("J1-305", "305", RoomEligibility.AVAILABLE)), List.of(), "SNAP-1"));
        when(monitor.getLatestState("J1-305", TRACE)).thenReturn(Optional.of(new MonitorFrame(
                "J1-305", 1, FIXED_NOW.minusSeconds(5), List.of(
                new SeatState("POS-01", SeatState.AVAILABLE, true),
                new SeatState("POS-02", SeatState.AVAILABLE, true),
                new SeatState("POS-03", SeatState.OCCUPIED, true),
                new SeatState("POS-04", SeatState.AVAILABLE, false)))));
        when(governance.getRestrictionSnapshot("J1-305", 1, TRACE)).thenReturn(
                new RestrictionSnapshot("J1-305", 1, 1, List.of(new RestrictionItem("POS-02", true, "TEACHER"))));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("教1楼305现在有没有空座", null, "k-room-status"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA, AgentEventName.DONE), names(events));
        String text = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(text.contains("教1楼 305"), text);
        assertTrue(text.contains("当前开放"), text);
        assertTrue(text.contains("当前有 1 个可推荐空座"), text);
        assertEquals("AGENT_SEARCH", audits.get(0).action());
        assertEquals("OK", audits.get(0).reason());
        verify(monitor).getLatestState("J1-305", TRACE);
        verify(governance).getRestrictionSnapshot("J1-305", 1, TRACE);
        verify(candidateQueryService, never()).query(any(), anyString());
    }

    @Test
    void roomStatusWithoutMonitorSnapshotSaysUnknownInsteadOfZero() {
        MonitorQueryPort monitor = mock(MonitorQueryPort.class);
        GovernanceQueryPort governance = mock(GovernanceQueryPort.class);
        useStatusDeps(monitor, governance);
        when(intentParser.parse(anyString(), any())).thenReturn(
                infoIntent(AgentIntent.ROOM_STATUS, "J1", "305"));
        when(resourceQuery.listRoomEligibility(any(), anyString(), eq("J1"), eq(TRACE)))
                .thenReturn(new EligibilitySnapshot(List.of(
                        roomEligibility("J1-305", "305", RoomEligibility.AVAILABLE)), List.of(), "SNAP-1"));
        when(monitor.getLatestState("J1-305", TRACE)).thenReturn(Optional.empty());

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("教1楼305现在有没有空座", null, "k-room-status-nodata"), OPERATOR, TRACE);

        String text = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(text.contains("暂无最新监测数据"), text);
        assertFalse(text.contains("0 个"), text);
        assertTrue(text.contains("第"), "教室状态使用“第几节 + 时间”表达时段：" + text);
        assertFalse(text.matches(".*\\bS\\d+\\b.*"), "教室状态不得展示内部时段编号：" + text);
        verifyNoInteractions(governance);
    }

    @Test
    void roomStatusMissingRoomFallsBackWithNoValidData() {
        MonitorQueryPort monitor = mock(MonitorQueryPort.class);
        GovernanceQueryPort governance = mock(GovernanceQueryPort.class);
        useStatusDeps(monitor, governance);
        when(intentParser.parse(anyString(), any())).thenReturn(
                infoIntent(AgentIntent.ROOM_STATUS, "J1", "999"));
        when(resourceQuery.listRoomEligibility(any(), anyString(), eq("J1"), eq(TRACE)))
                .thenReturn(new EligibilitySnapshot(List.of(
                        roomEligibility("J1-305", "305", RoomEligibility.AVAILABLE)), List.of(), "SNAP-1"));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("教1楼999现在有没有空座", null, "k-room-status-miss"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK, AgentEventName.DONE), names(events));
        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.NO_VALID_DATA, fallback.reason());
        assertEquals("未找到该教室，请核对教学楼和房间号。", fallback.message());
        assertEquals("AGENT_FALLBACK", audits.get(0).action());
        verifyNoInteractions(monitor, governance);
    }

    @Test
    void roomStatusUpstreamFailureFallsBackAsUnavailable() {
        MonitorQueryPort monitor = mock(MonitorQueryPort.class);
        GovernanceQueryPort governance = mock(GovernanceQueryPort.class);
        useStatusDeps(monitor, governance);
        when(intentParser.parse(anyString(), any())).thenReturn(
                infoIntent(AgentIntent.ROOM_STATUS, "J1", "305"));
        when(resourceQuery.listRoomEligibility(any(), anyString(), eq("J1"), eq(TRACE)))
                .thenReturn(new EligibilitySnapshot(List.of(
                        roomEligibility("J1-305", "305", RoomEligibility.AVAILABLE)), List.of(), "SNAP-1"));
        when(monitor.getLatestState("J1-305", TRACE)).thenThrow(new UpstreamUnavailableException("monitor down"));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("教1楼305现在有没有空座", null, "k-room-status-down"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK, AgentEventName.DONE), names(events));
        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.LLM_UNAVAILABLE, fallback.reason());
        assertEquals("暂时无法获取教室实时状态，请稍后再试。", fallback.message());
        assertEquals("AGENT_FALLBACK", audits.get(0).action());
    }

    @Test
    void roomStatusWithoutRoomNumberAsksForSpecificRoomWithoutCallingTool() {
        MonitorQueryPort monitor = mock(MonitorQueryPort.class);
        GovernanceQueryPort governance = mock(GovernanceQueryPort.class);
        useStatusDeps(monitor, governance);
        when(intentParser.parse(anyString(), any())).thenReturn(
                infoIntent(AgentIntent.ROOM_STATUS, "J1", null));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("教1楼现在有课吗", null, "k-room-status-noroom"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.DELTA, AgentEventName.DONE), names(events));
        String text = ((AgentDeltaPayload) events.get(1).payload()).text();
        assertTrue(text.contains("房间号"), text);
        verifyNoInteractions(monitor, governance);
        verifyNoInteractions(candidateQueryService);
    }

    private void useStatusDeps(MonitorQueryPort monitor, GovernanceQueryPort governance) {
        service.close();
        service = new AgentChatService(intentParser, resourceQuery, candidateQueryService, nearbySearchService,
                monitor, governance, properties, audits::add, new InMemoryProjectionCacheFactory(), FIXED_CLOCK);
    }

    private static ParsedIntent infoIntent(AgentIntent intent, String building, String roomNo) {
        return new ParsedIntent(null, null, building, null, null, null, null, null,
                false, Set.of(), Set.of(), intent, roomNo);
    }

    private static RoomEligibility roomEligibility(String roomId, String roomNo, String eligibility) {
        return new RoomEligibility(roomId, "J1", "教1楼", 3, roomNo, "公用多媒体", eligibility,
                RoomEligibility.AVAILABLE.equals(eligibility) ? null : "NOT_OPEN", false,
                "NTC-1", "RULE-1", TODAY + "T08:00:00+08:00", TODAY.plusDays(7) + "T22:00:00+08:00");
    }

    private static ParsedIntent tideIntent(LocalDate date, String slot, String building, String start,
                                           OffsetDateTime arriveAt, Integer walkLimit) {
        return new ParsedIntent(date, slot, building, null, start, arriveAt, null, walkLimit,
                true, Set.of(), Set.of());
    }

    private static NearbyResult nearbyResult(List<NearbyBuilding> buildings, List<NearbyRoomItem> items,
                                             List<String> reasons) {
        OffsetDateTime generated = FIXED_LOCAL_NOW;
        return new NearbyResult("rec-1", buildings, items, reasons, "tide-1.0", "floor-1.0",
                generated, generated.plusSeconds(60), List.of(), "外层 message 不得进入 tide");
    }

    private static NearbyBuilding nearbyBuilding(String id, int walk, int ride, String source) {
        return new NearbyBuilding(id, "J1".equals(id) ? "教1楼" : "教2楼", walk, ride, source);
    }

    private static NearbyRoomItem nearbyItem(String roomId, String building, Integer now,
                                             Integer low, Integer high, String probability) {
        return new NearbyRoomItem(roomId, building, 3, roomId.substring(roomId.indexOf('-') + 1),
                "AVAILABLE", now, low, high, probability, "REALTIME", "MEASURED", 0,
                "楼内排序");
    }

    private static List<AgentEventName> names(List<AgentStreamEvent> events) {
        return events.stream().map(AgentStreamEvent::name).toList();
    }

    private static ParsedIntent intent(LocalDate date, String slot, String building, Integer minFree) {
        return new ParsedIntent(date, slot, building, minFree, null, null, null, null,
                false, Set.of(), Set.of());
    }

    private static RoomCandidate candidate(String roomId, String roomNo, Integer free, StaleState stale) {
        return new RoomCandidate(roomId, "J1", 3, roomNo, "ELIGIBLE", "S3", free,
                FIXED_LOCAL_NOW, stale, "FREE_DESC");
    }
}
