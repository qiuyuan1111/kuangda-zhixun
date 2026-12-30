package cn.edu.cumt.campus.governance.application.agent;

import cn.edu.cumt.campus.governance.application.ReportService;
import cn.edu.cumt.campus.governance.domain.AgentActionProposal;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.ReportView;
import cn.edu.cumt.campus.governance.support.TestThreadPools;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@DisplayName("GEA 提案原子认领、并发确认与幂等恢复")
class AgentProposalConcurrencyIntegrationTest {

    private static final String ADMIN = "Bearer test-governance-admin-token";
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655442001";
    private static final String REPORT_PROMPT = "导出 2026-12-20 教室 B2-B204 的运营报告";

    @Autowired
    private AgentOrchestrator orchestrator;

    @Autowired
    private AgentProposalService proposalService;

    @Autowired
    private ReportService reportService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM agent_audit");
        jdbcTemplate.update("DELETE FROM agent_action_proposal");
        jdbcTemplate.update("DELETE FROM agent_tool_call");
        jdbcTemplate.update("DELETE FROM agent_message");
        jdbcTemplate.update("DELETE FROM agent_session");
        jdbcTemplate.update("DELETE FROM report_snapshot");
        jdbcTemplate.update("DELETE FROM report_task");
        jdbcTemplate.update("DELETE FROM idempotency_record");
    }

    @Test
    @DisplayName("并发确认同一提案仅一次成功执行，另一请求返回冲突且只创建一个报告任务")
    void concurrentConfirmExecutesOnce() throws Exception {
        String proposalId = createReportProposal();
        ExecutorService pool = TestThreadPools.fixed("agent-confirm", 2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                tasks.add(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        return proposalService.confirm(ADMIN, proposalId, TRACE);
                    } catch (ApiException exception) {
                        return exception;
                    }
                });
            }
            List<Future<Object>> futures = tasks.stream().map(pool::submit).toList();
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            int succeeded = 0;
            int conflicted = 0;
            for (Future<Object> future : futures) {
                Object result = future.get(60, TimeUnit.SECONDS);
                if (result instanceof AgentActionProposal proposal) {
                    assertEquals(AgentProposalService.STATUS_EXECUTED, proposal.status());
                    succeeded++;
                } else if (result instanceof ApiException exception) {
                    assertEquals(ErrorCode.CONFLICT, exception.errorCode());
                    conflicted++;
                }
            }
            assertEquals(1, succeeded);
            assertEquals(1, conflicted);
            assertEquals(1, reportTaskCount());
            assertEquals(AgentProposalService.STATUS_EXECUTED, jdbcTemplate.queryForObject(
                    "SELECT status FROM agent_action_proposal WHERE proposal_id = ?", String.class, proposalId));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("写接口成功但提案状态未更新时，租约超时重试按固定幂等键恢复且不重复建单")
    void retryAfterPostWriteCrashReplaysIdempotentResult() throws Exception {
        String proposalId = createReportProposal();
        String deterministicKey = "agent-" + proposalId;
        ReportView first = reportService.createReport(
                ADMIN, deterministicKey,
                "2026-12-20T00:00:00Z", "2026-12-20T23:59:59Z", "B2-B204",
                "2026-12-20 教室 B2-B204", TRACE);
        assertNotNull(first.reportId());
        assertEquals(1, reportTaskCount());
        jdbcTemplate.update(
                "UPDATE agent_action_proposal SET status = 'EXECUTING', decided_at = ?, decided_by = ? "
                        + "WHERE proposal_id = ?",
                LocalDateTime.ofInstant(Instant.now().minusSeconds(120), ZoneOffset.UTC),
                "gov-admin-001", proposalId);

        AgentActionProposal recovered = proposalService.confirm(ADMIN, proposalId, TRACE);

        assertEquals(AgentProposalService.STATUS_EXECUTED, recovered.status());
        assertTrue(recovered.resultJson().contains(first.reportId()));
        assertEquals(1, reportTaskCount());
    }

    private String createReportProposal() {
        String sessionId = orchestrator.createSession(ADMIN, TRACE);
        AgentMessageResult result = orchestrator.sendMessage(ADMIN, sessionId, REPORT_PROMPT, TRACE);
        assertNotNull(result.proposal());
        return result.proposal().proposalId();
    }

    private int reportTaskCount() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM report_task", Integer.class);
        return count == null ? 0 : count;
    }
}
