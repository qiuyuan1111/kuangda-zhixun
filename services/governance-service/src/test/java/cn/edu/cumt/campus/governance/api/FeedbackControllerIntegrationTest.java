package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.domain.FeedbackContext;
import cn.edu.cumt.campus.governance.domain.port.EligibilityOutcome;
import cn.edu.cumt.campus.governance.domain.port.EligibilityVerifier;
import cn.edu.cumt.campus.governance.support.MutableClock;
import cn.edu.cumt.campus.governance.support.TestFeedbackContexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FeedbackControllerIntegrationTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FeedbackControllerIntegrationTest.ClockConfig.class)
class FeedbackControllerIntegrationTest {

    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String STUDENT2_TOKEN = "Bearer test-student2-token";
    private static final String ADMIN_TOKEN = "Bearer test-admin-token";
    private static final String ENDPOINT = "/api/v1/governance/feedbacks";
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440001";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655440002";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final MutableClock testClock;

    @MockBean
    private EligibilityVerifier eligibilityVerifier;

    @Autowired
    FeedbackControllerIntegrationTest(
            MockMvc mockMvc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            MutableClock testClock
    ) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.testClock = testClock;
    }

    /**
     * 测试时钟配置：向测试上下文提供可推进的主时钟 Bean。
     */
    @TestConfiguration
    static class ClockConfig {

        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(T0);
        }
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        testClock.setInstant(T0);
        when(eligibilityVerifier.verify(any(FeedbackContext.class), anyString()))
                .thenReturn(EligibilityOutcome.AVAILABLE);
    }

    private String contextToken(String userId) {
        return TestFeedbackContexts.standardToken(userId, T0, T0.plusSeconds(600));
    }

    private String contextTokenWithObservation(String userId, Instant observedAt, String source) {
        return TestFeedbackContexts.token(
                userId, "B2-A302", "P-B2A302-V1-0101", 1L,
                observedAt, source, LocalDate.of(2026, 12, 16), "S3",
                T0, T0.plusSeconds(600), "E");
    }

    private String requestJson(String ctx, String type, String description) throws Exception {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("ctx", ctx);
        node.put("type", type);
        node.put("description", description);
        return objectMapper.writeValueAsString(node);
    }

    private String reversedRequestJson(String ctx, String type, String description) throws Exception {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("description", description);
        node.put("type", type);
        node.put("ctx", ctx);
        return objectMapper.writeValueAsString(node);
    }

    private ResultActions postFeedback(
            String authorization,
            String idempotencyKey,
            String traceId,
            String body
    ) throws Exception {
        MockHttpServletRequestBuilder request = post(ENDPOINT)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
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

    private JsonNode assertSuccessEnvelope(ResultActions result, String expectedTraceId) throws Exception {
        result.andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", expectedTraceId))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        JsonNode root = responseJson(result);
        assertEquals(4, root.size());
        assertEquals(0, root.get("code").asInt());
        assertTrue(root.get("message").isTextual());
        assertEquals(expectedTraceId, root.get("traceId").asText());
        JsonNode data = root.get("data");
        assertTrue(data.isObject());
        assertEquals(3, data.size());
        assertTrue(data.has("ticketNo") && data.has("status") && data.has("createdAt"));
        assertTrue(data.get("ticketNo").isTextual());
        assertTrue(data.get("ticketNo").asText().matches("^FB-20261216-[0-9A-F]{16}$"));
        assertTrue(data.get("ticketNo").asText().length() <= 64);
        assertEquals("PENDING", data.get("status").asText());
        assertEquals("2026-12-16T10:00:00Z", data.get("createdAt").asText());
        return data;
    }

    private void assertError(ResultActions result, int httpStatus, int code, String expectedTraceId) throws Exception {
        result.andExpect(status().is(httpStatus))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        JsonNode root = responseJson(result);
        assertEquals(4, root.size());
        assertEquals(code, root.get("code").asInt());
        assertTrue(root.get("message").isTextual());
        assertTrue(root.get("traceId").isTextual());
        assertTrue(root.has("data"));
        assertTrue(root.get("data").isNull());
        String traceId = root.get("traceId").asText();
        assertTrue(isUuid(traceId));
        assertEquals(traceId, result.andReturn().getResponse().getHeader("X-Trace-Id"));
        if (expectedTraceId != null) {
            assertEquals(expectedTraceId, traceId);
        }
    }

    private static boolean isUuid(String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }

    private void assertNoWrites() {
        assertEquals(0, count("feedback_ticket"));
        assertEquals(0, count("ticket_audit_log"));
        assertEquals(0, count("idempotency_record"));
    }

    @Test
    @DisplayName("三类问题类型提交成功并落库工单、审计与幂等记录")
    void successForAllProblemTypesPersistsTicketAuditAndIdempotency() throws Exception {
        String[] types = {"DAMAGED", "FACILITY", "STATE_MISMATCH"};
        for (int i = 0; i < types.length; i++) {
            String type = types[i];
            String key = "idem-success-" + type;
            String trace = "550e8400-e29b-41d4-a716-44665544000" + i;
            String description = "问题描述-" + type;

            ResultActions result = postFeedback(
                    STUDENT_TOKEN, key, trace, requestJson(contextToken("stu-001"), type, description));
            JsonNode data = assertSuccessEnvelope(result, trace);
            String ticketNo = data.get("ticketNo").asText();

            Map<String, Object> ticket = jdbcTemplate.queryForMap(
                    "SELECT ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description, " +
                            "ticket_status, observed_at, source, handler_id, affects_use, conclusion, close_reason, " +
                            "verified_at, closed_at, created_at, updated_at, version, trace_id FROM feedback_ticket " +
                            "WHERE ticket_no = ?", ticketNo);
            assertEquals("stu-001", ticket.get("student_id"));
            assertEquals("B2-A302", ticket.get("room_id"));
            assertEquals(1L, ((Number) ticket.get("layout_version")).longValue());
            assertEquals("P-B2A302-V1-0101", ticket.get("pos_id"));
            assertEquals(type, ticket.get("problem_type"));
            assertEquals(description, ticket.get("description"));
            assertEquals("PENDING", ticket.get("ticket_status"));
            assertEquals("LIVE", ticket.get("source"));
            assertEquals(trace, ticket.get("trace_id"));
            assertNull(ticket.get("handler_id"));
            assertNull(ticket.get("affects_use"));
            assertNull(ticket.get("verified_at"));
            assertNull(ticket.get("closed_at"));
            assertEquals(LocalDateTime.ofInstant(Instant.parse("2026-12-16T09:55:00Z"), ZoneOffset.UTC),
                    jdbcTemplate.queryForObject(
                            "SELECT observed_at FROM feedback_ticket WHERE ticket_no = ?",
                            LocalDateTime.class, ticketNo));
            assertEquals(LocalDateTime.ofInstant(T0, ZoneOffset.UTC),
                    jdbcTemplate.queryForObject(
                            "SELECT created_at FROM feedback_ticket WHERE ticket_no = ?",
                            LocalDateTime.class, ticketNo));

            Map<String, Object> audit = jdbcTemplate.queryForMap(
                    "SELECT audit_id, ticket_no, operator_id, action, before_status, after_status, before_snapshot, " +
                            "after_snapshot, conclusion, occurred_at, trace_id FROM ticket_audit_log WHERE " +
                            "ticket_no = ?", ticketNo);
            assertEquals("stu-001", audit.get("operator_id"));
            assertEquals("CREATE", audit.get("action"));
            assertNull(audit.get("before_status"));
            assertEquals("PENDING", audit.get("after_status"));
            assertNull(audit.get("before_snapshot"));
            assertEquals("PENDING", objectMapper.readTree((String) audit.get("after_snapshot")).get("status").asText());
            assertTrue(audit.get("conclusion").toString().length() > 0);
            assertEquals(trace, audit.get("trace_id"));
            assertEquals(LocalDateTime.ofInstant(T0, ZoneOffset.UTC),
                    jdbcTemplate.queryForObject(
                            "SELECT occurred_at FROM ticket_audit_log WHERE ticket_no = ?",
                            LocalDateTime.class, ticketNo));

            Map<String, Object> idempotency = jdbcTemplate.queryForMap(
                    "SELECT id, caller_id, operation, idempotency_key, request_hash, response_data, created_at, " +
                            "expires_at FROM idempotency_record WHERE caller_id = ? AND operation = ? AND " +
                            "idempotency_key = ?",
                    "stu-001", "POST:feedbacks", key);
            assertTrue(idempotency.get("request_hash").toString().matches("^[0-9a-f]{64}$"));
            JsonNode storedResponse = objectMapper.readTree((String) idempotency.get("response_data"));
            assertEquals(ticketNo, storedResponse.get("ticketNo").asText());
            assertEquals("PENDING", storedResponse.get("status").asText());
            assertNull(idempotency.get("expires_at"));

            verify(eligibilityVerifier, times(1)).verify(any(FeedbackContext.class), eq(trace));
        }
        assertEquals(3, count("feedback_ticket"));
        assertEquals(3, count("ticket_audit_log"));
        assertEquals(3, count("idempotency_record"));
        verify(eligibilityVerifier, times(3)).verify(any(FeedbackContext.class), anyString());
    }

    @Test
    @DisplayName("非状态不一致问题允许 observedAt 为空并提交成功")
    void successWhenObservedAtIsNullForNonStateMismatch() throws Exception {
        String ctx = contextTokenWithObservation("stu-001", null, null);
        ResultActions result = postFeedback(
                STUDENT_TOKEN, "idem-null-observation", TRACE_1,
                requestJson(ctx, "DAMAGED", "无明显观测时间"));
        String ticketNo = assertSuccessEnvelope(result, TRACE_1).get("ticketNo").asText();

        assertNull(jdbcTemplate.queryForObject(
                "SELECT observed_at FROM feedback_ticket WHERE ticket_no = ?", LocalDateTime.class, ticketNo));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT source FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketNo));
        assertEquals(1, count("feedback_ticket"));
    }

    @Test
    @DisplayName("缺失或非法令牌返回 40101 且不写库")
    void missingOrInvalidTokenReturns40101WithoutWrites() throws Exception {
        String body = requestJson(contextToken("stu-001"), "DAMAGED", "x");

        assertError(postFeedback(null, "idem-no-token", TRACE_1, body), 401, 40101, TRACE_1);
        assertError(postFeedback("Bearer wrong-token", "idem-wrong-token", TRACE_1, body), 401, 40101, TRACE_1);
        assertError(postFeedback("Basic abc", "idem-basic", TRACE_1, body), 401, 40101, TRACE_1);
        assertError(postFeedback("Bearer ", "idem-blank", TRACE_1, body), 401, 40101, TRACE_1);

        assertNoWrites();
        verifyNoInteractions(eligibilityVerifier);
    }

    @Test
    @DisplayName("非学生角色返回 40301 且不写库")
    void nonStudentRoleReturns40301WithoutWrites() throws Exception {
        assertError(postFeedback(
                ADMIN_TOKEN, "idem-admin", TRACE_1, requestJson(contextToken("stu-001"), "DAMAGED", "x")),
                403, 40301, TRACE_1);

        assertNoWrites();
        verifyNoInteractions(eligibilityVerifier);
    }

    @Test
    @DisplayName("非法请求参数返回 40001 且不写库")
    void invalidRequestParametersReturn40001WithoutWrites() throws Exception {
        String ctx = contextToken("stu-001");
        String validBody = requestJson(ctx, "DAMAGED", "x");

        assertError(postFeedback(STUDENT_TOKEN, null, TRACE_1, validBody), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "", TRACE_1, validBody), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "k".repeat(129), TRACE_1, validBody), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-empty-ctx", TRACE_1,
                requestJson("", "DAMAGED", "x")), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-null-ctx", TRACE_1,
                "{\"type\":\"DAMAGED\",\"description\":\"x\"}"), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-unknown-type", TRACE_1,
                requestJson(ctx, "OTHER", "x")), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-blank-desc", TRACE_1,
                requestJson(ctx, "DAMAGED", "   ")), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-missing-desc", TRACE_1,
                "{\"ctx\":\"" + ctx + "\",\"type\":\"DAMAGED\"}"), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-client-pos", TRACE_1,
                "{\"ctx\":\"" + ctx + "\",\"type\":\"DAMAGED\",\"description\":\"x\",\"posId\":\"P-HACK\"}"),
                400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-client-room", TRACE_1,
                "{\"ctx\":\"" + ctx + "\",\"type\":\"DAMAGED\",\"description\":\"x\",\"roomId\":\"B2-A302\"}"),
                400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-duplicate-field", TRACE_1,
                "{\"ctx\":\"" + ctx + "\",\"type\":\"DAMAGED\",\"description\":\"x\",\"description\":\"y\"}"),
                400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-malformed-json", TRACE_1, "{\"ctx\":"),
                400, 40001, TRACE_1);

        assertNoWrites();
        verifyNoInteractions(eligibilityVerifier);
    }

    @Test
    @DisplayName("非法或过期上下文返回 40001 且不写库")
    void invalidOrExpiredContextReturns40001WithoutWrites() throws Exception {
        String expired = TestFeedbackContexts.standardToken("stu-001", T0.minusSeconds(600), T0);
        assertError(postFeedback(STUDENT_TOKEN, "idem-expired", TRACE_1,
                requestJson(expired, "DAMAGED", "x")), 400, 40001, TRACE_1);

        String valid = contextToken("stu-001");
        assertError(postFeedback(STUDENT_TOKEN, "idem-garbage", TRACE_1,
                requestJson("not-a-valid-context", "DAMAGED", "x")), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "idem-tampered", TRACE_1,
                requestJson(TestFeedbackContexts.tamperCiphertext(valid), "DAMAGED", "x")),
                400, 40001, TRACE_1);

        String stateMismatchWithoutObservation = contextTokenWithObservation("stu-001", null, null);
        assertError(postFeedback(STUDENT_TOKEN, "idem-state-mismatch-null", TRACE_1,
                requestJson(stateMismatchWithoutObservation, "STATE_MISMATCH", "x")), 400, 40001, TRACE_1);

        String wrongAudience = TestFeedbackContexts.token(
                "stu-001", "B2-A302", "P-B2A302-V1-0101", 1L,
                Instant.parse("2026-12-16T09:55:00Z"), "LIVE", LocalDate.of(2026, 12, 16), "S3",
                T0, T0.plusSeconds(600), "D");
        assertError(postFeedback(STUDENT_TOKEN, "idem-wrong-aud", TRACE_1,
                requestJson(wrongAudience, "DAMAGED", "x")), 400, 40001, TRACE_1);

        assertNoWrites();
        verifyNoInteractions(eligibilityVerifier);
    }

    @Test
    @DisplayName("上下文绑定其他用户返回 40301 且不写库")
    void contextBoundToAnotherUserReturns40301WithoutWrites() throws Exception {
        assertError(postFeedback(STUDENT_TOKEN, "idem-other-user", TRACE_1,
                requestJson(contextToken("stu-002"), "DAMAGED", "x")), 403, 40301, TRACE_1);

        assertNoWrites();
        verifyNoInteractions(eligibilityVerifier);
    }

    @Test
    @DisplayName("教室不可用返回 40302 且不写库，后续同键可重试")
    void roomUnavailableReturns40302WithoutWritesAndKeyCanRetryLater() throws Exception {
        when(eligibilityVerifier.verify(any(FeedbackContext.class), anyString()))
                .thenReturn(EligibilityOutcome.ROOM_UNAVAILABLE);
        String ctx = contextToken("stu-001");
        String body = requestJson(ctx, "DAMAGED", "x");

        assertError(postFeedback(STUDENT_TOKEN, "idem-room-unavailable", TRACE_1, body),
                403, 40302, TRACE_1);
        assertNoWrites();
        verify(eligibilityVerifier, times(1)).verify(any(FeedbackContext.class), eq(TRACE_1));

        when(eligibilityVerifier.verify(any(FeedbackContext.class), anyString()))
                .thenReturn(EligibilityOutcome.AVAILABLE);
        String ticketNo = assertSuccessEnvelope(
                postFeedback(STUDENT_TOKEN, "idem-room-unavailable", TRACE_2, body), TRACE_2)
                .get("ticketNo").asText();
        assertNotNull(ticketNo);
        assertEquals(1, count("feedback_ticket"));
        verify(eligibilityVerifier, times(1)).verify(any(FeedbackContext.class), eq(TRACE_2));
    }

    @Test
    @DisplayName("A 资格核验失败映射为对应错误码")
    void eligibilityFailureMappings() throws Exception {
        String ctx = contextToken("stu-001");
        String body = requestJson(ctx, "DAMAGED", "x");
        Map<EligibilityOutcome, int[]> mappings = Map.of(
                EligibilityOutcome.ROOM_NOT_FOUND, new int[]{404, 40401},
                EligibilityOutcome.INVALID_REQUEST, new int[]{400, 40001},
                EligibilityOutcome.DEPENDENCY_UNAVAILABLE, new int[]{503, 50301});
        int index = 0;
        for (Map.Entry<EligibilityOutcome, int[]> entry : mappings.entrySet()) {
            when(eligibilityVerifier.verify(any(FeedbackContext.class), anyString())).thenReturn(entry.getKey());
            assertError(postFeedback(STUDENT_TOKEN, "idem-outcome-" + index, TRACE_1, body),
                    entry.getValue()[0], entry.getValue()[1], TRACE_1);
            assertNoWrites();
            index++;
        }
        verify(eligibilityVerifier, times(3)).verify(any(FeedbackContext.class), anyString());
    }

    @Test
    @DisplayName("同键同请求重试返回原结果且优先于上下文过期校验")
    void exactRetryReturnsOriginalResultAndBeatsContextExpiry() throws Exception {
        String ctx = contextToken("stu-001");
        String body = requestJson(ctx, "DAMAGED", "同一请求");
        JsonNode first = assertSuccessEnvelope(
                postFeedback(STUDENT_TOKEN, "idem-replay", TRACE_1, body), TRACE_1);
        assertEquals(1, count("feedback_ticket"));
        assertEquals(1, count("ticket_audit_log"));
        assertEquals(1, count("idempotency_record"));
        verify(eligibilityVerifier, times(1)).verify(any(FeedbackContext.class), eq(TRACE_1));

        testClock.advance(Duration.ofSeconds(601));
        JsonNode second = assertSuccessEnvelope(
                postFeedback(STUDENT_TOKEN, "idem-replay", TRACE_2, reversedRequestJson(ctx, "DAMAGED", "同一请求")),
                TRACE_2);

        assertEquals(first.get("ticketNo").asText(), second.get("ticketNo").asText());
        assertEquals(first.get("status").asText(), second.get("status").asText());
        assertEquals(first.get("createdAt").asText(), second.get("createdAt").asText());
        assertEquals(1, count("feedback_ticket"));
        assertEquals(1, count("ticket_audit_log"));
        assertEquals(1, count("idempotency_record"));
        verify(eligibilityVerifier, times(1)).verify(any(FeedbackContext.class), anyString());
    }

    @Test
    @DisplayName("同键异请求返回 40901")
    void sameKeyWithDifferentContentReturns40901() throws Exception {
        String ctx = contextToken("stu-001");
        assertSuccessEnvelope(postFeedback(
                STUDENT_TOKEN, "idem-conflict", TRACE_1, requestJson(ctx, "DAMAGED", "原描述")), TRACE_1);

        assertError(postFeedback(
                STUDENT_TOKEN, "idem-conflict", TRACE_2, requestJson(ctx, "DAMAGED", "新描述")),
                409, 40901, TRACE_2);

        assertEquals(1, count("feedback_ticket"));
        assertEquals(1, count("ticket_audit_log"));
        assertEquals(1, count("idempotency_record"));
        verify(eligibilityVerifier, times(1)).verify(any(FeedbackContext.class), anyString());
    }

    @Test
    @DisplayName("幂等作用域按调用方隔离")
    void idempotencyScopeIsIsolatedPerCaller() throws Exception {
        JsonNode first = assertSuccessEnvelope(postFeedback(
                STUDENT_TOKEN, "shared-key", TRACE_1,
                requestJson(contextToken("stu-001"), "DAMAGED", "x")), TRACE_1);
        JsonNode second = assertSuccessEnvelope(postFeedback(
                STUDENT2_TOKEN, "shared-key", TRACE_2,
                requestJson(contextToken("stu-002"), "DAMAGED", "x")), TRACE_2);

        assertNotEquals(first.get("ticketNo").asText(), second.get("ticketNo").asText());
        assertEquals(2, count("feedback_ticket"));
        assertEquals(2, count("idempotency_record"));
    }

    @Test
    @DisplayName("链路追踪头接受合法 UUID 并替换非法值")
    void traceHeaderUsesValidUuidAndReplacesInvalidValue() throws Exception {
        String uppercaseTrace = "550E8400-E29B-41D4-A716-446655440001";
        JsonNode data = assertSuccessEnvelope(postFeedback(
                STUDENT_TOKEN, "idem-trace-valid", uppercaseTrace,
                requestJson(contextToken("stu-001"), "DAMAGED", "x")),
                uppercaseTrace.toLowerCase());
        String ticketNo = data.get("ticketNo").asText();
        assertEquals(uppercaseTrace.toLowerCase(), jdbcTemplate.queryForObject(
                "SELECT trace_id FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketNo));

        ResultActions invalidTraceResult = postFeedback(
                null, "idem-trace-invalid", "not-a-uuid",
                requestJson(contextToken("stu-001"), "DAMAGED", "x"));
        assertError(invalidTraceResult, 401, 40101, null);
        JsonNode error = responseJson(invalidTraceResult);
        assertNotEquals("not-a-uuid", error.get("traceId").asText());
        assertTrue(isUuid(error.get("traceId").asText()));
    }

    @Test
    @DisplayName("错误响应不泄露学生数据与内部位置")
    void errorResponseContainsNoStudentDataOrInternalLocation() throws Exception {
        ResultActions result = postFeedback(STUDENT_TOKEN, "idem-error-clean", TRACE_1,
                requestJson(contextToken("stu-001"), "BAD", "x"));
        assertError(result, 400, 40001, TRACE_1);
        String raw = result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(raw.contains("P-B2A302-V1-0101"));
        assertFalse(raw.contains("stu-001"));
        assertFalse(raw.contains("ctx"));
    }
}
