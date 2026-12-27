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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TcE006AcceptanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TC-E-006 核实后排除推荐、修复后恢复与 B 视觉记录不变验收用例")
class TcE006AcceptanceTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String SERVICE_C_TOKEN = "Bearer test-service-c-token";
    private static final String SERVICE_D_TOKEN = "Bearer test-service-d-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final String RESTRICTIONS = "/api/v1/governance/restrictions";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final Instant OBSERVED_AT = Instant.parse("2026-12-16T09:55:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440901";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    TcE006AcceptanceTest(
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
        jdbcTemplate.update("DELETE FROM ticket_layout_mapping");
        jdbcTemplate.update("DELETE FROM outbox_event");
        jdbcTemplate.update("DELETE FROM restriction_snapshot_state");
        jdbcTemplate.update("DELETE FROM seat_restriction_case");
        jdbcTemplate.update("DELETE FROM seat_restriction");
        jdbcTemplate.update("DELETE FROM ticket_evidence");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
    }

    private void insertTicket(String ticketNo, String posId, String type, String status) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', 'B2-A302', 1, ?, ?, ?, ?, ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo,
                posId,
                type,
                "原始描述-" + ticketNo,
                status,
                LocalDateTime.ofInstant(OBSERVED_AT, ZoneOffset.UTC),
                LocalDateTime.ofInstant(T0, ZoneOffset.UTC),
                LocalDateTime.ofInstant(T0, ZoneOffset.UTC),
                UUID.randomUUID().toString());
    }

    private ResultActions postJson(
            String path,
            String authorization,
            String idempotencyKey,
            String traceId,
            String body
    ) throws Exception {
        MockHttpServletRequestBuilder request = post(path)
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
        var traceHeaders = result.andReturn().getResponse().getHeaders("X-Trace-Id");
        assertEquals(1, traceHeaders.size());
        assertEquals(traceId, traceHeaders.get(0));
        JsonNode root = responseJson(result);
        assertEquals(4, root.size());
        assertEquals(0, root.get("code").asInt());
        assertEquals(traceId, root.get("traceId").asText());
        return root.get("data");
    }

    private void accept(String ticketNo, long version) throws Exception {
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/accept", ADMIN_TOKEN,
                "accept-" + ticketNo, TRACE_1, "{\"version\":" + version + "}"), TRACE_1);
    }

    private void verifyWithRestriction(String ticketNo, long version) throws Exception {
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/verify", ADMIN_TOKEN,
                "verify-" + ticketNo, TRACE_1,
                "{\"version\":" + version + ",\"affectsUse\":true,\"conclusion\":\"确认损坏影响使用\"," +
                        "\"evidence\":\"现场核实证据\"}"),
                TRACE_1);
    }

    private void repairTicket(String ticketNo, long version) throws Exception {
        String conditionId = jdbcTemplate.queryForObject(
                "SELECT condition_id FROM seat_restriction_case WHERE ticket_no = ?", String.class, ticketNo);
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/repair", ADMIN_TOKEN, "repair-" + ticketNo, TRACE_1,
                "{\"version\":" + version + ",\"conditionId\":\"" + conditionId
                        + "\",\"evidence\":\"维修提交照片\",\"conclusion\":\"修复确认\"}"), TRACE_1);
    }

    @Test
    @DisplayName("TC-E-006-01 核实后排除推荐：C/D 快照返回生效限制并与 outbox 水位一致")
    void verifyExcludesSeatFromRecommendationAndSyncsSnapshot() throws Exception {
        String ticketNo = "FB-20261216-0000000000000901";
        insertTicket(ticketNo, "P-901", "DAMAGED", "PENDING");
        accept(ticketNo, 1);
        verifyWithRestriction(ticketNo, 2);

        Map<String, Object> ticket = jdbcTemplate.queryForMap(
                "SELECT ticket_status, affects_use, verified_at, version FROM feedback_ticket WHERE ticket_no = ?",
                ticketNo);
        assertEquals("PROCESSING", ticket.get("ticket_status"));
        assertEquals(true, ticket.get("affects_use"));
        assertEquals(3L, ((Number) ticket.get("version")).longValue());

        for (String token : new String[]{SERVICE_C_TOKEN, SERVICE_D_TOKEN}) {
            JsonNode snapshot = assertSuccess(getJson(
                    RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", token, TRACE_1), TRACE_1);
            assertEquals("B2-A302", snapshot.get("roomId").asText());
            assertEquals(1, snapshot.get("layoutVersion").asInt());
            assertEquals(1, snapshot.get("snapshotVersion").asInt());
            assertTrue(snapshot.get("asOf").asText()
                    .matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z$"));
            assertEquals(1, snapshot.get("items").size());
            JsonNode item = snapshot.get("items").get(0);
            assertEquals("B2-A302", item.get("roomId").asText());
            assertEquals("P-901", item.get("posId").asText());
            assertEquals(1, item.get("layoutVersion").asInt());
            assertTrue(item.get("restricted").asBoolean());
            assertEquals("DAMAGED", item.get("reason").asText());
            assertTrue(item.get("updatedAt").asText()
                    .matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z$"));
        }

        assertEquals(1, count("outbox_event"));
        Map<String, Object> outbox = jdbcTemplate.queryForMap("SELECT event_id, event_type, aggregate_key, " +
                "aggregate_version, topic, payload, status, retry_count, next_retry_at, lease_until, lease_token, " +
                "last_error, created_at, published_at, trace_id FROM outbox_event");
        assertEquals("restriction.changed", outbox.get("event_type"));
        assertEquals("PENDING", outbox.get("status"));
        assertEquals("B2-A302:1:P-901", outbox.get("aggregate_key"));
        JsonNode event = objectMapper.readTree((String) outbox.get("payload"));
        assertEquals(1, event.get("payload").get("snapshotVersion").asInt());
        assertTrue(event.get("payload").get("restricted").asBoolean());
        assertEquals("DAMAGED", event.get("payload").get("reason").asText());
        assertEquals(ticketNo, event.get("payload").get("ticketNo").asText());
        assertTrue(event.get("payload").has("verifiedAt"));
        assertFalse(event.get("payload").has("repairedAt"));
    }

    @Test
    @DisplayName("TC-E-006-02 修复后恢复：C/D 快照清零、水位递增，outbox 发布解除事件")
    void repairRestoresSeatAndSyncsRelease() throws Exception {
        String ticketNo = "FB-20261216-0000000000000911";
        insertTicket(ticketNo, "P-911", "FACILITY", "PENDING");
        accept(ticketNo, 1);
        verifyWithRestriction(ticketNo, 2);
        assertEquals(1, count("outbox_event"));

        repairTicket(ticketNo, 3);
        assertEquals("REPAIRED", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketNo));
        assertEquals(false, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction", Boolean.class));
        assertEquals(0, ((Number) jdbcTemplate.queryForObject(
                "SELECT active_case_count FROM seat_restriction", Integer.class)).intValue());

        for (String token : new String[]{SERVICE_C_TOKEN, SERVICE_D_TOKEN}) {
            JsonNode snapshot = assertSuccess(getJson(
                    RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", token, TRACE_1), TRACE_1);
            assertEquals(2, snapshot.get("snapshotVersion").asInt());
            assertEquals(0, snapshot.get("items").size());
        }
        assertEquals(2, count("outbox_event"));
        String latest = jdbcTemplate.queryForObject(
                "SELECT payload FROM outbox_event ORDER BY created_at DESC, aggregate_version DESC LIMIT 1",
                String.class);
        JsonNode event = objectMapper.readTree(latest);
        assertEquals(2, event.get("payload").get("snapshotVersion").asInt());
        assertFalse(event.get("payload").get("restricted").asBoolean());
        assertTrue(event.get("payload").has("repairedAt"));
        assertFalse(event.get("payload").has("verifiedAt"));
    }

    @Test
    @DisplayName("TC-E-006-03 B 视觉记录不变：E 仅独立存储限制，不覆盖原始观测且不影响其他座位")
    void restrictionDoesNotOverwriteOriginalObservationOrAffectOtherSeats() throws Exception {
        String ticketNo = "FB-20261216-0000000000000921";
        String otherTicket = "FB-20261216-0000000000000922";
        insertTicket(ticketNo, "P-921", "STATE_MISMATCH", "PENDING");
        insertTicket(otherTicket, "P-922", "DAMAGED", "PENDING");
        Map<String, Object> before = jdbcTemplate.queryForMap(
                "SELECT student_id, room_id, pos_id, problem_type, description, observed_at, source, trace_id "
                        + "FROM feedback_ticket WHERE ticket_no = ?", ticketNo);

        accept(ticketNo, 1);
        verifyWithRestriction(ticketNo, 2);
        JsonNode activeSnapshot = assertSuccess(getJson(
                RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, activeSnapshot.get("items").size());
        assertEquals("P-921", activeSnapshot.get("items").get(0).get("posId").asText());
        assertEquals(1, count("seat_restriction"));
        assertEquals(0, ((Number) jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM seat_restriction WHERE pos_id = ?", Integer.class, "P-922")).intValue());

        repairTicket(ticketNo, 3);

        Map<String, Object> after = jdbcTemplate.queryForMap(
                "SELECT student_id, room_id, pos_id, problem_type, description, observed_at, source, trace_id "
                        + "FROM feedback_ticket WHERE ticket_no = ?", ticketNo);
        assertEquals(before.get("student_id"), after.get("student_id"));
        assertEquals(before.get("room_id"), after.get("room_id"));
        assertEquals(before.get("pos_id"), after.get("pos_id"));
        assertEquals(before.get("problem_type"), after.get("problem_type"));
        assertEquals(before.get("description"), after.get("description"));
        assertEquals(before.get("observed_at"), after.get("observed_at"));
        assertEquals(before.get("source"), after.get("source"));
        assertEquals(before.get("trace_id"), after.get("trace_id"));

        Map<String, Object> other = jdbcTemplate.queryForMap(
                "SELECT ticket_status, handler_id, affects_use, version FROM feedback_ticket WHERE ticket_no = ?",
                otherTicket);
        assertEquals("PENDING", other.get("ticket_status"));
        assertEquals(null, other.get("handler_id"));
        assertEquals(null, other.get("affects_use"));
        assertEquals(1L, ((Number) other.get("version")).longValue());
        assertEquals(0, ((Number) jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM seat_restriction_case WHERE ticket_no = ?", Integer.class,
                otherTicket)).intValue());
    }

    @Test
    @DisplayName("X-Trace-Id 单值响应头：错误响应与未匹配路由仅返回一个值")
    void traceIdHeaderIsSingleValueForErrorsAndUnknownRoutes() throws Exception {
        assertErrorWithSingleTraceHeader(
                getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=0", SERVICE_C_TOKEN, TRACE_1), 400, TRACE_1);
        assertErrorWithSingleTraceHeader(
                getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", null, TRACE_1), 401, TRACE_1);
        assertErrorWithSingleTraceHeader(
                getJson(TICKETS, SERVICE_C_TOKEN, TRACE_1), 403, TRACE_1);
        assertErrorWithSingleTraceHeader(
                getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1), 503, TRACE_1);
        assertErrorWithSingleTraceHeader(
                getJson("/api/v1/governance/not-exists", SERVICE_C_TOKEN, TRACE_1), 404, TRACE_1);
    }

    private void assertErrorWithSingleTraceHeader(ResultActions result, int expectedStatus, String traceId)
            throws Exception {
        result.andExpect(status().is(expectedStatus));
        var traceHeaders = result.andReturn().getResponse().getHeaders("X-Trace-Id");
        assertEquals(1, traceHeaders.size());
        assertEquals(traceId, traceHeaders.get(0));
        JsonNode root = responseJson(result);
        assertEquals(traceId, root.get("traceId").asText());
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
