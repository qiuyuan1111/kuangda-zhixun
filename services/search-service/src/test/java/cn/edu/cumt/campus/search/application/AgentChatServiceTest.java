package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.IntentParserUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import cn.edu.cumt.campus.search.domain.model.agent.AgentAuditRecord;
import cn.edu.cumt.campus.search.domain.model.agent.AgentCandidatesPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentClarifyPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentDeltaPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentEventName;
import cn.edu.cumt.campus.search.domain.model.agent.AgentFallbackPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentKeep;
import cn.edu.cumt.campus.search.domain.model.agent.AgentRejectedPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentStreamEvent;
import cn.edu.cumt.campus.search.domain.model.agent.FallbackReason;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;
import cn.edu.cumt.campus.search.domain.model.agent.SlotName;
import cn.edu.cumt.campus.search.domain.port.AgentAuditPort;
import cn.edu.cumt.campus.search.domain.port.IntentParserPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    private static final LocalDate TODAY = LocalDate.now(BEIJING);
    private static final LocalDate TOMORROW = TODAY.plusDays(1);
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655440000";
    private static final String OPERATOR = "stu-1";
    private static final List<BuildingBrief> BUILDINGS = List.of(
            new BuildingBrief("J1", "教1楼", "TEACHING"));

    private IntentParserPort intentParser;
    private ResourceQueryPort resourceQuery;
    private CandidateQueryService candidateQueryService;
    private SearchProperties properties;
    private List<AgentAuditRecord> audits;
    private AgentChatService service;

    @BeforeEach
    void setUp() {
        intentParser = mock(IntentParserPort.class);
        resourceQuery = mock(ResourceQueryPort.class);
        candidateQueryService = mock(CandidateQueryService.class);
        audits = new ArrayList<>();
        AgentAuditPort auditPort = audits::add;
        properties = new SearchProperties();
        properties.getOpenWeek().setEnabled(false);
        when(resourceQuery.listBuildings(TRACE)).thenReturn(BUILDINGS);
        service = new AgentChatService(intentParser, resourceQuery, candidateQueryService,
                properties, auditPort, new InMemoryProjectionCacheFactory());
    }

    @AfterEach
    void tearDown() {
        service.close();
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
        OffsetDateTime past = OffsetDateTime.now(BEIJING).minusHours(2);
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
    void tideConditionFallsBackWithoutInventingDistanceOrSeatValues() {
        OffsetDateTime future = OffsetDateTime.now(BEIJING).plusHours(2);
        when(intentParser.parse(anyString(), any())).thenReturn(new ParsedIntent(
                TOMORROW, "S3", null, 1, "J1", future, Boolean.TRUE, 10, true,
                Set.of(), Set.of()));

        List<AgentStreamEvent> events = service.chat(
                new AgentChatCommand("从教1楼出发10分钟内到，只在本楼", null, "k-19"), OPERATOR, TRACE);

        assertEquals(List.of(AgentEventName.SESSION, AgentEventName.FALLBACK,
                AgentEventName.DONE), names(events));
        AgentFallbackPayload fallback = (AgentFallbackPayload) events.get(1).payload();
        assertEquals(FallbackReason.LLM_UNAVAILABLE, fallback.reason());
        assertTrue(fallback.message().contains("潮汐"));
        assertEquals("J1", fallback.keep().startPlace());
        assertEquals(Integer.valueOf(10), fallback.keep().walkLimit());
        verify(candidateQueryService, never()).query(any(), anyString());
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
                OffsetDateTime.now(BEIJING), stale, "FREE_DESC");
    }
}
