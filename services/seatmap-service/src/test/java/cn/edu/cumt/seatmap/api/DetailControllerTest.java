package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.application.DetailPage.Detail;
import cn.edu.cumt.seatmap.application.DetailPage.Room;
import cn.edu.cumt.seatmap.application.DetailPage.Seat;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static cn.edu.cumt.seatmap.application.DetailPage.DisplayState.UNCONFIRMED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DetailControllerTest {
    private static final String PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String ROOM = "B2-B203";
    private static final String DATE = "2026-12-16";
    private static final String TRACE = "92256538-b4d3-4b36-a5af-770db548e126";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-15T23:00:00Z"), ZoneOffset.UTC);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonNode CONTRACT = contract();

    private final List<Denial> denials = new ArrayList<>();
    private Caller caller = new Caller("STUDENT", "anonymous-ref", "session-a", true);
    private Optional<RoomEligibility> eligibility = Optional.of(decision("AVAILABLE", null));
    private int lookups;
    private int pageReads;
    private DetailPage page = futurePage();
    private Denial snapshotDenial;
    private RuntimeException failure;
    private UUID snapshotTrace;
    private MockMvc mvc;

    private static JsonNode contract() {
        var yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        try (var input = Files.newInputStream(Path.of("../../contracts/openapi/module-d.yaml"))) {
            return JSON.valueToTree(yaml.load(input));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @BeforeEach
    void setUp() {
        var useCase = new SeatMapQuery((requested, traceId) -> {
            lookups++;
            assertThat(requested).isEqualTo(new RoomSlot(ROOM, LocalDate.parse(DATE), "S1"));
            return eligibility;
        }, (student, approved, recommendation, traceId) -> {
            snapshotTrace = traceId;
            if (failure != null) {
                throw failure;
            }
            if (snapshotDenial != null) {
                return snapshotDenial;
            }
            pageReads++;
            assertThat(student).isEqualTo(caller);
            assertThat(approved).isEqualTo(eligibility.orElseThrow());
            return page;
        }, (traceId, actor, room, denial, at) -> {
            assertThat(at).isEqualTo(CLOCK.instant());
            assertThat(room).isEqualTo(ROOM);
            assertThat(traceId).isEqualTo(UUID.fromString(TRACE));
            denials.add(denial);
        }, CLOCK);
        mvc = MockMvcBuilders.standaloneSetup(new DetailController((principal, room) -> caller, useCase))
                .setControllerAdvice(new DetailErrorAdvice()).build();
    }

    @ParameterizedTest
    @EnumSource(value = Denial.class, names = {"LAYOUT_NOT_FOUND", "LAYOUT_CONFLICT", "DEPENDENCY_UNAVAILABLE"})
    void snapshotFailureIsAuditedWithoutIssuingAPage(Denial denial) throws Exception {
        snapshotDenial = denial;
        expectError(request().principal(() -> "student"), denial.code);
        assertThat(denials).containsExactly(denial);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 409, 429, 500, 503})
    void frameworkErrorsMatchTheFrozenExamples(int status) throws Exception {
        failure = new ResponseStatusException(HttpStatusCode.valueOf(status), "private upstream details");
        expectError(request().principal(() -> "student"), status * 100 + 1);
    }

    @Test
    void missingRouteAndUnexpectedReaderFailureHaveSafeEnvelopes() throws Exception {
        expectError(get("/api/v1/seatmap/rooms/").header("X-Trace-Id", TRACE), 40401);
        failure = new IllegalArgumentException("private snapshot data");
        expectError(request().principal(() -> "student"), 50001);
        failure = new org.springframework.dao.DataAccessResourceFailureException("private connection info");
        expectError(request().principal(() -> "student"), 50301);
    }

    @Test
    void generatedTraceSurvivesAnUnexpectedFailure() throws Exception {
        failure = new IllegalStateException("private");
        var response = mvc.perform(get(PATH, ROOM).param("date", DATE).param("slot", "S1")
                        .principal(() -> "student")).andExpect(status().isInternalServerError())
                .andExpect(header().doesNotExist("X-Page-Id")).andReturn().getResponse();
        assertThat(response.getHeader("X-Trace-Id")).isEqualTo(snapshotTrace.toString());
        var body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("traceId").asText()).isEqualTo(snapshotTrace.toString());
        assertThat(body.path("data").isNull()).isTrue();
        assertThat(body.toString()).doesNotContain("private");
    }

    @Test
    void generatedTraceMatchesHeaderAndMissingRestrictionStaysUnknown() throws Exception {
        eligibility = Optional.of(new RoomEligibility(ROOM, LocalDate.parse(DATE), "S1", "S1-S2",
                "AVAILABLE", null, "NTC-1", "RULE-1", OffsetDateTime.parse("2026-12-16T06:30:00+08:00"),
                OffsetDateTime.parse("2026-12-16T08:00:00+08:00")));
        var seats = new ArrayList<Seat>();
        seats.add(new Seat("k_test", BigDecimal.ONE, BigDecimal.ONE, UNCONFIRMED, null));
        var capture = OffsetDateTime.parse("2026-12-16T06:59:30+08:00");
        var invalid = new DetailPage.InvalidInfo(DetailPage.InvalidType.STREAM_LOST, capture.plusSeconds(1));
        page = new DetailPage("pg_test", new Detail(new Room(null, null, null), 2, "S1-S2",
                DetailPage.Source.SIMULATED, capture, invalid, false, seats));
        seats.clear();
        assertThatThrownBy(() -> page.detail().seats().clear()).isInstanceOf(UnsupportedOperationException.class);
        var result = mvc.perform(get(PATH, ROOM).param("date", DATE).param("slot", "S1")
                        .principal(() -> "student")).andExpect(status().isOk()).andReturn();
        var body = JSON.readTree(result.getResponse().getContentAsByteArray());
        String trace = result.getResponse().getHeader("X-Trace-Id");
        assertThat(UUID.fromString(trace).toString()).isEqualTo(body.path("traceId").textValue());
        var data = body.path("data");
        assertThat(data.path("seats").size()).isOne();
        assertThat(data.at("/seats/0/restricted").isMissingNode()).isTrue();
        assertThat(data.at("/room/building").isNull()).isTrue();
        assertThat(data.path("latestCaptureTime").textValue()).isEqualTo("2026-12-16T06:59:30+08:00");
        assertThat(data.at("/invalid/since").textValue()).isEqualTo("2026-12-16T06:59:31+08:00");
    }

    @Test
    void publishedFutureSlotReachesReaderAndMatchesFrozenExample() throws Exception {
        var result = mvc.perform(request().principal(() -> "student"))
                .andExpect(status().isOk()).andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(header().string("X-Page-Id", "pg_ab8RkYomUe1vT3")).andReturn();
        JsonNode expected = CONTRACT.path("paths").path(PATH).path("get").path("responses").path("200")
                .path("content").path("application/json").path("examples").path("future").path("value");
        assertThat(JSON.readTree(result.getResponse().getContentAsByteArray())).isEqualTo(expected);
        assertThat(lookups).isOne();
        assertThat(pageReads).isOne();
        assertThat(denials).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"CLOSED", "DISABLED", "NO_NOTICE", "EXPIRED", "NOT_LISTED", "SOURCE_UNAVAILABLE"})
    void directLinkAndRecommendationCannotBypassIneligibility(String reason) throws Exception {
        eligibility = Optional.of(decision("UNAVAILABLE", reason));
        expectError(request().principal(() -> "student"), 40302);
        expectError(request().principal(() -> "student").param("recommendId", "rec-16")
                .param("tideRuleVersion", "tide-v1").param("floorCostVersion", "floor-v2"), 40302);
        assertThat(lookups).isEqualTo(2);
        assertThat(denials).containsExactly(Denial.ROOM_UNAVAILABLE, Denial.ROOM_UNAVAILABLE);
    }

    @Test
    void lostEligibilityAfterSuccessNeverReusesPreviousPage() throws Exception {
        mvc.perform(request().principal(() -> "student")).andExpect(status().isOk());
        eligibility = Optional.empty();
        expectError(request().principal(() -> "student"), 40302);
        assertThat(lookups).isEqualTo(2);
        assertThat(pageReads).isOne();
        assertThat(denials).containsExactly(Denial.ROOM_UNAVAILABLE);
    }

    @Test
    void untrustedHeadersAndExpiredIdentityCannotCreateStudent() throws Exception {
        expectError(request().header("X-Role", "STUDENT"), 40101);
        caller = null;
        expectError(request().principal(() -> "expired"), 40101);
        assertThat(lookups).isZero();
        assertThat(denials).containsExactly(Denial.UNAUTHENTICATED, Denial.UNAUTHENTICATED);
    }

    @Test
    void cannotIssueAPageWithoutVerifiedSession() throws Exception {
        caller = new Caller("STUDENT", "anonymous-ref", null, true);
        expectError(request().principal(() -> "student"), 40101);
        assertThat(lookups).isZero();
        assertThat(denials).containsExactly(Denial.UNAUTHENTICATED);
    }

    @Test
    void roleAndObjectScopeAreRequiredBeforeContactingA() throws Exception {
        caller = new Caller("MONITOR_ADMIN", "ref-admin", "session-b", true);
        expectError(request().principal(() -> "admin"), 40301);
        caller = new Caller("STUDENT", "ref-denied", "session-c", false);
        expectError(request().principal(() -> "other"), 40301);
        assertThat(lookups).isZero();
        assertThat(denials).containsExactly(Denial.FORBIDDEN, Denial.FORBIDDEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"date=2026-12-16", "slot=S1", "date=2026-02-29&slot=S1", "date=16-12-2026&slot=S1",
            "date=2026-12-16&slot=", "date=2026-12-16&slot=S1&slot=S2", "date=2026-12-16&slot=S1&recommendId="})
    void invalidParametersNeverTriggerLookup(String query) throws Exception {
        expectError(get(PATH + "?" + query, ROOM).principal(() -> "student").header("X-Trace-Id", TRACE), 40001);
        assertThat(lookups).isZero();
    }

    @Test
    void invalidTraceIsReplacedNotReflected() throws Exception {
        var result = mvc.perform(get(PATH, ROOM).param("date", DATE).param("slot", "S1")
                        .header("X-Trace-Id", "1-1-1-1-1").principal(() -> "student"))
                .andExpect(status().isBadRequest()).andExpect(header().doesNotExist("X-Page-Id")).andReturn();
        var trace = result.getResponse().getHeader("X-Trace-Id");
        assertThat(UUID.fromString(trace).toString()).isEqualTo(trace);
        var body = JSON.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("traceId").textValue()).isEqualTo(trace);
        assertThat(body.path("code").intValue()).isEqualTo(40001);
        assertThat(lookups).isZero();
    }

    private void expectError(MockHttpServletRequestBuilder request, int code) throws Exception {
        int readsBefore = pageReads;
        var result = mvc.perform(request).andExpect(status().is(code / 100))
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(header().doesNotExist("X-Page-Id")).andReturn();
        String key = code / 100 == 403 ? "StudentForbidden" : "Error" + code;
        var example = CONTRACT.path("components").path("responses").path(key)
                .path("content").path("application/json").path("examples").path("code" + code).path("value");
        assertThat(JSON.readTree(result.getResponse().getContentAsByteArray())).isEqualTo(example);
        assertThat(pageReads).isEqualTo(readsBefore);
    }

    private static MockHttpServletRequestBuilder request() {
        return get(PATH, ROOM).param("date", DATE).param("slot", "S1").header("X-Trace-Id", TRACE);
    }

    private static RoomEligibility decision(String state, String reason) {
        return new RoomEligibility(ROOM, LocalDate.parse(DATE), "S1", "S1-S2", state, reason, "NTC-1", "RULE-1",
                OffsetDateTime.parse("2026-12-16T08:00:00+08:00"), OffsetDateTime.parse("2026-12-16T10:00:00+08:00"));
    }

    private static DetailPage futurePage() {
        var seats = List.of(new Seat("k_J2fwMK8b", BigDecimal.ONE, BigDecimal.ONE, UNCONFIRMED, true),
                new Seat("k_3wz7PrWQ", BigDecimal.TWO, BigDecimal.ONE, UNCONFIRMED, false));
        return new DetailPage("pg_ab8RkYomUe1vT3", new Detail(new Room("第二教学楼", 2, "B203"),
                2, "S1-S2", null, null, null, false, seats));
    }
}
