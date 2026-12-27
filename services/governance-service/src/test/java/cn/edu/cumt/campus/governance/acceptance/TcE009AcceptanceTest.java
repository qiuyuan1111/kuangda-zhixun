package cn.edu.cumt.campus.governance.acceptance;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthRulePolicy;
import cn.edu.cumt.campus.governance.domain.HealthSignal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TcE009AcceptanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TC-E-009 故障注入健康事件验收用例")
class TcE009AcceptanceTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String EVENTS = "/api/v1/governance/health-events";
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655441101";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final HealthDiagnosisService healthDiagnosisService;

    @Autowired
    TcE009AcceptanceTest(
            MockMvc mockMvc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            HealthDiagnosisService healthDiagnosisService
    ) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.healthDiagnosisService = healthDiagnosisService;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        jdbcTemplate.update("DELETE FROM idempotency_record");
    }

    private static String scopeA(String buildingId, String periodPair) {
        return "{\"campus\":\"南湖校区\",\"buildingId\":\"" + buildingId + "\","
                + "\"venueCategory\":\"公用多媒体\",\"date\":\"2026-12-16\",\"periodPair\":\"" + periodPair + "\"}";
    }

    private static String scopeB(String roomId, String cameraId) {
        return "{\"roomId\":\"" + roomId + "\",\"cameraId\":\"" + cameraId + "\"}";
    }

    private HealthEvent injectFault(
            String source,
            String healthType,
            String scopeKey,
            String scopeJson,
            String roomId
    ) {
        Instant occurredAt = Instant.now().minusMillis(5);
        return healthDiagnosisService.recordSignal(new HealthSignal(
                source, healthType, scopeKey, scopeJson, roomId, null,
                occurredAt, null, null, TRACE_1)).orElseThrow();
    }

    private ResultActions getJson(String path, String authorization, String traceId) throws Exception {
        MockHttpServletRequestBuilder request = get(path);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (traceId != null) {
            request.header("X-Trace-Id", traceId);
        }
        return mockMvc.perform(request);
    }

    private JsonNode responseJson(ResultActions result) throws Exception {
        String body = result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }

    private JsonNode assertSuccess(ResultActions result, String traceId) throws Exception {
        result.andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", traceId))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        JsonNode root = responseJson(result);
        assertEquals(4, root.size());
        assertEquals(0, root.get("code").asInt());
        assertEquals(traceId, root.get("traceId").asText());
        return root.get("data");
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }

    @Test
    @DisplayName("TC-E-009-01 故障注入：五类约定故障生成可区分、可追踪且本地检测 ≤10 秒的 OPEN 事件")
    void faultInjectionCreatesDistinctEventsWithinTenSeconds() throws Exception {
        HealthEvent expired = injectFault(
                "A", "EXPIRED", "scope:南湖校区:B2:公用多媒体:2026-12-16:3-4",
                scopeA("B2", "3-4"), null);
        HealthEvent fetchFailed = injectFault(
                "A", "FETCH_FAILED", "scope:南湖校区:B3:公用多媒体:2026-12-16:5-6",
                scopeA("B3", "5-6"), null);
        HealthEvent paused = injectFault(
                "B", "PAUSED", "B2-A302:cam-1", scopeB("B2-A302", "cam-1"), "B2-A302");
        HealthEvent streamLost = injectFault(
                "B", "STREAM_LOST", "B2-A303:cam-2", scopeB("B2-A303", "cam-2"), "B2-A303");
        HealthEvent inferenceFailed = injectFault(
                "B", "INFERENCE_FAILED", "B2-A304:cam-3", scopeB("B2-A304", "cam-3"), "B2-A304");

        List<HealthEvent> events = List.of(expired, fetchFailed, paused, streamLost, inferenceFailed);
        Set<String> eventIds = new HashSet<>();
        Set<String> pairs = new HashSet<>();
        for (HealthEvent event : events) {
            assertEquals("OPEN", event.status());
            assertTrue(eventIds.add(event.eventId()));
            pairs.add(event.sourceModule() + ":" + event.healthType());
            long delayMs = Duration.between(event.occurredAt(), event.detectedAt()).toMillis();
            assertTrue(delayMs >= 0 && delayMs <= 10_000, "local detection latency must be <= 10s");
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM health_event_log WHERE event_id = ? AND action = 'DETECT'",
                    Integer.class, event.eventId()));
        }
        assertEquals(5, eventIds.size());
        assertEquals(Set.of(
                "A:EXPIRED", "A:FETCH_FAILED", "B:PAUSED", "B:STREAM_LOST", "B:INFERENCE_FAILED"), pairs);
        assertEquals(5, count("health_event"));
        assertEquals(5, count("health_event_log"));

        JsonNode list = assertSuccess(getJson(EVENTS + "?status=OPEN&pageSize=10", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(5, list.get("total").asInt());
        assertEquals(5, list.get("items").size());
        Set<String> listedPairs = new HashSet<>();
        for (JsonNode item : list.get("items")) {
            assertEquals("OPEN", item.get("status").asText());
            listedPairs.add(item.get("sourceModule").asText() + ":" + item.get("healthType").asText());
        }
        assertEquals(pairs, listedPairs);

        JsonNode roomFiltered = assertSuccess(
                getJson(EVENTS + "?roomId=B2-A302", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, roomFiltered.get("total").asInt());
        JsonNode pausedItem = roomFiltered.get("items").get(0);
        assertEquals(paused.eventId(), pausedItem.get("eventId").asText());
        assertEquals("B", pausedItem.get("sourceModule").asText());
        assertEquals("PAUSED", pausedItem.get("healthType").asText());

        JsonNode detail = assertSuccess(
                getJson(EVENTS + "/" + paused.eventId(), ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(paused.eventId(), detail.get("eventId").asText());
        assertEquals("PAUSED", detail.get("healthType").asText());
        assertEquals("OPEN", detail.get("status").asText());
        assertEquals(1, detail.get("logs").size());
        JsonNode log = detail.get("logs").get(0);
        assertEquals("DETECT", log.get("action").asText());
        assertEquals("B2-A302:cam-1", log.get("evidence").get("scopeKey").asText());
        assertEquals("PAUSED", log.get("evidence").get("healthType").asText());
        assertEquals("B2-A302", log.get("evidence").get("roomId").asText());
    }

    @Test
    @DisplayName("TC-E-009-02 恢复信号：A RECOVERED 与 B recoveredAt 将活动事件置为 RECOVERED 并可追踪")
    void recoveryMarksEventsRecoveredAndTrackable() throws Exception {
        String scopeAKey = "scope:南湖校区:B2:公用多媒体:2026-12-16:3-4";
        String scopeBKey = "B2-A302:cam-1";
        HealthEvent expired = injectFault("A", "EXPIRED", scopeAKey, scopeA("B2", "3-4"), null);
        HealthEvent streamLost = injectFault("B", "STREAM_LOST", scopeBKey, scopeB("B2-A302", "cam-1"), "B2-A302");
        Instant now = Instant.now().minusMillis(5);

        HealthEvent recoveredA = healthDiagnosisService.recordSignal(new HealthSignal(
                "A", "RECOVERED", scopeAKey, scopeA("B2", "3-4"), null, null,
                now, null, now, TRACE_1)).orElseThrow();
        assertEquals(expired.eventId(), recoveredA.eventId());
        assertEquals("RECOVERED", recoveredA.status());

        HealthEvent recoveredB = healthDiagnosisService.recordSignal(new HealthSignal(
                "B", "STREAM_LOST", scopeBKey, scopeB("B2-A302", "cam-1"), "B2-A302", null,
                now, null, now, TRACE_1)).orElseThrow();
        assertEquals(streamLost.eventId(), recoveredB.eventId());
        assertEquals("RECOVERED", recoveredB.status());

        assertEquals(2, count("health_event"));
        assertEquals(4, count("health_event_log"));
        JsonNode recovered = assertSuccess(getJson(EVENTS + "?status=RECOVERED", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(2, recovered.get("total").asInt());
        JsonNode open = assertSuccess(getJson(EVENTS + "?status=OPEN", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(0, open.get("total").asInt());

        for (String eventId : List.of(expired.eventId(), streamLost.eventId())) {
            JsonNode detail = assertSuccess(getJson(EVENTS + "/" + eventId, ADMIN_TOKEN, TRACE_1), TRACE_1);
            assertEquals("RECOVERED", detail.get("status").asText());
            JsonNode logs = detail.get("logs");
            assertEquals(2, logs.size());
            assertEquals("DETECT", logs.get(0).get("action").asText());
            assertEquals("RECOVER", logs.get(1).get("action").asText());
            assertTrue(logs.get(1).get("evidence").has("recoveredAt"));
        }
    }

    @Test
    @DisplayName("TC-E-009-03 不误报：健康心跳不触发事件，不同来源/作用域不误合并，同源去重不新增")
    void noFalsePositivesForHealthyHeartbeatAndScopeIsolation() {
        HealthRulePolicy policy = healthDiagnosisService.rulePolicy();
        Instant now = Instant.now();
        assertFalse(policy.isStale(now.minusSeconds(30), now));
        assertFalse(policy.isStale(now.minusSeconds(90), now));
        assertTrue(policy.isStale(now.minusSeconds(91), now));
        assertEquals(0, count("health_event"));

        HealthEvent room1 = injectFault("B", "STREAM_LOST", "B2-A301:cam-1", scopeB("B2-A301", "cam-1"), "B2-A301");
        HealthEvent room2 = injectFault("B", "STREAM_LOST", "B2-A302:cam-1", scopeB("B2-A302", "cam-1"), "B2-A302");
        assertNotEquals(room1.eventId(), room2.eventId());
        assertEquals(2, count("health_event"));

        Instant duplicateOccurred = Instant.now().minusMillis(5);
        HealthEvent merged = healthDiagnosisService.recordSignal(new HealthSignal(
                "B", "STREAM_LOST", "B2-A301:cam-1", scopeB("B2-A301", "cam-1"), "B2-A301", "WARN",
                duplicateOccurred, duplicateOccurred, null, TRACE_1)).orElseThrow();
        assertEquals(room1.eventId(), merged.eventId());
        assertEquals(2, merged.version());
        assertEquals(2, count("health_event"));
        assertEquals(3, count("health_event_log"));

        HealthEvent sourceA = injectFault(
                "A", "STREAM_LOST", "B2-A301:cam-1", scopeA("B2", "3-4"), null);
        assertNotEquals(room1.eventId(), sourceA.eventId());
        assertEquals(3, count("health_event"));
    }
}
