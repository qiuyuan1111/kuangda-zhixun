package cn.edu.cumt.campus.governance.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 治理效能 Agent（GEA）接口集成测试。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AgentIntegrationTest {

    private static final String ADMIN = "Bearer test-governance-admin-token";
    private static final String STUDENT = "Bearer test-student-token";
    private static final String BASE = "/api/v1/governance/agent";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("管理员创建会话并查询待受理工单")
    void createsSessionAndListsPendingTickets() throws Exception {
        String sessionId = createSession();
        JsonNode data = sendMessage(sessionId, "今天有哪些待受理工单");
        assertEquals("TICKET_LIST", data.path("intent").asText());
        assertTrue(data.path("reply").asText().contains("工单"));
        assertEquals("ticket_list", data.path("toolCalls").path(0).path("tool").asText());
    }

    @Test
    @DisplayName("非管理员访问 Agent 接口返回 403")
    void rejectsNonAdmin() throws Exception {
        mockMvc.perform(post(BASE + "/sessions").header("Authorization", STUDENT))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
    }

    @Test
    @DisplayName("报告生成提案需人工确认后执行，否决不产生副作用")
    void reportProposalConfirmAndReject() throws Exception {
        String sessionId = createSession();
        JsonNode data = sendMessage(sessionId, "导出 2026-12-20 教室 B2-B204 的运营报告");
        assertEquals("CREATE_REPORT", data.path("proposal").path("action").asText());
        String proposalId = data.path("proposal").path("proposalId").asText();
        assertEquals("PENDING", data.path("proposal").path("status").asText());

        JsonNode rejected = confirmOrReject(proposalId, "reject");
        assertEquals("REJECTED", rejected.path("status").asText());

        JsonNode second = sendMessage(sessionId, "导出 2026-12-20 教室 B2-B204 的运营报告");
        String secondId = second.path("proposal").path("proposalId").asText();
        JsonNode executed = confirmOrReject(secondId, "confirm");
        assertEquals("EXECUTED", executed.path("status").asText());
        assertTrue(executed.path("resultJson").asText().contains("RPT-"));
    }

    @Test
    @DisplayName("受理动作提案确认后工单状态变为 PROCESSING")
    void acceptProposalExecutesTicketTransition() throws Exception {
        String ticketNo = "FB-20261216-" + UUID.randomUUID().toString().replace("-", "")
                .substring(0, 16).toUpperCase();
        insertTicket(ticketNo);
        String sessionId = createSession();
        JsonNode data = sendMessage(sessionId, "受理 " + ticketNo);
        assertEquals("ACTION", data.path("intent").asText());
        assertEquals("ACCEPT", data.path("proposal").path("action").asText());
        String proposalId = data.path("proposal").path("proposalId").asText();

        JsonNode executed = confirmOrReject(proposalId, "confirm");
        assertEquals("EXECUTED", executed.path("status").asText());
        String statusValue = jdbcTemplate.queryForObject(
                "SELECT ticket_status FROM feedback_ticket WHERE ticket_no = ?", String.class, ticketNo);
        assertEquals("PROCESSING", statusValue);
    }

    @Test
    @DisplayName("工单详情待受理提示使用实际工单号而非状态值")
    void ticketDetailHintUsesTicketNumber() throws Exception {
        String ticketNo = "FB-20261216-" + UUID.randomUUID().toString().replace("-", "")
                .substring(0, 16).toUpperCase();
        insertTicket(ticketNo);
        String sessionId = createSession();
        JsonNode data = sendMessage(sessionId, ticketNo + " 现在什么状态");
        assertEquals("TICKET_DETAIL", data.path("intent").asText());
        String reply = data.path("reply").asText();
        assertTrue(reply.contains("受理 " + ticketNo));
        assertFalse(reply.contains("受理 PENDING"));
    }

    @Test
    @DisplayName("只读 relation_candidates 不写入 ticket_relation")
    void relationCandidatesToolIsReadOnly() throws Exception {
        String first = "FB-20261216-" + UUID.randomUUID().toString().replace("-", "")
                .substring(0, 16).toUpperCase();
        String second = "FB-20261216-" + UUID.randomUUID().toString().replace("-", "")
                .substring(0, 16).toUpperCase();
        insertTicket(first);
        insertTicket(second);
        int relationCountBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ticket_relation", Integer.class);
        String sessionId = createSession();
        JsonNode data = sendMessage(sessionId, first + " 有没有重复反馈");
        assertEquals("RELATION_CANDIDATES", data.path("intent").asText());
        assertTrue(data.path("reply").asText().contains(second));
        assertEquals(relationCountBefore, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ticket_relation", Integer.class));
    }

    @Test
    @DisplayName("会话查询与工具清单接口可用")
    void sessionDetailAndTools() throws Exception {
        String sessionId = createSession();
        sendMessage(sessionId, "按状态统计");
        mockMvc.perform(get(BASE + "/sessions/" + sessionId).header("Authorization", ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value(sessionId))
                .andExpect(jsonPath("$.data.messages").isArray());
        mockMvc.perform(get(BASE + "/tools").header("Authorization", ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(6));
    }

    private String createSession() throws Exception {
        ResultActions result = mockMvc.perform(post(BASE + "/sessions").header("Authorization", ADMIN))
                .andExpect(status().isOk());
        JsonNode body = objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
        return body.path("data").path("sessionId").asText();
    }

    private JsonNode sendMessage(String sessionId, String message) throws Exception {
        ResultActions result = mockMvc.perform(post(BASE + "/sessions/" + sessionId + "/messages")
                        .header("Authorization", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("message", message))))
                .andExpect(status().isOk());
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString()).path("data");
    }

    private JsonNode confirmOrReject(String proposalId, String action) throws Exception {
        ResultActions result = mockMvc.perform(post(BASE + "/proposals/" + proposalId + "/" + action)
                        .header("Authorization", ADMIN))
                .andExpect(status().isOk());
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString()).path("data");
    }

    private void insertTicket(String ticketNo) {
        Instant now = Instant.parse("2026-12-16T10:00:00Z");
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', 'B2-B204', 1, 'P-01', 'DAMAGED', ?, 'PENDING', ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo, "描述-" + ticketNo,
                LocalDateTime.ofInstant(now, ZoneOffset.UTC),
                LocalDateTime.ofInstant(now, ZoneOffset.UTC),
                LocalDateTime.ofInstant(now, ZoneOffset.UTC),
                UUID.randomUUID().toString());
    }
}
