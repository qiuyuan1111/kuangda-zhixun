package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.InvalidType;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.MonitorInvalid;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.RestrictionChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.RestrictionSnapshot;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.infrastructure.JdbcLayoutProjection;
import cn.edu.cumt.seatmap.infrastructure.JdbcProjectionEventStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** TC-D-002 后端验收：四态图例字段一致性、暂未确认兜底与受限标记分层叠加。 */
class LegendConsistencyAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-A302";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S1";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "1-2", "AVAILABLE", null, "NTC-20261216-1", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final List<String> POSITIONS = List.of(
            "pos-a-internal", "pos-b-internal", "pos-c-internal", "pos-d-internal");
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 4, 2, 2,
            NOW.minusSeconds(3600), List.of(
            new Position("pos-a-internal", 1, 1, new BigDecimal("0.500000"), new BigDecimal("0.000000")),
            new Position("pos-b-internal", 1, 2, new BigDecimal("1.500000"), new BigDecimal("0.000000")),
            new Position("pos-c-internal", 2, 1, new BigDecimal("0.500000"), new BigDecimal("1.000000")),
            new Position("pos-d-internal", 2, 2, new BigDecimal("1.500000"), new BigDecimal("1.000000"))));
    private static final ObjectMapper JSON = new ObjectMapper();

    private JdbcTemplate jdbc;
    private JdbcProjectionEventStore store;
    private ProjectionSyncService sync;
    private TestClock clock;
    private MockMvc mvc;
    private RestrictionSnapshot restrictionSnapshot;
    private final Map<String, Map<String, String>> pages = new HashMap<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:legend_" + UUID.randomUUID().toString()
                .replace("-", "") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE layout_projection (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  capacity INT NOT NULL, published_at TIMESTAMP(3) NOT NULL,
                  projected_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3), PRIMARY KEY (room_id, layout_version),
                  CONSTRAINT ck_layout_room CHECK (CHAR_LENGTH(TRIM(room_id)) > 0))
                """);
        jdbc.execute("""
                CREATE TABLE layout_position (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, row_no SMALLINT, col_no SMALLINT,
                  x DECIMAL(14,6) NOT NULL, y DECIMAL(14,6) NOT NULL,
                  PRIMARY KEY (room_id, layout_version, pos_id),
                  CONSTRAINT ck_position_id CHECK (CHAR_LENGTH(TRIM(pos_id)) > 0),
                  CONSTRAINT fk_position_layout FOREIGN KEY (room_id, layout_version)
                    REFERENCES layout_projection (room_id, layout_version))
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
                  PRIMARY KEY (room_id, layout_version, pos_id),
                  CONSTRAINT fk_display_position FOREIGN KEY (room_id, layout_version, pos_id)
                    REFERENCES layout_position (room_id, layout_version, pos_id),
                  CONSTRAINT ck_source CHECK (source IS NULL OR source IN ('SIMULATED','LIVE')),
                  CONSTRAINT ck_display_identifiers CHECK (
                    (camera_id IS NULL OR CHAR_LENGTH(TRIM(camera_id)) > 0)
                    AND (session_id IS NULL OR CHAR_LENGTH(TRIM(session_id)) > 0)),
                  CONSTRAINT ck_display_restriction CHECK (
                    (restricted IS NULL AND restriction_at IS NULL)
                    OR (restricted IS NOT NULL AND restriction_at IS NOT NULL)))
                """);
        jdbc.execute("""
                CREATE TABLE inbox_event (event_id CHAR(36) NOT NULL PRIMARY KEY,
                  event_type VARCHAR(32) NOT NULL, schema_version INT NOT NULL,
                  object_hash VARBINARY(32) NOT NULL, business_version VARCHAR(64) NOT NULL,
                  occurred_at TIMESTAMP(3) NOT NULL, payload_hash VARBINARY(32) NOT NULL,
                  trace_id CHAR(36) NOT NULL, processed_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  UNIQUE (event_type, object_hash, business_version, occurred_at))
                """);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(db));
        var projection = new JdbcLayoutProjection(jdbc, transactions);
        store = new JdbcProjectionEventStore(jdbc, transactions, projection);
        clock = new TestClock(NOW);
        sync = new ProjectionSyncService((roomId, version, traceId) -> LAYOUT, store, roomId -> { },
                null, (roomId, version, traceId) -> restrictionSnapshot);
        projection.read(LAYOUT);
        var reader = new DetailSnapshotReader((eligible, traceId) -> new DetailSnapshotReader.Resources(
                new DetailPage.Room("博学楼2号楼", 3, "A302"), false, Optional.of(LAYOUT)), projection,
                (pageId, caller, slot, version, positions, snapshot, remaining) -> {
                    pages.put(pageId, Map.copyOf(positions));
                    return true;
                }, clock);
        var query = new SeatMapQuery((requested, traceId) -> Optional.of(ELIGIBLE), reader,
                (traceId, caller, roomId, denial, at) -> { }, clock);
        mvc = MockMvcBuilders.standaloneSetup(new DetailController((principal, roomId) -> STUDENT, query))
                .setControllerAdvice(new DetailErrorAdvice()).build();
    }

    @Test
    void tcD002FourStatesMapFromBAndUnknownSeatsFallBack() throws Exception {
        assertThat(DetailPage.DisplayState.values()).containsExactlyInAnyOrder(DetailPage.DisplayState.FREE,
                DetailPage.DisplayState.OCCUPIED, DetailPage.DisplayState.RESERVED_BY_ITEM,
                DetailPage.DisplayState.UNCONFIRMED);
        var initial = detail();
        assertThat(initial.data().path("source").isNull()).isTrue();
        assertThat(initial.data().path("latestCaptureTime").isNull()).isTrue();
        assertThat(initial.data().path("invalid").isNull()).isTrue();
        assertThat(initial.data().path("highlightFlag").booleanValue()).isFalse();
        assertThat(initial.data().path("noticeSlot").asText()).isEqualTo("1-2");
        for (String position : POSITIONS) {
            assertState(initial, position, "UNCONFIRMED", null);
        }

        Instant capture = NOW.minusSeconds(20);
        assertThat(sync.handle(frame(1, capture, Source.SIMULATED, List.of(
                new SeatUpdate("pos-a-internal", SeatState.AVAILABLE, true),
                new SeatUpdate("pos-b-internal", SeatState.OCCUPIED, true),
                new SeatUpdate("pos-c-internal", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("pos-d-internal", SeatState.UNKNOWN, false))))).isEqualTo(Outcome.APPLIED);

        var observed = detail();
        assertThat(observed.data().path("source").asText()).isEqualTo("SIMULATED");
        assertThat(instant(observed.data().path("latestCaptureTime"))).isEqualTo(capture);
        assertThat(observed.data().path("invalid").isNull()).isTrue();
        assertState(observed, "pos-a-internal", "FREE", null);
        assertState(observed, "pos-b-internal", "OCCUPIED", null);
        assertState(observed, "pos-c-internal", "RESERVED_BY_ITEM", null);
        assertState(observed, "pos-d-internal", "UNCONFIRMED", null);
    }

    @Test
    void tcD002ExpiredObservationFallsBackToUnconfirmedWithoutClaimingFree() throws Exception {
        Instant capture = NOW.minusSeconds(10);
        assertThat(sync.handle(frame(1, capture, Source.SIMULATED, List.of(
                new SeatUpdate("pos-a-internal", SeatState.AVAILABLE, true),
                new SeatUpdate("pos-b-internal", SeatState.AVAILABLE, true),
                new SeatUpdate("pos-c-internal", SeatState.AVAILABLE, true),
                new SeatUpdate("pos-d-internal", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);

        var observed = detail();
        for (String position : POSITIONS) {
            assertState(observed, position, "FREE", null);
        }

        clock.advance(Duration.ofSeconds(80));
        var atLimit = detail();
        assertThat(atLimit.data().path("invalid").isNull()).isTrue();
        for (String position : POSITIONS) {
            assertState(atLimit, position, "FREE", null);
        }

        clock.advance(Duration.ofMillis(1));
        var expired = detail();
        assertThat(expired.data().path("invalid").path("type").asText()).isEqualTo("STALE");
        assertThat(instant(expired.data().path("invalid").path("since"))).isEqualTo(capture.plusSeconds(90));
        assertThat(instant(expired.data().path("latestCaptureTime"))).isEqualTo(capture);
        assertThat(expired.data().path("source").asText()).isEqualTo("SIMULATED");
        assertThat(expired.data().path("seats").toString()).doesNotContain("\"FREE\"");
        for (String position : POSITIONS) {
            assertState(expired, position, "UNCONFIRMED", null);
        }
    }

    @Test
    void tcD002InvalidSignalAndRecoveryWithoutNewFrameStayUnconfirmed() throws Exception {
        Instant capture = NOW.minusSeconds(25);
        assertThat(sync.handle(frame(1, capture, Source.LIVE, List.of(
                new SeatUpdate("pos-a-internal", SeatState.AVAILABLE, true),
                new SeatUpdate("pos-b-internal", SeatState.AVAILABLE, true),
                new SeatUpdate("pos-c-internal", SeatState.AVAILABLE, true),
                new SeatUpdate("pos-d-internal", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);
        var observed = detail();
        assertThat(observed.data().path("source").asText()).isEqualTo("LIVE");
        for (String position : POSITIONS) {
            assertState(observed, position, "FREE", null);
        }

        Instant signalAt = capture.plusSeconds(5);
        assertThat(sync.handle(invalid(2, signalAt, InvalidType.STREAM_LOST, null)))
                .isEqualTo(Outcome.APPLIED);
        var lost = detail();
        assertThat(lost.data().path("invalid").path("type").asText()).isEqualTo("STREAM_LOST");
        assertThat(instant(lost.data().path("invalid").path("since"))).isEqualTo(signalAt);
        assertThat(instant(lost.data().path("latestCaptureTime"))).isEqualTo(capture);
        assertThat(lost.data().path("seats").toString()).doesNotContain("\"FREE\"");
        for (String position : POSITIONS) {
            assertState(lost, position, "UNCONFIRMED", null);
        }

        Instant recoveredAt = signalAt.plusSeconds(3);
        assertThat(sync.handle(invalid(3, recoveredAt, InvalidType.STREAM_LOST, recoveredAt)))
                .isEqualTo(Outcome.APPLIED);
        var recovered = detail();
        assertThat(recovered.data().path("invalid").isNull()).isTrue();
        assertThat(recovered.data().path("seats").toString()).doesNotContain("\"FREE\"");
        for (String position : POSITIONS) {
            assertState(recovered, position, "UNCONFIRMED", null);
        }

        Instant nextCapture = capture.plusSeconds(10);
        assertThat(sync.handle(frame(4, nextCapture, Source.SIMULATED, List.of(
                new SeatUpdate("pos-a-internal", SeatState.AVAILABLE, true),
                new SeatUpdate("pos-b-internal", SeatState.OCCUPIED, true),
                new SeatUpdate("pos-c-internal", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("pos-d-internal", SeatState.UNKNOWN, false))))).isEqualTo(Outcome.APPLIED);
        var refreshed = detail();
        assertThat(refreshed.data().path("invalid").isNull()).isTrue();
        assertThat(refreshed.data().path("source").asText()).isEqualTo("SIMULATED");
        assertThat(instant(refreshed.data().path("latestCaptureTime"))).isEqualTo(nextCapture);
        assertState(refreshed, "pos-a-internal", "FREE", null);
        assertState(refreshed, "pos-b-internal", "OCCUPIED", null);
        assertState(refreshed, "pos-c-internal", "RESERVED_BY_ITEM", null);
        assertState(refreshed, "pos-d-internal", "UNCONFIRMED", null);
    }

    @Test
    void tcD002RestrictionOverlayAndRepairKeepFourStatesSeparate() throws Exception {
        Instant capture = NOW.minusSeconds(20);
        assertThat(sync.handle(frame(1, capture, Source.SIMULATED, List.of(
                new SeatUpdate("pos-a-internal", SeatState.AVAILABLE, true),
                new SeatUpdate("pos-b-internal", SeatState.OCCUPIED, true),
                new SeatUpdate("pos-c-internal", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("pos-d-internal", SeatState.UNKNOWN, false))))).isEqualTo(Outcome.APPLIED);

        var unknownRestriction = detail();
        assertState(unknownRestriction, "pos-a-internal", "FREE", null);
        assertState(unknownRestriction, "pos-b-internal", "OCCUPIED", null);
        assertState(unknownRestriction, "pos-c-internal", "RESERVED_BY_ITEM", null);
        assertState(unknownRestriction, "pos-d-internal", "UNCONFIRMED", null);
        var statesBeforeRestriction = stateColumns();

        Instant asOfBlocked = NOW.minusSeconds(15);
        restrictionSnapshot = new RestrictionSnapshot(ROOM, 1, 3, asOfBlocked,
                List.of(new RestrictionSnapshot.Item("pos-b-internal", true, asOfBlocked.minusSeconds(1))));
        assertThat(sync.handle(restrictionEvent(2, NOW.minusSeconds(10), "pos-b-internal", true, 3)))
                .isEqualTo(Outcome.APPLIED);
        var blocked = detail();
        assertThat(blocked.data().path("source").asText()).isEqualTo("SIMULATED");
        assertThat(instant(blocked.data().path("latestCaptureTime"))).isEqualTo(capture);
        assertState(blocked, "pos-a-internal", "FREE", false);
        assertState(blocked, "pos-b-internal", "OCCUPIED", true);
        assertState(blocked, "pos-c-internal", "RESERVED_BY_ITEM", false);
        assertState(blocked, "pos-d-internal", "UNCONFIRMED", false);
        assertThat(stateColumns()).isEqualTo(statesBeforeRestriction);

        Instant asOfRepaired = NOW.minusSeconds(5);
        restrictionSnapshot = new RestrictionSnapshot(ROOM, 1, 4, asOfRepaired, List.of());
        assertThat(sync.handle(restrictionEvent(3, NOW.minusSeconds(3), "pos-b-internal", false, 4)))
                .isEqualTo(Outcome.APPLIED);
        var repaired = detail();
        assertThat(repaired.data().path("source").asText()).isEqualTo("SIMULATED");
        assertThat(instant(repaired.data().path("latestCaptureTime"))).isEqualTo(capture);
        assertState(repaired, "pos-a-internal", "FREE", false);
        assertState(repaired, "pos-b-internal", "OCCUPIED", false);
        assertState(repaired, "pos-c-internal", "RESERVED_BY_ITEM", false);
        assertState(repaired, "pos-d-internal", "UNCONFIRMED", false);
        assertThat(stateColumns()).isEqualTo(statesBeforeRestriction);
    }

    private ResponseView detail() throws Exception {
        var result = mvc.perform(get(DETAIL_PATH, ROOM)
                        .param("date", DATE).param("slot", SLOT)
                        .header("X-Trace-Id", TRACE.toString())
                        .principal(() -> "student"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", TRACE.toString()))
                .andReturn();
        String pageId = result.getResponse().getHeader("X-Page-Id");
        assertThat(pageId).isNotNull().startsWith("pg_");
        Map<String, String> mapping = pages.get(pageId);
        assertThat(mapping).isNotNull();
        JsonNode body = JSON.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("code").intValue()).isZero();
        assertThat(body.path("message").asText()).isEqualTo("ok");
        JsonNode data = body.path("data");
        assertThat(fieldNames(data)).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot",
                "source", "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(fieldNames(data.path("room"))).containsExactlyInAnyOrder("building", "floor", "roomNo");
        assertThat(data.path("room").path("building").asText()).isEqualTo("博学楼2号楼");
        assertThat(data.path("room").path("floor").intValue()).isEqualTo(3);
        assertThat(data.path("room").path("roomNo").asText()).isEqualTo("A302");
        assertThat(data.path("layoutVersion").longValue()).isEqualTo(1);
        var byPosition = new HashMap<String, JsonNode>();
        var keys = new HashSet<String>();
        for (JsonNode seat : data.path("seats")) {
            assertThat(keys.add(seat.path("seatKey").asText())).isTrue();
            String position = mapping.get(seat.path("seatKey").asText());
            assertThat(position).isNotNull();
            assertThat(byPosition.put(position, seat)).isNull();
        }
        assertThat(byPosition.keySet()).containsExactlyInAnyOrderElementsOf(POSITIONS);
        return new ResponseView(data, byPosition);
    }

    private List<Map<String, Object>> stateColumns() {
        return jdbc.queryForList("""
                SELECT pos_id, display_state, valid, source, capture_time, publish_time,
                       last_valid_capture_time, invalid_type, signal_at
                  FROM seat_display_state
                 WHERE room_id = ? AND layout_version = 1
                 ORDER BY pos_id
                """, ROOM);
    }

    private static void assertState(ResponseView view, String position, String displayState,
                                    Boolean restricted) {
        JsonNode seat = view.seatsByPos().get(position);
        assertThat(seat).isNotNull();
        assertThat(seat.path("displayState").asText()).isEqualTo(displayState);
        assertSeatFields(seat, restricted);
    }

    private static void assertSeatFields(JsonNode seat, Boolean restricted) {
        assertThat(seat.path("seatKey").asText()).startsWith("k_");
        assertThat(seat.path("x").isNumber()).isTrue();
        assertThat(seat.path("y").isNumber()).isTrue();
        assertThat(seat.path("displayState").asText())
                .isIn("FREE", "OCCUPIED", "RESERVED_BY_ITEM", "UNCONFIRMED");
        if (restricted == null) {
            assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
        } else {
            assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState",
                    "restricted");
            assertThat(seat.path("restricted").isBoolean()).isTrue();
            assertThat(seat.path("restricted").booleanValue()).isEqualTo(restricted);
        }
    }

    private static Set<String> fieldNames(JsonNode node) {
        var names = new HashSet<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static Instant instant(JsonNode node) {
        assertThat(node.isTextual()).isTrue();
        return OffsetDateTime.parse(node.asText()).toInstant();
    }

    private static SeatFrame frame(long aggregateVersion, Instant capture, Source source,
                                   List<SeatUpdate> seats) {
        return new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1",
                aggregateVersion, capture.plusSeconds(2), TRACE, ROOM, 1, "CAM1", "S1", capture,
                capture.plusSeconds(1), source, "v1", seats);
    }

    private static MonitorInvalid invalid(long aggregateVersion, Instant occurredAt, InvalidType type,
                                          Instant recoveredAt) {
        return new MonitorInvalid(UUID.randomUUID(), "monitor.invalid", 1, "B", ROOM + ":CAM1",
                aggregateVersion, occurredAt.plusSeconds(1), TRACE, ROOM, "CAM1", type, null, occurredAt,
                recoveredAt);
    }

    private static RestrictionChanged restrictionEvent(long aggregateVersion, Instant occurredAt, String position,
                                                       boolean restricted, long snapshotVersion) {
        return new RestrictionChanged(UUID.randomUUID(), "restriction.changed", 1, "E",
                ROOM + ":1:" + position, aggregateVersion, occurredAt, TRACE, ROOM, position, 1, restricted,
                "DAMAGED", restricted ? occurredAt.minusSeconds(2) : null,
                restricted ? null : occurredAt.minusSeconds(2), "T-20261216-01", snapshotVersion);
    }

    private record ResponseView(JsonNode data, Map<String, JsonNode> seatsByPos) {
    }

    private static final class TestClock extends Clock {
        private Instant current;
        private final ZoneId zone;

        private TestClock(Instant current) {
            this(current, ZoneOffset.UTC);
        }

        private TestClock(Instant current, ZoneId zone) {
            this.current = current;
            this.zone = zone;
        }

        private void advance(Duration duration) {
            current = current.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new TestClock(current, zone);
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
