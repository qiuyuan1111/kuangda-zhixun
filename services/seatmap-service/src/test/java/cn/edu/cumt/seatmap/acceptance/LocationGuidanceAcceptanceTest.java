package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.application.PageSnapshot;
import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.infrastructure.JdbcLayoutProjection;
import cn.edu.cumt.seatmap.infrastructure.JdbcProjectionEventStore;
import cn.edu.cumt.seatmap.infrastructure.ResourceCatalog;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** D-07-T3 / TC-D-011 本地验收：地点指引与 A 台账逐项一致，缺项为 null，闭室强制退出不泄露地点。 */
class LocationGuidanceAcceptanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ROOM = "B2-A302";
    private static final String OTHER_ROOM = "B1-A101";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S3";
    private static final String PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final UUID TRACE = UUID.fromString("92256538-b4d3-4b36-a5af-770db548e126");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 2, 1, 2,
            Instant.parse("2026-12-15T00:00:00Z"), List.of(
            new Position("internal-a", 1, 1, new BigDecimal("0.123456"), BigDecimal.ZERO),
            new Position("internal-b", 1, 2, new BigDecimal("2.25"), BigDecimal.ZERO)));
    private static final String LAYOUT_JSON = """
            {"roomId":"B2-A302","layoutVersion":1,"capacity":2,"gridRows":1,"gridCols":2,
             "publishedAt":"2026-12-15T08:00:00+08:00","seats":[
             {"posId":"internal-a","row":1,"col":1,"x":0.123456,"y":0},
             {"posId":"internal-b","row":1,"col":2,"x":2.25,"y":0}]}
            """;

    private record AuditCall(UUID traceId, Caller caller, String roomId, SeatMapQuery.Denial denial, Instant at) {
    }

    private final String credential = UUID.randomUUID().toString();
    private final List<AuditCall> audits = new ArrayList<>();
    private final List<String> ledgerRequests = new ArrayList<>();
    private HttpServer upstream;
    private ResourceCatalog catalog;
    private InMemoryPages pages;
    private MockMvc mvc;
    private volatile boolean temporarilyClosed;
    private volatile boolean paged;
    private volatile int ledgerVariant;
    private volatile int ledgerStatus = 200;
    private volatile String eligibilityState = "AVAILABLE";
    private volatile String eligibilityReason;
    private volatile String lastAuthorization;
    private volatile int eligibilityCalls;
    private volatile int ledgerCalls;
    private volatile int layoutCalls;

    @BeforeEach
    void setUp() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/v1/resource/rooms", this::respond);
        upstream.start();
        var resource = new ResourceEligibilityClient(
                URI.create("http://127.0.0.1:" + upstream.getAddress().getPort()),
                Duration.ofSeconds(2), () -> credential);
        catalog = new ResourceCatalog(resource, Duration.ofSeconds(2));

        var db = new DriverManagerDataSource("jdbc:h2:mem:location_" + UUID.randomUUID().toString()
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
        var reader = new DetailSnapshotReader(catalog, projection, pages, CLOCK);
        var query = new SeatMapQuery(resource, reader,
                (traceId, caller, roomId, denial, at) -> audits.add(
                        new AuditCall(traceId, caller, roomId, denial, at)),
                CLOCK);
        var sync = new ProjectionSyncService((roomId, version, traceId) -> LAYOUT, store, roomId -> {
        });
        assertThat(sync.handle(new LayoutChanged(UUID.randomUUID(), "layout.changed", 1, "A", ROOM, 1,
                NOW, TRACE, ROOM, 1))).isEqualTo(Outcome.APPLIED);
        mvc = MockMvcBuilders.standaloneSetup(new DetailController((principal, roomId) -> STUDENT, query))
                .setControllerAdvice(new DetailErrorAdvice()).build();
    }

    @AfterEach
    void stop() {
        if (upstream != null) {
            upstream.stop(0);
        }
    }

    @Test
    void tcD011OpenRoomLocationMatchesLedgerExactly() throws Exception {
        var response = request();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("X-Trace-Id")).isEqualTo(TRACE.toString());
        assertThat(response.getHeader("X-Page-Id")).isNotBlank();
        assertThat(lastAuthorization).isEqualTo("Bearer " + credential);
        assertThat(eligibilityCalls).isOne();
        assertThat(ledgerCalls).isOne();
        assertThat(layoutCalls).isOne();
        assertThat(ledgerRequests).singleElement().satisfies(query -> {
            assertThat(query).contains("date=" + DATE, "slot=" + SLOT, "page=1", "pageSize=100");
        });

        var data = detail(response);
        var room = data.path("room");
        assertThat(fieldNames(room)).containsExactlyInAnyOrder("building", "floor", "roomNo");
        assertThat(room.path("building").textValue()).isEqualTo("博学楼2号楼");
        assertThat(room.path("floor").intValue()).isEqualTo(3);
        assertThat(room.path("floor").isIntegralNumber()).isTrue();
        assertThat(room.path("roomNo").textValue()).isEqualTo("A302");
        assertThat(response.getContentAsString()).doesNotContain("internal-", "posId", "cameraId", "sessionId");
        assertThat(data.path("seats")).hasSize(2);
        assertThat(audits).isEmpty();
        assertThat(pages.saved).hasSize(1);
    }

    @Test
    void tcD011LocationFollowsLedgerAcrossPages() throws Exception {
        paged = true;
        var response = request();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(ledgerRequests).hasSize(2);
        assertThat(ledgerRequests.get(0)).contains("page=1");
        assertThat(ledgerRequests.get(1)).contains("page=2");
        var room = detail(response).path("room");
        assertThat(room.path("building").textValue()).isEqualTo("博学楼2号楼");
        assertThat(room.path("floor").intValue()).isEqualTo(3);
        assertThat(room.path("roomNo").textValue()).isEqualTo("A302");
        assertThat(ledgerCalls).isEqualTo(2);
    }

    @Test
    void tcD011MissingOrMalformedLocationBecomesNull() throws Exception {
        ledgerVariant = 1;
        var missing = request();
        assertThat(missing.getStatus()).isEqualTo(200);
        var missingRoom = detail(missing).path("room");
        assertThat(fieldNames(missingRoom)).containsExactlyInAnyOrder("building", "floor", "roomNo");
        assertThat(missingRoom.path("building").isNull()).isTrue();
        assertThat(missingRoom.path("floor").isNull()).isTrue();
        assertThat(missingRoom.path("roomNo").isNull()).isTrue();

        ledgerVariant = 2;
        catalog.invalidate(ROOM);
        var malformed = request();
        assertThat(malformed.getStatus()).isEqualTo(200);
        var malformedRoom = detail(malformed).path("room");
        assertThat(malformedRoom.path("building").isNull()).isTrue();
        assertThat(malformedRoom.path("floor").isNull()).isTrue();
        assertThat(malformedRoom.path("roomNo").isNull()).isTrue();

        ledgerVariant = 3;
        catalog.invalidate(ROOM);
        var partial = request();
        assertThat(partial.getStatus()).isEqualTo(200);
        var partialRoom = detail(partial).path("room");
        assertThat(partialRoom.path("building").textValue()).isEqualTo("博学楼2号楼");
        assertThat(partialRoom.path("floor").isNull()).isTrue();
        assertThat(partialRoom.path("roomNo").textValue()).isEqualTo("A302");
        assertThat(partial.getHeader("X-Page-Id")).isNotBlank();
    }

    @Test
    void tcD011LedgerFailureShowsMissingWithoutBlockingAuthorizedDetail() throws Exception {
        ledgerStatus = 503;
        var response = request();
        assertThat(response.getStatus()).isEqualTo(200);
        var data = detail(response);
        var room = data.path("room");
        assertThat(fieldNames(room)).containsExactlyInAnyOrder("building", "floor", "roomNo");
        assertThat(room.path("building").isNull()).isTrue();
        assertThat(room.path("floor").isNull()).isTrue();
        assertThat(room.path("roomNo").isNull()).isTrue();
        assertThat(data.path("seats")).hasSize(2);
        assertThat(response.getHeader("X-Page-Id")).isNotBlank();
        assertThat(response.getContentAsString()).doesNotContain("资源查询失败", credential);
        assertThat(ledgerCalls).isOne();
        assertThat(layoutCalls).isOne();
    }

    @Test
    void tcD011TemporarilyClosedRoomDuringBrowseForcesExitWithoutLocationLeak() throws Exception {
        var open = request();
        assertThat(open.getStatus()).isEqualTo(200);
        assertThat(detail(open).at("/room/roomNo").textValue()).isEqualTo("A302");
        assertThat(layoutCalls).isOne();

        temporarilyClosed = true;
        catalog.invalidate(ROOM);
        var closed = request();
        assertThat(closed.getStatus()).isEqualTo(403);
        assertThat(closed.containsHeader("X-Page-Id")).isFalse();
        assertThat(closed.getHeader("X-Trace-Id")).isEqualTo(TRACE.toString());
        assertThat(closed.getContentAsString()).doesNotContain("博学楼", "A302", "B2-A302");
        var body = JSON.readTree(closed.getContentAsByteArray());
        assertThat(fieldNames(body)).containsExactlyInAnyOrder("code", "message", "traceId", "data");
        assertThat(body.path("code").intValue()).isEqualTo(40302);
        assertThat(body.path("traceId").textValue()).isEqualTo(TRACE.toString());
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(layoutCalls).isOne();
        assertThat(pages.saved).hasSize(1);
        assertThat(audits).singleElement().satisfies(audit -> {
            assertThat(audit.roomId()).isEqualTo(ROOM);
            assertThat(audit.denial()).isEqualTo(SeatMapQuery.Denial.ROOM_UNAVAILABLE);
            assertThat(audit.traceId()).isEqualTo(TRACE);
            assertThat(audit.at()).isEqualTo(NOW);
        });
    }

    @Test
    void tcD011IneligibleRoomDeniesBeforeLedgerAndLocationLeak() throws Exception {
        eligibilityState = "UNAVAILABLE";
        eligibilityReason = "CLOSED";
        var response = request();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.containsHeader("X-Page-Id")).isFalse();
        assertThat(response.getContentAsString()).doesNotContain("博学楼", "A302", "B2-A302");
        var body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").intValue()).isEqualTo(40302);
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(eligibilityCalls).isOne();
        assertThat(ledgerCalls).isZero();
        assertThat(layoutCalls).isZero();
        assertThat(pages.saved).isEmpty();
        assertThat(audits).singleElement().satisfies(audit ->
                assertThat(audit.denial()).isEqualTo(SeatMapQuery.Denial.ROOM_UNAVAILABLE));
    }

    private MockHttpServletResponse request() throws Exception {
        return mvc.perform(get(PATH, ROOM).principal(() -> "student")
                .param("date", DATE).param("slot", SLOT)
                .header("X-Trace-Id", TRACE.toString())).andReturn().getResponse();
    }

    private static JsonNode detail(MockHttpServletResponse response) throws IOException {
        var body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").intValue()).isZero();
        assertThat(body.path("message").textValue()).isNotBlank();
        assertThat(body.path("traceId").textValue()).isEqualTo(TRACE.toString());
        return body.path("data");
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            if (!("Bearer " + credential).equals(lastAuthorization)) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            String trace = exchange.getRequestHeaders().getFirst("X-Trace-Id");
            if (trace == null || trace.isBlank()) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/eligibility")) {
                eligibilityCalls++;
                sendSuccess(exchange, trace, eligibility());
            } else if (path.endsWith("/layout")) {
                layoutCalls++;
                sendSuccess(exchange, trace, JSON.readTree(LAYOUT_JSON));
            } else {
                ledgerCalls++;
                ledgerRequests.add(exchange.getRequestURI().getRawQuery());
                if (ledgerStatus != 200) {
                    sendError(exchange, trace, ledgerStatus);
                } else {
                    sendSuccess(exchange, trace, ledger(exchange.getRequestURI()));
                }
            }
        }
    }

    private JsonNode eligibility() {
        ObjectNode data = JSON.createObjectNode();
        data.put("roomId", ROOM).put("date", DATE).put("slot", SLOT).put("periodPair", "3-4")
                .put("eligibility", eligibilityState).putNull("reason")
                .put("noticeVersion", "N1").put("ruleVersion", "R1")
                .put("validFrom", "2026-12-16T10:10:00+08:00")
                .put("validTo", "2026-12-16T12:00:00+08:00");
        if (eligibilityReason != null) {
            data.put("reason", eligibilityReason);
        }
        return data;
    }

    private JsonNode ledger(URI uri) {
        Map<String, String> query = query(uri.getRawQuery());
        int page = Integer.parseInt(query.getOrDefault("page", "1"));
        int pageSize = paged ? 1 : 100;
        int total = paged ? 2 : 1;
        ObjectNode data = JSON.createObjectNode();
        var items = data.putArray("items");
        if (paged) {
            if (page == 1) {
                items.add(ledgerItem(OTHER_ROOM, "B1", "博学楼1号楼", 1, "A101", false));
            } else if (page == 2) {
                items.add(ledgerItem(ROOM, "B2", "博学楼2号楼", 3, "A302", true));
            }
        } else {
            items.add(ledgerItem(ROOM, "B2", "博学楼2号楼", 3, "A302", true));
        }
        data.putArray("unavailableScopes");
        data.put("snapshotVersion", "SNAP-20261216-1").put("page", page)
                .put("pageSize", pageSize).put("total", total);
        return data;
    }

    private ObjectNode ledgerItem(String roomId, String buildingId, String buildingName, int floor,
                                  String roomNo, boolean selected) {
        ObjectNode item = JSON.createObjectNode();
        item.put("roomId", roomId).put("buildingId", buildingId);
        if (selected && ledgerVariant == 1) {
            item.putNull("buildingName").putNull("floor").putNull("roomNo");
        } else if (selected && ledgerVariant == 2) {
            item.put("buildingName", 123).put("floor", "3").put("roomNo", 456);
        } else if (selected && ledgerVariant == 3) {
            item.put("buildingName", buildingName).put("floor", -1).put("roomNo", roomNo);
        } else {
            item.put("buildingName", buildingName).put("floor", floor).put("roomNo", roomNo);
        }
        item.put("venueCategory", "公用多媒体").put("eligibility", "AVAILABLE").putNull("reason")
                .put("temporarilyClosed", selected && temporarilyClosed)
                .put("noticeVersion", "N1").put("ruleVersion", "R1")
                .put("validFrom", "2026-12-16T10:10:00+08:00")
                .put("validTo", "2026-12-16T12:00:00+08:00");
        return item;
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> values = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return values;
        }
        for (String pair : raw.split("&")) {
            int separator = pair.indexOf('=');
            if (separator < 0) {
                values.put(URLDecoder.decode(pair, StandardCharsets.UTF_8), "");
            } else {
                values.put(URLDecoder.decode(pair.substring(0, separator), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(separator + 1), StandardCharsets.UTF_8));
            }
        }
        return values;
    }

    private static void sendSuccess(HttpExchange exchange, String trace, JsonNode data) throws IOException {
        ObjectNode body = JSON.createObjectNode();
        body.put("code", 0).put("message", "ok").put("traceId", trace);
        body.set("data", data);
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.getResponseHeaders().add("X-Trace-Id", trace);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void sendError(HttpExchange exchange, String trace, int status) throws IOException {
        ObjectNode body = JSON.createObjectNode();
        body.put("code", status * 100 + 1).put("message", "资源查询失败").put("traceId", trace);
        body.putNull("data");
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static final class InMemoryPages implements DetailSnapshotReader.Pages {
        record Saved(Caller caller, RoomEligibility slot, long version, Map<String, String> positions, PageSnapshot snapshot,
                     Duration remaining) {
        }

        final Map<String, Saved> saved = new HashMap<>();

        @Override
        public boolean save(String pageId, Caller caller, RoomEligibility slot,
                            long version, Map<String, String> positions, PageSnapshot snapshot, Duration remaining) {
            saved.put(pageId, new Saved(caller, slot, version, Map.copyOf(positions), snapshot, remaining));
            return true;
        }
    }
}
