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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TcE002E003E004AcceptanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TC-E-002/003/004 工单权限、状态流转与布局变更验收用例")
class TcE002E003E004AcceptanceTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String RESOURCE_ADMIN_TOKEN = "Bearer test-admin-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440501";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655440502";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    TcE002E003E004AcceptanceTest(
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

    private void insertTicket(
            String ticketNo,
            String roomId,
            String posId,
            long layoutVersion,
            String type,
            String status
    ) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', ?, ?, ?, ?, ?, ?, ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo,
                roomId,
                layoutVersion,
                posId,
                type,
                "验收描述-" + ticketNo,
                status,
                LocalDateTime.ofInstant(Instant.parse("2026-12-16T09:55:00Z"), ZoneOffset.UTC),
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

    private void assertNoWorkflowWrites() {
        assertEquals(0, count("ticket_audit_log"));
        assertEquals(0, count("idempotency_record"));
        assertEquals(0, count("ticket_evidence"));
        assertEquals(0, count("seat_restriction"));
        assertEquals(0, count("seat_restriction_case"));
        assertEquals(0, count("outbox_event"));
        assertEquals(0, count("ticket_layout_mapping"));
    }

    @Test
    @DisplayName("TC-E-002 角色权限隔离：未认证与学生/资源管理员越权操作管理员工单均被拒绝且无写入")
    void rolePermissionIsolation() throws Exception {
        String ticketNo = "FB-20261216-0000000000000501";
        insertTicket(ticketNo, "B2-A302", "P-51", 1, "DAMAGED", "PENDING");
        String acceptPath = TICKETS + "/" + ticketNo + "/accept";
        String verifyPath = TICKETS + "/" + ticketNo + "/verify";
        String repairPath = TICKETS + "/" + ticketNo + "/repair";
        String mappingPath = TICKETS + "/" + ticketNo + "/layout-mapping";
        String acceptBody = "{\"version\":1}";
        String verifyBody = "{\"version\":1,\"affectsUse\":true,\"conclusion\":\"c\",\"evidence\":\"e\"}";
        String repairBody = "{\"version\":1,\"conditionId\":\"cond-1\",\"evidence\":\"e\",\"conclusion\":\"c\"}";
        String mappingBody = "{\"version\":1,\"newLayoutVersion\":2,\"newPosId\":null,\"reliable\":false," +
                "\"evidence\":\"e\"}";

        assertError(getJson(TICKETS, null, TRACE_1), 401, 40101, TRACE_1);
        assertError(getJson(TICKETS + "/" + ticketNo, null, TRACE_1), 401, 40101, TRACE_1);
        assertError(postJson(acceptPath, null, "k-1", TRACE_1, acceptBody), 401, 40101, TRACE_1);
        assertError(postJson(verifyPath, null, "k-2", TRACE_1, verifyBody), 401, 40101, TRACE_1);
        assertError(postJson(repairPath, null, "k-3", TRACE_1, repairBody), 401, 40101, TRACE_1);
        assertError(postJson(mappingPath, null, "k-4", TRACE_1, mappingBody), 401, 40101, TRACE_1);

        for (String token : List.of(STUDENT_TOKEN, RESOURCE_ADMIN_TOKEN)) {
            assertError(getJson(TICKETS, token, TRACE_1), 403, 40301, TRACE_1);
            assertError(getJson(TICKETS + "/" + ticketNo, token, TRACE_1), 403, 40301, TRACE_1);
            assertError(postJson(acceptPath, token, "k-1", TRACE_1, acceptBody), 403, 40301, TRACE_1);
            assertError(postJson(verifyPath, token, "k-2", TRACE_1, verifyBody), 403, 40301, TRACE_1);
            assertError(postJson(repairPath, token, "k-3", TRACE_1, repairBody), 403, 40301, TRACE_1);
            assertError(postJson(mappingPath, token, "k-4", TRACE_1, mappingBody), 403, 40301, TRACE_1);
        }

        Map<String, Object> ticket = jdbcTemplate.queryForMap(
                "SELECT ticket_status, handler_id, version FROM feedback_ticket WHERE ticket_no = ?", ticketNo);
        assertEquals("PENDING", ticket.get("ticket_status"));
        assertNull(ticket.get("handler_id"));
        assertEquals(1L, ((Number) ticket.get("version")).longValue());
        assertNoWorkflowWrites();

        JsonNode list = assertSuccess(getJson(TICKETS, ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, list.get("total").asInt());
        JsonNode detail = assertSuccess(getJson(TICKETS + "/" + ticketNo, ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(ticketNo, detail.get("ticket").get("ticketNo").asText());
        assertEquals("P-51", detail.get("ticket").get("posId").asText());
        assertEquals(1, detail.get("ticket").get("layoutVersion").asInt());
    }

    @Test
    @DisplayName("TC-E-003 工单流转：定位、受理、核实证据、修复解除限制并留存完整审计")
    void ticketFlowLocatesAndTransitionsWithEvidence() throws Exception {
        String ticketNo = "FB-20261216-0000000000000511";
        insertTicket(ticketNo, "B2-A302", "P-511", 1, "DAMAGED", "PENDING");

        JsonNode located = assertSuccess(getJson(
                TICKETS + "?roomId=B2-A302&status=PENDING&type=DAMAGED", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, located.get("total").asInt());
        JsonNode locatedItem = located.get("items").get(0);
        assertEquals(ticketNo, locatedItem.get("ticketNo").asText());
        assertEquals("B2-A302", locatedItem.get("roomId").asText());
        assertEquals("P-511", locatedItem.get("posId").asText());
        assertEquals(1, locatedItem.get("layoutVersion").asInt());

        JsonNode accepted = assertSuccess(postJson(
                TICKETS + "/" + ticketNo + "/accept", ADMIN_TOKEN, "tc3-accept", TRACE_1,
                "{\"version\":1}"), TRACE_1);
        assertEquals("PROCESSING", accepted.get("status").asText());
        assertEquals(2, accepted.get("version").asLong());
        Map<String, Object> afterAccept = jdbcTemplate.queryForMap(
                "SELECT ticket_status, handler_id, version FROM feedback_ticket WHERE ticket_no = ?", ticketNo);
        assertEquals("PROCESSING", afterAccept.get("ticket_status"));
        assertEquals("gov-admin-001", afterAccept.get("handler_id"));
        assertEquals(2L, ((Number) afterAccept.get("version")).longValue());

        JsonNode verified = assertSuccess(postJson(
                TICKETS + "/" + ticketNo + "/verify", ADMIN_TOKEN, "tc3-verify", TRACE_1,
                "{\"version\":2,\"affectsUse\":true,\"conclusion\":\"确认影响使用\","
                        + "\"evidence\":\"现场照片与核查记录\"}"), TRACE_1);
        assertEquals(4, verified.size());
        assertEquals("PROCESSING", verified.get("status").asText());
        assertEquals(3, verified.get("version").asLong());
        assertTrue(verified.get("conditionId").isTextual());
        String conditionId = verified.get("conditionId").asText();
        assertFalse(conditionId.isBlank());
        Map<String, Object> afterVerify = jdbcTemplate.queryForMap(
                "SELECT affects_use, conclusion, verified_at FROM feedback_ticket WHERE ticket_no = ?", ticketNo);
        assertEquals(true, afterVerify.get("affects_use"));
        assertEquals("确认影响使用", afterVerify.get("conclusion"));
        assertNotNull(afterVerify.get("verified_at"));
        assertEquals(1, count("ticket_evidence"));
        assertEquals("现场照片与核查记录", jdbcTemplate.queryForObject(
                "SELECT description FROM ticket_evidence WHERE ticket_no = ?", String.class, ticketNo));
        assertEquals(1, count("seat_restriction_case"));
        assertEquals(true, jdbcTemplate.queryForObject("SELECT restricted FROM seat_restriction", Boolean.class));
        assertEquals(1, count("outbox_event"));
        assertEquals(conditionId, jdbcTemplate.queryForObject(
                "SELECT condition_id FROM seat_restriction_case WHERE ticket_no = ?", String.class, ticketNo));

        JsonNode repaired = assertSuccess(postJson(
                TICKETS + "/" + ticketNo + "/repair", ADMIN_TOKEN, "tc3-repair", TRACE_1,
                "{\"version\":3,\"conditionId\":\"" + conditionId
                        + "\",\"evidence\":\"维修完成照片\",\"conclusion\":\"已修复确认\"}"), TRACE_1);
        assertEquals("REPAIRED", repaired.get("status").asText());
        assertEquals(4, repaired.get("version").asLong());
        assertEquals("REPAIRED", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketNo));
        assertEquals(false, jdbcTemplate.queryForObject("SELECT restricted FROM seat_restriction", Boolean.class));
        assertEquals(0, ((Number) jdbcTemplate.queryForObject(
                "SELECT active_case_count FROM seat_restriction", Integer.class)).intValue());
        assertEquals(false, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction_case WHERE condition_id = ?", Boolean.class, conditionId));
        assertEquals(2, count("outbox_event"));

        JsonNode detail = assertSuccess(getJson(TICKETS + "/" + ticketNo, ADMIN_TOKEN, TRACE_1), TRACE_1);
        JsonNode ticket = detail.get("ticket");
        assertEquals("REPAIRED", ticket.get("status").asText());
        assertEquals(4, ticket.get("version").asInt());
        assertEquals("B2-A302", ticket.get("roomId").asText());
        assertEquals("P-511", ticket.get("posId").asText());
        JsonNode audit = detail.get("audit");
        assertEquals(3, audit.size());
        List<String> actions = new ArrayList<>();
        for (JsonNode entry : audit) {
            actions.add(entry.get("action").asText());
            assertEquals("gov-admin-001", entry.get("operatorId").asText());
            assertTrue(entry.get("occurredAt").isTextual());
            assertTrue(entry.get("conclusion").asText().length() > 0);
        }
        assertEquals(List.of("ACCEPT", "VERIFY", "REPAIR"), actions);
        assertEquals(1, detail.get("evidence").size());
        assertEquals("现场照片与核查记录", detail.get("evidence").get(0).get("description").asText());
    }

    @Test
    @DisplayName("TC-E-004 布局变更与历史工单：保留旧版本位置，不确定映射标记待人工核查")
    void layoutChangePreservesHistoryAndMarksUncertainMapping() throws Exception {
        String ticketNo = "FB-20261216-0000000000000521";
        insertTicket(ticketNo, "B2-A302", "P-OLD-521", 1, "DAMAGED", "PENDING");

        JsonNode uncertain = assertSuccess(postJson(
                TICKETS + "/" + ticketNo + "/layout-mapping", ADMIN_TOKEN, "tc4-map-uncertain", TRACE_1,
                "{\"version\":1,\"newLayoutVersion\":2,\"newPosId\":null,"
                        + "\"reliable\":false,\"evidence\":\"旧位置无法可靠映射到新布局\"}"), TRACE_1);
        assertEquals("MANUAL_REVIEW", uncertain.get("status").asText());
        assertEquals(2, uncertain.get("version").asLong());

        Map<String, Object> ticketRow = jdbcTemplate.queryForMap(
                "SELECT ticket_status, room_id, layout_version, pos_id FROM feedback_ticket WHERE ticket_no = ?",
                ticketNo);
        assertEquals("MANUAL_REVIEW", ticketRow.get("ticket_status"));
        assertEquals("B2-A302", ticketRow.get("room_id"));
        assertEquals(1L, ((Number) ticketRow.get("layout_version")).longValue());
        assertEquals("P-OLD-521", ticketRow.get("pos_id"));
        Map<String, Object> mapping = jdbcTemplate.queryForMap(
                "SELECT mapping_id, ticket_no, room_id, old_layout_version, old_pos_id, new_layout_version, " +
                        "new_pos_id, mapping_status, mapping_basis, reviewer_id, created_at, reviewed_at FROM " +
                        "ticket_layout_mapping WHERE ticket_no = ?", ticketNo);
        assertEquals("PENDING", mapping.get("mapping_status"));
        assertEquals(1L, ((Number) mapping.get("old_layout_version")).longValue());
        assertEquals("P-OLD-521", mapping.get("old_pos_id"));
        assertEquals(2L, ((Number) mapping.get("new_layout_version")).longValue());
        assertNull(mapping.get("new_pos_id"));
        assertNull(mapping.get("reviewer_id"));
        assertNull(mapping.get("reviewed_at"));

        JsonNode detail = assertSuccess(getJson(TICKETS + "/" + ticketNo, ADMIN_TOKEN, TRACE_1), TRACE_1);
        JsonNode detailTicket = detail.get("ticket");
        assertEquals("MANUAL_REVIEW", detailTicket.get("status").asText());
        assertEquals(1, detailTicket.get("layoutVersion").asInt());
        assertEquals("P-OLD-521", detailTicket.get("posId").asText());
        assertEquals("LAYOUT_MAPPING", detail.get("audit").get(0).get("action").asText());
        JsonNode located = assertSuccess(getJson(
                TICKETS + "?roomId=B2-A302&status=MANUAL_REVIEW", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, located.get("total").asInt());
        assertEquals("P-OLD-521", located.get("items").get(0).get("posId").asText());

        String ticketNo2 = "FB-20261216-0000000000000522";
        insertTicket(ticketNo2, "B2-A302", "P-OLD-522", 1, "FACILITY", "PENDING");
        JsonNode reliable = assertSuccess(postJson(
                TICKETS + "/" + ticketNo2 + "/layout-mapping", ADMIN_TOKEN, "tc4-map-reliable", TRACE_1,
                "{\"version\":1,\"newLayoutVersion\":2,\"newPosId\":\"P-NEW-522\","
                        + "\"reliable\":true,\"evidence\":\"人工核对新旧位置对应关系\"}"), TRACE_1);
        assertEquals("PENDING", reliable.get("status").asText());
        Map<String, Object> confirmed = jdbcTemplate.queryForMap(
                "SELECT mapping_id, ticket_no, room_id, old_layout_version, old_pos_id, new_layout_version, " +
                        "new_pos_id, mapping_status, mapping_basis, reviewer_id, created_at, reviewed_at FROM " +
                        "ticket_layout_mapping WHERE ticket_no = ?", ticketNo2);
        assertEquals("CONFIRMED", confirmed.get("mapping_status"));
        assertEquals("P-NEW-522", confirmed.get("new_pos_id"));
        assertEquals("gov-admin-001", confirmed.get("reviewer_id"));
        assertNotNull(confirmed.get("reviewed_at"));
        Map<String, Object> ticketRow2 = jdbcTemplate.queryForMap(
                "SELECT layout_version, pos_id FROM feedback_ticket WHERE ticket_no = ?", ticketNo2);
        assertEquals(1L, ((Number) ticketRow2.get("layout_version")).longValue());
        assertEquals("P-OLD-522", ticketRow2.get("pos_id"));
    }
}
