package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.domain.port.SeatLayoutLookup;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ExternalSeatConditionIntegrationTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("IF-E-05/IF-E-06 外部维修方座位完好状态与维修回传验收用例")
class ExternalSeatConditionIntegrationTest {

    private static final String EXTERNAL_TOKEN = "Bearer test-external-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655442105";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @MockBean
    private SeatLayoutLookup seatLayoutLookup;

    @Autowired
    ExternalSeatConditionIntegrationTest(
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
        jdbcTemplate.update("DELETE FROM inbox_event");
        jdbcTemplate.update("DELETE FROM outbox_event");
        jdbcTemplate.update("DELETE FROM restriction_snapshot_state");
        jdbcTemplate.update("DELETE FROM seat_restriction_case");
        jdbcTemplate.update("DELETE FROM seat_restriction");
        jdbcTemplate.update("DELETE FROM ticket_evidence");
        jdbcTemplate.update("DELETE FROM ticket_layout_mapping");
        jdbcTemplate.update("DELETE FROM ticket_transfer");
        jdbcTemplate.update("DELETE FROM ticket_relation");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        when(seatLayoutLookup.seatLabels(anyString(), anyLong(), anyString()))
                .thenReturn(Map.of("P-71", "1-1", "P-72", "1-2", "P-91", "2-3"));
    }

