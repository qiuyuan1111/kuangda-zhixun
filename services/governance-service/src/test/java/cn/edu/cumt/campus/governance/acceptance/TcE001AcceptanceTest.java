package cn.edu.cumt.campus.governance.acceptance;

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
import org.mockito.ArgumentCaptor;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TC-E-001 反馈提交自动化验收测试。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TcE001AcceptanceTest.ClockConfig.class)
@DisplayName("TC-E-001 具体座位问题反馈提交验收用例")
class TcE001AcceptanceTest {

    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String ENDPOINT = "/api/v1/governance/feedbacks";
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440101";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655440102";
    private static final String TRACE_3 = "550e8400-e29b-41d4-a716-446655440103";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final MutableClock testClock;

    @MockBean
    private EligibilityVerifier eligibilityVerifier;

    @Autowired
    TcE001AcceptanceTest(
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
        assertEquals(expectedTraceId, root.get("traceId").asText());
        assertTrue(root.has("data"));
        assertTrue(root.get("data").isNull());
        assertEquals(expectedTraceId, result.andReturn().getResponse().getHeader("X-Trace-Id"));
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
    @DisplayName("TC-E-001-01 正常提交：生成唯一工单并完整落库教室、内部位置、布局版本与类别描述")
    void normalSubmissionCreatesUniqueTicketWithCompleteFields() throws Exception {
        String[] types = {"DAMAGED", "FACILITY", "STATE_MISMATCH"};
        Set<String> ticketNumbers = new HashSet<>();
        for (int i = 0; i < types.length; i++) {
            String type = types[i];
            String key = "tc-e001-normal-" + type;
            String trace = "550e8400-e29b-41d4-a716-44665544010" + i;
            String description = "TC-E-001 正常提交-" + type;

            JsonNode data = assertSuccessEnvelope(
                    postFeedback(STUDENT_TOKEN, key, trace, requestJson(contextToken("stu-001"), type, description)),
                    trace);
            String ticketNo = data.get("ticketNo").asText();
            assertTrue(ticketNumbers.add(ticketNo), "工单号必须唯一");
            assertTrue(ticketNo.length() <= 64);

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
            assertEquals(LocalDateTime.ofInstant(Instant.parse("2026-12-16T09:55:00Z"), ZoneOffset.UTC),
                    jdbcTemplate.queryForObject(
                            "SELECT observed_at FROM feedback_ticket WHERE ticket_no = ?",
                            LocalDateTime.class, ticketNo));
            assertEquals(LocalDateTime.ofInstant(T0, ZoneOffset.UTC),
                    jdbcTemplate.queryForObject(
                            "SELECT created_at FROM feedback_ticket WHERE ticket_no = ?",
                            LocalDateTime.class, ticketNo));
            assertEquals(trace, ticket.get("trace_id"));
            assertNotNull(ticket.get("updated_at"));
            assertNotNull(ticket.get("version"));
            assertNull(ticket.get("handler_id"));
            assertNull(ticket.get("affects_use"));
            assertNull(ticket.get("conclusion"));
            assertNull(ticket.get("close_reason"));
            assertNull(ticket.get("verified_at"));
            assertNull(ticket.get("closed_at"));

            Map<String, Object> audit = jdbcTemplate.queryForMap(
                    "SELECT audit_id, ticket_no, operator_id, action, before_status, after_status, before_snapshot, " +
                            "after_snapshot, conclusion, occurred_at, trace_id FROM ticket_audit_log WHERE " +
                            "ticket_no = ?", ticketNo);
            assertEquals("stu-001", audit.get("operator_id"));
            assertEquals("CREATE", audit.get("action"));
            assertNull(audit.get("before_status"));
            assertEquals("PENDING", audit.get("after_status"));
            assertEquals("PENDING", objectMapper.readTree((String) audit.get("after_snapshot")).get("status").asText());
            assertTrue(audit.get("conclusion").toString().length() > 0);
            assertEquals(trace, audit.get("trace_id"));

            Map<String, Object> idempotency = jdbcTemplate.queryForMap(
                    "SELECT id, caller_id, operation, idempotency_key, request_hash, response_data, created_at, " +
                            "expires_at FROM idempotency_record WHERE caller_id = ? AND operation = ? AND " +
                            "idempotency_key = ?",
                    "stu-001", "POST:feedbacks", key);
            assertTrue(idempotency.get("request_hash").toString().matches("^[0-9a-f]{64}$"));
            assertEquals(ticketNo,
                    objectMapper.readTree((String) idempotency.get("response_data")).get("ticketNo").asText());
        }

        assertEquals(3, ticketNumbers.size());
        assertEquals(3, count("feedback_ticket"));
        assertEquals(3, count("ticket_audit_log"));
        assertEquals(3, count("idempotency_record"));
        Integer distinctTickets = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT ticket_no) FROM feedback_ticket", Integer.class);
        assertEquals(3, distinctTickets);

        ArgumentCaptor<FeedbackContext> contextCaptor = ArgumentCaptor.forClass(FeedbackContext.class);
        verify(eligibilityVerifier, times(3)).verify(contextCaptor.capture(), anyString());
        for (FeedbackContext context : contextCaptor.getAllValues()) {
            assertEquals("B2-A302", context.roomId());
            assertEquals("P-B2A302-V1-0101", context.posId());
            assertEquals(1L, context.layoutVersion());
            assertEquals(LocalDate.of(2026, 12, 16), context.date());
            assertEquals("S3", context.slot());
        }
    }

