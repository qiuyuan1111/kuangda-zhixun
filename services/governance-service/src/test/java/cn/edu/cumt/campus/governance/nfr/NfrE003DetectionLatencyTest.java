package cn.edu.cumt.campus.governance.nfr;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthSignal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NfrE003DetectionLatencyTest 自动化测试类。
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("TN-E-003 故障发现时效 ≤10 秒验收")
class NfrE003DetectionLatencyTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE003DetectionLatencyTest.class);

    private static final String TRACE = "550e8400-e29b-41d4-a716-446655442003";
    private static final long MAX_LATENCY_MS = 10_000L;

    private final HealthDiagnosisService healthDiagnosisService;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final Clock clock;

    @Autowired
    NfrE003DetectionLatencyTest(
            HealthDiagnosisService healthDiagnosisService,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.healthDiagnosisService = healthDiagnosisService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
    }

    private static String scopeA(String buildingId, String period) {
        return "{\"campus\":\"南湖校区\",\"buildingId\":\"" + buildingId + "\","
                + "\"venueCategory\":\"公用多媒体\",\"date\":\"2026-12-16\",\"periodPair\":\"" + period + "\"}";
    }

    private static String scopeB(String roomId, String cameraId) {
        return "{\"roomId\":\"" + roomId + "\",\"cameraId\":\"" + cameraId + "\"}";
    }

    @Test
    @DisplayName("TN-E-003 四类故障注入各重复 3 次，健康事件生成耗时 ≤10 秒")
    void faultDetectionLatencyWithinTenSeconds() throws Exception {
        String[][] faults = {
                {"A", "EXPIRED"},
                {"A", "FETCH_FAILED"},
                {"B", "STREAM_LOST"},
                {"B", "INFERENCE_FAILED"}
        };
        long[] delays = {200L, 800L, 1500L};
        List<Map<String, Object>> rows = new ArrayList<>();
        long maxTotal = 0L;
        long maxLocal = 0L;
        for (String[] fault : faults) {
            String source = fault[0];
            String type = fault[1];
            for (int i = 0; i < delays.length; i++) {
                String scopeKey = "nfr-e003:" + type + ":" + i;
                String scopeJson = "A".equals(source)
                        ? scopeA("B2", "Q" + i)
                        : scopeB("B2-A302", "cam-" + type + "-" + i);
                String roomId = "A".equals(source) ? null : "B2-A302";
                Instant occurredAt = clock.instant().minusMillis(delays[i]);
                long startNanos = System.nanoTime();
                HealthEvent event = healthDiagnosisService.recordSignal(new HealthSignal(
                        source, type, scopeKey, scopeJson, roomId, "ERROR",
                        occurredAt, occurredAt, null, TRACE)).orElseThrow();
                long localMs = (System.nanoTime() - startNanos) / 1_000_000L;
                long totalMs = Duration.between(occurredAt, event.detectedAt()).toMillis();
                int detectLogs = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM health_event_log WHERE event_id = ? AND action = 'DETECT'",
                        Integer.class, event.eventId());
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("sourceModule", source);
                row.put("healthType", type);
                row.put("repeat", i + 1);
                row.put("faultOccurredAt", occurredAt.toString());
                row.put("detectedAt", event.detectedAt().toString());
                row.put("totalLatencyMs", totalMs);
                row.put("localProcessingMs", localMs);
                row.put("detectLogs", detectLogs);
                row.put("withinTenSeconds", totalMs <= MAX_LATENCY_MS && localMs <= MAX_LATENCY_MS);
                rows.add(row);
                maxTotal = Math.max(maxTotal, totalMs);
                maxLocal = Math.max(maxLocal, localMs);
                assertEquals(1, detectLogs);
                assertEquals("OPEN", event.status());
                assertEquals(type, event.healthType());
                assertTrue(totalMs <= MAX_LATENCY_MS, "故障发现总耗时需 ≤10s，实际=" + totalMs);
                assertTrue(localMs <= MAX_LATENCY_MS, "E 本地处理耗时需 ≤10s，实际=" + localMs);
            }
        }
        assertEquals(12, rows.size());
        assertEquals(12, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event", Integer.class));
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-003");
        report.put("thresholdMs", MAX_LATENCY_MS);
        report.put("cases", rows.size());
        report.put("maxTotalLatencyMs", maxTotal);
        report.put("maxLocalProcessingMs", maxLocal);
        report.put("allWithinThreshold", rows.stream().allMatch(r -> Boolean.TRUE.equals(r.get("withinTenSeconds"))));
        report.put("rows", rows);
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-003.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-003 cases={} maxTotalMs={} maxLocalMs={}", rows.size(), maxTotal, maxLocal);
    }
}
