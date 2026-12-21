package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.MutableClock;
import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.application.PageSnapshot;
import cn.edu.cumt.seatmap.application.PageSnapshot.SeatState;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatStreamService;
import cn.edu.cumt.seatmap.application.SeatStreamService.Current;
import cn.edu.cumt.seatmap.application.SeatStreamService.Denial;
import cn.edu.cumt.seatmap.application.SeatStreamService.LayoutChanged;
import cn.edu.cumt.seatmap.application.SeatStreamService.LayoutMissing;
import cn.edu.cumt.seatmap.application.SeatStreamService.LayoutState;
import cn.edu.cumt.seatmap.application.SeatStreamService.Lookup;
import cn.edu.cumt.seatmap.application.SeatStreamService.StreamPage;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class StreamControllerTest {
    private static final Instant OPENED = Instant.parse("2026-12-16T02:10:00Z");
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-ref", true);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final RoomEligibility ELIGIBLE = new RoomEligibility("R1", LocalDate.parse("2026-12-16"), "S3",
            "3-4", "AVAILABLE", null, "notice-1", "rule-1", OPENED.minusSeconds(600).atOffset(ZoneOffset.UTC),
            OPENED.plusSeconds(2 * 3600).atOffset(ZoneOffset.UTC));

    private MutableClock clock;
    private FakePages pages;
    private FakeProjection projection;
    private FakeEligibility eligibility;
    private FakeAudit audit;
    private Identity identity;
    private SeatStreamService service;
    private ManualSchedule schedule;
    private ExecutorService writers;
    private SseStreamTransport transport;
    private MockMvc mvc;
    private StreamPage page;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(OPENED);
        pages = new FakePages();
        projection = new FakeProjection();
        eligibility = new FakeEligibility();
        audit = new FakeAudit();
        identity = new Identity();
        service = new SeatStreamService(eligibility, pages, projection, audit, clock, Duration.ofSeconds(2));
        schedule = new ManualSchedule();
        writers = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "stream-controller-test-writer");
            thread.setDaemon(true);
            return thread;
        });
        transport = new SseStreamTransport(clock, Duration.ofMillis(200), 8, schedule, writers, Runnable::run,
                Duration.ofSeconds(5));
        mvc = MockMvcBuilders.standaloneSetup(new StreamController(identity, service, transport))
                .setControllerAdvice(new DetailErrorAdvice()).build();
        baseline();
    }

    @AfterEach
    void tearDown() {
        writers.shutdownNow();
    }

    private void baseline() {
        clock.set(OPENED);
        pages.calls = 0;
        pages.failure = null;
        projection.calls = 0;
        projection.failure = null;
        eligibility.calls = 0;
        eligibility.failure = null;
        eligibility.result = Optional.of(ELIGIBLE);
        audit.denials.clear();
        audit.closed.clear();
        identity.failure = null;
        schedule.task = null;
        schedule.intervalMillis = 0;
        schedule.cancels = 0;
        var snapshot = new PageSnapshot(cn.edu.cumt.seatmap.application.DetailPage.Source.LIVE,
                OPENED.atOffset(ZoneOffset.UTC), null, Map.of("k_a", new SeatState(DisplayState.FREE, false)));
        page = new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 2,
                Map.of("k_a", "pos-a"), snapshot);
        pages.lookup = new SeatStreamService.Found(page);
        projection.current = new LayoutState(2, Map.of("pos-a", free(OPENED, false)));
    }

    private static SeatObservation free(Instant lastValid, Boolean restricted) {
        return new SeatObservation(SeatObservation.State.FREE, "LIVE", lastValid, true, null, null, restricted);
    }

    private MvcResult call(String roomId, String pageId, String traceId, Principal principal) throws Exception {
        var builder = get("/api/v1/seatmap/rooms/{roomId}/stream", roomId);
        if (pageId != null) {
            builder.header("X-Page-Id", pageId);
        }
        if (traceId != null) {
            builder.header("X-Trace-Id", traceId);
        }
        if (principal != null) {
            builder.principal(principal);
        }
        return mvc.perform(builder).andReturn();
    }

    private void assertFailure(MvcResult result, int code, UUID traceId, String message) throws Exception {
        var response = result.getResponse();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).isEqualTo(code / 100);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.getHeader("X-Trace-Id")).isEqualTo(traceId.toString());
        assertThat(result.getRequest().isAsyncStarted()).isFalse();
        JsonNode json = JSON.readTree(body);
        assertThat(json.size()).isEqualTo(4);
        assertThat(json.path("code").intValue()).isEqualTo(code);
        assertThat(json.path("message").textValue()).isEqualTo(message);
        assertThat(json.path("traceId").textValue()).isEqualTo(traceId.toString());
        assertThat(json.has("data")).isTrue();
        assertThat(json.get("data").isNull()).isTrue();
        assertThat(body).doesNotContain("pos-a");
    }

    private void assertRandomTraceFailure(MvcResult result) throws Exception {
        String header = result.getResponse().getHeader("X-Trace-Id");
        UUID traceId = UUID.fromString(header);
        assertThat(header).isEqualTo(traceId.toString());
        assertFailure(result, 40001, traceId, "参数缺失或格式错误");
    }

    @Test
    void rejectsMissingDuplicateOrMalformedHeadersAndRoomIdBeforeTouchingDependencies() throws Exception {
        assertFailure(call("R1", null, TRACE.toString(), () -> "student"),
                40001, TRACE, "参数缺失或格式错误");
        assertFailure(call("R1", " ", TRACE.toString(), () -> "student"),
                40001, TRACE, "参数缺失或格式错误");
        assertFailure(mvc.perform(get("/api/v1/seatmap/rooms/{roomId}/stream", "R1")
                .header("X-Page-Id", "pg-1").header("X-Page-Id", "pg-2")
                .header("X-Trace-Id", TRACE.toString()).principal(() -> "student")).andReturn(),
                40001, TRACE, "参数缺失或格式错误");
        assertFailure(call("r".repeat(65), "pg-1", TRACE.toString(), () -> "student"),
                40001, TRACE, "参数缺失或格式错误");

        assertRandomTraceFailure(call("R1", "pg-1", "not-a-uuid", () -> "student"));
        assertRandomTraceFailure(mvc.perform(get("/api/v1/seatmap/rooms/{roomId}/stream", "R1")
                .header("X-Page-Id", "pg-1")
                .header("X-Trace-Id", TRACE.toString())
                .header("X-Trace-Id", UUID.randomUUID().toString())
                .principal(() -> "student")).andReturn());

        assertThat(pages.calls).isZero();
        assertThat(eligibility.calls).isZero();
        assertThat(projection.calls).isZero();
        assertThat(audit.denials).isEmpty();
        assertThat(schedule.task).isNull();
    }

    @Test
    void mapsAuthenticationPageEligibilityLayoutAndDependencyDenialsToJson() throws Exception {
        assertFailure(call("R1", "pg-1", TRACE.toString(), null), 40101, TRACE, "未登录或令牌失效");
        assertThat(pages.calls).isZero();

        baseline();
        pages.lookup = new SeatStreamService.Foreign();
        assertFailure(call("R1", "pg-1", TRACE.toString(), () -> "student"), 40301, TRACE, "角色或对象越权");
        assertThat(eligibility.calls).isZero();

        baseline();
        assertFailure(call("R1", "pg-1", TRACE.toString(), () -> "admin"), 40301, TRACE, "角色或对象越权");
        assertThat(pages.calls).isZero();

        baseline();
        pages.lookup = new SeatStreamService.Missing();
        assertFailure(call("R1", "pg-1", TRACE.toString(), () -> "student"), 40901, TRACE,
                "页面或布局版本冲突，请刷新");

        baseline();
        eligibility.result = Optional.empty();
        assertFailure(call("R1", "pg-1", TRACE.toString(), () -> "student"), 40302, TRACE, "教室当前不可用");
        assertThat(projection.calls).isZero();

        baseline();
        projection.current = new LayoutMissing();
        assertFailure(call("R1", "pg-1", TRACE.toString(), () -> "student"), 40401, TRACE, "资源不存在");

        baseline();
        projection.current = new LayoutChanged(3);
        assertFailure(call("R1", "pg-1", TRACE.toString(), () -> "student"), 40901, TRACE,
                "页面或布局版本冲突，请刷新");

        baseline();
        pages.failure = new DataAccessResourceFailureException("redis secret down");
        var redisDown = call("R1", "pg-1", TRACE.toString(), () -> "student");
        assertFailure(redisDown, 50301, TRACE, "依赖服务暂不可用");
        assertThat(redisDown.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("secret");

        baseline();
        eligibility.failure = new DataAccessResourceFailureException("A down");
        assertFailure(call("R1", "pg-1", TRACE.toString(), () -> "student"), 50301, TRACE, "依赖服务暂不可用");

        baseline();
        projection.failure = new DataAccessResourceFailureException("D down");
        assertFailure(call("R1", "pg-1", TRACE.toString(), () -> "student"), 50301, TRACE, "依赖服务暂不可用");

        baseline();
        pages.failure = new IllegalArgumentException("unexpected leak");
        var unexpected = call("R1", "pg-1", TRACE.toString(), () -> "student");
        assertFailure(unexpected, 50001, TRACE, "服务内部错误");
        assertThat(unexpected.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("leak");

        baseline();
        identity.failure = new IllegalStateException("bearer secret-token");
        var identityFailure = call("R1", "pg-1", TRACE.toString(), () -> "student");
        assertFailure(identityFailure, 50001, TRACE, "服务内部错误");
        assertThat(identityFailure.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("secret-token");
        assertThat(schedule.task).isNull();
    }

    @Test
    void transportFailureAfterPrecheckReturnsInternalErrorWithoutAsyncStream() throws Exception {
        SseStreamTransport.Schedule broken = (task, millis) -> {
            throw new IllegalStateException("scheduler closed");
        };
        var failingTransport = new SseStreamTransport(clock, Duration.ofMillis(200), 8, broken, Runnable::run,
                Runnable::run, Duration.ofSeconds(5));
        MockMvc failingMvc = MockMvcBuilders.standaloneSetup(new StreamController(identity, service, failingTransport))
                .setControllerAdvice(new DetailErrorAdvice()).build();
        MvcResult result = failingMvc.perform(get("/api/v1/seatmap/rooms/{roomId}/stream", "R1")
                .header("X-Page-Id", "pg-1").header("X-Trace-Id", TRACE.toString())
                .principal(() -> "student")).andReturn();

        assertFailure(result, 50001, TRACE, "服务内部错误");
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("scheduler closed");
        assertThat(audit.denials).isEmpty();
    }

    @Test
    void opensTextEventStreamEmitsFrozenEventsWithoutInternalIdsAndCompletesOnLayoutChange() throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/seatmap/rooms/{roomId}/stream", "R1")
                        .header("X-Page-Id", "pg-1").header("X-Trace-Id", TRACE.toString())
                        .principal(() -> "student"))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(result.getResponse().getHeader("X-Trace-Id")).isEqualTo(TRACE.toString());
        assertThat(result.getResponse().getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
        assertThat(result.getRequest().isAsyncStarted()).isTrue();
        assertThat(schedule.intervalMillis).isEqualTo(200L);
        assertThat(schedule.task).isNotNull();

        schedule.fire();
        assertThat(pages.calls).isOne();

        clock.set(OPENED.plusSeconds(1));
        projection.current = new LayoutState(2, Map.of("pos-a", free(OPENED, true)));
        schedule.fire();

        clock.set(OPENED.plusSeconds(2));
        projection.current = new LayoutState(2, Map.of("pos-a", new SeatObservation(SeatObservation.State.OCCUPIED,
                "LIVE", OPENED.plusSeconds(2), true, null, null, true)));
        schedule.fire();
        assertThat(pages.calls).isEqualTo(2);

        clock.set(OPENED.plusSeconds(3));
        projection.current = new LayoutState(2, Map.of("pos-a", new SeatObservation(SeatObservation.State.OCCUPIED,
                "LIVE", OPENED.plusSeconds(2), true, "STREAM_LOST", OPENED.plusSeconds(3), true)));
        schedule.fire();

        clock.set(OPENED.plusSeconds(4));
        projection.current = new LayoutChanged(3);
        schedule.fire();

        result.getAsyncResult(5_000);
        MvcResult completed = mvc.perform(asyncDispatch(result)).andReturn();
        assertThat(completed.getResponse().getStatus()).isEqualTo(200);
        String body = completed.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).isNotBlank();
        assertThat(body).doesNotContain("pos-a");
        assertThat(body).doesNotContain("event:closed");
        assertThat(schedule.cancels).isEqualTo(1);
        assertThat(audit.denials).isEmpty();
        assertThat(audit.closed).isEmpty();

        List<SseEvent> events = parseSse(body);
        assertThat(events).extracting(SseEvent::name)
                .containsExactly("restriction", "state", "invalid", "layout");

        JsonNode restriction = events.get(0).data();
        assertThat(restriction.size()).isEqualTo(3);
        assertThat(restriction.path("layoutVersion").longValue()).isEqualTo(2L);
        assertThat(restriction.path("seatKey").textValue()).isEqualTo("k_a");
        assertThat(restriction.path("restricted").booleanValue()).isTrue();

        JsonNode state = events.get(1).data();
        assertThat(state.size()).isEqualTo(4);
        assertThat(state.path("layoutVersion").longValue()).isEqualTo(2L);
        assertThat(state.path("source").textValue()).isEqualTo("LIVE");
        assertThat(state.path("latestCaptureTime").textValue()).isEqualTo("2026-12-16T02:10:02Z");
        assertThat(state.path("seats").size()).isOne();
        assertThat(state.path("seats").get(0).size()).isEqualTo(2);
        assertThat(state.path("seats").get(0).path("seatKey").textValue()).isEqualTo("k_a");
        assertThat(state.path("seats").get(0).path("displayState").textValue()).isEqualTo("OCCUPIED");

        JsonNode invalid = events.get(2).data();
        assertThat(invalid.size()).isEqualTo(3);
        assertThat(invalid.path("layoutVersion").longValue()).isEqualTo(2L);
        assertThat(invalid.path("invalid").size()).isEqualTo(2);
        assertThat(invalid.path("invalid").path("type").textValue()).isEqualTo("STREAM_LOST");
        assertThat(invalid.path("invalid").path("since").textValue()).isEqualTo("2026-12-16T02:10:03Z");
        assertThat(invalid.path("seatKeys").size()).isOne();
        assertThat(invalid.path("seatKeys").get(0).textValue()).isEqualTo("k_a");

        JsonNode layout = events.get(3).data();
        assertThat(layout.size()).isOne();
        assertThat(layout.path("layoutVersion").longValue()).isEqualTo(3L);
    }

    @Test
    void closedEventEndsStreamAuditsOnceAndDeliversFrozenPayload() throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/seatmap/rooms/{roomId}/stream", "R1")
                        .header("X-Page-Id", "pg-1").header("X-Trace-Id", TRACE.toString())
                        .principal(() -> "student"))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(result.getRequest().isAsyncStarted()).isTrue();

        clock.set(OPENED.plusSeconds(2));
        pages.lookup = new SeatStreamService.Missing();
        schedule.fire();

        result.getAsyncResult(5_000);
        MvcResult completed = mvc.perform(asyncDispatch(result)).andReturn();
        String body = completed.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).isNotBlank();
        assertThat(body).doesNotContain("pos-a");
        List<SseEvent> events = parseSse(body);
        assertThat(events).extracting(SseEvent::name).containsExactly("closed");
        JsonNode closed = events.getFirst().data();
        assertThat(closed.size()).isEqualTo(2);
        assertThat(closed.path("code").intValue()).isEqualTo(40302);
        assertThat(closed.path("message").textValue()).isEqualTo("教室当前不可用");
        assertThat(schedule.cancels).isEqualTo(1);
        assertThat(audit.closed).hasSize(1);
        var recorded = audit.closed.getFirst();
        assertThat(recorded.traceId()).isEqualTo(TRACE);
        assertThat(recorded.caller()).isEqualTo(STUDENT);
        assertThat(recorded.roomId()).isEqualTo("R1");
        assertThat(recorded.layoutVersion()).isEqualTo(2L);
        assertThat(recorded.reason()).isEqualTo("PAGE_REVOKED");
        assertThat(recorded.occurredAt()).isEqualTo(OPENED.plusSeconds(2));
    }

    @Test
    void burstRestrictionChangesExceedingQueueCapacityAreDeliveredInOrderWithoutDisconnect() throws Exception {
        int queueCapacity = 64;
        int seatCount = 100;
        var positions = new LinkedHashMap<String, String>();
        var snapshotSeats = new LinkedHashMap<String, PageSnapshot.SeatState>();
        var observations = new LinkedHashMap<String, SeatObservation>();
        var expectedKeys = new TreeSet<String>();
        for (int index = 0; index < seatCount; index++) {
            String seatKey = String.format("k_%03d", index);
            String posId = String.format("pos-%03d", index);
            positions.put(seatKey, posId);
            snapshotSeats.put(seatKey, new PageSnapshot.SeatState(DisplayState.FREE, false));
            observations.put(posId, new SeatObservation(SeatObservation.State.FREE, "LIVE", OPENED, true,
                    null, null, true));
            expectedKeys.add(seatKey);
        }
        var burstPage = new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 2,
                positions, new PageSnapshot(DetailPage.Source.LIVE, OPENED.atOffset(ZoneOffset.UTC), null,
                snapshotSeats));
        pages.lookup = new SeatStreamService.Found(burstPage);
        projection.current = new LayoutState(2, observations);
        var burstTransport = new SseStreamTransport(clock, Duration.ofMillis(200), queueCapacity, schedule, writers,
                Runnable::run, Duration.ofSeconds(5));
        var burstMvc = MockMvcBuilders.standaloneSetup(new StreamController(identity, service, burstTransport))
                .setControllerAdvice(new DetailErrorAdvice()).build();

        MvcResult result = burstMvc.perform(get("/api/v1/seatmap/rooms/{roomId}/stream", "R1")
                        .header("X-Page-Id", "pg-1").header("X-Trace-Id", TRACE.toString())
                        .principal(() -> "student"))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(result.getRequest().isAsyncStarted()).isTrue();

        schedule.fire();
        projection.current = new LayoutChanged(3);
        schedule.fire();

        result.getAsyncResult(5_000);
        MvcResult completed = burstMvc.perform(asyncDispatch(result)).andReturn();
        String body = completed.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("pos-");
        List<SseEvent> events = parseSse(body);
        assertThat(events).hasSize(seatCount + 1);
        assertThat(events).extracting(SseEvent::name)
                .containsExactlyElementsOf(concatRestrictions(seatCount, "layout"));
        List<String> deliveredKeys = new ArrayList<>();
        for (int index = 0; index < seatCount; index++) {
            JsonNode restriction = events.get(index).data();
            assertThat(restriction.path("layoutVersion").longValue()).isEqualTo(2L);
            assertThat(restriction.path("restricted").booleanValue()).isTrue();
            deliveredKeys.add(restriction.path("seatKey").textValue());
        }
        assertThat(deliveredKeys).containsExactlyElementsOf(expectedKeys);
        assertThat(events.getLast().data().path("layoutVersion").longValue()).isEqualTo(3L);
        assertThat(schedule.cancels).isEqualTo(1);
        assertThat(audit.closed).isEmpty();
    }

    private static List<String> concatRestrictions(int count, String last) {
        var names = new ArrayList<String>(count + 1);
        for (int index = 0; index < count; index++) {
            names.add("restriction");
        }
        names.add(last);
        return names;
    }

    private record SseEvent(String name, JsonNode data) {}

    private static List<SseEvent> parseSse(String body) throws Exception {
        var events = new ArrayList<SseEvent>();
        for (String block : body.split("\n\n")) {
            if (block.isBlank()) {
                continue;
            }
            String name = null;
            JsonNode data = null;
            int fields = 0;
            for (String line : block.split("\n")) {
                if (line.isBlank() || line.startsWith(":")) {
                    continue;
                }
                fields++;
                if (line.startsWith("event:")) {
                    assertThat(name).isNull();
                    name = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    assertThat(data).isNull();
                    data = JSON.readTree(line.substring(5).trim());
                } else {
                    throw new AssertionError("unexpected SSE line: " + line);
                }
            }
            if (name == null && data == null) {
                continue;
            }
            assertThat(name).isNotNull();
            assertThat(data).isNotNull();
            assertThat(fields).isEqualTo(2);
            events.add(new SseEvent(name, data));
        }
        return events;
    }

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

    private static final class Identity implements DetailController.IdentityResolver {
        RuntimeException failure;

        @Override
        public Caller resolve(Principal principal, String roomId) {
            if (failure != null) {
                throw failure;
            }
            if ("admin".equals(principal.getName())) {
                return new Caller("ADMIN", "admin-ref", "admin-session", true);
            }
            return STUDENT;
        }
    }

    private static final class FakePages implements SeatStreamService.Pages {
        Lookup lookup;
        RuntimeException failure;
        int calls;

        @Override
        public Lookup findStream(Caller caller, String roomId, String pageId) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return lookup;
        }
    }

    private static final class FakeProjection implements SeatStreamService.Projection {
        Current current;
        RuntimeException failure;
        int calls;

        @Override
        public Current read(String roomId, long pageVersion) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return current;
        }
    }

    private static final class FakeEligibility implements SeatMapQuery.EligibilityPort {
        Optional<RoomEligibility> result = Optional.empty();
        RuntimeException failure;
        int calls;

        @Override
        public Optional<RoomEligibility> lookup(RoomSlot requested, UUID traceId) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }

    private static final class FakeAudit implements SeatStreamService.Audit {
        record Recorded(UUID traceId, Caller caller, String roomId, Denial denial, Instant occurredAt) {}

        record ClosedRecord(UUID traceId, Caller caller, String roomId, long layoutVersion, String reason,
                            Instant occurredAt) {}

        final List<Recorded> denials = new ArrayList<>();
        final List<ClosedRecord> closed = new ArrayList<>();

        @Override
        public void record(UUID traceId, Caller caller, String roomId, Denial denial, Instant occurredAt) {
            denials.add(new Recorded(traceId, caller, roomId, denial, occurredAt));
        }

        @Override
        public void closed(UUID traceId, Caller caller, String roomId, long layoutVersion, String reason,
                           Instant occurredAt) {
            closed.add(new ClosedRecord(traceId, caller, roomId, layoutVersion, reason, occurredAt));
        }
    }
}
