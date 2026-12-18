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
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** D-NFR-06-T2 验收：失效提示 1 秒内生效、失效期间不宣称可用及 90 秒边界。 */
class InvalidPromptTimingAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-C203";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S2";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "3-4", "AVAILABLE", null, "NTC-20261216-4", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final List<String> POSITIONS = List.of(
            "t-pos-1", "t-pos-2", "t-pos-3", "t-pos-4");
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 4, 2, 2,
            NOW.minusSeconds(3600), List.of(
            new Position("t-pos-1", 1, 1, new BigDecimal("0.500000"), new BigDecimal("0.000000")),
            new Position("t-pos-2", 1, 2, new BigDecimal("1.500000"), new BigDecimal("0.000000")),
            new Position("t-pos-3", 2, 1, new BigDecimal("0.500000"), new BigDecimal("1.000000")),
            new Position("t-pos-4", 2, 2, new BigDecimal("1.500000"), new BigDecimal("1.000000"))));
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long ONE_SECOND_MILLIS = 1000L;

    private ProjectionSyncService sync;
    private TestClock clock;
    private MockMvc mvc;
    private final Map<String, Map<String, String>> pages = new HashMap<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:timing_" + UUID.randomUUID().toString()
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
        sync = new ProjectionSyncService((roomId, version, traceId) -> LAYOUT, store, roomId -> { });
        projection.read(LAYOUT);
        clock = new TestClock(NOW);
        var reader = new DetailSnapshotReader((eligible, traceId) -> new DetailSnapshotReader.Resources(
                new DetailPage.Room("博学楼2号楼", 2, "C203"), false, Optional.of(LAYOUT)), projection,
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
    void tcD006T2AgeExactlyAtTIsNotStaleAndBeyondTPromptsWithinOneSecond() throws Exception {
        Instant capture = NOW.minusSeconds(90);
        assertThat(sync.handle(frame(1, capture, initialStates()))).isEqualTo(Outcome.APPLIED);

        ResponseView atLimit = detail();
        assertThat(atLimit.data().path("invalid").isNull()).isTrue();
        assertThat(availableSeatCount(atLimit)).isEqualTo(1);
        assertStates(atLimit, Map.of(
                "t-pos-1", "FREE", "t-pos-2", "OCCUPIED",
                "t-pos-3", "RESERVED_BY_ITEM", "t-pos-4", "UNCONFIRMED"));

        clock.advanceMillis(1);
        long start = System.nanoTime();
        ResponseView overLimit = detail();
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertThat(elapsedMillis).isLessThan(ONE_SECOND_MILLIS);
        JsonNode invalid = overLimit.data().path("invalid");
        assertThat(fieldNames(invalid)).containsExactlyInAnyOrder("type", "since");
        assertThat(invalid.path("type").asText()).isEqualTo("STALE");
        assertThat(instant(invalid.path("since"))).isEqualTo(capture.plusSeconds(90));
        assertThat(availableSeatCount(overLimit)).isZero();
        assertStates(overLimit, Map.of(
                "t-pos-1", "UNCONFIRMED", "t-pos-2", "UNCONFIRMED",
                "t-pos-3", "UNCONFIRMED", "t-pos-4", "UNCONFIRMED"));
    }

    @Test
    void tcD006T2MonitorInvalidPromptAppearsWithinOneSecondAndNeverClaimsAvailable() throws Exception {
        Instant capture = NOW.minusSeconds(20);
        assertThat(sync.handle(frame(1, capture, initialStates()))).isEqualTo(Outcome.APPLIED);
        assertThat(availableSeatCount(detail())).isEqualTo(1);

        Instant signalAt = NOW.minusSeconds(10);
        MonitorInvalid signal = new MonitorInvalid(UUID.randomUUID(), "monitor.invalid", 1, "B",
                ROOM + ":CAM1", 2, signalAt.plusSeconds(1), TRACE, ROOM, "CAM1", InvalidType.STREAM_LOST,
                capture, signalAt, null);
        long start = System.nanoTime();
        assertThat(sync.handle(signal)).isEqualTo(Outcome.APPLIED);
        ResponseView prompted = detail();
        long firstPromptMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertThat(firstPromptMillis).isLessThan(ONE_SECOND_MILLIS);
        assertThat(prompted.data().path("invalid").path("type").asText()).isEqualTo("STREAM_LOST");
        assertThat(instant(prompted.data().path("invalid").path("since"))).isEqualTo(signalAt);
        assertThat(availableSeatCount(prompted)).isZero();
        assertStates(prompted, Map.of(
                "t-pos-1", "UNCONFIRMED", "t-pos-2", "UNCONFIRMED",
                "t-pos-3", "UNCONFIRMED", "t-pos-4", "UNCONFIRMED"));

        int availableAcrossReads = availableSeatCount(prompted);
        for (int i = 0; i < 5; i++) {
            long readStart = System.nanoTime();
            ResponseView repeated = detail();
            long readMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - readStart);
            assertThat(readMillis).isLessThan(ONE_SECOND_MILLIS);
            assertThat(repeated.data().path("invalid").path("type").asText()).isEqualTo("STREAM_LOST");
            availableAcrossReads += availableSeatCount(repeated);
        }
        assertThat(availableAcrossReads).isZero();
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
        JsonNode data = body.path("data");
        assertThat(fieldNames(data)).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot",
                "source", "latestCaptureTime", "invalid", "highlightFlag", "seats");
        var byPosition = new HashMap<String, JsonNode>();
        for (JsonNode seat : data.path("seats")) {
            String position = mapping.get(seat.path("seatKey").asText());
            assertThat(position).isNotNull();
            assertThat(byPosition.put(position, seat)).isNull();
            assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
        }
        assertThat(byPosition.keySet()).containsExactlyInAnyOrderElementsOf(POSITIONS);
        return new ResponseView(data, byPosition);
    }

    private static void assertStates(ResponseView view, Map<String, String> expected) {
        for (String position : POSITIONS) {
            assertThat(view.seatsByPos().get(position).path("displayState").asText())
                    .isEqualTo(expected.get(position));
        }
    }

    private static int availableSeatCount(ResponseView view) {
        int available = 0;
        for (String position : POSITIONS) {
            if (view.seatsByPos().get(position).path("displayState").asText().equals("FREE")) {
                available++;
            }
        }
        return available;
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

    private static List<SeatUpdate> initialStates() {
        return List.of(
                new SeatUpdate("t-pos-1", SeatState.AVAILABLE, true),
                new SeatUpdate("t-pos-2", SeatState.OCCUPIED, true),
                new SeatUpdate("t-pos-3", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("t-pos-4", SeatState.UNKNOWN, false));
    }

    private static SeatFrame frame(long aggregateVersion, Instant capture, List<SeatUpdate> seats) {
        return new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1",
                aggregateVersion, capture.plusSeconds(2), TRACE, ROOM, 1, "CAM1", "S1", capture,
                capture.plusSeconds(1), Source.SIMULATED, "v1", seats);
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

        private void advanceMillis(long millis) {
            current = current.plusMillis(millis);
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
