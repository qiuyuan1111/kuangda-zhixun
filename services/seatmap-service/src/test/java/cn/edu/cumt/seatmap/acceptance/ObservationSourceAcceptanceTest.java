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

/** D-NFR-05-T4 验收：逐场景比对观测时间、可用座位数与来源标识。 */
class ObservationSourceAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-E404";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S2";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "3-4", "AVAILABLE", null, "NTC-20261216-E", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final List<Position> POSITIONS = List.of(
            new Position("e404-pos-01", 1, 1, new BigDecimal("0.500000"), new BigDecimal("0.000000")),
            new Position("e404-pos-02", 1, 2, new BigDecimal("1.500000"), new BigDecimal("0.000000")),
            new Position("e404-pos-03", 2, 1, new BigDecimal("0.500000"), new BigDecimal("1.000000")),
            new Position("e404-pos-04", 2, 2, new BigDecimal("1.500000"), new BigDecimal("1.000000")));
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 4, 2, 2,
            NOW.minusSeconds(3600), POSITIONS);
    private static final ObjectMapper JSON = new ObjectMapper();

    private ProjectionSyncService sync;
    private MockMvc mvc;
    private final Map<String, Map<String, String>> pages = new HashMap<>();
    private int scenarioCount;
    private int sourceMatches;
    private int timeMatches;
    private int availableCountMatches;
    private int stateMatches;

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:source_" + UUID.randomUUID().toString()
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
                new DetailPage.Room("博学楼2号楼", 4, "E404"), false, Optional.of(LAYOUT)), projection,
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
    void tcD005T4ObservationTimeAvailableCountAndSourceMatchEachScenario() throws Exception {
        verifyDetail("no-observation", null, null, 0, Map.of(
                "e404-pos-01", "UNCONFIRMED", "e404-pos-02", "UNCONFIRMED",
                "e404-pos-03", "UNCONFIRMED", "e404-pos-04", "UNCONFIRMED"));

        Instant simulatedCapture = NOW.minusSeconds(50);
        applyScenario(1, "CAM1", "CAM1-SESSION", Source.SIMULATED, simulatedCapture, List.of(
                new SeatUpdate("e404-pos-01", SeatState.AVAILABLE, true),
                new SeatUpdate("e404-pos-02", SeatState.AVAILABLE, true),
                new SeatUpdate("e404-pos-03", SeatState.OCCUPIED, true),
                new SeatUpdate("e404-pos-04", SeatState.RESERVED_BY_ITEM, true)),
                simulatedCapture, "SIMULATED", 2, Map.of(
                        "e404-pos-01", "FREE", "e404-pos-02", "FREE",
                        "e404-pos-03", "OCCUPIED", "e404-pos-04", "RESERVED_BY_ITEM"));

        Instant liveCapture = NOW.minusSeconds(40);
        applyScenario(2, "CAM2", "CAM2-SESSION", Source.LIVE, liveCapture, List.of(
                new SeatUpdate("e404-pos-01", SeatState.AVAILABLE, true),
                new SeatUpdate("e404-pos-02", SeatState.AVAILABLE, true),
                new SeatUpdate("e404-pos-03", SeatState.AVAILABLE, true),
                new SeatUpdate("e404-pos-04", SeatState.OCCUPIED, true)),
                liveCapture, "LIVE", 3, Map.of(
                        "e404-pos-01", "FREE", "e404-pos-02", "FREE",
                        "e404-pos-03", "FREE", "e404-pos-04", "OCCUPIED"));

        Instant partialCapture = NOW.minusSeconds(30);
        applyScenario(3, "CAM2", "CAM2-SESSION", Source.LIVE, partialCapture, List.of(
                new SeatUpdate("e404-pos-01", SeatState.AVAILABLE, true),
                new SeatUpdate("e404-pos-02", SeatState.OCCUPIED, true),
                new SeatUpdate("e404-pos-03", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("e404-pos-04", SeatState.UNKNOWN, false)),
                partialCapture, "LIVE", 1, Map.of(
                        "e404-pos-01", "FREE", "e404-pos-02", "OCCUPIED",
                        "e404-pos-03", "RESERVED_BY_ITEM", "e404-pos-04", "UNCONFIRMED"));

        Instant newerSimulatedCapture = NOW.minusSeconds(20);
        applyScenario(4, "CAM1", "CAM1-SESSION", Source.SIMULATED, newerSimulatedCapture, List.of(
                new SeatUpdate("e404-pos-01", SeatState.OCCUPIED, true),
                new SeatUpdate("e404-pos-02", SeatState.AVAILABLE, true),
                new SeatUpdate("e404-pos-03", SeatState.AVAILABLE, true),
                new SeatUpdate("e404-pos-04", SeatState.AVAILABLE, true)),
                newerSimulatedCapture, "SIMULATED", 3, Map.of(
                        "e404-pos-01", "OCCUPIED", "e404-pos-02", "FREE",
                        "e404-pos-03", "FREE", "e404-pos-04", "FREE"));

        assertThat(scenarioCount).isEqualTo(5);
        assertThat(sourceMatches).isEqualTo(scenarioCount);
        assertThat(timeMatches).isEqualTo(scenarioCount);
        assertThat(availableCountMatches).isEqualTo(scenarioCount);
        assertThat(stateMatches).isEqualTo(scenarioCount);
    }

    private void applyScenario(long aggregateVersion, String cameraId, String sessionId, Source source,
                               Instant capture, List<SeatUpdate> updates, Instant expectedLatest,
                               String expectedSource, int expectedAvailable, Map<String, String> expectedStates)
            throws Exception {
        SeatFrame frame = new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":" + cameraId,
                aggregateVersion, capture.plusSeconds(2), TRACE, ROOM, 1, cameraId, sessionId, capture,
                capture.plusSeconds(1), source, "v1", updates);
        assertThat(sync.handle(frame)).isEqualTo(Outcome.APPLIED);
        verifyDetail("aggregate-" + aggregateVersion, expectedLatest, expectedSource,
                expectedAvailable, expectedStates);
    }

    private void verifyDetail(String scenario, Instant expectedLatest, String expectedSource,
                              int expectedAvailable, Map<String, String> expectedStates) throws Exception {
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
        assertThat(mapping).isNotNull().hasSize(4);
        String raw = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        JsonNode body = JSON.readTree(raw);
        assertThat(body.path("code").intValue()).isZero();
        JsonNode data = body.path("data");
        assertThat(fieldNames(data)).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot",
                "source", "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(data.path("layoutVersion").longValue()).isEqualTo(1);
        assertThat(data.path("noticeSlot").asText()).isEqualTo("3-4");
        assertThat(data.path("invalid").isNull()).isTrue();
        Instant actualLatest = data.path("latestCaptureTime").isNull() ? null
                : instant(data.path("latestCaptureTime").asText());
        String actualSource = data.path("source").isNull() ? null : data.path("source").asText();
        int actualAvailable = 0;
        var actualStates = new HashMap<String, String>();
        for (JsonNode seat : data.path("seats")) {
            assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
            String posId = mapping.get(seat.path("seatKey").asText());
            assertThat(posId).isNotNull();
            String state = seat.path("displayState").asText();
            actualStates.put(posId, state);
            if ("FREE".equals(state)) {
                actualAvailable++;
            }
        }
        assertThat(actualStates.keySet()).containsExactlyInAnyOrderElementsOf(expectedStates.keySet());
        for (String posId : expectedStates.keySet()) {
            assertThat(raw).doesNotContain(posId);
        }
        scenarioCount++;
        if (expectedSource == null ? actualSource == null : expectedSource.equals(actualSource)) {
            sourceMatches++;
        } else {
            throw new AssertionError(scenario + " source expected " + expectedSource + " but was " + actualSource);
        }
        if (expectedLatest == null ? actualLatest == null : expectedLatest.equals(actualLatest)) {
            timeMatches++;
        } else {
            throw new AssertionError(scenario + " latest expected " + expectedLatest + " but was " + actualLatest);
        }
        if (expectedAvailable == actualAvailable) {
            availableCountMatches++;
        } else {
            throw new AssertionError(scenario + " available expected " + expectedAvailable + " but was "
                    + actualAvailable);
        }
        if (expectedStates.equals(actualStates)) {
            stateMatches++;
        } else {
            throw new AssertionError(scenario + " states expected " + expectedStates + " but was " + actualStates);
        }
    }

    private static Set<String> fieldNames(JsonNode node) {
        var names = new HashSet<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static Instant instant(String value) {
        return OffsetDateTime.parse(value).toInstant();
    }
}
