package cn.edu.cumt.campus.governance.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * 报告与诊断专用线程池配置，使用有界队列与命名线程。
 */
@Configuration
@EnableScheduling
public class GovernanceAsyncConfig {

    private static final int CORE_POOL_SIZE = 2;
    private static final int MAX_POOL_SIZE = 4;
    private static final int REPORT_QUEUE_CAPACITY = 64;
    private static final int DIAGNOSIS_QUEUE_CAPACITY = 128;
    private static final int AWAIT_TERMINATION_SECONDS = 10;
    private static final String REPORT_THREAD_PREFIX = "gov-report-";
    private static final String DIAGNOSIS_THREAD_PREFIX = "gov-diagnosis-";

    /**
     * 创建报告生成专用有界线程池执行器。
     *
     * @return 处理结果或查询结果
     */
    @Bean(name = "reportExecutor")
    public Executor reportExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(CORE_POOL_SIZE);
        executor.setMaxPoolSize(MAX_POOL_SIZE);
        executor.setQueueCapacity(REPORT_QUEUE_CAPACITY);
        executor.setThreadNamePrefix(REPORT_THREAD_PREFIX);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS);
        executor.initialize();
        return executor;
    }

    /**
     * 创建健康诊断专用有界线程池执行器。
     *
     * @return 处理结果或查询结果
     */
    @Bean(name = "diagnosisExecutor")
    public Executor diagnosisExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(CORE_POOL_SIZE);
        executor.setMaxPoolSize(MAX_POOL_SIZE);
        executor.setQueueCapacity(DIAGNOSIS_QUEUE_CAPACITY);
        executor.setThreadNamePrefix(DIAGNOSIS_THREAD_PREFIX);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS);
        executor.initialize();
        return executor;
    }
}
