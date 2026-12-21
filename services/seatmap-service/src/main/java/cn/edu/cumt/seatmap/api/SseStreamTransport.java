package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.application.SeatStreamService;
import cn.edu.cumt.seatmap.application.StreamEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 每个订阅使用有界队列与独立写线程。调度线程只触发非阻塞派发，轮询在独立执行器上异步运行，
 * 每连接至多一个在途轮询并在超时后断流；慢客户端或阻塞依赖都不会占用调度线程。
 */
public final class SseStreamTransport {
    private static final Logger LOG = LoggerFactory.getLogger(SseStreamTransport.class);
    private static final long WRITE_POLL_MILLIS = 50L;
    private static final long MIN_TIMEOUT_MILLIS = 1_000L;
    private static final Duration MAX_POLL_TIMEOUT = Duration.ofSeconds(30);
    private static final ObjectMapper JSON = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    public interface Schedule {
        Cancellation repeat(Runnable task, long intervalMillis);
    }

    public interface Cancellation {
        void cancel();
    }

    private final Clock clock;
    private final long tickMillis;
    private final int queueCapacity;
    private final Schedule schedule;
    private final Executor writers;
    private final Executor polls;
    private final long pollTimeoutNanos;

    public SseStreamTransport(Clock clock, Duration tick, int queueCapacity, Schedule schedule, Executor writers,
                              Executor polls, Duration pollTimeout) {
        this.clock = Objects.requireNonNull(clock);
        if (tick == null || tick.toMillis() < 1 || tick.toMillis() > 5_000) {
            throw new IllegalArgumentException("推送轮询间隔必须在 1 毫秒至 5 秒之间");
        }
        if (queueCapacity < 1 || queueCapacity > 10_000) {
            throw new IllegalArgumentException("每连接队列容量必须在 1 至 10000 之间");
        }
        if (pollTimeout == null || pollTimeout.isZero() || pollTimeout.isNegative()
                || pollTimeout.compareTo(MAX_POLL_TIMEOUT) > 0) {
            throw new IllegalArgumentException("单次轮询超时必须在 1 毫秒至 30 秒之间");
        }
        this.tickMillis = tick.toMillis();
        this.queueCapacity = queueCapacity;
        this.schedule = Objects.requireNonNull(schedule);
        this.writers = Objects.requireNonNull(writers);
        this.polls = Objects.requireNonNull(polls);
        this.pollTimeoutNanos = pollTimeout.toNanos();
    }

