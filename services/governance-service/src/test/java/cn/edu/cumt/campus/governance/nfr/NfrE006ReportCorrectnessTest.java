package cn.edu.cumt.campus.governance.nfr;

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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * NfrE006ReportCorrectnessTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TN-E-006 Word 报告统计数值与源表 100% 对账验收")
class NfrE006ReportCorrectnessTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE006ReportCorrectnessTest.class);

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String REPORTS = "/api/v1/governance/reports";
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655442006";
    private static final String FROM = "2026-12-16T00:00:00Z";
    private static final String TO = "2026-12-16T23:59:59.999Z";
    private static final String ROOM = "B2-A302";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    NfrE006ReportCorrectnessTest(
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
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        seedDataset();
    }

    private void insertTicket(String ticketNo, String roomId, String type, String status, Instant createdAt) {
        LocalDateTime ts = LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC);
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', ?, 1, 'P-71', ?, ?, ?, ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo, roomId, type, "对账描述-" + ticketNo, status, ts, ts, ts,
                UUID.randomUUID().toString());
    }

    private void insertHealthEvent(
            String eventId, String source, String type, String roomId, String status, Instant occurredAt
    ) {
        LocalDateTime ts = LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC);
        jdbcTemplate.update("""
                        INSERT INTO health_event
                            (event_id, source_module, health_type, scope_key, scope, room_id, severity, status,
                             occurred_at, detected_at, last_valid_at, recovered_at, trace_id, version)
                        VALUES (?, ?, ?, ?, '{}', ?, 'ERROR', ?, ?, ?, ?, ?, ?, 1)
                        """,
                eventId, source, type, eventId + ":" + roomId, roomId, status,
                ts, ts.plusSeconds(1), ts, "RECOVERED".equals(status) ? ts.plusSeconds(2) : null,
                UUID.randomUUID().toString());
    }

    private void seedDataset() {
        Instant base = Instant.parse("2026-12-16T01:00:00Z");
        String[] types = {"DAMAGED", "FACILITY", "STATE_MISMATCH"};
        String[] statuses = {"PENDING", "PROCESSING", "REPAIRED", "MANUAL_REVIEW"};
        for (int i = 0; i < 18; i++) {
            insertTicket(String.format("FB-20261216-%016d", 600000 + i), ROOM,
                    types[i % types.length], statuses[i % statuses.length], base.plusSeconds(i * 60L));
        }
        for (int i = 0; i < 3; i++) {
            insertTicket("FB-20261217-00000000006090" + i, ROOM, "DAMAGED", "PENDING",
                    Instant.parse("2026-12-17T01:00:00Z").plusSeconds(i * 60L));
        }
        for (int i = 0; i < 5; i++) {
            insertTicket("FB-20261216-0000000000610" + i, "B2-A303", "FACILITY", "PENDING",
                    base.plusSeconds(i * 60L));
        }
        String[] healthTypes = {"EXPIRED", "FETCH_FAILED", "PAUSED", "STREAM_LOST", "INFERENCE_FAILED"};
        String[] sources = {"A", "B"};
        for (int i = 0; i < 12; i++) {
            insertHealthEvent(String.format("HE-20261216-%04d", 6000 + i),
                    sources[i % sources.length], healthTypes[i % healthTypes.length], ROOM,
                    i % 2 == 0 ? "OPEN" : "RECOVERED", base.plusSeconds(i * 600L));
        }
        for (int i = 0; i < 2; i++) {
            insertHealthEvent("HE-20261217-609" + i, "A", "EXPIRED", ROOM, "OPEN",
                    Instant.parse("2026-12-17T02:00:00Z").plusSeconds(i * 60L));
        }
        for (int i = 0; i < 3; i++) {
            insertHealthEvent("HE-20261216-61" + i, "B", "STREAM_LOST", "B2-A303", "OPEN",
                    base.plusSeconds(i * 600L));
        }
    }

    private JsonNode createReport(String roomId, String key) throws Exception {
        String body = "{\"from\":\"" + FROM + "\",\"to\":\"" + TO + "\",\"roomId\":\"" + roomId + "\"}";
        var result = mockMvc.perform(post(REPORTS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("Authorization", ADMIN_TOKEN)
                        .header("Idempotency-Key", key)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, root.get("code").asInt());
        return root.get("data");
    }

    private byte[] readDocx(String reportId) throws Exception {
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT object_key, file_hash FROM report_task WHERE report_id = ?", reportId);
        Path file = Path.of("target/test-reports").resolve(task.get("object_key").toString());
        byte[] bytes = Files.readAllBytes(file);
        assertEquals(task.get("file_hash").toString(), sha256(bytes));
        return bytes;
    }

    private static String sha256(byte[] bytes) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static String documentXml(byte[] docx) throws Exception {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(docx))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if ("word/document.xml".equals(entry.getName())) {
                    return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        throw new IllegalStateException("word/document.xml missing");
    }

    private static List<String> lines(byte[] docx) throws Exception {
        String xml = documentXml(docx).replace("</w:p>", "\n").replaceAll("<[^>]+>", "");
        xml = xml.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'");
        List<String> lines = new ArrayList<>();
        for (String raw : xml.split("\\R")) {
            String line = raw.trim();
            if (!line.isEmpty()) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static int valueAfter(List<String> lines, String prefix) {
        for (String line : lines) {
            if (line.startsWith(prefix)) {
                return Integer.parseInt(line.substring(prefix.length()).trim());
            }
        }
        throw new IllegalStateException("missing line prefix " + prefix);
    }

    private static Map<String, Integer> sectionCounts(
            List<String> lines, String sectionStart, String sectionEnd, String label) {
        int start = lines.indexOf(sectionStart);
        int end = lines.indexOf(sectionEnd);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = start + 1; i < end; i++) {
            String line = lines.get(i);
            if (line.startsWith(label + " ")) {
                int sep = line.lastIndexOf('：');
                counts.put(line.substring(label.length() + 1, sep), Integer.parseInt(line.substring(sep + 1)));
            }
        }
        return counts;
    }

    private Map<String, Integer> queryCounts(String sql, Object... args) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(sql, args)) {
            result.put(row.get("k").toString(), ((Number) row.get("c")).intValue());
        }
        return result;
    }

    @Test
    @DisplayName("TN-E-006 打开 DOCX 逐项对账源表：统计数值一致率 100%，缺失范围不编造")
    void reportValuesMatchSourceTableHundredPercent() throws Exception {
        JsonNode created = createReport(ROOM, "nfr6-main");
        String reportId = created.get("reportId").asText();
        byte[] docx = readDocx(reportId);
        String xml = documentXml(docx);
        List<String> lines = lines(docx);
        LocalDateTime fromTs = LocalDateTime.ofInstant(Instant.parse(FROM), ZoneOffset.UTC);
        LocalDateTime toTs = LocalDateTime.ofInstant(Instant.parse(TO), ZoneOffset.UTC);
        String filter = " WHERE room_id = '" + ROOM + "' AND created_at >= '" + fromTs + "'"
                + " AND created_at <= '" + toTs + "'";

        Map<String, Integer> expectedTicketStatus = queryCounts(
                "SELECT ticket_status AS k, COUNT(*) AS c FROM feedback_ticket" + filter + " GROUP BY ticket_status");
        Map<String, Integer> expectedTicketType = queryCounts(
                "SELECT problem_type AS k, COUNT(*) AS c FROM feedback_ticket" + filter + " GROUP BY problem_type");
        int expectedTicketTotal = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM feedback_ticket" + filter, Integer.class);
        Map<String, Integer> expectedHealthStatus = queryCounts(
                "SELECT status AS k, COUNT(*) AS c FROM health_event WHERE room_id = '" + ROOM
                        + "' AND occurred_at >= ? AND occurred_at <= ? GROUP BY status", fromTs, toTs);
        Map<String, Integer> expectedHealthSource = queryCounts(
                "SELECT source_module AS k, COUNT(*) AS c FROM health_event WHERE room_id = '" + ROOM
                        + "' AND occurred_at >= ? AND occurred_at <= ? GROUP BY source_module", fromTs, toTs);
        Map<String, Integer> expectedHealthType = queryCounts(
                "SELECT health_type AS k, COUNT(*) AS c FROM health_event WHERE room_id = '" + ROOM
                        + "' AND occurred_at >= ? AND occurred_at <= ? GROUP BY health_type", fromTs, toTs);
        int expectedHealthTotal = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM health_event WHERE room_id = ? AND occurred_at >= ? AND occurred_at <= ?",
                Integer.class, ROOM, fromTs, toTs);

        List<Map<String, Object>> checks = new ArrayList<>();
        List<String> mismatches = new ArrayList<>();
        check(checks, mismatches, "报告标题", xml.contains("校园智能寻座平台运营报告"), true);
        check(checks, mismatches, "报告编号", lines.contains("报告编号：" + reportId), true);
        check(checks, mismatches, "工单总数", valueAfter(lines, "工单总数："), expectedTicketTotal);
        check(checks, mismatches, "工单状态分布",
                sectionCounts(lines, "一、工单统计", "二、健康事件统计", "状态"), expectedTicketStatus);
        check(checks, mismatches, "工单类型分布",
                sectionCounts(lines, "一、工单统计", "二、健康事件统计", "类型"), expectedTicketType);
        check(checks, mismatches, "已修复工单数", valueAfter(lines, "已修复工单数："),
                expectedTicketStatus.getOrDefault("REPAIRED", 0));
        check(checks, mismatches, "健康事件总数", valueAfter(lines, "健康事件总数："), expectedHealthTotal);
        check(checks, mismatches, "健康事件状态分布",
                sectionCounts(lines, "二、健康事件统计", "三、缺失数据说明", "状态"), expectedHealthStatus);
        check(checks, mismatches, "健康事件来源分布",
                sectionCounts(lines, "二、健康事件统计", "三、缺失数据说明", "来源"), expectedHealthSource);
        check(checks, mismatches, "健康事件类型分布",
                sectionCounts(lines, "二、健康事件统计", "三、缺失数据说明", "类型"), expectedHealthType);
        check(checks, mismatches, "有数据时不输出缺失记录",
                lines.contains("无缺失数据说明"), true);
        check(checks, mismatches, "不泄露范围外工单", xml.contains("FB-20261217-"), false);
        check(checks, mismatches, "不泄露其他教室工单", xml.contains("0610"), false);
        check(checks, mismatches, "不泄露范围外健康事件", xml.contains("HE-20261217-"), false);
        check(checks, mismatches, "不编造诊断结论", xml.contains("诊断结论：") || xml.contains("建议："), false);

        Map<String, Object> snapshot = objectMapper.readValue(jdbcTemplate.queryForObject(
                "SELECT statistics FROM report_snapshot WHERE report_id = ?", String.class, reportId), Map.class);
        JsonNode statistics = objectMapper.valueToTree(snapshot);
        check(checks, mismatches, "快照工单总数", statistics.get("tickets").get("total").asInt(), expectedTicketTotal);
        check(checks, mismatches, "快照健康事件总数", statistics.get("healthEvents").get("total").asInt(), expectedHealthTotal);
        check(checks, mismatches, "快照工单状态分布",
                objectMapper.convertValue(statistics.get("tickets").get("byStatus"), Map.class), expectedTicketStatus);
        check(checks, mismatches, "快照健康事件类型分布",
                objectMapper.convertValue(statistics.get("healthEvents").get("byType"), Map.class), expectedHealthType);

        JsonNode emptyCreated = createReport("NO-SUCH-ROOM", "nfr6-empty");
        byte[] emptyDocx = readDocx(emptyCreated.get("reportId").asText());
        List<String> emptyLines = lines(emptyDocx);
        String emptyXml = documentXml(emptyDocx);
        check(checks, mismatches, "空范围工单总数", valueAfter(emptyLines, "工单总数："), 0);
        check(checks, mismatches, "空范围健康事件总数", valueAfter(emptyLines, "健康事件总数："), 0);
        check(checks, mismatches, "空范围工单缺失标注",
                emptyLines.contains("无记录（所选范围内无工单数据）"), true);
        check(checks, mismatches, "空范围健康事件缺失标注",
                emptyLines.contains("无记录（所选范围内无健康事件数据）"), true);
        check(checks, mismatches, "空范围不编造内容",
                emptyXml.contains("FB-") || emptyXml.contains("HE-"), false);

        int matched = checks.size() - mismatches.size();
        double rate = (double) matched / checks.size();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-006");
        report.put("reportId", reportId);
        report.put("docxSha256", sha256(docx));
        report.put("checkItems", checks.size());
        report.put("matched", matched);
        report.put("consistencyRate", rate);
        report.put("mismatches", mismatches);
        report.put("checks", checks);
        report.put("passed", mismatches.isEmpty());
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-006.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-006 checked={} matched={} rate={}", checks.size(), matched, rate);

        assertTrue(mismatches.isEmpty(), "对账不一致: " + mismatches);
        assertEquals(1.0, rate);
    }

    private static void check(
            List<Map<String, Object>> checks,
            List<String> mismatches,
            String item,
            Object actual,
            Object expected
    ) {
        boolean match = java.util.Objects.equals(actual, expected);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("item", item);
        row.put("reportValue", actual);
        row.put("sourceValue", expected);
        row.put("match", match);
        checks.add(row);
        if (!match) {
            mismatches.add(item + ": report=" + actual + " source=" + expected);
        }
    }
}
