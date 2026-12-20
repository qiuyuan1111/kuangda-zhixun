package cn.edu.cumt.campus.search.acceptance;

import cn.edu.cumt.campus.search.api.GlobalExceptionHandler;
import cn.edu.cumt.campus.search.api.NearbyController;
import cn.edu.cumt.campus.search.application.NearbySearchService;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.BuildingGeo;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;
import cn.edu.cumt.campus.search.domain.model.GeoSource;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionItem;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.SlotWindow;
import cn.edu.cumt.campus.search.domain.model.TravelLeg;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrix;
import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrixKey;
import cn.edu.cumt.campus.search.domain.model.TravelTimeSource;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.domain.port.TideSamplePort;
import cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.geo.InMemoryTravelTimeMatrixStore;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * US-C-009 / TC-C-014 验收用例（C 侧可验证部分）：逐项抽掉坐标、样本、实时态后列表仍可用并标注降级原因。
 *
 * <p>范围：MockMvc standaloneSetup 串联真实 NearbyController → NearbySearchService → EligibilityPolicy /
 * SeatAvailabilityPolicy / ArrivalSeatPredictor，上游 A/B/E 与历史样本端口用内存 Fake，不访问网络/MySQL/Redis。</p>
 *
 * <p>已覆盖：缺坐标时仅本楼候选 + FALLBACK + NO_COORD（不跨楼用 0 分钟伪排序）；缺样本时仍返回候选、
 * freeSeatLow/High=null、seatProbability=INSUFFICIENT、标注 NO_SAMPLE；缺实时态时 freeSeatNow=null、
 * 不折算为 0、仍可按样本给出预计区间/概率档并标注 NO_LIVE_STATE；三项同时缺失时同时标注三种原因且列表仍可用。</p>
 *
 * <p>未覆盖（依赖 Issue #65 契约确认）：TC-C-014 的“问‘下午三点去’时返回建议出发时间窗且不出现精确分钟”部分，
 * 因冻结的 module-c.yaml 尚无时间意图参数、建议出发时间窗与等待收益响应字段，#65 已记录阻塞；待组长确认契约后补充，
 * 本 PR 不伪造该部分通过结论。</p>
 */
class NearbyDegradationAcceptanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TRACE_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String STUDENT_TOKEN = "test-student-token";

    private FakeResource resource;
    private FakeMonitor monitor;
    private FakeGovernance governance;
    private InMemoryTravelTimeMatrixStore store;
    private SearchProperties properties;
    private FakeTideSamples samples;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        resource = new FakeResource();
        monitor = new FakeMonitor();
        governance = new FakeGovernance();
        store = new InMemoryTravelTimeMatrixStore();
        properties = new SearchProperties();
        properties.getOpenWeek().setEnabled(false);
        samples = new FakeTideSamples();
        resource.mapping = fullDayMapping();

        SearchProperties.TokenPrincipal student = new SearchProperties.TokenPrincipal();
        student.setOperatorId("stu-1");
        student.setRole("STUDENT");
        properties.getAuth().getTokens().put(STUDENT_TOKEN, student);

        NearbySearchService service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(), samples);
        NearbyController controller = new NearbyController(service, new UserRateLimiter(properties));
        ObjectMapper webMapper = JSON.copy();
        webMapper.registerModule(new JavaTimeModule());
        webMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(webMapper))
                .addFilters(new SimpleBearerAuthFilter(properties, JSON))
                .build();
    }

    /**
     * TC-C-014：抽掉坐标后只返回本楼可用候选，pathSource=FALLBACK，degradeReason 含 NO_COORD。
     */
    @Test
    void tcC014_missingCoordinateKeepsSameBuildingCandidatesUsableWithNoCoord() throws Exception {
        resource.buildings = List.of(
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"));
        store.replace(new TravelTimeMatrix("matrix-tc14-coord", Instant.now(),
                List.of(new BuildingGeo("J1", "教一", "TEACHING", null, GeoSource.MISSING),
                        geo("J2", "教二", 117.02, 34.00)),
                Map.of()));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101"),
                        room("J2-201", "J2", 2, "201")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J2-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        monitor.freeSeats.put("J2-201", 8);

        JsonNode root = performNearby("J1", "anon-tc14-coord");
        assertEquals(0, root.get("code").asInt());
        JsonNode data = root.get("data");

        assertEquals(1, data.get("targetBuildings").size(), "缺坐标时不得跨楼");
        assertEquals("J1", data.get("targetBuildings").get(0).get("buildingId").asText());
        assertEquals("FALLBACK", data.get("targetBuildings").get(0).get("pathSource").asText());
        assertEquals(1, data.get("items").size());
        assertEquals("J1-101", data.get("items").get(0).get("roomId").asText());
        assertEquals(5, data.get("items").get(0).get("freeSeatNow").asInt());
        assertTrue(containsDegrade(root, "NO_COORD"));
    }

    /**
     * TC-C-014：抽掉历史样本后列表仍返回候选，区间为 null、样本不足并标注 NO_SAMPLE。
     */
    @Test
    void tcC014_missingSamplesStillReturnsCandidatesWithNoSample() throws Exception {
        configureStandardCampus();
        samples.rows = List.of();

        JsonNode root = performNearby("D1", "anon-tc14-sample");
        assertEquals(0, root.get("code").asInt());
        JsonNode item = root.get("data").get("items").get(0);

        assertEquals("J1-101", item.get("roomId").asText());
        assertEquals(5, item.get("freeSeatNow").asInt(), "缺样本不影响当前实测空座");
        assertTrue(item.get("freeSeatLow").isNull());
        assertTrue(item.get("freeSeatHigh").isNull());
        assertEquals("INSUFFICIENT", item.get("seatProbability").asText());
        assertTrue(containsDegrade(root, "NO_SAMPLE"));
        assertFalse(containsDegrade(root, "NO_COORD"));
        assertFalse(containsDegrade(root, "NO_LIVE_STATE"));
    }

    /**
     * TC-C-014：抽掉实时态后 freeSeatNow 为 null（不折算 0），仍可按样本给出预计区间与概率档，标注 NO_LIVE_STATE。
     */
    @Test
    void tcC014_missingLiveStateUsesNullNotZeroAndKeepsForecastUsable() throws Exception {
        configureStandardCampus();
        monitor.freeSeats.clear();
        samples.rows = tenDays(4, 5, 6, 7, 8, 9, 10, 11, 12, 13);

        JsonNode root = performNearby("D1", "anon-tc14-live");
        assertEquals(0, root.get("code").asInt());
        JsonNode item = root.get("data").get("items").get(0);

        assertEquals("J1-101", item.get("roomId").asText());
        assertTrue(item.get("freeSeatNow").isNull(), "无有效实时态必须为 null 而不是 0");
        assertEquals(6, item.get("freeSeatLow").asInt());
        assertEquals(11, item.get("freeSeatHigh").asInt());
        assertEquals("HIGH", item.get("seatProbability").asText());
        assertEquals("FORECAST", item.get("basis").asText());
        assertTrue(containsDegrade(root, "NO_LIVE_STATE"));
        assertFalse(containsDegrade(root, "NO_COORD"));
        assertFalse(containsDegrade(root, "NO_SAMPLE"), "样本充足时不应误标 NO_SAMPLE");
    }

    /**
     * TC-C-014：三项同时缺失时列表仍可用，三种降级原因同时标注且顺序符合契约。
     */
    @Test
    void tcC014_allThreeDegradationsMarkedTogetherAndListRemainsUsable() throws Exception {
        resource.buildings = List.of(new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(new TravelTimeMatrix("matrix-tc14-all", Instant.now(),
                List.of(new BuildingGeo("J1", "教一", "TEACHING", null, GeoSource.MISSING)), Map.of()));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.clear();
        samples.rows = List.of();

        JsonNode root = performNearby("J1", "anon-tc14-all");
        assertEquals(0, root.get("code").asInt());
        JsonNode item = root.get("data").get("items").get(0);

        assertEquals("J1-101", item.get("roomId").asText());
        assertTrue(item.get("freeSeatNow").isNull());
        assertTrue(item.get("freeSeatLow").isNull());
        assertEquals("INSUFFICIENT", item.get("seatProbability").asText());
        List<String> degrade = new ArrayList<>();
        root.get("data").get("degradeReason").forEach(n -> degrade.add(n.asText()));
        assertEquals(List.of("NO_COORD", "NO_SAMPLE", "NO_LIVE_STATE"), degrade);
    }

    /**
     * TC-C-014 排序回归：混合概率档时按 HIGH → MEDIUM → LOW → INSUFFICIENT 降序排列，并因存在 INSUFFICIENT 标注 NO_SAMPLE。
     */
    @Test
    void tcC014_mixedProbabilityBandsSortDescendingIncludingInsufficient() throws Exception {
        configureStandardCampus();
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101"),
                room("J1-102", "J1", 1, "102"),
                room("J1-103", "J1", 1, "103"),
                room("J1-104", "J1", 1, "104")), List.of(), "SNAP-MIX");
        for (String roomId : List.of("J1-101", "J1-102", "J1-103", "J1-104")) {
            resource.arrivalEligibility.put(roomId, RoomEligibility.AVAILABLE);
            monitor.freeSeats.put(roomId, 5);
        }
        samples.rowsByRoom.put("J1-101", tenDays(0, 0, 1, 1, 1, 1, 1, 1, 1, 1)); // 8/10 → HIGH
        samples.rowsByRoom.put("J1-102", tenDays(0, 0, 0, 0, 0, 1, 1, 1, 1, 1)); // 5/10 → MEDIUM
        samples.rowsByRoom.put("J1-103", tenDays(0, 0, 0, 0, 0, 0, 0, 0, 1, 1)); // 2/10 → LOW
        samples.rowsByRoom.put("J1-104", tenDays(1, 2, 3, 4, 5, 6, 7, 8, 9));     // 9 有效日 → INSUFFICIENT

        JsonNode root = performNearby("D1", "anon-tc14-mix");
        JsonNode items = root.get("data").get("items");
        assertEquals(4, items.size());
        assertEquals("J1-101", items.get(0).get("roomId").asText());
        assertEquals("HIGH", items.get(0).get("seatProbability").asText());
        assertEquals("J1-102", items.get(1).get("roomId").asText());
        assertEquals("MEDIUM", items.get(1).get("seatProbability").asText());
        assertEquals("J1-103", items.get(2).get("roomId").asText());
        assertEquals("LOW", items.get(2).get("seatProbability").asText());
        assertEquals("J1-104", items.get(3).get("roomId").asText());
        assertEquals("INSUFFICIENT", items.get(3).get("seatProbability").asText());
        assertTrue(containsDegrade(root, "NO_SAMPLE"), "混合候选中存在 INSUFFICIENT 时标注 NO_SAMPLE");
    }

    private void configureStandardCampus() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(new TravelTimeMatrix("matrix-tc14", Instant.now(),
                List.of(geo("D1", "宿舍1", 117.00, 34.00), geo("J1", "教一", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), new TravelLeg(300, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), new TravelLeg(180, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
    }

    private JsonNode performNearby(String fromBuilding, String anonymousSessionId) throws Exception {
        String body = mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", fromBuilding)
                        .param("anonymousSessionId", anonymousSessionId)
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Trace-Id", TRACE_ID))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JSON.readTree(body);
    }

    private static boolean containsDegrade(JsonNode root, String reason) {
        for (JsonNode node : root.get("data").get("degradeReason")) {
            if (reason.equals(node.asText())) {
                return true;
            }
        }
        return false;
    }

    private static List<RoomTideSample> tenDays(int... freeSeats) {
        List<RoomTideSample> rows = new ArrayList<>();
        for (int i = 0; i < freeSeats.length; i++) {
            rows.add(new RoomTideSample(LocalDate.of(2026, 11, i + 1), true, 60, 0, freeSeats[i]));
        }
        return rows;
    }

    private static OpeningSlotMapping fullDayMapping() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("S3", "3-4");
        map.put("S4", "3-4");
        Map<String, SlotWindow> windows = new LinkedHashMap<>();
        windows.put("3-4", new SlotWindow(LocalTime.MIN, LocalTime.MAX));
        return new OpeningSlotMapping(map, windows);
    }

    private static BuildingGeo geo(String id, String name, double lng, double lat) {
        return new BuildingGeo(id, name, "TEACHING", new GeoCoordinate(lng, lat), GeoSource.MANUAL);
    }

    private static TravelTimeMatrixKey key(String from, String to, TravelMode mode) {
        return new TravelTimeMatrixKey(from, to, mode);
    }

    private static RoomEligibility room(String roomId, String buildingId, int floor, String roomNo) {
        return new RoomEligibility(roomId, buildingId, buildingId + "楼", floor, roomNo, "公用多媒体",
                "AVAILABLE", null, false, "N-V1", "R-V1", null, null);
    }

    private static final class FakeTideSamples implements TideSamplePort {
        private List<RoomTideSample> rows = List.of();
        private final Map<String, List<RoomTideSample>> rowsByRoom = new HashMap<>();

        @Override
        public List<RoomTideSample> listRoomHistory(String roomId, LocalDate arrivalDate, String slot,
                                                    String traceId) {
            return rowsByRoom.getOrDefault(roomId, rows);
        }
    }

    private static final class FakeResource implements ResourceQueryPort {
        List<BuildingBrief> buildings = new ArrayList<>();
        EligibilitySnapshot snapshot = new EligibilitySnapshot(List.of(), List.of(), "SNAP");
        OpeningSlotMapping mapping = OpeningSlotMapping.defaults();
        final Map<String, String> arrivalEligibility = new HashMap<>();

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            return snapshot;
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            return buildings;
        }

        @Override
        public Optional<CalendarDay> findCalendarDay(LocalDate date, String traceId) {
            return Optional.empty();
        }

        @Override
        public OpeningSlotMapping getOpeningSlotMapping(String traceId) {
            return mapping;
        }

        @Override
        public Optional<RoomEligibility> getRoomEligibility(String roomId, LocalDate date, String slot,
                                                            String traceId) {
            String status = arrivalEligibility.get(roomId);
            if (status == null) {
                return Optional.empty();
            }
            return Optional.of(new RoomEligibility(roomId, null, null, 0, null, null,
                    status, null, false, "N-V1", "R-V1", null, null));
        }
    }

    private static final class FakeMonitor implements MonitorQueryPort {
        final Map<String, Integer> freeSeats = new HashMap<>();

        @Override
        public Optional<MonitorFrame> getLatestState(String roomId, String traceId) {
            Integer count = freeSeats.get(roomId);
            if (count == null) {
                return Optional.empty();
            }
            List<SeatState> seats = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                seats.add(new SeatState("P" + i, SeatState.AVAILABLE, true));
            }
            return Optional.of(new MonitorFrame(roomId, 1, Instant.now().minusSeconds(1), seats));
        }
    }

    private static final class FakeGovernance implements GovernanceQueryPort {
        @Override
        public RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId) {
            return new RestrictionSnapshot(roomId, layoutVersion, 1, List.<RestrictionItem>of());
        }
    }
}