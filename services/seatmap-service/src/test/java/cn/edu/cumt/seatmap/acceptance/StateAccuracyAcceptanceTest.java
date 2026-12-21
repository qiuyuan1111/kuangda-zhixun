package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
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
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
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

/** D-NFR-05-T2 验收：四态正确率 100%，乱序/重复/旧版帧覆盖数为 0。 */
class StateAccuracyAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-E402";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S2";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "3-4", "AVAILABLE", null, "NTC-20261216-E", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final List<Position> POSITIONS = grid();
    private static final Map<String, Position> POSITIONS_BY_ID = byId(POSITIONS);
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 12, 3, 4,
            NOW.minusSeconds(3600), POSITIONS);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> FOUR_STATES = List.of("FREE", "OCCUPIED", "RESERVED_BY_ITEM", "UNCONFIRMED");

    private ProjectionSyncService sync;
    private MockMvc mvc;
    private final Map<String, Map<String, String>> pages = new HashMap<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:accuracy_" + UUID.randomUUID().toString()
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
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var reader = new DetailSnapshotReader((eligible, traceId) -> new DetailSnapshotReader.Resources(
                new DetailPage.Room("博学楼2号楼", 4, "E402"), false, Optional.of(LAYOUT)), projection,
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
    void tcD005T2FourStateAccuracyIs100PercentAndOutOfOrderOverwriteIsZero() throws Exception {
        int rounds = 4;
        int seatCount = POSITIONS.size();
        Instant base = NOW.minusSeconds(60);
        int accurate = 0;
        int total = 0;
        SeatFrame newestFrame = null;
        Instant newestCapture = null;
        for (int round = 0; round < rounds; round++) {
            Instant capture = base.plusSeconds(10L * round);
            Map<String, String> expected = expectedStates(round);
            assertThat(expected.values()).containsAll(FOUR_STATES);
            SeatFrame frame = frame(round + 1, capture, round);
            assertThat(sync.handle(frame)).isEqualTo(Outcome.APPLIED);
            newestFrame = frame;
            newestCapture = capture;
            ResponseView view = detail(capture);
            for (String posId : POSITIONS_BY_ID.keySet()) {
                total++;
                if (expected.get(posId).equals(view.states().get(posId))) {
                    accurate++;
                }
            }
        }
        assertThat(total).isEqualTo(rounds * seatCount).isEqualTo(48);
        assertThat(accurate).isEqualTo(total);

        int newestOffset = rounds - 1;
        Map<String, String> expectedAfterNewest = expectedStates(newestOffset);
        int staleOffset = (newestOffset + 1) % 4;
        List<Attempt> attempts = List.of(
                new Attempt("earlier-capture", frame(10, newestCapture.minusSeconds(5), staleOffset),
                        Outcome.LATE),
                new Attempt("same-capture-higher-version", frame(999, newestCapture, staleOffset),
                        Outcome.LATE),
                new Attempt("duplicate-frame", newestFrame, Outcome.DUPLICATE),
                new Attempt("future-layout-version", futureLayoutFrame(newestCapture.plusSeconds(1), staleOffset),
                        Outcome.LAYOUT_NOT_READY));

        int checked = 0;
        int overwritten = 0;
        for (Attempt attempt : attempts) {
            assertThat(sync.handle(attempt.frame())).as(attempt.name()).isEqualTo(attempt.expected());
            ResponseView view = detail(newestCapture);
            for (String posId : POSITIONS_BY_ID.keySet()) {
                checked++;
                if (!expectedAfterNewest.get(posId).equals(view.states().get(posId))) {
                    overwritten++;
                }
            }
        }
        assertThat(checked).isEqualTo(attempts.size() * seatCount).isEqualTo(48);
        assertThat(overwritten).isZero();

        int consistencyChecks = total + checked;
        int consistentChecks = accurate + (checked - overwritten);
        assertThat(consistencyChecks).isEqualTo(96);
        assertThat(consistentChecks).isEqualTo(consistencyChecks);
    }

    private ResponseView detail(Instant latestCapture) throws Exception {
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
        assertThat(mapping).isNotNull().hasSize(12);
        String raw = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        JsonNode body = JSON.readTree(raw);
        assertThat(body.path("code").intValue()).isZero();
        JsonNode data = body.path("data");
        assertThat(fieldNames(data)).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot",
                "source", "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(data.path("layoutVersion").longValue()).isEqualTo(1);
        assertThat(data.path("noticeSlot").asText()).isEqualTo("3-4");
        assertThat(data.path("source").asText()).isEqualTo("SIMULATED");
        assertThat(instant(data.path("latestCaptureTime").asText())).isEqualTo(latestCapture);
        assertThat(data.path("invalid").isNull()).isTrue();
        assertThat(data.path("seats").size()).isEqualTo(12);
        var states = new HashMap<String, String>();
        var seen = new HashSet<String>();
        for (JsonNode seat : data.path("seats")) {
            assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
            String seatKey = seat.path("seatKey").asText();
            assertThat(seatKey).startsWith("k_");
            String posId = mapping.get(seatKey);
            assertThat(posId).isNotNull();
            assertThat(seen.add(posId)).isTrue();
            Position position = POSITIONS_BY_ID.get(posId);
            assertThat(seat.path("x").decimalValue()).isEqualByComparingTo(position.x());
            assertThat(seat.path("y").decimalValue()).isEqualByComparingTo(position.y());
            states.put(posId, seat.path("displayState").asText());
        }
        assertThat(seen).containsExactlyInAnyOrderElementsOf(POSITIONS_BY_ID.keySet());
        for (String posId : POSITIONS_BY_ID.keySet()) {
            assertThat(raw).doesNotContain(posId);
        }
        return new ResponseView(pageId, Map.copyOf(states));
    }

    private static SeatFrame frame(long aggregateVersion, Instant capture, int offset) {
        return new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1",
                aggregateVersion, capture.plusSeconds(2), TRACE, ROOM, 1, "CAM1", SLOT, capture,
                capture.plusSeconds(1), Source.SIMULATED, "v1", updates(offset));
    }

    private static SeatFrame futureLayoutFrame(Instant capture, int offset) {
        return new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1",
                1, capture.plusSeconds(2), TRACE, ROOM, 2, "CAM1", SLOT, capture,
                capture.plusSeconds(1), Source.SIMULATED, "v1", updates(offset));
    }

    private static List<SeatUpdate> updates(int offset) {
        var updates = new ArrayList<SeatUpdate>();
        for (int index = 0; index < POSITIONS.size(); index++) {
            String posId = POSITIONS.get(index).posId();
            switch ((index + offset) % 4) {
                case 0 -> updates.add(new SeatUpdate(posId, SeatState.AVAILABLE, true));
                case 1 -> updates.add(new SeatUpdate(posId, SeatState.OCCUPIED, true));
                case 2 -> updates.add(new SeatUpdate(posId, SeatState.RESERVED_BY_ITEM, true));
                default -> updates.add(new SeatUpdate(posId, SeatState.UNKNOWN, false));
            }
        }
        return updates;
    }

    private static Map<String, String> expectedStates(int offset) {
        var expected = new HashMap<String, String>();
        for (int index = 0; index < POSITIONS.size(); index++) {
            expected.put(POSITIONS.get(index).posId(), FOUR_STATES.get((index + offset) % 4));
        }
        return Map.copyOf(expected);
    }

    private static Set<String> fieldNames(JsonNode node) {
        var names = new HashSet<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static Instant instant(String value) {
        return OffsetDateTime.parse(value).toInstant();
    }

    private static List<Position> grid() {
        var positions = new ArrayList<Position>();
        int index = 1;
        for (int row = 1; row <= 3; row++) {
            for (int col = 1; col <= 4; col++) {
                positions.add(new Position(String.format("e402-pos-%02d", index), row, col,
                        new BigDecimal(col).subtract(new BigDecimal("0.500000")),
                        BigDecimal.valueOf(row - 1).setScale(6)));
                index++;
            }
        }
        return positions;
    }

    private static Map<String, Position> byId(List<Position> positions) {
        var map = new HashMap<String, Position>();
        for (Position position : positions) {
            map.put(position.posId(), position);
        }
        return Map.copyOf(map);
    }

    private record Attempt(String name, SeatFrame frame, Outcome expected) {
    }

    private record ResponseView(String pageId, Map<String, String> states) {
    }
}
