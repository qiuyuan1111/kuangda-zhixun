package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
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
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HealthEventIntegrationTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HealthEventIntegrationTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String RESOURCE_ADMIN_TOKEN = "Bearer test-admin-token";
    private static final String EVENTS = "/api/v1/governance/health-events";
    private static final Instant T0 = Instant.parse("2026-12-16T02:00:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655441001";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655441002";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final HealthDiagnosisService healthDiagnosisService;

    @Autowired
    HealthEventIntegrationTest(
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

    private static String scopeA() {
        return "{\"campus\":\"南湖校区\",\"buildingId\":\"B2\",\"venueCategory\":\"公用多媒体\","
                + "\"date\":\"2026-12-16\",\"periodPair\":\"3-4\"}";
    }

    private static String scopeB(String roomId, String cameraId) {
        return "{\"roomId\":\"" + roomId + "\",\"cameraId\":\"" + cameraId + "\"}";
    }

    private HealthSignal signal(
            String source,
            String healthType,
            String scopeKey,
            String scopeJson,
            String roomId,
            Instant occurredAt,
            Instant lastValidAt,
            Instant recoveredAt,
            String traceId
    ) {
        return new HealthSignal(source, healthType, scopeKey, scopeJson, roomId, null,
                occurredAt, lastValidAt, recoveredAt, traceId);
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

    private void assertError(ResultActions result, int httpStatus, int code, String traceId) throws Exception {
        result.andExpect(status().is(httpStatus))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        JsonNode root = responseJson(result);
        assertEquals(4, root.size());
        assertEquals(code, root.get("code").asInt());
        assertTrue(root.get("data").isNull());
        assertEquals(traceId, root.get("traceId").asText());
        assertEquals(traceId, result.andReturn().getResponse().getHeader("X-Trace-Id"));
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }

    private String insertAEvent(String healthType, Instant occurredAt) {
        String scopeKey = "scope:南湖校区:B2:公用多媒体:2026-12-16:3-4";
        HealthEvent event = healthDiagnosisService.recordSignal(signal(
                "A", healthType, scopeKey, scopeA(), null, occurredAt, null, null, TRACE_1)).orElseThrow();
        return event.eventId();
    }

    @Test
    @DisplayName("健康事件去重合并与恢复：同源 OPEN 事件合并、恢复后可新建")
    void deduplicatesSameSourceAndCreatesNewAfterRecovery() {
        String scopeKey = "scope:南湖校区:B2:公用多媒体:2026-12-16:3-4";
        HealthEvent first = healthDiagnosisService.recordSignal(signal(
                "A", "FETCH_FAILED", scopeKey, scopeA(), null, T0, T0, null, TRACE_1)).orElseThrow();
        assertEquals("OPEN", first.status());
        assertEquals(1, first.version());
        assertEquals(1, count("health_event"));
        assertEquals(1, count("health_event_log"));

        HealthEvent second = healthDiagnosisService.recordSignal(new HealthSignal(
                "A", "FETCH_FAILED", scopeKey, scopeA(), null, "WARN",
                T0.plusSeconds(60), T0.plusSeconds(55), null, TRACE_2)).orElseThrow();
        assertEquals(first.eventId(), second.eventId());
        assertEquals("OPEN", second.status());
        assertEquals(2, second.version());
        assertEquals("WARN", second.severity());
        assertEquals(1, count("health_event"));
        assertEquals(2, count("health_event_log"));
        assertEquals("DEDUP_MERGE", jdbcTemplate.queryForObject(
                "SELECT action FROM health_event_log ORDER BY log_id DESC LIMIT 1", String.class));
        assertEquals(T0, jdbcTemplate.queryForObject(
                "SELECT occurred_at FROM health_event WHERE event_id = ?",
                java.time.LocalDateTime.class, first.eventId()).toInstant(java.time.ZoneOffset.UTC));

        HealthEvent recovered = healthDiagnosisService.recordSignal(signal(
                "A", "RECOVERED", scopeKey, scopeA(), null, T0.plusSeconds(120), null,
                T0.plusSeconds(120), TRACE_1)).orElseThrow();
        assertEquals(first.eventId(), recovered.eventId());
        assertEquals("RECOVERED", recovered.status());
        assertEquals(3, recovered.version());
        assertEquals("RECOVERED", jdbcTemplate.queryForObject(
                "SELECT status FROM health_event WHERE event_id = ?", String.class, first.eventId()));
        assertEquals("RECOVER", jdbcTemplate.queryForObject(
                "SELECT action FROM health_event_log ORDER BY log_id DESC LIMIT 1", String.class));

        HealthEvent afterRecovery = healthDiagnosisService.recordSignal(signal(
                "A", "FETCH_FAILED", scopeKey, scopeA(), null, T0.plusSeconds(180), null, null, TRACE_2)).orElseThrow();
        assertNotEquals(first.eventId(), afterRecovery.eventId());
        assertEquals("OPEN", afterRecovery.status());
        assertEquals(2, count("health_event"));

        Optional<HealthEvent> ignoredRecovery = healthDiagnosisService.recordSignal(signal(
                "B", "STREAM_LOST", "B2-A302:cam-x", scopeB("B2-A302", "cam-x"), "B2-A302",
                T0, null, T0.plusSeconds(10), TRACE_1));
        assertTrue(ignoredRecovery.isEmpty());
        assertEquals(2, count("health_event"));
    }

    @Test
    @DisplayName("B 监控异常信号：recoveredAt 恢复匹配 OPEN 事件，非法信号拒绝")
    void bMonitorSignalRecoveryAndValidation() {
        String scopeKey = "B2-A302:camera-1";
        HealthEvent event = healthDiagnosisService.recordSignal(signal(
                "B", "STREAM_LOST", scopeKey, scopeB("B2-A302", "camera-1"), "B2-A302",
                T0, T0.minusSeconds(10), null, TRACE_1)).orElseThrow();
        assertEquals("OPEN", event.status());
        assertEquals("B2-A302", event.roomId());
        HealthEvent merged = healthDiagnosisService.recordSignal(signal(
                "B", "STREAM_LOST", scopeKey, scopeB("B2-A302", "camera-1"), "B2-A302",
                T0.plusSeconds(30), T0.plusSeconds(25), null, TRACE_2)).orElseThrow();
        assertEquals(event.eventId(), merged.eventId());
        assertEquals(2, merged.version());
        assertEquals("DEDUP_MERGE", jdbcTemplate.queryForObject(
                "SELECT action FROM health_event_log ORDER BY log_id DESC LIMIT 1", String.class));

        HealthEvent recovered = healthDiagnosisService.recordSignal(signal(
                "B", "STREAM_LOST", scopeKey, scopeB("B2-A302", "camera-1"), "B2-A302",
                T0.plusSeconds(90), T0.plusSeconds(80), T0.plusSeconds(90), TRACE_1)).orElseThrow();
        assertEquals(event.eventId(), recovered.eventId());
        assertEquals("RECOVERED", recovered.status());
        assertEquals(T0.plusSeconds(90), recovered.recoveredAt());
        assertEquals(3, count("health_event_log"));

        assertThrows(ApiException.class, () -> healthDiagnosisService.recordSignal(null));
        assertBadRequest(signal("C", "X", scopeKey, scopeB("B2-A302", "camera-1"), null, T0, null, null, TRACE_1));
        assertBadRequest(signal("B", "", scopeKey, scopeB("B2-A302", "camera-1"), null, T0, null, null, TRACE_1));
        assertBadRequest(signal("B", "STREAM_LOST", "", scopeB("B2-A302", "camera-1"), null, T0, null, null, TRACE_1));
        assertBadRequest(signal("B", "STREAM_LOST", scopeKey, "not-json", null, T0, null, null, TRACE_1));
        assertBadRequest(signal("B", "STREAM_LOST", scopeKey, "\"text\"", null, T0, null, null, TRACE_1));
        assertBadRequest(signal("B", "STREAM_LOST", scopeKey, scopeB("B2-A302", "camera-1"),
                null, null, null, null, TRACE_1));
        assertBadRequest(signal("B", "STREAM_LOST", scopeKey, scopeB("B2-A302", "camera-1"), null,
                T0, null, T0.minusSeconds(1), TRACE_1));
        assertBadRequest(signal("B", "STREAM_LOST", scopeKey, scopeB("B2-A302", "camera-1"), null,
                T0, null, null, "T".repeat(37)));
        assertEquals(1, count("health_event"));
    }

    private void assertBadRequest(HealthSignal signal) {
        ApiException exception = assertThrows(ApiException.class,
                () -> healthDiagnosisService.recordSignal(signal));
        assertEquals(ErrorCode.BAD_REQUEST, exception.errorCode());
    }

    @Test
    @DisplayName("E-API-20/21：仅治理管理员可查询，分页筛选与详情日志证据符合契约")
    void queriesRequireAdminAndExposeEventsAndLogs() throws Exception {
        String eventA = insertAEvent("FETCH_FAILED", T0);
        String scopeKeyB = "B2-A302:camera-1";
        HealthEvent eventB = healthDiagnosisService.recordSignal(signal(
                "B", "STREAM_LOST", scopeKeyB, scopeB("B2-A302", "camera-1"), "B2-A302",
                T0.plusSeconds(60), T0.plusSeconds(50), null, TRACE_1)).orElseThrow();
        healthDiagnosisService.recordSignal(signal(
                "B", "STREAM_LOST", scopeKeyB, scopeB("B2-A302", "camera-1"), "B2-A302",
                T0.plusSeconds(90), T0.plusSeconds(80), null, TRACE_2)).orElseThrow();
        HealthEvent recoveredB = healthDiagnosisService.recordSignal(signal(
                "B", "STREAM_LOST", scopeKeyB, scopeB("B2-A302", "camera-1"), "B2-A302",
                T0.plusSeconds(120), T0.plusSeconds(110), T0.plusSeconds(120), TRACE_2)).orElseThrow();
        assertEquals(eventB.eventId(), recoveredB.eventId());
        String eventOther = healthDiagnosisService.recordSignal(signal(
                "B", "INFERENCE_FAILED", "B2-A303:camera-2", scopeB("B2-A303", "camera-2"), "B2-A303",
                T0.plusSeconds(180), T0.plusSeconds(170), null, TRACE_1)).orElseThrow().eventId();

        assertError(getJson(EVENTS, null, TRACE_1), 401, 40101, TRACE_1);
        assertError(getJson(EVENTS, STUDENT_TOKEN, TRACE_1), 403, 40301, TRACE_1);
        assertError(getJson(EVENTS, RESOURCE_ADMIN_TOKEN, TRACE_1), 403, 40301, TRACE_1);
        assertError(getJson(EVENTS + "/" + eventA, STUDENT_TOKEN, TRACE_1), 403, 40301, TRACE_1);

        JsonNode all = assertSuccess(getJson(EVENTS, ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(4, all.size());
        assertEquals(1, all.get("page").asInt());
        assertEquals(20, all.get("pageSize").asInt());
        assertEquals(3, all.get("total").asInt());
        assertEquals(3, all.get("items").size());
        JsonNode firstItem = all.get("items").get(0);
        assertEquals(6, firstItem.size());
        Set<String> names = new HashSet<>();
        firstItem.fieldNames().forEachRemaining(names::add);
        assertEquals(Set.of("eventId", "sourceModule", "healthType", "status", "occurredAt", "detectedAt"), names);
        assertEquals(eventOther, firstItem.get("eventId").asText());
        assertTrue(firstItem.get("occurredAt").asText()
                .matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z$"));

        JsonNode open = assertSuccess(getJson(EVENTS + "?status=OPEN", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(2, open.get("total").asInt());
        JsonNode recovered = assertSuccess(getJson(EVENTS + "?status=RECOVERED", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, recovered.get("total").asInt());
        assertEquals(eventB.eventId(), recovered.get("items").get(0).get("eventId").asText());
        assertEquals("RECOVERED", recovered.get("items").get(0).get("status").asText());

        JsonNode roomFiltered = assertSuccess(getJson(EVENTS + "?roomId=B2-A302", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, roomFiltered.get("total").asInt());
        assertEquals(eventB.eventId(), roomFiltered.get("items").get(0).get("eventId").asText());
        JsonNode page2 = assertSuccess(getJson(EVENTS + "?page=2&pageSize=2", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, page2.get("items").size());
        assertEquals(2, page2.get("page").asInt());
        assertEquals(2, page2.get("pageSize").asInt());
        assertEquals(3, page2.get("total").asInt());
        JsonNode outOfRange = assertSuccess(getJson(EVENTS + "?page=2&pageSize=3", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(0, outOfRange.get("items").size());
        assertEquals(3, outOfRange.get("total").asInt());

        assertError(getJson(EVENTS + "?status=PENDING", ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);
        assertError(getJson(EVENTS + "?page=0", ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);
        assertError(getJson(EVENTS + "?pageSize=101", ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);
        assertError(getJson(EVENTS + "?page=abc", ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);

        JsonNode detail = assertSuccess(getJson(EVENTS + "/" + eventB.eventId(), ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(4, detail.size());
        assertEquals(eventB.eventId(), detail.get("eventId").asText());
        assertEquals("STREAM_LOST", detail.get("healthType").asText());
        assertEquals("RECOVERED", detail.get("status").asText());
        JsonNode logs = detail.get("logs");
        assertEquals(3, logs.size());
        assertEquals("DETECT", logs.get(0).get("action").asText());
        assertEquals("DEDUP_MERGE", logs.get(1).get("action").asText());
        assertEquals("RECOVER", logs.get(2).get("action").asText());
        for (JsonNode log : logs) {
            assertEquals(3, log.size());
            assertTrue(log.get("occurredAt").asText()
                    .matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z$"));
            assertTrue(log.get("evidence").isObject());
            assertEquals("B", log.get("evidence").get("sourceModule").asText());
            assertTrue(log.get("evidence").get("scope").isObject());
        }
        assertError(getJson(EVENTS + "/FB-NO-SUCH-EVENT", ADMIN_TOKEN, TRACE_1), 404, 40401, TRACE_1);
    }

    @Test
    @DisplayName("超时停更阈值 T：默认 90 秒策略判定")
    void staleRuleUsesThreshold() {
        HealthRulePolicy policy = healthDiagnosisService.rulePolicy();
        assertEquals(90, policy.staleThresholdSeconds());
        assertTrue(policy.isStale(null, T0));
        assertFalse(policy.isStale(T0.minus(Duration.ofSeconds(90)), T0));
        assertTrue(policy.isStale(T0.minus(Duration.ofSeconds(91)), T0));
        HealthRulePolicy custom = new HealthRulePolicy(30);
        assertEquals(30, custom.staleThresholdSeconds());
        assertTrue(custom.isStale(T0.minus(Duration.ofSeconds(31)), T0));
        assertFalse(custom.isStale(T0.minus(Duration.ofSeconds(30)), T0));
        assertThrows(IllegalArgumentException.class, () -> new HealthRulePolicy(0));
    }
}
