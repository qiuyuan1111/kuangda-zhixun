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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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

/** D-NFR-06-T1 验收：模拟模块 B 推送暂停、断流、识别失败与超龄失效/恢复信号。 */
class InvalidSignalAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-C201";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S2";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "3-4", "AVAILABLE", null, "NTC-20261216-3", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final List<String> POSITIONS = List.of(
            "c-pos-1", "c-pos-2", "c-pos-3", "c-pos-4");
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 4, 2, 2,
            NOW.minusSeconds(3600), List.of(
            new Position("c-pos-1", 1, 1, new BigDecimal("0.500000"), new BigDecimal("0.000000")),
            new Position("c-pos-2", 1, 2, new BigDecimal("1.500000"), new BigDecimal("0.000000")),
            new Position("c-pos-3", 2, 1, new BigDecimal("0.500000"), new BigDecimal("1.000000")),
            new Position("c-pos-4", 2, 2, new BigDecimal("1.500000"), new BigDecimal("1.000000"))));
    private static final ObjectMapper JSON = new ObjectMapper();

    private ProjectionSyncService sync;
    private MockMvc mvc;
    private final Map<String, Map<String, String>> pages = new HashMap<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:invalid_" + UUID.randomUUID().toString()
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
                new DetailPage.Room("博学楼2号楼", 2, "C201"), false, Optional.of(LAYOUT)), projection,
                (pageId, caller, slot, version, positions, snapshot, remaining) -> {
                    pages.put(pageId, Map.copyOf(positions));
                    return true;
                }, clock);
        var query = new SeatMapQuery((requested, traceId) -> Optional.of(ELIGIBLE), reader,
                (traceId, caller, roomId, denial, at) -> { }, clock);
        mvc = MockMvcBuilders.standaloneSetup(new DetailController((principal, roomId) -> STUDENT, query))
                .setControllerAdvice(new DetailErrorAdvice()).build();
    }

    @ParameterizedTest
    @EnumSource(InvalidType.class)
    void tcD006T1EveryInvalidSignalTypeShowsPromptAndRemovesAvailability(InvalidType type) throws Exception {
        Instant capture = NOW.minusSeconds(40);
        assertThat(sync.handle(frame(1, capture, states()))).isEqualTo(Outcome.APPLIED);
        ResponseView visible = detail();
        assertThat(visible.data().path("invalid").isNull()).isTrue();
        assertStates(visible, Map.of(
                "c-pos-1", "FREE", "c-pos-2", "OCCUPIED",
                "c-pos-3", "RESERVED_BY_ITEM", "c-pos-4", "UNCONFIRMED"));

        Instant signalAt = NOW.minusSeconds(20);
        MonitorInvalid signal = invalid(2, type, "CAM1", signalAt, capture, signalAt, null);
        assertThat(sync.handle(signal)).isEqualTo(Outcome.APPLIED);

        ResponseView degraded = detail();
        JsonNode invalid = degraded.data().path("invalid");
        assertThat(fieldNames(invalid)).containsExactlyInAnyOrder("type", "since");
        assertThat(invalid.path("type").asText()).isEqualTo(type.name());
        assertThat(instant(invalid.path("since"))).isEqualTo(signalAt);
        assertThat(availableSeatCount(degraded)).isZero();
        assertStates(degraded, Map.of(
                "c-pos-1", "UNCONFIRMED", "c-pos-2", "UNCONFIRMED",
                "c-pos-3", "UNCONFIRMED", "c-pos-4", "UNCONFIRMED"));
    }

    @Test
    void tcD006T1UnmappedCameraSignalConservativelyDegradesWholeRoom() throws Exception {
        Instant capture = NOW.minusSeconds(40);
        assertThat(sync.handle(frame(1, capture, states()))).isEqualTo(Outcome.APPLIED);
        Instant signalAt = NOW.minusSeconds(20);
        MonitorInvalid signal = invalid(2, InvalidType.STREAM_LOST, "CAM-404", signalAt, capture,
                signalAt, null);
        assertThat(sync.handle(signal)).isEqualTo(Outcome.DEGRADED);

        ResponseView degraded = detail();
        assertThat(degraded.data().path("invalid").path("type").asText()).isEqualTo("STREAM_LOST");
        assertThat(instant(degraded.data().path("invalid").path("since"))).isEqualTo(signalAt);
        assertThat(availableSeatCount(degraded)).isZero();
        assertStates(degraded, Map.of(
                "c-pos-1", "UNCONFIRMED", "c-pos-2", "UNCONFIRMED",
                "c-pos-3", "UNCONFIRMED", "c-pos-4", "UNCONFIRMED"));
    }

    @Test
    void tcD006T1RecoverySignalNeedsNewValidFrameBeforeAvailabilityReturns() throws Exception {
        Instant capture = NOW.minusSeconds(40);
        assertThat(sync.handle(frame(1, capture, states()))).isEqualTo(Outcome.APPLIED);
        Instant signalAt = NOW.minusSeconds(20);
        assertThat(sync.handle(invalid(2, InvalidType.PAUSED, "CAM1", signalAt, capture, signalAt, null)))
                .isEqualTo(Outcome.APPLIED);
        assertThat(detail().data().path("invalid").path("type").asText()).isEqualTo("PAUSED");

        Instant recoveredAt = NOW.minusSeconds(10);
        assertThat(sync.handle(invalid(3, InvalidType.PAUSED, "CAM1", recoveredAt, capture, signalAt,
                recoveredAt))).isEqualTo(Outcome.APPLIED);
        ResponseView recoveredWithoutFrame = detail();
        assertThat(recoveredWithoutFrame.data().path("invalid").isNull()).isTrue();
        assertThat(availableSeatCount(recoveredWithoutFrame)).isZero();
        assertStates(recoveredWithoutFrame, Map.of(
                "c-pos-1", "UNCONFIRMED", "c-pos-2", "UNCONFIRMED",
                "c-pos-3", "UNCONFIRMED", "c-pos-4", "UNCONFIRMED"));

        Instant newCapture = NOW.minusSeconds(5);
        assertThat(sync.handle(frame(2, newCapture, List.of(
                new SeatUpdate("c-pos-1", SeatState.AVAILABLE, true),
                new SeatUpdate("c-pos-2", SeatState.OCCUPIED, true),
                new SeatUpdate("c-pos-3", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("c-pos-4", SeatState.UNKNOWN, false))))).isEqualTo(Outcome.APPLIED);
        ResponseView restored = detail();
        assertThat(restored.data().path("invalid").isNull()).isTrue();
        assertThat(instant(restored.data().path("latestCaptureTime"))).isEqualTo(newCapture);
        assertThat(restored.data().path("source").asText()).isEqualTo("SIMULATED");
        assertStates(restored, Map.of(
                "c-pos-1", "FREE", "c-pos-2", "OCCUPIED",
                "c-pos-3", "RESERVED_BY_ITEM", "c-pos-4", "UNCONFIRMED"));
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
        assertThat(data.path("layoutVersion").longValue()).isEqualTo(1);
        var byPosition = new HashMap<String, JsonNode>();
        for (JsonNode seat : data.path("seats")) {
            String position = mapping.get(seat.path("seatKey").asText());
            assertThat(position).isNotNull();
            assertThat(byPosition.put(position, seat)).isNull();
            assertThat(fieldNames(seat)).containsExactlyInAnyOrder("seatKey", "x", "y", "displayState");
            assertThat(seat.path("displayState").asText())
                    .isIn("FREE", "OCCUPIED", "RESERVED_BY_ITEM", "UNCONFIRMED");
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

    private static List<SeatUpdate> states() {
        return List.of(
                new SeatUpdate("c-pos-1", SeatState.AVAILABLE, true),
                new SeatUpdate("c-pos-2", SeatState.OCCUPIED, true),
                new SeatUpdate("c-pos-3", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("c-pos-4", SeatState.UNKNOWN, false));
    }

    private static SeatFrame frame(long aggregateVersion, Instant capture, List<SeatUpdate> seats) {
        return new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1",
                aggregateVersion, capture.plusSeconds(2), TRACE, ROOM, 1, "CAM1", "S1", capture,
                capture.plusSeconds(1), Source.SIMULATED, "v1", seats);
    }

    private static MonitorInvalid invalid(long aggregateVersion, InvalidType type, String cameraId,
                                          Instant occurredAt, Instant lastValidCaptureTime,
                                          Instant signalOccurredAt, Instant recoveredAt) {
        return new MonitorInvalid(UUID.randomUUID(), "monitor.invalid", 1, "B", ROOM + ":" + cameraId,
                aggregateVersion, occurredAt.plusSeconds(1), TRACE, ROOM, cameraId, type,
                lastValidCaptureTime, signalOccurredAt, recoveredAt);
    }

    private record ResponseView(JsonNode data, Map<String, JsonNode> seatsByPos) {
    }
}
