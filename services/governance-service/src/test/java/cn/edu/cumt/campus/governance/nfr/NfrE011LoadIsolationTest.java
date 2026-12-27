package cn.edu.cumt.campus.governance.nfr;

import cn.edu.cumt.campus.governance.support.TestThreadPools;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.application.ReportService;
import cn.edu.cumt.campus.governance.application.StatisticsService;
import cn.edu.cumt.campus.governance.application.TicketWorkflowService;
import cn.edu.cumt.campus.governance.domain.HealthSignal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;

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
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NfrE011LoadIsolationTest 自动化测试类。
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("TN-E-011 混合负载隔离验收：报告导出与健康诊断不阻塞核心查询 SLO")
class NfrE011LoadIsolationTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE011LoadIsolationTest.class);

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final long CORE_P95_SLO_MS = 300L;
    private static final long MIX_DURATION_MS = 3000L;

    private final TicketWorkflowService ticketWorkflowService;

    private final StatisticsService statisticsService;

    private final ReportService reportService;

    private final HealthDiagnosisService healthDiagnosisService;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final Executor reportExecutor;

    private final Executor diagnosisExecutor;

    @Autowired
    NfrE011LoadIsolationTest(
            TicketWorkflowService ticketWorkflowService,
            StatisticsService statisticsService,
            ReportService reportService,
            HealthDiagnosisService healthDiagnosisService,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            @Qualifier("reportExecutor") Executor reportExecutor,
            @Qualifier("diagnosisExecutor") Executor diagnosisExecutor
    ) {
        this.ticketWorkflowService = ticketWorkflowService;
        this.statisticsService = statisticsService;
        this.reportService = reportService;
        this.healthDiagnosisService = healthDiagnosisService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.reportExecutor = reportExecutor;
        this.diagnosisExecutor = diagnosisExecutor;
    }

    @BeforeEach
    void resetState() {
        clearTables();
        seedDataset();
    }

    @AfterEach
    void cleanUp() {
        clearTables();
    }

    private void clearTables() {
        jdbcTemplate.update("DELETE FROM report_snapshot");
        jdbcTemplate.update("DELETE FROM report_task");
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
        jdbcTemplate.update("DELETE FROM ticket_relation");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
    }

    private void seedDataset() {
        String[] rooms = {"B2-A302", "B2-A303", "B1-A101", "B3-B102"};
        String[] types = {"DAMAGED", "FACILITY", "STATE_MISMATCH"};
        String[] statuses = {"PENDING", "PROCESSING", "REPAIRED", "MANUAL_REVIEW"};
        List<Object[]> tickets = new ArrayList<>();
        LocalDateTime base = LocalDateTime.ofInstant(Instant.parse("2026-12-16T00:00:00Z"), ZoneOffset.UTC);
        for (int i = 0; i < 400; i++) {
            LocalDateTime ts = base.plusSeconds(i);
            tickets.add(new Object[]{
                    String.format("FB-20261216-%016d", 500000 + i), "stu-001",
                    rooms[i % rooms.length], 1L, "P-" + (i % 50), types[i % types.length],
                    "隔离压测工单-" + i, statuses[i % statuses.length], ts, "LIVE", ts, ts,
                    UUID.randomUUID().toString()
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
        for (int i = 0; i < 200; i++) {
            LocalDateTime ts = base.plusSeconds(i);
            events.add(new Object[]{
                    String.format("HE-20261216-%04d", 5000 + i), sources[i % sources.length],
                    healthTypes[i % healthTypes.length], "scope:mix:" + i, "{}",
                    rooms[i % rooms.length], "ERROR", i % 2 == 0 ? "OPEN" : "RECOVERED",
                    ts, ts.plusSeconds(1), ts, i % 2 == 0 ? null : ts.plusSeconds(2),
                    UUID.randomUUID().toString()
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
    @DisplayName("TN-E-011 核心查询压测并行触发报告导出与健康诊断：SLO 不被阻塞")
    void coreQuerySloNotBlockedByBackgroundReportAndDiagnosis() throws Exception {
        ticketWorkflowService.listTickets(ADMIN_TOKEN, 1, 20, null, null, null, "warmup");
        statisticsService.statistics(ADMIN_TOKEN, "status", null, null, null, "warmup");
        reportService.createReport(ADMIN_TOKEN, "nfr11-warmup", null, null, "B2-A302", null, "warmup");

        int coreThreads = 6;
        ExecutorService pool = TestThreadPools.fixed("nfr11-mix", coreThreads + 3);
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicLong deadline = new AtomicLong(System.currentTimeMillis() + MIX_DURATION_MS);
        List<Long> coreLatencies = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger coreSuccess = new AtomicInteger();
        AtomicInteger coreFailure = new AtomicInteger();
        AtomicInteger reportCount = new AtomicInteger();
        AtomicInteger diagnosisCount = new AtomicInteger();

        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < coreThreads; t++) {
            final int worker = t;
            futures.add(pool.submit(() -> {
                int i = 0;
                while (System.currentTimeMillis() < deadline.get()) {
                    try {
                        long start = System.nanoTime();
                        if ((i + worker) % 2 == 0) {
                            Object page = ticketWorkflowService.listTickets(
                                    ADMIN_TOKEN, 1, 20, null, null, null, "nfr11-core-" + worker + "-" + i);
                            assertTrue(page != null);
                        } else {
                            statisticsService.statistics(
                                    ADMIN_TOKEN, "status", null, null, null, "nfr11-core-" + worker + "-" + i);
                        }
                        coreLatencies.add((System.nanoTime() - start) / 1_000_000L);
                        coreSuccess.incrementAndGet();
                    } catch (RuntimeException e) {
                        coreFailure.incrementAndGet();
                    }
                    i++;
                }
            }));
        }

        futures.add(pool.submit(() -> {
            int i = 0;
            while (System.currentTimeMillis() < deadline.get()) {
                try {
                    reportService.createReport(ADMIN_TOKEN, "nfr11-report-" + i + "-" + UUID.randomUUID(),
                            null, null, "B2-A302", null, "nfr11-report");
                    reportCount.incrementAndGet();
                } catch (RuntimeException ignored) {
                    // failures would surface via reportCount assertion
                }
                i++;
            }
        }));
        futures.add(pool.submit(() -> {
            int i = 0;
            while (System.currentTimeMillis() < deadline.get()) {
                try {
                    HealthSignal signal = new HealthSignal(
                            "B", "STREAM_LOST", "nfr11:" + i,
                            "{\"roomId\":\"B2-A302\",\"cameraId\":\"cam-" + i + "\"}", "B2-A302", "ERROR",
                            Instant.now().minusMillis(2), Instant.now().minusMillis(2), null,
                            "550e8400-e29b-41d4-a716-446655442011");
                    healthDiagnosisService.recordSignal(signal);
                    diagnosisCount.incrementAndGet();
                } catch (RuntimeException ignored) {
                    // covered by diagnosisCount assertion
                }
                i++;
            }
        }));

        CountDownLatch done = new CountDownLatch(1);
        pool.submit(() -> {
            while (System.currentTimeMillis() < deadline.get()) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            running.set(false);
            done.countDown();
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdownNow();
        pool.awaitTermination(10, TimeUnit.SECONDS);

        List<Long> sorted = new ArrayList<>(coreLatencies);
        Collections.sort(sorted);
        long p95 = sorted.isEmpty() ? Long.MAX_VALUE
                : sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * 0.95) - 1));
        long max = sorted.isEmpty() ? Long.MAX_VALUE : sorted.get(sorted.size() - 1);
        long avg = Math.round(coreLatencies.stream().mapToLong(Long::longValue).average().orElse(0));
        double successRate = coreSuccess.get() + coreFailure.get() == 0 ? 0
                : (double) coreSuccess.get() / (coreSuccess.get() + coreFailure.get());

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-011");
        report.put("durationMs", MIX_DURATION_MS);
        report.put("coreQueryThreads", coreThreads);
        report.put("coreQueryCount", coreSuccess.get() + coreFailure.get());
        report.put("coreSuccessCount", coreSuccess.get());
        report.put("coreFailureCount", coreFailure.get());
        report.put("coreSuccessRate", successRate);
        report.put("coreAvgMs", avg);
        report.put("coreP95Ms", p95);
        report.put("coreMaxMs", max);
        report.put("coreP95SloMs", CORE_P95_SLO_MS);
        report.put("parallelReportExports", reportCount.get());
        report.put("parallelDiagnosisSignals", diagnosisCount.get());
        report.put("reportExecutor", describeExecutor(reportExecutor));
        report.put("diagnosisExecutor", describeExecutor(diagnosisExecutor));
        report.put("passed", coreFailure.get() == 0 && p95 <= CORE_P95_SLO_MS
                && reportCount.get() > 0 && diagnosisCount.get() > 0);
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-011.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-011 coreCount={} p95Ms={} maxMs={} successRate={} reports={} diagnosis={}",
                coreLatencies.size(), p95, max, successRate, reportCount.get(), diagnosisCount.get());

        assertEquals(0, coreFailure.get(), "核心查询出现失败");
        assertEquals(1.0, successRate);
        assertTrue(p95 <= CORE_P95_SLO_MS, "核心查询 P95 超过 SLO: " + p95);
        assertTrue(reportCount.get() > 0, "并行报告导出未执行");
        assertTrue(diagnosisCount.get() > 0, "并行健康诊断未执行");
    }

    private static String describeExecutor(Executor executor) {
        if (executor instanceof ThreadPoolTaskExecutor taskExecutor) {
            return "ThreadPoolTaskExecutor(core=" + taskExecutor.getCorePoolSize()
                    + ",max=" + taskExecutor.getMaxPoolSize()
                    + ",queue=" + taskExecutor.getQueueCapacity()
                    + ",prefix=" + taskExecutor.getThreadNamePrefix() + ")";
        }
        return executor.getClass().getSimpleName();
    }
}
