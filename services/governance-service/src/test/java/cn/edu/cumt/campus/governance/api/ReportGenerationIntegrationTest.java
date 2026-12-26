package cn.edu.cumt.campus.governance.api;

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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ReportGenerationIntegrationTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReportGenerationIntegrationTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String ADMIN2_TOKEN = "Bearer test-governance-admin2-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String RESOURCE_ADMIN_TOKEN = "Bearer test-admin-token";
    private static final String REPORTS = "/api/v1/governance/reports";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655441201";
    private static final String TRACE_2 = "550e8400-e29b-41d4-a716-446655441202";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    ReportGenerationIntegrationTest(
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
        jdbcTemplate.update("DELETE FROM report_snapshot");
        jdbcTemplate.update("DELETE FROM report_task");
        jdbcTemplate.update("DELETE FROM health_event");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        jdbcTemplate.update("DELETE FROM idempotency_record");
    }

    private void insertTicket(
            String ticketNo,
            String roomId,
            String type,
            String status,
            Instant createdAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', ?, 1, 'P-1', ?, ?, ?, ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo,
                roomId,
                type,
                "描述-" + ticketNo,
                status,
                LocalDateTime.ofInstant(Instant.parse("2026-12-16T09:55:00Z"), ZoneOffset.UTC),
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                UUID.randomUUID().toString());
    }

    private void insertHealthEvent(
            String eventId,
            String source,
            String healthType,
            String roomId,
            String status,
            Instant occurredAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO health_event
                            (event_id, source_module, health_type, scope_key, scope, room_id, severity, status,
                             occurred_at, detected_at, last_valid_at, recovered_at, trace_id, version)
                        VALUES (?, ?, ?, ?, '{}', ?, 'ERROR', ?, ?, ?, ?, ?, ?, 1)
                        """,
                eventId,
                source,
                healthType,
                eventId + ":" + roomId,
                roomId,
                status,
                LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC),
                LocalDateTime.ofInstant(occurredAt.plusSeconds(1), ZoneOffset.UTC),
                LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC),
                status.equals("RECOVERED")
                        ? LocalDateTime.ofInstant(occurredAt.plusSeconds(30), ZoneOffset.UTC)
                        : null,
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
    }

    private String readEntry(byte[] docx, String name) throws Exception {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(docx), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.getName().equals(name)) {
                    return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }

    @Test
    @DisplayName("IF-E-07a/07b：按范围统计工单与健康事件、生成快照与 DOCX，并校验幂等与权限")
    void createsReportWithStatisticsSnapshotDocxAndIdempotency() throws Exception {
        insertTicket("FB-20261216-0000000000001201", "B2-A302", "DAMAGED", "PENDING", T0);
        insertTicket("FB-20261216-0000000000001202", "B2-A302", "FACILITY", "REPAIRED", T0.plusSeconds(60));
        insertTicket("FB-20261216-0000000000001203", "B2-A303", "DAMAGED", "PENDING", T0.plusSeconds(120));
        insertTicket("FB-20261215-0000000000001204", "B2-A302", "DAMAGED", "CLOSED",
                Instant.parse("2026-12-15T23:00:00Z"));
        insertHealthEvent("HE-1201", "A", "EXPIRED", "B2-A302", "OPEN", T0);
        insertHealthEvent("HE-1202", "B", "STREAM_LOST", "B2-A302", "RECOVERED", T0.plusSeconds(60));
        insertHealthEvent("HE-1203", "B", "STREAM_LOST", "B2-A303", "OPEN", T0.plusSeconds(120));

        String body = "{\"from\":\"2026-12-16T00:00:00Z\",\"to\":\"2026-12-17T00:00:00Z\",\"roomId\":\"B2-A302\"}";
        assertError(postJson(REPORTS, null, "r-noauth", TRACE_1, body), 401, 40101, TRACE_1);
        assertError(postJson(REPORTS, STUDENT_TOKEN, "r-stu", TRACE_1, body), 403, 40301, TRACE_1);
        assertError(postJson(REPORTS, RESOURCE_ADMIN_TOKEN, "r-ra", TRACE_1, body), 403, 40301, TRACE_1);
        assertError(postJson(REPORTS, ADMIN_TOKEN, null, TRACE_1, body), 400, 40001, TRACE_1);
        assertError(postJson(REPORTS, ADMIN_TOKEN, "r-empty", TRACE_1, "{}"), 400, 40001, TRACE_1);
        assertError(postJson(REPORTS, ADMIN_TOKEN, "r-bad-range", TRACE_1,
                "{\"from\":\"2026-12-17T00:00:00Z\",\"to\":\"2026-12-16T00:00:00Z\"}"), 400, 40001, TRACE_1);
        assertError(postJson(REPORTS, ADMIN_TOKEN, "r-bad-time", TRACE_1,
                "{\"from\":\"not-time\",\"to\":\"2026-12-17T00:00:00Z\"}"), 400, 40001, TRACE_1);

        JsonNode created = assertSuccess(postJson(REPORTS, ADMIN_TOKEN, "r-1", TRACE_1, body), TRACE_1);
        assertEquals(3, created.size());
        String reportId = created.get("reportId").asText();
        assertTrue(reportId.matches("^RPT-20261218-[0-9A-F]{16}$") || reportId.matches("^RPT-\\d{8}-[0-9A-F]{16}$"));
        assertEquals("SUCCESS", created.get("status").asText());
        assertNotNull(created.get("createdAt").asText());

        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT report_id, requester_id, report_scope, template_version, status, snapshot_at, object_key, " +
                        "file_hash, error_message, created_at, started_at, finished_at, version FROM report_task " +
                        "WHERE report_id = ?", reportId);
        assertEquals("gov-admin-001", task.get("requester_id"));
        assertEquals("SUCCESS", task.get("status"));
        assertNotNull(task.get("snapshot_at"));
        assertNotNull(task.get("started_at"));
        assertNotNull(task.get("finished_at"));
        assertEquals(64, task.get("file_hash").toString().length());
        String objectKey = task.get("object_key").toString();
        assertTrue(objectKey.endsWith(".docx"));
        Path docxPath = Path.of("target/test-reports").resolve(objectKey);
        assertTrue(Files.exists(docxPath));
        byte[] docx = Files.readAllBytes(docxPath);
        String documentXml = readEntry(docx, "word/document.xml");
        assertNotNull(documentXml);
        assertNotNull(readEntry(docx, "[Content_Types].xml"));
        assertTrue(documentXml.contains("校园智能寻座平台运营报告"));
        assertTrue(documentXml.contains(reportId));
        assertTrue(documentXml.contains("工单总数：2"));
        assertTrue(documentXml.contains("状态 PENDING：1"));
        assertTrue(documentXml.contains("状态 REPAIRED：1"));
        assertTrue(documentXml.contains("类型 DAMAGED：1"));
        assertTrue(documentXml.contains("类型 FACILITY：1"));
        assertTrue(documentXml.contains("已修复工单数：1"));
        assertTrue(documentXml.contains("健康事件总数：2"));
        assertTrue(documentXml.contains("状态 OPEN：1"));
        assertTrue(documentXml.contains("状态 RECOVERED：1"));
        assertTrue(documentXml.contains("来源 A：1"));
        assertTrue(documentXml.contains("来源 B：1"));
        assertTrue(documentXml.contains("数据来源：campus_governance.feedback_ticket"));
        assertTrue(documentXml.contains("生成时间："));
        assertFalse(documentXml.contains("FB-20261215-0000000000001204"));
        assertFalse(documentXml.contains("HE-1203"));

        Map<String, Object> snapshot = jdbcTemplate.queryForMap(
                "SELECT snapshot_id, report_id, snapshot_at, statistics, source_records, missing_data_notes, " +
                        "snapshot_hash, created_at FROM report_snapshot WHERE report_id = ?", reportId);
        assertEquals(64, snapshot.get("snapshot_hash").toString().length());
        JsonNode statistics = objectMapper.readTree((String) snapshot.get("statistics"));
        assertEquals(2, statistics.get("tickets").get("total").asInt());
        assertEquals(1, statistics.get("tickets").get("byStatus").get("PENDING").asInt());
        assertEquals(1, statistics.get("tickets").get("byStatus").get("REPAIRED").asInt());
        assertEquals(1, statistics.get("tickets").get("byType").get("DAMAGED").asInt());
        assertEquals(1, statistics.get("tickets").get("byType").get("FACILITY").asInt());
        assertEquals(1, statistics.get("tickets").get("repaired").asInt());
        assertEquals(2, statistics.get("healthEvents").get("total").asInt());
        assertEquals(1, statistics.get("healthEvents").get("byStatus").get("OPEN").asInt());
        assertEquals(1, statistics.get("healthEvents").get("byStatus").get("RECOVERED").asInt());
        assertEquals(1, statistics.get("healthEvents").get("bySource").get("A").asInt());
        assertEquals(1, statistics.get("healthEvents").get("bySource").get("B").asInt());
        JsonNode sourceRecords = objectMapper.readTree((String) snapshot.get("source_records"));
        assertEquals(2, sourceRecords.get("ticketNos").size());
        assertEquals("FB-20261216-0000000000001201", sourceRecords.get("ticketNos").get(0).asText());
        assertEquals("FB-20261216-0000000000001202", sourceRecords.get("ticketNos").get(1).asText());
        assertEquals(2, sourceRecords.get("healthEventIds").size());
        assertEquals("HE-1201", sourceRecords.get("healthEventIds").get(0).asText());
        assertEquals("HE-1202", sourceRecords.get("healthEventIds").get(1).asText());
        assertEquals(0, objectMapper.readTree((String) snapshot.get("missing_data_notes")).size());

        JsonNode replay = assertSuccess(postJson(REPORTS, ADMIN_TOKEN, "r-1", TRACE_2, body), TRACE_2);
        assertEquals(reportId, replay.get("reportId").asText());
        assertEquals(1, count("report_task"));
        assertEquals(1, count("report_snapshot"));
        assertEquals(1, count("idempotency_record"));
        assertError(postJson(REPORTS, ADMIN_TOKEN, "r-1", TRACE_2,
                "{\"from\":\"2026-12-16T00:00:00Z\",\"to\":\"2026-12-17T00:00:00Z\",\"roomId\":\"B2-A303\"}"),
                409, 40901, TRACE_2);

        JsonNode fetched = assertSuccess(getJson(REPORTS + "/" + reportId, ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals(reportId, fetched.get("reportId").asText());
        assertEquals("SUCCESS", fetched.get("status").asText());
        assertNotNull(fetched.get("createdAt").asText());
        String downloadUrl = fetched.get("downloadUrl").asText();
        assertTrue(downloadUrl.startsWith(REPORTS + "/" + reportId + "/download?expires="));
        assertTrue(downloadUrl.contains("&signature="));
        assertError(getJson(REPORTS + "/" + reportId, ADMIN2_TOKEN, TRACE_1), 403, 40301, TRACE_1);
        assertError(getJson(REPORTS + "/" + reportId, STUDENT_TOKEN, TRACE_1), 403, 40301, TRACE_1);
        assertError(getJson(REPORTS + "/RPT-NOT-EXIST", ADMIN_TOKEN, TRACE_1), 404, 40401, TRACE_1);
    }

    @Test
    @DisplayName("缺失数据：无记录范围明确标注“无记录”，不编造统计")
    void missingDataIsExplicitlyMarked() throws Exception {
        insertTicket("FB-20261216-0000000000001301", "B2-A303", "DAMAGED", "PENDING", T0);
        JsonNode created = assertSuccess(postJson(REPORTS, ADMIN_TOKEN, "r-missing", TRACE_1,
                "{\"from\":\"2026-12-16T00:00:00Z\",\"to\":\"2026-12-17T00:00:00Z\",\"roomId\":\"B2-A399\"}"),
                TRACE_1);
        String reportId = created.get("reportId").asText();
        Map<String, Object> snapshot = jdbcTemplate.queryForMap(
                "SELECT snapshot_id, report_id, snapshot_at, statistics, source_records, missing_data_notes, " +
                        "snapshot_hash, created_at FROM report_snapshot WHERE report_id = ?", reportId);
        JsonNode notes = objectMapper.readTree((String) snapshot.get("missing_data_notes"));
        assertEquals(2, notes.size());
        assertTrue(notes.toString().contains("无记录"));
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT object_key FROM report_task WHERE report_id = ?", reportId);
        String documentXml = readEntry(Files.readAllBytes(Path.of("target/test-reports")
                .resolve(task.get("object_key").toString())), "word/document.xml");
        assertTrue(documentXml.contains("无记录"));
        assertTrue(documentXml.contains("缺失数据说明"));
        assertFalse(documentXml.contains("FB-20261216-0000000000001301"));
    }

    @Test
    @DisplayName("自然语言 prompt 解析：提取日期与 roomId 并生成报告，无法解析返回 400")
    void parsesPromptScope() throws Exception {
        insertTicket("FB-20261216-0000000000001401", "B2-A302", "DAMAGED", "PENDING", T0);
        assertError(postJson(REPORTS, ADMIN_TOKEN, "r-prompt-bad", TRACE_1,
                "{\"prompt\":\"请导出运营报告\"}"), 400, 40001, TRACE_1);
        JsonNode created = assertSuccess(postJson(REPORTS, ADMIN_TOKEN, "r-prompt", TRACE_1,
                "{\"prompt\":\"导出 2026-12-16 到 2026-12-17 教室 B2-A302 的报告\"}"), TRACE_1);
        String reportId = created.get("reportId").asText();
        JsonNode fetched = assertSuccess(getJson(REPORTS + "/" + reportId, ADMIN_TOKEN, TRACE_1), TRACE_1);
        assertEquals("SUCCESS", fetched.get("status").asText());
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT report_scope FROM report_task WHERE report_id = ?", reportId);
        JsonNode scope = objectMapper.readTree((String) task.get("report_scope"));
        assertEquals("B2-A302", scope.get("roomId").asText());
        assertNotNull(scope.get("from").asText());
        assertNotNull(scope.get("to").asText());
        JsonNode statistics = objectMapper.readTree((String) jdbcTemplate.queryForObject(
                "SELECT statistics FROM report_snapshot WHERE report_id = ?", String.class, reportId));
        assertEquals(1, statistics.get("tickets").get("total").asInt());
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
