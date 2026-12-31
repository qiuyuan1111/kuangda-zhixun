package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.AgentSeatTools;
import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.RestrictionChanged;
import cn.edu.cumt.seatmap.domain.RestrictionSnapshot;
import cn.edu.cumt.seatmap.domain.RoomSlot;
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

/** D-NFR-04-T2 验收：100 座布局下内部位置与可见座位键映射准确率 100%。 */
class MappingAccuracyAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-E401";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S1";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "1-2", "AVAILABLE", null, "NTC-20261216-E", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final List<Position> POSITIONS = grid();
    private static final Map<String, Position> POSITIONS_BY_ID = byId(POSITIONS);
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 100, 10, 10,
            NOW.minusSeconds(3600), POSITIONS);
    private static final ObjectMapper JSON = new ObjectMapper();

    private ProjectionSyncService sync;
    private JdbcLayoutProjection projection;
    private JdbcProjectionEventStore store;
    private MockMvc mvc;
    private final Map<String, Map<String, String>> pages = new HashMap<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:mapping_" + UUID.randomUUID().toString()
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
        projection = new JdbcLayoutProjection(jdbc, transactions);
        store = new JdbcProjectionEventStore(jdbc, transactions, projection);
        sync = new ProjectionSyncService((roomId, version, traceId) -> LAYOUT, store, roomId -> { });
        projection.read(LAYOUT);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var reader = new DetailSnapshotReader((eligible, traceId) -> new DetailSnapshotReader.Resources(
                new DetailPage.Room("博学楼2号楼", 4, "E401"), false, Optional.of(LAYOUT)), projection,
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
    void tcD004T2InternalPositionMappingAccuracyIs100PercentAcrossPages() throws Exception {
        Instant capture = NOW.minusSeconds(20);
        List<SeatUpdate> updates = new ArrayList<>();
        Map<String, String> expected = new HashMap<>();
        for (int index = 1; index <= 100; index++) {
            String posId = String.format("internal-pos-%03d", index);
            switch (index % 4) {
                case 1 -> {
                    updates.add(new SeatUpdate(posId, SeatState.AVAILABLE, true));
                    expected.put(posId, "FREE");
                }
                case 2 -> {
                    updates.add(new SeatUpdate(posId, SeatState.OCCUPIED, true));
                    expected.put(posId, "OCCUPIED");
                }
                case 3 -> {
                    updates.add(new SeatUpdate(posId, SeatState.RESERVED_BY_ITEM, true));
                    expected.put(posId, "RESERVED_BY_ITEM");
                }
                default -> {
                    updates.add(new SeatUpdate(posId, SeatState.UNKNOWN, false));
                    expected.put(posId, "UNCONFIRMED");
                }
            }
        }
        SeatFrame frame = new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1",
                1, capture.plusSeconds(2), TRACE, ROOM, 1, "CAM1", "S1", capture, capture.plusSeconds(1),
                Source.SIMULATED, "v1", updates);
        assertThat(sync.handle(frame)).isEqualTo(Outcome.APPLIED);

        ResponseView first = detail();
        ResponseView second = detail();
        assertThat(first.pageId()).isNotEqualTo(second.pageId());
        assertThat(first.seatKeys()).hasSize(100).doesNotContainAnyElementsOf(second.seatKeys());
        assertThat(second.seatKeys()).hasSize(100);

        int total = 0;
        int correct = 0;
        for (ResponseView view : List.of(first, second)) {
            assertThat(view.mapping()).hasSize(100);
            assertThat(view.mapping().values()).containsExactlyInAnyOrderElementsOf(POSITIONS_BY_ID.keySet());
            for (var entry : view.mapping().entrySet()) {
                String seatKey = entry.getKey();
                String posId = entry.getValue();
                JsonNode seat = view.seatsByKey().get(seatKey);
                Position position = POSITIONS_BY_ID.get(posId);
                assertThat(seat).isNotNull();
                assertThat(position).isNotNull();
                assertThat(seat.path("x").decimalValue()).isEqualByComparingTo(position.x());
                assertThat(seat.path("y").decimalValue()).isEqualByComparingTo(position.y());
                assertThat(seat.path("displayState").asText()).isEqualTo(expected.get(posId));
                total++;
                if (seat.path("x").decimalValue().compareTo(position.x()) == 0
                        && seat.path("y").decimalValue().compareTo(position.y()) == 0
                        && seat.path("displayState").asText().equals(expected.get(posId))) {
                    correct++;
                }
            }
            for (String posId : POSITIONS_BY_ID.keySet()) {
                assertThat(view.raw()).doesNotContain(posId);
            }
        }
        assertThat(total).isEqualTo(200);
        assertThat(correct).isEqualTo(total);
        if (Boolean.getBoolean("seatmap.local.bench")) measureDetail();
    }

    /** 单线程、100 席、固定内存资格、H2 投影、内存页映射。仅统计 MockMvc 请求及响应序列化。 */
    private void measureDetail() throws Exception {
        long[] nanos = new long[500];
        for (int i = -50; i < nanos.length; i++) {
            var request = get(DETAIL_PATH, ROOM).param("date", DATE).param("slot", SLOT)
                    .header("X-Trace-Id", UUID.randomUUID().toString()).principal(() -> "student");
            long start = System.nanoTime();
            var response = mvc.perform(request).andReturn().getResponse();
            long elapsed = System.nanoTime() - start;
            var body = JSON.readTree(response.getContentAsByteArray());
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(body.path("code").asInt(-1)).isZero();
            assertThat(body.path("data").path("seats").size()).isEqualTo(100);
            assertThat(pages.remove(response.getHeader("X-Page-Id"))).hasSize(100);
            if (i >= 0) nanos[i] = elapsed;
        }
        java.util.Arrays.sort(nanos);
        System.out.printf(java.util.Locale.ROOT,
                "D_BENCH {\"name\":\"detail-mockmvc\",\"count\":500,\"warmup\":50,"
                + "\"p50_ms\":%.4f,\"p95_ms\":%.4f,\"p99_ms\":%.4f}%n",
                nanos[249] / 1e6, nanos[474] / 1e6, nanos[494] / 1e6);
    }

    /** 五模块接口语义在 D 进程内的组合回归，外部身份、上游和消息均为夹具。 */
    @Test
    void serviceCSeesBFreeSeatsMinusERestrictionsAndLosesAccessAfterACloses() {
        var capture = NOW.minusSeconds(10);
        var updates = POSITIONS.stream().map(pos -> new SeatUpdate(pos.posId(), SeatState.AVAILABLE, true)).toList();
        var frame = new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1", 1,
                capture.plusSeconds(2), TRACE, ROOM, 1, "CAM1", "S1", capture, capture.plusSeconds(1),
                Source.SIMULATED, "v1", updates);
        assertThat(sync.handle(frame)).isEqualTo(Outcome.APPLIED);
        String seat = POSITIONS.getFirst().posId();
        var restriction = new RestrictionChanged(UUID.randomUUID(), "restriction.changed", 1, "E", ROOM, 1,
                NOW, TRACE, ROOM, seat, 1, true, "FACILITY", NOW, null, "TEST-1", 1);
        var snapshot = new RestrictionSnapshot(ROOM, 1, 1, NOW, List.of(new RestrictionSnapshot.Item(seat, true, NOW)));
        var fromE = new ProjectionSyncService((room, version, trace) -> LAYOUT, store, room -> { }, null,
                (room, version, trace) -> snapshot);
        assertThat(fromE.handle(restriction)).isEqualTo(Outcome.APPLIED);
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        var tools = new AgentSeatTools((requested, trace) -> closed.get() ? Optional.empty() : Optional.of(ELIGIBLE),
                (eligible, trace) -> new AgentSeatTools.Resources(new AgentSeatTools.RoomInfo("B2", "博学楼2号楼",
                        4, "E401"), false, Optional.of(LAYOUT)), projection::readExisting, Clock.fixed(NOW, ZoneOffset.UTC));
        var slot = new RoomSlot(ROOM, LocalDate.parse(DATE), SLOT);
        var caller = new AgentSeatTools.Access("SERVICE_C", true);
        var tool = AgentSeatTools.Tool.AVAILABILITY;
        var availability = (AgentSeatTools.Availability) tools.query(caller, tool, slot, 100, 1L, TRACE);
        assertThat(availability.recommendableFree()).isEqualTo(99);
        assertThat(availability.restrictedCount()).isOne();
        assertThat(availability.minFreeResult()).isEqualTo(AgentSeatTools.MinFreeResult.NOT_MET);
        var map = (AgentSeatTools.SeatMap) tools.query(caller, AgentSeatTools.Tool.SEAT_MAP, slot, null, 1L, TRACE);
        assertThat(map.summary().recommendableFree()).isEqualTo(99);
        assertThat(tools.query(caller, AgentSeatTools.Tool.CONTEXT, slot, null, 1L, TRACE))
                .isInstanceOf(AgentSeatTools.Context.class);
        var other = new AgentSeatTools.Access("SERVICE_C", false);
        assertThat(((AgentSeatTools.Failure) tools.query(other, tool, slot, null, null, TRACE)).reason())
                .isEqualTo(AgentSeatTools.FailureReason.FORBIDDEN);
        closed.set(true);
        assertThat(((AgentSeatTools.Failure) tools.query(caller, tool, slot, null, null, TRACE)).reason())
                .isEqualTo(AgentSeatTools.FailureReason.ELIGIBILITY_UNKNOWN);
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
        String raw = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        JsonNode body = JSON.readTree(raw);
        assertThat(body.path("code").intValue()).isZero();
        JsonNode data = body.path("data");
        assertThat(fieldNames(data)).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot",
                "source", "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(data.path("layoutVersion").longValue()).isEqualTo(1);
        assertThat(data.path("noticeSlot").asText()).isEqualTo("1-2");
        assertThat(data.path("source").asText()).isEqualTo("SIMULATED");
        assertThat(data.path("seats").size()).isEqualTo(100);
        var seatsByKey = new HashMap<String, JsonNode>();
        var seenPositions = new HashSet<String>();
        for (JsonNode seat : data.path("seats")) {
            assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
            String seatKey = seat.path("seatKey").asText();
            assertThat(seatKey).startsWith("k_");
            assertThat(seatsByKey.put(seatKey, seat)).isNull();
            String posId = mapping.get(seatKey);
            assertThat(posId).isNotNull();
            assertThat(seenPositions.add(posId)).isTrue();
        }
        assertThat(seenPositions).containsExactlyInAnyOrderElementsOf(POSITIONS_BY_ID.keySet());
        assertThat(seatsByKey.keySet()).isEqualTo(mapping.keySet());
        return new ResponseView(pageId, raw, Map.copyOf(mapping), Map.copyOf(seatsByKey));
    }

    private static Set<String> fieldNames(JsonNode node) {
        var names = new HashSet<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static List<Position> grid() {
        var positions = new ArrayList<Position>();
        int index = 1;
        for (int row = 1; row <= 10; row++) {
            for (int col = 1; col <= 10; col++) {
                positions.add(new Position(String.format("internal-pos-%03d", index), row, col,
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

    private record ResponseView(String pageId, String raw, Map<String, String> mapping,
                                Map<String, JsonNode> seatsByKey) {
        Set<String> seatKeys() {
            return mapping.keySet();
        }
    }
}
