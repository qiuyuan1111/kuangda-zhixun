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
import org.springframework.test.web.servlet.MvcResult;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "campus.governance.report.async-enabled=true",
        "campus.governance.report.storage-dir=target/test-reports-async",
        "campus.governance.report.download-secret=async-integration-download-secret",
        "campus.governance.report.download-base-url=http://127.0.0.1:8085",
        "campus.governance.report.download-ttl=PT5M",
        "campus.governance.report.recovery-interval-ms=600000"
})
/**
 * ReportAsyncDownloadIntegrationTest 自动化测试类。
 */
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("FR-E-010 异步报告 worker 与 IF-E-07c 短期签名下载验收")
class ReportAsyncDownloadIntegrationTest {

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String ADMIN2_TOKEN = "Bearer test-governance-admin2-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String REPORTS = "/api/v1/governance/reports";
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655441230";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    ReportAsyncDownloadIntegrationTest(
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
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM health_event");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES ('FB-20261216-0000000000012301', 'stu-001', 'B2-A302', 1, 'P-1', 'DAMAGED',
                                '异步报告测试', 'PENDING', ?, 'LIVE', ?, ?, 1, ?)
                        """,
                LocalDateTime.ofInstant(T0.minusSeconds(300), ZoneOffset.UTC),
                LocalDateTime.ofInstant(T0, ZoneOffset.UTC),
                LocalDateTime.ofInstant(T0, ZoneOffset.UTC),
                UUID.randomUUID().toString());
    }

    private JsonNode postReport(String key) throws Exception {
        MvcResult result = mockMvc.perform(post(REPORTS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"from\":\"2026-12-16T00:00:00Z\",\"to\":\"2026-12-17T00:00:00Z\"," +
                                "\"roomId\":\"B2-A302\"}")
                        .header("Authorization", ADMIN_TOKEN)
                        .header("Idempotency-Key", key)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn();
        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, root.get("code").asInt());
        return root.get("data");
    }

    private JsonNode waitTerminal(String reportId) throws Exception {
        JsonNode data = null;
        for (int i = 0; i < 100; i++) {
            MvcResult result = mockMvc.perform(get(REPORTS + "/" + reportId)
                            .header("Authorization", ADMIN_TOKEN)
                            .header("X-Trace-Id", TRACE))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
            data = root.get("data");
            String status = data.get("status").asText();
            if ("SUCCESS".equals(status) || "FAILED".equals(status)) {
                return data;
            }
            Thread.sleep(50L);
        }
        return data;
    }

    @Test
    @DisplayName("POST 异步返回 PENDING，worker 生成快照与 DOCX；GET 成功返回短期链接且下载再次鉴权")
    void asyncWorkerGeneratesReportAndSignedDownloadWorks() throws Exception {
        JsonNode created = postReport("async-download-1");
        assertEquals(3, created.size());
        assertEquals("PENDING", created.get("status").asText());
        assertNotNull(created.get("createdAt").asText());
        assertFalse(created.has("downloadUrl"));
        String reportId = created.get("reportId").asText();

        // 幂等重放返回原 PENDING 结果，不重复入队
        JsonNode replay = postReport("async-download-1");
        assertEquals(reportId, replay.get("reportId").asText());
        assertEquals("PENDING", replay.get("status").asText());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM report_task", Integer.class));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM idempotency_record", Integer.class));

        JsonNode fetched = waitTerminal(reportId);
        assertEquals("SUCCESS", fetched.get("status").asText());
        String downloadUrl = fetched.get("downloadUrl").asText();
        assertTrue(downloadUrl.startsWith("http://127.0.0.1:8085" + REPORTS + "/" + reportId + "/download?"));
        assertTrue(downloadUrl.contains("expires="));
        assertTrue(downloadUrl.contains("signature="));

        java.util.Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT status, object_key, file_hash, snapshot_at, started_at, finished_at FROM report_task WHERE " +
                        "report_id = ?",
                reportId);
        assertEquals("SUCCESS", task.get("status"));
        assertNotNull(task.get("snapshot_at"));
        assertNotNull(task.get("started_at"));
        assertNotNull(task.get("finished_at"));
        Path file = Path.of("target/test-reports-async").resolve(task.get("object_key").toString());
        assertTrue(Files.exists(file));
        byte[] stored = Files.readAllBytes(file);
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(stored)),
                task.get("file_hash"));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM report_snapshot WHERE report_id = ?", Integer.class, reportId));

        URI uri = URI.create(downloadUrl);
        String pathAndQuery = uri.getRawPath() + "?" + uri.getRawQuery();
        MvcResult download = mockMvc.perform(get(pathAndQuery)
                        .header("Authorization", ADMIN_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"" + reportId + ".docx\""))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(content().contentType(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .andReturn();
        assertSingleTraceHeader(download);
        byte[] downloaded = download.getResponse().getContentAsByteArray();
        assertArrayEquals(stored, downloaded);

        // 下载时再次鉴权：无令牌/学生/其他管理员/篡改签名/过期均拒绝
        assertSingleTraceHeader(mockMvc.perform(get(pathAndQuery).header("X-Trace-Id", TRACE))
                .andExpect(status().isUnauthorized()).andReturn());
        assertSingleTraceHeader(mockMvc.perform(get(pathAndQuery).header("Authorization", STUDENT_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isForbidden()).andReturn());
        assertSingleTraceHeader(mockMvc.perform(get(pathAndQuery).header("Authorization", ADMIN2_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isForbidden()).andReturn());
        String tampered = pathAndQuery.replaceAll("signature=([0-9a-f])", "signature=0");
        if (tampered.equals(pathAndQuery)) {
            tampered = pathAndQuery.substring(0, pathAndQuery.length() - 1)
                    + (pathAndQuery.endsWith("0") ? "1" : "0");
        }
        assertSingleTraceHeader(mockMvc.perform(get(tampered).header("Authorization", ADMIN_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isForbidden()).andReturn());
        assertSingleTraceHeader(mockMvc.perform(get(uri.getRawPath() + "?expires=1&signature=" + "0".repeat(64))
                        .header("Authorization", ADMIN_TOKEN).header("X-Trace-Id", TRACE))
                .andExpect(status().isForbidden()).andReturn());
        assertSingleTraceHeader(mockMvc.perform(get(uri.getRawPath()).header("Authorization", ADMIN_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isBadRequest()).andReturn());
        assertSingleTraceHeader(mockMvc.perform(get(REPORTS + "/" + reportId + "/download"
                        + "?expires=9999999999&signature=x")
                        .header("Authorization", ADMIN_TOKEN).header("X-Trace-Id", TRACE))
                .andExpect(status().isForbidden()).andReturn());
        assertSingleTraceHeader(mockMvc.perform(get("/api/v1/governance/reports/RPT-MISSING/download"
                        + "?expires=9999999999&signature=" + "0".repeat(64))
                        .header("Authorization", ADMIN_TOKEN).header("X-Trace-Id", TRACE))
                .andExpect(status().isNotFound()).andReturn());

        jdbcTemplate.update("""
                        INSERT INTO report_task
                            (report_id, requester_id, report_scope, template_version, status, created_at, version)
                        VALUES ('RPT-CONFLICT-1', 'gov-admin-001', '{}', 'v1', 'PENDING', ?, 1)
                        """,
                LocalDateTime.ofInstant(T0, ZoneOffset.UTC));
        assertSingleTraceHeader(mockMvc.perform(get(REPORTS + "/RPT-CONFLICT-1/download"
                        + "?expires=9999999999&signature=" + "0".repeat(64))
                        .header("Authorization", ADMIN_TOKEN).header("X-Trace-Id", TRACE))
                .andExpect(status().isConflict()).andReturn());
    }

    private void assertSingleTraceHeader(MvcResult result) {
        var traceHeaders = result.getResponse().getHeaders("X-Trace-Id");
        assertEquals(1, traceHeaders.size());
        assertEquals(TRACE, traceHeaders.get(0));
    }
}
