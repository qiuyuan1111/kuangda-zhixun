package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.MutableClock;
import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage.Source;
import cn.edu.cumt.seatmap.application.SeatStreamService;
import cn.edu.cumt.seatmap.application.StreamEvent;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SseStreamTransportTest {
    private static final Instant NOW = Instant.parse("2026-12-16T02:10:00Z");
    private static final StreamEvent.State STATE = new StreamEvent.State(2, Source.LIVE,
            NOW.atOffset(ZoneOffset.UTC), List.of(new StreamEvent.SeatState("k_a", DisplayState.OCCUPIED)));

    private static final class ManualSchedule implements SseStreamTransport.Schedule {
        Runnable task;
        long intervalMillis;
        int cancels;

        @Override
        public SseStreamTransport.Cancellation repeat(Runnable task, long intervalMillis) {
            this.task = task;
            this.intervalMillis = intervalMillis;
            return new SseStreamTransport.Cancellation() {
                private boolean canceled;

                @Override
                public void cancel() {
                    if (!canceled) {
                        canceled = true;
                        cancels++;
                    }
                }
            };
        }

        void fire() {
            task.run();
        }
    }

    private static final class RecordingSchedule implements SseStreamTransport.Schedule {
        final List<Runnable> tasks = new CopyOnWriteArrayList<>();
        int cancels;

        @Override
        public SseStreamTransport.Cancellation repeat(Runnable task, long intervalMillis) {
            tasks.add(task);
            return new SseStreamTransport.Cancellation() {
                private boolean canceled;

                @Override
                public void cancel() {
                    if (!canceled) {
                        canceled = true;
                        cancels++;
                    }
                }
            };
        }

        void fire(int index) {
            tasks.get(index).run();
        }
    }

    private static final class QueueingExecutor implements Executor {
        final BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();

        @Override
        public void execute(Runnable command) {
            tasks.add(command);
        }

        Runnable next() {
            return tasks.poll();
        }
    }

    private static final class HoldingExecutor implements Executor {
        private final CountDownLatch submitted = new CountDownLatch(1);
        private final CountDownLatch finished = new CountDownLatch(1);
        private volatile Runnable task;

        @Override
        public void execute(Runnable command) {
            task = command;
            submitted.countDown();
        }

        void runWhenReleased() throws InterruptedException {
            assertThat(submitted.await(3, TimeUnit.SECONDS)).isTrue();
            Thread thread = new Thread(() -> {
                try {
                    task.run();
                } finally {
                    finished.countDown();
                }
            }, "test-stream-writer");
            thread.setDaemon(true);
            thread.start();
        }

        boolean awaitFinished() throws InterruptedException {
            return finished.await(3, TimeUnit.SECONDS);
        }
    }

    private static ExecutorService writerThread() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "test-stream-writer");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static SeatStreamService.Session session(Instant validTo) {
        var session = mock(SeatStreamService.Session.class);
        when(session.validTo()).thenReturn(validTo);
        return session;
    }

    private static SseStreamTransport transport(SeatStreamService.Session ignored, MutableClock clock,
                                                Duration tick, int queueCapacity, SseStreamTransport.Schedule schedule,
                                                Executor writers, Executor polls, Duration pollTimeout) {
        return new SseStreamTransport(clock, tick, queueCapacity, schedule, writers, polls, pollTimeout);
    }

    private static SseStreamTransport inline(SeatStreamService.Session ignored, MutableClock clock, Duration tick,
                                             int queueCapacity, SseStreamTransport.Schedule schedule,
                                             Executor writers) {
        return transport(ignored, clock, tick, queueCapacity, schedule, writers, Runnable::run,
                Duration.ofSeconds(5));
    }

    @Test
    void validatesConfigurationBounds() {
        var clock = new MutableClock(NOW);
        SseStreamTransport.Schedule schedule = (task, millis) -> () -> { };
        Executor writers = Runnable::run;
        Duration timeout = Duration.ofSeconds(5);
        assertThatThrownBy(() -> new SseStreamTransport(null, Duration.ofMillis(200), 8, schedule, writers,
                writers, timeout)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> transport(null, clock, null, 8, schedule, writers, writers, timeout))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ZERO, 8, schedule, writers, writers, timeout))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(5_001), 8, schedule, writers, writers,
                timeout)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(200), 0, schedule, writers, writers,
                timeout)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(200), 10_001, schedule, writers, writers,
                timeout)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(200), 8, null, writers, writers,
                timeout)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(200), 8, schedule, null, writers,
                timeout)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(200), 8, schedule, writers, null,
                timeout)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(200), 8, schedule, writers, writers,
                null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(200), 8, schedule, writers, writers,
                Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(200), 8, schedule, writers, writers,
                Duration.ofMillis(-1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transport(null, clock, Duration.ofMillis(200), 8, schedule, writers, writers,
                Duration.ofSeconds(31))).isInstanceOf(IllegalArgumentException.class);
        assertThat(transport(null, clock, Duration.ofMillis(1), 1, schedule, writers, writers, timeout)).isNotNull();
        assertThat(transport(null, clock, Duration.ofMillis(5_000), 10_000, schedule, writers, writers,
                Duration.ofSeconds(30))).isNotNull();
    }

    @Test
    void tickerQueuesEventsAndStopsSchedulingWhenSessionFinishes() throws Exception {
        var clock = new MutableClock(NOW);
        var schedule = new ManualSchedule();
        var session = session(NOW.plusSeconds(30));
        var stopped = new CountDownLatch(1);
        doAnswer(invocation -> {
            stopped.countDown();
            return null;
        }).when(session).stop();
        when(session.finished()).thenReturn(false);
        when(session.poll(any(Instant.class))).thenReturn(List.of(STATE));
        var writers = writerThread();
        try {
            var transport = inline(session, clock, Duration.ofMillis(200), 8, schedule, writers);
            assertThat(transport.connect(session)).isNotNull();
            assertThat(schedule.intervalMillis).isEqualTo(200L);
            schedule.fire();

            when(session.poll(any(Instant.class))).thenReturn(List.of());
            when(session.finished()).thenReturn(true);
            schedule.fire();

            assertThat(stopped.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(schedule.cancels).isEqualTo(1);
            verify(session, atLeastOnce()).stop();
        } finally {
            writers.shutdownNow();
        }
    }

    @Test
    void pollFailureHaltsSessionAndCancelsTicker() {
        var clock = new MutableClock(NOW);
        var schedule = new ManualSchedule();
        var session = session(NOW.plusSeconds(30));
        when(session.poll(any(Instant.class))).thenThrow(new IllegalStateException("projection failed"));
        var writers = writerThread();
        try {
            var transport = inline(session, clock, Duration.ofMillis(200), 8, schedule, writers);
            assertThat(transport.connect(session)).isNotNull();
            schedule.fire();
            assertThat(schedule.cancels).isEqualTo(1);
            verify(session).stop();
        } finally {
            writers.shutdownNow();
        }
    }

    @Test
    void fullQueueDropsSlowClientWithoutBlockingTicker() throws Exception {
        var clock = new MutableClock(NOW);
        var schedule = new ManualSchedule();
        var session = session(NOW.plusSeconds(30));
        when(session.finished()).thenReturn(false);
        when(session.poll(any(Instant.class))).thenReturn(List.of(STATE));
        var writers = new HoldingExecutor();
        var transport = inline(session, clock, Duration.ofMillis(200), 1, schedule, writers);
        assertThat(transport.connect(session)).isNotNull();

        schedule.fire();
        assertThat(schedule.cancels).isZero();
        verify(session, times(0)).stop();

        schedule.fire();
        assertThat(schedule.cancels).isEqualTo(1);
        verify(session, atLeastOnce()).stop();
        writers.runWhenReleased();
        assertThat(writers.awaitFinished()).isTrue();
        verify(session, atLeastOnce()).stop();
    }

    @Test
    void scheduleFailureReleasesSessionWithoutStartingWriter() {
        var clock = new MutableClock(NOW);
        var session = session(NOW.plusSeconds(30));
        var executed = new AtomicBoolean();
        Executor writers = command -> executed.set(true);
        SseStreamTransport.Schedule failing = (task, millis) -> {
            throw new IllegalStateException("scheduler closed");
        };
        var transport = transport(session, clock, Duration.ofMillis(200), 8, failing, writers, Runnable::run,
                Duration.ofSeconds(5));
        assertThatThrownBy(() -> transport.connect(session)).isInstanceOf(IllegalStateException.class);
        verify(session).stop();
        assertThat(executed).isFalse();
    }

    @Test
    void writerRejectionCancelsTickerAndReleasesSession() {
        var clock = new MutableClock(NOW);
        var schedule = new ManualSchedule();
        var session = session(NOW.plusSeconds(30));
        Executor writers = command -> {
            throw new RejectedExecutionException("writer pool full");
        };
        var transport = inline(session, clock, Duration.ofMillis(200), 8, schedule, writers);
        assertThatThrownBy(() -> transport.connect(session)).isInstanceOf(RejectedExecutionException.class);
        assertThat(schedule.cancels).isEqualTo(1);
        verify(session).stop();
    }

    @Test
    void blockedPollDoesNotBlockSchedulerOrOtherConnections() throws Exception {
        var clock = new MutableClock(NOW);
        var schedule = new RecordingSchedule();
        var writers = writerThread();
        var polls = Executors.newVirtualThreadPerTaskExecutor();
        var releaseFirst = new CountDownLatch(1);
        var firstStarted = new CountDownLatch(1);
        var secondPolled = new CountDownLatch(1);
        var slow = session(NOW.plusSeconds(30));
        when(slow.finished()).thenReturn(false);
        doAnswer(invocation -> {
            firstStarted.countDown();
            assertThat(releaseFirst.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of(STATE);
        }).when(slow).poll(any(Instant.class));
        var fast = session(NOW.plusSeconds(30));
        when(fast.finished()).thenReturn(false);
        doAnswer(invocation -> {
            secondPolled.countDown();
            return List.of();
        }).when(fast).poll(any(Instant.class));
        try {
            var transport = transport(slow, clock, Duration.ofMillis(200), 8, schedule, writers, polls,
                    Duration.ofSeconds(5));
            transport.connect(slow);
            transport.connect(fast);
            long started = System.nanoTime();
            schedule.fire(0);
            long dispatchMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertThat(dispatchMillis).isLessThan(500L);
            assertThat(firstStarted.await(2, TimeUnit.SECONDS)).isTrue();

            long secondStarted = System.nanoTime();
            schedule.fire(1);
            assertThat(secondPolled.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - secondStarted)).isLessThan(1_000L);
        } finally {
            releaseFirst.countDown();
            polls.shutdownNow();
            writers.shutdownNow();
        }
    }

    @Test
    void tickIsSkippedWhilePreviousPollOfSameConnectionIsStillRunning() throws Exception {
        var clock = new MutableClock(NOW);
        var schedule = new ManualSchedule();
        var polls = new QueueingExecutor();
        var writers = writerThread();
        var session = session(NOW.plusSeconds(30));
        when(session.finished()).thenReturn(false);
        when(session.poll(any(Instant.class))).thenReturn(List.of());
        try {
            var transport = transport(session, clock, Duration.ofMillis(200), 8, schedule, writers, polls,
                    Duration.ofSeconds(5));
            transport.connect(session);

            schedule.fire();
            schedule.fire();
            assertThat(polls.tasks).hasSize(1);

            assertThat(polls.next()).isNotNull().satisfies(Runnable::run);
            verify(session, times(1)).poll(any(Instant.class));

            schedule.fire();
            assertThat(polls.tasks).hasSize(1);
        } finally {
            writers.shutdownNow();
        }
    }

    @Test
    void stuckPollTimesOutAndReleasesSession() throws Exception {
        var clock = new MutableClock(NOW);
        var schedule = new ManualSchedule();
        var polls = Executors.newVirtualThreadPerTaskExecutor();
        var writers = writerThread();
        var session = session(NOW.plusSeconds(30));
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        doAnswer(invocation -> {
            stopped.countDown();
            return null;
        }).when(session).stop();
        when(session.finished()).thenReturn(false);
        doAnswer(invocation -> {
            started.countDown();
            try {
                Thread.sleep(10_000L);
            } catch (InterruptedException interrupt) {
                interrupted.countDown();
                throw new IllegalStateException(interrupt);
            }
            return List.of();
        }).when(session).poll(any(Instant.class));
        try {
            var transport = transport(session, clock, Duration.ofMillis(200), 8, schedule, writers, polls,
                    Duration.ofMillis(50));
            transport.connect(session);
            schedule.fire();
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(interrupted.await(150, TimeUnit.MILLISECONDS)).isFalse();

            schedule.fire();

            assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(stopped.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(schedule.cancels).isEqualTo(1);
            verify(session, times(1)).poll(any(Instant.class));
        } finally {
            polls.shutdownNow();
            writers.shutdownNow();
        }
    }
}
