package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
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

/** D-NFR-05-T1 验收：四态切换、重复/乱序帧到达与布局换版下的状态一致性。 */
class StateConsistencyAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-B305";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S2";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "3-4", "AVAILABLE", null, "NTC-20261216-2", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final List<String> V1_POSITIONS = List.of(
            "v1-pos-1", "v1-pos-2", "v1-pos-3", "v1-pos-4");
    private static final List<String> V2_POSITIONS = List.of(
            "v2-pos-1", "v2-pos-2", "v2-pos-3", "v2-pos-4", "v2-pos-5", "v2-pos-6");
    private static final PublishedLayout V1 = new PublishedLayout(ROOM, 1, 4, 2, 2,
            NOW.minusSeconds(3600), List.of(
            new Position("v1-pos-1", 1, 1, new BigDecimal("0.500000"), new BigDecimal("0.000000")),
            new Position("v1-pos-2", 1, 2, new BigDecimal("1.500000"), new BigDecimal("0.000000")),
            new Position("v1-pos-3", 2, 1, new BigDecimal("0.500000"), new BigDecimal("1.000000")),
            new Position("v1-pos-4", 2, 2, new BigDecimal("1.500000"), new BigDecimal("1.000000"))));
    private static final PublishedLayout V2 = new PublishedLayout(ROOM, 2, 6, 2, 3,
            NOW.minusSeconds(600), List.of(
            new Position("v2-pos-1", 1, 1, new BigDecimal("0.500000"), new BigDecimal("0.000000")),
            new Position("v2-pos-2", 1, 2, new BigDecimal("1.500000"), new BigDecimal("0.000000")),
            new Position("v2-pos-3", 1, 3, new BigDecimal("2.500000"), new BigDecimal("0.000000")),
            new Position("v2-pos-4", 2, 1, new BigDecimal("0.500000"), new BigDecimal("1.000000")),
            new Position("v2-pos-5", 2, 2, new BigDecimal("1.500000"), new BigDecimal("1.000000")),
            new Position("v2-pos-6", 2, 3, new BigDecimal("2.500000"), new BigDecimal("1.000000"))));
    private static final ObjectMapper JSON = new ObjectMapper();

    private PublishedLayout catalogLayout;
    private ProjectionSyncService sync;
    private MockMvc mvc;
    private final Map<String, Map<String, String>> pages = new HashMap<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:state_" + UUID.randomUUID().toString()
                .replace("-", "") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(db);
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
        var store = new JdbcProjectionEventStore(jdbc, transactions, projection);
        catalogLayout = V1;
        sync = new ProjectionSyncService((roomId, version, traceId) -> version == 2 ? V2 : V1,
                store, roomId -> { });
        projection.read(V1);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var reader = new DetailSnapshotReader((eligible, traceId) -> new DetailSnapshotReader.Resources(
                new DetailPage.Room("博学楼1号楼", 2, "B305"), false, Optional.of(catalogLayout)), projection,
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
    void tcD005T1FourStateSwitchSequenceKeepsMapping100Percent() throws Exception {
        Instant t0 = NOW.minusSeconds(50);
        List<List<SeatUpdate>> updates = List.of(
                List.of(new SeatUpdate("v1-pos-1", SeatState.AVAILABLE, true),
                        new SeatUpdate("v1-pos-2", SeatState.OCCUPIED, true),
                        new SeatUpdate("v1-pos-3", SeatState.RESERVED_BY_ITEM, true),
                        new SeatUpdate("v1-pos-4", SeatState.UNKNOWN, false)),
                List.of(new SeatUpdate("v1-pos-1", SeatState.OCCUPIED, true),
                        new SeatUpdate("v1-pos-2", SeatState.RESERVED_BY_ITEM, true),
                        new SeatUpdate("v1-pos-3", SeatState.UNKNOWN, false),
                        new SeatUpdate("v1-pos-4", SeatState.AVAILABLE, true)),
                List.of(new SeatUpdate("v1-pos-1", SeatState.RESERVED_BY_ITEM, true),
                        new SeatUpdate("v1-pos-2", SeatState.UNKNOWN, false),
                        new SeatUpdate("v1-pos-3", SeatState.AVAILABLE, true),
                        new SeatUpdate("v1-pos-4", SeatState.OCCUPIED, true)),
                List.of(new SeatUpdate("v1-pos-1", SeatState.UNKNOWN, false),
                        new SeatUpdate("v1-pos-2", SeatState.AVAILABLE, true),
                        new SeatUpdate("v1-pos-3", SeatState.OCCUPIED, true),
                        new SeatUpdate("v1-pos-4", SeatState.RESERVED_BY_ITEM, true)),
                List.of(new SeatUpdate("v1-pos-1", SeatState.AVAILABLE, true),
                        new SeatUpdate("v1-pos-2", SeatState.OCCUPIED, true),
                        new SeatUpdate("v1-pos-3", SeatState.RESERVED_BY_ITEM, true),
                        new SeatUpdate("v1-pos-4", SeatState.UNKNOWN, false)));
        List<Map<String, String>> expectedStates = List.of(
                Map.of("v1-pos-1", "FREE", "v1-pos-2", "OCCUPIED",
                        "v1-pos-3", "RESERVED_BY_ITEM", "v1-pos-4", "UNCONFIRMED"),
                Map.of("v1-pos-1", "OCCUPIED", "v1-pos-2", "RESERVED_BY_ITEM",
                        "v1-pos-3", "UNCONFIRMED", "v1-pos-4", "FREE"),
                Map.of("v1-pos-1", "RESERVED_BY_ITEM", "v1-pos-2", "UNCONFIRMED",
                        "v1-pos-3", "FREE", "v1-pos-4", "OCCUPIED"),
                Map.of("v1-pos-1", "UNCONFIRMED", "v1-pos-2", "FREE",
                        "v1-pos-3", "OCCUPIED", "v1-pos-4", "RESERVED_BY_ITEM"),
                Map.of("v1-pos-1", "FREE", "v1-pos-2", "OCCUPIED",
                        "v1-pos-3", "RESERVED_BY_ITEM", "v1-pos-4", "UNCONFIRMED"));

        int total = 0;
        int correct = 0;
        for (int i = 0; i < updates.size(); i++) {
            Instant capture = t0.plusSeconds(10L * i);
            assertThat(sync.handle(frame(1, i + 1, capture, updates.get(i)))).isEqualTo(Outcome.APPLIED);
            ResponseView view = detail(1, V1_POSITIONS);
            assertThat(instant(view.data().path("latestCaptureTime"))).isEqualTo(capture);
            assertThat(view.data().path("source").asText()).isEqualTo("SIMULATED");
            assertThat(view.data().path("invalid").isNull()).isTrue();
            for (String position : V1_POSITIONS) {
                String actual = view.seatsByPos().get(position).path("displayState").asText();
                assertThat(actual).isEqualTo(expectedStates.get(i).get(position));
                total++;
                if (actual.equals(expectedStates.get(i).get(position))) {
                    correct++;
                }
            }
        }
        assertThat(total).isEqualTo(20);
        assertThat(correct).isEqualTo(total);
    }

    @Test
    void tcD005T1DuplicateAndOutOfOrderFramesNeverOverrideNewerState() throws Exception {
        Instant newerCapture = NOW.minusSeconds(20);
        Map<String, String> expected = Map.of(
                "v1-pos-1", "OCCUPIED", "v1-pos-2", "RESERVED_BY_ITEM",
                "v1-pos-3", "FREE", "v1-pos-4", "UNCONFIRMED");
        SeatFrame newer = frame(1, 10, newerCapture, List.of(
                new SeatUpdate("v1-pos-1", SeatState.OCCUPIED, true),
                new SeatUpdate("v1-pos-2", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("v1-pos-3", SeatState.AVAILABLE, true),
                new SeatUpdate("v1-pos-4", SeatState.UNKNOWN, false)));
        assertThat(sync.handle(newer)).isEqualTo(Outcome.APPLIED);
        assertStates(detail(1, V1_POSITIONS), V1_POSITIONS, expected);

        int overridden = 0;
        assertThat(sync.handle(newer)).isEqualTo(Outcome.DUPLICATE);
        overridden += deviations(detail(1, V1_POSITIONS), V1_POSITIONS, expected);

        SeatFrame older = frame(1, 9, newerCapture.minusSeconds(10), allAvailableV1());
        assertThat(sync.handle(older)).isEqualTo(Outcome.LATE);
        overridden += deviations(detail(1, V1_POSITIONS), V1_POSITIONS, expected);

        SeatFrame sameCapture = frame(1, 11, newerCapture, allAvailableV1());
        assertThat(sync.handle(sameCapture)).isEqualTo(Outcome.LATE);
        overridden += deviations(detail(1, V1_POSITIONS), V1_POSITIONS, expected);

        assertThat(overridden).isZero();
        ResponseView latest = detail(1, V1_POSITIONS);
        assertThat(instant(latest.data().path("latestCaptureTime"))).isEqualTo(newerCapture);
        assertThat(latest.data().path("source").asText()).isEqualTo("SIMULATED");
        assertThat(latest.data().path("invalid").isNull()).isTrue();
    }

    @Test
    void tcD005T1LayoutVersionChangeResetsAndIsolatesSeats() throws Exception {
        Instant v1Capture = NOW.minusSeconds(40);
        assertThat(sync.handle(frame(1, 1, v1Capture, List.of(
                new SeatUpdate("v1-pos-1", SeatState.AVAILABLE, true),
                new SeatUpdate("v1-pos-2", SeatState.OCCUPIED, true),
                new SeatUpdate("v1-pos-3", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("v1-pos-4", SeatState.UNKNOWN, false))))).isEqualTo(Outcome.APPLIED);
        assertStates(detail(1, V1_POSITIONS), V1_POSITIONS, Map.of(
                "v1-pos-1", "FREE", "v1-pos-2", "OCCUPIED",
                "v1-pos-3", "RESERVED_BY_ITEM", "v1-pos-4", "UNCONFIRMED"));

        LayoutChanged changed = new LayoutChanged(UUID.randomUUID(), "layout.changed", 1, "A",
                ROOM, 2, NOW.minusSeconds(30), TRACE, ROOM, 2);
        assertThat(sync.handle(changed)).isEqualTo(Outcome.APPLIED);
        catalogLayout = V2;

        ResponseView v2Initial = detail(2, V2_POSITIONS);
        assertThat(v2Initial.data().path("source").isNull()).isTrue();
        assertThat(v2Initial.data().path("latestCaptureTime").isNull()).isTrue();
        assertThat(v2Initial.data().path("invalid").isNull()).isTrue();
        for (String position : V2_POSITIONS) {
            assertState(v2Initial, position, "UNCONFIRMED");
        }

        SeatFrame oldVersionFrame = frame(1, 2, NOW.minusSeconds(25), List.of(
                new SeatUpdate("v1-pos-1", SeatState.AVAILABLE, true),
                new SeatUpdate("v1-pos-2", SeatState.AVAILABLE, true),
                new SeatUpdate("v1-pos-3", SeatState.AVAILABLE, true),
                new SeatUpdate("v1-pos-4", SeatState.AVAILABLE, true)));
        assertThat(sync.handle(oldVersionFrame)).isEqualTo(Outcome.STALE);
        ResponseView stillInitial = detail(2, V2_POSITIONS);
        for (String position : V2_POSITIONS) {
            assertState(stillInitial, position, "UNCONFIRMED");
        }

        Instant v2Capture = NOW.minusSeconds(15);
        assertThat(sync.handle(frame(2, 3, v2Capture, List.of(
                new SeatUpdate("v2-pos-1", SeatState.AVAILABLE, true),
                new SeatUpdate("v2-pos-2", SeatState.OCCUPIED, true),
                new SeatUpdate("v2-pos-3", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("v2-pos-4", SeatState.UNKNOWN, false),
                new SeatUpdate("v2-pos-5", SeatState.OCCUPIED, true),
                new SeatUpdate("v2-pos-6", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);
        ResponseView v2Observed = detail(2, V2_POSITIONS);
        assertThat(instant(v2Observed.data().path("latestCaptureTime"))).isEqualTo(v2Capture);
        assertThat(v2Observed.data().path("source").asText()).isEqualTo("SIMULATED");
        assertStates(v2Observed, V2_POSITIONS, Map.of(
                "v2-pos-1", "FREE", "v2-pos-2", "OCCUPIED", "v2-pos-3", "RESERVED_BY_ITEM",
                "v2-pos-4", "UNCONFIRMED", "v2-pos-5", "OCCUPIED", "v2-pos-6", "FREE"));
        assertThat(v2Observed.seatsByPos().get("v2-pos-3").path("x").decimalValue())
                .isEqualByComparingTo("2.5");
        assertThat(v2Observed.seatsByPos().get("v2-pos-6").path("y").decimalValue())
                .isEqualByComparingTo("1");
    }

    private ResponseView detail(int expectedVersion, List<String> expectedPositions) throws Exception {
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
        assertThat(data.path("layoutVersion").longValue()).isEqualTo(expectedVersion);
        var byPosition = new HashMap<String, JsonNode>();
        var keys = new HashSet<String>();
        for (JsonNode seat : data.path("seats")) {
            assertThat(keys.add(seat.path("seatKey").asText())).isTrue();
            String position = mapping.get(seat.path("seatKey").asText());
            assertThat(position).isNotNull();
            assertThat(byPosition.put(position, seat)).isNull();
        }
        assertThat(byPosition.keySet()).containsExactlyInAnyOrderElementsOf(expectedPositions);
        return new ResponseView(data, byPosition);
    }

    private static void assertStates(ResponseView view, List<String> positions, Map<String, String> expected) {
        for (String position : positions) {
            assertThat(view.seatsByPos().get(position).path("displayState").asText())
                    .isEqualTo(expected.get(position));
        }
    }

    private static int deviations(ResponseView view, List<String> positions, Map<String, String> expected) {
        int mismatches = 0;
        for (String position : positions) {
            if (!view.seatsByPos().get(position).path("displayState").asText().equals(expected.get(position))) {
                mismatches++;
            }
        }
        return mismatches;
    }

    private static void assertState(ResponseView view, String position, String displayState) {
        JsonNode seat = view.seatsByPos().get(position);
        assertThat(seat).isNotNull();
        assertThat(seat.path("displayState").asText()).isEqualTo(displayState);
        assertThat(seat.path("seatKey").asText()).startsWith("k_");
        assertThat(seat.path("x").isNumber()).isTrue();
        assertThat(seat.path("y").isNumber()).isTrue();
        assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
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

    private static List<SeatUpdate> allAvailableV1() {
        return V1_POSITIONS.stream()
                .map(position -> new SeatUpdate(position, SeatState.AVAILABLE, true))
                .toList();
    }

    private static SeatFrame frame(long layoutVersion, long aggregateVersion, Instant capture,
                                   List<SeatUpdate> seats) {
        return new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1",
                aggregateVersion, capture.plusSeconds(2), TRACE, ROOM, layoutVersion, "CAM1", "S1", capture,
                capture.plusSeconds(1), Source.SIMULATED, "v1", seats);
    }

    private record ResponseView(JsonNode data, Map<String, JsonNode> seatsByPos) {
    }
}
