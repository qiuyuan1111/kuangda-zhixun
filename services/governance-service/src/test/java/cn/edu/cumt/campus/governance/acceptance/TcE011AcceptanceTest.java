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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TcE011AcceptanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TC-E-011 同座位重复反馈关联边界验收用例")
class TcE011AcceptanceTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final String RELATIONS = "/api/v1/governance/relations";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440801";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655440802";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    TcE011AcceptanceTest(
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
    }

    private void insertTicket(
            String ticketNo,
            String roomId,
            long layoutVersion,
            String posId,
            String type,
            Instant createdAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', ?, ?, ?, ?, ?, 'PENDING', ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo,
                roomId,
                layoutVersion,
                posId,
                type,
                "验收描述-" + ticketNo,
                LocalDateTime.ofInstant(Instant.parse("2026-12-16T09:55:00Z"), ZoneOffset.UTC),
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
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

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }

    private List<String> relatedTicketNos(JsonNode data) {
        List<String> result = new ArrayList<>();
        for (JsonNode item : data.get("items")) {
            result.add(item.get("relatedTicketNo").asText());
        }
        return result;
    }

    @Test
    @DisplayName("TC-E-011 同布局同位置同类相近时段反馈提示关联，且重复查询不重复写入")
    void sameSeatSameTypeWithinWindowIsSuggested() throws Exception {
        String ticketA = "FB-20261216-0000000000000801";
        String ticketB = "FB-20261216-0000000000000802";
        String ticketC = "FB-20261216-0000000000000803";
        insertTicket(ticketA, "B2-A302", 1, "P-71", "DAMAGED", T0);
        insertTicket(ticketB, "B2-A302", 1, "P-71", "DAMAGED", T0.plusSeconds(3600));
        insertTicket(ticketC, "B2-A302", 1, "P-71", "DAMAGED", T0.plusSeconds(7200));

        assertSuccess(postJson(TICKETS + "/" + ticketA + "/accept", ADMIN_TOKEN,
                "tc11-accept-a", TRACE_1, "{\"version\":1}"), TRACE_1);

        JsonNode relationsA = assertSuccess(
                getJson(TICKETS + "/" + ticketA + "/relations", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, relationsA.size());
        assertEquals(List.of(ticketB, ticketC), relatedTicketNos(relationsA));
        for (JsonNode item : relationsA.get("items")) {
            assertEquals(3, item.size());
            assertTrue(item.get("relationId").asText().matches("^\\d+$"));
            assertEquals("PENDING", item.get("status").asText());
        }

        JsonNode relationsB = assertSuccess(
                getJson(TICKETS + "/" + ticketB + "/relations", ADMIN_TOKEN, TRACE_2), TRACE_2);
        assertEquals(List.of(ticketA, ticketC), relatedTicketNos(relationsB));

        JsonNode relationsC = assertSuccess(
                getJson(TICKETS + "/" + ticketC + "/relations", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(List.of(ticketA, ticketB), relatedTicketNos(relationsC));

        JsonNode repeated = assertSuccess(
                getJson(TICKETS + "/" + ticketA + "/relations", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(2, repeated.get("items").size());
        assertEquals(3, count("ticket_relation"));
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT ticket_no, related_ticket_no, relation_type, relation_status, reason, operator_id "
                        + "FROM ticket_relation ORDER BY relation_id ASC");
        for (Map<String, Object> row : rows) {
            assertTrue(row.get("ticket_no").toString().compareTo(row.get("related_ticket_no").toString()) < 0);
            assertEquals("SAME_SEAT_SAME_TYPE", row.get("relation_type"));
            assertEquals("PENDING", row.get("relation_status"));
            assertNotNull(row.get("reason"));
            assertTrue(!row.get("reason").toString().isBlank());
        }
        assertEquals(3, count("feedback_ticket"));
        assertEquals("PROCESSING", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketA));
    }

    @Test
    @DisplayName("TC-E-011 跨布局版本、不同位置、不同教室、不同类型均不关联")
    void crossLayoutPositionRoomTypeAreNeverRelated() throws Exception {
        String ticketA = "FB-20261216-0000000000000811";
        insertTicket(ticketA, "B2-A302", 1, "P-71", "DAMAGED", T0);
        insertTicket("FB-20261216-0000000000000812", "B2-A302", 1, "P-71", "FACILITY", T0.plusSeconds(60));
        insertTicket("FB-20261216-0000000000000813", "B2-A302", 2, "P-71", "DAMAGED", T0.plusSeconds(120));
        insertTicket("FB-20261216-0000000000000814", "B2-A302", 1, "P-72", "DAMAGED", T0.plusSeconds(180));
        insertTicket("FB-20261216-0000000000000815", "B2-A303", 1, "P-71", "DAMAGED", T0.plusSeconds(240));

        for (String ticketNo : List.of(
                "FB-20261216-0000000000000811",
                "FB-20261216-0000000000000812",
                "FB-20261216-0000000000000813",
                "FB-20261216-0000000000000814",
                "FB-20261216-0000000000000815")) {
            JsonNode data = assertSuccess(
                    getJson(TICKETS + "/" + ticketNo + "/relations", ADMIN_TOKEN, TRACE_1), TRACE_1);
            assertEquals(0, data.get("items").size(), "不应关联: " + ticketNo);
        }
        assertEquals(0, count("ticket_relation"));
    }

    @Test
    @DisplayName("TC-E-011 超出 24 小时时间窗不关联，恰好 24 小时边界仍提示关联")
    void outOfWindowIsNotRelatedBoundaryIsIncluded() throws Exception {
        String ticketA = "FB-20261216-0000000000000821";
        String boundary = "FB-20261216-0000000000000822";
        String outside = "FB-20261216-0000000000000823";
        insertTicket(ticketA, "B2-A302", 1, "P-71", "DAMAGED", T0);
        insertTicket(boundary, "B2-A302", 1, "P-71", "DAMAGED", T0.plusSeconds(24 * 3600));
        insertTicket(outside, "B2-A302", 1, "P-71", "DAMAGED", T0.plusSeconds(24 * 3600).plusMillis(1));

        JsonNode relationsA = assertSuccess(
                getJson(TICKETS + "/" + ticketA + "/relations", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(List.of(boundary), relatedTicketNos(relationsA));
        assertEquals(1, count("ticket_relation"));

        JsonNode relationsOutside = assertSuccess(
                getJson(TICKETS + "/" + outside + "/relations", ADMIN_TOKEN, TRACE_2), TRACE_2);
        assertEquals(List.of(boundary), relatedTicketNos(relationsOutside));
        assertEquals(2, count("ticket_relation"));
        Map<String, Object> outsideRow = jdbcTemplate.queryForMap(
                "SELECT ticket_no, related_ticket_no FROM ticket_relation WHERE related_ticket_no = ?",
                outside);
        assertEquals(boundary, outsideRow.get("ticket_no"));
        assertEquals(outside, outsideRow.get("related_ticket_no"));
    }

    @Test
    @DisplayName("TC-E-011 关联查询权限、对象不存在校验")
    void relationsQueryEnforcesAuthAndTicketExistence() throws Exception {
        String ticketA = "FB-20261216-0000000000000831";
        insertTicket(ticketA, "B2-A302", 1, "P-71", "DAMAGED", T0);

        assertError(getJson(TICKETS + "/" + ticketA + "/relations", null, TRACE_1), 401, 40101, TRACE_1);
        assertError(getJson(TICKETS + "/" + ticketA + "/relations", STUDENT_TOKEN, TRACE_1), 403, 40301, TRACE_1);
        assertError(getJson(TICKETS + "/FB-MISSING/relations", ADMIN_TOKEN, TRACE_1), 404, 40401, TRACE_1);
    }

    @Test
    @DisplayName("TC-E-011 确认/拒绝关联：幂等、版本约束、审计留痕、不删除原工单")
    void decisionConfirmRejectIdempotencyAuditAndNoTicketDeletion() throws Exception {
        String ticketA = "FB-20261216-0000000000000841";
        String ticketB = "FB-20261216-0000000000000842";
        insertTicket(ticketA, "B2-A302", 1, "P-71", "DAMAGED", T0);
        insertTicket(ticketB, "B2-A302", 1, "P-71", "DAMAGED", T0.plusSeconds(600));

        JsonNode relationsA = assertSuccess(
                getJson(TICKETS + "/" + ticketA + "/relations", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, relationsA.get("items").size());
        String relationId = relationsA.get("items").get(0).get("relationId").asText();
        String decisionPath = RELATIONS + "/" + relationId + "/decision";
        String confirmBody = "{\"action\":\"CONFIRM\",\"reason\":\"确认重复反馈\"}";

        assertError(postJson(decisionPath, null, "tc11-nodec-auth", TRACE_1, confirmBody), 401, 40101, TRACE_1);
        assertError(postJson(decisionPath, STUDENT_TOKEN, "tc11-nodec-student", TRACE_1, confirmBody),
                403, 40301, TRACE_1);
        assertError(postJson(decisionPath, ADMIN_TOKEN, null, TRACE_1, confirmBody), 400, 40001, TRACE_1);
        assertError(postJson(decisionPath, ADMIN_TOKEN, "tc11-bad-action", TRACE_1,
                "{\"action\":\"MERGE\",\"reason\":\"非法动作\"}"), 400, 40001, TRACE_1);
        assertError(postJson(decisionPath, ADMIN_TOKEN, "tc11-blank-reason", TRACE_1,
                "{\"action\":\"CONFIRM\",\"reason\":\"  \"}"), 400, 40001, TRACE_1);
        assertError(postJson(RELATIONS + "/999999/decision", ADMIN_TOKEN, "tc11-missing-rel", TRACE_1,
                confirmBody), 404, 40401, TRACE_1);
        assertError(postJson(RELATIONS + "/abc/decision", ADMIN_TOKEN, "tc11-bad-rel", TRACE_1,
                confirmBody), 400, 40001, TRACE_1);

        JsonNode confirmed = assertSuccess(postJson(decisionPath, ADMIN_TOKEN, "tc11-confirm-1",
                TRACE_1, confirmBody), TRACE_1);
        assertEquals(2, confirmed.size());
        assertEquals(relationId, confirmed.get("relationId").asText());
        assertEquals("CONFIRMED", confirmed.get("status").asText());
        Map<String, Object> relation = jdbcTemplate.queryForMap(
                "SELECT relation_status, operator_id, confirmed_at, ticket_no, related_ticket_no "
                        + "FROM ticket_relation WHERE relation_id = ?", Long.parseLong(relationId));
        assertEquals("CONFIRMED", relation.get("relation_status"));
        assertEquals("gov-admin-001", relation.get("operator_id"));
        assertNotNull(relation.get("confirmed_at"));
        assertEquals(ticketA, relation.get("ticket_no"));
        assertEquals(ticketB, relation.get("related_ticket_no"));
        assertEquals(2, count("feedback_ticket"));
        assertEquals(0, ((Number) jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM feedback_ticket WHERE ticket_status <> 'PENDING'", Integer.class)).intValue());
        List<Map<String, Object>> audits = jdbcTemplate.queryForList(
                "SELECT ticket_no, operator_id, action, before_status, after_status, after_snapshot, conclusion "
                        + "FROM ticket_audit_log ORDER BY audit_id ASC");
        assertEquals(2, audits.size());
        for (Map<String, Object> audit : audits) {
            assertEquals("RELATION_CONFIRMED", audit.get("action"));
            assertEquals("gov-admin-001", audit.get("operator_id"));
            assertEquals("PENDING", audit.get("before_status"));
            assertEquals("PENDING", audit.get("after_status"));
            assertEquals("确认重复反馈", audit.get("conclusion"));
            assertTrue(audit.get("after_snapshot").toString().contains("CONFIRMED"));
        }

        JsonNode replayed = assertSuccess(postJson(decisionPath, ADMIN_TOKEN, "tc11-confirm-1",
                TRACE_1, confirmBody), TRACE_1);
        assertEquals("CONFIRMED", replayed.get("status").asText());
        assertEquals(2, count("ticket_audit_log"));
        assertEquals(1, count("idempotency_record"));

        assertError(postJson(decisionPath, ADMIN_TOKEN, "tc11-confirm-1", TRACE_1,
                "{\"action\":\"REJECT\",\"reason\":\"确认重复反馈\"}"), 409, 40901, TRACE_1);
        assertError(postJson(decisionPath, ADMIN_TOKEN, "tc11-confirm-again", TRACE_1,
                "{\"action\":\"REJECT\",\"reason\":\"重复处置\"}"), 409, 40901, TRACE_1);
        assertEquals(2, count("ticket_audit_log"));

        JsonNode stillPrompted = assertSuccess(
                getJson(TICKETS + "/" + ticketB + "/relations", ADMIN_TOKEN, TRACE_2), TRACE_2);
        assertEquals("CONFIRMED", stillPrompted.get("items").get(0).get("status").asText());

        String ticketC = "FB-20261216-0000000000000843";
        String ticketD = "FB-20261216-0000000000000844";
        insertTicket(ticketC, "B2-A302", 1, "P-72", "FACILITY", T0);
        insertTicket(ticketD, "B2-A302", 1, "P-72", "FACILITY", T0.plusSeconds(300));
        JsonNode relationsC = assertSuccess(
                getJson(TICKETS + "/" + ticketC + "/relations", ADMIN_TOKEN, TRACE_1), TRACE_1);
        String rejectRelationId = relationsC.get("items").get(0).get("relationId").asText();
        JsonNode rejected = assertSuccess(postJson(RELATIONS + "/" + rejectRelationId + "/decision",
                ADMIN_TOKEN, "tc11-reject-1", TRACE_1,
                "{\"action\":\"REJECT\",\"reason\":\"非同一问题\"}"), TRACE_1);
        assertEquals(rejectRelationId, rejected.get("relationId").asText());
        assertEquals("REJECTED", rejected.get("status").asText());
        assertEquals("REJECTED", jdbcTemplate.queryForObject(
                "SELECT relation_status FROM ticket_relation WHERE relation_id = ?",
                String.class, Long.parseLong(rejectRelationId)));
        assertEquals(4, count("ticket_audit_log"));
        assertEquals(2, ((Number) jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ticket_audit_log WHERE action = 'RELATION_REJECTED' "
                        + "AND conclusion = '非同一问题'", Integer.class)).intValue());
        assertEquals(4, count("feedback_ticket"));
    }
}