    private void insertTicket(String ticketNo, String roomId, String posId, Instant createdAt) {
        LocalDateTime ts = LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC);
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', ?, 1, ?, 'DAMAGED', ?, 'PENDING', ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo, roomId, posId, "描述-" + ticketNo, ts, ts, ts, UUID.randomUUID().toString());
    }

    private void insertCase(
            String conditionId, String ticketNo, String roomId, String posId, String faultType,
            boolean restricted, Instant verifiedAt, Instant repairedAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO seat_restriction_case
                            (condition_id, ticket_no, room_id, layout_version, pos_id, fault_type, reason,
                             restricted, verifier_id, verified_at, repair_confirmed_by, repaired_at, version)
                        VALUES (?, ?, ?, 1, ?, ?, ?, ?, 'gov-admin-001', ?, ?, ?, 1)
                        """,
                conditionId, ticketNo, roomId, posId, faultType, faultType,
                restricted,
                LocalDateTime.ofInstant(verifiedAt, ZoneOffset.UTC),
                repairedAt == null ? null : "gov-admin-001",
                repairedAt == null ? null : LocalDateTime.ofInstant(repairedAt, ZoneOffset.UTC));
    }

    private ResultActions getJson(String path, String authorization) throws Exception {
        MockHttpServletRequestBuilder request = get(path).header("X-Trace-Id", TRACE);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return mockMvc.perform(request);
    }

    private ResultActions postJson(String path, String authorization, String idemKey, String body) throws Exception {
        MockHttpServletRequestBuilder request = post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-Trace-Id", TRACE);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (idemKey != null) {
            request.header("Idempotency-Key", idemKey);
        }
        return mockMvc.perform(request);
    }

    private JsonNode assertSuccess(ResultActions result) throws Exception {
        result.andExpect(status().isOk());
        JsonNode root = objectMapper.readTree(
                result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(4, root.size());
        assertEquals(0, root.get("code").asInt());
        assertEquals(TRACE, root.get("traceId").asText());
        return root.get("data");
    }

    private void assertError(ResultActions result, int httpStatus, int code) throws Exception {
        result.andExpect(status().is(httpStatus));
        JsonNode root = objectMapper.readTree(
                result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(4, root.size());
        assertEquals(code, root.get("code").asInt());
        assertTrue(root.get("data").isNull());
    }

    private void seedCases() {
        insertTicket("FB-20261216-0000000000010501", "B2-A302", "P-71", Instant.parse("2026-12-16T09:00:00Z"));
        insertTicket("FB-20261216-0000000000010502", "B2-A302", "P-72", Instant.parse("2026-12-16T08:00:00Z"));
        insertTicket("FB-20261216-0000000000010503", "B2-A303", "P-91", Instant.parse("2026-12-16T08:00:00Z"));
        insertCase("cond-active-1", "FB-20261216-0000000000010501", "B2-A302", "P-71", "DAMAGED",
                true, Instant.parse("2026-12-16T10:00:00Z"), null);
        insertCase("cond-repaired-2", "FB-20261216-0000000000010502", "B2-A302", "P-72", "FACILITY",
                false, Instant.parse("2026-12-16T09:00:00Z"), Instant.parse("2026-12-16T11:00:00Z"));
        insertCase("cond-other-room-3", "FB-20261216-0000000000010503", "B2-A303", "P-91", "DAMAGED",
                true, Instant.parse("2026-12-16T09:00:00Z"), null);
    }

    @Test
    @DisplayName("IF-E-05 授权范围内按已核实状态与时间区间返回 FAULTY/GOOD，不泄露内部位置与工单信息")
    void seatConditionsReturnAuthorizedVerifiedTimeline() throws Exception {
        seedCases();
        JsonNode data = assertSuccess(getJson(
                "/open/v1/seat-conditions?roomId=B2-A302&from=2026-12-16T08:00:00Z&to=2026-12-16T12:00:00Z",
                EXTERNAL_TOKEN));
        assertEquals(1, data.size());
        JsonNode items = data.get("items");
        assertEquals(3, items.size());
        String raw = items.toString();
        assertFalse(raw.contains("P-71"));
        assertFalse(raw.contains("FB-20261216"));
        assertFalse(raw.contains("stu-001"));
        // item 0: repaired fault [09:00,11:00]
        JsonNode repairedFault = items.get(0);
        assertEquals(7, repairedFault.size());
        assertEquals("cond-repaired-2", repairedFault.get("conditionId").asText());
        assertEquals("B2-A302", repairedFault.get("roomId").asText());
        assertEquals("1-2", repairedFault.get("seatLabel").asText());
        assertEquals("FAULTY", repairedFault.get("condition").asText());
        assertEquals("FACILITY", repairedFault.get("faultType").asText());
        assertEquals("2026-12-16T09:00:00Z", repairedFault.get("from").asText());
        assertEquals("2026-12-16T11:00:00Z", repairedFault.get("to").asText());
        // item 1: active fault [10:00,12:00]
        JsonNode activeFault = items.get(1);
        assertEquals("cond-active-1", activeFault.get("conditionId").asText());
        assertEquals("1-1", activeFault.get("seatLabel").asText());
        assertEquals("FAULTY", activeFault.get("condition").asText());
        assertEquals("DAMAGED", activeFault.get("faultType").asText());
        assertEquals("2026-12-16T10:00:00Z", activeFault.get("from").asText());
        assertEquals("2026-12-16T12:00:00Z", activeFault.get("to").asText());
        // item 2: GOOD after repair [11:00,12:00]
        JsonNode good = items.get(2);
        assertTrue(good.get("conditionId").isNull());
        assertEquals("GOOD", good.get("condition").asText());
        assertTrue(good.get("faultType").isNull());
        assertEquals("2026-12-16T11:00:00Z", good.get("from").asText());
        assertEquals("2026-12-16T12:00:00Z", good.get("to").asText());

        // 查询早于核实时间：不因缺记录推断 GOOD，结果为空
        JsonNode before = assertSuccess(getJson(
                "/open/v1/seat-conditions?roomId=B2-A302&from=2026-12-16T07:00:00Z&to=2026-12-16T08:00:00Z",
                EXTERNAL_TOKEN));
        assertEquals(0, before.get("items").size());
    }

    @Test
    @DisplayName("IF-E-05 仅授权教室可访问，未认证/错误角色/非法时间参数被拒绝")
    void seatConditionsEnforceAuthorizationAndValidation() throws Exception {
        seedCases();
        assertError(getJson("/open/v1/seat-conditions?roomId=B2-A302&from=2026-12-16T08:00:00Z&to=2026-12-16T12:00:0" +
                "0Z", null), 401, 40101);
        assertError(getJson("/open/v1/seat-conditions?roomId=B2-A302&from=2026-12-16T08:00:00Z&to=2026-12-16T12:00:0" +
                "0Z", STUDENT_TOKEN), 403, 40301);
        assertError(getJson("/open/v1/seat-conditions?roomId=B2-A302&from=2026-12-16T08:00:00Z&to=2026-12-16T12:00:0" +
                "0Z", ADMIN_TOKEN), 403, 40301);
        assertError(getJson("/open/v1/seat-conditions?roomId=B2-A303&from=2026-12-16T08:00:00Z&to=2026-12-16T12:00:0" +
                "0Z", EXTERNAL_TOKEN), 403, 40301);
        assertError(getJson(
                "/open/v1/seat-conditions?roomId=B2-A302&from=bad&to=2026-12-16T12:00:00Z",
                EXTERNAL_TOKEN), 400, 40001);
        assertError(getJson("/open/v1/seat-conditions?roomId=B2-A302&from=2026-12-16T13:00:00Z&to=2026-12-16T12:00:0" +
                "0Z", EXTERNAL_TOKEN), 400, 40001);
        assertError(getJson("/open/v1/seat-conditions?roomId=B2-A302", EXTERNAL_TOKEN), 400, 40001);
    }

    @Test
    @DisplayName("IF-E-06 维修回传登记证据与审计、不直接解除限制，幂等重放/冲突/越权/状态校验")
    void repairReportRecordsAuditWithoutReleasingRestriction() throws Exception {
        seedCases();
        String path = "/open/v1/seat-conditions/cond-active-1/repaired";
        String body = "{\"repairedAt\":\"2026-12-16T12:30:00Z\",\"evidence\":\"已更换座椅并拍照\"}";
        assertError(postJson(path, null, "ext-noauth", body), 401, 40101);
        assertError(postJson(path, STUDENT_TOKEN, "ext-student", body), 403, 40301);
        assertError(postJson(path, ADMIN_TOKEN, "ext-admin", body), 403, 40301);
        assertError(postJson(path, EXTERNAL_TOKEN, null, body), 400, 40001);
        assertError(postJson(
                "/open/v1/seat-conditions/cond-missing/repaired",
                EXTERNAL_TOKEN, "ext-missing", body), 404, 40401);
        assertError(postJson(
                "/open/v1/seat-conditions/cond-other-room-3/repaired",
                EXTERNAL_TOKEN, "ext-other-room", body), 403, 40301);
        assertError(postJson(path, EXTERNAL_TOKEN, "ext-early",
                "{\"repairedAt\":\"2026-12-16T09:00:00Z\",\"evidence\":\"时间早于核实\"}"), 400, 40001);
        assertError(postJson(path, EXTERNAL_TOKEN, "ext-blank",
                "{\"repairedAt\":\"2026-12-16T12:30:00Z\",\"evidence\":\"  \"}"), 400, 40001);

        JsonNode result = assertSuccess(postJson(path, EXTERNAL_TOKEN, "ext-ok-1", body));
        assertEquals(2, result.size());
        assertEquals("cond-active-1", result.get("conditionId").asText());
        assertTrue(result.get("received").asBoolean());
        assertEquals(true, jdbcTemplate.queryForObject(
                "SELECT restricted FROM seat_restriction_case WHERE condition_id = 'cond-active-1'", Boolean.class));
        assertEquals(null, jdbcTemplate.queryForObject(
                "SELECT repaired_at FROM seat_restriction_case WHERE condition_id = 'cond-active-1'",
                LocalDateTime.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class));
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = 'FB-20261216-0000000000010501'",
                String.class));
        List<Map<String, Object>> audits = jdbcTemplate.queryForList(
                "SELECT operator_id, action, after_snapshot, conclusion FROM ticket_audit_log WHERE ticket_no = " +
                        "'FB-20261216-0000000000010501'");
        assertEquals(1, audits.size());
        assertEquals("external-01", audits.get(0).get("operator_id"));
        assertEquals("EXTERNAL_REPAIR_REPORTED", audits.get(0).get("action"));
        assertEquals("已更换座椅并拍照", audits.get(0).get("conclusion"));
        assertTrue(audits.get(0).get("after_snapshot").toString().contains("externalRepairReported"));

        JsonNode replay = assertSuccess(postJson(path, EXTERNAL_TOKEN, "ext-ok-1", body));
        assertEquals("cond-active-1", replay.get("conditionId").asText());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ticket_audit_log", Integer.class));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM idempotency_record", Integer.class));

        assertError(postJson(path, EXTERNAL_TOKEN, "ext-ok-1",
                "{\"repairedAt\":\"2026-12-16T12:31:00Z\",\"evidence\":\"已更换座椅并拍照\"}"), 409, 40901);
        // cond-repaired-2 已由管理员确认修复，不允许再次外部回传
        assertError(postJson("/open/v1/seat-conditions/cond-repaired-2/repaired", EXTERNAL_TOKEN, "ext-already",
                "{\"repairedAt\":\"2026-12-16T12:30:00Z\",\"evidence\":\"重复回传\"}"), 409, 40901);
    }

    @Test
    @DisplayName("IF-E-05 同座位连续/重叠多故障：GOOD 截止到下一次核实，重叠故障仅输出一次 GOOD")
    void seatConditionsComputeGoodIntervalsAcrossRepeatedFaults() throws Exception {
        String t1 = "FB-20261216-0000000000010611";
        String t2 = "FB-20261216-0000000000010612";
        String t3 = "FB-20261216-0000000000010613";
        String t4 = "FB-20261216-0000000000010614";
        insertTicket(t1, "B2-A302", "P-71", Instant.parse("2026-12-16T08:30:00Z"));
        insertTicket(t2, "B2-A302", "P-71", Instant.parse("2026-12-16T08:31:00Z"));
        insertTicket(t3, "B2-A302", "P-72", Instant.parse("2026-12-16T08:32:00Z"));
        insertTicket(t4, "B2-A302", "P-72", Instant.parse("2026-12-16T08:33:00Z"));
        insertCase("cond-seq-1", t1, "B2-A302", "P-71", "DAMAGED", false,
                Instant.parse("2026-12-16T09:00:00Z"), Instant.parse("2026-12-16T10:00:00Z"));
        insertCase("cond-seq-2", t2, "B2-A302", "P-71", "FACILITY", false,
                Instant.parse("2026-12-16T11:00:00Z"), Instant.parse("2026-12-16T11:30:00Z"));
        insertCase("cond-overlap-1", t3, "B2-A302", "P-72", "DAMAGED", false,
                Instant.parse("2026-12-16T09:00:00Z"), Instant.parse("2026-12-16T10:30:00Z"));
        insertCase("cond-overlap-2", t4, "B2-A302", "P-72", "FACILITY", false,
                Instant.parse("2026-12-16T10:00:00Z"), Instant.parse("2026-12-16T11:00:00Z"));

        JsonNode data = assertSuccess(getJson(
                "/open/v1/seat-conditions?roomId=B2-A302&from=2026-12-16T08:00:00Z&to=2026-12-16T12:00:00Z",
                EXTERNAL_TOKEN));
        JsonNode items = data.get("items");
        List<String> goodSegments = new java.util.ArrayList<>();
        int faultyCount = 0;
        for (JsonNode item : items) {
            if ("GOOD".equals(item.get("condition").asText())) {
                goodSegments.add(item.get("seatLabel").asText() + "|" + item.get("from").asText()
                        + "|" + item.get("to").asText());
            } else {
                faultyCount++;
            }
        }
        assertEquals(4, faultyCount);
        assertEquals(3, goodSegments.size());
        assertTrue(goodSegments.contains("1-1|2026-12-16T10:00:00Z|2026-12-16T11:00:00Z"));
        assertTrue(goodSegments.contains("1-1|2026-12-16T11:30:00Z|2026-12-16T12:00:00Z"));
        assertTrue(goodSegments.contains("1-2|2026-12-16T11:00:00Z|2026-12-16T12:00:00Z"));
    }
}
