package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.support.TestThreadPools;

import cn.edu.cumt.campus.governance.application.TicketWorkflowService;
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
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * RestrictionSyncIntegrationTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RestrictionSyncIntegrationTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String SERVICE_C_TOKEN = "Bearer test-service-c-token";
    private static final String SERVICE_D_TOKEN = "Bearer test-service-d-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String RESOURCE_ADMIN_TOKEN = "Bearer test-admin-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final String RESTRICTIONS = "/api/v1/governance/restrictions";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655440801";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655440802";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final TicketWorkflowService ticketWorkflowService;

    @Autowired
    RestrictionSyncIntegrationTest(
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

    private void insertTicket(String ticketNo, String roomId, String posId, String type) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', ?, 1, ?, ?, ?, 'PENDING', ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo,
                roomId,
                posId,
                type,
                "描述-" + ticketNo,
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
                "{\"version\":" + version + ",\"affectsUse\":true,\"conclusion\":\"确认故障\",\"evidence\":\"核实证据\"}"),
                TRACE_1);
    }

    private void repairTicket(String ticketNo, long version) throws Exception {
        String conditionId = jdbcTemplate.queryForObject(
                "SELECT condition_id FROM seat_restriction_case WHERE ticket_no = ?", String.class, ticketNo);
        assertSuccess(postJson(TICKETS + "/" + ticketNo + "/repair", ADMIN_TOKEN, "repair-" + ticketNo, TRACE_1,
                "{\"version\":" + version + ",\"conditionId\":\"" + conditionId
                        + "\",\"evidence\":\"修复证据\",\"conclusion\":\"修复确认\"}"), TRACE_1);
    }

    @Test
    @DisplayName("IF-E-03 鉴权与参数：仅 SERVICE_C/SERVICE_D 可访问，非法参数 400，未知快照 503")
    void requiresServiceCAuthorizationAndValidParameters() throws Exception {
        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", null, TRACE_1),
                401, 40101, TRACE_1);
        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", STUDENT_TOKEN, TRACE_1),
                403, 40301, TRACE_1);
        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", ADMIN_TOKEN, TRACE_1),
                403, 40301, TRACE_1);
        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", RESOURCE_ADMIN_TOKEN, TRACE_1),
                403, 40301, TRACE_1);

        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1),
                503, 50301, TRACE_1);
        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_D_TOKEN, TRACE_1),
                503, 50301, TRACE_1);

        assertError(getJson(RESTRICTIONS + "?layoutVersion=1", SERVICE_C_TOKEN, TRACE_1),
                400, 40001, TRACE_1);
        assertError(mockMvc.perform(get(RESTRICTIONS)
                        .param("roomId", " ")
                        .param("layoutVersion", "1")
                        .header("Authorization", SERVICE_C_TOKEN)
                        .header("X-Trace-Id", TRACE_1)),
                400, 40001, TRACE_1);
        assertError(getJson(RESTRICTIONS + "?roomId=" + "R".repeat(65) + "&layoutVersion=1",
                SERVICE_C_TOKEN, TRACE_1), 400, 40001, TRACE_1);
        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302", SERVICE_C_TOKEN, TRACE_1),
                400, 40001, TRACE_1);
        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=0", SERVICE_C_TOKEN, TRACE_1),
                400, 40001, TRACE_1);
        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=abc", SERVICE_C_TOKEN, TRACE_1),
                400, 40001, TRACE_1);
    }

    @Test
    @DisplayName("IF-E-03 核实生效与修复解除：快照 items/水位/outbox 同步，清零后 items=[]")
    void snapshotReflectsVerifyAndRepairAcrossSnapshotWatermark() throws Exception {
        String ticket1 = "FB-20261216-0000000000000811";
        String ticket2 = "FB-20261216-0000000000000812";
        insertTicket(ticket1, "B2-A302", "P-81", "DAMAGED");
        insertTicket(ticket2, "B2-A302", "P-82", "FACILITY");
        accept(ticket1, 1);
        verifyWithRestriction(ticket1, 2);
        accept(ticket2, 1);
        verifyWithRestriction(ticket2, 2);
        assertEquals(2, count("seat_restriction"));
        assertEquals(2, count("seat_restriction_case"));
        assertEquals(2, count("outbox_event"));

        JsonNode first = assertSuccess(getJson(
                RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1), TRACE_1);
        assertEquals(5, first.size());
        assertEquals("B2-A302", first.get("roomId").asText());
        assertEquals(1, first.get("layoutVersion").asInt());
        assertEquals(2, first.get("snapshotVersion").asInt());
        assertTrue(first.get("asOf").asText().matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z$"));
        JsonNode items = first.get("items");
        assertEquals(2, items.size());
        assertEquals("P-81", items.get(0).get("posId").asText());
        assertEquals("P-82", items.get(1).get("posId").asText());
        for (JsonNode item : items) {
            assertEquals(7, item.size());
            Set<String> fields = new HashSet<>();
            item.fieldNames().forEachRemaining(fields::add);
            assertEquals(Set.of("roomId", "posId", "layoutVersion", "restricted", "reason", "version", "updatedAt"),
                    fields);
            assertEquals("B2-A302", item.get("roomId").asText());
            assertEquals(1, item.get("layoutVersion").asInt());
            assertTrue(item.get("restricted").asBoolean());
            assertTrue(item.get("version").asLong() >= 1);
            assertTrue(item.get("updatedAt").asText()
                    .matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z$"));
        }
        assertEquals("DAMAGED", items.get(0).get("reason").asText());
        assertEquals("FACILITY", items.get(1).get("reason").asText());

        JsonNode dSnapshot = assertSuccess(getJson(
                RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_D_TOKEN, TRACE_1), TRACE_1);
        assertEquals(first.get("snapshotVersion"), dSnapshot.get("snapshotVersion"));
        assertEquals(2, dSnapshot.get("items").size());

        String latestPayload = jdbcTemplate.queryForObject(
                "SELECT payload FROM outbox_event ORDER BY created_at DESC, aggregate_version DESC LIMIT 1",
                String.class);
        JsonNode event = objectMapper.readTree(latestPayload);
        assertEquals(2, event.get("payload").get("snapshotVersion").asInt());
        assertTrue(event.get("payload").get("restricted").asBoolean());

        repairTicket(ticket1, 3);
        JsonNode afterOne = assertSuccess(getJson(
                RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1), TRACE_1);
        assertEquals(3, afterOne.get("snapshotVersion").asInt());
        assertEquals(1, afterOne.get("items").size());
        assertEquals("P-82", afterOne.get("items").get(0).get("posId").asText());

        latestPayload = jdbcTemplate.queryForObject(
                "SELECT payload FROM outbox_event ORDER BY created_at DESC, aggregate_version DESC LIMIT 1",
                String.class);
        event = objectMapper.readTree(latestPayload);
        assertEquals(3, event.get("payload").get("snapshotVersion").asInt());
        assertTrue(!event.get("payload").get("restricted").asBoolean());

        repairTicket(ticket2, 3);
        JsonNode afterAll = assertSuccess(getJson(
                RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1), TRACE_1);
        assertEquals(4, afterAll.get("snapshotVersion").asInt());
        assertEquals(0, afterAll.get("items").size());
        latestPayload = jdbcTemplate.queryForObject(
                "SELECT payload FROM outbox_event ORDER BY created_at DESC, aggregate_version DESC LIMIT 1",
                String.class);
        event = objectMapper.readTree(latestPayload);
        assertEquals(4, event.get("payload").get("snapshotVersion").asInt());
        assertTrue(!event.get("payload").get("restricted").asBoolean());
    }

    @Test
    @DisplayName("IF-E-03 快照隔离：不同教室/布局互不影响，缺失水位返回 503 不误报空列表")
    void snapshotIsIsolatedByRoomAndLayout() throws Exception {
        String ticket = "FB-20261216-0000000000000821";
        insertTicket(ticket, "B2-A302", "P-821", "DAMAGED");
        accept(ticket, 1);
        verifyWithRestriction(ticket, 2);

        JsonNode own = assertSuccess(getJson(
                RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1), TRACE_1);
        assertEquals(1, own.get("snapshotVersion").asInt());
        assertEquals(1, own.get("items").size());
        assertEquals("P-821", own.get("items").get(0).get("posId").asText());

        assertError(getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=2", SERVICE_C_TOKEN, TRACE_1),
                503, 50301, TRACE_1);
        assertError(getJson(RESTRICTIONS + "?roomId=B2-A303&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1),
                503, 50301, TRACE_1);
    }

    @Test
    @DisplayName("IF-E-03 快照读取一致性：并发 repair 期间 snapshotVersion 与 items 始终来自同一快照")
    void snapshotReadIsConsistentDuringConcurrentRepair() throws Exception {
        String ticket = "FB-20261216-0000000000000831";
        insertTicket(ticket, "B2-A302", "P-831", "DAMAGED");
        accept(ticket, 1);
        verifyWithRestriction(ticket, 2);
        String conditionId = jdbcTemplate.queryForObject(
                "SELECT condition_id FROM seat_restriction_case WHERE ticket_no = ?", String.class, ticket);

        ExecutorService pool = TestThreadPools.fixed("restriction-sync", 2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> repairFuture = pool.submit(() -> {
                start.await();
                return ticketWorkflowService.repair(
                        ADMIN_TOKEN, "repair-concurrent", ticket, 3L, conditionId,
                        "修复证据", "修复确认", TRACE_1);
            });
            start.countDown();
            for (int i = 0; i < 20; i++) {
                JsonNode snapshot = assertSuccess(getJson(
                        RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1), TRACE_1);
                int snapshotVersion = snapshot.get("snapshotVersion").asInt();
                int itemCount = snapshot.get("items").size();
                assertTrue(
                        (snapshotVersion == 1 && itemCount == 1) || (snapshotVersion == 2 && itemCount == 0),
                        "inconsistent snapshot: version=" + snapshotVersion + " items=" + itemCount);
            }
            repairFuture.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        JsonNode finalSnapshot = assertSuccess(getJson(
                RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_C_TOKEN, TRACE_1), TRACE_1);
        assertEquals(2, finalSnapshot.get("snapshotVersion").asInt());
        assertEquals(0, finalSnapshot.get("items").size());
    }
}
