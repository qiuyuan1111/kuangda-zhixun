package cn.edu.cumt.seatmap.agent;

import cn.edu.cumt.seatmap.api.AgentToolController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.AgentSeatTools;
import cn.edu.cumt.seatmap.application.AgentSeatTools.FailureReason;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import cn.edu.cumt.seatmap.infrastructure.SeatMapPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static cn.edu.cumt.seatmap.agent.AgentFixture.CLOCK;
import static cn.edu.cumt.seatmap.agent.AgentFixture.DATE;
import static cn.edu.cumt.seatmap.agent.AgentFixture.ROOT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentToolIntegrationTest {
    private static final String PATH = ROOT + "B2-B204/";
    private static final String WHEN = "?date=2026-12-27&slot=S3";
    private static final String TRACE = "X-Trace-Id";
    private static final String REASON = "X-Reason-Code";
    private static final String CURRENT = "X-Current-Layout-Version";
    private final String token = UUID.randomUUID().toString();
    private final AgentFixture db = new AgentFixture();
    private final ObjectMapper json = new ObjectMapper();
    private MockMvc api;

    @BeforeAll
    void start() {
        var service = new AgentSeatTools(db::eligibility, db, db.projection::readExisting, CLOCK);
        AgentToolController.IdentityResolver identities = (principal, roomId) -> {
            if (!(principal instanceof SeatMapPrincipal identity) || identity.operatorId() == null
                    || identity.operatorId().isBlank() || identity.role() == null || identity.role().isBlank()) {
                return null;
            }
            return new AgentSeatTools.Access(identity.role(), identity.roomAllowed(roomId));
        };
        api = MockMvcBuilders.standaloneSetup(new AgentToolController(identities, service))
                .setControllerAdvice(new DetailErrorAdvice()).addFilters(AgentFixture.auth(token)).build();
    }

    @AfterAll
    void stop() {
        db.close();
    }

    private MockHttpServletRequestBuilder call(String url) {
        return get(url).header("Authorization", "Bearer " + token);
    }

    private JsonNode success(String url) throws Exception {
        String trace = UUID.randomUUID().toString();
        var response = api.perform(call(url).header(TRACE, trace)).andExpect(status().isOk())
                .andExpect(header().string(TRACE, trace)).andExpect(header().doesNotExist("X-Page-Id"))
                .andExpect(header().doesNotExist(REASON)).andExpect(header().doesNotExist(CURRENT))
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.traceId").value(trace)).andReturn().getResponse();
        String body = response.getContentAsString();
        assertThat(body).doesNotContain("posId", "seatKey", "pageId", "ctx", "operatorId", "sessionId",
                "cameraId", "internal-", token);
        return json.readTree(body).get("data");
    }

    private void denied(MockHttpServletRequestBuilder request, int code, FailureReason reason,
                        Long currentLayoutVersion) throws Exception {
        var result = api.perform(request).andExpect(status().is(code / 100))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(header().doesNotExist("X-Page-Id")).andExpect(header().exists(TRACE))
                .andExpect(header().string(REASON, reason.name()));
        if (currentLayoutVersion != null) {
            result.andExpect(header().string(CURRENT, Long.toString(currentLayoutVersion)));
        } else {
            result.andExpect(header().doesNotExist(CURRENT));
        }
    }

    @Test
    void threeViewsAgreeAndExposeUnifiedContext() throws Exception {
        JsonNode summary = success(PATH + "availability" + WHEN);
        JsonNode map = success(PATH + "seat-map" + WHEN);
        JsonNode context = success(PATH + "context" + WHEN);
        assertThat(map.get("summary")).isEqualTo(summary);
        assertThat(summary.get("context")).isEqualTo(context);
        assertThat(context.has("seats")).isFalse();
        assertThat(context.has("counts")).isFalse();
        assertThat(context.path("roomId").asText()).isEqualTo("B2-B204");
        assertThat(context.path("date").asText()).isEqualTo("2026-12-27");
        assertThat(context.path("slot").asText()).isEqualTo("S3");
        assertThat(context.path("noticeSlot").asText()).isEqualTo("3-4");
        assertThat(context.path("noticeVersion").asText()).isEqualTo("notice-demo");
        assertThat(context.path("ruleVersion").asText()).isEqualTo("rule-demo");
        assertThat(context.path("buildingId").asText()).isEqualTo("B2");
        assertThat(context.path("buildingName").asText()).isEqualTo("博学楼2号楼");
        assertThat(context.path("floor").asInt()).isEqualTo(2);
        assertThat(context.path("roomNo").asText()).isEqualTo("B204");
        assertThat(context.path("layoutVersion").asInt()).isEqualTo(2);
        assertThat(context.path("source").asText()).isEqualTo("SIMULATED");
        assertThat(context.path("observedAt").asText()).isEqualTo("2026-12-27T02:09:45Z");
        assertThat(context.path("dataStatus").asText()).isEqualTo("PARTIAL");
        assertThat(context.path("reasonCode").asText()).isEqualTo("PARTIAL");
        assertThat(summary.path("totalSeats").asInt()).isEqualTo(6);
        assertThat(summary.at("/counts/FREE").asInt()).isEqualTo(3);
        assertThat(summary.at("/counts/OCCUPIED").asInt()).isOne();
        assertThat(summary.at("/counts/RESERVED_BY_ITEM").asInt()).isOne();
        assertThat(summary.at("/counts/UNCONFIRMED").asInt()).isOne();
        assertThat(summary.path("restrictedCount").asInt()).isOne();
        assertThat(summary.path("restrictionUnknownCount").asInt()).isOne();
        assertThat(summary.path("recommendableFree").asInt()).isOne();
        assertThat(summary.path("minFree").isNull()).isTrue();
        assertThat(summary.path("minFreeResult").asText()).isEqualTo("UNKNOWN");
        assertThat(map.path("gridRows").asInt()).isEqualTo(2);
        assertThat(map.path("gridCols").asInt()).isEqualTo(3);
        assertThat(map.path("sortOrder").asText()).isEqualTo("ROW_MAJOR");
        assertThat(map.get("seats").size()).isEqualTo(6);
        JsonNode seats = map.get("seats");
        assertThat(seats.get(0).path("row").asInt()).isOne();
        assertThat(seats.get(0).path("col").asInt()).isOne();
        assertThat(seats.get(0).path("displayState").asText()).isEqualTo("FREE");
        assertThat(seats.get(0).path("restricted").asBoolean()).isFalse();
        assertThat(seats.get(1).path("displayState").asText()).isEqualTo("FREE");
        assertThat(seats.get(1).path("restricted").asBoolean()).isTrue();
        assertThat(seats.get(2).path("displayState").asText()).isEqualTo("FREE");
        assertThat(seats.get(2).path("restricted").isNull()).isTrue();
        assertThat(seats.get(5).path("row").asInt()).isEqualTo(2);
        assertThat(seats.get(5).path("col").asInt()).isEqualTo(3);
        assertThat(seats.get(5).path("x").asInt()).isEqualTo(3);
        assertThat(seats.get(5).path("y").asInt()).isEqualTo(2);
        assertThat(seats.get(5).path("displayState").asText()).isEqualTo("UNCONFIRMED");
    }

    @Test
    void minFreeIsEchoedAndComparedWithRecommendableFreeOnly() throws Exception {
        var one = success(PATH + "availability" + WHEN + "&minFree=1");
        assertThat(one.get("minFree").asInt()).isEqualTo(1);
        assertThat(one.get("minFreeResult").asText()).isEqualTo("MET");
        assertThat(one.get("recommendableFree").asInt()).isEqualTo(1);
        var two = success(PATH + "availability" + WHEN + "&minFree=2");
        assertThat(two.get("minFree").asInt()).isEqualTo(2);
        assertThat(two.get("minFreeResult").asText()).isEqualTo("UNKNOWN");
        assertThat(two.get("recommendableFree").asInt()).isOne();
        var none = success(ROOT + "B2-A302/availability" + WHEN + "&minFree=1");
        assertThat(none.get("recommendableFree").asInt()).isZero();
        assertThat(none.get("minFree").asInt()).isEqualTo(1);
        assertThat(none.get("minFreeResult").asText()).isEqualTo("NOT_MET");
        assertThat(none.at("/counts/FREE").asInt()).isZero();
        assertThat(none.at("/counts/OCCUPIED").asInt()).isEqualTo(6);
        assertThat(none.path("restrictedCount").asInt()).isOne();
        var pending = success(ROOT + "B1-A301/availability" + WHEN + "&minFree=1");
        assertThat(pending.get("recommendableFree").isNull()).isTrue();
        assertThat(pending.get("minFree").asInt()).isEqualTo(1);
        assertThat(pending.get("minFreeResult").asText()).isEqualTo("UNKNOWN");
    }

    @ParameterizedTest
    @CsvSource({"B2-C201,STALE,MONITOR_EXPIRED", "B1-A301,PARTIAL,RESTRICTION_UNKNOWN",
            "B5-B105,MISSING,NO_OBSERVATION"})
    void missingFactsAreNeverFilledWithZero(String room, String dataStatus, String reasonCode) throws Exception {
        var data = success(ROOT + room + "/availability" + WHEN + "&minFree=1");
        assertThat(data.at("/context/dataStatus").asText()).isEqualTo(dataStatus);
        assertThat(data.at("/context/reasonCode").asText()).isEqualTo(reasonCode);
        assertThat(data.get("recommendableFree").isNull()).isTrue();
        assertThat(data.get("minFree").asInt()).isEqualTo(1);
        assertThat(data.get("minFreeResult").asText()).isEqualTo("UNKNOWN");
        if (room.equals("B5-B105")) {
            assertThat(data.at("/context/observedAt").isNull()).isTrue();
            assertThat(data.at("/context/source").isNull()).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"STUDENT", "RESOURCE_ADMIN", "MONITOR_ADMIN", "GOVERNANCE_ADMIN", "SERVICE_D", "SERVICE_E"})
    void forbiddenRolesNeverReadRoom(String role) throws Exception {
        int before = db.permits.get();
        var principal = new SeatMapPrincipal("actor", role, "session", Set.of("*"));
        for (String tool : Set.of("context", "availability", "seat-map")) {
            denied(get(PATH + tool + WHEN).principal(principal), 40301, FailureReason.FORBIDDEN, null);
        }
        assertThat(db.permits.get()).isEqualTo(before);
    }

    @Test
    void noTokenUntrustedRoleHeaderAndWrongRoom() throws Exception {
        int before = db.permits.get();
        denied(get(PATH + "context" + WHEN).header("X-Role", "SERVICE_C"), 40101,
                FailureReason.UNAUTHENTICATED, null);
        denied(get(PATH + "context" + WHEN).header("Authorization", "Bearer invalid"), 40101,
                FailureReason.UNAUTHENTICATED, null);
        denied(call(ROOT + "B9-A001/context" + WHEN), 40301, FailureReason.FORBIDDEN, null);
        assertThat(db.permits.get()).isEqualTo(before);
    }

    @Test
    void closedRoomAndUnannouncedSlotCannotReadLayoutOrCounts() throws Exception {
        int before = db.catalogs.get();
        for (String tool : Set.of("context", "availability", "seat-map")) {
            denied(call(ROOT + "B4-C104/" + tool + WHEN), 40302, FailureReason.ROOM_CLOSED, null);
        }
        denied(call(PATH + "availability?date=2026-12-27&slot=S1"), 40302,
                FailureReason.ELIGIBILITY_UNKNOWN, null);
        assertThat(db.catalogs.get()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"context", "context?date=2026-02-29&slot=S3", "context?slot=S3",
            "context?date=2026-12-27&slot=S13", "seat-map" + WHEN + "&minFree=1", "availability" + WHEN + "&minFree=0",
            "availability" + WHEN + "&minFree=-2", "availability" + WHEN + "&minFree=01",
            "availability" + WHEN + "&slot=S4", "context" + WHEN + "&ctx=x",
            "seat-map" + WHEN + "&posId=x", "context" + WHEN + "&prompt=write", "context" + WHEN + "&role=SERVICE_C",
            "context" + WHEN + "&expectedLayoutVersion=0", "context" + WHEN + "&expectedLayoutVersion=0002",
            "context" + WHEN + "&expectedLayoutVersion=-1", "context" + WHEN + "&expectedLayoutVersion=abc",
            "context" + WHEN + "&expectedLayoutVersion=4294967296",
            "context" + WHEN + "&expectedLayoutVersion=2&expectedLayoutVersion=2"})
    void malformedExtraAndDuplicateParametersAreRejected(String suffix) throws Exception {
        int before = db.permits.get();
        denied(call(PATH + suffix), 40001, FailureReason.INVALID_PARAMETER, null);
        assertThat(db.permits.get()).isEqualTo(before);
    }

    @Test
    void noWriteRouteAndBadTraceRejected() throws Exception {
        api.perform(post(PATH + "context" + WHEN)).andExpect(status().isMethodNotAllowed());
        denied(call(PATH + "availability" + WHEN).header(TRACE, "bad-trace"), 40001,
                FailureReason.INVALID_PARAMETER, null);
        denied(call(PATH + "context" + WHEN).content("write"), 40001,
                FailureReason.INVALID_PARAMETER, null);
    }

    @Test
    void missingAOrUnprojectedLayoutFailsClosedWithSelectOnlyGrant() throws Exception {
        denied(call(ROOT + "B3-B102/context" + WHEN), 40401, FailureReason.LAYOUT_MISSING, null);
        denied(call(ROOT + "B3-A103/seat-map" + WHEN), 40901, FailureReason.PROJECTION_NOT_READY, 2L);
        assertThat(db.reader.queryForObject("SELECT COUNT(*) FROM layout_head WHERE room_id='B3-A103'",
                Integer.class)).isZero();
        assertThatThrownBy(() -> db.reader.update("UPDATE layout_head SET layout_version=3 WHERE 1=0"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("Not enough rights");
    }

    @ParameterizedTest
    @ValueSource(strings = {"availability", "seat-map", "context"})
    void expectedLayoutVersionMatchesOrFailsWithCurrentVersion(String tool) throws Exception {
        var matching = success(PATH + tool + WHEN + "&expectedLayoutVersion=2");
        int actualVersion = switch (tool) {
            case "seat-map" -> matching.at("/summary/context/layoutVersion").asInt();
            case "availability" -> matching.at("/context/layoutVersion").asInt();
            default -> matching.path("layoutVersion").asInt();
        };
        assertThat(actualVersion).isEqualTo(2);
        denied(call(PATH + tool + WHEN + "&expectedLayoutVersion=1"), 40901,
                FailureReason.LAYOUT_VERSION_MISMATCH, 2L);
    }

    @Test
    void projectionBehindIsNotReadyWhileVersionAndGeometryMismatchAreLayoutConflict() throws Exception {
        // T101: 投影版本落后（layout_head=1，当前已发布版本=2） -> PROJECTION_NOT_READY
        db.setup.update("""
                INSERT INTO layout_projection (room_id, layout_version, capacity, published_at)
                SELECT room_id, 1, capacity, published_at FROM layout_projection
                WHERE room_id = 'B2-T101' AND layout_version = 2
                """);
        db.setup.update("UPDATE layout_head SET layout_version = 1 WHERE room_id = 'B2-T101'");
        denied(call(ROOT + "B2-T101/availability" + WHEN), 40901, FailureReason.PROJECTION_NOT_READY, 2L);
        // T102: layout_head 指向更高版本 -> 版本不一致 -> LAYOUT_CONFLICT
        db.setup.update("""
                INSERT INTO layout_projection (room_id, layout_version, capacity, published_at)
                SELECT room_id, 3, capacity, published_at FROM layout_projection
                WHERE room_id = 'B2-T102' AND layout_version = 2
                """);
        db.setup.update("UPDATE layout_head SET layout_version = 3 WHERE room_id = 'B2-T102'");
        denied(call(ROOT + "B2-T102/context" + WHEN), 40901, FailureReason.LAYOUT_CONFLICT, 2L);
        // T103: 容量不一致 -> LAYOUT_CONFLICT
        db.setup.update("UPDATE layout_projection SET capacity = 5 WHERE room_id = 'B2-T103' AND layout_version = 2");
        denied(call(ROOT + "B2-T103/availability" + WHEN), 40901, FailureReason.LAYOUT_CONFLICT, 2L);
        // T104: 坐标/位置几何不一致 -> LAYOUT_CONFLICT
        db.setup.update("UPDATE layout_position SET x = 99 WHERE room_id = 'B2-T104' AND layout_version = 2 AND pos_id = 'internal-0'");
        denied(call(ROOT + "B2-T104/seat-map" + WHEN), 40901, FailureReason.LAYOUT_CONFLICT, 2L);
    }

    @Test
    void projectionNotReadyWinsAfterVersionMatch() throws Exception {
        denied(call(ROOT + "B3-A103/availability" + WHEN + "&expectedLayoutVersion=2"), 40901,
                FailureReason.PROJECTION_NOT_READY, 2L);
        denied(call(ROOT + "B3-A103/availability" + WHEN + "&expectedLayoutVersion=1"), 40901,
                FailureReason.LAYOUT_VERSION_MISMATCH, 2L);
    }

    @Test
    void staleLayoutAndDependencyFailureNeverLeakData() {
        var request = new RoomSlot("B2-B204", DATE, "S3");
        var service = new AgentSeatTools.Access("SERVICE_C", true);
        var mismatch = new AgentSeatTools(db::eligibility, (permit, trace) -> new AgentSeatTools.Resources(
                db.lookupForAgent(permit, trace).room(), false, Optional.of(AgentFixture.layout("B2-C201"))),
                db.projection::readExisting, CLOCK);
        var broken = new AgentSeatTools(db::eligibility, db, layout -> {
            throw new DataRetrievalFailureException("test");
        }, CLOCK);
        assertThat(mismatch.query(service, AgentSeatTools.Tool.CONTEXT, request, null, null, UUID.randomUUID()))
                .isEqualTo(new AgentSeatTools.Failure(Denial.LAYOUT_CONFLICT, FailureReason.LAYOUT_CONFLICT, 2L));
        assertThat(broken.query(service, AgentSeatTools.Tool.CONTEXT, request, null, null, UUID.randomUUID()))
                .isEqualTo(new AgentSeatTools.Failure(Denial.DEPENDENCY_UNAVAILABLE,
                        FailureReason.DEPENDENCY_UNAVAILABLE, null));
    }
}
