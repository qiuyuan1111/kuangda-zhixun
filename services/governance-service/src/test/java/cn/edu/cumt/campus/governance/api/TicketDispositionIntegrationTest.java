package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.domain.port.TicketWorkflowRepository;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TicketDispositionIntegrationTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TicketDispositionIntegrationTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String SERVICE_A_TOKEN = "Bearer test-service-a-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String RESOURCE_ADMIN_TOKEN = "Bearer test-admin-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440601";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655440602";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final TicketWorkflowRepository ticketWorkflowRepository;

    @Autowired
    TicketDispositionIntegrationTest(
            MockMvc mockMvc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            TicketWorkflowRepository ticketWorkflowRepository
    ) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ticketWorkflowRepository = ticketWorkflowRepository;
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

    private void insertTicket(String ticketNo, String status) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', 'B2-A302', 1, 'P-61', 'DAMAGED', ?, ?, ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo,
                "描述-" + ticketNo,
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
                "{\"version\":" + version + ",\"affectsUse\":true,\"conclusion\":\"确认损坏\",\"evidence\":\"核实证据\"}"),
                TRACE_1);
    }

    @Test
    @DisplayName("close：强制结论/关闭原因与版本，写入处置留痕且不绕过座位限制解除条件")
    void closeRecordsDispositionAndDoesNotReleaseRestriction() throws Exception {
        String ticketNo = "FB-20261216-0000000000000611";
        insertTicket(ticketNo, "PENDING");
        String path = TICKETS + "/" + ticketNo + "/close";

        assertError(postJson(path, null, "c-noauth", TRACE_1,
                "{\"version\":1,\"conclusion\":\"c\",\"closeReason\":\"r\"}"), 401, 40101, TRACE_1);
        assertError(postJson(path, STUDENT_TOKEN, "c-stu", TRACE_1,
                "{\"version\":1,\"conclusion\":\"c\",\"closeReason\":\"r\"}"), 403, 40301, TRACE_1);
        assertError(postJson(path, RESOURCE_ADMIN_TOKEN, "c-ra", TRACE_1,
                "{\"version\":1,\"conclusion\":\"c\",\"closeReason\":\"r\"}"), 403, 40301, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "c-missing-conclusion", TRACE_1,
                "{\"version\":1,\"closeReason\":\"r\"}"), 400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "c-missing-reason", TRACE_1,
                "{\"version\":1,\"conclusion\":\"c\"}"), 400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "c-blank", TRACE_1,
                "{\"version\":1,\"conclusion\":\" \",\"closeReason\":\"r\"}"), 400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "c-unknown", TRACE_1,
                "{\"version\":1,\"conclusion\":\"c\",\"closeReason\":\"r\",\"x\":1}"), 400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "c-stale", TRACE_1,
                "{\"version\":9,\"conclusion\":\"c\",\"closeReason\":\"r\"}"), 409, 40901, TRACE_1);
        assertError(postJson(TICKETS + "/FB-MISSING/close", ADMIN_TOKEN, "c-missing", TRACE_1,
                "{\"version\":1,\"conclusion\":\"c\",\"closeReason\":\"r\"}"), 404, 40401, TRACE_1);

        accept(ticketNo, 1);
        String body = "{\"version\":2,\"conclusion\":\"已核实非座位问题\",\"closeReason\":\"重复反馈关闭\"}";
        JsonNode closed = assertSuccess(postJson(path, ADMIN_TOKEN, "c-close", TRACE_1, body), TRACE_1);
        assertEquals(3, closed.size());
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
        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT action, operator_id, before_status, after_status, conclusion "
                        + "FROM ticket_audit_log WHERE ticket_no = ? AND action = 'CLOSE'", ticketNo);
        assertEquals("CLOSE", audit.get("action"));
        assertEquals("gov-admin-001", audit.get("operator_id"));
        assertEquals("PROCESSING", audit.get("before_status"));
        assertEquals("CLOSED", audit.get("after_status"));
        assertEquals("已核实非座位问题", audit.get("conclusion"));
        assertEquals(2, count("idempotency_record"));

        JsonNode replay = assertSuccess(postJson(path, ADMIN_TOKEN, "c-close", TRACE_2, body), TRACE_2);
        assertEquals(closed.get("version"), replay.get("version"));
        assertEquals(2, count("ticket_audit_log"));
        assertError(postJson(path, ADMIN_TOKEN, "c-close", TRACE_2,
                body.replace("重复反馈关闭", "变更原因")), 409, 40901, TRACE_2);
        assertError(postJson(path, ADMIN_TOKEN, "c-close-again", TRACE_2,
                "{\"version\":3,\"conclusion\":\"再次关闭\",\"closeReason\":\"再次关闭\"}"), 409, 40901, TRACE_2);

        String restrictedTicket = "FB-20261216-0000000000000612";
        insertTicket(restrictedTicket, "PENDING");
        accept(restrictedTicket, 1);
        verifyWithRestriction(restrictedTicket, 2);
        String conditionId = jdbcTemplate.queryForObject(
                "SELECT condition_id FROM seat_restriction_case WHERE ticket_no = ?", String.class, restrictedTicket);
        assertEquals(1, count("seat_restriction"));
        assertEquals(1, count("outbox_event"));
        int auditBeforeRestrictedClose = count("ticket_audit_log");
        assertError(postJson(TICKETS + "/" + restrictedTicket + "/close", ADMIN_TOKEN, "c-restricted", TRACE_1,
                "{\"version\":3,\"conclusion\":\"关闭但未修复\",\"closeReason\":\"暂不处理\"}"), 409, 40901, TRACE_1);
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
        assertEquals(auditBeforeRestrictedClose, count("ticket_audit_log"));

        assertSuccess(postJson(TICKETS + "/" + restrictedTicket + "/repair", ADMIN_TOKEN, "repair-restricted", TRACE_1,
                "{\"version\":3,\"conditionId\":\"" + conditionId
                        + "\",\"evidence\":\"修复证据\",\"conclusion\":\"修复完成\"}"), TRACE_1);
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

        JsonNode closeAfterRepair = assertSuccess(postJson(TICKETS + "/" + restrictedTicket + "/close", ADMIN_TOKEN,
                "c-restricted-after-repair", TRACE_1,
                "{\"version\":4,\"conclusion\":\"修复后关闭\",\"closeReason\":\"处理完成\"}"), TRACE_1);
        assertEquals("CLOSED", closeAfterRepair.get("status").asText());
        assertEquals(false, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction", Boolean.class));
        assertEquals(2, count("outbox_event"));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());
    }

    @Test
    @DisplayName("handover：登记原工单唯一移交记录，重复移交复用同一记录")
    void handoverRecordsTransferAndReusesOriginalTicket() throws Exception {
        String ticketNo = "FB-20261216-0000000000000621";
        insertTicket(ticketNo, "PENDING");
        String path = TICKETS + "/" + ticketNo + "/handover";
        String body = "{\"version\":2,\"noticeVersion\":\"NTC-20261216-000001\","
                + "\"date\":\"2026-12-16\",\"slot\":\"S3\",\"evidence\":\"公告错误核实依据\"}";
        String bodyPending = body.replace("\"version\":2", "\"version\":1");

        assertError(postJson(path, ADMIN_TOKEN, "h-pending", TRACE_1, bodyPending), 409, 40901, TRACE_1);
        assertError(postJson(path, STUDENT_TOKEN, "h-stu", TRACE_1, body), 403, 40301, TRACE_1);
        accept(ticketNo, 1);

        assertError(postJson(path, ADMIN_TOKEN, "h-missing", TRACE_1,
                "{\"version\":2,\"date\":\"2026-12-16\",\"slot\":\"S3\",\"evidence\":\"e\"}"),
                400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "h-bad-date", TRACE_1,
                "{\"version\":2,\"noticeVersion\":\"NTC-1\",\"date\":\"2026/12/16\",\"slot\":\"S3\"," +
                        "\"evidence\":\"e\"}"),
                400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "h-long-notice", TRACE_1,
                "{\"version\":2,\"noticeVersion\":\"" + "N".repeat(37)
                        + "\",\"date\":\"2026-12-16\",\"slot\":\"S3\",\"evidence\":\"e\"}"),
                400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "h-stale", TRACE_1, bodyPending), 409, 40901, TRACE_1);

        JsonNode first = assertSuccess(postJson(path, ADMIN_TOKEN, "h-1", TRACE_1, body), TRACE_1);
        assertEquals(ticketNo, first.get("ticketNo").asText());
        assertEquals("PROCESSING", first.get("status").asText());
        assertEquals(2, first.get("version").asLong());
        Map<String, Object> transfer = jdbcTemplate.queryForMap("SELECT transfer_id, ticket_no, room_id, " +
                "target_date, slot, notice_version, transfer_reason, sender_id, receiver_id, transfer_status, " +
                "transferred_at, received_at, result, new_notice_version, completed_at, version, " +
                "expected_ticket_version FROM ticket_transfer WHERE ticket_no = ?", ticketNo);
        assertEquals("B2-A302", transfer.get("room_id"));
        assertEquals("2026-12-16", jdbcTemplate.queryForObject(
                "SELECT CAST(target_date AS VARCHAR) FROM ticket_transfer WHERE ticket_no = ?",
                String.class, ticketNo));
        assertEquals("S3", transfer.get("slot"));
        assertEquals("NTC-20261216-000001", transfer.get("notice_version"));
        assertEquals("公告错误核实依据", transfer.get("transfer_reason"));
        assertEquals("gov-admin-001", transfer.get("sender_id"));
        assertNull(transfer.get("receiver_id"));
        assertEquals("PENDING", transfer.get("transfer_status"));
        assertNull(transfer.get("received_at"));
        assertNull(transfer.get("result"));
        assertEquals(2L, ((Number) transfer.get("expected_ticket_version")).longValue());
        assertEquals(2L, ((Number) jdbcTemplate.queryForObject(
                "SELECT version FROM feedback_ticket WHERE ticket_no = ?", Long.class, ticketNo)).longValue());
        assertEquals(2, count("ticket_audit_log"));

        assertSuccess(postJson(path, ADMIN_TOKEN, "h-1", TRACE_2, body), TRACE_2);
        assertEquals(1, count("ticket_transfer"));

        String body2 = "{\"version\":2,\"noticeVersion\":\"NTC-20261216-000009\","
                + "\"date\":\"2026-12-17\",\"slot\":\"S4\",\"evidence\":\"补充核实依据\"}";
        JsonNode repeated = assertSuccess(postJson(path, ADMIN_TOKEN, "h-2", TRACE_1, body2), TRACE_1);
        assertEquals("PROCESSING", repeated.get("status").asText());
        assertEquals(1, count("ticket_transfer"));
        Map<String, Object> updated = jdbcTemplate.queryForMap("SELECT transfer_id, ticket_no, room_id, target_date," +
                " slot, notice_version, transfer_reason, sender_id, receiver_id, transfer_status, transferred_at, " +
                "received_at, result, new_notice_version, completed_at, version, expected_ticket_version FROM " +
                "ticket_transfer WHERE ticket_no = ?", ticketNo);
        assertEquals("2026-12-17", jdbcTemplate.queryForObject(
                "SELECT CAST(target_date AS VARCHAR) FROM ticket_transfer WHERE ticket_no = ?",
                String.class, ticketNo));
        assertEquals("S4", updated.get("slot"));
        assertEquals("NTC-20261216-000009", updated.get("notice_version"));
        assertEquals("补充核实依据", updated.get("transfer_reason"));
        assertEquals(2L, ((Number) updated.get("version")).longValue());
        assertEquals(3, count("ticket_audit_log"));
        assertError(postJson(path, ADMIN_TOKEN, "h-1", TRACE_2,
                body2), 409, 40901, TRACE_2);
    }

    @Test
    @DisplayName("handover-receipt：仅 SERVICE_A 回执，校验版本并登记接收人、时间、结论与新公告版本")
    void handoverReceiptCompletesTransferWithVersionCheck() throws Exception {
        String ticketNo = "FB-20261216-0000000000000631";
        insertTicket(ticketNo, "PENDING");
        accept(ticketNo, 1);
        String handoverBody = "{\"version\":2,\"noticeVersion\":\"NTC-20261216-000001\","
                + "\"date\":\"2026-12-16\",\"slot\":\"S3\",\"evidence\":\"公告错误核实依据\"}";
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/handover", ADMIN_TOKEN,
                "hr-handover", TRACE_1, handoverBody), TRACE_1);
        String path = TICKETS + "/" + ticketNo + "/handover-receipt";
        String body = "{\"version\":2,\"receiverId\":\"a-admin-01\","
                + "\"receivedAt\":\"2026-12-16T11:00:00Z\",\"conclusion\":\"公告已更正\","
                + "\"newNoticeVersion\":\"NTC-20261216-000002\"}";

        assertError(postJson(path, null, "hr-noauth", TRACE_1, body), 401, 40101, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "hr-admin", TRACE_1, body), 403, 40301, TRACE_1);
        assertError(postJson(path, STUDENT_TOKEN, "hr-stu", TRACE_1, body), 403, 40301, TRACE_1);
        assertError(postJson(path, SERVICE_A_TOKEN, "hr-missing", TRACE_1,
                "{\"version\":2,\"receivedAt\":\"2026-12-16T11:00:00Z\",\"conclusion\":\"c\"," +
                        "\"newNoticeVersion\":null}"),
                400, 40001, TRACE_1);
        assertError(postJson(path, SERVICE_A_TOKEN, "hr-bad-time", TRACE_1,
                "{\"version\":2,\"receiverId\":\"a-admin-01\",\"receivedAt\":\"not-time\","
                        + "\"conclusion\":\"c\",\"newNoticeVersion\":null}"), 400, 40001, TRACE_1);
        assertError(postJson(path, SERVICE_A_TOKEN, "hr-long-version", TRACE_1,
                "{\"version\":2,\"receiverId\":\"a-admin-01\",\"receivedAt\":\"2026-12-16T11:00:00Z\","
                        + "\"conclusion\":\"c\",\"newNoticeVersion\":\"" + "N".repeat(37) + "\"}"),
                400, 40001, TRACE_1);
        assertError(postJson(path, SERVICE_A_TOKEN, "hr-stale", TRACE_1,
                body.replace("\"version\":2", "\"version\":1")), 409, 40901, TRACE_1);
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT transfer_status FROM ticket_transfer WHERE ticket_no = ?", String.class, ticketNo));
        assertError(postJson(TICKETS + "/FB-MISSING/handover-receipt", SERVICE_A_TOKEN, "hr-missing-ticket",
                TRACE_1, body), 404, 40401, TRACE_1);

        JsonNode receipt = assertSuccess(postJson(path, SERVICE_A_TOKEN, "hr-1", TRACE_1, body), TRACE_1);
        assertEquals(ticketNo, receipt.get("ticketNo").asText());
        assertEquals("PROCESSING", receipt.get("status").asText());
        assertEquals(2, receipt.get("version").asLong());
        Map<String, Object> transfer = jdbcTemplate.queryForMap(
                "SELECT transfer_id, ticket_no, room_id, target_date, slot, notice_version, transfer_reason, " +
                        "sender_id, receiver_id, transfer_status, transferred_at, received_at, result, " +
                        "new_notice_version, completed_at, version, expected_ticket_version FROM ticket_transfer " +
                        "WHERE ticket_no = ?", ticketNo);
        assertEquals("COMPLETED", transfer.get("transfer_status"));
        assertEquals("a-admin-01", transfer.get("receiver_id"));
        assertNotNull(transfer.get("received_at"));
        assertEquals("公告已更正", transfer.get("result"));
        assertEquals("NTC-20261216-000002", transfer.get("new_notice_version"));
        assertNotNull(transfer.get("completed_at"));
        assertEquals(2L, ((Number) transfer.get("version")).longValue());
        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT operator_id, before_status, after_status, conclusion FROM ticket_audit_log "
                        + "WHERE ticket_no = ? AND action = 'HANDOVER_RECEIPT'", ticketNo);
        assertEquals("a-admin-01", audit.get("operator_id"));
        assertEquals("PROCESSING", audit.get("before_status"));
        assertEquals("PROCESSING", audit.get("after_status"));
        assertEquals("公告已更正", audit.get("conclusion"));
        assertEquals("PROCESSING", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketNo));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT version FROM feedback_ticket WHERE ticket_no = ?", Long.class, ticketNo).longValue());

        JsonNode replay = assertSuccess(postJson(path, SERVICE_A_TOKEN, "hr-1", TRACE_2, body), TRACE_2);
        assertEquals(receipt.get("status"), replay.get("status"));
        assertError(postJson(path, SERVICE_A_TOKEN, "hr-1", TRACE_2,
                body.replace("NTC-20261216-000002", "NTC-20261216-000003")), 409, 40901, TRACE_2);
        assertError(postJson(path, SERVICE_A_TOKEN, "hr-again", TRACE_1,
                body.replace("NTC-20261216-000002", "NTC-20261216-000003")), 409, 40901, TRACE_1);

        assertError(postJson(TICKETS + "/" + ticketNo + "/handover", ADMIN_TOKEN, "handover-after-completed",
                TRACE_1, handoverBody), 409, 40901, TRACE_1);

        String ticket2 = "FB-20261216-0000000000000632";
        insertTicket(ticket2, "PENDING");
        accept(ticket2, 1);
        assertSuccess(postJson(TICKETS + "/" + ticket2 + "/handover", ADMIN_TOKEN,
                "hr2-handover", TRACE_1,
                "{\"version\":2,\"noticeVersion\":\"NTC-20261216-000011\","
                        + "\"date\":\"2026-12-16\",\"slot\":\"S1\",\"evidence\":\"核实依据\"}"), TRACE_1);
        assertSuccess(postJson(TICKETS + "/" + ticket2 + "/handover-receipt", SERVICE_A_TOKEN, "hr2-1", TRACE_1,
                "{\"version\":2,\"receiverId\":\"a-admin-02\","
                        + "\"receivedAt\":\"2026-12-16T11:30:00+08:00\",\"conclusion\":\"仅登记核查结论\","
                        + "\"newNoticeVersion\":null}"), TRACE_1);
        Map<String, Object> transfer2 = jdbcTemplate.queryForMap(
                "SELECT transfer_status, new_notice_version FROM ticket_transfer WHERE ticket_no = ?", ticket2);
        assertEquals("COMPLETED", transfer2.get("transfer_status"));
        assertNull(transfer2.get("new_notice_version"));
    }

    @Test
    @DisplayName("handover-receipt：移交记录版本与工单期望版本原子校验，陈旧版本不写入")
    void handoverReceiptRejectsStaleTransferVersionAtomically() throws Exception {
        String ticketNo = "FB-20261216-0000000000000641";
        insertTicket(ticketNo, "PENDING");
        accept(ticketNo, 1);
        String handoverBody1 = "{\"version\":2,\"noticeVersion\":\"NTC-20261216-000001\","
                + "\"date\":\"2026-12-16\",\"slot\":\"S3\",\"evidence\":\"依据1\"}";
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/handover", ADMIN_TOKEN,
                "hrv-h1", TRACE_1, handoverBody1), TRACE_1);
        String handoverBody2 = "{\"version\":2,\"noticeVersion\":\"NTC-20261216-000009\","
                + "\"date\":\"2026-12-17\",\"slot\":\"S4\",\"evidence\":\"依据2\"}";
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/handover", ADMIN_TOKEN,
                "hrv-h2", TRACE_1, handoverBody2), TRACE_1);
        Map<String, Object> transfer = jdbcTemplate.queryForMap(
                "SELECT transfer_id, version FROM ticket_transfer WHERE ticket_no = ?", ticketNo);
        long transferId = ((Number) transfer.get("transfer_id")).longValue();
        long currentVersion = ((Number) transfer.get("version")).longValue();
        assertEquals(2L, currentVersion);
        Instant receivedAt = Instant.parse("2026-12-16T11:00:00Z");
        Instant completedAt = Instant.parse("2026-12-16T11:05:00Z");

        assertFalse(ticketWorkflowRepository.completeTransfer(
                transferId, "a-admin-01", receivedAt, "公告已更正", "NTC-20261216-000010",
                completedAt, 1L, 2L));
        assertFalse(ticketWorkflowRepository.completeTransfer(
                transferId, "a-admin-01", receivedAt, "公告已更正", "NTC-20261216-000010",
                completedAt, currentVersion, 1L));
        Map<String, Object> afterStale = jdbcTemplate.queryForMap(
                "SELECT transfer_status, receiver_id, version FROM ticket_transfer WHERE ticket_no = ?", ticketNo);
        assertEquals("PENDING", afterStale.get("transfer_status"));
        assertNull(afterStale.get("receiver_id"));
        assertEquals(currentVersion, ((Number) afterStale.get("version")).longValue());

        assertTrue(ticketWorkflowRepository.completeTransfer(
                transferId, "a-admin-01", receivedAt, "公告已更正", "NTC-20261216-000010",
                completedAt, currentVersion, 2L));
        assertEquals("COMPLETED", jdbcTemplate.queryForObject(
                "SELECT transfer_status FROM ticket_transfer WHERE ticket_no = ?", String.class, ticketNo));
    }
}
