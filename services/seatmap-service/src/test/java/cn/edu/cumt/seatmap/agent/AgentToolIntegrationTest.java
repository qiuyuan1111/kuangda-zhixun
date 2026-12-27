package cn.edu.cumt.seatmap.agent;

import cn.edu.cumt.seatmap.api.AgentToolController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.AgentSeatTools;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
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
    private final String token = UUID.randomUUID().toString();
    private final AgentFixture db = new AgentFixture();
    private final ObjectMapper json = new ObjectMapper();
    private MockMvc api;

    @BeforeAll
    void start() {
        var service = new AgentSeatTools(db::eligibility, db::catalog, db.projection::readExisting, CLOCK);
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
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.traceId").value(trace)).andReturn().getResponse();
        String body = response.getContentAsString();
        assertThat(body).doesNotContain("posId", "seatKey", "pageId", "ctx", "operatorId", "sessionId",
                "cameraId", "internal-", token);
        return json.readTree(body).get("data");
    }

    private void denied(MockHttpServletRequestBuilder request, int code) throws Exception {
        api.perform(request).andExpect(status().is(code / 100)).andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(header().doesNotExist("X-Page-Id")).andExpect(header().exists(TRACE));
    }

    @Test
    void threeViewsAgreeAndContainNoInternalKey() throws Exception {
        JsonNode summary = success(PATH + "availability" + WHEN);
        JsonNode map = success(PATH + "seat-map" + WHEN);
        JsonNode context = success(PATH + "context" + WHEN);
        assertThat(map.get("summary")).isEqualTo(summary);
        assertThat(summary.get("context")).isEqualTo(context);
        assertThat(context.has("seats")).isFalse();
        assertThat(context.has("counts")).isFalse();
        assertThat(context.path("noticeSlot").asText()).isEqualTo("3-4");
        assertThat(context.path("source").asText()).isEqualTo("SIMULATED");
        assertThat(context.path("layoutVersion").asInt()).isEqualTo(2);
        assertThat(context.path("latestCaptureTime").asText()).isEqualTo("2026-12-27T02:09:45Z");
        assertThat(summary.get("totalSeats").asInt()).isEqualTo(6);
        assertThat(summary.at("/counts/FREE").asInt()).isEqualTo(3);
        assertThat(summary.at("/counts/OCCUPIED").asInt()).isOne();
        assertThat(summary.at("/counts/RESERVED_BY_ITEM").asInt()).isOne();
        assertThat(summary.at("/counts/UNCONFIRMED").asInt()).isOne();
        assertThat(summary.path("restrictedCount").asInt()).isOne();
        assertThat(summary.path("restrictionUnknownCount").asInt()).isOne();
        assertThat(summary.path("recommendableFree").asInt()).isOne();
        assertThat(map.get("seats").size()).isEqualTo(6);
        assertThat(map.at("/seats/1/restricted").asBoolean()).isTrue();
        assertThat(map.at("/seats/1/displayState").asText()).isEqualTo("FREE");
        assertThat(map.at("/seats/2/restricted").isNull()).isTrue();
        assertThat(map.at("/seats/2/x").asInt()).isEqualTo(3);
    }

    @Test
    void threeValuedThresholdAndKnownZero() throws Exception {
        assertThat(success(PATH + "availability" + WHEN + "&minFree=1").get("meetsMinFree").booleanValue()).isTrue();
        assertThat(success(PATH + "availability" + WHEN + "&minFree=2").get("meetsMinFree").isNull()).isTrue();
        var none = success(ROOT + "B2-A302/availability" + WHEN + "&minFree=1");
        assertThat(none.get("recommendableFree").isInt()).isTrue();
        assertThat(none.get("recommendableFree").asInt()).isZero();
        assertThat(none.get("meetsMinFree").isBoolean()).isTrue();
        assertThat(none.get("meetsMinFree").booleanValue()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"B2-C201,EXPIRED,MONITOR_EXPIRED", "B1-A301,UNKNOWN,RESTRICTION_UNKNOWN",
            "B5-B105,UNKNOWN,NO_OBSERVATION"})
    void missingFactsAreNeverFilledWithZero(String room, String stale, String reason) throws Exception {
        var data = success(ROOT + room + "/availability" + WHEN + "&minFree=1");
        assertThat(data.at("/context/stale").asText()).isEqualTo(stale);
        assertThat(data.at("/context/reason").asText()).isEqualTo(reason);
        assertThat(data.get("recommendableFree").isNull()).isTrue();
        assertThat(data.get("meetsMinFree").isNull()).isTrue();
        if (room.equals("B5-B105")) {
            assertThat(data.at("/context/latestCaptureTime").isNull()).isTrue();
            assertThat(data.at("/context/source").isNull()).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"STUDENT", "RESOURCE_ADMIN", "MONITOR_ADMIN", "GOVERNANCE_ADMIN", "SERVICE_D", "SERVICE_E"})
    void forbiddenRolesNeverReadRoom(String role) throws Exception {
        int before = db.permits.get();
        var principal = new SeatMapPrincipal("actor", role, "session", Set.of("*"));
        for (String tool : Set.of("context", "availability", "seat-map")) {
            denied(get(PATH + tool + WHEN).principal(principal), 40301);
        }
        assertThat(db.permits.get()).isEqualTo(before);
    }

    @Test
    void noTokenUntrustedRoleHeaderAndWrongRoom() throws Exception {
        int before = db.permits.get();
        denied(get(PATH + "context" + WHEN).header("X-Role", "SERVICE_C"), 40101);
        denied(get(PATH + "context" + WHEN).header("Authorization", "Bearer invalid"), 40101);
        denied(call(ROOT + "B9-A001/context" + WHEN), 40301);
        assertThat(db.permits.get()).isEqualTo(before);
    }

    @Test
    void closedRoomAndUnannouncedSlotCannotReadLayoutOrCounts() throws Exception {
        int before = db.catalogs.get();
        for (String tool : Set.of("context", "availability", "seat-map")) {
            denied(call(ROOT + "B4-C104/" + tool + WHEN), 40302);
        }
        denied(call(PATH + "availability?date=2026-12-27&slot=S1"), 40302);
        assertThat(db.catalogs.get()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"context", "context?date=2026-02-29&slot=S3", "context?slot=S3",
            "context?date=2026-12-27&slot=S13", "seat-map" + WHEN + "&minFree=1", "availability" + WHEN + "&minFree=0",
            "availability" + WHEN + "&minFree=-2", "availability" + WHEN + "&slot=S4", "context" + WHEN + "&ctx=x",
            "seat-map" + WHEN + "&posId=x", "context" + WHEN + "&prompt=write", "context" + WHEN + "&role=SERVICE_C"})
    void malformedExtraAndDuplicateParametersAreRejected(String suffix) throws Exception {
        int before = db.permits.get();
        denied(call(PATH + suffix), 40001);
        assertThat(db.permits.get()).isEqualTo(before);
    }

    @Test
    void noWriteRouteAndBadTraceRejected() throws Exception {
        api.perform(post(PATH + "context" + WHEN)).andExpect(status().isMethodNotAllowed());
        denied(call(PATH + "availability" + WHEN).header(TRACE, "bad-trace"), 40001);
        denied(call(PATH + "context" + WHEN).content("write"), 40001);
    }

    @Test
    void missingAOrUnprojectedLayoutFailsClosedWithSelectOnlyGrant() throws Exception {
        denied(call(ROOT + "B3-B102/context" + WHEN), 40401);
        denied(call(ROOT + "B3-A103/seat-map" + WHEN), 40901);
        assertThat(db.reader.queryForObject("SELECT COUNT(*) FROM layout_head WHERE room_id='B3-A103'",
                Integer.class)).isZero();
        assertThatThrownBy(() -> db.reader.update("UPDATE layout_head SET layout_version=3 WHERE 1=0"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("Not enough rights");
    }

    @Test
    void staleLayoutAndDependencyFailureNeverLeakData() {
        var request = new RoomSlot("B2-B204", DATE, "S3");
        var service = new AgentSeatTools.Access("SERVICE_C", true);
        var mismatch = new AgentSeatTools(db::eligibility, (permit, trace) -> new DetailSnapshotReader.Resources(
                db.catalog(permit, trace).room(), false, Optional.of(AgentFixture.layout("B2-C201"))),
                db.projection::readExisting, CLOCK);
        var broken = new AgentSeatTools(db::eligibility, db::catalog, layout -> {
            throw new DataRetrievalFailureException("test");
        }, CLOCK);
        assertThat(mismatch.query(service, AgentSeatTools.Tool.CONTEXT, request, null, UUID.randomUUID()))
                .isEqualTo(new AgentSeatTools.Failure(Denial.LAYOUT_CONFLICT));
        assertThat(broken.query(service, AgentSeatTools.Tool.CONTEXT, request, null, UUID.randomUUID()))
                .isEqualTo(new AgentSeatTools.Failure(Denial.DEPENDENCY_UNAVAILABLE));
    }
}
