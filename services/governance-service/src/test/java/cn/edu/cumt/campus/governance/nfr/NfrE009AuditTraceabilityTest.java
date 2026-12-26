package cn.edu.cumt.campus.governance.nfr;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthSignal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * NfrE009AuditTraceabilityTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TN-E-009 受理/核实/暂停推荐/修复/诊断审计完整率 100% 验收")
class NfrE009AuditTraceabilityTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE009AuditTraceabilityTest.class);

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655442009";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final HealthDiagnosisService healthDiagnosisService;

    @Autowired
    NfrE009AuditTraceabilityTest(
            MockMvc mockMvc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            HealthDiagnosisService healthDiagnosisService
    ) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.healthDiagnosisService = healthDiagnosisService;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM outbox_event");
        jdbcTemplate.update("DELETE FROM restriction_snapshot_state");
        jdbcTemplate.update("DELETE FROM seat_restriction_case");
        jdbcTemplate.update("DELETE FROM seat_restriction");
        jdbcTemplate.update("DELETE FROM ticket_evidence");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM ticket_relation");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
    }

    private void insertTicket(String ticketNo) {
        LocalDateTime ts = LocalDateTime.ofInstant(Instant.parse("2026-12-16T10:00:00Z"), ZoneOffset.UTC);
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', 'B2-A302', 1, 'P-71', 'DAMAGED', '审计测试', 'PENDING', ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo, ts, ts, ts, UUID.randomUUID().toString());
    }

    private JsonNode postOk(String path, String body, String key) throws Exception {
        MockHttpServletRequestBuilder request = post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("Authorization", ADMIN_TOKEN)
                .header("Idempotency-Key", key)
                .header("X-Trace-Id", TRACE);
        var result = mockMvc.perform(request).andExpect(status().isOk()).andReturn();
        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, root.get("code").asInt());
        return root.get("data");
    }

    private void check(String recordType, String key, String field, Object value, List<Map<String, Object>> rows,
                       int[] totals) {
        boolean present = value != null && !value.toString().isBlank();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("recordType", recordType);
        row.put("recordKey", key);
        row.put("field", field);
        row.put("present", present);
        rows.add(row);
        totals[0]++;
        if (present) {
            totals[1]++;
        }
    }

    @Test
    @DisplayName("TN-E-009 工单全流程、暂停推荐与诊断审计字段完整率 100%")
    void endToEndAuditTraceabilityComplete() throws Exception {
        String ticketNo = "FB-20261216-0000000000009001";
        insertTicket(ticketNo);
        postOk(TICKETS + "/" + ticketNo + "/accept", "{\"version\":1}", "nfr9-accept");
        JsonNode verified = postOk(TICKETS + "/" + ticketNo + "/verify",
                "{\"version\":2,\"affectsUse\":true,\"conclusion\":\"核实损坏影响使用\",\"evidence\":\"现场照片\"}",
                "nfr9-verify");
        String conditionId = verified.get("conditionId").asText();
        postOk(TICKETS + "/" + ticketNo + "/repair",
                "{\"version\":3,\"conditionId\":\"" + conditionId + "\",\"evidence\":\"修复照片\"," +
                        "\"conclusion\":\"已修复确认\"}",
                "nfr9-repair");
        var closeResult = mockMvc.perform(post(TICKETS + "/" + ticketNo + "/close")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":4,\"conclusion\":\"处理完成\",\"closeReason\":\"已修复关闭\"}")
                        .header("Authorization", ADMIN_TOKEN)
                        .header("Idempotency-Key", "nfr9-close")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isOk()).andReturn();
        JsonNode closeRoot = objectMapper.readTree(
                closeResult.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals("CLOSED", closeRoot.get("data").get("status").asText());

        Instant now = Instant.now();
        String scopeKey = "B2-A302:cam-audit";
        String scopeJson = "{\"roomId\":\"B2-A302\",\"cameraId\":\"cam-audit\"}";
        HealthEvent event = healthDiagnosisService.recordSignal(new HealthSignal(
                "B", "STREAM_LOST", scopeKey, scopeJson, "B2-A302", "ERROR",
                now.minusSeconds(2), now.minusSeconds(2), null, TRACE)).orElseThrow();
        healthDiagnosisService.recordSignal(new HealthSignal(
                "B", "STREAM_LOST", scopeKey, scopeJson, "B2-A302", "ERROR",
                now.minusSeconds(1), now.minusSeconds(1), now, TRACE)).orElseThrow();

        List<Map<String, Object>> fieldRows = new ArrayList<>();
        int[] totals = {0, 0};
        List<Map<String, Object>> auditRows = jdbcTemplate.queryForList(
                "SELECT ticket_no, operator_id, action, before_status, after_status, before_snapshot, after_snapshot, "
                        + "conclusion, occurred_at, trace_id FROM ticket_audit_log WHERE ticket_no = ? ORDER BY " +
                                "audit_id",
                ticketNo);
        assertEquals(List.of("ACCEPT", "VERIFY", "REPAIR", "CLOSE"),
                auditRows.stream().map(r -> r.get("action").toString()).toList());
        for (Map<String, Object> audit : auditRows) {
            String key = audit.get("action").toString();
            for (String field : List.of("ticket_no", "operator_id", "action", "before_status", "after_status",
                    "after_snapshot", "conclusion", "occurred_at", "trace_id")) {
                check("ticket_audit_log", key, field, audit.get(field), fieldRows, totals);
            }
        }

        List<Map<String, Object>> healthLogs = jdbcTemplate.queryForList(
                "SELECT event_id, action, operator_id, evidence, before_status, after_status, occurred_at, trace_id "
                        + "FROM health_event_log WHERE event_id = ? ORDER BY log_id", event.eventId());
        assertEquals(List.of("DETECT", "RECOVER"), healthLogs.stream().map(r -> r.get("action").toString()).toList());
        for (Map<String, Object> log : healthLogs) {
            String key = log.get("action").toString();
            List<String> commonFields = List.of("event_id", "action", "operator_id", "evidence",
                    "after_status", "occurred_at", "trace_id");
            for (String field : commonFields) {
                check("health_event_log", key, field, log.get(field), fieldRows, totals);
            }
            if ("RECOVER".equals(key)) {
                check("health_event_log", key, "before_status", log.get("before_status"), fieldRows, totals);
            }
        }

        Map<String, Object> ticket = jdbcTemplate.queryForMap(
                "SELECT handler_id, conclusion, close_reason, verified_at, closed_at FROM feedback_ticket WHERE " +
                        "ticket_no = ?",
                ticketNo);
        for (String field : List.of("handler_id", "conclusion", "close_reason", "verified_at", "closed_at")) {
            check("feedback_ticket", ticketNo, field, ticket.get(field), fieldRows, totals);
        }

        Map<String, Object> caseRow = jdbcTemplate.queryForMap(
                "SELECT condition_id, verifier_id, verified_at, repair_confirmed_by, repaired_at, restricted "
                        + "FROM seat_restriction_case WHERE ticket_no = ?", ticketNo);
        for (String field : List.of(
                "condition_id", "verifier_id", "verified_at", "repair_confirmed_by", "repaired_at")) {
            check("seat_restriction_case", conditionId, field, caseRow.get(field), fieldRows, totals);
        }

        List<Map<String, Object>> outbox = jdbcTemplate.queryForList(
                "SELECT event_id, event_type, aggregate_key, aggregate_version, payload, created_at, trace_id "
                        + "FROM outbox_event ORDER BY created_at, event_id");
        assertEquals(2, outbox.size());
        for (Map<String, Object> out : outbox) {
            String key = out.get("event_id").toString();
            for (String field : List.of("event_type", "aggregate_key", "aggregate_version", "payload",
                    "created_at", "trace_id")) {
                check("outbox_event", key, field, out.get(field), fieldRows, totals);
            }
            JsonNode payload = objectMapper.readTree(out.get("payload").toString()).get("payload");
            for (String field : List.of("roomId", "posId", "layoutVersion", "restricted", "reason",
                    "ticketNo", "snapshotVersion")) {
                check("outbox_payload", key, field, payload.has(field) ? payload.get(field).asText() : null,
                        fieldRows, totals);
            }
        }

        var detail = mockMvc.perform(get(TICKETS + "/" + ticketNo)
                        .header("Authorization", ADMIN_TOKEN).header("X-Trace-Id", TRACE))
                .andExpect(status().isOk()).andReturn();
        JsonNode detailAudit = objectMapper.readTree(
                detail.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("data").get("audit");
        assertEquals(4, detailAudit.size());
        for (JsonNode item : detailAudit) {
            check("ticket_audit_api", item.get("action").asText(), "operatorId", item.get("operatorId").asText(),
                    fieldRows, totals);
            check("ticket_audit_api", item.get("action").asText(), "occurredAt", item.get("occurredAt").asText(),
                    fieldRows, totals);
            check("ticket_audit_api", item.get("action").asText(), "conclusion", item.get("conclusion").asText(),
                    fieldRows, totals);
        }

        double completeness = (double) totals[1] / totals[0];
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-009");
        report.put("checkedFields", totals[0]);
        report.put("presentFields", totals[1]);
        report.put("completenessRate", completeness);
        report.put("ticketNo", ticketNo);
        report.put("conditionId", conditionId);
        report.put("healthEventId", event.eventId());
        report.put("auditActions", List.of("ACCEPT", "VERIFY", "REPAIR", "CLOSE"));
        report.put("outboxEvents", outbox.size());
        report.put("passed", totals[0] == totals[1]);
        report.put("fieldChecks", fieldRows);
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-009.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-009 fields={} present={} rate={}", totals[0], totals[1], completeness);
        assertEquals(totals[0], totals[1], "存在审计字段缺失");
        assertEquals(1.0, completeness);
        assertTrue(Files.exists(dir.resolve("tn-e-009.json")));
    }
}
