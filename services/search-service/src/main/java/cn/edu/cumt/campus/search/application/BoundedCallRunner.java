package cn.edu.cumt.campus.search.application;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 上游只读调用的有界并发执行器：虚拟线程 + 信号量限制对上游的并发度（Java 21）。
 * 总耗时预算由调用方通过 Future.get(remaining) 控制，超时后 cancel(true) 中断任务。
 */
public final class BoundedCallRunner implements AutoCloseable {

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore permits;
    private final AtomicBoolean closed = new AtomicBoolean();

    public BoundedCallRunner(int parallelism) {
        this.permits = new Semaphore(Math.max(1, parallelism), true);
    }

    public <T> Future<T> submit(Callable<T> task) {
        return executor.submit(() -> {
            permits.acquire();
            try {
                return task.call();
            } finally {
                permits.release();
            }
        });
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            executor.shutdownNow();
        }
    }
}
