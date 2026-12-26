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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TcE005E008AcceptanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TC-E-005/008 处置留痕与公告错误人工移交验收用例")
class TcE005E008AcceptanceTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String SERVICE_A_TOKEN = "Bearer test-service-a-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440701";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655440702";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    TcE005E008AcceptanceTest(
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
        jdbcTemplate.update("DELETE FROM ticket_transfer");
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

    private void insertTicket(String ticketNo, String type, String status) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', 'B2-A302', 1, 'P-71', ?, ?, ?, ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo,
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

    private void accept(String ticketNo, long version) throws Exception {
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/accept", ADMIN_TOKEN,
                "accept-" + ticketNo, TRACE_1, "{\"version\":" + version + "}"), TRACE_1);
    }

    private void verifyWithRestriction(String ticketNo, long version) throws Exception {
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/verify", ADMIN_TOKEN,
                "verify-" + ticketNo, TRACE_1,
                "{\"version\":" + version + ",\"affectsUse\":true,\"conclusion\":\"确认公告错误\",\"evidence\":\"公告核实证据\"}"),
                TRACE_1);
    }

    @Test
    @DisplayName("TC-E-005 处置留痕：缺结论/关闭原因不可关闭，关闭后完整留痕且不解除座位限制")
    void closeRequiresConclusionAndLeavesCompleteTrace() throws Exception {
        String ticketNo = "FB-20261216-0000000000000711";
        insertTicket(ticketNo, "DAMAGED", "PENDING");
        accept(ticketNo, 1);
        String path = TICKETS + "/" + ticketNo + "/close";

        assertError(postJson(path, ADMIN_TOKEN, "tc5-no-conclusion", TRACE_1,
                "{\"version\":2,\"closeReason\":\"重复反馈\"}"), 400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "tc5-no-reason", TRACE_1,
                "{\"version\":2,\"conclusion\":\"已核实\"}"), 400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "tc5-blank-conclusion", TRACE_1,
                "{\"version\":2,\"conclusion\":\"  \",\"closeReason\":\"重复反馈\"}"), 400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "tc5-blank-reason", TRACE_1,
                "{\"version\":2,\"conclusion\":\"已核实\",\"closeReason\":\" \"}"), 400, 40001, TRACE_1);
        assertError(postJson(path, STUDENT_TOKEN, "tc5-student", TRACE_1,
                "{\"version\":2,\"conclusion\":\"已核实\",\"closeReason\":\"重复反馈\"}"), 403, 40301, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "tc5-stale", TRACE_1,
                "{\"version\":1,\"conclusion\":\"已核实\",\"closeReason\":\"重复反馈\"}"), 409, 40901, TRACE_1);
        assertEquals("PROCESSING", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketNo));
        assertEquals(1, count("ticket_audit_log"));

        JsonNode closed = assertSuccess(postJson(path, ADMIN_TOKEN, "tc5-close", TRACE_1,
                "{\"version\":2,\"conclusion\":\"已核实非座位问题\",\"closeReason\":\"重复反馈关闭\"}"), TRACE_1);
        assertEquals(ticketNo, closed.get("ticketNo").asText());
        assertEquals("CLOSED", closed.get("status").asText());
        assertEquals(3, closed.get("version").asLong());
        Map<String, Object> ticket = jdbcTemplate.queryForMap(
                "SELECT ticket_status, conclusion, close_reason, closed_at, handler_id, version "
                        + "FROM feedback_ticket WHERE ticket_no = ?", ticketNo);
        assertEquals("CLOSED", ticket.get("ticket_status"));
        assertEquals("已核实非座位问题", ticket.get("conclusion"));
        assertEquals("重复反馈关闭", ticket.get("close_reason"));
        assertNotNull(ticket.get("closed_at"));
        assertEquals("gov-admin-001", ticket.get("handler_id"));
        assertEquals(3L, ((Number) ticket.get("version")).longValue());

        JsonNode detail = assertSuccess(getJson(TICKETS + "/" + ticketNo, ADMIN_TOKEN, TRACE_1), TRACE_1);
        JsonNode audit = detail.get("audit");
        assertEquals(2, audit.size());
        JsonNode closeAudit = audit.get(1);
        assertEquals("CLOSE", closeAudit.get("action").asText());
        assertEquals("gov-admin-001", closeAudit.get("operatorId").asText());
        assertTrue(closeAudit.get("occurredAt").asText()
                .matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z$"));
        assertEquals("已核实非座位问题", closeAudit.get("conclusion").asText());
        assertError(postJson(path, ADMIN_TOKEN, "tc5-close-again", TRACE_1,
                "{\"version\":3,\"conclusion\":\"again\",\"closeReason\":\"again\"}"), 409, 40901, TRACE_1);

        String restrictedTicket = "FB-20261216-0000000000000712";
        insertTicket(restrictedTicket, "DAMAGED", "PENDING");
        accept(restrictedTicket, 1);
        verifyWithRestriction(restrictedTicket, 2);
        String conditionId = jdbcTemplate.queryForObject(
                "SELECT condition_id FROM seat_restriction_case WHERE ticket_no = ?", String.class, restrictedTicket);
        assertEquals(1, count("seat_restriction"));
        assertEquals(1, count("outbox_event"));
        int auditBeforeClose = count("ticket_audit_log");
        assertError(postJson(TICKETS + "/" + restrictedTicket + "/close", ADMIN_TOKEN, "tc5-close-restricted",
                TRACE_1, "{\"version\":3,\"conclusion\":\"关闭未修复\",\"closeReason\":\"关闭但保留限制\"}"),
                409, 40901, TRACE_1);
        assertEquals("PROCESSING", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, restrictedTicket));
        assertEquals(3L, jdbcTemplate.queryForObject(
                "SELECT version FROM feedback_ticket WHERE ticket_no = ?", Long.class, restrictedTicket).longValue());
        assertEquals(true, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction", Boolean.class));
        assertEquals(1, ((Number) jdbcTemplate.queryForObject(
                "SELECT active_case_count FROM seat_restriction", Integer.class)).intValue());
        assertEquals(true, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction_case", Boolean.class));
        assertEquals(1, count("outbox_event"));
        assertEquals(auditBeforeClose, count("ticket_audit_log"));

        assertSuccess(postJson(TICKETS + "/" + restrictedTicket + "/repair", ADMIN_TOKEN, "tc5-repair-restricted",
                TRACE_1, "{\"version\":3,\"conditionId\":\"" + conditionId
                        + "\",\"evidence\":\"维修完成照片\",\"conclusion\":\"已修复确认\"}"), TRACE_1);
        assertEquals("REPAIRED", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, restrictedTicket));
        assertEquals(false, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction", Boolean.class));
        assertEquals(0, ((Number) jdbcTemplate.queryForObject(
                "SELECT active_case_count FROM seat_restriction", Integer.class)).intValue());
        assertEquals(false, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction_case", Boolean.class));
        assertEquals(2, count("outbox_event"));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());

        JsonNode closeAfterRepair = assertSuccess(postJson(TICKETS + "/" + restrictedTicket + "/close",
                ADMIN_TOKEN, "tc5-close-restricted-after-repair", TRACE_1,
                "{\"version\":4,\"conclusion\":\"修复后关闭\",\"closeReason\":\"处理完成\"}"), TRACE_1);
        assertEquals("CLOSED", closeAfterRepair.get("status").asText());
        assertEquals(false, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction", Boolean.class));
        assertEquals(2, count("outbox_event"));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());
    }

    @Test
    @DisplayName("TC-E-008 公告错误移交闭环：原工单记录、A 签收回执、新版本关联与重复移交复用")
    void announcementErrorHandoverClosesLoopOnOriginalTicket() throws Exception {
        String ticketNo = "FB-20261216-0000000000000721";
        insertTicket(ticketNo, "STATE_MISMATCH", "PENDING");
        accept(ticketNo, 1);
        verifyWithRestriction(ticketNo, 2);
        assertEquals(1, count("seat_restriction"));
        assertEquals(1, count("outbox_event"));

        String handoverPath = TICKETS + "/" + ticketNo + "/handover";
        String handoverBody = "{\"version\":3,\"noticeVersion\":\"NTC-20261216-000001\","
                + "\"date\":\"2026-12-16\",\"slot\":\"S3\",\"evidence\":\"公告错误核实依据\"}";
        JsonNode firstHandover = assertSuccess(postJson(handoverPath, ADMIN_TOKEN, "tc8-handover-1",
                TRACE_1, handoverBody), TRACE_1);
        assertEquals(ticketNo, firstHandover.get("ticketNo").asText());
        assertEquals("PROCESSING", firstHandover.get("status").asText());
        assertEquals(3, firstHandover.get("version").asLong());

        Map<String, Object> transfer = jdbcTemplate.queryForMap(
                "SELECT transfer_id, ticket_no, room_id, target_date, slot, notice_version, transfer_reason, " +
                        "sender_id, receiver_id, transfer_status, transferred_at, received_at, result, " +
                        "new_notice_version, completed_at, version, expected_ticket_version FROM ticket_transfer " +
                        "WHERE ticket_no = ?", ticketNo);
        assertEquals(ticketNo, transfer.get("ticket_no"));
        assertEquals("B2-A302", transfer.get("room_id"));
        assertEquals("2026-12-16", jdbcTemplate.queryForObject(
                "SELECT CAST(target_date AS VARCHAR) FROM ticket_transfer WHERE ticket_no = ?",
                String.class, ticketNo));
        assertEquals("S3", transfer.get("slot"));
        assertEquals("NTC-20261216-000001", transfer.get("notice_version"));
        assertEquals("公告错误核实依据", transfer.get("transfer_reason"));
        assertEquals("gov-admin-001", transfer.get("sender_id"));
        assertEquals("PENDING", transfer.get("transfer_status"));
        assertEquals(3L, ((Number) transfer.get("expected_ticket_version")).longValue());

        String repeatedBody = "{\"version\":3,\"noticeVersion\":\"NTC-20261216-000009\","
                + "\"date\":\"2026-12-17\",\"slot\":\"S4\",\"evidence\":\"补充公告核实依据\"}";
        assertSuccess(postJson(handoverPath, ADMIN_TOKEN, "tc8-handover-2", TRACE_1, repeatedBody), TRACE_1);
        assertEquals(1, count("ticket_transfer"));
        Map<String, Object> updatedTransfer = jdbcTemplate.queryForMap(
                "SELECT notice_version, slot, transfer_reason, version FROM ticket_transfer WHERE ticket_no = ?",
                ticketNo);
        assertEquals("NTC-20261216-000009", updatedTransfer.get("notice_version"));
        assertEquals("S4", updatedTransfer.get("slot"));
        assertEquals("补充公告核实依据", updatedTransfer.get("transfer_reason"));
        assertEquals(2L, ((Number) updatedTransfer.get("version")).longValue());

        String receiptPath = TICKETS + "/" + ticketNo + "/handover-receipt";
        String receiptBody = "{\"version\":3,\"receiverId\":\"a-admin-01\","
                + "\"receivedAt\":\"2026-12-16T11:00:00Z\",\"conclusion\":\"公告已更正\","
                + "\"newNoticeVersion\":\"NTC-20261216-000002\"}";
        assertError(postJson(receiptPath, ADMIN_TOKEN, "tc8-receipt-admin", TRACE_1, receiptBody),
                403, 40301, TRACE_1);
        JsonNode receipt = assertSuccess(postJson(receiptPath, SERVICE_A_TOKEN, "tc8-receipt", TRACE_1,
                receiptBody), TRACE_1);
        assertEquals(ticketNo, receipt.get("ticketNo").asText());
        assertEquals("PROCESSING", receipt.get("status").asText());
        assertEquals(3, receipt.get("version").asLong());
        Map<String, Object> completed = jdbcTemplate.queryForMap(
                "SELECT transfer_status, receiver_id, received_at, result, new_notice_version, completed_at "
                        + "FROM ticket_transfer WHERE ticket_no = ?", ticketNo);
        assertEquals("COMPLETED", completed.get("transfer_status"));
        assertEquals("a-admin-01", completed.get("receiver_id"));
        assertNotNull(completed.get("received_at"));
        assertEquals("公告已更正", completed.get("result"));
        assertEquals("NTC-20261216-000002", completed.get("new_notice_version"));
        assertNotNull(completed.get("completed_at"));

        JsonNode detail = assertSuccess(getJson(TICKETS + "/" + ticketNo, ADMIN_TOKEN, TRACE_1), TRACE_1);
        List<String> actions = new ArrayList<>();
        for (JsonNode audit : detail.get("audit")) {
            actions.add(audit.get("action").asText());
        }
        assertEquals(List.of("ACCEPT", "VERIFY", "HANDOVER", "HANDOVER", "HANDOVER_RECEIPT"), actions);
        JsonNode receiptAudit = detail.get("audit").get(4);
        assertEquals("a-admin-01", receiptAudit.get("operatorId").asText());
        assertEquals("公告已更正", receiptAudit.get("conclusion").asText());

        assertEquals(true, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction", Boolean.class));
        assertEquals(1, ((Number) jdbcTemplate.queryForObject(
                "SELECT active_case_count FROM seat_restriction", Integer.class)).intValue());
        assertEquals(1, count("outbox_event"));
        assertError(postJson(handoverPath, ADMIN_TOKEN, "tc8-handover-after", TRACE_1, handoverBody),
                409, 40901, TRACE_1);

        String ticket2 = "FB-20261216-0000000000000722";
        insertTicket(ticket2, "STATE_MISMATCH", "PENDING");
        accept(ticket2, 1);
        verifyWithRestriction(ticket2, 2);
        assertSuccess(postJson(TICKETS + "/" + ticket2 + "/handover", ADMIN_TOKEN, "tc8-handover-null",
                TRACE_1, "{\"version\":3,\"noticeVersion\":\"NTC-20261216-000011\","
                        + "\"date\":\"2026-12-16\",\"slot\":\"S1\",\"evidence\":\"核实依据\"}"), TRACE_1);
        assertSuccess(postJson(TICKETS + "/" + ticket2 + "/handover-receipt", SERVICE_A_TOKEN, "tc8-receipt-null",
                TRACE_1, "{\"version\":3,\"receiverId\":\"a-admin-02\","
                        + "\"receivedAt\":\"2026-12-16T11:30:00+08:00\",\"conclusion\":\"仅记录核查结论\","
                        + "\"newNoticeVersion\":null}"), TRACE_1);
        Map<String, Object> completed2 = jdbcTemplate.queryForMap(
                "SELECT transfer_status, new_notice_version FROM ticket_transfer WHERE ticket_no = ?", ticket2);
        assertEquals("COMPLETED", completed2.get("transfer_status"));
        assertNull(completed2.get("new_notice_version"));
    }

    @Test
    @DisplayName("TC-E-008 版本冲突：移交后工单版本变化时 A 回执 409 且不覆盖移交记录")
    void receiptVersionConflictDoesNotOverwrite() throws Exception {
        String ticketNo = "FB-20261216-0000000000000731";
        insertTicket(ticketNo, "STATE_MISMATCH", "PENDING");
        accept(ticketNo, 1);
        String handoverBody = "{\"version\":2,\"noticeVersion\":\"NTC-20261216-000021\","
                + "\"date\":\"2026-12-16\",\"slot\":\"S2\",\"evidence\":\"公告错误核实依据\"}";
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/handover", ADMIN_TOKEN, "tc8v-handover",
                TRACE_1, handoverBody), TRACE_1);
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/close", ADMIN_TOKEN, "tc8v-close",
                TRACE_1, "{\"version\":2,\"conclusion\":\"人工对账前关闭\",\"closeReason\":\"版本漂移\"}"), TRACE_1);

        String receiptBody = "{\"version\":2,\"receiverId\":\"a-admin-03\","
                + "\"receivedAt\":\"2026-12-16T12:00:00Z\",\"conclusion\":\"公告已更正\","
                + "\"newNoticeVersion\":\"NTC-20261216-000022\"}";
        assertError(postJson(TICKETS + "/" + ticketNo + "/handover-receipt", SERVICE_A_TOKEN,
                "tc8v-receipt", TRACE_1, receiptBody), 409, 40901, TRACE_1);
        Map<String, Object> transfer = jdbcTemplate.queryForMap(
                "SELECT transfer_status, receiver_id, result, new_notice_version FROM ticket_transfer WHERE " +
                        "ticket_no = ?",
                ticketNo);
        assertEquals("PENDING", transfer.get("transfer_status"));
        assertNull(transfer.get("receiver_id"));
        assertNull(transfer.get("result"));
        assertNull(transfer.get("new_notice_version"));
    }
}