    public SseEmitter connect(SeatStreamService.Session session) {
        Objects.requireNonNull(session, "会话不能为空");
        long remaining = Duration.between(clock.instant(), session.validTo()).toMillis();
        long timeout = Math.max(MIN_TIMEOUT_MILLIS, remaining + MIN_TIMEOUT_MILLIS);
        var emitter = new SseEmitter(timeout);
        var stopped = new AtomicBoolean(false);
        Runnable stopSession = () -> {
            if (stopped.compareAndSet(false, true)) {
                session.stop();
            }
        };
        try {
            // 先发送 SSE 注释以立即提交响应头，空闲教室不产生业务事件时客户端也能确认建连成功。
            emitter.send(SseEmitter.event().comment("connected"));
        } catch (IOException unavailable) {
            emitter.completeWithError(unavailable);
            stopSession.run();
            throw new IllegalStateException("无法初始化流式连接", unavailable);
        }
        var queue = new ArrayBlockingQueue<List<StreamEvent>>(queueCapacity);
        var active = new AtomicBoolean(true);
        var aborted = new AtomicBoolean(false);
        var polling = new AtomicBoolean(false);
        var pollStartedNanos = new AtomicLong(0);
        var pollThread = new AtomicReference<Thread>();
        var ticket = new AtomicReference<Cancellation>();
        Runnable stopTicker = () -> {
            Cancellation current = ticket.get();
            if (current != null) {
                current.cancel();
            }
        };
        Runnable halt = () -> {
            aborted.set(true);
            active.set(false);
            stopTicker.run();
            Thread running = pollThread.get();
            if (running != null && running != Thread.currentThread()) {
                running.interrupt();
            }
            stopSession.run();
        };
        emitter.onCompletion(() -> {
            active.set(false);
            stopTicker.run();
            stopSession.run();
        });
        emitter.onTimeout(halt);
        emitter.onError(failure -> halt.run());
        Runnable pollTask = () -> {
            pollThread.set(Thread.currentThread());
            try {
                if (aborted.get() || !active.get()) {
                    return;
                }
                List<StreamEvent> events;
                try {
                    events = session.poll(clock.instant());
                } catch (RuntimeException failure) {
                    halt.run();
                    return;
                }
                if (aborted.get() || !active.get()) {
                    return;
                }
                if (!events.isEmpty() && !queue.offer(List.copyOf(events))) {
                    // 队列按轮询批次计数；批次已满表示连续多轮写入积压，才视为慢客户端断流。
                    halt.run();
                    return;
                }
                if (session.finished()) {
                    active.set(false);
                    stopTicker.run();
                }
            } finally {
                pollThread.set(null);
                pollStartedNanos.set(0);
                polling.set(false);
            }
        };
        Runnable ticker = () -> {
            if (aborted.get() || !active.get()) {
                return;
            }
            if (!polling.compareAndSet(false, true)) {
                long started = pollStartedNanos.get();
                if (started != 0 && System.nanoTime() - started > pollTimeoutNanos) {
                    halt.run();
                }
                return;
            }
            pollStartedNanos.set(System.nanoTime());
            try {
                polls.execute(pollTask);
            } catch (RuntimeException rejected) {
                pollStartedNanos.set(0);
                polling.set(false);
                halt.run();
            }
        };
        Cancellation handle;
        try {
            handle = schedule.repeat(ticker, tickMillis);
        } catch (RuntimeException unavailable) {
            aborted.set(true);
            active.set(false);
            stopSession.run();
            throw unavailable;
        }
        ticket.set(handle);
        if (!active.get()) {
            handle.cancel();
        }
        try {
            writers.execute(() -> writeLoop(emitter, queue, active, aborted, ticket, session, stopSession));
        } catch (RuntimeException unavailable) {
            aborted.set(true);
            active.set(false);
            handle.cancel();
            stopSession.run();
            throw unavailable;
        }
        return emitter;
    }

    private static void writeLoop(SseEmitter emitter, ArrayBlockingQueue<List<StreamEvent>> queue,
                                  AtomicBoolean active, AtomicBoolean aborted, AtomicReference<Cancellation> ticket,
                                  SeatStreamService.Session session, Runnable stopSession) {
        try {
            while (!aborted.get()) {
                List<StreamEvent> batch;
                try {
                    batch = queue.poll(WRITE_POLL_MILLIS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (aborted.get()) {
                    break;
                }
                if (batch != null) {
                    if (!sendBatch(emitter, batch, aborted)) {
                        break;
                    }
                    continue;
                }
                if (!active.get()) {
                    break;
                }
            }
        } finally {
            aborted.set(true);
            active.set(false);
            Cancellation handle = ticket.get();
            if (handle != null) {
                handle.cancel();
            }
            stopSession.run();
            try {
                emitter.complete();
            } catch (RuntimeException completed) {
                // 连接可能已由容器超时或客户端断开完成。
                LOG.debug("流式连接关闭时已完成");
            }
        }
    }

    private static boolean sendBatch(SseEmitter emitter, List<StreamEvent> batch, AtomicBoolean aborted) {
        for (StreamEvent event : batch) {
            if (aborted.get()) {
                return false;
            }
            try {
                emitter.send(SseEmitter.event().name(name(event)).data(payload(event)));
            } catch (IOException | RuntimeException failure) {
                return false;
            }
        }
        return true;
    }

    private static String name(StreamEvent event) {
        return switch (event) {
            case StreamEvent.State state -> "state";
            case StreamEvent.Invalid invalid -> "invalid";
            case StreamEvent.Restriction restriction -> "restriction";
            case StreamEvent.Closed closed -> "closed";
            case StreamEvent.Layout layout -> "layout";
        };
    }

    private static String payload(StreamEvent event) throws JsonProcessingException {
        return JSON.writeValueAsString(event);
    }
}
