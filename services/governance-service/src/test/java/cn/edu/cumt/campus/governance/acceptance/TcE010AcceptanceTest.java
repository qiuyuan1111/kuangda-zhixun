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
import org.w3c.dom.Document;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TcE010AcceptanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TC-E-010 报告生成、DOCX 可解析与源表对账验收用例")
class TcE010AcceptanceTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String REPORTS = "/api/v1/governance/reports";
    private static final Instant RANGE_FROM = Instant.parse("2026-12-16T00:00:00Z");
    private static final Instant RANGE_TO = Instant.parse("2026-12-17T00:00:00Z");
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655441301";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    TcE010AcceptanceTest(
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

    private JsonNode createReport(String idempotencyKey, String body) throws Exception {
        MockHttpServletRequestBuilder request = post(REPORTS)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("Authorization", ADMIN_TOKEN)
                .header("Idempotency-Key", idempotencyKey)
                .header("X-Trace-Id", TRACE_1);
        ResultActions result = mockMvc.perform(request);
        result.andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", TRACE_1))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        String response = result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode root = objectMapper.readTree(response);
        assertEquals(0, root.get("code").asInt());
        assertEquals("SUCCESS", root.get("data").get("status").asText());
        return root.get("data");
    }

    private Map<String, String> readZipEntries(byte[] bytes) throws Exception {
        Map<String, String> entries = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    private String documentText(String documentXml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document document = factory.newDocumentBuilder()
                .parse(new InputSource(new StringReader(documentXml)));
        assertEquals("http://schemas.openxmlformats.org/wordprocessingml/2006/main",
                document.getDocumentElement().getNamespaceURI());
        assertEquals("document", document.getDocumentElement().getLocalName());
        var nodes = document.getElementsByTagNameNS(
                "http://schemas.openxmlformats.org/wordprocessingml/2006/main", "t");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < nodes.getLength(); i++) {
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(nodes.item(i).getTextContent());
        }
        return text.toString();
    }

    private Map<String, Long> queryGroups(String sql, Object... args) {
        Map<String, Long> result = new TreeMap<>();
        jdbcTemplate.query(sql, rs -> {
            result.put(rs.getString(1), rs.getLong(2));
        }, args);
        return result;
    }

    private List<String> queryList(String sql, Object... args) {
        return jdbcTemplate.query(sql, (rs, rowNum) -> rs.getString(1), args);
    }

    private Map<String, Long> jsonCounts(JsonNode node) {
        Map<String, Long> result = new TreeMap<>();
        node.fieldNames().forEachRemaining(name -> result.put(name, node.get(name).asLong()));
        return result;
    }

    private List<String> jsonStrings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }

    private String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    @DisplayName("TC-E-010-01 报告生成与对账：统计/源记录与源表 100% 一致，DOCX 结构可解析且包含全部统计")
    void reportReconcilesWithSourceTableAndDocxIsValid() throws Exception {
        insertTicket("FB-20261216-0000000000001501", "B2-A302", "DAMAGED", "PENDING", T0);
        insertTicket("FB-20261216-0000000000001502", "B2-A302", "FACILITY", "PROCESSING", T0.plusSeconds(10));
        insertTicket("FB-20261216-0000000000001503", "B2-A302", "STATE_MISMATCH", "REPAIRED", T0.plusSeconds(20));
        insertTicket("FB-20261216-0000000000001504", "B2-A302", "DAMAGED", "CLOSED", T0.plusSeconds(30));
        insertTicket("FB-20261216-0000000000001505", "B2-A302", "FACILITY", "PENDING", T0.plusSeconds(40));
        insertTicket("FB-20261216-0000000000001506", "B2-A303", "DAMAGED", "PENDING", T0);
        insertTicket("FB-20261215-0000000000001507", "B2-A302", "DAMAGED", "PENDING",
                Instant.parse("2026-12-15T23:00:00Z"));
        insertHealthEvent("HE-1501", "A", "EXPIRED", "B2-A302", "OPEN", T0);
        insertHealthEvent("HE-1502", "B", "STREAM_LOST", "B2-A302", "RECOVERED", T0.plusSeconds(10));
        insertHealthEvent("HE-1503", "B", "INFERENCE_FAILED", "B2-A302", "OPEN", T0.plusSeconds(20));
        insertHealthEvent("HE-1504", "A", "FETCH_FAILED", "B2-A303", "OPEN", T0);
        insertHealthEvent("HE-1505", "B", "PAUSED", "B2-A302", "OPEN",
                Instant.parse("2026-12-15T23:00:00Z"));

        JsonNode created = createReport("tc10-1",
                "{\"from\":\"2026-12-16T00:00:00Z\",\"to\":\"2026-12-17T00:00:00Z\",\"roomId\":\"B2-A302\"}");
        String reportId = created.get("reportId").asText();
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT report_id, requester_id, report_scope, template_version, status, snapshot_at, object_key, " +
                        "file_hash, error_message, created_at, started_at, finished_at, version FROM report_task " +
                        "WHERE report_id = ?", reportId);
        Map<String, Object> snapshot = jdbcTemplate.queryForMap(
                "SELECT snapshot_id, report_id, snapshot_at, statistics, source_records, missing_data_notes, " +
                        "snapshot_hash, created_at FROM report_snapshot WHERE report_id = ?", reportId);
        JsonNode statistics = objectMapper.readTree((String) snapshot.get("statistics"));
        JsonNode sourceRecords = objectMapper.readTree((String) snapshot.get("source_records"));

        LocalDateTime from = LocalDateTime.ofInstant(RANGE_FROM, ZoneOffset.UTC);
        LocalDateTime to = LocalDateTime.ofInstant(RANGE_TO, ZoneOffset.UTC);
        long expectedTicketTotal = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM feedback_ticket WHERE room_id = ? AND created_at >= ? AND created_at <= ?",
                Long.class, "B2-A302", from, to);
        Map<String, Long> expectedTicketByStatus = queryGroups(
                "SELECT ticket_status, COUNT(*) FROM feedback_ticket "
                        + "WHERE room_id = ? AND created_at >= ? AND created_at <= ? GROUP BY ticket_status",
                "B2-A302", from, to);
        Map<String, Long> expectedTicketByType = queryGroups(
                "SELECT problem_type, COUNT(*) FROM feedback_ticket "
                        + "WHERE room_id = ? AND created_at >= ? AND created_at <= ? GROUP BY problem_type",
                "B2-A302", from, to);
        List<String> expectedTicketNos = queryList(
                "SELECT ticket_no FROM feedback_ticket "
                        + "WHERE room_id = ? AND created_at >= ? AND created_at <= ? ORDER BY ticket_no",
                "B2-A302", from, to);
        long expectedHealthTotal = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM health_event WHERE room_id = ? AND occurred_at >= ? AND occurred_at <= ?",
                Long.class, "B2-A302", from, to);
        Map<String, Long> expectedHealthByStatus = queryGroups(
                "SELECT status, COUNT(*) FROM health_event "
                        + "WHERE room_id = ? AND occurred_at >= ? AND occurred_at <= ? GROUP BY status",
                "B2-A302", from, to);
        Map<String, Long> expectedHealthBySource = queryGroups(
                "SELECT source_module, COUNT(*) FROM health_event "
                        + "WHERE room_id = ? AND occurred_at >= ? AND occurred_at <= ? GROUP BY source_module",
                "B2-A302", from, to);
        Map<String, Long> expectedHealthByType = queryGroups(
                "SELECT health_type, COUNT(*) FROM health_event "
                        + "WHERE room_id = ? AND occurred_at >= ? AND occurred_at <= ? GROUP BY health_type",
                "B2-A302", from, to);
        List<String> expectedEventIds = queryList(
                "SELECT event_id FROM health_event "
                        + "WHERE room_id = ? AND occurred_at >= ? AND occurred_at <= ? ORDER BY event_id",
                "B2-A302", from, to);

        assertEquals(expectedTicketTotal, statistics.get("tickets").get("total").asLong());
        assertEquals(expectedTicketByStatus, jsonCounts(statistics.get("tickets").get("byStatus")));
        assertEquals(expectedTicketByType, jsonCounts(statistics.get("tickets").get("byType")));
        assertEquals(expectedTicketByStatus.getOrDefault("REPAIRED", 0L),
                statistics.get("tickets").get("repaired").asLong());
        assertEquals(expectedHealthTotal, statistics.get("healthEvents").get("total").asLong());
        assertEquals(expectedHealthByStatus, jsonCounts(statistics.get("healthEvents").get("byStatus")));
        assertEquals(expectedHealthBySource, jsonCounts(statistics.get("healthEvents").get("bySource")));
        assertEquals(expectedHealthByType, jsonCounts(statistics.get("healthEvents").get("byType")));
        assertEquals(Set.of("FB-20261216-0000000000001501", "FB-20261216-0000000000001502",
                        "FB-20261216-0000000000001503", "FB-20261216-0000000000001504",
                        "FB-20261216-0000000000001505"),
                new HashSet<>(jsonStrings(sourceRecords.get("ticketNos"))));
        assertEquals(new HashSet<>(expectedTicketNos), new HashSet<>(jsonStrings(sourceRecords.get("ticketNos"))));
        assertEquals(Set.of("HE-1501", "HE-1502", "HE-1503"),
                new HashSet<>(jsonStrings(sourceRecords.get("healthEventIds"))));
        assertEquals(new HashSet<>(expectedEventIds), new HashSet<>(jsonStrings(sourceRecords.get("healthEventIds"))));
        assertEquals(0, objectMapper.readTree((String) snapshot.get("missing_data_notes")).size());
        assertTrue(task.get("file_hash").toString().matches("^[0-9a-f]{64}$"));
        assertTrue(snapshot.get("snapshot_hash").toString().matches("^[0-9a-f]{64}$"));

        Path docxPath = Path.of("target/test-reports").resolve(task.get("object_key").toString());
        assertTrue(Files.exists(docxPath));
        byte[] docxBytes = Files.readAllBytes(docxPath);
        assertEquals(task.get("file_hash").toString(), sha256(docxBytes));
        Map<String, String> entries = readZipEntries(docxBytes);
        assertTrue(entries.keySet().containsAll(Set.of(
                "[Content_Types].xml", "_rels/.rels", "word/document.xml")));
        String text = documentText(entries.get("word/document.xml"));
        assertTrue(text.contains(reportId));
        assertTrue(text.contains("工单总数：" + expectedTicketTotal));
        assertTrue(text.contains("健康事件总数：" + expectedHealthTotal));
        for (Map.Entry<String, Long> entry : expectedTicketByStatus.entrySet()) {
            assertTrue(text.contains("状态 " + entry.getKey() + "：" + entry.getValue()));
        }
        for (Map.Entry<String, Long> entry : expectedTicketByType.entrySet()) {
            assertTrue(text.contains("类型 " + entry.getKey() + "：" + entry.getValue()));
        }
        for (Map.Entry<String, Long> entry : expectedHealthByStatus.entrySet()) {
            assertTrue(text.contains("状态 " + entry.getKey() + "：" + entry.getValue()));
        }
        for (Map.Entry<String, Long> entry : expectedHealthBySource.entrySet()) {
            assertTrue(text.contains("来源 " + entry.getKey() + "：" + entry.getValue()));
        }
        assertTrue(text.contains("数据来源：campus_governance.feedback_ticket"));
        assertTrue(text.contains("生成时间："));
        assertFalse(text.contains("FB-20261216-0000000000001506"));
        assertFalse(text.contains("FB-20261215-0000000000001507"));
        assertFalse(text.contains("HE-1504"));
        assertFalse(text.contains("HE-1505"));
    }

    @Test
    @DisplayName("TC-E-010-02 缺失数据：无工单/无健康事件明确标注无记录，统计为 0 且不编造")
    void missingDataIsExplicitlyMarkedAndDoesNotFabricateRows() throws Exception {
        insertTicket("FB-20261216-0000000000001601", "B2-A303", "DAMAGED", "PENDING", T0);
        insertHealthEvent("HE-1601", "A", "EXPIRED", "B2-A303", "OPEN", T0);

        JsonNode empty = createReport("tc10-empty",
                "{\"from\":\"2026-12-16T00:00:00Z\",\"to\":\"2026-12-17T00:00:00Z\",\"roomId\":\"B2-A399\"}");
        String emptyId = empty.get("reportId").asText();
        Map<String, Object> emptySnapshot = jdbcTemplate.queryForMap(
                "SELECT snapshot_id, report_id, snapshot_at, statistics, source_records, missing_data_notes, " +
                        "snapshot_hash, created_at FROM report_snapshot WHERE report_id = ?", emptyId);
        JsonNode emptyStats = objectMapper.readTree((String) emptySnapshot.get("statistics"));
        assertEquals(0, emptyStats.get("tickets").get("total").asInt());
        assertEquals(0, emptyStats.get("healthEvents").get("total").asInt());
        JsonNode emptyRecords = objectMapper.readTree((String) emptySnapshot.get("source_records"));
        assertEquals(0, emptyRecords.get("ticketNos").size());
        assertEquals(0, emptyRecords.get("healthEventIds").size());
        JsonNode emptyNotes = objectMapper.readTree((String) emptySnapshot.get("missing_data_notes"));
        assertEquals(2, emptyNotes.size());
        assertTrue(emptyNotes.toString().contains("无记录"));
        assertTrue(emptyNotes.toString().contains("工单"));
        assertTrue(emptyNotes.toString().contains("健康事件"));
        Map<String, Object> emptyTask = jdbcTemplate.queryForMap(
                "SELECT object_key FROM report_task WHERE report_id = ?", emptyId);
        String emptyXml = readZipEntries(Files.readAllBytes(Path.of("target/test-reports")
                .resolve(emptyTask.get("object_key").toString()))).get("word/document.xml");
        String emptyText = documentText(emptyXml);
        assertTrue(emptyText.contains("无记录（所选范围内无工单数据）"));
        assertTrue(emptyText.contains("无记录（所选范围内无健康事件数据）"));
        assertTrue(emptyText.contains("缺失数据说明"));
        assertFalse(emptyText.contains("FB-20261216-0000000000001601"));
        assertFalse(emptyText.contains("HE-1601"));

        insertTicket("FB-20261216-0000000000001602", "B2-A302", "FACILITY", "PENDING", T0);
        JsonNode partial = createReport("tc10-partial",
                "{\"from\":\"2026-12-16T00:00:00Z\",\"to\":\"2026-12-17T00:00:00Z\",\"roomId\":\"B2-A302\"}");
        String partialId = partial.get("reportId").asText();
        Map<String, Object> partialSnapshot = jdbcTemplate.queryForMap(
                "SELECT snapshot_id, report_id, snapshot_at, statistics, source_records, missing_data_notes, " +
                        "snapshot_hash, created_at FROM report_snapshot WHERE report_id = ?", partialId);
        JsonNode partialStats = objectMapper.readTree((String) partialSnapshot.get("statistics"));
        assertEquals(1, partialStats.get("tickets").get("total").asInt());
        assertEquals(0, partialStats.get("healthEvents").get("total").asInt());
        JsonNode partialNotes = objectMapper.readTree((String) partialSnapshot.get("missing_data_notes"));
        assertEquals(1, partialNotes.size());
        assertTrue(partialNotes.get(0).asText().contains("健康事件"));
        assertTrue(partialNotes.get(0).asText().contains("无记录"));
        Map<String, Object> partialTask = jdbcTemplate.queryForMap(
                "SELECT object_key FROM report_task WHERE report_id = ?", partialId);
        String partialXml = readZipEntries(Files.readAllBytes(Path.of("target/test-reports")
                .resolve(partialTask.get("object_key").toString()))).get("word/document.xml");
        String partialText = documentText(partialXml);
        assertTrue(partialText.contains("工单总数：1"));
        assertTrue(partialText.contains("无记录（所选范围内无健康事件数据）"));
        assertFalse(partialText.contains("无记录（所选范围内无工单数据）"));
    }
}
