package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.GeneratedReport;
import cn.edu.cumt.campus.governance.domain.ReportScope;
import cn.edu.cumt.campus.governance.domain.ReportTask;
import cn.edu.cumt.campus.governance.domain.port.ReportRepository;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * 异步报告任务领取、生成、失败回写与超时恢复调度。
 */
@Component
public class ReportTaskWorker {

    private static final Logger log = LoggerFactory.getLogger(ReportTaskWorker.class);

    private final ReportRepository repository;
    private final ReportGenerator generator;
    private final TransactionTemplate transactionTemplate;
    private final GovernanceProperties properties;
    private final Clock clock;
    private final Executor reportExecutor;

    /**
     * 创建 {@link ReportTaskWorker} 实例并注入所需依赖。
     *
     * @param repository 入参 {@code repository}
     * @param generator 入参 {@code generator}
     * @param transactionTemplate 入参 {@code transactionTemplate}
     * @param properties 入参 {@code properties}
     * @param clock 入参 {@code clock}
     * @param reportExecutor 入参 {@code reportExecutor}
     */
    public ReportTaskWorker(
            ReportRepository repository,
            ReportGenerator generator,
            TransactionTemplate transactionTemplate,
            GovernanceProperties properties,
            Clock clock,
            @Qualifier("reportExecutor") Executor reportExecutor
    ) {
        this.repository = repository;
        this.generator = generator;
        this.transactionTemplate = transactionTemplate;
        this.properties = properties;
        this.clock = clock;
        this.reportExecutor = reportExecutor;
    }

    /**
     * 异步模式下将报告任务提交到有界线程池，拒绝时留待恢复扫描重试。
     *
     * @param reportId 报告编号
     */
    public void dispatch(String reportId) {
        if (!properties.getReport().isAsyncEnabled()) {
            return;
        }
        try {
            reportExecutor.execute(() -> process(reportId));
        } catch (RejectedExecutionException e) {
            log.warn("event=report_dispatch_rejected reportId={} action=leave_pending_for_recovery", reportId);
        }
    }

    /**
     * 定时回收超时 RUNNING 任务并重新调度 PENDING 任务。
     */
    @Scheduled(fixedDelayString = "${campus.governance.report.recovery-interval-ms:5000}")
    public void recoverAndDispatch() {
        if (!properties.getReport().isAsyncEnabled()) {
            return;
        }
        Instant now = now();
        int reset = repository.resetStaleRunning(now.minus(properties.getReport().getRunningStale()));
        if (reset > 0) {
            log.warn("event=report_stale_running_reset count={}", reset);
        }
        List<String> pending = repository.findPendingIds((int) properties.getReport().getRecoveryBatchSize());
        for (String reportId : pending) {
            dispatch(reportId);
        }
    }

    /**
     * 领取并执行单个报告任务，回写成功或失败状态。
     *
     * @param reportId 报告编号
     * @return 处理结果或查询结果
     */
    public boolean process(String reportId) {
        long startedNanos = System.nanoTime();
        Instant startedAt = now();
        if (!repository.claimPending(reportId, startedAt)) {
            return false;
        }
        try {
            ReportTask task = repository.findById(reportId)
                    .orElseThrow(() -> new IllegalStateException("report task missing"));
            ReportScope scope = generator.decodeScope(task.reportScopeJson());
            Instant generatedAt = now();
            GeneratedReport generated = generator.generate(task.reportId(), scope, generatedAt);
            transactionTemplate.executeWithoutResult(status -> {
                if (!repository.hasSnapshot(reportId)) {
                    repository.insertSnapshot(
                            reportId,
                            generatedAt,
                            generated.statisticsJson(),
                            generated.sourceRecordsJson(),
                            generated.missingDataNotesJson(),
                            generated.snapshotHash(),
                            generatedAt);
                }
                boolean updated = repository.completeSuccess(
                        reportId,
                        generatedAt,
                        generated.objectKey(),
                        generated.fileHash(),
                        now());
                if (!updated) {
                    log.warn("event=report_complete_rejected reportId={}", reportId);
                }
            });
            log.info("event=report_generated reportId={} async=true durationMs={} outcome=SUCCESS",
                    reportId, elapsedMs(startedNanos));
            return true;
        } catch (RuntimeException e) {
            String reason = e instanceof ApiException apiException
                    ? "GENERATION_" + apiException.errorCode().name()
                    : e.getClass().getSimpleName();
            log.error("event=report_generated reportId={} async=true durationMs={} outcome=FAILED reason={}",
                    reportId, elapsedMs(startedNanos), reason);
            repository.completeFailed(reportId, "报告生成失败（" + reason + "）", now());
            return false;
        }
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
