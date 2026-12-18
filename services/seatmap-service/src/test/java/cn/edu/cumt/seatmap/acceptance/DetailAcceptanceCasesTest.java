package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.application.PageSnapshot;
import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import cn.edu.cumt.seatmap.infrastructure.JdbcAccessAudit;
import cn.edu.cumt.seatmap.infrastructure.JdbcLayoutProjection;
import cn.edu.cumt.seatmap.infrastructure.JdbcProjectionEventStore;
import cn.edu.cumt.seatmap.infrastructure.ResourceCatalog;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * D-01-T3 本地验收用例：TC-D-001/004/007/012。
 * 使用内存 H2（按冻结迁移补充 CHECK/唯一/FK 约束，但不代表 MySQL 的锁与 upsert 行为）、
 * 本机回环模拟 A、以及真实 Controller → SeatMapQuery → SnapshotReader → 投影/审计链路；
 * UI-21、共享环境、真实 MySQL/Redis 与真实 A/B 联调不在本测试范围。
 */
class DetailAcceptanceCasesTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ROOM = "B2-A203";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S3";
    private static final String TRACE_HEADER = "X-Trace-Id";
    private static final UUID TRACE = UUID.fromString("92256538-b4d3-4b36-a5af-770db548e126");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final Instant START = Instant.parse("2026-12-16T02:30:00Z");

    private static final String V1_LAYOUT = """
            {"roomId":"B2-A203","layoutVersion":1,"capacity":4,"gridRows":2,"gridCols":2,
             "publishedAt":"2026-12-16T09:00:00+08:00","seats":[
             {"posId":"internal-p1","row":1,"col":1,"x":0,"y":0},
             {"posId":"internal-p2","row":1,"col":2,"x":1.5,"y":0},
             {"posId":"internal-p3","row":2,"col":1,"x":0,"y":1.5},
             {"posId":"internal-p4","row":2,"col":2,"x":1.5,"y":1.5}]}
            """;
    private static final String V2_LAYOUT = """
            {"roomId":"B2-A203","layoutVersion":2,"capacity":6,"gridRows":3,"gridCols":2,
             "publishedAt":"2026-12-16T10:00:00+08:00","seats":[
             {"posId":"internal-p1","row":2,"col":2,"x":2.5,"y":2},
             {"posId":"internal-p5","row":1,"col":1,"x":0,"y":0},
             {"posId":"internal-p6","row":1,"col":2,"x":1,"y":0},
             {"posId":"internal-p7","row":2,"col":1,"x":0.25,"y":1.25},
             {"posId":"internal-p8","row":3,"col":1,"x":0,"y":2},
             {"posId":"internal-p9","row":3,"col":2,"x":1,"y":2}]}
            """;

    private record HttpDetail(String pageId, JsonNode data, String raw) {}

    private enum EligibilityFault { NONE, HTTP_503, MALFORMED, MISSING_TRACE_HEADER, TIMEOUT }

    private final String credential = UUID.randomUUID().toString();
    private JdbcTemplate jdbc;
    private JdbcLayoutProjection projection;
    private JdbcProjectionEventStore store;
    private ProjectionSyncService sync;
    private FakeResource resourceServer;
    private ResourceEligibilityClient resource;
    private ResourceCatalog catalog;
    private InMemoryPages pages;
    private MutableClock clock;
    private SeatMapQuery query;

    @BeforeEach
    void setUp() throws IOException {
        var db = new DriverManagerDataSource("jdbc:h2:mem:accept_" + UUID.randomUUID().toString()
                .replace("-", "") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE layout_projection (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  capacity INT NOT NULL, published_at TIMESTAMP(3) NOT NULL,
                  projected_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  PRIMARY KEY (room_id, layout_version),
                  CONSTRAINT ck_layout_room CHECK (LENGTH(TRIM(room_id)) > 0),
                  CONSTRAINT ck_layout_version CHECK (layout_version > 0),
                  CONSTRAINT ck_layout_capacity CHECK (capacity > 0))
                """);
        jdbc.execute("""
                CREATE TABLE layout_position (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, row_no SMALLINT, col_no SMALLINT,
                  x DECIMAL(14,6) NOT NULL, y DECIMAL(14,6) NOT NULL,
                  PRIMARY KEY (room_id, layout_version, pos_id),
                  CONSTRAINT uk_position_grid UNIQUE (room_id, layout_version, row_no, col_no),
                  CONSTRAINT uk_position_xy UNIQUE (room_id, layout_version, x, y),
                  CONSTRAINT fk_position_layout FOREIGN KEY (room_id, layout_version)
                    REFERENCES layout_projection (room_id, layout_version),
                  CONSTRAINT ck_position_id CHECK (LENGTH(TRIM(pos_id)) > 0),
                  CONSTRAINT ck_position_grid CHECK ((row_no IS NULL AND col_no IS NULL)
                    OR (row_no IS NOT NULL AND col_no IS NOT NULL)))
                """);
        jdbc.execute("""
                CREATE TABLE layout_head (room_id VARCHAR(64) NOT NULL PRIMARY KEY,
                  layout_version INT NOT NULL, switched_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  CONSTRAINT fk_head_layout FOREIGN KEY (room_id, layout_version)
                    REFERENCES layout_projection (room_id, layout_version))
                """);
        jdbc.execute("""
                CREATE TABLE seat_display_state (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, display_state VARCHAR(24) NOT NULL DEFAULT 'UNCONFIRMED',
                  camera_id VARCHAR(64), session_id VARCHAR(64), source VARCHAR(16),
                  capture_time TIMESTAMP(3), publish_time TIMESTAMP(3),
                  last_valid_capture_time TIMESTAMP(3), valid BOOLEAN NOT NULL DEFAULT FALSE,
                  invalid_type VARCHAR(24), signal_at TIMESTAMP(3),
                  restricted BOOLEAN, restriction_at TIMESTAMP(3),
                  updated_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  PRIMARY KEY (room_id, layout_version, pos_id),
                  CONSTRAINT fk_display_position FOREIGN KEY (room_id, layout_version, pos_id)
                    REFERENCES layout_position (room_id, layout_version, pos_id),
                  CONSTRAINT ck_display_enum CHECK (display_state IN
                    ('FREE','OCCUPIED','UNCONFIRMED','RESERVED_BY_ITEM')),
                  CONSTRAINT ck_display_valid CHECK (valid = TRUE OR display_state = 'UNCONFIRMED'),
                  CONSTRAINT ck_display_frame CHECK (
                    (capture_time IS NULL AND publish_time IS NULL AND source IS NULL AND
                     camera_id IS NULL AND session_id IS NULL AND last_valid_capture_time IS NULL AND valid = FALSE)
                    OR
                    (capture_time IS NOT NULL AND publish_time IS NOT NULL AND publish_time >= capture_time
                     AND source IS NOT NULL AND source IN ('SIMULATED','LIVE')
                     AND camera_id IS NOT NULL AND LENGTH(TRIM(camera_id)) > 0
                     AND session_id IS NOT NULL AND LENGTH(TRIM(session_id)) > 0
                     AND (last_valid_capture_time IS NULL OR last_valid_capture_time <= capture_time)
                     AND (valid = FALSE OR (last_valid_capture_time IS NOT NULL
                          AND last_valid_capture_time = capture_time)))),
                  CONSTRAINT ck_display_signal CHECK (invalid_type IS NULL OR
                    (signal_at IS NOT NULL AND invalid_type IN ('PAUSED','STREAM_LOST','INFERENCE_FAILED','STALE'))),
                  CONSTRAINT ck_display_restriction CHECK (
                    (restricted IS NULL AND restriction_at IS NULL) OR
                    (restricted IS NOT NULL AND (restricted = FALSE OR restricted = TRUE)
                     AND restriction_at IS NOT NULL)))
                """);
        jdbc.execute("""
                CREATE TABLE inbox_event (event_id CHAR(36) NOT NULL PRIMARY KEY,
                  event_type VARCHAR(32) NOT NULL, schema_version INT NOT NULL,
                  object_hash VARBINARY(32) NOT NULL, business_version VARCHAR(64) NOT NULL,
                  occurred_at TIMESTAMP(3) NOT NULL, payload_hash VARBINARY(32) NOT NULL,
                  trace_id CHAR(36) NOT NULL, processed_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  UNIQUE (event_type, object_hash, business_version, occurred_at),
                  CONSTRAINT ck_inbox_event CHECK (event_type IN ('layout.changed','room.eligibility.changed',
                    'seat.state.published','monitor.invalid','restriction.changed')),
                  CONSTRAINT ck_inbox_version CHECK (schema_version > 0 AND LENGTH(TRIM(business_version)) > 0),
                  CONSTRAINT ck_inbox_ids CHECK (LENGTH(event_id) = 36 AND LENGTH(trace_id) = 36))
                """);
        jdbc.execute("""
                CREATE TABLE display_audit_log (audit_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                  log_id CHAR(36) NOT NULL, trace_id CHAR(36) NOT NULL, event_type VARCHAR(32) NOT NULL,
                  log_level VARCHAR(8) NOT NULL, service_version VARCHAR(32) NOT NULL,
                  operator_role VARCHAR(24) NOT NULL, operator_ref VARCHAR(64) NOT NULL,
                  room_id VARCHAR(64), layout_version INT, error_code INT NOT NULL,
                  reason_code VARCHAR(48) NOT NULL, last_valid_capture_time TIMESTAMP(3),
                  target_at TIMESTAMP(3), occurred_at TIMESTAMP(3) NOT NULL,
                  written_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
                  CONSTRAINT uk_audit_log UNIQUE (log_id),
                  CONSTRAINT ck_audit_ids CHECK (LENGTH(log_id) = 36 AND LENGTH(trace_id) = 36),
                  CONSTRAINT ck_audit_event CHECK (event_type IN ('ACCESS_DENIED','LAYOUT_SWITCH','FRAME_DROPPED',
                    'MONITOR_INVALID','MONITOR_RECOVERED','RESTRICTION_CHANGED','FEEDBACK_HANDOFF',
                    'REPLAY_ACCESS','ROOM_CLOSED','SYNC_FAILED','EVENT_CONFLICT','SECURITY_DENIED')),
                  CONSTRAINT ck_audit_level CHECK (log_level IN ('INFO','WARN','ERROR')),
                  CONSTRAINT ck_audit_actor CHECK (LENGTH(TRIM(operator_ref)) > 0 AND
                    LENGTH(TRIM(operator_role)) > 0 AND LENGTH(TRIM(service_version)) > 0),
                  CONSTRAINT ck_audit_room CHECK ((room_id IS NULL OR LENGTH(TRIM(room_id)) > 0)
                    AND (layout_version IS NULL OR (room_id IS NOT NULL AND layout_version > 0))),
                  CONSTRAINT ck_audit_reason CHECK (LENGTH(TRIM(reason_code)) > 0))
                """);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        projection = new JdbcLayoutProjection(jdbc, tx);
        store = new JdbcProjectionEventStore(jdbc, tx, projection);
        resourceServer = new FakeResource();
        resource = new ResourceEligibilityClient(URI.create(resourceServer.baseUrl), Duration.ofSeconds(2),
                () -> credential);
        catalog = new ResourceCatalog(resource, Duration.ofSeconds(2));
        pages = new InMemoryPages();
        clock = new MutableClock(START);
        query = queryWith(resource, catalog);
        sync = new ProjectionSyncService((roomId, version, traceId) -> catalog.fetch(roomId, version, traceId),
                store, catalog::invalidate);
    }

    private SeatMapQuery queryWith(ResourceEligibilityClient client, ResourceCatalog resourceCatalog) {
        var reader = new DetailSnapshotReader(resourceCatalog, projection, pages, clock);
        return new SeatMapQuery(client, reader, new JdbcAccessAudit(jdbc, "test"), clock);
    }

    @AfterEach
    void tearDown() {
        resourceServer.close();
    }

    @Test
    void tcD001TwoLayoutsMatchEveryPositionAndCapacity() throws Exception {
        resourceServer.latestVersion = 1;
        var first = httpDetail();
        assertLayoutMatches(first, V1_LAYOUT);
        assertThat(first.data().path("noticeSlot").textValue()).isEqualTo("3-4");
        assertThat(first.data().at("/room/building").textValue()).isEqualTo("博学楼2号楼");
        assertThat(first.data().at("/room/floor").intValue()).isEqualTo(2);
        assertThat(first.data().at("/room/roomNo").textValue()).isEqualTo("A203");
        assertThat(first.data().path("source").isNull()).isTrue();
        assertThat(first.data().path("latestCaptureTime").isNull()).isTrue();
        assertThat(first.data().path("invalid").isNull()).isTrue();
        assertThat(first.data().path("highlightFlag").booleanValue()).isFalse();
        assertThat(allSeatsUnconfirmed(first)).isTrue();
        assertThat(pages.saved.get(first.pageId()).caller()).isEqualTo(STUDENT);

        resourceServer.latestVersion = 2;
        assertThat(sync.handle(layoutChanged(2))).isEqualTo(Outcome.APPLIED);
        var second = httpDetail();
        assertLayoutMatches(second, V2_LAYOUT);
        assertThat(second.pageId()).isNotEqualTo(first.pageId());
        assertThat(allSeatsUnconfirmed(second)).isTrue();
        assertThat(jdbc.queryForObject("SELECT layout_version FROM layout_head WHERE room_id = ?",
                Integer.class, ROOM)).isEqualTo(2);
    }

    @Test
    void tcD004BStateRefreshMapsFourStatesAndCaptureTime() throws Exception {
        assertLayoutMatches(httpDetail(), V1_LAYOUT);
        Instant firstCapture = Instant.parse("2026-12-16T02:29:50Z");
        assertThat(sync.handle(frame(UUID.randomUUID(), 2, 1, firstCapture, List.of(
                new SeatUpdate("internal-p1", SeatState.AVAILABLE, true),
                new SeatUpdate("internal-p2", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-p3", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("internal-p4", SeatState.UNKNOWN, false))))).isEqualTo(Outcome.APPLIED);

        var first = httpDetail();
        assertLayoutMatches(first, V1_LAYOUT);
        assertThat(state(first, "internal-p1")).isEqualTo("FREE");
        assertThat(state(first, "internal-p2")).isEqualTo("OCCUPIED");
        assertThat(state(first, "internal-p3")).isEqualTo("RESERVED_BY_ITEM");
        assertThat(state(first, "internal-p4")).isEqualTo("UNCONFIRMED");
        assertThat(parseTimestamp(first.data().path("latestCaptureTime")).toInstant()).isEqualTo(firstCapture);
        assertThat(first.data().path("source").textValue()).isEqualTo("LIVE");
        assertThat(first.data().path("invalid").isNull()).isTrue();
        assertThat(first.data().path("highlightFlag").booleanValue()).isFalse();

        Instant secondCapture = Instant.parse("2026-12-16T02:29:55Z");
        assertThat(sync.handle(frame(UUID.randomUUID(), 3, 1, secondCapture, List.of(
                new SeatUpdate("internal-p1", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-p2", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-p3", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("internal-p4", SeatState.UNKNOWN, false))))).isEqualTo(Outcome.APPLIED);
        var second = httpDetail();
        assertThat(state(second, "internal-p1")).isEqualTo("OCCUPIED");
        assertThat(state(second, "internal-p2")).isEqualTo("OCCUPIED");
        assertThat(state(second, "internal-p3")).isEqualTo("RESERVED_BY_ITEM");
        assertThat(parseTimestamp(second.data().path("latestCaptureTime")).toInstant()).isEqualTo(secondCapture);

        clock.set(secondCapture.plusSeconds(90));
        var atBoundary = httpDetail();
        assertThat(state(atBoundary, "internal-p1")).isEqualTo("OCCUPIED");
        assertThat(atBoundary.data().path("invalid").isNull()).isTrue();
        assertThat(parseTimestamp(atBoundary.data().path("latestCaptureTime")).toInstant())
                .isEqualTo(secondCapture);

        clock.set(secondCapture.plusSeconds(90).plusMillis(1));
        var stale = httpDetail();
        assertThat(state(stale, "internal-p1")).isEqualTo("UNCONFIRMED");
        assertThat(state(stale, "internal-p2")).isEqualTo("UNCONFIRMED");
        assertThat(stale.data().path("invalid").path("type").textValue()).isEqualTo("STALE");
        assertThat(parseTimestamp(stale.data().path("invalid").path("since")).toInstant())
                .isEqualTo(secondCapture.plusSeconds(90));
        assertThat(parseTimestamp(stale.data().path("latestCaptureTime")).toInstant())
                .isEqualTo(secondCapture);
        assertThat(stale.data().path("highlightFlag").booleanValue()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"CLOSED", "DISABLED", "NO_NOTICE", "EXPIRED", "NOT_LISTED", "SOURCE_UNAVAILABLE"})
    void tcD007UnavailableEligibilityRejectsDirectDetailWithAudit(String reason) throws Exception {
        resourceServer.eligibility = "UNAVAILABLE";
        resourceServer.reason = reason;
        assertForbiddenByHttp("eligibility=" + reason);
        assertThat(resourceServer.layoutCalls.get()).isZero();
        assertThat(pages.saved).isEmpty();
        assertThat(auditCount("ACCESS_DENIED", 40302)).isEqualTo(1);
        assertAuditReasonWhitelisted(40302);
    }

    @ParameterizedTest
    @ValueSource(strings = {"HTTP_503", "MALFORMED", "MISSING_TRACE_HEADER"})
    void tcD007UnconfirmableEligibilityRejectsDirectDetailWithAudit(String fault) throws Exception {
        resourceServer.eligibilityFault = EligibilityFault.valueOf(fault);
        assertCannotConfirmEligibility(fault);
    }

    @Test
    void tcD007EligibilityTimeoutRejectsDirectDetailWithAudit() throws Exception {
        resourceServer.eligibilityFault = EligibilityFault.TIMEOUT;
        resourceServer.delayMillis = 400;
        var shortClient = new ResourceEligibilityClient(URI.create(resourceServer.baseUrl),
                Duration.ofMillis(100), () -> credential);
        var shortCatalog = new ResourceCatalog(shortClient, Duration.ZERO);
        query = queryWith(shortClient, shortCatalog);
        assertCannotConfirmEligibility("TIMEOUT");
    }

    @Test
    void tcD007ClosedRoomInListStillRejectsWithoutFetchingLayout() throws Exception {
        resourceServer.temporarilyClosed = true;
        assertForbiddenByHttp("temporarilyClosed");
        assertThat(resourceServer.layoutCalls.get()).isZero();
        assertThat(pages.saved).isEmpty();
        assertThat(auditCount("ACCESS_DENIED", 40302)).isEqualTo(1);
        assertAuditReasonWhitelisted(40302);
    }

    @Test
    void tcD012LayoutChangeRemapsWithoutInheritingStateAndBlocksOldFrames() throws Exception {
        var firstPage = httpDetail();
        assertLayoutMatches(firstPage, V1_LAYOUT);
        var oldKeys = seatKeys(firstPage);
        Instant oldCapture = Instant.parse("2026-12-16T02:29:40Z");
        UUID initialEvent = UUID.randomUUID();
        assertThat(sync.handle(frame(initialEvent, 2, 1, oldCapture, List.of(
                new SeatUpdate("internal-p1", SeatState.AVAILABLE, true),
                new SeatUpdate("internal-p2", SeatState.UNKNOWN, false),
                new SeatUpdate("internal-p3", SeatState.UNKNOWN, false),
                new SeatUpdate("internal-p4", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);
        assertThat(inboxCount(initialEvent)).isOne();
        var observed = httpDetail();
        assertThat(state(observed, "internal-p1")).isEqualTo("FREE");
        assertThat(state(observed, "internal-p4")).isEqualTo("FREE");

        resourceServer.latestVersion = 2;
        assertThat(sync.handle(layoutChanged(2))).isEqualTo(Outcome.APPLIED);
        assertThat(jdbc.queryForObject("SELECT layout_version FROM layout_head WHERE room_id = ?",
                Integer.class, ROOM)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seat_display_state WHERE layout_version = 2 "
                + "AND display_state = 'UNCONFIRMED' AND valid = FALSE", Integer.class)).isEqualTo(6);

        var remapped = httpDetail();
        assertLayoutMatches(remapped, V2_LAYOUT);
        assertThat(remapped.pageId()).isNotEqualTo(firstPage.pageId());
        assertThat(seatKeys(remapped)).doesNotContainAnyElementsOf(oldKeys);
        assertThat(allSeatsUnconfirmed(remapped)).isTrue();

        Instant lateOldVersion = Instant.parse("2026-12-16T02:29:50Z");
        UUID oldVersionEvent = UUID.randomUUID();
        assertThat(sync.handle(frame(oldVersionEvent, 4, 1, lateOldVersion, List.of(
                new SeatUpdate("internal-p1", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-p2", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-p3", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-p4", SeatState.OCCUPIED, true))))).isEqualTo(Outcome.STALE);
        assertThat(inboxCount(oldVersionEvent)).as("旧版帧不得写入 inbox_event").isZero();
        var unchanged = httpDetail();
        assertLayoutMatches(unchanged, V2_LAYOUT);
        assertThat(allSeatsUnconfirmed(unchanged)).isTrue();

        Instant newVersionCapture = Instant.parse("2026-12-16T02:29:55Z");
        UUID newVersionEvent = UUID.randomUUID();
        assertThat(sync.handle(frame(newVersionEvent, 5, 2, newVersionCapture, List.of(
                new SeatUpdate("internal-p1", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-p5", SeatState.AVAILABLE, true),
                new SeatUpdate("internal-p6", SeatState.UNKNOWN, false),
                new SeatUpdate("internal-p7", SeatState.UNKNOWN, false),
                new SeatUpdate("internal-p8", SeatState.AVAILABLE, true),
                new SeatUpdate("internal-p9", SeatState.RESERVED_BY_ITEM, true))))).isEqualTo(Outcome.APPLIED);
        assertThat(inboxCount(newVersionEvent)).isOne();
        var refreshed = httpDetail();
        assertLayoutMatches(refreshed, V2_LAYOUT);
        assertThat(state(refreshed, "internal-p1")).isEqualTo("OCCUPIED");
        assertThat(state(refreshed, "internal-p5")).isEqualTo("FREE");
        assertThat(state(refreshed, "internal-p6")).isEqualTo("UNCONFIRMED");
        assertThat(state(refreshed, "internal-p8")).isEqualTo("FREE");
        assertThat(state(refreshed, "internal-p9")).isEqualTo("RESERVED_BY_ITEM");
        assertThat(parseTimestamp(refreshed.data().path("latestCaptureTime")).toInstant())
                .isEqualTo(newVersionCapture);
        assertThat(jdbc.queryForObject("SELECT display_state FROM seat_display_state "
                + "WHERE layout_version = 1 AND pos_id = 'internal-p1'", String.class)).isEqualTo("FREE");
    }

    @Test
    void testSchemaEnforcesFrozenDisplayAndAuditChecks() throws Exception {
        httpDetail();
        LocalDateTime capture = LocalDateTime.ofInstant(Instant.parse("2026-12-16T02:29:50Z"), ZoneOffset.UTC);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE seat_display_state
                   SET capture_time = ?, publish_time = ?, camera_id = 'CAM1', session_id = 'S1',
                       source = 'REPLAY', valid = FALSE
                 WHERE room_id = ? AND layout_version = 1 AND pos_id = 'internal-p1'
                """, capture, capture.plusSeconds(1), ROOM))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE seat_display_state SET display_state = 'BROKEN'
                 WHERE room_id = ? AND layout_version = 1 AND pos_id = 'internal-p1'
                """, ROOM))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO display_audit_log
                  (log_id, trace_id, event_type, log_level, service_version, operator_role, operator_ref,
                   room_id, error_code, reason_code, occurred_at)
                VALUES (?, ?, 'ACCESS_DENIED', 'WARN', 'test', 'STUDENT', 'student-ref', ?, 40302, '   ',
                        CURRENT_TIMESTAMP)
                """, UUID.randomUUID().toString(), TRACE.toString(), ROOM))
                .isInstanceOf(DataAccessException.class);
    }

    private HttpDetail httpDetail() throws Exception {
        var response = mockMvc().perform(get("/api/v1/seatmap/rooms/{roomId}", ROOM)
                        .principal(() -> "student")
                        .param("date", DATE).param("slot", SLOT)
                        .param("recommendId", "rec-16").param("tideRuleVersion", "tide-v1")
                        .param("floorCostVersion", "floor-v2")
                        .header(TRACE_HEADER, TRACE.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string(TRACE_HEADER, TRACE.toString()))
                .andReturn().getResponse();
        String pageId = response.getHeader("X-Page-Id");
        assertThat(pageId).isNotBlank().doesNotContain("internal-");
        byte[] bytes = response.getContentAsByteArray();
        String raw = new String(bytes, StandardCharsets.UTF_8);
        JsonNode body = JSON.readTree(bytes);
        assertThat(body.isObject()).isTrue();
        assertThat(fieldNames(body)).containsExactlyInAnyOrder("code", "message", "traceId", "data");
        assertThat(body.path("code").isIntegralNumber()).isTrue();
        assertThat(body.path("code").intValue()).isZero();
        assertThat(body.path("message").textValue()).isEqualTo("ok");
        assertThat(body.path("traceId").textValue()).isEqualTo(TRACE.toString());
        JsonNode data = body.path("data");
        assertThat(data.isObject()).isTrue();
        assertThat(fieldNames(data)).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot",
                "source", "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(data.path("layoutVersion").isIntegralNumber()).isTrue();
        assertThat(data.path("layoutVersion").longValue()).isPositive();
        assertThat(data.path("noticeSlot").isTextual()).isTrue();
        assertThat(data.path("highlightFlag").isBoolean()).isTrue();
        assertThat(data.path("highlightFlag").booleanValue()).isFalse();
        assertThat(data.has("latestCaptureTime")).isTrue();
        if (!data.path("latestCaptureTime").isNull()) {
            parseTimestamp(data.path("latestCaptureTime"));
        }
        assertThat(data.has("invalid")).isTrue();
        if (!data.path("invalid").isNull()) {
            assertThat(data.path("invalid").path("type").isTextual()).isTrue();
            parseTimestamp(data.path("invalid").path("since"));
        }
        JsonNode seats = data.path("seats");
        assertThat(seats.isArray()).isTrue();
        assertThat(seats.size()).isPositive();
        for (JsonNode seat : seats) {
            assertThat(seat.path("seatKey").textValue()).isNotBlank().doesNotContain("internal-");
            assertThat(seat.path("x").isNumber()).isTrue();
            assertThat(seat.path("y").isNumber()).isTrue();
            assertThat(seat.path("displayState").textValue())
                    .isIn("FREE", "OCCUPIED", "UNCONFIRMED", "RESERVED_BY_ITEM");
            // 本组用例未接入 E，限制未知时必须省略 restricted 字段而不是输出 null。
            assertThat(seat.has("restricted")).isFalse();
        }
        assertThat(raw).doesNotContain("internal-", "posId", "cameraId", "sessionId");
        assertThat(pages.saved).containsKey(pageId);
        return new HttpDetail(pageId, data, raw);
    }

    private MockMvc mockMvc() {
        return MockMvcBuilders.standaloneSetup(
                        new DetailController((principal, roomId) -> STUDENT, query))
                .setControllerAdvice(new DetailErrorAdvice()).build();
    }

    private static Set<String> fieldNames(JsonNode node) {
        var names = new HashSet<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static OffsetDateTime parseTimestamp(JsonNode node) {
        assertThat(node.isTextual()).as("时间戳必须为带时区的 ISO 字符串").isTrue();
        String text = node.textValue();
        assertThat(text).matches(".*(?:Z|[+-][0-9]{2}:[0-9]{2})$");
        return OffsetDateTime.parse(text);
    }

    private boolean allSeatsUnconfirmed(HttpDetail detail) {
        for (JsonNode seat : detail.data().path("seats")) {
            if (!"UNCONFIRMED".equals(seat.path("displayState").textValue())) {
                return false;
            }
        }
        return true;
    }

    private Set<String> seatKeys(HttpDetail detail) {
        var keys = new HashSet<String>();
        for (JsonNode seat : detail.data().path("seats")) {
            keys.add(seat.path("seatKey").textValue());
        }
        return keys;
    }

    private JsonNode seat(HttpDetail page, String posId) {
        Map<String, String> mapping = pages.saved.get(page.pageId()).positions();
        for (JsonNode seat : page.data().path("seats")) {
            if (posId.equals(mapping.get(seat.path("seatKey").textValue()))) {
                return seat;
            }
        }
        throw new AssertionError("响应中缺少位置映射: " + posId);
    }

    private String state(HttpDetail page, String posId) {
        return seat(page, posId).path("displayState").textValue();
    }

    private void assertLayoutMatches(HttpDetail page, String layoutJson) throws IOException {
        JsonNode layout = JSON.readTree(layoutJson);
        JsonNode seats = page.data().path("seats");
        Map<String, String> mapping = pages.saved.get(page.pageId()).positions();
        assertThat(page.data().path("layoutVersion").longValue())
                .isEqualTo(layout.path("layoutVersion").longValue());
        assertThat(pages.saved.get(page.pageId()).version()).isEqualTo(layout.path("layoutVersion").longValue());
        assertThat(seats.size()).isEqualTo(layout.path("seats").size());
        assertThat(seats.size()).isEqualTo(layout.path("capacity").intValue());
        assertThat(mapping).hasSize(layout.path("seats").size());
        Set<String> seenKeys = new HashSet<>();
        Set<String> seenPositions = new HashSet<>();
        for (JsonNode seat : seats) {
            String key = seat.path("seatKey").textValue();
            assertThat(seenKeys.add(key)).isTrue();
            String posId = mapping.get(key);
            assertThat(posId).isNotBlank();
            assertThat(seenPositions.add(posId)).isTrue();
            assertThat(key).doesNotContain("internal-");
            JsonNode expected = null;
            for (JsonNode candidate : layout.path("seats")) {
                if (posId.equals(candidate.path("posId").textValue())) {
                    expected = candidate;
                }
            }
            assertThat(expected).isNotNull();
            assertThat(seat.path("x").decimalValue())
                    .isEqualByComparingTo(new BigDecimal(expected.path("x").asText()));
            assertThat(seat.path("y").decimalValue())
                    .isEqualByComparingTo(new BigDecimal(expected.path("y").asText()));
        }
        assertThat(seenPositions).hasSize(layout.path("seats").size());
    }

    private void assertCannotConfirmEligibility(String reason) throws Exception {
        assertForbiddenByHttp(reason);
        assertThat(resourceServer.layoutCalls.get()).isZero();
        assertThat(pages.saved).isEmpty();
        assertThat(auditCount("ACCESS_DENIED", 40302)).isEqualTo(1);
        assertAuditReasonWhitelisted(40302);
    }

    private void assertForbiddenByHttp(String reason) throws Exception {
        var response = mockMvc().perform(get("/api/v1/seatmap/rooms/{roomId}", ROOM)
                        .principal(() -> "student").param("date", DATE).param("slot", SLOT)
                        .header(TRACE_HEADER, TRACE.toString()))
                .andExpect(status().isForbidden())
                .andExpect(header().string(TRACE_HEADER, TRACE.toString()))
                .andExpect(header().doesNotExist("X-Page-Id"))
                .andReturn().getResponse();
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(fieldNames(body)).containsExactlyInAnyOrder("code", "message", "traceId", "data");
        assertThat(body.path("code").intValue()).as("reason=%s", reason).isEqualTo(40302);
        assertThat(body.path("message").textValue()).isEqualTo("教室当前不可用");
        assertThat(body.path("traceId").textValue()).isEqualTo(TRACE.toString());
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(response.getContentAsString()).doesNotContain("internal-");
    }

    private void assertAuditReasonWhitelisted(int errorCode) {
        String reason = auditReason(errorCode);
        List<String> whitelist = new ArrayList<>();
        for (Denial denial : Denial.values()) {
            whitelist.add(denial.name());
        }
        assertThat(reason).isNotBlank().hasSizeLessThanOrEqualTo(48).matches("[A-Z][A-Z_]{0,47}");
        assertThat(whitelist).contains(reason);
        assertThat(reason).isEqualTo(Denial.ROOM_UNAVAILABLE.name());
    }

    private int inboxCount(UUID eventId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM inbox_event WHERE event_id = ?",
                Integer.class, eventId.toString());
        return count == null ? 0 : count;
    }

    private int auditCount(String eventType, int errorCode) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log "
                        + "WHERE trace_id = ? AND event_type = ? AND error_code = ?",
                Integer.class, TRACE.toString(), eventType, errorCode);
        return count == null ? 0 : count;
    }

    private String auditReason(int errorCode) {
        return jdbc.queryForObject("SELECT reason_code FROM display_audit_log WHERE trace_id = ? "
                + "AND error_code = ?", String.class, TRACE.toString(), errorCode);
    }

    private static SeatFrame frame(UUID eventId, long aggregateVersion, long layoutVersion, Instant capture,
                                   List<SeatUpdate> seats) {
        return new SeatFrame(eventId, "seat.state.published", 1, "B", ROOM + ":CAM1", aggregateVersion,
                capture.plusSeconds(2), TRACE, ROOM, layoutVersion, "CAM1", "S1", capture,
                capture.plusSeconds(1), Source.LIVE, "v1", seats);
    }

    private static LayoutChanged layoutChanged(long version) {
        return new LayoutChanged(UUID.randomUUID(), "layout.changed", 1, "A", ROOM, version,
                Instant.parse("2026-12-16T02:30:00Z"), TRACE, ROOM, version);
    }

    private static final class MutableClock extends Clock {
        private volatile Instant current;

        MutableClock(Instant current) {
            this.current = current;
        }

        void set(Instant instant) {
            current = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    private static final class InMemoryPages implements DetailSnapshotReader.Pages {
        record Saved(Caller caller, RoomEligibility slot, long version, Map<String, String> positions, PageSnapshot snapshot,
                     Duration remaining) {
        }

        final Map<String, Saved> saved = new HashMap<>();

        @Override
        public boolean save(String pageId, Caller caller, RoomEligibility slot, long version,
                            Map<String, String> positions, PageSnapshot snapshot, Duration remaining) {
            saved.put(pageId, new Saved(caller, slot, version, Map.copyOf(positions), snapshot, remaining));
            return true;
        }
    }

    private final class FakeResource implements AutoCloseable {
        private final HttpServer server;
        private final String baseUrl;
        private final AtomicInteger layoutCalls = new AtomicInteger();
        private volatile String eligibility = "AVAILABLE";
        private volatile String reason;
        private volatile boolean temporarilyClosed;
        private volatile long latestVersion = 1;
        private volatile EligibilityFault eligibilityFault = EligibilityFault.NONE;
        private volatile long delayMillis;

        FakeResource() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/", this::handle);
            server.start();
        }

        private void handle(HttpExchange exchange) {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                String trace = exchange.getRequestHeaders().getFirst(TRACE_HEADER);
                if (!("Bearer " + credential).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    send(exchange, 401, JSON.createObjectNode().put("code", 40101)
                            .put("message", "未认证").put("traceId", trace).putNull("data"), trace, false);
                    return;
                }
                if (path.endsWith("/eligibility")) {
                    if (eligibilityFault == EligibilityFault.TIMEOUT) {
                        pause(delayMillis);
                    }
                    if (eligibilityFault == EligibilityFault.HTTP_503) {
                        send(exchange, 503, null, trace, true);
                        return;
                    }
                    if (eligibilityFault == EligibilityFault.MALFORMED) {
                        sendRaw(exchange, 200, "{broken", trace, true);
                        return;
                    }
                    var data = JSON.createObjectNode().put("roomId", ROOM).put("date", DATE).put("slot", SLOT)
                            .put("periodPair", "3-4").put("eligibility", eligibility)
                            .put("reason", reason).put("noticeVersion", "N1").put("ruleVersion", "R1")
                            .put("validFrom", "2026-12-16T10:00:00+08:00")
                            .put("validTo", "2026-12-16T12:00:00+08:00");
                    send(exchange, 200, data, trace, eligibilityFault != EligibilityFault.MISSING_TRACE_HEADER);
                } else if (path.endsWith("/layout")) {
                    layoutCalls.incrementAndGet();
                    long version = versionFromQuery(exchange.getRequestURI().getRawQuery());
                    JsonNode layout = JSON.readTree(version == 1 ? V1_LAYOUT : V2_LAYOUT);
                    send(exchange, 200, layout, trace, true);
                } else if (path.endsWith("/rooms")) {
                    var item = JSON.createObjectNode().put("roomId", ROOM).put("buildingName", "博学楼2号楼")
                            .put("floor", 2).put("roomNo", "A203")
                            .put("temporarilyClosed", temporarilyClosed).put("eligibility", eligibility)
                            .put("venueCategory", "公用多媒体");
                    var data = JSON.createObjectNode().put("snapshotVersion", "SV1").put("page", 1)
                            .put("pageSize", 100).put("total", 1);
                    data.putArray("items").add(item);
                    data.putArray("unavailableScopes");
                    send(exchange, 200, data, trace, true);
                } else {
                    send(exchange, 404, null, trace, false);
                }
            } catch (IOException clientGone) {
                // 超时用例中客户端已断开，忽略回写失败。
            }
        }

        private long versionFromQuery(String query) {
            if (query != null) {
                for (String part : query.split("&")) {
                    if (part.startsWith("version=")) {
                        return Long.parseLong(part.substring("version=".length()));
                    }
                }
            }
            return latestVersion;
        }

        private void send(HttpExchange exchange, int status, JsonNode data, String trace, boolean echoHeader)
                throws IOException {
            var envelope = JSON.createObjectNode();
            if (status == 200) {
                envelope.put("code", 0).put("message", "ok").put("traceId", trace).set("data", data);
            } else {
                envelope.put("code", status * 100 + 1).put("message", "依赖服务暂不可用").put("traceId", trace)
                        .putNull("data");
            }
            byte[] bytes = JSON.writeValueAsBytes(envelope);
            sendBytes(exchange, status, bytes, trace, echoHeader);
        }

        private void sendRaw(HttpExchange exchange, int status, String body, String trace, boolean echoHeader)
                throws IOException {
            sendBytes(exchange, status, body.getBytes(StandardCharsets.UTF_8), trace, echoHeader);
        }

        private void sendBytes(HttpExchange exchange, int status, byte[] bytes, String trace, boolean echoHeader)
                throws IOException {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (echoHeader) {
                exchange.getResponseHeaders().add(TRACE_HEADER, trace);
            }
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }

        private static void pause(long millis) {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
