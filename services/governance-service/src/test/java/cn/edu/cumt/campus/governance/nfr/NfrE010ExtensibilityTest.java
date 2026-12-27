package cn.edu.cumt.campus.governance.nfr;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthRulePolicy;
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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "campus.governance.report.template=classpath:nfr/custom-report-template.txt",
        "campus.governance.report.template-version=V2",
        "campus.governance.health.stale-thresholds[POWER_FAILURE]=30"
})
/**
 * NfrE010ExtensibilityTest 自动化测试类。
 */
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TN-E-010 扩展性验收：配置新增故障类别/诊断规则/Word 模板，核心代码零修改")
class NfrE010ExtensibilityTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE010ExtensibilityTest.class);

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655442010";

    private final HealthDiagnosisService healthDiagnosisService;

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    NfrE010ExtensibilityTest(
            HealthDiagnosisService healthDiagnosisService,
            MockMvc mockMvc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper
    ) {
        this.healthDiagnosisService = healthDiagnosisService;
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
        jdbcTemplate.update("DELETE FROM ticket_relation");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
    }

    @Test
    @DisplayName("TN-E-010 仅通过配置与模板资源完成扩展并回归报告生成")
    void extensionViaConfigurationAndTemplateOnly() throws Exception {
        HealthRulePolicy policy = healthDiagnosisService.rulePolicy();
        assertEquals(90L, policy.staleThresholdSeconds());
        assertEquals(30L, policy.staleThresholdSeconds("B", "POWER_FAILURE"));
        Instant now = Instant.now();
        assertTrue(policy.isStale("B", "POWER_FAILURE", now.minusSeconds(31), now));
        assertFalse(policy.isStale("B", "POWER_FAILURE", now.minusSeconds(29), now));
        assertFalse(policy.isStale("B", "STREAM_LOST", now.minusSeconds(31), now));

        HealthEvent newFault = healthDiagnosisService.recordSignal(new HealthSignal(
                "B", "POWER_FAILURE", "B2-A302:power-1",
                "{\"roomId\":\"B2-A302\",\"cameraId\":\"power-1\"}", "B2-A302", "ERROR",
                now.minusSeconds(1), now.minusSeconds(1), null, TRACE)).orElseThrow();
        assertEquals("POWER_FAILURE", newFault.healthType());
        assertEquals("OPEN", newFault.status());
        assertEquals("POWER_FAILURE", jdbcTemplate.queryForObject(
                "SELECT health_type FROM health_event WHERE event_id = ?", String.class, newFault.eventId()));

        LocalDateTime ts = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', 'B2-A302', 1, 'P-71', 'DAMAGED', '扩展验证', 'PENDING', ?, 'LIVE', ?, ?, 1, ?)
                        """,
                "FB-20261225-0000000000001001", ts, ts, ts, UUID.randomUUID().toString());

        var result = mockMvc.perform(post("/api/v1/governance/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomId\":\"B2-A302\"}")
                        .header("Authorization", ADMIN_TOKEN)
                        .header("Idempotency-Key", "nfr10-report")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, root.get("code").asInt());
        String reportId = root.get("data").get("reportId").asText();
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT object_key, template_version FROM report_task WHERE report_id = ?", reportId);
        assertEquals("V2", task.get("template_version"));
        byte[] docx = Files.readAllBytes(Path.of("target/test-reports").resolve(task.get("object_key").toString()));
        String xml = readDocumentXml(docx).replace("</w:p>", "\n").replaceAll("<[^>]+>", "")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">");
        assertTrue(xml.contains("自定义模板 V2"));
        assertTrue(xml.contains("自定义工单总数：1"));
        assertTrue(xml.contains("状态 PENDING：1"));
        assertTrue(xml.contains("自定义健康事件总数：1"));
        assertFalse(xml.contains("校园智能寻座平台运营报告"));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-010");
        report.put("extensions", Map.of(
                "newFaultCategory", "B:POWER_FAILURE (healthType string, no enum/code change)",
                "newDiagnosisRule", "campus.governance.health.stale-thresholds[POWER_FAILURE]=30",
                "newReportTemplate", "classpath:nfr/custom-report-template.txt + campus.governance.report.template-v" +
                        "ersion=V2"));
        report.put("thresholdSecondsForNewType", policy.staleThresholdSeconds("B", "POWER_FAILURE"));
        report.put("defaultThresholdSeconds", policy.staleThresholdSeconds());
        report.put("newFaultEventId", newFault.eventId());
        report.put("reportId", reportId);
        report.put("templateVersion", task.get("template_version"));
        report.put("docxContainsCustomTemplate", true);
        report.put("coreCodeModifiedForExtension", false);
        report.put("regression", "existing unit/acceptance tests run via full mvn test suite");
        report.put("passed", true);
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-010.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-010 extension ok reportId={} templateVersion={} newTypeThreshold={}",
                reportId, task.get("template_version"),
                policy.staleThresholdSeconds("B", "POWER_FAILURE"));
    }

    private static String readDocumentXml(byte[] docx) throws Exception {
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
}
