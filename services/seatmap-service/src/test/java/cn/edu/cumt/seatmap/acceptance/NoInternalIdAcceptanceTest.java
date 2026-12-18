package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.application.PageSnapshot;
import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Recommendation;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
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
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

/** D-03-T3 / TC-D-003 本地验收：学生端响应与页面映射不含内部位置编号，临时键跨页隔离且一一对应。 */
class NoInternalIdAcceptanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ROOM = "B2-A203";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S3";
    private static final UUID TRACE = UUID.fromString("92256538-b4d3-4b36-a5af-770db548e126");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 3, 2, 2, NOW.minusSeconds(3600),
            List.of(new Position("internal-a", 1, 1, BigDecimal.ZERO, BigDecimal.ZERO),
                    new Position("internal-b", 1, 2, BigDecimal.ONE, BigDecimal.ZERO),
                    new Position("internal-c", 2, 1, BigDecimal.ZERO, BigDecimal.ONE)));
    private static final RoomEligibility ELIGIBLE = decision("AVAILABLE", null);
    private static final String PATH = "/api/v1/seatmap/rooms/{roomId}";

    private InMemoryPages pages;
    private final List<AuditCall> audits = new ArrayList<>();
    private SeatMapQuery query;
    private MockMvc mvc;
    private volatile RoomEligibility eligibility = ELIGIBLE;

    private record AuditCall(UUID traceId, Caller caller, String roomId, SeatMapQuery.Denial denial, Instant at) {
    }

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:no_id_" + UUID.randomUUID().toString()
                .replace("-", "") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE layout_projection (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  capacity INT NOT NULL, published_at TIMESTAMP(3) NOT NULL,
                  projected_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3), PRIMARY KEY (room_id, layout_version))
                """);
        jdbc.execute("""
                CREATE TABLE layout_position (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, row_no SMALLINT, col_no SMALLINT,
                  x DECIMAL(14,6) NOT NULL, y DECIMAL(14,6) NOT NULL,
                  PRIMARY KEY (room_id, layout_version, pos_id))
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
                  PRIMARY KEY (room_id, layout_version, pos_id))
                """);
        jdbc.execute("""
                CREATE TABLE inbox_event (event_id CHAR(36) NOT NULL PRIMARY KEY,
                  event_type VARCHAR(32) NOT NULL, schema_version INT NOT NULL,
                  object_hash VARBINARY(32) NOT NULL, business_version VARCHAR(64) NOT NULL,
                  occurred_at TIMESTAMP(3) NOT NULL, payload_hash VARBINARY(32) NOT NULL,
                  trace_id CHAR(36) NOT NULL, processed_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  UNIQUE (event_type, object_hash, business_version, occurred_at))
                """);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        var projection = new JdbcLayoutProjection(jdbc, tx);
        var store = new JdbcProjectionEventStore(jdbc, tx, projection);
        pages = new InMemoryPages();
        var reader = new DetailSnapshotReader((eligible, traceId) -> new DetailSnapshotReader.Resources(
                new DetailPage.Room("博学楼2号楼", 2, "A203"), false, Optional.of(LAYOUT)),
                projection, pages, CLOCK);
        query = new SeatMapQuery((slot, traceId) -> Optional.ofNullable(eligibility), reader,
                (traceId, caller, roomId, denial, at) -> audits.add(new AuditCall(traceId, caller, roomId, denial, at)),
                CLOCK);
        var sync = new ProjectionSyncService((roomId, version, traceId) -> LAYOUT, store, roomId -> {});
        assertThat(sync.handle(new LayoutChanged(UUID.randomUUID(), "layout.changed", 1, "A", ROOM, 1,
                NOW, TRACE, ROOM, 1))).isEqualTo(Outcome.APPLIED);
        mvc = MockMvcBuilders.standaloneSetup(new DetailController((principal, roomId) -> STUDENT, query))
                .setControllerAdvice(new DetailErrorAdvice()).build();
    }

    @Test
    void tcD003TwoPagesSameRoomIsolateKeysAndKeepServerBindingOneToOne() throws Exception {
        var first = mvc.perform(get(PATH, ROOM).principal(() -> "student")
                        .param("date", DATE).param("slot", SLOT).header("X-Trace-Id", TRACE.toString()))
                .andExpect(header().string("X-Trace-Id", TRACE.toString()))
                .andReturn().getResponse();
        var second = mvc.perform(get(PATH, ROOM).principal(() -> "student")
                        .param("date", DATE).param("slot", SLOT).header("X-Trace-Id", TRACE.toString()))
                .andExpect(header().string("X-Trace-Id", TRACE.toString()))
                .andReturn().getResponse();
        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(second.getStatus()).isEqualTo(200);
        String firstPage = first.getHeader("X-Page-Id");
        String secondPage = second.getHeader("X-Page-Id");
        assertThat(firstPage).isNotBlank().isNotEqualTo(secondPage);
        assertThat(first.getContentAsString()).doesNotContain("internal-", "posId", "cameraId", "sessionId");
        assertThat(second.getContentAsString()).doesNotContain("internal-", "posId", "cameraId", "sessionId");

        var firstSeats = seats(first, firstPage);
        var secondSeats = seats(second, secondPage);
        var firstPositions = pages.saved.get(firstPage).positions();
        var secondPositions = pages.saved.get(secondPage).positions();
        assertThat(firstPositions.values()).containsExactlyInAnyOrder("internal-a", "internal-b", "internal-c");
        assertThat(secondPositions.values()).containsExactlyInAnyOrder("internal-a", "internal-b", "internal-c");
        assertThat(firstSeats.keySet()).isEqualTo(firstPositions.keySet());
        assertThat(secondSeats.keySet()).isEqualTo(secondPositions.keySet());
        assertThat(firstSeats.keySet()).doesNotContainAnyElementsOf(secondSeats.keySet());
        assertThat(pages.saved.get(firstPage).version()).isEqualTo(1);
        assertThat(pages.saved.get(secondPage).version()).isEqualTo(1);
        for (var entry : firstSeats.entrySet()) {
            String posId = firstPositions.get(entry.getKey());
            assertThat(entry.getKey()).doesNotContain("internal-");
            assertThat(entry.getValue().path("x").decimalValue())
                    .isEqualByComparingTo(PositionFactory.x(posId));
            assertThat(entry.getValue().path("y").decimalValue())
                    .isEqualByComparingTo(PositionFactory.y(posId));
        }
        assertThat(firstSeats).hasSize(3);
        assertThat(secondSeats).hasSize(3);
        assertThat(firstSeats.values().stream().map(node -> node.path("seatKey").textValue()).toList())
                .doesNotHaveDuplicates();
        assertThat(secondSeats.values().stream().map(node -> node.path("seatKey").textValue()).toList())
                .doesNotHaveDuplicates();
    }

    @Test
    void tcD003RejectedDetailHasNoInternalIdsOrPageKey() throws Exception {
        eligibility = decision("UNAVAILABLE", "CLOSED");
        var result = mvc.perform(get(PATH, ROOM).principal(() -> "student")
                        .param("date", DATE).param("slot", SLOT).header("X-Trace-Id", TRACE.toString()))
                .andExpect(header().doesNotExist("X-Page-Id")).andReturn();
        var response = result.getResponse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).doesNotContain("internal-", "posId", "cameraId", "sessionId");
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(fieldNames(body)).containsExactlyInAnyOrder("code", "message", "traceId", "data");
        assertThat(body.path("code").intValue()).isEqualTo(40302);
        assertThat(body.path("message").isTextual()).isTrue();
        assertThat(body.path("message").textValue()).isNotBlank();
        assertThat(body.path("traceId").textValue()).isEqualTo(TRACE.toString());
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(pages.saved).isEmpty();
        assertThat(audits).hasSize(1);
        AuditCall audit = audits.get(0);
        assertThat(audit.traceId()).isEqualTo(TRACE);
        assertThat(audit.caller()).isEqualTo(STUDENT);
        assertThat(audit.roomId()).isEqualTo(ROOM);
        assertThat(audit.denial()).isEqualTo(SeatMapQuery.Denial.ROOM_UNAVAILABLE);
        assertThat(audit.denial().name()).matches("[A-Z][A-Z_]{0,47}");
        assertThat(audit.at()).isEqualTo(NOW);
    }

    private Map<String, JsonNode> seats(org.springframework.mock.web.MockHttpServletResponse response,
                                        String pageId) throws Exception {
        assertThat(response.getContentAsString()).doesNotContain("internal-");
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(fieldNames(body)).containsExactlyInAnyOrder("code", "message", "traceId", "data");
        assertThat(body.path("code").isInt()).isTrue();
        assertThat(body.path("code").intValue()).isZero();
        assertThat(body.path("message").isTextual()).isTrue();
        assertThat(body.path("message").textValue()).isNotBlank();
        assertThat(body.path("traceId").textValue()).isEqualTo(TRACE.toString());
        JsonNode data = body.path("data");
        assertThat(fieldNames(data)).containsExactlyInAnyOrder("room", "layoutVersion", "noticeSlot", "source",
                "latestCaptureTime", "invalid", "highlightFlag", "seats");
        assertThat(fieldNames(data.path("room"))).containsExactlyInAnyOrder("building", "floor", "roomNo");
        assertThat(data.path("layoutVersion").isIntegralNumber()).isTrue();
        assertThat(data.path("noticeSlot").isTextual()).isTrue();
        assertThat(data.path("highlightFlag").isBoolean()).isTrue();
        assertThat(data.path("seats").isArray()).isTrue();
        JsonNode seats = data.path("seats");
        Map<String, JsonNode> byKey = new HashMap<>();
        for (JsonNode seat : seats) {
            assertThat(fieldNames(seat)).contains("seatKey", "x", "y", "displayState")
                    .allMatch(name -> List.of("seatKey", "x", "y", "displayState", "restricted").contains(name));
            assertThat(seat.path("seatKey").isTextual()).isTrue();
            assertThat(seat.path("seatKey").textValue()).isNotBlank();
            assertThat(seat.path("x").isNumber()).isTrue();
            assertThat(seat.path("y").isNumber()).isTrue();
            assertThat(seat.path("displayState").isTextual()).isTrue();
            assertThat(seat.path("displayState").textValue())
                    .isIn("FREE", "OCCUPIED", "UNCONFIRMED", "RESERVED_BY_ITEM");
            if (seat.has("restricted")) {
                assertThat(seat.path("restricted").isBoolean()).isTrue();
            }
            byKey.put(seat.path("seatKey").textValue(), seat);
        }
        Map<String, String> mapping = pages.saved.get(pageId).positions();
        assertThat(byKey.keySet()).containsExactlyInAnyOrderElementsOf(mapping.keySet());
        assertThat(new HashSet<>(mapping.values())).hasSize(mapping.size());
        return byKey;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static RoomEligibility decision(String state, String reason) {
        return new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT, "3-4", state, reason, "N1", "R1",
                OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
                OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    }

    private static final class PositionFactory {
        private PositionFactory() {
        }

        static BigDecimal x(String posId) {
            return switch (posId) {
                case "internal-a" -> BigDecimal.ZERO;
                case "internal-b" -> BigDecimal.ONE;
                case "internal-c" -> BigDecimal.ZERO;
                default -> throw new AssertionError(posId);
            };
        }

        static BigDecimal y(String posId) {
            return switch (posId) {
                case "internal-a" -> BigDecimal.ZERO;
                case "internal-b" -> BigDecimal.ZERO;
                case "internal-c" -> BigDecimal.ONE;
                default -> throw new AssertionError(posId);
            };
        }
    }

    private static final class InMemoryPages implements DetailSnapshotReader.Pages {
        record Saved(Caller caller, RoomEligibility slot, long version, Map<String, String> positions, PageSnapshot snapshot,
                     Duration remaining) {
        }

        final Map<String, Saved> saved = new HashMap<>();

        @Override
        public boolean save(String pageId, Caller caller, RoomEligibility slot, long version,
                            Map<String, String> positions, PageSnapshot snapshot, Duration remaining) {
            saved.put(pageId, new Saved(caller, slot, version, Map.copyOf(positions), snapshot, remaining));
            return true;
        }
    }
}
