package cn.edu.cumt.campus.governance.support;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测试用有界线程池工厂，显式命名线程、限制队列长度并使用调用方运行策略，避免使用 Executors 工厂方法。
 */
public final class TestThreadPools {

    private static final int QUEUE_CAPACITY_PER_THREAD = 8;

    private TestThreadPools() {
    }

    /**
     * 创建固定线程数的有界线程池。
     *
     * @param namePrefix 线程名前缀
     * @param threads    线程数（至少 1）
     * @return 有界线程池执行器
     */
    public static ExecutorService fixed(String namePrefix, int threads) {
        int poolSize = Math.max(1, threads);
        AtomicInteger counter = new AtomicInteger();
        return new ThreadPoolExecutor(
                poolSize,
                poolSize,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, poolSize * QUEUE_CAPACITY_PER_THREAD)),
                runnable -> {
                    Thread thread = new Thread(runnable, namePrefix + "-" + counter.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.CallerRunsPolicy());
    }
}
