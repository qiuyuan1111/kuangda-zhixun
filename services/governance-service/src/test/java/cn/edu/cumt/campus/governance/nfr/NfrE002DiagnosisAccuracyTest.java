package cn.edu.cumt.campus.governance.nfr;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthRulePolicy;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NfrE002DiagnosisAccuracyTest 自动化测试类。
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("TN-E-002 系统健康诊断分类准确率 ≥95% 评测")
class NfrE002DiagnosisAccuracyTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE002DiagnosisAccuracyTest.class);

    private static final String TRACE = "550e8400-e29b-41d4-a716-446655442002";

    private final HealthDiagnosisService healthDiagnosisService;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    NfrE002DiagnosisAccuracyTest(
            HealthDiagnosisService healthDiagnosisService,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper
    ) {
        this.healthDiagnosisService = healthDiagnosisService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
    }

    private record Sample(String id, String expected, String actual) {
    }

    private static String scopeA(String buildingId, String periodPair) {
        return "{\"campus\":\"南湖校区\",\"buildingId\":\"" + buildingId + "\","
                + "\"venueCategory\":\"公用多媒体\",\"date\":\"2026-12-16\",\"periodPair\":\"" + periodPair + "\"}";
    }

    private static String scopeB(String roomId, String cameraId) {
        return "{\"roomId\":\"" + roomId + "\",\"cameraId\":\"" + cameraId + "\"}";
    }

    @Test
    @DisplayName("TN-E-002 预定义故障注入测试集（含正常样本）分类准确率 ≥95%")
    void diagnosisAccuracyMeetsTarget() throws Exception {
        HealthRulePolicy policy = healthDiagnosisService.rulePolicy();
        Instant now = Instant.now();
        List<Sample> samples = new ArrayList<>();
        Map<String, Map<String, Integer>> confusion = new LinkedHashMap<>();

        for (int i = 0; i < 20; i++) {
            Instant lastValid = now.minusSeconds(5 + i * 2L);
            boolean stale = policy.isStale(lastValid, now);
            String actual = stale ? "STALE_TIMEOUT" : "NO_EVENT";
            samples.add(new Sample("NORMAL-" + i, "NO_EVENT", actual));
        }
        for (int i = 0; i < 20; i++) {
            Instant lastValid = now.minusSeconds(95 + i * 2L);
            String actual = policy.isStale(lastValid, now) ? "STALE_TIMEOUT" : "NO_EVENT";
            samples.add(new Sample("STALE-" + i, "STALE_TIMEOUT", actual));
        }

        String[][] faultTypes = {
                {"A", "EXPIRED"},
                {"A", "FETCH_FAILED"},
                {"B", "PAUSED"},
                {"B", "STREAM_LOST"},
                {"B", "INFERENCE_FAILED"}
        };
        int seq = 0;
        for (String[] fault : faultTypes) {
            String source = fault[0];
            String healthType = fault[1];
            for (int i = 0; i < 6; i++) {
                seq++;
                String scopeKey = "nfr-e002:" + healthType + ":" + i;
                String scopeJson = "A".equals(source)
                        ? scopeA("B2", "P" + seq)
                        : scopeB("B2-A302", "cam-" + seq);
                String roomId = "A".equals(source) ? null : "B2-A302";
                HealthEvent event = healthDiagnosisService.recordSignal(new HealthSignal(
                        source, healthType, scopeKey, scopeJson, roomId, "ERROR",
                        now.minusMillis(5), now.minusMillis(5), null, TRACE)).orElseThrow();
                boolean open = "OPEN".equals(event.status()) && source.equals(event.sourceModule());
                String actual = event.healthType() + (open ? "" : "#INVALID");
                samples.add(new Sample("FAULT-" + healthType + "-" + i, healthType, actual));
            }
        }

        int correct = 0;
        List<Sample> misclassified = new ArrayList<>();
        for (Sample sample : samples) {
            String actualClass = sample.actual().replace("#INVALID", "");
            confusion.computeIfAbsent(sample.expected(), k -> new LinkedHashMap<>())
                    .merge(actualClass, 1, Integer::sum);
            if (sample.expected().equals(sample.actual())) {
                correct++;
            } else {
                misclassified.add(sample);
            }
        }
        double accuracy = (double) correct / samples.size();
        int healthFaultSamples = 20 + 20 + 30;
        assertEquals(healthFaultSamples, samples.size());
        assertEquals(30, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event", Integer.class));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-002");
        report.put("datasetSize", samples.size());
        report.put("correct", correct);
        report.put("accuracy", accuracy);
        report.put("threshold", 0.95);
        report.put("passed", accuracy >= 0.95 && misclassified.isEmpty());
        report.put("confusionMatrix", confusion);
        report.put("misclassified", misclassified);
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-002.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-002 accuracy={} correct={}/{} confusion={}", accuracy, correct, samples.size(), confusion);

        assertTrue(accuracy >= 0.95, "诊断分类准确率需 ≥95%，实际=" + accuracy);
        assertTrue(misclassified.isEmpty(), "存在错分样本: " + misclassified);
    }
}
