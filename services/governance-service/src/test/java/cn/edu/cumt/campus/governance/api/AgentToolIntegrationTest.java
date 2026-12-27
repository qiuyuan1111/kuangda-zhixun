package cn.edu.cumt.campus.governance.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Agent 只读业务工具接口（E-API-22~E-API-26）集成测试：权限、只读查询与报告范围解析。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AgentToolIntegrationTest {

    private static final String BASE = "/api/v1/governance/agent-tools";
    private static final String SERVICE_C_TOKEN = "Bearer test-service-c-token";
    private static final String SERVICE_D_TOKEN = "Bearer test-service-d-token";
    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String STUDENT_TOKEN = "Bearer test-student-token";
    private static final String TRACE_1 = "550e8400-e29b-41d4-a716-446655443001";

    private final MockMvc mockMvc;
    private final JdbcTemplate jdbcTemplate;

    @Autowired
    AgentToolIntegrationTest(MockMvc mockMvc, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM report_snapshot");
        jdbcTemplate.update("DELETE FROM report_task");
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM ticket_evidence");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        jdbcTemplate.update("INSERT INTO feedback_ticket "
                + "(ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description, "
                + "ticket_status, observed_at, source, created_at, updated_at, version, trace_id) "
                + "VALUES ('FB-AGENT-0001', 'stu-001', 'B2-A302', 1, 'P-01', 'DAMAGED', '座位损坏', "
                + "'PENDING', NULL, NULL, TIMESTAMP '2026-12-16 10:00:00', TIMESTAMP '2026-12-16 10:00:00', 1, ?)",
                TRACE_1);
        jdbcTemplate.update("INSERT INTO health_event "
                + "(event_id, source_module, health_type, scope_key, scope, room_id, severity, status, "
                + "occurred_at, detected_at, last_valid_at, recovered_at, trace_id, version) "
                + "VALUES ('HE-AGENT-0001', 'A', 'FETCH_FAILED', 'scope:agent', '{\"roomId\":\"B2-A302\"}', "
                + "'B2-A302', 'ERROR', 'OPEN', TIMESTAMP '2026-12-16 10:00:00', "
                + "TIMESTAMP '2026-12-16 10:00:05', NULL, NULL, ?, 1)",
                TRACE_1);
    }

    private ResultActions getJson(String path, String authorization) throws Exception {
        MockHttpServletRequestBuilder request = get(path).header("X-Trace-Id", TRACE_1);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return mockMvc.perform(request);
    }

    @Test
    @DisplayName("E-API-22/23/24/25 SERVICE_C 与管理员可只读查询工单和健康事件")
    void agentReadToolsReturnDataForServiceCAndAdmin() throws Exception {
        getJson(BASE + "/tickets?page=1&pageSize=10", SERVICE_C_TOKEN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.items[0].ticketNo").value("FB-AGENT-0001"))
                .andExpect(jsonPath("$.data.items[0].status").value("PENDING"));
        getJson(BASE + "/tickets/FB-AGENT-0001", SERVICE_C_TOKEN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticket.ticketNo").value("FB-AGENT-0001"));
        getJson(BASE + "/health-events?page=1&pageSize=10", ADMIN_TOKEN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].eventId").value("HE-AGENT-0001"))
                .andExpect(jsonPath("$.data.items[0].healthType").value("FETCH_FAILED"));
        getJson(BASE + "/health-events/HE-AGENT-0001", SERVICE_C_TOKEN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eventId").value("HE-AGENT-0001"));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM feedback_ticket", Integer.class));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event", Integer.class));
    }

    @Test
    @DisplayName("E-API-22/24/26 非授权角色返回 401/403，且不改动数据")
    void agentToolsRejectUnauthorizedRoles() throws Exception {
        getJson(BASE + "/tickets", STUDENT_TOKEN)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        getJson(BASE + "/health-events", SERVICE_D_TOKEN)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        getJson(BASE + "/report-scope?prompt=test", STUDENT_TOKEN)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        getJson(BASE + "/tickets", null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    @DisplayName("E-API-26 报告范围工具只解析自然语言参数，不创建报告任务或快照")
    void reportScopeToolParsesWithoutWriting() throws Exception {
        mockMvc.perform(get(BASE + "/report-scope")
                        .param("prompt", "2026-12-16 教室 B2-A302")
                        .header("Authorization", SERVICE_C_TOKEN)
                        .header("X-Trace-Id", TRACE_1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roomId").value("B2-A302"))
                .andExpect(jsonPath("$.data.from").value("2026-12-16T00:00:00Z"))
                .andExpect(jsonPath("$.data.to").value("2026-12-16T23:59:59.999Z"));
        mockMvc.perform(get(BASE + "/report-scope")
                        .param("prompt", "随便看看")
                        .header("Authorization", ADMIN_TOKEN)
                        .header("X-Trace-Id", TRACE_1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM report_task", Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM report_snapshot", Integer.class));
    }
}
