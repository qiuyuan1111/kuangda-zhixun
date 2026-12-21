package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.api.ReplayController;
import cn.edu.cumt.seatmap.application.SeatMapReplay;
import cn.edu.cumt.seatmap.application.SeatMapReplay.Caller;
import cn.edu.cumt.seatmap.infrastructure.JdbcReplayAudit;
import cn.edu.cumt.seatmap.infrastructure.MonitorHistoryClient;
import cn.edu.cumt.seatmap.infrastructure.ReplayLayouts;
import cn.edu.cumt.seatmap.infrastructure.ResourceCatalog;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** IF-D-03 / TC-D-009 本地验收：授权范围、精确查帧、历史布局回放与只读隔离。 */
class ReplayAcceptanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ROOM = "B2-B203";
    private static final UUID TRACE = UUID.fromString("92256538-b4d3-4b36-a5af-770db548e126");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final OffsetDateTime AT = OffsetDateTime.parse("2026-12-15T08:30:00+08:00");
    private static final String AT_TEXT = "2026-12-15T08:30:00+08:00";
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String V2_LAYOUT = """
            {"roomId":"B2-B203","layoutVersion":2,"capacity":2,"gridRows":1,"gridCols":2,
             "publishedAt":"2026-12-15T07:00:00+08:00","seats":[
             {"posId":"internal-p1","row":1,"col":1,"x":1,"y":1},
             {"posId":"internal-p2","row":1,"col":2,"x":2,"y":1}]}
            """;

    private final String credential = UUID.randomUUID().toString();
    private JdbcTemplate jdbc;
    private FakeUpstream upstream;
    private MockMvc mvc;
    private Caller caller = new Caller("MONITOR_ADMIN", "admin-ref", true);

    @BeforeEach
    void setUp() throws IOException {
        var db = new DriverManagerDataSource("jdbc:h2:mem:replay_" + UUID.randomUUID().toString()
                .replace("-", "") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE layout_projection (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  capacity INT NOT NULL, published_at TIMESTAMP(3) NOT NULL,
                  projected_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3), PRIMARY KEY (room_id, layout_version))
                """);
        jdbc.execute("""
                CREATE TABLE layout_position (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, row_no SMALLINT, col_no SMALLINT,
                  x DECIMAL(14,6) NOT NULL, y DECIMAL(14,6) NOT NULL,
                  PRIMARY KEY (room_id, layout_version, pos_id))
                """);
        jdbc.execute("""
                CREATE TABLE layout_head (room_id VARCHAR(64) NOT NULL PRIMARY KEY,
                  layout_version INT NOT NULL, switched_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3))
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
                  PRIMARY KEY (room_id, layout_version, pos_id))
                """);
        jdbc.execute("""
                CREATE TABLE display_audit_log (audit_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                  log_id CHAR(36) NOT NULL UNIQUE, trace_id CHAR(36) NOT NULL, event_type VARCHAR(32) NOT NULL,
                  log_level VARCHAR(8) NOT NULL, service_version VARCHAR(32) NOT NULL,
                  operator_role VARCHAR(24) NOT NULL, operator_ref VARCHAR(64) NOT NULL,
                  room_id VARCHAR(64), layout_version INT, error_code INT NOT NULL,
                  reason_code VARCHAR(48) NOT NULL, last_valid_capture_time TIMESTAMP(3),
                  target_at TIMESTAMP(3), occurred_at TIMESTAMP(3) NOT NULL,
                  written_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  CONSTRAINT ck_audit_ids CHECK (CHAR_LENGTH(log_id) = 36 AND CHAR_LENGTH(trace_id) = 36),
                  CONSTRAINT ck_audit_event CHECK (event_type IN ('ACCESS_DENIED','LAYOUT_SWITCH',
                    'FRAME_DROPPED','MONITOR_INVALID','MONITOR_RECOVERED','RESTRICTION_CHANGED',
                    'FEEDBACK_HANDOFF','REPLAY_ACCESS','ROOM_CLOSED','SYNC_FAILED','EVENT_CONFLICT',
                    'SECURITY_DENIED')),
                  CONSTRAINT ck_audit_level CHECK (log_level IN ('INFO','WARN','ERROR')),
                  CONSTRAINT ck_audit_actor CHECK (CHAR_LENGTH(TRIM(operator_ref)) > 0
                    AND CHAR_LENGTH(TRIM(operator_role)) > 0 AND CHAR_LENGTH(TRIM(service_version)) > 0),
                  CONSTRAINT ck_audit_room CHECK ((room_id IS NULL OR CHAR_LENGTH(TRIM(room_id)) > 0)
                    AND (layout_version IS NULL OR (room_id IS NOT NULL AND layout_version > 0))),
                  CONSTRAINT ck_audit_reason CHECK (CHAR_LENGTH(TRIM(reason_code)) > 0))
                """);
        seedRealtime();
        upstream = new FakeUpstream();
        var resource = new ResourceEligibilityClient(URI.create(upstream.baseUrl), Duration.ofSeconds(2),
                () -> credential);
        var catalog = new ResourceCatalog(resource, Duration.ofSeconds(2));
        var layouts = new ReplayLayouts(jdbc, catalog);
        var history = new MonitorHistoryClient(URI.create(upstream.baseUrl), Duration.ofSeconds(2),
                () -> credential);
        var service = new SeatMapReplay(history, layouts, new JdbcReplayAudit(jdbc, "test"), CLOCK);
        var controller = new ReplayController((principal, roomId) -> caller, service);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @AfterEach
    void tearDown() {
        upstream.close();
    }

    @Test
    void tcD009AdminReplaysExactFrameFromHistoricalLayoutWithoutTouchingRealtime() throws Exception {
        var response = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("X-Trace-Id")).isEqualTo(TRACE.toString());
        assertThat(response.containsHeader("X-Page-Id")).isFalse();
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").intValue()).isZero();
        assertThat(body.path("message").textValue()).isEqualTo("ok");
        assertThat(body.path("traceId").textValue()).isEqualTo(TRACE.toString());
        JsonNode data = body.path("data");
        assertThat(data.path("roomId").textValue()).isEqualTo(ROOM);
        assertThat(OffsetDateTime.parse(data.path("at").textValue()).toInstant()).isEqualTo(AT.toInstant());
        assertThat(data.path("layoutVersion").intValue()).isEqualTo(1);
        assertThat(data.path("source").textValue()).isEqualTo("REPLAY");
        assertThat(data.path("replayBanner").textValue()).isEqualTo("历史回放（非当前状态）");
        JsonNode seats = data.path("seats");
        assertThat(seats).hasSize(4);
        Set<String> keys = new HashSet<>();
        assertThat(seats.get(0).path("x").decimalValue()).isEqualByComparingTo("1");
        assertThat(seats.get(0).path("y").decimalValue()).isEqualByComparingTo("2");
        assertThat(seats.get(0).path("displayState").textValue()).isEqualTo("FREE");
        assertThat(seats.get(1).path("displayState").textValue()).isEqualTo("OCCUPIED");
        assertThat(seats.get(2).path("displayState").textValue()).isEqualTo("RESERVED_BY_ITEM");
        assertThat(seats.get(3).path("displayState").textValue()).isEqualTo("UNCONFIRMED");
        for (JsonNode seat : seats) {
            String key = seat.path("seatKey").textValue();
            assertThat(key).startsWith("r_").doesNotContain("internal-");
            assertThat(keys.add(key)).isTrue();
            assertThat(seat.has("restricted")).isFalse();
        }
        assertThat(response.getContentAsString()).doesNotContain("internal-");

        assertThat(upstream.historyCalls.get()).isEqualTo(1);
        assertThat(upstream.lastHistoryPath).contains("/api/v1/monitor/rooms/B2-B203/states/history");
        String decodedQuery = URLDecoder.decode(upstream.lastHistoryQuery, StandardCharsets.UTF_8);
        assertThat(decodedQuery).contains("at=2026-12-15T08:30:00+08:00", "page=1", "pageSize=1");
        assertThat(upstream.lastAuthorization).isEqualTo("Bearer " + credential);
        assertThat(upstream.lastHistoryTrace).isEqualTo(TRACE.toString());

        assertThat(realtimeState("internal-p1")).isEqualTo("OCCUPIED");
        assertThat(jdbc.queryForObject("SELECT layout_version FROM layout_head WHERE room_id = ?",
                Integer.class, ROOM)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM layout_projection", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT event_type FROM display_audit_log WHERE trace_id = ?",
                String.class, TRACE.toString())).isEqualTo("REPLAY_ACCESS");
        assertThat(jdbc.queryForObject("SELECT error_code FROM display_audit_log WHERE trace_id = ?",
                Integer.class, TRACE.toString())).isZero();
        assertThat(jdbc.queryForObject("SELECT layout_version FROM display_audit_log WHERE trace_id = ?",
                Integer.class, TRACE.toString())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT target_at FROM display_audit_log WHERE trace_id = ?",
                LocalDateTime.class, TRACE.toString()))
                .isEqualTo(LocalDateTime.ofInstant(AT.toInstant(), ZoneOffset.UTC));
    }

    @Test
    void tcD009NoFrameReturns40401WithoutNearbyOrCurrentStateFallback() throws Exception {
        upstream.emptyHistory = true;
        var response = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(response.getStatus()).isEqualTo(404);
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").intValue()).isEqualTo(40401);
        assertThat(body.path("message").textValue()).isEqualTo("该时间点无记录");
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(response.containsHeader("X-Page-Id")).isFalse();
        assertThat(upstream.historyCalls.get()).isEqualTo(1);
        assertThat(realtimeState("internal-p1")).isEqualTo("OCCUPIED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log WHERE trace_id = ? "
                + "AND event_type = 'REPLAY_ACCESS' AND error_code = 40401", Integer.class, TRACE.toString()))
                .isEqualTo(1);
    }

    @Test
    void tcD009RoleAndRoomScopeAreEnforcedAndAudited() throws Exception {
        caller = new Caller("STUDENT", "stu-ref", true);
        var forbidden = perform(get(REPLAY_PATH, ROOM).principal(() -> "student")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(forbidden.getStatus()).isEqualTo(403);
        assertThat(JSON.readTree(forbidden.getContentAsByteArray()).path("code").intValue()).isEqualTo(40301);

        caller = new Caller("MONITOR_ADMIN", "admin-ref", false);
        var outOfScope = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(outOfScope.getStatus()).isEqualTo(403);
        assertThat(JSON.readTree(outOfScope.getContentAsByteArray()).path("code").intValue()).isEqualTo(40301);
        assertThat(upstream.historyCalls.get()).isZero();

        caller = null;
        var anonymous = perform(get(REPLAY_PATH, ROOM).principal(() -> "anonymous")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(anonymous.getStatus()).isEqualTo(401);
        assertThat(JSON.readTree(anonymous.getContentAsByteArray()).path("code").intValue()).isEqualTo(40101);
        assertThat(upstream.historyCalls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log WHERE trace_id = ? "
                + "AND event_type = 'SECURITY_DENIED' AND error_code = 40301", Integer.class, TRACE.toString()))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log WHERE trace_id = ? "
                + "AND event_type = 'SECURITY_DENIED' AND error_code = 40101", Integer.class, TRACE.toString()))
                .isEqualTo(1);
    }

    @Test
    void tcD009InvalidAtAndTraceNeverCallUpstream() throws Exception {
        var missing = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()));
        assertThat(missing.getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(missing.getContentAsByteArray()).path("code").intValue()).isEqualTo(40001);

        var noOffset = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", "2026-12-15T08:30:00"));
        assertThat(noOffset.getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(noOffset.getContentAsByteArray()).path("code").intValue()).isEqualTo(40001);

        var badTrace = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", "1-1-1-1-1").param("at", AT_TEXT));
        assertThat(badTrace.getStatus()).isEqualTo(400);
        var trace = badTrace.getHeader("X-Trace-Id");
        assertThat(UUID.fromString(trace).toString()).isEqualTo(trace);
        assertThat(JSON.readTree(badTrace.getContentAsByteArray()).path("traceId").textValue()).isEqualTo(trace);
        assertThat(upstream.historyCalls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log", Integer.class)).isZero();
    }

    @Test
    void tcD009HistoryDependencyFailureReturns50301() throws Exception {
        upstream.historyStatus = 503;
        var response = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(response.getStatus()).isEqualTo(503);
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").intValue()).isEqualTo(50301);
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(response.containsHeader("X-Page-Id")).isFalse();
        assertThat(realtimeState("internal-p1")).isEqualTo("OCCUPIED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log WHERE trace_id = ? "
                + "AND event_type = 'SYNC_FAILED' AND error_code = 50301 "
                + "AND reason_code = 'DEPENDENCY_UNAVAILABLE'", Integer.class, TRACE.toString())).isEqualTo(1);
    }

    @Test
    void tcD009MissingHistoricalLayoutReturns40901AndAudits() throws Exception {
        upstream.frameVersion = 2;
        upstream.layoutStatus = 404;
        var response = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(response.getStatus()).isEqualTo(409);
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").intValue()).isEqualTo(40901);
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(response.containsHeader("X-Page-Id")).isFalse();
        assertThat(upstream.layoutCalls.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM layout_projection", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT layout_version FROM layout_head WHERE room_id = ?",
                Integer.class, ROOM)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log WHERE trace_id = ? "
                + "AND event_type = 'REPLAY_ACCESS' AND error_code = 40901 "
                + "AND reason_code = 'LAYOUT_CONFLICT' AND layout_version = 2", Integer.class,
                TRACE.toString())).isEqualTo(1);
    }

    @Test
    void tcD009IncompleteFrameIsRejectedAsLayoutConflict() throws Exception {
        upstream.frameSeats = """
                [{"posId":"internal-p1","state":"AVAILABLE","valid":true},
                 {"posId":"internal-p2","state":"OCCUPIED","valid":true},
                 {"posId":"internal-p3","state":"RESERVED_BY_ITEM","valid":true}]
                """;
        var response = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(response.getStatus()).isEqualTo(409);
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").intValue()).isEqualTo(40901);
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log WHERE trace_id = ? "
                + "AND event_type = 'REPLAY_ACCESS' AND error_code = 40901 AND layout_version = 1",
                Integer.class, TRACE.toString())).isEqualTo(1);
        assertThat(realtimeState("internal-p1")).isEqualTo("OCCUPIED");
    }

    @Test
    void tcD009DuplicatePositionFrameIsRejectedAsDependencyFailure() throws Exception {
        upstream.frameSeats = """
                [{"posId":"internal-p1","state":"AVAILABLE","valid":true},
                 {"posId":"internal-p1","state":"OCCUPIED","valid":true},
                 {"posId":"internal-p2","state":"OCCUPIED","valid":true},
                 {"posId":"internal-p3","state":"RESERVED_BY_ITEM","valid":true},
                 {"posId":"internal-p4","state":"UNKNOWN","valid":false}]
                """;
        var response = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(response.getStatus()).isEqualTo(503);
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").intValue()).isEqualTo(50301);
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log WHERE trace_id = ? "
                + "AND event_type = 'SYNC_FAILED' AND error_code = 50301", Integer.class, TRACE.toString()))
                .isEqualTo(1);
        assertThat(realtimeState("internal-p1")).isEqualTo("OCCUPIED");
    }

    @Test
    void tcD009SubMillisecondAtIsTruncatedToMillis() throws Exception {
        upstream.frameCaptureTime = "2026-12-15T08:30:00.123+08:00";
        var response = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", "2026-12-15T08:30:00.123456+08:00"));
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode data = JSON.readTree(response.getContentAsByteArray()).path("data");
        assertThat(data.path("at").textValue()).isEqualTo("2026-12-15T08:30:00.123+08:00");
        String decodedQuery = URLDecoder.decode(upstream.lastHistoryQuery, StandardCharsets.UTF_8);
        assertThat(decodedQuery).contains("at=2026-12-15T08:30:00.123+08:00");
        assertThat(jdbc.queryForObject("SELECT target_at FROM display_audit_log WHERE trace_id = ?",
                LocalDateTime.class, TRACE.toString())).isEqualTo(
                LocalDateTime.ofInstant(Instant.parse("2026-12-15T00:30:00.123Z"), ZoneOffset.UTC));
    }

    @Test
    void tcD009AuditTableChecksRejectInvalidRows() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO display_audit_log (log_id, trace_id, event_type, log_level, service_version,
                  operator_role, operator_ref, room_id, error_code, reason_code, occurred_at)
                VALUES (?, ?, 'INVALID_EVENT', 'INFO', 'test', 'ADMIN', 'admin-ref', ?, 0, 'X', CURRENT_TIMESTAMP)
                """, UUID.randomUUID().toString(), UUID.randomUUID().toString(), ROOM))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO display_audit_log (log_id, trace_id, event_type, log_level, service_version,
                  operator_role, operator_ref, room_id, error_code, reason_code, occurred_at)
                VALUES (?, ?, 'REPLAY_ACCESS', 'INFO', 'test', 'ADMIN', 'admin-ref', ?, 0, '   ', CURRENT_TIMESTAMP)
                """, UUID.randomUUID().toString(), UUID.randomUUID().toString(), ROOM))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void tcD009MissingHistoricalLayoutFallsBackToAReadOnly() throws Exception {
        upstream.frameVersion = 2;
        upstream.frameSeats = """
                [{"posId":"internal-p1","state":"AVAILABLE","valid":true},
                 {"posId":"internal-p2","state":"OCCUPIED","valid":true}]
                """;
        var response = perform(get(REPLAY_PATH, ROOM).principal(() -> "admin")
                .header("X-Trace-Id", TRACE.toString()).param("at", AT_TEXT));
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode data = JSON.readTree(response.getContentAsByteArray()).path("data");
        assertThat(data.path("layoutVersion").intValue()).isEqualTo(2);
        assertThat(data.path("seats")).hasSize(2);
        assertThat(data.path("seats").get(0).path("displayState").textValue()).isEqualTo("FREE");
        assertThat(data.path("seats").get(1).path("displayState").textValue()).isEqualTo("OCCUPIED");
        assertThat(upstream.layoutCalls.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM layout_projection", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT layout_version FROM layout_head WHERE room_id = ?",
                Integer.class, ROOM)).isEqualTo(1);
        assertThat(realtimeState("internal-p1")).isEqualTo("OCCUPIED");
        assertThat(jdbc.queryForObject("SELECT layout_version FROM display_audit_log WHERE trace_id = ?",
                Integer.class, TRACE.toString())).isEqualTo(2);
    }

    private static final String REPLAY_PATH = "/api/v1/seatmap/rooms/{roomId}/replay";

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    private String realtimeState(String posId) {
        return jdbc.queryForObject("SELECT display_state FROM seat_display_state "
                + "WHERE room_id = ? AND layout_version = 1 AND pos_id = ?", String.class, ROOM, posId);
    }

    private void seedRealtime() {
        jdbc.update("INSERT INTO layout_projection (room_id, layout_version, capacity, published_at) "
                + "VALUES (?, 1, 4, ?)", ROOM, LocalDateTime.parse("2026-12-14T10:00:00"));
        jdbc.update("INSERT INTO layout_position (room_id, layout_version, pos_id, row_no, col_no, x, y) "
                + "VALUES (?, 1, 'internal-p1', 1, 1, 1, 2), (?, 1, 'internal-p2', 1, 2, 2, 2), "
                + "(?, 1, 'internal-p3', 2, 1, 1, 1), (?, 1, 'internal-p4', 2, 2, 2, 1)",
                ROOM, ROOM, ROOM, ROOM);
        jdbc.update("INSERT INTO layout_head (room_id, layout_version) VALUES (?, 1)", ROOM);
        jdbc.update("INSERT INTO seat_display_state (room_id, layout_version, pos_id, display_state, valid) "
                + "VALUES (?, 1, 'internal-p1', 'OCCUPIED', TRUE), (?, 1, 'internal-p2', 'FREE', TRUE), "
                + "(?, 1, 'internal-p3', 'FREE', TRUE), (?, 1, 'internal-p4', 'UNCONFIRMED', FALSE)",
                ROOM, ROOM, ROOM, ROOM);
    }

    private final class FakeUpstream implements AutoCloseable {
        private final HttpServer server;
        private final String baseUrl;
        private final AtomicInteger historyCalls = new AtomicInteger();
        private final AtomicInteger layoutCalls = new AtomicInteger();
        private volatile boolean emptyHistory;
        private volatile int historyStatus = 200;
        private volatile int layoutStatus = 200;
        private volatile int frameVersion = 1;
        private volatile String frameCaptureTime = AT_TEXT;
        private volatile String frameSeats = """
                [{"posId":"internal-p1","state":"AVAILABLE","valid":true},
                 {"posId":"internal-p2","state":"OCCUPIED","valid":true},
                 {"posId":"internal-p3","state":"RESERVED_BY_ITEM","valid":true},
                 {"posId":"internal-p4","state":"UNKNOWN","valid":false}]
                """;
        private volatile String lastHistoryPath = "";
        private volatile String lastHistoryQuery = "";
        private volatile String lastAuthorization = "";
        private volatile String lastHistoryTrace = "";

        FakeUpstream() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/", this::handle);
            server.start();
        }

        private void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                String trace = exchange.getRequestHeaders().getFirst("X-Trace-Id");
                if (!("Bearer " + credential).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    send(exchange, 401, JSON.createObjectNode().put("code", 40101)
                            .put("message", "未认证").put("traceId", trace).putNull("data"), trace, false);
                    return;
                }
                if (path.endsWith("/states/history")) {
                    historyCalls.incrementAndGet();
                    lastHistoryPath = path;
                    lastHistoryQuery = exchange.getRequestURI().getRawQuery() == null ? ""
                            : exchange.getRequestURI().getRawQuery();
                    lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
                    lastHistoryTrace = trace;
                    if (historyStatus != 200) {
                        send(exchange, historyStatus, JSON.createObjectNode().put("code", historyStatus * 100 + 1)
                                .put("message", "依赖服务暂不可用").put("traceId", trace).putNull("data"),
                                trace, false);
                        return;
                    }
                    var data = JSON.createObjectNode().put("page", 1).put("pageSize", 1);
                    var items = data.putArray("items");
                    if (!emptyHistory) {
                        var frame = JSON.createObjectNode().put("roomId", ROOM)
                                .put("layoutVersion", frameVersion).put("cameraId", "CAM1")
                                .put("sessionId", "S1").put("captureTime", frameCaptureTime)
                                .put("publishTime", "2026-12-15T08:30:01+08:00").put("source", "REPLAY")
                                .put("modelVersion", "v1");
                        frame.set("seats", JSON.readTree(frameSeats));
                        items.add(frame);
                    }
                    data.put("total", items.size());
                    send(exchange, 200, data, trace, true);
                } else if (path.endsWith("/layout")) {
                    layoutCalls.incrementAndGet();
                    if (layoutStatus != 200) {
                        send(exchange, layoutStatus, null, trace, false);
                        return;
                    }
                    send(exchange, 200, JSON.readTree(V2_LAYOUT), trace, true);
                } else {
                    send(exchange, 404, null, trace, false);
                }
            } catch (Exception failure) {
                throw new IOException(failure);
            }
        }

        private void send(HttpExchange exchange, int status, JsonNode data, String trace, boolean echoHeader)
                throws IOException {
            var envelope = JSON.createObjectNode();
            if (status == 200) {
                envelope.put("code", 0).put("message", "ok").put("traceId", trace).set("data", data);
            } else {
                envelope.put("code", status * 100 + 1).put("message", "依赖服务暂不可用")
                        .put("traceId", trace).putNull("data");
            }
            byte[] bytes = JSON.writeValueAsBytes(envelope);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (echoHeader) {
                exchange.getResponseHeaders().add("X-Trace-Id", trace);
            }
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
