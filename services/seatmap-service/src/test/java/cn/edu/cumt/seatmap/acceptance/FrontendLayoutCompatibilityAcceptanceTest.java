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
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** D-NFR-09-T2 验收：同一详情协议跨尺寸布局切换，端侧无需修改页面代码的接口层验证。 */
class FrontendLayoutCompatibilityAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-E405";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S1";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "1-2", "AVAILABLE", null, "NTC-20261216-E", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final List<Position> V1_POSITIONS = grid("v1-pos", 2, 3);
    private static final Map<String, Position> V1_BY_ID = byId(V1_POSITIONS);
    private static final PublishedLayout V1 = new PublishedLayout(ROOM, 1, 6, 2, 3,
            NOW.minusSeconds(3600), V1_POSITIONS);
    private static final List<Position> V2_POSITIONS = grid("v2-pos", 3, 4);
    private static final Map<String, Position> V2_BY_ID = byId(V2_POSITIONS);
    private static final PublishedLayout V2 = new PublishedLayout(ROOM, 2, 12, 3, 4,
            NOW.minusSeconds(1800), V2_POSITIONS);
    private static final ObjectMapper JSON = new ObjectMapper();

    private ProjectionSyncService sync;
    private MockMvc mvc;
    private final AtomicReference<PublishedLayout> catalogLayout = new AtomicReference<>(V1);
    private final Map<String, Map<String, String>> pages = new HashMap<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:compat_" + UUID.randomUUID().toString()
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
        sync = new ProjectionSyncService((roomId, version, traceId) -> version == 2 ? V2 : V1, store, roomId -> { });
        projection.read(V1);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var reader = new DetailSnapshotReader((eligible, traceId) -> new DetailSnapshotReader.Resources(
                new DetailPage.Room("博学楼2号楼", 4, "E405"), false, Optional.of(catalogLayout.get())),
                projection, (pageId, caller, slot, version, positions, snapshot, remaining) -> {
                    pages.put(pageId, Map.copyOf(positions));
                    return true;
                }, clock);
        var query = new SeatMapQuery((requested, traceId) -> Optional.of(ELIGIBLE), reader,
                (traceId, caller, roomId, denial, at) -> { }, clock);
        mvc = MockMvcBuilders.standaloneSetup(new DetailController((principal, roomId) -> STUDENT, query))
                .setControllerAdvice(new DetailErrorAdvice()).build();
    }

    @Test
    void tcD009T2SameEndpointRendersSwitchedLayoutWithoutContractChanges() throws Exception {
        Instant v1Capture = NOW.minusSeconds(40);
        assertThat(sync.handle(frame(1, 1, v1Capture, Source.SIMULATED, "CAM1",
                updates(V1_POSITIONS, 0, SeatState.AVAILABLE, SeatState.OCCUPIED,
                        SeatState.RESERVED_BY_ITEM, SeatState.UNKNOWN)))).isEqualTo(Outcome.APPLIED);
        ResponseView before = detail(V1, V2_BY_ID.keySet(), 1, "SIMULATED", v1Capture,
                expectedStates(V1_POSITIONS, 0, SeatState.AVAILABLE, SeatState.OCCUPIED,
                        SeatState.RESERVED_BY_ITEM, SeatState.UNKNOWN));

        LayoutChanged changed = new LayoutChanged(UUID.randomUUID(), "layout.changed", 1, "A", ROOM,
                2, NOW.minusSeconds(20), TRACE, ROOM, 2);
        assertThat(sync.handle(changed)).isEqualTo(Outcome.APPLIED);
        catalogLayout.set(V2);
        ResponseView afterSwitch = detail(V2, V1_BY_ID.keySet(), 2, null, null,
                allUnconfirmed(V2_POSITIONS));

        Instant v2Capture = NOW.minusSeconds(10);
        SeatState[] pattern = {SeatState.AVAILABLE, SeatState.OCCUPIED,
                SeatState.RESERVED_BY_ITEM, SeatState.UNKNOWN};
        assertThat(sync.handle(frame(2, 1, v2Capture, Source.LIVE, "CAM2",
                updates(V2_POSITIONS, 1, pattern)))).isEqualTo(Outcome.APPLIED);
        ResponseView afterLive = detail(V2, V1_BY_ID.keySet(), 2, "LIVE", v2Capture,
                expectedStates(V2_POSITIONS, 1, pattern));

        assertThat(before.detailFields()).isEqualTo(afterSwitch.detailFields())
                .isEqualTo(afterLive.detailFields());
        assertThat(before.detailFields()).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot",
                "source", "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(before.seatFields()).isEqualTo(afterSwitch.seatFields()).isEqualTo(afterLive.seatFields());
        assertThat(before.seatFields()).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
        assertThat(before.seatCount()).isEqualTo(6);
        assertThat(afterSwitch.seatCount()).isEqualTo(12);
        assertThat(afterLive.seatCount()).isEqualTo(12);
        assertThat(before.seatKeys()).hasSize(6).doesNotContainAnyElementsOf(afterSwitch.seatKeys());
        assertThat(afterSwitch.seatKeys()).hasSize(12);
    }

    private ResponseView detail(PublishedLayout layout, Set<String> forbiddenIds, long expectedVersion,
                                String expectedSource, Instant expectedLatest,
                                Map<String, String> expectedStates) throws Exception {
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
        assertThat(mapping).isNotNull().hasSize(layout.capacity());
        String raw = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        JsonNode body = JSON.readTree(raw);
        assertThat(body.path("code").intValue()).isZero();
        JsonNode data = body.path("data");
        Set<String> detailFields = fieldNames(data);
        assertThat(detailFields).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot",
                "source", "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(data.path("layoutVersion").longValue()).isEqualTo(expectedVersion);
        assertThat(data.path("noticeSlot").asText()).isEqualTo("1-2");
        String actualSource = data.path("source").isNull() ? null : data.path("source").asText();
        assertThat(actualSource).isEqualTo(expectedSource);
        Instant actualLatest = data.path("latestCaptureTime").isNull() ? null
                : instant(data.path("latestCaptureTime").asText());
        assertThat(actualLatest).isEqualTo(expectedLatest);
        assertThat(data.path("invalid").isNull()).isTrue();
        assertThat(data.path("highlightFlag").booleanValue()).isFalse();
        assertThat(data.path("seats").size()).isEqualTo(layout.capacity());
        var positionsById = byId(layout.positions());
        var states = new HashMap<String, String>();
        var seatKeys = new HashSet<String>();
        Set<String> seatFields = null;
        for (JsonNode seat : data.path("seats")) {
            Set<String> fields = fieldNames(seat);
            assertThat(fields).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
            if (seatFields == null) {
                seatFields = fields;
            } else {
                assertThat(fields).isEqualTo(seatFields);
            }
            String seatKey = seat.path("seatKey").asText();
            assertThat(seatKey).startsWith("k_");
            assertThat(seatKeys.add(seatKey)).isTrue();
            String posId = mapping.get(seatKey);
            assertThat(posId).isNotNull();
            Position position = positionsById.get(posId);
            assertThat(position).isNotNull();
            assertThat(seat.path("x").decimalValue()).isEqualByComparingTo(position.x());
            assertThat(seat.path("y").decimalValue()).isEqualByComparingTo(position.y());
            states.put(posId, seat.path("displayState").asText());
        }
        assertThat(seatFields).isNotNull();
        assertThat(seatKeys).isEqualTo(mapping.keySet());
        assertThat(states.keySet()).containsExactlyInAnyOrderElementsOf(mapping.values());
        assertThat(states).isEqualTo(expectedStates);
        for (String posId : positionsById.keySet()) {
            assertThat(raw).doesNotContain(posId);
        }
        for (String posId : forbiddenIds) {
            assertThat(raw).doesNotContain(posId);
        }
        return new ResponseView(detailFields, seatFields, seatKeys, layout.capacity());
    }

    private static SeatFrame frame(long layoutVersion, long aggregateVersion, Instant capture, Source source,
                                   String cameraId, List<SeatUpdate> updates) {
        return new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":" + cameraId,
                aggregateVersion, capture.plusSeconds(2), TRACE, ROOM, layoutVersion, cameraId, "SESSION-" + cameraId,
                capture, capture.plusSeconds(1), source, "v1", updates);
    }

    private static List<SeatUpdate> updates(List<Position> positions, int offset, SeatState... pattern) {
        var updates = new ArrayList<SeatUpdate>();
        for (int index = 0; index < positions.size(); index++) {
            SeatState state = pattern[(index + offset) % pattern.length];
            boolean valid = state != SeatState.UNKNOWN;
            updates.add(new SeatUpdate(positions.get(index).posId(), state, valid));
        }
        return updates;
    }

    private static Map<String, String> expectedStates(List<Position> positions, int offset, SeatState... pattern) {
        var expected = new HashMap<String, String>();
        for (int index = 0; index < positions.size(); index++) {
            SeatState state = pattern[(index + offset) % pattern.length];
            String display = switch (state) {
                case AVAILABLE -> "FREE";
                case OCCUPIED -> "OCCUPIED";
                case RESERVED_BY_ITEM -> "RESERVED_BY_ITEM";
                case UNKNOWN -> "UNCONFIRMED";
            };
            expected.put(positions.get(index).posId(), display);
        }
        return Map.copyOf(expected);
    }

    private static Map<String, String> allUnconfirmed(List<Position> positions) {
        var expected = new HashMap<String, String>();
        for (Position position : positions) {
            expected.put(position.posId(), "UNCONFIRMED");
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

    private static List<Position> grid(String prefix, int rows, int cols) {
        var positions = new ArrayList<Position>();
        int index = 1;
        for (int row = 1; row <= rows; row++) {
            for (int col = 1; col <= cols; col++) {
                positions.add(new Position(String.format("%s-%02d", prefix, index), row, col,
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

    private record ResponseView(Set<String> detailFields, Set<String> seatFields, Set<String> seatKeys,
                                int seatCount) {
    }
}
