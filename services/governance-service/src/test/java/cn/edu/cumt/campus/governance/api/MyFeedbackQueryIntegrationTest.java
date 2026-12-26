package cn.edu.cumt.campus.governance.api;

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
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MyFeedbackQueryIntegrationTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MyFeedbackQueryIntegrationTest {

    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String STUDENT2_TOKEN = "Bearer test-student2-token";
    private static final String ADMIN_TOKEN = "Bearer test-admin-token";
    private static final String ENDPOINT = "/api/v1/governance/feedbacks/mine";
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440201";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    MyFeedbackQueryIntegrationTest(
            MockMvc mockMvc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper
    ) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
    }

    private void insertTicket(
            String ticketNo,
            String studentId,
            String type,
            String status,
            String description,
            Instant createdAt,
            Instant updatedAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, trace_id)
                        VALUES (?, ?, 'B2-A302', 1, 'P-B2A302-V1-0101', ?, ?, ?, NULL, NULL, ?, ?, ?)
                        """,
                ticketNo,
                studentId,
                type,
                description,
                status,
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                LocalDateTime.ofInstant(updatedAt, ZoneOffset.UTC),
                UUID.randomUUID().toString());
    }

    private ResultActions getMine(String authorization, String query, String traceId) throws Exception {
        MockHttpServletRequestBuilder request = get(ENDPOINT + (query == null ? "" : "?" + query));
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
        assertEquals(4, data.size());
        assertTrue(data.has("items") && data.has("page") && data.has("pageSize") && data.has("total"));
        assertTrue(data.get("items").isArray());
        return data;
    }

    private void assertError(ResultActions result, int httpStatus, int code, String expectedTraceId) throws Exception {
        result.andExpect(status().is(httpStatus))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        JsonNode root = responseJson(result);
        assertEquals(4, root.size());
        assertEquals(code, root.get("code").asInt());
        assertTrue(root.get("message").isTextual());
        assertTrue(root.has("data"));
        assertTrue(root.get("data").isNull());
        String traceId = root.get("traceId").asText();
        assertEquals(traceId, result.andReturn().getResponse().getHeader("X-Trace-Id"));
        if (expectedTraceId != null) {
            assertEquals(expectedTraceId, traceId);
        } else {
            UUID.fromString(traceId);
        }
    }

    @Test
    @DisplayName("IF-E-02 鉴权：无令牌/非法令牌 40101，非学生 40301")
    void requiresStudentBearerAuthentication() throws Exception {
        insertTicket("FB-20261216-0000000000000001", "stu-001", "DAMAGED", "PENDING",
                "鉴权用例", Instant.parse("2026-12-16T10:00:00Z"), Instant.parse("2026-12-16T10:00:00Z"));

        assertError(getMine(null, null, TRACE_1), 401, 40101, TRACE_1);
        assertError(getMine("Bearer wrong-token", null, TRACE_1), 401, 40101, TRACE_1);
        assertError(getMine("Basic abc", null, TRACE_1), 401, 40101, TRACE_1);
        assertError(getMine(ADMIN_TOKEN, null, TRACE_1), 403, 40301, TRACE_1);
    }

    @Test
    @DisplayName("IF-E-02 数据隔离与字段：仅返回本人、隐藏内部位置/身份/审计、时间 RFC3339")
    void returnsOnlyOwnTicketsWithContractFields() throws Exception {
        Instant t1000 = Instant.parse("2026-12-16T10:00:00Z");
        Instant t1005 = Instant.parse("2026-12-16T10:05:00Z");
        Instant t1030 = Instant.parse("2026-12-16T10:30:00Z");
        insertTicket("FB-20261216-0000000000000001", "stu-001", "DAMAGED", "PENDING",
                "第一张", t1000, t1000);
        insertTicket("FB-20261216-0000000000000002", "stu-001", "FACILITY", "PROCESSING",
                "第二张", t1005, t1030);
        insertTicket("FB-20261216-0000000000000003", "stu-001", "STATE_MISMATCH", "REPAIRED",
                "第三张", t1005, t1005);
        insertTicket("FB-20261216-9999999999999999", "stu-002", "DAMAGED", "PENDING",
                "他人反馈", Instant.parse("2026-12-16T11:00:00Z"), Instant.parse("2026-12-16T11:00:00Z"));

        ResultActions result = getMine(STUDENT_TOKEN, null, TRACE_1);
        JsonNode data = assertSuccessEnvelope(result, TRACE_1);
        assertEquals(1, data.get("page").asInt());
        assertEquals(20, data.get("pageSize").asInt());
        assertEquals(3, data.get("total").asInt());
        JsonNode items = data.get("items");
        assertEquals(3, items.size());

        List<String> ticketNos = new ArrayList<>();
        for (JsonNode item : items) {
            ticketNos.add(item.get("ticketNo").asText());
            assertEquals(6, item.size());
            Set<String> fieldNames = new HashSet<>();
            item.fieldNames().forEachRemaining(fieldNames::add);
            assertEquals(Set.of("ticketNo", "status", "type", "description", "createdAt", "updatedAt"),
                    fieldNames);
        }
        assertEquals(List.of(
                "FB-20261216-0000000000000003",
                "FB-20261216-0000000000000002",
                "FB-20261216-0000000000000001"), ticketNos);
        assertEquals("STATE_MISMATCH", items.get(0).get("type").asText());
        assertEquals("REPAIRED", items.get(0).get("status").asText());
        assertEquals("第三张", items.get(0).get("description").asText());
        assertEquals("2026-12-16T10:05:00Z", items.get(0).get("createdAt").asText());
        assertEquals("2026-12-16T10:05:00Z", items.get(0).get("updatedAt").asText());
        assertEquals("PROCESSING", items.get(1).get("status").asText());
        assertEquals("FACILITY", items.get(1).get("type").asText());
        assertEquals("2026-12-16T10:05:00Z", items.get(1).get("createdAt").asText());
        assertEquals("2026-12-16T10:30:00Z", items.get(1).get("updatedAt").asText());

        String raw = result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(raw.contains("B2-A302"));
        assertFalse(raw.contains("P-B2A302-V1-0101"));
        assertFalse(raw.contains("layoutVersion"));
        assertFalse(raw.contains("roomId"));
        assertFalse(raw.contains("posId"));
        assertFalse(raw.contains("studentId"));
        assertFalse(raw.contains("stu-001"));
        assertFalse(raw.contains("audit"));
        assertFalse(raw.contains("evidence"));
        assertFalse(raw.contains("他人反馈"));

        JsonNode other = assertSuccessEnvelope(getMine(STUDENT2_TOKEN, null, TRACE_1), TRACE_1);
        assertEquals(1, other.get("total").asInt());
        assertEquals(1, other.get("items").size());
        assertEquals("FB-20261216-9999999999999999", other.get("items").get(0).get("ticketNo").asText());
    }

    @Test
    @DisplayName("IF-E-02 分页与状态过滤：status/page/pageSize 生效，total 仅统计本人过滤结果")
    void filtersByStatusAndPaginates() throws Exception {
        Instant base = Instant.parse("2026-12-16T10:00:00Z");
        insertTicket("FB-20261216-0000000000000011", "stu-001", "DAMAGED", "PENDING",
                "p1", base.plusSeconds(60), base.plusSeconds(60));
        insertTicket("FB-20261216-0000000000000012", "stu-001", "FACILITY", "PENDING",
                "p2", base.plusSeconds(120), base.plusSeconds(120));
        insertTicket("FB-20261216-0000000000000013", "stu-001", "FACILITY", "PROCESSING",
                "w1", base.plusSeconds(180), base.plusSeconds(180));
        insertTicket("FB-20261216-0000000000000014", "stu-001", "DAMAGED", "PROCESSING",
                "w2", base.plusSeconds(240), base.plusSeconds(240));
        insertTicket("FB-20261216-0000000000000015", "stu-001", "STATE_MISMATCH", "REPAIRED",
                "r1", base.plusSeconds(300), base.plusSeconds(300));
        insertTicket("FB-20261216-0000000000000016", "stu-002", "DAMAGED", "PENDING",
                "other", base.plusSeconds(360), base.plusSeconds(360));

        JsonNode pendingPage1 = assertSuccessEnvelope(
                getMine(STUDENT_TOKEN, "status=PENDING&page=1&pageSize=1", TRACE_1), TRACE_1);
        assertEquals(1, pendingPage1.get("items").size());
        assertEquals(2, pendingPage1.get("total").asInt());
        assertEquals("FB-20261216-0000000000000012", pendingPage1.get("items").get(0).get("ticketNo").asText());
        assertEquals(1, pendingPage1.get("page").asInt());
        assertEquals(1, pendingPage1.get("pageSize").asInt());

        JsonNode pendingPage2 = assertSuccessEnvelope(
                getMine(STUDENT_TOKEN, "status=PENDING&page=2&pageSize=1", TRACE_1), TRACE_1);
        assertEquals(1, pendingPage2.get("items").size());
        assertEquals(2, pendingPage2.get("total").asInt());
        assertEquals("FB-20261216-0000000000000011", pendingPage2.get("items").get(0).get("ticketNo").asText());

        JsonNode processing = assertSuccessEnvelope(
                getMine(STUDENT_TOKEN, "status=PROCESSING", TRACE_1), TRACE_1);
        assertEquals(2, processing.get("items").size());
        assertEquals(2, processing.get("total").asInt());
        assertEquals("FB-20261216-0000000000000014", processing.get("items").get(0).get("ticketNo").asText());

        JsonNode closed = assertSuccessEnvelope(
                getMine(STUDENT_TOKEN, "status=CLOSED", TRACE_1), TRACE_1);
        assertEquals(0, closed.get("items").size());
        assertEquals(0, closed.get("total").asInt());

        JsonNode outOfRange = assertSuccessEnvelope(
                getMine(STUDENT_TOKEN, "page=4&pageSize=2", TRACE_1), TRACE_1);
        assertEquals(0, outOfRange.get("items").size());
        assertEquals(5, outOfRange.get("total").asInt());

        JsonNode allDefault = assertSuccessEnvelope(getMine(STUDENT_TOKEN, null, TRACE_1), TRACE_1);
        assertEquals(5, allDefault.get("items").size());
        assertEquals(5, allDefault.get("total").asInt());
        assertEquals(1, allDefault.get("page").asInt());
        assertEquals(20, allDefault.get("pageSize").asInt());

        JsonNode maxPageSize = assertSuccessEnvelope(
                getMine(STUDENT_TOKEN, "page=1&pageSize=100", TRACE_1), TRACE_1);
        assertEquals(5, maxPageSize.get("items").size());
        assertEquals(100, maxPageSize.get("pageSize").asInt());
    }

    @Test
    @DisplayName("IF-E-02 参数校验：非法分页/状态返回 400/40001 且不泄露数据")
    void rejectsInvalidQueryParameters() throws Exception {
        insertTicket("FB-20261216-0000000000000021", "stu-001", "DAMAGED", "PENDING",
                "参数用例", Instant.parse("2026-12-16T10:00:00Z"), Instant.parse("2026-12-16T10:00:00Z"));

        String[] invalidQueries = {
                "page=0",
                "page=-1",
                "pageSize=0",
                "pageSize=101",
                "page=abc",
                "pageSize=abc",
                "status=UNKNOWN",
                "status=",
                "status=pending"
        };
        for (String query : invalidQueries) {
            ResultActions result = getMine(STUDENT_TOKEN, query, TRACE_1);
            assertError(result, 400, 40001, TRACE_1);
            String raw = result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertFalse(raw.contains("参数用例"));
        }
    }

    @Test
    @DisplayName("IF-E-02 traceId：合法 UUID 回传小写，非法值替换为合法 UUID")
    void traceIdIsEchoedOrReplaced() throws Exception {
        String upper = "550E8400-E29B-41D4-A716-446655440201";
        assertSuccessEnvelope(getMine(STUDENT_TOKEN, null, upper), upper.toLowerCase());

        ResultActions invalidTrace = getMine(STUDENT_TOKEN, null, "not-a-uuid");
        invalidTrace.andExpect(status().isOk());
        JsonNode root = responseJson(invalidTrace);
        String traceId = root.get("traceId").asText();
        assertNotEquals("not-a-uuid", traceId);
        UUID.fromString(traceId);
        assertEquals(traceId, invalidTrace.andReturn().getResponse().getHeader("X-Trace-Id"));
    }
}
