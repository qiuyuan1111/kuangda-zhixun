package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.support.TestThreadPools;

import cn.edu.cumt.campus.governance.application.TicketWorkflowService;
import cn.edu.cumt.campus.governance.domain.VerifyTransitionResult;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
 * TicketWorkflowIntegrationTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TicketWorkflowIntegrationTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String RESOURCE_ADMIN_TOKEN = "Bearer test-admin-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440401";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655440402";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final TicketWorkflowService ticketWorkflowService;

    @Autowired
    TicketWorkflowIntegrationTest(
            MockMvc mockMvc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            TicketWorkflowService ticketWorkflowService
    ) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ticketWorkflowService = ticketWorkflowService;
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
            String status,
            Instant createdAt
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
                "描述-" + ticketNo,
                status,
                LocalDateTime.ofInstant(Instant.parse("2026-12-16T09:55:00Z"), ZoneOffset.UTC),
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                UUID.randomUUID().toString());
    }

    private void insertTicketWithoutObservation(
            String ticketNo,
            String roomId,
            String posId,
            long layoutVersion,
            String type,
            String status,
            Instant createdAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', ?, ?, ?, ?, ?, ?, NULL, NULL, ?, ?, 1, ?)
                        """,
                ticketNo,
                roomId,
                layoutVersion,
                posId,
                type,
                "描述-" + ticketNo,
                status,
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
                .andExpect(header().string("X-Trace-Id", traceId))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        JsonNode root = responseJson(result);
        assertEquals(4, root.size());
        assertEquals(0, root.get("code").asInt());
        assertEquals(traceId, root.get("traceId").asText());
        assertTrue(root.has("data"));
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

    private String accept(String ticketNo, long version, String traceId) throws Exception {
        JsonNode data = assertSuccess(postJson(
                TICKETS + "/" + ticketNo + "/accept",
                ADMIN_TOKEN, "accept-" + ticketNo, traceId,
                "{\"version\":" + version + "}"), traceId);
        assertEquals("PROCESSING", data.get("status").asText());
        return data.get("ticketNo").asText();
    }

    private String verify(String ticketNo, long version, boolean affectsUse, String traceId) throws Exception {
        String body = "{\"version\":" + version + ",\"affectsUse\":" + affectsUse
                + ",\"conclusion\":\"核实结论\",\"evidence\":\"核实证据\"}";
        JsonNode data = assertSuccess(postJson(
                TICKETS + "/" + ticketNo + "/verify",
                ADMIN_TOKEN, "verify-" + ticketNo + "-" + version, traceId, body), traceId);
        assertEquals(4, data.size());
        assertTrue(data.has("conditionId"));
        if (affectsUse) {
            assertTrue(data.get("conditionId").isTextual());
            assertFalse(data.get("conditionId").asText().isBlank());
        } else {
            assertTrue(data.get("conditionId").isNull());
        }
        return data.get("status").asText();
    }

    @Test
    @DisplayName("管理员鉴权：无令牌 401/40101，学生与资源管理员 403/40301，治理管理员可访问")
    void requiresGovernanceAdminRole() throws Exception {
        insertTicket("FB-20261216-0000000000000401", "B2-A302", "P-1", 1, "DAMAGED", "PENDING", T0);

        assertError(getJson(TICKETS, null, TRACE_1), 401, 40101, TRACE_1);
        assertError(getJson(TICKETS, STUDENT_TOKEN, TRACE_1), 403, 40301, TRACE_1);
        assertError(getJson(TICKETS, RESOURCE_ADMIN_TOKEN, TRACE_1), 403, 40301, TRACE_1);
        assertError(getJson(TICKETS + "/FB-20261216-0000000000000401", STUDENT_TOKEN, TRACE_1),
                403, 40301, TRACE_1);
        assertError(postJson(TICKETS + "/FB-20261216-0000000000000401/accept",
                STUDENT_TOKEN, "k-stu", TRACE_1, "{\"version\":1}"), 403, 40301, TRACE_1);

        JsonNode data = assertSuccess(getJson(TICKETS, ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, data.get("total").asInt());
    }

    @Test
    @DisplayName("accept：PENDING→PROCESSING，记录受理人/审计，幂等重放与冲突校验")
    void acceptTransitionsPendingToProcessingAndIsIdempotent() throws Exception {
        String ticketNo = "FB-20261216-0000000000000411";
        insertTicket(ticketNo, "B2-A302", "P-11", 1, "DAMAGED", "PENDING", T0);
        String path = TICKETS + "/" + ticketNo + "/accept";

        assertError(postJson(path, null, "k-no-auth", TRACE_1, "{\"version\":1}"), 401, 40101, TRACE_1);
        assertError(postJson(path, STUDENT_TOKEN, "k-student", TRACE_1, "{\"version\":1}"),
                403, 40301, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, null, TRACE_1, "{\"version\":1}"), 400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "k-bad-body", TRACE_1, "{\"version\":1,\"x\":1}"),
                400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "k-missing-version", TRACE_1, "{}"), 400, 40001, TRACE_1);
        assertError(postJson(TICKETS + "/FB-MISSING/accept", ADMIN_TOKEN, "k-missing", TRACE_1,
                "{\"version\":1}"), 404, 40401, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "k-wrong-version", TRACE_1, "{\"version\":9}"),
                409, 40901, TRACE_1);
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketNo));

        JsonNode first = assertSuccess(postJson(path, ADMIN_TOKEN, "k-accept", TRACE_1, "{\"version\":1}"), TRACE_1);
        assertEquals(3, first.size());
        assertEquals(ticketNo, first.get("ticketNo").asText());
        assertEquals("PROCESSING", first.get("status").asText());
        assertEquals(2, first.get("version").asLong());

        Map<String, Object> ticket = jdbcTemplate.queryForMap(
                "SELECT ticket_status, handler_id, version FROM feedback_ticket WHERE ticket_no = ?", ticketNo);
        assertEquals("PROCESSING", ticket.get("ticket_status"));
        assertEquals("gov-admin-001", ticket.get("handler_id"));
        assertEquals(2L, ((Number) ticket.get("version")).longValue());
        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT action, operator_id, before_status, after_status FROM ticket_audit_log WHERE ticket_no = ?",
                ticketNo);
        assertEquals("ACCEPT", audit.get("action"));
        assertEquals("gov-admin-001", audit.get("operator_id"));
        assertEquals("PENDING", audit.get("before_status"));
        assertEquals("PROCESSING", audit.get("after_status"));

        JsonNode replay = assertSuccess(postJson(path, ADMIN_TOKEN, "k-accept", TRACE_2, "{\"version\":1}"), TRACE_2);
        assertEquals(first.get("version"), replay.get("version"));
        assertEquals(1, count("ticket_audit_log"));
        assertEquals(1, count("idempotency_record"));

        assertError(postJson(path, ADMIN_TOKEN, "k-accept", TRACE_2, "{\"version\":2}"), 409, 40901, TRACE_2);
        assertError(postJson(path, ADMIN_TOKEN, "k-accept-again", TRACE_2, "{\"version\":2}"),
                409, 40901, TRACE_2);
        assertEquals(1, count("ticket_audit_log"));
    }

    @Test
    @DisplayName("verify：影响使用时创建故障项/聚合限制/快照水位/outbox，幂等且不影响使用时无限制")
    void verifyCreatesRestrictionOnlyWhenAffectsUse() throws Exception {
        String ticketNo = "FB-20261216-0000000000000421";
        insertTicket(ticketNo, "B2-A302", "P-21", 1, "DAMAGED", "PENDING", T0);
        accept(ticketNo, 1, TRACE_1);
        String path = TICKETS + "/" + ticketNo + "/verify";

        assertError(postJson(path, STUDENT_TOKEN, "k-v-stu", TRACE_1,
                "{\"version\":2,\"affectsUse\":true,\"conclusion\":\"c\",\"evidence\":\"e\"}"),
                403, 40301, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "k-v-missing", TRACE_1,
                "{\"version\":2,\"conclusion\":\"c\",\"evidence\":\"e\"}"), 400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "k-v-blank", TRACE_1,
                "{\"version\":2,\"affectsUse\":true,\"conclusion\":\"c\",\"evidence\":\" \"}"),
                400, 40001, TRACE_1);
        assertError(postJson(path, ADMIN_TOKEN, "k-v-stale", TRACE_1,
                "{\"version\":1,\"affectsUse\":true,\"conclusion\":\"c\",\"evidence\":\"e\"}"),
                409, 40901, TRACE_1);

        String body = "{\"version\":2,\"affectsUse\":true,\"conclusion\":\"确认损坏影响使用\","
                + "\"evidence\":\"现场证据-001\"}";
        JsonNode data = assertSuccess(postJson(path, ADMIN_TOKEN, "k-verify", TRACE_1, body), TRACE_1);
        assertEquals(4, data.size());
        assertEquals("PROCESSING", data.get("status").asText());
        assertEquals(3, data.get("version").asLong());
        assertTrue(data.get("conditionId").isTextual());
        assertFalse(data.get("conditionId").asText().isBlank());

        Map<String, Object> ticket = jdbcTemplate.queryForMap(
                "SELECT affects_use, conclusion, verified_at, version FROM feedback_ticket WHERE ticket_no = ?",
                ticketNo);
        assertEquals(true, ticket.get("affects_use"));
        assertEquals("确认损坏影响使用", ticket.get("conclusion"));
        assertNotNull(ticket.get("verified_at"));
        assertEquals(3L, ((Number) ticket.get("version")).longValue());
        assertEquals(1, count("ticket_evidence"));
        assertEquals("现场证据-001", jdbcTemplate.queryForObject(
                "SELECT description FROM ticket_evidence WHERE ticket_no = ?", String.class, ticketNo));

        Map<String, Object> restriction = jdbcTemplate.queryForMap("SELECT id, room_id, layout_version, pos_id, " +
                "restricted, active_case_count, reason, last_ticket_no, updated_at, version FROM seat_restriction");
        assertEquals("B2-A302", restriction.get("room_id"));
        assertEquals("P-21", restriction.get("pos_id"));
        assertEquals(true, restriction.get("restricted"));
        assertEquals(1, ((Number) restriction.get("active_case_count")).intValue());
        Map<String, Object> condition = jdbcTemplate.queryForMap("SELECT condition_id, ticket_no, room_id, " +
                "layout_version, pos_id, fault_type, reason, restricted, verifier_id, verified_at, " +
                "repair_confirmed_by, repaired_at, version FROM seat_restriction_case");
        assertEquals(ticketNo, condition.get("ticket_no"));
        assertEquals("DAMAGED", condition.get("fault_type"));
        assertEquals(true, condition.get("restricted"));
        assertEquals("gov-admin-001", condition.get("verifier_id"));
        assertEquals(condition.get("condition_id"), data.get("conditionId").asText());
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());

        assertEquals(1, count("outbox_event"));
        Map<String, Object> outbox = jdbcTemplate.queryForMap("SELECT event_id, event_type, aggregate_key, " +
                "aggregate_version, topic, payload, status, retry_count, next_retry_at, lease_until, lease_token, " +
                "last_error, created_at, published_at, trace_id FROM outbox_event");
        assertEquals("restriction.changed", outbox.get("event_type"));
        assertEquals("PENDING", outbox.get("status"));
        assertEquals("campus.restriction.changed.v1", outbox.get("topic"));
        assertEquals("B2-A302:1:P-21", outbox.get("aggregate_key"));
        JsonNode payload = objectMapper.readTree((String) outbox.get("payload"));
        assertEquals("restriction.changed", payload.get("eventType").asText());
        assertEquals("E", payload.get("sourceModule").asText());
        assertEquals(1, payload.get("payload").get("snapshotVersion").asInt());
        assertTrue(payload.get("payload").get("restricted").asBoolean());
        assertEquals(ticketNo, payload.get("payload").get("ticketNo").asText());
        assertTrue(payload.get("payload").has("verifiedAt"));
        assertFalse(payload.get("payload").has("repairedAt"));

        JsonNode replay = assertSuccess(postJson(path, ADMIN_TOKEN, "k-verify", TRACE_2, body), TRACE_2);
        assertEquals(data.get("version"), replay.get("version"));
        assertEquals(data.get("conditionId"), replay.get("conditionId"));
        assertEquals(1, count("ticket_evidence"));
        assertEquals(1, count("seat_restriction_case"));
        assertEquals(1, count("outbox_event"));
        assertError(postJson(path, ADMIN_TOKEN, "k-verify", TRACE_2,
                "{\"version\":2,\"affectsUse\":true,\"conclusion\":\"变更结论\",\"evidence\":\"现场证据-001\"}"),
                409, 40901, TRACE_2);
        assertEquals(1, count("ticket_evidence"));

        String ticketNo2 = "FB-20261216-0000000000000431";
        insertTicket(ticketNo2, "B2-A303", "P-31", 1, "FACILITY", "PENDING", T0);
        accept(ticketNo2, 1, TRACE_1);
        JsonNode noRestriction = assertSuccess(postJson(
                TICKETS + "/" + ticketNo2 + "/verify", ADMIN_TOKEN, "k-verify-false", TRACE_1,
                "{\"version\":2,\"affectsUse\":false,\"conclusion\":\"不影响使用\",\"evidence\":\"核实证据\"}"),
                TRACE_1);
        assertEquals("PROCESSING", noRestriction.get("status").asText());
        assertEquals(4, noRestriction.size());
        assertTrue(noRestriction.has("conditionId"));
        assertTrue(noRestriction.get("conditionId").isNull());
        assertEquals(false, jdbcTemplate.queryForObject(
                "SELECT affects_use FROM feedback_ticket WHERE ticket_no = ?", Boolean.class, ticketNo2));
        assertEquals(1, count("seat_restriction"));
        assertEquals(1, count("seat_restriction_case"));
        assertEquals(1, count("outbox_event"));
        assertEquals(2, count("ticket_evidence"));
    }

    @Test
    @DisplayName("verify：已核实工单不可重复核实，不重复创建故障项/计数/outbox")
    void verifyIsOneTimePerTicket() throws Exception {
        String ticketNo = "FB-20261216-0000000000000423";
        insertTicket(ticketNo, "B2-A302", "P-23", 1, "DAMAGED", "PENDING", T0);
        accept(ticketNo, 1, TRACE_1);
        verify(ticketNo, 2, true, TRACE_1);
        String path = TICKETS + "/" + ticketNo + "/verify";

        assertError(postJson(path, ADMIN_TOKEN, "k-verify-repeat", TRACE_2,
                "{\"version\":3,\"affectsUse\":true,\"conclusion\":\"重复核实\",\"evidence\":\"重复证据\"}"),
                409, 40901, TRACE_2);
        assertEquals(1, count("seat_restriction_case"));
        assertEquals(1, ((Number) jdbcTemplate.queryForObject(
                "SELECT active_case_count FROM seat_restriction", Integer.class)).intValue());
        assertEquals(1, count("outbox_event"));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());
        assertEquals(1, count("ticket_evidence"));
        assertEquals("PROCESSING", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketNo));
        assertEquals(3L, ((Number) jdbcTemplate.queryForObject(
                "SELECT version FROM feedback_ticket WHERE ticket_no = ?", Long.class, ticketNo)).longValue());

        String ticketNo2 = "FB-20261216-0000000000000424";
        insertTicket(ticketNo2, "B2-A304", "P-24", 1, "FACILITY", "PENDING", T0);
        accept(ticketNo2, 1, TRACE_1);
        verify(ticketNo2, 2, false, TRACE_1);
        assertError(postJson(TICKETS + "/" + ticketNo2 + "/verify", ADMIN_TOKEN, "k-verify-repeat-false",
                TRACE_2, "{\"version\":3,\"affectsUse\":true,\"conclusion\":\"重复核实\",\"evidence\":\"重复证据\"}"),
                409, 40901, TRACE_2);
        assertEquals(1, count("seat_restriction"));
        assertEquals(1, count("seat_restriction_case"));
        assertEquals(1, count("outbox_event"));
    }

    @Test
    @DisplayName("并发 verify：同座位不同工单聚合计数与快照水位严格递增")
    void concurrentVerifySameSeatAggregatesAtomically() throws Exception {
        String ticket1 = "FB-20261216-0000000000000425";
        String ticket2 = "FB-20261216-0000000000000426";
        insertTicket(ticket1, "B2-A302", "P-25", 1, "DAMAGED", "PENDING", T0);
        insertTicket(ticket2, "B2-A302", "P-25", 1, "FACILITY", "PENDING", T0.plusSeconds(1));
        accept(ticket1, 1, TRACE_1);
        accept(ticket2, 1, TRACE_1);

        ExecutorService pool = TestThreadPools.fixed("ticket-workflow", 2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<VerifyTransitionResult> task1 = () -> {
                ready.countDown();
                start.await();
                return ticketWorkflowService.verify(
                        ADMIN_TOKEN, "k-conc-1", ticket1, 2L, true, "结论1", "证据1", TRACE_1);
            };
            Callable<VerifyTransitionResult> task2 = () -> {
                ready.countDown();
                start.await();
                return ticketWorkflowService.verify(
                        ADMIN_TOKEN, "k-conc-2", ticket2, 2L, true, "结论2", "证据2", TRACE_1);
            };
            Future<VerifyTransitionResult> future1 = pool.submit(task1);
            Future<VerifyTransitionResult> future2 = pool.submit(task2);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            VerifyTransitionResult result1 = future1.get(15, TimeUnit.SECONDS);
            VerifyTransitionResult result2 = future2.get(15, TimeUnit.SECONDS);
            assertEquals(3L, result1.version());
            assertEquals(3L, result2.version());
            assertNotNull(result1.conditionId());
            assertNotNull(result2.conditionId());
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, count("seat_restriction"));
        assertEquals(2, ((Number) jdbcTemplate.queryForObject(
                "SELECT active_case_count FROM seat_restriction", Integer.class)).intValue());
        assertEquals(2L, ((Number) jdbcTemplate.queryForObject(
                "SELECT version FROM seat_restriction", Long.class)).longValue());
        assertEquals(2, count("seat_restriction_case"));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());
        assertEquals(2, count("outbox_event"));
        assertEquals(List.of(1L, 2L), jdbcTemplate.queryForList(
                "SELECT aggregate_version FROM outbox_event ORDER BY aggregate_version", Long.class));
    }

    @Test
    @DisplayName("repair：仅解除指定故障项，全部活动故障清零才解除限制并写 outbox")
    void repairReleasesRestrictionOnlyWhenAllActiveCasesCleared() throws Exception {
        String ticket1 = "FB-20261216-0000000000000441";
        String ticket2 = "FB-20261216-0000000000000442";
        insertTicket(ticket1, "B2-A302", "P-41", 1, "DAMAGED", "PENDING", T0);
        insertTicket(ticket2, "B2-A302", "P-41", 1, "STATE_MISMATCH", "PENDING", T0.plusSeconds(60));
        accept(ticket1, 1, TRACE_1);
        accept(ticket2, 1, TRACE_1);
        verify(ticket1, 2, true, TRACE_1);
        verify(ticket2, 2, true, TRACE_1);

        assertEquals(1, count("seat_restriction"));
        assertEquals(2, ((Number) jdbcTemplate.queryForObject(
                "SELECT active_case_count FROM seat_restriction", Integer.class)).intValue());
        assertEquals(true, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction", Boolean.class));
        assertEquals(2, count("seat_restriction_case"));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());
        assertEquals(2, count("outbox_event"));
        String condition1 = jdbcTemplate.queryForObject(
                "SELECT condition_id FROM seat_restriction_case WHERE ticket_no = ?", String.class, ticket1);
        String condition2 = jdbcTemplate.queryForObject(
                "SELECT condition_id FROM seat_restriction_case WHERE ticket_no = ?", String.class, ticket2);

        String path1 = TICKETS + "/" + ticket1 + "/repair";
        String body1 = "{\"version\":3,\"conditionId\":\"" + condition1
                + "\",\"evidence\":\"修复证据-1\",\"conclusion\":\"已修复1\"}";
        JsonNode repaired1 = assertSuccess(postJson(path1, ADMIN_TOKEN, "k-repair-1", TRACE_1, body1), TRACE_1);
        assertEquals("REPAIRED", repaired1.get("status").asText());
        assertEquals(4, repaired1.get("version").asLong());
        Map<String, Object> conditionRow1 = jdbcTemplate.queryForMap(
                "SELECT restricted, repair_confirmed_by, repaired_at FROM seat_restriction_case WHERE condition_id = ?",
                condition1);
        assertEquals(false, conditionRow1.get("restricted"));
        assertEquals("gov-admin-001", conditionRow1.get("repair_confirmed_by"));
        assertNotNull(conditionRow1.get("repaired_at"));
        Map<String, Object> restrictionAfterOne = jdbcTemplate.queryForMap("SELECT id, room_id, layout_version, " +
                "pos_id, restricted, active_case_count, reason, last_ticket_no, updated_at, version FROM " +
                "seat_restriction");
        assertEquals(true, restrictionAfterOne.get("restricted"));
        assertEquals(1, ((Number) restrictionAfterOne.get("active_case_count")).intValue());
        assertEquals(3L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());
        assertEquals(3, count("outbox_event"));
        JsonNode outboxAfterOne = objectMapper.readTree(jdbcTemplate.queryForObject(
                "SELECT payload FROM outbox_event ORDER BY created_at DESC, "
                        + "aggregate_version DESC LIMIT 1", String.class));
        assertTrue(outboxAfterOne.get("payload").get("restricted").asBoolean());
        assertTrue(outboxAfterOne.get("payload").has("verifiedAt"));

        JsonNode replay = assertSuccess(postJson(path1, ADMIN_TOKEN, "k-repair-1", TRACE_2, body1), TRACE_2);
        assertEquals(repaired1.get("version"), replay.get("version"));
        assertEquals(3, count("outbox_event"));
        assertEquals(3L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());
        assertError(postJson(path1, ADMIN_TOKEN, "k-repair-1", TRACE_2,
                body1.replace("已修复1", "改结论")), 409, 40901, TRACE_2);

        String path2 = TICKETS + "/" + ticket2 + "/repair";
        String body2 = "{\"version\":3,\"conditionId\":\"" + condition2
                + "\",\"evidence\":\"修复证据-2\",\"conclusion\":\"已修复2\"}";
        JsonNode repaired2 = assertSuccess(postJson(path2, ADMIN_TOKEN, "k-repair-2", TRACE_1, body2), TRACE_1);
        assertEquals("REPAIRED", repaired2.get("status").asText());
        Map<String, Object> restrictionAfterAll = jdbcTemplate.queryForMap("SELECT id, room_id, layout_version, " +
                "pos_id, restricted, active_case_count, reason, last_ticket_no, updated_at, version FROM " +
                "seat_restriction");
        assertEquals(false, restrictionAfterAll.get("restricted"));
        assertEquals(0, ((Number) restrictionAfterAll.get("active_case_count")).intValue());
        assertNull(restrictionAfterAll.get("reason"));
        assertEquals(4L, jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state", Long.class).longValue());
        assertEquals(4, count("outbox_event"));
        JsonNode outboxAfterAll = objectMapper.readTree(jdbcTemplate.queryForObject(
                "SELECT payload FROM outbox_event ORDER BY created_at DESC, "
                        + "aggregate_version DESC LIMIT 1", String.class));
        assertFalse(outboxAfterAll.get("payload").get("restricted").asBoolean());
        assertTrue(outboxAfterAll.get("payload").has("repairedAt"));
        assertFalse(outboxAfterAll.get("payload").has("verifiedAt"));
        assertEquals("REPAIRED", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, ticket2));
        assertEquals(6, count("ticket_audit_log"));
        assertEquals(2, count("ticket_evidence"));
    }

    @Test
    @DisplayName("layout-mapping：保留旧布局/位置，不确定映射标记 PENDING 且工单 MANUAL_REVIEW")
    void layoutMappingPreservesOldLocationAndMarksManualReview() throws Exception {
        String ticket1 = "FB-20261216-0000000000000451";
        insertTicket(ticket1, "B2-A302", "P-OLD-1", 1, "DAMAGED", "PENDING", T0);
        String path1 = TICKETS + "/" + ticket1 + "/layout-mapping";
        String body1 = "{\"version\":1,\"newLayoutVersion\":2,\"newPosId\":null,"
                + "\"reliable\":false,\"evidence\":\"无法可靠映射\"}";

        JsonNode mapped = assertSuccess(postJson(path1, ADMIN_TOKEN, "k-map-1", TRACE_1, body1), TRACE_1);
        assertEquals("MANUAL_REVIEW", mapped.get("status").asText());
        assertEquals(2, mapped.get("version").asLong());
        Map<String, Object> ticket = jdbcTemplate.queryForMap(
                "SELECT ticket_status, layout_version, pos_id, version FROM feedback_ticket WHERE ticket_no = ?",
                ticket1);
        assertEquals("MANUAL_REVIEW", ticket.get("ticket_status"));
        assertEquals(1L, ((Number) ticket.get("layout_version")).longValue());
        assertEquals("P-OLD-1", ticket.get("pos_id"));
        assertEquals(2L, ((Number) ticket.get("version")).longValue());
        Map<String, Object> mapping = jdbcTemplate.queryForMap("SELECT mapping_id, ticket_no, room_id, " +
                "old_layout_version, old_pos_id, new_layout_version, new_pos_id, mapping_status, mapping_basis, " +
                "reviewer_id, created_at, reviewed_at FROM ticket_layout_mapping");
        assertEquals(ticket1, mapping.get("ticket_no"));
        assertEquals("B2-A302", mapping.get("room_id"));
        assertEquals(1L, ((Number) mapping.get("old_layout_version")).longValue());
        assertEquals("P-OLD-1", mapping.get("old_pos_id"));
        assertEquals(2L, ((Number) mapping.get("new_layout_version")).longValue());
        assertNull(mapping.get("new_pos_id"));
        assertEquals("PENDING", mapping.get("mapping_status"));
        assertNull(mapping.get("reviewer_id"));
        assertNull(mapping.get("reviewed_at"));
        assertEquals("无法可靠映射", mapping.get("mapping_basis"));
        assertEquals(1, count("ticket_audit_log"));
        assertEquals("LAYOUT_MAPPING", jdbcTemplate.queryForObject(
                "SELECT action FROM ticket_audit_log WHERE ticket_no = ?", String.class, ticket1));
        assertEquals("MANUAL_REVIEW", jdbcTemplate.queryForObject(
                "SELECT after_status FROM ticket_audit_log WHERE ticket_no = ?", String.class, ticket1));

        JsonNode replay = assertSuccess(postJson(path1, ADMIN_TOKEN, "k-map-1", TRACE_2, body1), TRACE_2);
        assertEquals(mapped.get("version"), replay.get("version"));
        assertEquals(1, count("ticket_layout_mapping"));
        assertError(postJson(path1, ADMIN_TOKEN, "k-map-1", TRACE_2,
                body1.replace("无法可靠映射", "变更依据")), 409, 40901, TRACE_2);
        assertEquals(1, count("ticket_layout_mapping"));

        String ticket2 = "FB-20261216-0000000000000452";
        insertTicket(ticket2, "B2-A302", "P-OLD-2", 1, "DAMAGED", "PENDING", T0);
        String path2 = TICKETS + "/" + ticket2 + "/layout-mapping";
        assertError(postJson(path2, ADMIN_TOKEN, "k-map-bad-null", TRACE_1,
                "{\"version\":1,\"newLayoutVersion\":2,\"newPosId\":null,\"reliable\":true,\"evidence\":\"x\"}"),
                400, 40001, TRACE_1);
        assertError(postJson(path2, ADMIN_TOKEN, "k-map-bad-version", TRACE_1,
                "{\"version\":1,\"newLayoutVersion\":1,\"newPosId\":\"P-NEW\",\"reliable\":true,\"evidence\":\"x\"}"),
                400, 40001, TRACE_1);
        JsonNode reliable = assertSuccess(postJson(path2, ADMIN_TOKEN, "k-map-reliable", TRACE_1,
                "{\"version\":1,\"newLayoutVersion\":2,\"newPosId\":\"P-NEW-2\","
                        + "\"reliable\":true,\"evidence\":\"人工核对可靠映射\"}"), TRACE_1);
        assertEquals("PENDING", reliable.get("status").asText());
        assertEquals(2, reliable.get("version").asLong());
        Map<String, Object> confirmed = jdbcTemplate.queryForMap(
                "SELECT mapping_id, ticket_no, room_id, old_layout_version, old_pos_id, new_layout_version, " +
                        "new_pos_id, mapping_status, mapping_basis, reviewer_id, created_at, reviewed_at FROM " +
                        "ticket_layout_mapping WHERE ticket_no = ?", ticket2);
        assertEquals("CONFIRMED", confirmed.get("mapping_status"));
        assertEquals("P-NEW-2", confirmed.get("new_pos_id"));
        assertEquals("gov-admin-001", confirmed.get("reviewer_id"));
        assertNotNull(confirmed.get("reviewed_at"));
        assertEquals(1L, ((Number) jdbcTemplate.queryForObject(
                "SELECT layout_version FROM feedback_ticket WHERE ticket_no = ?", Long.class, ticket2)).longValue());
        assertEquals("P-OLD-2", jdbcTemplate.queryForObject(
                "SELECT pos_id FROM feedback_ticket WHERE ticket_no = ?", String.class, ticket2));
        assertError(postJson(path2, ADMIN_TOKEN, "k-map-dup", TRACE_1,
                "{\"version\":2,\"newLayoutVersion\":2,\"newPosId\":\"P-NEW-2\","
                        + "\"reliable\":true,\"evidence\":\"重复映射\"}"), 409, 40901, TRACE_1);
        assertEquals(2, count("ticket_layout_mapping"));
    }

    @Test
    @DisplayName("tickets 列表与详情：可空观测字段按契约返回 null 且字段保留")
    void ticketListAndDetailAllowNullObservation() throws Exception {
        String ticketNo = "FB-20261216-0000000000000463";
        insertTicketWithoutObservation(ticketNo, "B2-A302", "P-63", 1, "DAMAGED", "PENDING", T0);

        JsonNode list = assertSuccess(getJson(TICKETS + "?roomId=B2-A302", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, list.get("total").asInt());
        JsonNode item = list.get("items").get(0);
        assertEquals(ticketNo, item.get("ticketNo").asText());
        assertTrue(item.has("observedAt"));
        assertTrue(item.get("observedAt").isNull());
        assertTrue(item.has("source"));
        assertTrue(item.get("source").isNull());

        JsonNode detail = assertSuccess(getJson(TICKETS + "/" + ticketNo, ADMIN_TOKEN, TRACE_1), TRACE_1);
        JsonNode detailTicket = detail.get("ticket");
        assertEquals(ticketNo, detailTicket.get("ticketNo").asText());
        assertTrue(detailTicket.has("observedAt"));
        assertTrue(detailTicket.get("observedAt").isNull());
        assertTrue(detailTicket.has("source"));
        assertTrue(detailTicket.get("source").isNull());
    }

    @Test
    @DisplayName("tickets 列表与详情：契约字段、筛选分页、审计与证据")
    void ticketListAndDetailExposeContractFields() throws Exception {
        String ticket1 = "FB-20261216-0000000000000461";
        String ticket2 = "FB-20261216-0000000000000462";
        insertTicket(ticket1, "B2-A302", "P-61", 1, "DAMAGED", "PENDING", T0);
        insertTicket(ticket2, "B2-A303", "P-62", 2, "FACILITY", "PENDING", T0.plusSeconds(60));
        accept(ticket1, 1, TRACE_1);
        verify(ticket1, 2, true, TRACE_1);
        accept(ticket2, 1, TRACE_1);

        JsonNode filtered = assertSuccess(getJson(
                TICKETS + "?page=1&pageSize=1&roomId=B2-A302&status=PROCESSING&type=DAMAGED", ADMIN_TOKEN, TRACE_1),
                TRACE_1);
        assertEquals(1, filtered.get("total").asInt());
        assertEquals(1, filtered.get("page").asInt());
        assertEquals(1, filtered.get("pageSize").asInt());
        JsonNode item = filtered.get("items").get(0);
        assertEquals(ticket1, item.get("ticketNo").asText());
        assertEquals("PROCESSING", item.get("status").asText());
        assertEquals("DAMAGED", item.get("type").asText());
        assertEquals("描述-" + ticket1, item.get("description").asText());
        assertEquals("B2-A302", item.get("roomId").asText());
        assertEquals("P-61", item.get("posId").asText());
        assertEquals(1, item.get("layoutVersion").asInt());
        assertEquals(3, item.get("version").asInt());
        assertTrue(item.get("createdAt").asText().matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$"));
        assertTrue(item.get("observedAt").asText().matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$"));
        assertEquals("LIVE", item.get("source").asText());

        JsonNode pageAll = assertSuccess(getJson(TICKETS + "?page=1&pageSize=1", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(2, pageAll.get("total").asInt());
        assertEquals(1, pageAll.get("items").size());
        assertEquals(ticket2, pageAll.get("items").get(0).get("ticketNo").asText());
        JsonNode page2 = assertSuccess(getJson(TICKETS + "?page=2&pageSize=1", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(ticket1, page2.get("items").get(0).get("ticketNo").asText());
        JsonNode empty = assertSuccess(getJson(TICKETS + "?status=PENDING", ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(0, empty.get("total").asInt());
        assertEquals(0, empty.get("items").size());

        assertError(getJson(TICKETS + "?status=BAD", ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);
        assertError(getJson(TICKETS + "?type=BAD", ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);
        assertError(getJson(TICKETS + "?page=0", ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);
        assertError(getJson(TICKETS + "?pageSize=101", ADMIN_TOKEN, TRACE_1), 400, 40001, TRACE_1);

        JsonNode detail = assertSuccess(getJson(TICKETS + "/" + ticket1, ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(3, detail.size());
        JsonNode detailTicket = detail.get("ticket");
        assertEquals(ticket1, detailTicket.get("ticketNo").asText());
        assertEquals("P-61", detailTicket.get("posId").asText());
        assertEquals("B2-A302", detailTicket.get("roomId").asText());
        assertFalse(detailTicket.has("studentId"));
        JsonNode audit = detail.get("audit");
        assertTrue(audit.isArray());
        assertEquals(2, audit.size());
        assertEquals("ACCEPT", audit.get(0).get("action").asText());
        assertEquals("gov-admin-001", audit.get(0).get("operatorId").asText());
        assertNotNull(audit.get(0).get("occurredAt").asText());
        assertNotNull(audit.get(0).get("conclusion").asText());
        assertEquals("VERIFY", audit.get(1).get("action").asText());
        JsonNode evidence = detail.get("evidence");
        assertEquals(1, evidence.size());
        assertTrue(evidence.get(0).get("evidenceId").isTextual());
        assertEquals("核实证据", evidence.get(0).get("description").asText());

        assertError(getJson(TICKETS + "/FB-NOT-EXIST", ADMIN_TOKEN, TRACE_1), 404, 40401, TRACE_1);
    }
}
