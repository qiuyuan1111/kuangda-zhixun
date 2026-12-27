package cn.edu.cumt.campus.governance.acceptance;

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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TcE007AcceptanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TC-E-007 学生个人反馈进度查询验收用例")
class TcE007AcceptanceTest {

    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String STUDENT2_TOKEN = "Bearer test-student2-token";
    private static final String ADMIN_TOKEN = "Bearer test-admin-token";
    private static final String ENDPOINT = "/api/v1/governance/feedbacks/mine";
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440301";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    TcE007AcceptanceTest(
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
        assertEquals(expectedTraceId, root.get("traceId").asText());
        assertEquals(expectedTraceId, result.andReturn().getResponse().getHeader("X-Trace-Id"));
    }

    @Test
    @DisplayName("TC-E-007-01 本人可见：返回本人反馈列表并完整展示状态、类别、描述与时间")
    void ownFeedbackVisibleWithStatusDisplay() throws Exception {
        Instant base = Instant.parse("2026-12-16T10:00:00Z");
        insertTicket("FB-20261216-0000000000000101", "stu-001", "DAMAGED", "PENDING",
                "待处理反馈", base.plusSeconds(60), base.plusSeconds(60));
        insertTicket("FB-20261216-0000000000000102", "stu-001", "FACILITY", "PROCESSING",
                "处理中反馈", base.plusSeconds(120), base.plusSeconds(180));
        insertTicket("FB-20261216-0000000000000103", "stu-001", "STATE_MISMATCH", "REPAIRED",
                "已修复反馈", base.plusSeconds(240), base.plusSeconds(300));
        insertTicket("FB-20261216-0000000000000104", "stu-001", "DAMAGED", "CLOSED",
                "已关闭反馈", base.plusSeconds(360), base.plusSeconds(420));

        JsonNode data = assertSuccessEnvelope(getMine(STUDENT_TOKEN, null, TRACE_1), TRACE_1);
        assertEquals(1, data.get("page").asInt());
        assertEquals(20, data.get("pageSize").asInt());
        assertEquals(4, data.get("total").asInt());
        JsonNode items = data.get("items");
        assertEquals(4, items.size());

        List<String> ticketNos = new ArrayList<>();
        Set<String> statuses = new HashSet<>();
        for (JsonNode item : items) {
            ticketNos.add(item.get("ticketNo").asText());
            statuses.add(item.get("status").asText());
            assertEquals(6, item.size());
            Set<String> fieldNames = new HashSet<>();
            item.fieldNames().forEachRemaining(fieldNames::add);
            assertEquals(Set.of("ticketNo", "status", "type", "description", "createdAt", "updatedAt"),
                    fieldNames);
            assertNotNull(item.get("type").asText());
            assertNotNull(item.get("description").asText());
            assertTrue(item.get("createdAt").asText().matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$"));
            assertTrue(item.get("updatedAt").asText().matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$"));
        }
        assertEquals(List.of(
                "FB-20261216-0000000000000104",
                "FB-20261216-0000000000000103",
                "FB-20261216-0000000000000102",
                "FB-20261216-0000000000000101"), ticketNos);
        assertEquals(Set.of("PENDING", "PROCESSING", "REPAIRED", "CLOSED"), statuses);
        assertEquals("CLOSED", items.get(0).get("status").asText());
        assertEquals("DAMAGED", items.get(0).get("type").asText());
        assertEquals("已关闭反馈", items.get(0).get("description").asText());
        assertEquals("2026-12-16T10:06:00Z", items.get(0).get("createdAt").asText());
        assertEquals("2026-12-16T10:07:00Z", items.get(0).get("updatedAt").asText());
        assertEquals("PROCESSING", items.get(2).get("status").asText());
        assertEquals("FACILITY", items.get(2).get("type").asText());
        assertEquals("2026-12-16T10:02:00Z", items.get(2).get("createdAt").asText());
        assertEquals("2026-12-16T10:03:00Z", items.get(2).get("updatedAt").asText());

        for (String status : List.of("PENDING", "PROCESSING", "REPAIRED", "CLOSED")) {
            JsonNode filtered = assertSuccessEnvelope(
                    getMine(STUDENT_TOKEN, "status=" + status, TRACE_1), TRACE_1);
            assertEquals(1, filtered.get("total").asInt());
            assertEquals(1, filtered.get("items").size());
            assertEquals(status, filtered.get("items").get(0).get("status").asText());
        }
    }

    @Test
    @DisplayName("TC-E-007-02 他人不可见：学生之间数据隔离且不泄露内部字段")
    void otherUserFeedbackInvisibleAndIsolated() throws Exception {
        Instant base = Instant.parse("2026-12-16T10:00:00Z");
        insertTicket("FB-20261216-0000000000000111", "stu-001", "DAMAGED", "PENDING",
                "stu001-本人反馈", base, base);
        insertTicket("FB-20261216-0000000000000112", "stu-002", "FACILITY", "PROCESSING",
                "stu002-他人反馈", base.plusSeconds(60), base.plusSeconds(60));

        ResultActions mine = getMine(STUDENT_TOKEN, null, TRACE_1);
        JsonNode data = assertSuccessEnvelope(mine, TRACE_1);
        assertEquals(1, data.get("total").asInt());
        assertEquals(1, data.get("items").size());
        assertEquals("FB-20261216-0000000000000111", data.get("items").get(0).get("ticketNo").asText());
        assertEquals("stu001-本人反馈", data.get("items").get(0).get("description").asText());
        String raw = mine.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(raw.contains("FB-20261216-0000000000000112"));
        assertFalse(raw.contains("stu002-他人反馈"));
        assertFalse(raw.contains("stu-001"));
        assertFalse(raw.contains("B2-A302"));
        assertFalse(raw.contains("P-B2A302-V1-0101"));
        assertFalse(raw.contains("layoutVersion"));
        assertFalse(raw.contains("roomId"));
        assertFalse(raw.contains("posId"));
        assertFalse(raw.contains("studentId"));

        JsonNode other = assertSuccessEnvelope(getMine(STUDENT2_TOKEN, null, TRACE_1), TRACE_1);
        assertEquals(1, other.get("total").asInt());
        assertEquals(1, other.get("items").size());
        assertEquals("FB-20261216-0000000000000112", other.get("items").get(0).get("ticketNo").asText());
        assertEquals("stu002-他人反馈", other.get("items").get(0).get("description").asText());
    }

    @Test
    @DisplayName("TC-E-007-03 空数据：无反馈用户及无匹配状态返回空列表与 total=0")
    void emptyDataReturnsEmptyPage() throws Exception {
        JsonNode emptyUser = assertSuccessEnvelope(getMine(STUDENT2_TOKEN, null, TRACE_1), TRACE_1);
        assertEquals(0, emptyUser.get("items").size());
        assertEquals(0, emptyUser.get("total").asInt());
        assertEquals(1, emptyUser.get("page").asInt());
        assertEquals(20, emptyUser.get("pageSize").asInt());

        insertTicket("FB-20261216-0000000000000121", "stu-001", "DAMAGED", "PENDING",
                "待处理反馈", Instant.parse("2026-12-16T10:00:00Z"), Instant.parse("2026-12-16T10:00:00Z"));
        JsonNode emptyFilter = assertSuccessEnvelope(
                getMine(STUDENT_TOKEN, "status=CLOSED", TRACE_1), TRACE_1);
        assertEquals(0, emptyFilter.get("items").size());
        assertEquals(0, emptyFilter.get("total").asInt());
        assertEquals(1, emptyFilter.get("page").asInt());
        assertEquals(20, emptyFilter.get("pageSize").asInt());
    }

    @Test
    @DisplayName("TC-E-007-04 鉴权与异常：未认证/非学生/非法参数被拒绝且不泄露反馈数据")
    void unauthorizedAndInvalidRequestsDoNotLeak() throws Exception {
        insertTicket("FB-20261216-0000000000000131", "stu-001", "DAMAGED", "PENDING",
                "敏感反馈描述", Instant.parse("2026-12-16T10:00:00Z"), Instant.parse("2026-12-16T10:00:00Z"));

        ResultActions noToken = getMine(null, null, TRACE_1);
        assertError(noToken, 401, 40101, TRACE_1);
        assertFalse(noToken.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)
                .contains("敏感反馈描述"));

        assertError(getMine("Bearer invalid-token", null, TRACE_1), 401, 40101, TRACE_1);
        assertError(getMine(ADMIN_TOKEN, null, TRACE_1), 403, 40301, TRACE_1);
        assertError(getMine(STUDENT_TOKEN, "page=0", TRACE_1), 400, 40001, TRACE_1);
        assertError(getMine(STUDENT_TOKEN, "pageSize=101", TRACE_1), 400, 40001, TRACE_1);
        assertError(getMine(STUDENT_TOKEN, "status=UNKNOWN", TRACE_1), 400, 40001, TRACE_1);
    }
}
