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
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** D-04-T3：过期警示、90 秒边界、失效恢复与同源观测时间验收（TC-D-005/TC-D-010）。 */
class ExpiryWarningAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-E406";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S1";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "1-2", "AVAILABLE", null, "NTC-20261216-E", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final List<Position> POSITIONS = grid("e406-pos", 1, 2);
    private static final Map<String, Position> POSITION_BY_ID = byId(POSITIONS);
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 2, 1, 2,
            NOW.minusSeconds(3600), POSITIONS);
    private static final ObjectMapper JSON = new ObjectMapper();

    private ProjectionSyncService sync;
    private MockMvc mvc;
    private final Map<String, Map<String, String>> pages = new HashMap<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:expiry_" + UUID.randomUUID().toString()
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
                new DetailPage.Room("博学楼2号楼", 4, "E406"), false, Optional.of(LAYOUT)),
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
    void tcD005AndTcD010ExpiryBoundaryInvalidPromptAndRecoveryNeedNewValidFrame() throws Exception {
        int checks = 0;
        Instant staleCapture = NOW.minusSeconds(91);
        assertThat(sync.handle(frame(1, staleCapture, SeatState.AVAILABLE, SeatState.AVAILABLE)))
                .isEqualTo(Outcome.APPLIED);
        ResponseView stale = detail("LIVE", staleCapture, "STALE", staleCapture.plusSeconds(90),
                Map.of("e406-pos-01", "UNCONFIRMED", "e406-pos-02", "UNCONFIRMED"));
        assertThat(stale.freeCount()).isZero();
        checks++;

        ResponseView staleAgain = detail("LIVE", staleCapture, "STALE", staleCapture.plusSeconds(90),
                Map.of("e406-pos-01", "UNCONFIRMED", "e406-pos-02", "UNCONFIRMED"));
        assertThat(staleAgain.freeCount()).isZero();
        checks++;

        Instant boundaryCapture = NOW.minusSeconds(90);
        assertThat(sync.handle(frame(2, boundaryCapture, SeatState.AVAILABLE, SeatState.AVAILABLE)))
                .isEqualTo(Outcome.APPLIED);
        ResponseView boundary = detail("LIVE", boundaryCapture, null, null,
                Map.of("e406-pos-01", "FREE", "e406-pos-02", "FREE"));
        assertThat(boundary.freeCount()).isEqualTo(2);
        checks++;

        Instant signalAt = NOW.minusSeconds(20);
        long started = System.nanoTime();
        assertThat(sync.handle(monitorInvalid(3, signalAt, InvalidType.STREAM_LOST, null)))
                .isEqualTo(Outcome.APPLIED);
        ResponseView invalid = detail("LIVE", boundaryCapture, "STREAM_LOST", signalAt,
                Map.of("e406-pos-01", "UNCONFIRMED", "e406-pos-02", "UNCONFIRMED"));
        long latencyMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertThat(latencyMillis).isLessThan(1_000L);
        assertThat(invalid.freeCount()).isZero();
        checks++;

        Instant recoveredAt = NOW.minusSeconds(10);
        assertThat(sync.handle(monitorInvalid(4, recoveredAt, InvalidType.STREAM_LOST, recoveredAt)))
                .isEqualTo(Outcome.APPLIED);
        ResponseView recovered = detail("LIVE", boundaryCapture, null, null,
                Map.of("e406-pos-01", "UNCONFIRMED", "e406-pos-02", "UNCONFIRMED"));
        assertThat(recovered.freeCount()).isZero();
        checks++;

        Instant freshCapture = NOW.minusSeconds(5);
        assertThat(sync.handle(frame(5, freshCapture, SeatState.AVAILABLE, SeatState.AVAILABLE)))
                .isEqualTo(Outcome.APPLIED);
        ResponseView fresh = detail("LIVE", freshCapture, null, null,
                Map.of("e406-pos-01", "FREE", "e406-pos-02", "FREE"));
        assertThat(fresh.freeCount()).isEqualTo(2);
        checks++;
        assertThat(checks).isEqualTo(6);
        assertThat(latencyMillis).isLessThan(1_000L);
    }

    private ResponseView detail(String expectedSource, Instant expectedLatest, String expectedInvalidType,
                                Instant expectedInvalidSince, Map<String, String> expectedStates) throws Exception {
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
        assertThat(mapping).isNotNull().hasSize(2);
        String raw = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        JsonNode body = JSON.readTree(raw);
        assertThat(body.path("code").intValue()).isZero();
        JsonNode data = body.path("data");
        Set<String> detailFields = fieldNames(data);
        assertThat(detailFields).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot", "source",
                "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(data.path("layoutVersion").longValue()).isEqualTo(1L);
        assertThat(data.path("noticeSlot").asText()).isEqualTo("1-2");
        String actualSource = data.path("source").isNull() ? null : data.path("source").asText();
        assertThat(actualSource).isEqualTo(expectedSource);
        Instant actualLatest = data.path("latestCaptureTime").isNull() ? null
                : instant(data.path("latestCaptureTime").asText());
        assertThat(actualLatest).isEqualTo(expectedLatest);
        assertThat(data.path("highlightFlag").booleanValue()).isFalse();
        if (expectedInvalidType == null) {
            assertThat(data.path("invalid").isNull()).isTrue();
        } else {
            assertThat(data.path("invalid").path("type").asText()).isEqualTo(expectedInvalidType);
            assertThat(instant(data.path("invalid").path("since").asText())).isEqualTo(expectedInvalidSince);
        }
        var states = new HashMap<String, String>();
        int free = 0;
        for (JsonNode seat : data.path("seats")) {
            assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
            String seatKey = seat.path("seatKey").asText();
            assertThat(seatKey).startsWith("k_");
            String posId = mapping.get(seatKey);
            assertThat(posId).isNotNull();
            Position position = POSITION_BY_ID.get(posId);
            assertThat(position).isNotNull();
            assertThat(seat.path("x").decimalValue()).isEqualByComparingTo(position.x());
            assertThat(seat.path("y").decimalValue()).isEqualByComparingTo(position.y());
            String state = seat.path("displayState").asText();
            states.put(posId, state);
            if ("FREE".equals(state)) {
                free++;
            }
        }
        assertThat(states).isEqualTo(expectedStates);
        for (String posId : POSITION_BY_ID.keySet()) {
            assertThat(raw).doesNotContain(posId);
        }
        return new ResponseView(states, free);
    }

    private static SeatFrame frame(long aggregateVersion, Instant capture, SeatState... pattern) {
        var updates = new ArrayList<SeatUpdate>();
        for (int index = 0; index < POSITIONS.size(); index++) {
            SeatState state = pattern[index % pattern.length];
            updates.add(new SeatUpdate(POSITIONS.get(index).posId(), state, state != SeatState.UNKNOWN));
        }
        return new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1",
                aggregateVersion, capture.plusSeconds(2), TRACE, ROOM, 1, "CAM1", "SESSION-CAM1",
                capture, capture.plusSeconds(1), Source.LIVE, "v1", updates);
    }

    private static MonitorInvalid monitorInvalid(long aggregateVersion, Instant signalAt, InvalidType type,
                                                 Instant recoveredAt) {
        return new MonitorInvalid(UUID.randomUUID(), "monitor.invalid", 1, "B", ROOM + ":CAM1",
                aggregateVersion, signalAt.plusSeconds(1), TRACE, ROOM, "CAM1", type, null, signalAt, recoveredAt);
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

    private record ResponseView(Map<String, String> states, int freeCount) {
    }
}
