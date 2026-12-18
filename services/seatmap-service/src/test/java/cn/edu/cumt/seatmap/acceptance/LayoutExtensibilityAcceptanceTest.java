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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** D-NFR-09-T1 验收：两类不同行列/容量布局与模拟数据源配置复用同一详情链路。 */
class LayoutExtensibilityAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM_A = "B3-D101";
    private static final String ROOM_B = "B3-D102";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S1";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE_A = eligible(ROOM_A, "NTC-20261216-A");
    private static final RoomEligibility ELIGIBLE_B = eligible(ROOM_B, "NTC-20261216-B");
    private static final PublishedLayout LAYOUT_A = new PublishedLayout(ROOM_A, 1, 6, 1, 6,
            NOW.minusSeconds(3600), grid("d101-pos-", 1, 6));
    private static final PublishedLayout LAYOUT_B = new PublishedLayout(ROOM_B, 1, 20, 4, 5,
            NOW.minusSeconds(3600), grid("d102-pos-", 4, 5));
    private static final ObjectMapper JSON = new ObjectMapper();

    private ProjectionSyncService sync;
    private MockMvc mvc;
    private final Map<String, Map<String, String>> pages = new HashMap<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:extensible_" + UUID.randomUUID().toString()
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
        sync = new ProjectionSyncService((roomId, version, traceId) -> ROOM_B.equals(roomId) ? LAYOUT_B : LAYOUT_A,
                store, roomId -> { });
        projection.read(LAYOUT_A);
        projection.read(LAYOUT_B);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var reader = new DetailSnapshotReader((eligible, traceId) -> {
            if (ROOM_A.equals(eligible.roomId())) {
                return new DetailSnapshotReader.Resources(
                        new DetailPage.Room("博学楼3号楼", 1, "D101"), false, Optional.of(LAYOUT_A));
            }
            return new DetailSnapshotReader.Resources(
                    new DetailPage.Room("博学楼3号楼", 4, "D102"), false, Optional.of(LAYOUT_B));
        }, projection, (pageId, caller, slot, version, positions, snapshot, remaining) -> {
            pages.put(pageId, Map.copyOf(positions));
            return true;
        }, clock);
        var query = new SeatMapQuery((requested, traceId) -> switch (requested.roomId()) {
            case ROOM_A -> Optional.of(ELIGIBLE_A);
            case ROOM_B -> Optional.of(ELIGIBLE_B);
            default -> Optional.empty();
        }, reader, (traceId, caller, roomId, denial, at) -> { }, clock);
        mvc = MockMvcBuilders.standaloneSetup(new DetailController((principal, roomId) -> STUDENT, query))
                .setControllerAdvice(new DetailErrorAdvice()).build();
    }

    @Test
    void tcD009T1TwoConfiguredLayoutsRenderThroughSameEndpoint() throws Exception {
        Instant capture = NOW.minusSeconds(20);
        List<SeatUpdate> updatesA = List.of(
                new SeatUpdate("d101-pos-1", SeatState.AVAILABLE, true),
                new SeatUpdate("d101-pos-2", SeatState.OCCUPIED, true),
                new SeatUpdate("d101-pos-3", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("d101-pos-4", SeatState.UNKNOWN, false),
                new SeatUpdate("d101-pos-5", SeatState.AVAILABLE, true),
                new SeatUpdate("d101-pos-6", SeatState.OCCUPIED, true));
        List<SeatUpdate> updatesB = new ArrayList<>();
        Map<String, String> expectedB = new HashMap<>();
        for (int i = 1; i <= 20; i++) {
            String posId = "d102-pos-" + i;
            switch (i % 4) {
                case 0 -> {
                    updatesB.add(new SeatUpdate(posId, SeatState.UNKNOWN, false));
                    expectedB.put(posId, "UNCONFIRMED");
                }
                case 1 -> {
                    updatesB.add(new SeatUpdate(posId, SeatState.AVAILABLE, true));
                    expectedB.put(posId, "FREE");
                }
                case 2 -> {
                    updatesB.add(new SeatUpdate(posId, SeatState.OCCUPIED, true));
                    expectedB.put(posId, "OCCUPIED");
                }
                default -> {
                    updatesB.add(new SeatUpdate(posId, SeatState.RESERVED_BY_ITEM, true));
                    expectedB.put(posId, "RESERVED_BY_ITEM");
                }
            }
        }
        Map<String, String> expectedA = Map.of(
                "d101-pos-1", "FREE", "d101-pos-2", "OCCUPIED", "d101-pos-3", "RESERVED_BY_ITEM",
                "d101-pos-4", "UNCONFIRMED", "d101-pos-5", "FREE", "d101-pos-6", "OCCUPIED");
        assertThat(sync.handle(frame(ROOM_A, capture, updatesA))).isEqualTo(Outcome.APPLIED);
        assertThat(sync.handle(frame(ROOM_B, capture, updatesB))).isEqualTo(Outcome.APPLIED);

        checkRoom(ROOM_A, LAYOUT_A, expectedA, capture, 1, "D101");
        checkRoom(ROOM_B, LAYOUT_B, expectedB, capture, 4, "D102");
        assertThat(LAYOUT_A.gridRows()).isEqualTo(1);
        assertThat(LAYOUT_A.gridCols()).isEqualTo(6);
        assertThat(LAYOUT_B.gridRows()).isEqualTo(4);
        assertThat(LAYOUT_B.gridCols()).isEqualTo(5);
    }

    @Test
    void tcD009T1InvalidLayoutConfigurationsAreRejected() {
        assertThatThrownBy(() -> new PublishedLayout(ROOM_A, 1, 5, 1, 6, NOW.minusSeconds(1),
                LAYOUT_A.positions())).isInstanceOf(IllegalArgumentException.class);
        var duplicated = List.of(
                new Position("dup-a", 1, 1, new BigDecimal("0.500000"), new BigDecimal("0.000000")),
                new Position("dup-b", 1, 1, new BigDecimal("1.500000"), new BigDecimal("1.000000")));
        assertThatThrownBy(() -> new PublishedLayout(ROOM_A, 1, 2, 1, 2, NOW.minusSeconds(1), duplicated))
                .isInstanceOf(IllegalArgumentException.class);
        var outOfBounds = List.of(
                new Position("oob-a", 2, 1, new BigDecimal("0.500000"), new BigDecimal("0.000000")));
        assertThatThrownBy(() -> new PublishedLayout(ROOM_A, 1, 1, 1, 1, NOW.minusSeconds(1), outOfBounds))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void checkRoom(String roomId, PublishedLayout layout, Map<String, String> expected,
                           Instant capture, int floor, String roomNo) throws Exception {
        var result = mvc.perform(get(DETAIL_PATH, roomId)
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
        String raw = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        JsonNode body = JSON.readTree(raw);
        assertThat(body.path("code").intValue()).isZero();
        JsonNode data = body.path("data");
        assertThat(fieldNames(data)).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot",
                "source", "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(data.path("room").path("building").asText()).isEqualTo("博学楼3号楼");
        assertThat(data.path("room").path("floor").intValue()).isEqualTo(floor);
        assertThat(data.path("room").path("roomNo").asText()).isEqualTo(roomNo);
        assertThat(data.path("layoutVersion").longValue()).isEqualTo(layout.version());
        assertThat(data.path("noticeSlot").asText()).isEqualTo("1-2");
        assertThat(data.path("source").asText()).isEqualTo("SIMULATED");
        assertThat(instant(data.path("latestCaptureTime"))).isEqualTo(capture);
        assertThat(data.path("invalid").isNull()).isTrue();
        assertThat(data.path("highlightFlag").booleanValue()).isFalse();
        assertThat(data.path("seats").size()).isEqualTo(layout.capacity());
        Map<String, Position> positions = new HashMap<>();
        for (Position position : layout.positions()) {
            positions.put(position.posId(), position);
            assertThat(raw).doesNotContain(position.posId());
        }
        var seenCoordinates = new HashSet<String>();
        var seenPositions = new HashSet<String>();
        for (JsonNode seat : data.path("seats")) {
            assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
            assertThat(seat.path("seatKey").asText()).startsWith("k_");
            String positionId = mapping.get(seat.path("seatKey").asText());
            assertThat(positionId).isNotNull();
            assertThat(seenPositions.add(positionId)).isTrue();
            Position expectedPosition = positions.get(positionId);
            assertThat(seat.path("x").decimalValue())
                    .isEqualByComparingTo(expectedPosition.x());
            assertThat(seat.path("y").decimalValue())
                    .isEqualByComparingTo(expectedPosition.y());
            assertThat(seenCoordinates.add(seat.path("x").asText() + "," + seat.path("y").asText())).isTrue();
            assertThat(seat.path("displayState").asText()).isEqualTo(expected.get(positionId));
        }
        assertThat(seenPositions).containsExactlyInAnyOrderElementsOf(positions.keySet());
    }

    private static RoomEligibility eligible(String roomId, String noticeVersion) {
        return new RoomEligibility(roomId, LocalDate.parse(DATE), SLOT, "1-2", "AVAILABLE", null,
                noticeVersion, "RULE-1",
                OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
                OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    }

    private static List<Position> grid(String prefix, int rows, int cols) {
        var positions = new ArrayList<Position>();
        int index = 1;
        for (int row = 1; row <= rows; row++) {
            for (int col = 1; col <= cols; col++) {
                positions.add(new Position(prefix + index, row, col,
                        new BigDecimal(col).subtract(new BigDecimal("0.500000")),
                        BigDecimal.valueOf(row - 1).setScale(6)));
                index++;
            }
        }
        return positions;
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

    private static SeatFrame frame(String roomId, Instant capture, List<SeatUpdate> seats) {
        return new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", roomId + ":CAM1",
                1, capture.plusSeconds(2), TRACE, roomId, 1, "CAM1", "S1", capture,
                capture.plusSeconds(1), Source.SIMULATED, "v1", seats);
    }
}
