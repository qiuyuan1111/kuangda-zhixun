package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.ReportScope;
import cn.edu.cumt.campus.governance.domain.ReportTask;
import cn.edu.cumt.campus.governance.domain.port.ReportRepository;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import cn.edu.cumt.campus.governance.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("异步报告 worker 领取、失败脱敏记录与恢复调度单元测试")
class ReportTaskWorkerTest {

    private static final String REPORT_ID = "RPT-20261216-ABCDEF0123456789";
    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

    private ReportRepository repository;
    private ReportGenerator generator;
    private GovernanceProperties properties;
    private MutableClock clock;
    private ReportTaskWorker worker;

    @BeforeEach
    void setUp() {
        repository = mock(ReportRepository.class);
        generator = mock(ReportGenerator.class);
        properties = new GovernanceProperties();
        properties.getReport().setAsyncEnabled(true);
        clock = new MutableClock(NOW);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Executor directExecutor = Runnable::run;
        worker = new ReportTaskWorker(repository, generator, transactionTemplate, properties, clock, directExecutor);
    }

    private ReportTask task() {
        return new ReportTask(REPORT_ID, "gov-admin-001", "{}", "V1", "RUNNING",
                null, null, null, null, NOW, NOW, null, 2);
    }

    @Test
    @DisplayName("未领取到 PENDING 时直接返回，不重复生成报告")
    void skipsWhenClaimFails() {
        when(repository.claimPending(REPORT_ID, NOW)).thenReturn(false);
        assertFalse(worker.process(REPORT_ID));
        verify(generator, never()).generate(any(), any(), any());
    }

    @Test
    @DisplayName("生成异常时任务标记 FAILED 并记录脱敏原因，不泄露底层消息")
    void marksFailedWithSanitizedReason() {
        when(repository.claimPending(REPORT_ID, NOW)).thenReturn(true);
        when(repository.findById(REPORT_ID)).thenReturn(Optional.of(task()));
        ReportScope scope = new ReportScope(NOW.minusSeconds(60), NOW, "B2-A302", null);
        when(generator.decodeScope("{}")).thenReturn(scope);
        when(generator.generate(eq(REPORT_ID), eq(scope), eq(NOW)))
                .thenThrow(new ApiException(ErrorCode.DEPENDENCY_UNAVAILABLE));
        assertFalse(worker.process(REPORT_ID));
        verify(repository).completeFailed(REPORT_ID, "报告生成失败（GENERATION_DEPENDENCY_UNAVAILABLE）", NOW);
    }

    @Test
    @DisplayName("异步关闭时不调度，恢复扫描重置过期 RUNNING 并重新调度 PENDING")
    void disabledDoesNotDispatch() {
        properties.getReport().setAsyncEnabled(false);
        when(repository.findPendingIds(20)).thenReturn(java.util.List.of(REPORT_ID));
        worker.recoverAndDispatch();
        verify(repository, never()).findPendingIds(20);
        verify(repository, never()).claimPending(eq(REPORT_ID), any());

        properties.getReport().setAsyncEnabled(true);
        when(repository.resetStaleRunning(NOW.minus(Duration.ofMinutes(10)))).thenReturn(1);
        when(repository.claimPending(REPORT_ID, NOW)).thenReturn(false);
        worker.recoverAndDispatch();
        verify(repository).findPendingIds(20);
        verify(repository).claimPending(REPORT_ID, NOW);
    }
}
