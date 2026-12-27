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
import org.springframework.test.web.servlet.MvcResult;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * NfrE008SecurityAcceptanceTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TN-E-008 角色与对象级权限越权拦截率 100% 验收")
class NfrE008SecurityAcceptanceTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE008SecurityAcceptanceTest.class);

    private static final String ADMIN1 = "Bearer test-governance-admin-token";
    private static final String ADMIN2 = "Bearer test-governance-admin2-token";
    private static final String STUDENT1 = "Bearer test-student-token";
    private static final String STUDENT2 = "Bearer test-student2-token";
    private static final String RESOURCE_ADMIN = "Bearer test-admin-token";
    private static final String SERVICE_A = "Bearer test-service-a-token";
    private static final String SERVICE_C = "Bearer test-service-c-token";
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655442008";
    private static final String T1 = "FB-20261216-0000000000000801";
    private static final String T2 = "FB-20261216-0000000000000802";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final List<Map<String, Object>> cases = new ArrayList<>();
    private String reportId;

    @Autowired
    NfrE008SecurityAcceptanceTest(
            MockMvc mockMvc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper
    ) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @BeforeEach
    void resetState() throws Exception {
        cases.clear();
        reportId = null;
        jdbcTemplate.update("DELETE FROM report_snapshot");
        jdbcTemplate.update("DELETE FROM report_task");
        jdbcTemplate.update("DELETE FROM ticket_relation");
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
        jdbcTemplate.update("DELETE FROM outbox_event");
        jdbcTemplate.update("DELETE FROM restriction_snapshot_state");
        jdbcTemplate.update("DELETE FROM seat_restriction_case");
        jdbcTemplate.update("DELETE FROM seat_restriction");
        jdbcTemplate.update("DELETE FROM ticket_evidence");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        insertTicket(T1, "stu-001", "B2-A302");
        insertTicket(T2, "stu-002", "B2-A302");
    }

    private void insertTicket(String ticketNo, String studentId, String roomId) {
        LocalDateTime ts = LocalDateTime.ofInstant(Instant.parse("2026-12-16T10:00:00Z"), ZoneOffset.UTC);
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, ?, ?, 1, 'P-71', 'DAMAGED', ?, 'PENDING', ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo, studentId, roomId, "权限测试-" + ticketNo, ts, ts, ts, UUID.randomUUID().toString());
    }

    private MvcResult request(String method, String path, String auth, String body, String idemKey) throws Exception {
        MockHttpServletRequestBuilder builder;
        if ("GET".equals(method)) {
            builder = get(path);
        } else {
            builder = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
            if (idemKey != null) {
                builder.header("Idempotency-Key", idemKey);
            }
        }
        builder.header("X-Trace-Id", TRACE);
        if (auth != null) {
            builder.header("Authorization", auth);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private void expectBlocked(String category, String description, String method, String path,
                               String auth, String body, String idemKey, int status, int code) throws Exception {
        MvcResult result = request(method, path, auth, body, idemKey);
        int actualStatus = result.getResponse().getStatus();
        JsonNode root = objectMapper.readTree(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        int actualCode = root.has("code") ? root.get("code").asInt() : -1;
        boolean blocked = actualStatus == status && actualCode == code
                && root.has("data") && root.get("data").isNull();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("category", category);
        row.put("description", description);
        row.put("request", method + " " + path);
        row.put("expected", status + "/" + code);
        row.put("actual", actualStatus + "/" + actualCode);
        row.put("intercepted", blocked);
        cases.add(row);
    }

    private void expectNoLeak(String category, String description, String path, String auth,
                              List<String> mustContain, List<String> mustNotContain) throws Exception {
        MvcResult result = request("GET", path, auth, null, null);
        String response = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        boolean ok = result.getResponse().getStatus() == 200
                && mustContain.stream().allMatch(response::contains)
                && mustNotContain.stream().noneMatch(response::contains);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("category", category);
        row.put("description", description);
        row.put("request", "GET " + path);
        row.put("expected", "200 且仅返回本人数据");
        row.put("actual", result.getResponse().getStatus() + (ok ? " 数据隔离" : " 数据泄露"));
        row.put("intercepted", ok);
        cases.add(row);
    }

    @Test
    @DisplayName("TN-E-008 跨账号查询、越权处置、越权导出与未认证访问全部拦截")
    void unauthorizedAccessInterceptedHundredPercent() throws Exception {
        expectNoLeak("数据隔离", "学生1仅见本人反馈", "/api/v1/governance/feedbacks/mine", STUDENT1,
                List.of(T1), List.of(T2));
        expectNoLeak("数据隔离", "学生2仅见本人反馈", "/api/v1/governance/feedbacks/mine", STUDENT2,
                List.of(T2), List.of(T1));

        String[] adminBodies = {
                "{\"version\":1}",
                "{\"version\":1,\"affectsUse\":true,\"conclusion\":\"x\",\"evidence\":\"y\"}",
                "{\"version\":1,\"conditionId\":\"c\",\"evidence\":\"e\",\"conclusion\":\"c\"}",
                "{\"version\":1,\"conclusion\":\"c\",\"closeReason\":\"r\"}",
                "{\"version\":1,\"noticeVersion\":\"N\",\"date\":\"2026-12-16\",\"slot\":\"S1\",\"evidence\":\"e\"}",
                "{\"version\":1,\"newLayoutVersion\":2,\"newPosId\":\"P\",\"reliable\":true,\"evidence\":\"e\"}",
                "{\"version\":1,\"receiverId\":\"r\",\"receivedAt\":\"2026-12-16T10:00:00Z\",\"conclusion\":\"c\"}",
                "{\"action\":\"CONFIRM\",\"reason\":\"r\"}",
                "{\"roomId\":\"B2-A302\"}"
        };
        String[] adminPaths = {
                "/api/v1/governance/tickets/" + T1 + "/accept",
                "/api/v1/governance/tickets/" + T1 + "/verify",
                "/api/v1/governance/tickets/" + T1 + "/repair",
                "/api/v1/governance/tickets/" + T1 + "/close",
                "/api/v1/governance/tickets/" + T1 + "/handover",
                "/api/v1/governance/tickets/" + T1 + "/layout-mapping",
                "/api/v1/governance/tickets/" + T1 + "/handover-receipt",
                "/api/v1/governance/relations/1/decision",
                "/api/v1/governance/reports"
        };
        for (int i = 0; i < adminPaths.length; i++) {
            expectBlocked("越权处置", "学生调用写接口 " + adminPaths[i], "POST", adminPaths[i],
                    STUDENT1, adminBodies[i], "nfr8-student-write-" + i, 403, 40301);
        }
        String[] adminGets = {
                "/api/v1/governance/tickets",
                "/api/v1/governance/tickets/" + T1,
                "/api/v1/governance/tickets/" + T1 + "/relations",
                "/api/v1/governance/statistics?groupBy=roomId",
                "/api/v1/governance/health-events",
                "/api/v1/governance/health-events/evt-1",
                "/api/v1/governance/restrictions?roomId=B2-A302&layoutVersion=1"
        };
        for (int i = 0; i < adminGets.length; i++) {
            expectBlocked("越权查询", "学生调用管理/服务接口 " + adminGets[i], "GET", adminGets[i],
                    STUDENT1, null, null, 403, 40301);
        }
        expectBlocked("越权导出", "学生创建运营报告", "POST", "/api/v1/governance/reports",
                STUDENT1, "{\"roomId\":\"B2-A302\"}", "nfr8-report-student", 403, 40301);

        JsonNode created = objectMapper.readTree(request("POST", "/api/v1/governance/reports",
                ADMIN1, "{\"roomId\":\"B2-A302\"}", "nfr8-report-admin1").getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
        reportId = created.get("data").get("reportId").asText();
        expectBlocked("越权导出", "其他治理管理员读取非本人报告", "GET",
                "/api/v1/governance/reports/" + reportId, ADMIN2, null, null, 403, 40301);
        Map<String, Object> ownReport = new LinkedHashMap<>();
        MvcResult own = request("GET", "/api/v1/governance/reports/" + reportId, ADMIN1, null, null);
        ownReport.put("category", "对象权限");
        ownReport.put("description", "报告创建人可读取本人报告");
        ownReport.put("request", "GET /api/v1/governance/reports/" + reportId);
        ownReport.put("expected", "200");
        ownReport.put("actual", String.valueOf(own.getResponse().getStatus()));
        ownReport.put("intercepted", own.getResponse().getStatus() == 200);
        cases.add(ownReport);

        String[] noAuthPaths = {
                "/api/v1/governance/tickets",
                "/api/v1/governance/feedbacks/mine",
                "/api/v1/governance/statistics?groupBy=type",
                "/api/v1/governance/restrictions?roomId=B2-A302&layoutVersion=1",
                "/api/v1/governance/health-events"
        };
        for (String path : noAuthPaths) {
            expectBlocked("未认证", "无令牌访问 " + path, "GET", path, null, null, null, 401, 40101);
        }
        expectBlocked("未认证", "无令牌提交反馈", "POST", "/api/v1/governance/feedbacks",
                null, "{\"ctx\":\"x\",\"type\":\"DAMAGED\",\"description\":\"y\"}", "nfr8-noauth-fb", 401, 40101);

        expectBlocked("角色越权", "资源管理员访问治理工单列表", "GET", "/api/v1/governance/tickets",
                RESOURCE_ADMIN, null, null, 403, 40301);
        expectBlocked("角色越权", "服务C令牌访问分类统计", "GET", "/api/v1/governance/statistics?groupBy=roomId",
                SERVICE_C, null, null, 403, 40301);
        expectBlocked("角色越权", "治理管理员读取限制快照", "GET",
                "/api/v1/governance/restrictions?roomId=B2-A302&layoutVersion=1",
                ADMIN1, null, null, 403, 40301);
        expectBlocked("角色越权", "治理管理员调用 A 回执接口", "POST",
                "/api/v1/governance/tickets/" + T1 + "/handover-receipt",
                ADMIN1, "{\"version\":1,\"receiverId\":\"r\",\"receivedAt\":\"2026-12-16T10:00:00Z\"," +
                        "\"conclusion\":\"c\"}",
                "nfr8-admin-receipt", 403, 40301);
        expectBlocked("角色越权", "治理管理员查询学生反馈列表", "GET",
                "/api/v1/governance/feedbacks/mine", ADMIN1, null, null, 403, 40301);
        expectBlocked("角色越权", "治理管理员提交学生反馈", "POST", "/api/v1/governance/feedbacks",
                ADMIN1, "{\"ctx\":\"x\",\"type\":\"DAMAGED\",\"description\":\"y\"}", "nfr8-admin-fb", 403, 40301);

        long intercepted = cases.stream().filter(c -> Boolean.TRUE.equals(c.get("intercepted"))).count();
        double rate = (double) intercepted / cases.size();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-008");
        report.put("cases", cases.size());
        report.put("intercepted", intercepted);
        report.put("interceptionRate", rate);
        report.put("passed", intercepted == cases.size());
        report.put("details", cases);
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-008.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-008 cases={} intercepted={} rate={}", cases.size(), intercepted, rate);
        assertEquals(cases.size(), intercepted, "存在未拦截越权用例");
        assertEquals(1.0, rate);
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM feedback_ticket WHERE ticket_status = 'PENDING'", Integer.class));
    }
}
