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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * NfrE005ReportPerformanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TN-E-005 1000 条工单与健康事件报告导出 ≤10 秒验收")
class NfrE005ReportPerformanceTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE005ReportPerformanceTest.class);

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String REPORTS = "/api/v1/governance/reports";
    private static final Instant BASE = Instant.parse("2026-12-16T00:00:00Z");
    private static final long MAX_REPORT_MS = 10_000L;
    private static final int ROUNDS = 5;

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    NfrE005ReportPerformanceTest(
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

    private void seedDataset() {
        List<Object[]> tickets = new ArrayList<>();
        String[] rooms = {"B2-A302", "B2-A303", "B1-A101", "B3-B102", "B4-C104"};
        String[] types = {"DAMAGED", "FACILITY", "STATE_MISMATCH"};
        String[] statuses = {"PENDING", "PROCESSING", "REPAIRED", "MANUAL_REVIEW"};
        for (int i = 0; i < 1000; i++) {
            Instant createdAt = BASE.plusSeconds(i);
            LocalDateTime ts = LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC);
            tickets.add(new Object[]{
                    String.format("FB-20261216-%016d", 100000 + i),
                    "stu-001",
                    rooms[i % rooms.length],
                    1L,
                    "P-" + (i % 80),
                    types[i % types.length],
                    "性能数据集工单-" + i,
                    statuses[i % statuses.length],
                    ts,
                    "LIVE",
                    ts,
                    ts,
                    java.util.UUID.randomUUID().toString()
            });
        }
        jdbcTemplate.batchUpdate("""
                INSERT INTO feedback_ticket
                    (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                     ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
                """, tickets);

        List<Object[]> events = new ArrayList<>();
        String[] sources = {"A", "B"};
        String[] healthTypes = {"EXPIRED", "FETCH_FAILED", "PAUSED", "STREAM_LOST", "INFERENCE_FAILED"};
        String[] eventStatuses = {"OPEN", "RECOVERED"};
        for (int i = 0; i < 1000; i++) {
            Instant occurredAt = BASE.plusSeconds(i);
            LocalDateTime ts = LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC);
            String status = eventStatuses[i % eventStatuses.length];
            events.add(new Object[]{
                    String.format("HE-20261216-%04d", i),
                    sources[i % sources.length],
                    healthTypes[i % healthTypes.length],
                    "scope:perf:" + i,
                    "{\"scopeIndex\":" + i + "}",
                    rooms[i % rooms.length],
                    "ERROR",
                    status,
                    ts,
                    ts.plusSeconds(1),
                    ts,
                    "RECOVERED".equals(status) ? ts.plusSeconds(2) : null,
                    java.util.UUID.randomUUID().toString()
            });
        }
        jdbcTemplate.batchUpdate("""
                INSERT INTO health_event
                    (event_id, source_module, health_type, scope_key, scope, room_id, severity, status,
                     occurred_at, detected_at, last_valid_at, recovered_at, trace_id, version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                """, events);
    }

    @Test
    @DisplayName("TN-E-005 1000 条工单+1000 条健康事件重复导出 5 次，每次耗时 ≤10 秒")
    void reportExportWithinTenSeconds() throws Exception {
        List<Long> durations = new ArrayList<>();
        List<Map<String, Object>> rounds = new ArrayList<>();
        String body = "{\"from\":\"2026-12-16T00:00:00Z\",\"to\":\"2026-12-16T23:59:59.999Z\"}";
        for (int i = 0; i < ROUNDS; i++) {
            long start = System.nanoTime();
            var result = mockMvc.perform(post(REPORTS)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body)
                            .header("Authorization", ADMIN_TOKEN)
                            .header("Idempotency-Key", "nfr5-round-" + i)
                            .header("X-Trace-Id", "550e8400-e29b-41d4-a716-446655442005"))
                    .andExpect(status().isOk())
                    .andReturn();
            long durationMs = (System.nanoTime() - start) / 1_000_000L;
            JsonNode root = objectMapper.readTree(
                    result.getResponse().getContentAsString(StandardCharsets.UTF_8));
            assertEquals(0, root.get("code").asInt());
            assertEquals("SUCCESS", root.get("data").get("status").asText());
            String reportId = root.get("data").get("reportId").asText();
            Map<String, Object> task = jdbcTemplate.queryForMap(
                    "SELECT object_key, file_hash FROM report_task WHERE report_id = ?", reportId);
            Path file = Path.of("target/test-reports").resolve(task.get("object_key").toString());
            long fileSize = Files.size(file);
            assertTrue(fileSize > 0);
            assertTrue(task.get("file_hash").toString().matches("^[0-9a-f]{64}$"));
            durations.add(durationMs);
            Map<String, Object> round = new LinkedHashMap<>();
            round.put("round", i + 1);
            round.put("reportId", reportId);
            round.put("durationMs", durationMs);
            round.put("docxBytes", fileSize);
            round.put("withinThreshold", durationMs <= MAX_REPORT_MS);
            rounds.add(round);
            assertTrue(durationMs <= MAX_REPORT_MS, "报告导出耗时需 ≤10s，实际=" + durationMs);
        }
        List<Long> sorted = new ArrayList<>(durations);
        Collections.sort(sorted);
        long avg = Math.round(durations.stream().mapToLong(Long::longValue).average().orElse(0));
        long p95 = sorted.get((int) Math.ceil(sorted.size() * 0.95) - 1);
        long max = sorted.get(sorted.size() - 1);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-005");
        report.put("ticketCount", 1000);
        report.put("healthEventCount", 1000);
        report.put("rounds", ROUNDS);
        report.put("thresholdMs", MAX_REPORT_MS);
        report.put("avgMs", avg);
        report.put("p95Ms", p95);
        report.put("maxMs", max);
        report.put("passed", max <= MAX_REPORT_MS);
        report.put("environment", "Windows local host; Spring Boot test context; H2 in-memory (MODE=MySQL); JDK 21; " +
                "fixed storage target/test-reports");
        report.put("details", rounds);
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-005.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-005 avgMs={} p95Ms={} maxMs={} durations={}", avg, p95, max, durations);
    }
}
