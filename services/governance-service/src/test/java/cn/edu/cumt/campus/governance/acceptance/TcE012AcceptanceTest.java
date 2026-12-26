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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TcE012AcceptanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TC-E-012 故障与异常分类统计对账验收用例")
class TcE012AcceptanceTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String SERVICE_C_TOKEN = "Bearer test-service-c-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final String STATISTICS = "/api/v1/governance/statistics";
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440901";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655440902";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    TcE012AcceptanceTest(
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
        jdbcTemplate.update("DELETE FROM ticket_relation");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        seedTickets();
    }

    private void seedTickets() {
        insertTicket("FB-20261215-0000000000000901", "B2-A303", "DAMAGED", "PENDING", "2026-12-15T20:00:00Z");
        insertTicket("FB-20261216-0000000000000902", "B2-A302", "DAMAGED", "PENDING", "2026-12-16T09:00:00Z");
        insertTicket("FB-20261216-0000000000000903", "B2-A302", "DAMAGED", "PROCESSING", "2026-12-16T10:00:00Z");
        insertTicket("FB-20261216-0000000000000904", "B2-A302", "FACILITY", "REPAIRED", "2026-12-16T11:00:00Z");
        insertTicket("FB-20261216-0000000000000905", "B2-A303", "FACILITY", "MANUAL_REVIEW", "2026-12-16T12:00:00Z");
        insertTicket("FB-20261217-0000000000000906", "B2-A302", "STATE_MISMATCH", "CLOSED", "2026-12-17T08:00:00Z");
        insertTicket("FB-20261217-0000000000000907", "B1-A101", "STATE_MISMATCH", "REPAIRED", "2026-12-17T09:00:00Z");
        insertTicket("FB-20261217-0000000000000908", "B1-A101", "DAMAGED", "PENDING", "2026-12-17T10:00:00Z");
    }

    private void insertTicket(
            String ticketNo,
            String roomId,
            String type,
            String status,
            String createdAt
    ) {
        Instant created = Instant.parse(createdAt);
        String conclusion = "CLOSED".equals(status) ? "已关闭结论" : null;
        String closeReason = "CLOSED".equals(status) ? "关闭原因" : null;
        String handlerId = "CLOSED".equals(status) ? "gov-admin-001" : null;
        Instant closedAt = "CLOSED".equals(status) ? created : null;
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, handler_id, conclusion, close_reason, closed_at,
                             created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', ?, 1, 'P-71', ?, ?, ?, ?, 'LIVE', ?, ?, ?, ?, ?, ?, 1, ?)
                        """,
                ticketNo,
                roomId,
                type,
                "统计描述-" + ticketNo,
                status,
                LocalDateTime.ofInstant(Instant.parse("2026-12-16T09:55:00Z"), ZoneOffset.UTC),
                handlerId,
                conclusion,
                closeReason,
                closedAt == null ? null : LocalDateTime.ofInstant(closedAt, ZoneOffset.UTC),
                LocalDateTime.ofInstant(created, ZoneOffset.UTC),
                LocalDateTime.ofInstant(created, ZoneOffset.UTC),
                UUID.randomUUID().toString());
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
    }

    private Map<String, Long> statistics(String query) throws Exception {
        JsonNode data = assertSuccess(
                getJson(STATISTICS + "?" + query, ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(2, data.size());
        assertNotNull(data.get("snapshotAt"));
        assertTrue(data.get("snapshotAt").asText()
                .matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z$"));
        Map<String, Long> counts = new LinkedHashMap<>();
        JsonNode items = data.get("items");
        assertTrue(items.isArray());
        for (JsonNode item : items) {
            assertEquals(2, item.size());
            String key = item.get("key").asText();
            assertTrue(!counts.containsKey(key), "统计项重复: " + key);
            counts.put(key, item.get("count").asLong());
        }
        return counts;
    }

    @Test
    @DisplayName("TC-E-012 按教室、类型、状态汇总结果与工单明细 100% 一致")
    void statisticsMatchTicketDetailsAcrossAllDimensions() throws Exception {
        Map<String, Long> byRoom = statistics("groupBy=roomId");
        assertEquals(Map.of("B1-A101", 2L, "B2-A302", 4L, "B2-A303", 2L), byRoom);
        assertEquals(List.of("B1-A101", "B2-A302", "B2-A303"), List.copyOf(byRoom.keySet()));

        Map<String, Long> byType = statistics("groupBy=type");
        assertEquals(Map.of("DAMAGED", 4L, "FACILITY", 2L, "STATE_MISMATCH", 2L), byType);

        Map<String, Long> byStatus = statistics("groupBy=status");
        assertEquals(Map.of(
                "CLOSED", 1L, "MANUAL_REVIEW", 1L, "PENDING", 3L, "PROCESSING", 1L, "REPAIRED", 2L), byStatus);

        JsonNode page = assertSuccess(
                getJson(TICKETS + "?page=1&pageSize=100", ADMIN_TOKEN, TRACE_2), TRACE_2);
        assertEquals(8, page.get("total").asLong());
        Map<String, Long> detailRoom = new LinkedHashMap<>();
        Map<String, Long> detailType = new LinkedHashMap<>();
        Map<String, Long> detailStatus = new LinkedHashMap<>();
        for (JsonNode item : page.get("items")) {
            detailRoom.merge(item.get("roomId").asText(), 1L, Long::sum);
            detailType.merge(item.get("type").asText(), 1L, Long::sum);
            detailStatus.merge(item.get("status").asText(), 1L, Long::sum);
        }
        assertEquals(detailRoom, byRoom);
        assertEquals(detailType, byType);
        assertEquals(detailStatus, byStatus);
        assertEquals(8L, byRoom.values().stream().mapToLong(Long::longValue).sum());
        assertEquals(8L, byType.values().stream().mapToLong(Long::longValue).sum());
        assertEquals(8L, byStatus.values().stream().mapToLong(Long::longValue).sum());
    }

    @Test
    @DisplayName("TC-E-012 按教室与时间范围过滤后统计仍与源表明细一致")
    void statisticsRespectRoomAndInclusiveTimeFilters() throws Exception {
        assertEquals(Map.of("DAMAGED", 2L, "FACILITY", 1L, "STATE_MISMATCH", 1L),
                statistics("groupBy=type&roomId=B2-A302"));

        Map<String, Long> onDec16 = statistics(
                "groupBy=roomId&from=2026-12-16T00:00:00Z&to=2026-12-16T23:59:59.999Z");
        assertEquals(Map.of("B2-A302", 3L, "B2-A303", 1L), onDec16);
        assertEquals(4L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM feedback_ticket WHERE created_at >= ? AND created_at <= ?",
                Long.class,
                LocalDateTime.ofInstant(Instant.parse("2026-12-16T00:00:00Z"), ZoneOffset.UTC),
                LocalDateTime.ofInstant(Instant.parse("2026-12-16T23:59:59.999Z"), ZoneOffset.UTC)));

        Map<String, Long> boundary = statistics(
                "groupBy=type&roomId=B2-A302&from=2026-12-16T10:00:00Z&to=2026-12-16T11:00:00Z");
        assertEquals(Map.of("DAMAGED", 1L, "FACILITY", 1L), boundary);

        Map<String, Long> empty = statistics("groupBy=status&roomId=NO-SUCH-ROOM");
        assertTrue(empty.isEmpty());

        Map<String, Long> emptyRange = statistics(
                "groupBy=status&from=2026-12-18T00:00:00Z&to=2026-12-18T23:59:59Z");
        assertTrue(emptyRange.isEmpty());
    }

    @Test
    @DisplayName("TC-E-012 统计接口权限与参数校验")
    void statisticsEnforceAuthAndValidation() throws Exception {
        assertError(getJson(STATISTICS + "?groupBy=roomId", null, TRACE_1), 401, 40101, TRACE_1);
        assertError(getJson(STATISTICS + "?groupBy=roomId", STUDENT_TOKEN, TRACE_1), 403, 40301, TRACE_1);
        assertError(getJson(STATISTICS + "?groupBy=roomId", SERVICE_C_TOKEN, TRACE_1), 403, 40301, TRACE_1);
        assertError(getJson(STATISTICS, ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);
        assertError(getJson(STATISTICS + "?groupBy=seat", ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);
        assertError(getJson(STATISTICS + "?groupBy=roomId&from=not-a-date", ADMIN_TOKEN, TRACE_1),
                400, 40001, TRACE_1);
        assertError(getJson(STATISTICS
                        + "?groupBy=roomId&from=2026-12-17T00:00:00Z&to=2026-12-16T00:00:00Z",
                ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);
    }
}
