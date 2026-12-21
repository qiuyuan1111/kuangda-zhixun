package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.infrastructure.JdbcLayoutProjection;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** D-NFR-08-T2 验收：越权请求 100% 被拒绝且不泄露页面/布局信息。 */
class UnauthorizedAccessAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-E403";
    private static final String ROOM_EMPTY = "B2-NOFREE";
    private static final String ROOM_CLOSED = "B2-MAINT";
    private static final String ROOM_EXPIRED = "B2-EXPIRED";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S1";
    private static final String OTHER_SLOT = "S2";
    private static final UUID TRACE = java.util.UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final Caller STUDENT_NO_AUTH = new Caller("STUDENT", "student-ref", "session-b", false);
    private static final Caller TEACHER = new Caller("TEACHER", "teacher-ref", "session-t", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "1-2", "AVAILABLE", null, "NTC-20261216-E", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final RoomEligibility CLOSED = new RoomEligibility(ROOM_CLOSED, LocalDate.parse(DATE), SLOT,
            "1-2", "CLOSED", "ROOM_CLOSED", "NTC-20261216-E", "RULE-1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final RoomEligibility EXPIRED = new RoomEligibility(ROOM_EXPIRED, LocalDate.parse(DATE), SLOT,
            "1-2", "AVAILABLE", null, "NTC-20261216-E", "RULE-1",
            OffsetDateTime.parse("2026-12-16T08:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T09:00:00+08:00"));
    private static final List<Position> POSITIONS = List.of(
            new Position("e403-pos-01", 1, 1, new BigDecimal("0.500000"), new BigDecimal("0.000000")),
            new Position("e403-pos-02", 1, 2, new BigDecimal("1.500000"), new BigDecimal("0.000000")));
    private static final PublishedLayout LAYOUT = new PublishedLayout(ROOM, 1, 2, 1, 2,
            NOW.minusSeconds(3600), POSITIONS);
    private static final ObjectMapper JSON = new ObjectMapper();

    private MockMvc mvc;
    private final AtomicInteger catalogLookups = new AtomicInteger();
    private final Map<String, Map<String, String>> pages = new HashMap<>();
    private final List<AuditEntry> audits = new ArrayList<>();

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:denial_" + java.util.UUID.randomUUID().toString()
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
                    REFERENCES layout_position (room_id, layout_version, pos_id))
                """);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(db));
        var projection = new JdbcLayoutProjection(jdbc, transactions);
        projection.read(LAYOUT);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var reader = new DetailSnapshotReader((eligible, traceId) -> {
            catalogLookups.incrementAndGet();
            return new DetailSnapshotReader.Resources(
                    new DetailPage.Room("博学楼2号楼", 4, "E403"), false, Optional.of(LAYOUT));
        }, projection, (pageId, caller, slot, version, positions, snapshot, remaining) -> {
            pages.put(pageId, Map.copyOf(positions));
            return true;
        }, clock);
        var query = new SeatMapQuery((requested, traceId) -> switch (requested.roomId()) {
            case ROOM -> Optional.of(ELIGIBLE);
            case ROOM_CLOSED -> Optional.of(CLOSED);
            case ROOM_EXPIRED -> Optional.of(EXPIRED);
            default -> Optional.empty();
        }, reader, (traceId, caller, roomId, denial, at) ->
                audits.add(new AuditEntry(traceId, caller, roomId, denial, at)), clock);
        mvc = MockMvcBuilders.standaloneSetup(new DetailController((principal, roomId) -> {
            if (principal == null) {
                return null;
            }
            return switch (principal.getName()) {
                case "student" -> STUDENT;
                case "teacher" -> TEACHER;
                case "student-unassigned" -> STUDENT_NO_AUTH;
                default -> null;
            };
        }, query)).setControllerAdvice(new DetailErrorAdvice()).build();
    }

    @Test
    void tcD008T2EveryUnauthorizedRequestIsDeniedWithoutPageOrLayoutAccess() throws Exception {
        List<Scenario> scenarios = List.of(
                new Scenario("unauthenticated", null, ROOM, SLOT, 401, 40101, "未登录或令牌失效", true),
                new Scenario("non-student-role", "teacher", ROOM, SLOT, 403, 40301, "角色或对象越权", false),
                new Scenario("missing-object-authorization", "student-unassigned", ROOM, SLOT, 403, 40301,
                        "角色或对象越权", false),
                new Scenario("no-eligibility", "student", ROOM_EMPTY, SLOT, 403, 40302,
                        "教室当前不可用", false),
                new Scenario("eligibility-not-available", "student", ROOM_CLOSED, SLOT, 403, 40302,
                        "教室当前不可用", false),
                new Scenario("slot-mismatch", "student", ROOM, OTHER_SLOT, 403, 40302,
                        "教室当前不可用", false),
                new Scenario("eligibility-expired", "student", ROOM_EXPIRED, SLOT, 403, 40302,
                        "教室当前不可用", false));

        int denied = 0;
        for (Scenario scenario : scenarios) {
            MockHttpServletRequestBuilder request = get(DETAIL_PATH, scenario.room())
                    .param("date", DATE).param("slot", scenario.slot())
                    .header("X-Trace-Id", TRACE.toString());
            if (scenario.principal() != null) {
                request.principal(() -> scenario.principal());
            }
            if (scenario.spoofHeaders()) {
                request.header("X-User-Id", "admin")
                        .header("X-Role", "ADMIN")
                        .header("X-Operator-Ref", "admin-ref")
                        .header("X-Room-Allowed", "true");
            }
            MvcResult result = mvc.perform(request).andReturn();
            assertThat(result.getResponse().getStatus()).as(scenario.name()).isEqualTo(scenario.httpStatus());
            assertThat(result.getResponse().getHeader("X-Trace-Id")).isEqualTo(TRACE.toString());
            assertThat(result.getResponse().getHeader("X-Page-Id")).isNull();
            String raw = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
            JsonNode body = JSON.readTree(raw);
            assertThat(fieldNames(body)).containsExactlyInAnyOrder("code", "message", "traceId", "data");
            assertThat(body.path("code").intValue()).as(scenario.name()).isEqualTo(scenario.code());
            assertThat(body.path("message").asText()).isEqualTo(scenario.message());
            assertThat(body.path("traceId").asText()).isEqualTo(TRACE.toString());
            assertThat(body.path("data").isNull()).isTrue();
            assertThat(raw).doesNotContain("seatKey").doesNotContain("e403-pos-01").doesNotContain("e403-pos-02");
            if (result.getResponse().getStatus() == scenario.httpStatus()
                    && result.getResponse().getHeader("X-Page-Id") == null
                    && body.path("data").isNull()
                    && body.path("code").intValue() == scenario.code()) {
                denied++;
            }
        }
        assertThat(scenarios).hasSize(7);
        assertThat(denied).isEqualTo(scenarios.size());
        assertThat(denied * 100 / scenarios.size()).isEqualTo(100);
        assertThat(catalogLookups.get()).isZero();
        assertThat(pages).isEmpty();
        assertThat(audits).hasSize(scenarios.size());
        for (int index = 0; index < scenarios.size(); index++) {
            AuditEntry entry = audits.get(index);
            Scenario scenario = scenarios.get(index);
            assertThat(entry.traceId()).isEqualTo(TRACE);
            assertThat(entry.roomId()).isEqualTo(scenario.room());
            assertThat(entry.denial().code).isEqualTo(scenario.code());
            assertThat(entry.occurredAt()).isEqualTo(NOW);
            if (scenario.principal() == null) {
                assertThat(entry.caller()).isNull();
            } else {
                assertThat(entry.caller()).isNotNull();
            }
        }

        MvcResult authorized = mvc.perform(get(DETAIL_PATH, ROOM)
                        .param("date", DATE).param("slot", SLOT)
                        .header("X-Trace-Id", TRACE.toString())
                        .principal(() -> "student"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", TRACE.toString()))
                .andReturn();
        String pageId = authorized.getResponse().getHeader("X-Page-Id");
        assertThat(pageId).isNotNull().startsWith("pg_");
        JsonNode okBody = JSON.readTree(new String(authorized.getResponse().getContentAsByteArray(),
                StandardCharsets.UTF_8));
        assertThat(okBody.path("code").intValue()).isZero();
        assertThat(okBody.path("data").path("seats").size()).isEqualTo(2);
        assertThat(pages).containsOnlyKeys(pageId);
        assertThat(pages.get(pageId).values()).containsExactlyInAnyOrder("e403-pos-01", "e403-pos-02");
        assertThat(catalogLookups.get()).isEqualTo(1);
        assertThat(audits).hasSize(scenarios.size());
    }

    private static HashSet<String> fieldNames(JsonNode node) {
        var names = new HashSet<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private record Scenario(String name, String principal, String room, String slot,
                            int httpStatus, int code, String message, boolean spoofHeaders) {
    }

    private record AuditEntry(java.util.UUID traceId, Caller caller, String roomId, Denial denial, Instant occurredAt) {
    }
}