    @Test
    @DisplayName("TC-E-001-02 缺参：缺 ctx/type/description/幂等键返回 400/40001 且不建单")
    void missingParametersAreRejectedWithoutTicket() throws Exception {
        String ctx = contextToken("stu-001");
        String validBody = requestJson(ctx, "DAMAGED", "缺参校验");

        assertError(postFeedback(STUDENT_TOKEN, null, TRACE_1, validBody), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "tc-e001-missing-ctx", TRACE_1,
                "{\"type\":\"DAMAGED\",\"description\":\"缺参校验\"}"), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "tc-e001-missing-type", TRACE_1,
                "{\"ctx\":\"" + ctx + "\",\"description\":\"缺参校验\"}"), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "tc-e001-missing-desc", TRACE_1,
                "{\"ctx\":\"" + ctx + "\",\"type\":\"DAMAGED\"}"), 400, 40001, TRACE_1);
        assertError(postFeedback(STUDENT_TOKEN, "tc-e001-blank-desc", TRACE_1,
                requestJson(ctx, "DAMAGED", "   ")), 400, 40001, TRACE_1);
        assertError(postFeedback(null, "tc-e001-no-auth", TRACE_1, validBody),
                401, 40101, TRACE_1);

        assertNoWrites();
        verifyNoInteractions(eligibilityVerifier);
    }

    @Test
    @DisplayName("TC-E-001-03 重复提交：同键同请求返回原工单不重复落库，同键异请求返回 409/40901")
    void duplicateSubmissionReplaysOriginalTicketAndRejectsChangedPayload() throws Exception {
        String ctx = contextToken("stu-001");
        String body = requestJson(ctx, "DAMAGED", "TC-E-001 重复提交");
        JsonNode first = assertSuccessEnvelope(
                postFeedback(STUDENT_TOKEN, "tc-e001-dup", TRACE_1, body), TRACE_1);
        String ticketNo = first.get("ticketNo").asText();

        JsonNode replay = assertSuccessEnvelope(
                postFeedback(STUDENT_TOKEN, "tc-e001-dup", TRACE_2,
                        reversedRequestJson(ctx, "DAMAGED", "TC-E-001 重复提交")),
                TRACE_2);
        assertEquals(ticketNo, replay.get("ticketNo").asText());
        assertEquals(first.get("status").asText(), replay.get("status").asText());
        assertEquals(first.get("createdAt").asText(), replay.get("createdAt").asText());
        assertEquals(1, count("feedback_ticket"));
        assertEquals(1, count("ticket_audit_log"));
        assertEquals(1, count("idempotency_record"));
        verify(eligibilityVerifier, times(1)).verify(any(FeedbackContext.class), anyString());

        assertError(postFeedback(STUDENT_TOKEN, "tc-e001-dup", TRACE_3,
                requestJson(ctx, "DAMAGED", "TC-E-001 重复提交-变更描述")),
                409, 40901, TRACE_3);
        assertEquals(1, count("feedback_ticket"));
        assertEquals(1, count("ticket_audit_log"));
        assertEquals(1, count("idempotency_record"));
        assertEquals(ticketNo, jdbcTemplate.queryForObject(
                "SELECT ticket_no FROM feedback_ticket", String.class));
        verify(eligibilityVerifier, times(1)).verify(any(FeedbackContext.class), anyString());
    }

    @Test
    @DisplayName("TC-E-001-04 非法位置：教室不可用/不存在或布局位置非法均拒绝且不建单")
    void illegalLocationIsRejectedWithoutTicket() throws Exception {
        String ctx = contextToken("stu-001");
        String body = requestJson(ctx, "DAMAGED", "TC-E-001 非法位置");

        when(eligibilityVerifier.verify(any(FeedbackContext.class), anyString()))
                .thenReturn(EligibilityOutcome.ROOM_UNAVAILABLE);
        assertError(postFeedback(STUDENT_TOKEN, "tc-e001-loc-unavailable", TRACE_1, body),
                403, 40302, TRACE_1);
        assertNoWrites();

        when(eligibilityVerifier.verify(any(FeedbackContext.class), anyString()))
                .thenReturn(EligibilityOutcome.ROOM_NOT_FOUND);
        assertError(postFeedback(STUDENT_TOKEN, "tc-e001-loc-not-found", TRACE_2, body),
                404, 40401, TRACE_2);
        assertNoWrites();

        String illegalLayoutCtx = TestFeedbackContexts.token(
                "stu-001", "B2-A302", "P-B2A302-V1-0101", 0L,
                Instant.parse("2026-12-16T09:55:00Z"), "LIVE",
                LocalDate.of(2026, 12, 16), "S3", T0, T0.plusSeconds(600), "E");
        assertError(postFeedback(STUDENT_TOKEN, "tc-e001-loc-layout", TRACE_3,
                requestJson(illegalLayoutCtx, "DAMAGED", "非法布局版本")), 400, 40001, TRACE_3);
        assertNoWrites();

        String blankPosCtx = TestFeedbackContexts.token(
                "stu-001", "B2-A302", "", 1L,
                Instant.parse("2026-12-16T09:55:00Z"), "LIVE",
                LocalDate.of(2026, 12, 16), "S3", T0, T0.plusSeconds(600), "E");
        assertError(postFeedback(STUDENT_TOKEN, "tc-e001-loc-pos", TRACE_3,
                requestJson(blankPosCtx, "DAMAGED", "非法内部位置")), 400, 40001, TRACE_3);
        assertNoWrites();

        verify(eligibilityVerifier, times(2)).verify(any(FeedbackContext.class), anyString());
    }
}
