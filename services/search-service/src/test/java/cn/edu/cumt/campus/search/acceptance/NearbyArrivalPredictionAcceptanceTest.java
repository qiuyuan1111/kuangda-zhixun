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
import cn.edu.cumt.campus.search.domain.policy.ArrivalSeatPredictor;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * US-C-009 / TC-C-013 验收用例：到达时空座预计、预测期标识与低样本阻断（C 侧可验证部分）。
 *
 * <p>范围：MockMvc standaloneSetup 串联真实 NearbyController → NearbySearchService → ArrivalSeatPredictor，
 * 上游 A/B/E 与历史样本端口以内存 Fake 代替，不访问真实网络、MySQL/Redis。对应 IF-C-04 NearbyItem
 * 的 freeSeatLow/freeSeatHigh/seatProbability/horizon/basis/degradeReason 字段。</p>
 *
 * <p>已覆盖：到达 30 分钟内预测期 REALTIME 且有效实测标 MEASURED；有效日 ≥10 时输出历史 P25～P75 与概率档；
 * 有效日 &lt;10 或未知占比 &gt;30% 时概率档 INSUFFICIENT、区间为 null 且 degradeReason 含 NO_SAMPLE；
 * 固定时刻下 30 分钟 / 4 小时 / 跨日三档预测期边界及 SAME_DAY 标 FORECAST、OUT_OF_RANGE 标 HISTORICAL；
 * 同楼同层同空座数下 HIGH / MEDIUM / LOW / INSUFFICIENT 混合概率档按降序排列。
 * 本测试未输出精确空座数冒充到达时预计值。</p>
 *
 * <p>范围说明：IF-C-05 /api/v1/search/tide 楼宇潮汐画像接口不在本测试范围；C-10 历史样本已改为
 * 消费 B IF-B-01 聚合并落 C 自有库 `room_tide_daily`（真实环境），本测试仍以内存 Fake 样本驱动预测引擎；
 * 测试环境 10 天模拟样本适配器与 Kafka 消费聚合另由单元测试覆盖。</p>
 */
class NearbyArrivalPredictionAcceptanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TRACE_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String STUDENT_TOKEN = "test-student-token";
    private static final String CAMPUS = "Asia/Shanghai";

    private FakeResource resource;
    private FakeMonitor monitor;
    private FakeGovernance governance;
    private InMemoryTravelTimeMatrixStore store;
    private SearchProperties properties;
    private FakeTideSamples samples;
    private NearbySearchService service;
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

        SearchProperties.TokenPrincipal student = new SearchProperties.TokenPrincipal();
        student.setOperatorId("stu-1");
        student.setRole("STUDENT");
        properties.getAuth().getTokens().put(STUDENT_TOKEN, student);

        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        resource.mapping = fullDayMapping();
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        store.replace(new TravelTimeMatrix("matrix-tc13", Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), new TravelLeg(300, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), new TravelLeg(180, TravelTimeSource.ROUTE))));

        service = new NearbySearchService(resource, monitor, governance, store, properties,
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
     * TC-C-013：到达 30 min 内为 REALTIME，有有效实测标 MEASURED；样本 ≥10 个有效日时输出 P25～P75 与 HIGH 概率档。
     */
    @Test
    void tcC013_realtimeUsesMeasuredWithSufficientHistoryIntervalAndProbability() throws Exception {
        samples.rows = tenDays(4, 5, 6, 7, 8, 9, 10, 11, 12, 13);

        JsonNode root = performNearby();
        assertEquals(0, root.get("code").asInt());
        JsonNode item = root.get("data").get("items").get(0);

        assertEquals("J1-101", item.get("roomId").asText());
        assertEquals(5, item.get("freeSeatNow").asInt());
        assertEquals(6, item.get("freeSeatLow").asInt(), "历史同时段 P25（最近秩法）");
        assertEquals(11, item.get("freeSeatHigh").asInt(), "历史同时段 P75（最近秩法）");
        assertEquals("HIGH", item.get("seatProbability").asText());
        assertEquals("REALTIME", item.get("horizon").asText());
        assertEquals("MEASURED", item.get("basis").asText());
        assertFalse(containsDegrade(root, "NO_SAMPLE"), "样本充足时不应标 NO_SAMPLE");
        assertTrue(item.get("freeSeatLow").asInt() != item.get("freeSeatHigh").asInt(),
                "到达时预计值必须为区间而非单一精确值");
    }

    /**
     * TC-C-013：有效日 <10 时显示样本不足，区间字段必须为 null，不得用默认值补空。
     */
    @Test
    void tcC013_fewerThanTenValidDaysBlocksProbabilityAndOmitsInterval() throws Exception {
        samples.rows = tenDays(4, 5, 6, 7, 8, 9, 10, 11, 12).subList(0, 9);

        JsonNode root = performNearby();
        JsonNode item = root.get("data").get("items").get(0);

        assertEquals(5, item.get("freeSeatNow").asInt());
        assertTrue(item.get("freeSeatLow").isNull(), "样本不足时 freeSeatLow 必须为 null");
        assertTrue(item.get("freeSeatHigh").isNull(), "样本不足时 freeSeatHigh 必须为 null");
        assertEquals("INSUFFICIENT", item.get("seatProbability").asText());
        assertEquals("REALTIME", item.get("horizon").asText());
        assertEquals("MEASURED", item.get("basis").asText());
        assertTrue(containsDegrade(root, "NO_SAMPLE"), "有效日 <10 必须标注 NO_SAMPLE");
    }

    /**
     * TC-C-013：未知占比 &gt;30% 同样阻断概率档与预计区间，禁止以默认值补空。
     */
    @Test
    void tcC013_unknownRateAboveThirtyPercentBlocksPrediction() throws Exception {
        List<RoomTideSample> rows = new ArrayList<>();
        for (int day = 1; day <= 10; day++) {
            rows.add(new RoomTideSample(LocalDate.of(2026, 11, day), true, 40, 20, 8));
        }
        samples.rows = rows;

        JsonNode root = performNearby();
        JsonNode item = root.get("data").get("items").get(0);

        assertTrue(item.get("freeSeatLow").isNull());
        assertTrue(item.get("freeSeatHigh").isNull());
        assertEquals("INSUFFICIENT", item.get("seatProbability").asText());
        assertTrue(containsDegrade(root, "NO_SAMPLE"));
    }

    /**
     * TC-C-013：固定时刻下预测期三档边界与依据标注；SAME_DAY 必须标 FORECAST，OUT_OF_RANGE 不输出预计区间。
     */
    @Test
    void tcC013_horizonBoundariesAndBasisLabelsAreDeterministic() {
        Instant now = Instant.parse("2026-12-17T01:00:00Z"); // 北京时间 09:00
        assertEquals("REALTIME", ArrivalSeatPredictor.horizon(now.plusSeconds(1800), now));
        assertEquals("SAME_DAY", ArrivalSeatPredictor.horizon(now.plusSeconds(1801), now));
        assertEquals("SAME_DAY", ArrivalSeatPredictor.horizon(now.plusSeconds(4 * 3600), now));
        assertEquals("OUT_OF_RANGE", ArrivalSeatPredictor.horizon(now.plusSeconds(4 * 3600 + 1), now));
        assertEquals("OUT_OF_RANGE", ArrivalSeatPredictor.horizon(now.plusSeconds(20 * 3600), now),
                "跨日一律超出预测范围");

        List<RoomTideSample> history = tenDays(4, 5, 6, 7, 8, 9, 10, 11, 12, 13);
        var sameDay = ArrivalSeatPredictor.predict(5, history, now, now.plusSeconds(3600));
        assertEquals("SAME_DAY", sameDay.horizon());
        assertEquals("FORECAST", sameDay.basis(), "同日远期即使有当前实测也必须标预计");
        assertNotNull(sameDay.freeSeatLow());
        assertNotNull(sameDay.freeSeatHigh());

        var outOfRange = ArrivalSeatPredictor.predict(5, history, now, now.plusSeconds(5 * 3600));
        assertEquals("OUT_OF_RANGE", outOfRange.horizon());
        assertEquals("HISTORICAL", outOfRange.basis());
        assertNull(outOfRange.freeSeatLow(), "超出预测范围不输出预计区间");
        assertNull(outOfRange.freeSeatHigh());
        assertEquals("HIGH", outOfRange.seatProbability(), "历史概率档仍按有效样本给出");
    }

    /**
     * TC-C-013 / 排序边界：同楼同层且当前空座相同，按到座概率档降序排列（HIGH → MEDIUM → LOW → INSUFFICIENT）。
     */
    @Test
    void tcC013_mixedProbabilityBandsSortDescendingIncludingInsufficient() throws Exception {
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J1-102", "J1", 1, "102", "AVAILABLE"),
                room("J1-103", "J1", 1, "103", "AVAILABLE"),
                room("J1-104", "J1", 1, "104", "AVAILABLE")), List.of(), "SNAP-MIX");
        for (String roomId : List.of("J1-101", "J1-102", "J1-103", "J1-104")) {
            resource.arrivalEligibility.put(roomId, RoomEligibility.AVAILABLE);
            monitor.freeSeats.put(roomId, 5);
        }
        samples.rowsByRoom.put("J1-101", tenDays(0, 0, 1, 1, 1, 1, 1, 1, 1, 1)); // 8/10 → HIGH
        samples.rowsByRoom.put("J1-102", tenDays(0, 0, 0, 0, 0, 1, 1, 1, 1, 1)); // 5/10 → MEDIUM
        samples.rowsByRoom.put("J1-103", tenDays(0, 0, 0, 0, 0, 0, 0, 0, 1, 1)); // 2/10 → LOW
        samples.rowsByRoom.put("J1-104", tenDays(1, 2, 3, 4, 5, 6, 7, 8, 9));     // 9 有效日 → INSUFFICIENT

        JsonNode root = performNearby();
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
        assertTrue(containsDegrade(root, "NO_SAMPLE"), "混合候选中存在 INSUFFICIENT 样本不足时应标注 NO_SAMPLE");
    }

    private JsonNode performNearby() throws Exception {
        String body = mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1")
                        .param("anonymousSessionId", "anon-tc013")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Trace-Id", TRACE_ID))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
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

    private static BuildingGeo geo(String id, String name, String type, double lng, double lat) {
        return new BuildingGeo(id, name, type, new GeoCoordinate(lng, lat), GeoSource.MANUAL);
    }

    private static TravelTimeMatrixKey key(String from, String to, TravelMode mode) {
        return new TravelTimeMatrixKey(from, to, mode);
    }

    private static RoomEligibility room(String roomId, String buildingId, int floor, String roomNo,
                                        String eligibility) {
        return new RoomEligibility(roomId, buildingId, buildingId + "楼", floor, roomNo, "公用多媒体",
                eligibility, eligibility.equals("AVAILABLE") ? null : "CLOSED", false,
                "N-V1", "R-V1", null, null);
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