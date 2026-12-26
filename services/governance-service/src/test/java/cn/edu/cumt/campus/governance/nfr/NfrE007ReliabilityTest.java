package cn.edu.cumt.campus.governance.nfr;

import cn.edu.cumt.campus.governance.support.TestThreadPools;

import cn.edu.cumt.campus.governance.application.FeedbackService;
import cn.edu.cumt.campus.governance.application.FeedbackSubmissionCommand;
import cn.edu.cumt.campus.governance.domain.FeedbackContext;
import cn.edu.cumt.campus.governance.domain.FeedbackSubmissionResult;
import cn.edu.cumt.campus.governance.domain.port.EligibilityOutcome;
import cn.edu.cumt.campus.governance.domain.port.EligibilityVerifier;
import cn.edu.cumt.campus.governance.support.TestFeedbackContexts;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * NfrE007ReliabilityTest 自动化测试类。
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("TN-E-007 重复提交幂等与数据零丢失零脏重复（数据对账）")
class NfrE007ReliabilityTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE007ReliabilityTest.class);

    private final FeedbackService feedbackService;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @MockBean
    private EligibilityVerifier eligibilityVerifier;

    @Autowired
    NfrE007ReliabilityTest(
            FeedbackService feedbackService,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper
    ) {
        this.feedbackService = feedbackService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM ticket_relation");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
        when(eligibilityVerifier.verify(any(FeedbackContext.class), anyString()))
                .thenReturn(EligibilityOutcome.AVAILABLE);
    }

    private String ctx(String userId) {
        Instant now = Instant.now();
        return TestFeedbackContexts.token(
                userId, "B2-A302", "P-71", 1L, now.minusSeconds(5), "LIVE",
                LocalDate.of(2026, 12, 16), "S3", now.minusSeconds(10), now.plusSeconds(590), "E");
    }

    private FeedbackSubmissionResult submit(String token, String key, String desc) {
        return feedbackService.submit("Bearer test-student-token", key, UUID.randomUUID().toString(),
                new FeedbackSubmissionCommand(token, "DAMAGED", desc));
    }

    @Test
    @DisplayName("TN-E-007 同键重复/并发提交返回同一工单、零脏重复，已确认工单零丢失")
    void duplicateSubmissionIdempotentAndNoDirtyDuplicates() throws Exception {
        String ctx = ctx("stu-001");
        FeedbackSubmissionResult first = submit(ctx, "nfr7-same-key", "重复提交可靠性验证");
        List<String> sameKeyTicketNos = new ArrayList<>();
        sameKeyTicketNos.add(first.ticketNo());
        for (int i = 0; i < 5; i++) {
            sameKeyTicketNos.add(submit(ctx, "nfr7-same-key", "重复提交可靠性验证").ticketNo());
        }
        assertEquals(Set.of(first.ticketNo()), new HashSet<>(sameKeyTicketNos));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM feedback_ticket", Integer.class));

        int threads = 8;
        ExecutorService pool = TestThreadPools.fixed("nfr7-concurrency", threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return submit(ctx, "nfr7-concurrent-key", "并发重复提交").ticketNo();
            });
        }
        List<Future<String>> futures = new ArrayList<>();
        for (Callable<String> task : tasks) {
            futures.add(pool.submit(task));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        Set<String> concurrentTicketNos = new HashSet<>();
        for (Future<String> future : futures) {
            concurrentTicketNos.add(future.get(30, TimeUnit.SECONDS));
        }
        pool.shutdownNow();
        assertEquals(1, concurrentTicketNos.size(), "同键并发提交应返回同一工单: " + concurrentTicketNos);
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM feedback_ticket", Integer.class));

        int uniqueCount = 20;
        List<String> createdByKey = new ArrayList<>();
        for (int i = 0; i < uniqueCount; i++) {
            FeedbackSubmissionResult result = submit(ctx("stu-001"), "nfr7-unique-" + i, "唯一反馈-" + i);
            createdByKey.add(result.ticketNo());
        }
        Set<String> createdSet = new HashSet<>(createdByKey);
        assertEquals(uniqueCount, createdSet.size());

        int totalTickets = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM feedback_ticket", Integer.class);
        int distinctTickets = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT ticket_no) FROM feedback_ticket", Integer.class);
        int createdAtRecords = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ticket_audit_log WHERE action = 'CREATE'", Integer.class);
        int idempotencyRecords = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_record WHERE operation = 'POST:feedbacks'", Integer.class);
        assertEquals(2 + uniqueCount, totalTickets);
        assertEquals(totalTickets, distinctTickets);
        assertEquals(totalTickets, createdAtRecords);
        assertEquals(2 + uniqueCount, idempotencyRecords);

        List<Map<String, Object>> ledger = jdbcTemplate.queryForList(
                "SELECT ticket_no, COUNT(*) AS c FROM ticket_audit_log GROUP BY ticket_no HAVING COUNT(*) > 1");
        assertTrue(ledger.isEmpty(), "存在脏重复审计记录: " + ledger);
        List<String> expectedTicketNos = new ArrayList<>(createdByKey);
        expectedTicketNos.add(first.ticketNo());
        expectedTicketNos.add(concurrentTicketNos.iterator().next());
        for (String ticketNo : expectedTicketNos) {
            int exists = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM feedback_ticket WHERE ticket_no = ?", Integer.class, ticketNo);
            assertEquals(1, exists, "已确认工单丢失: " + ticketNo);
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-007");
        report.put("scope", "in-process idempotency and reconciliation; restart drill recorded in " +
                "tn-e-007-restart.json");
        report.put("duplicateSameKeyAttempts", 6);
        report.put("concurrentSameKeyRequests", threads);
        report.put("concurrentSameKeyDistinctTickets", concurrentTicketNos.size());
        report.put("uniqueSubmissions", uniqueCount);
        report.put("expectedTickets", totalTickets);
        report.put("actualTickets", distinctTickets);
        report.put("lostConfirmedTickets", expectedTicketNos.size() - expectedTicketNos.stream()
                .filter(t -> jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM feedback_ticket WHERE ticket_no = ?", Integer.class, t) == 1)
                .count());
        report.put("dirtyDuplicates", ledger.size());
        report.put("createdAuditRecords", createdAtRecords);
        report.put("idempotencyRecords", idempotencyRecords);
        report.put("passed", true);
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-007.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-007 tickets={} distinct={} concurrentSameKey={} lost=0 dirty=0",
                totalTickets, distinctTickets, concurrentTicketNos);
    }
}
