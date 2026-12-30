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
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.SlotWindow;
import cn.edu.cumt.campus.search.domain.model.TravelLeg;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrix;
import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrixKey;
import cn.edu.cumt.campus.search.domain.model.TravelTimeSource;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * US-C-008 / TC-C-012 验收用例：两级就近检索、跨楼防混排与到达时刻资格校验。
 *
 * <p>范围：MockMvc standaloneSetup 串联真实 NearbyController → NearbySearchService →
 * EligibilityPolicy / NearbySortPolicy / SeatAvailabilityPolicy，上游 A / B / E 端口以内存 Fake 代替，
 * 不访问真实网络、真实 MySQL / Redis。对应设计材料 API-C-T038 / API-C-T043。</p>
 *
 * <p>已覆盖（C 侧）：给定起点与到达时刻只返回最近教学楼（或顺延至多 2 栋）内 3—5 间
 * A IF-A-01 判定 AVAILABLE 且到达时刻经 IF-A-02 复查仍 AVAILABLE 的教室，items 均归属
 * targetBuildings 且绝不跨楼混排；查询时可用但到达时刻不可用的教室不进入 items 且不触发跨楼回退；
 * 最近楼无候选时顺延至次近楼、两栋均耗尽时 items=[] 且不触碰第三栋；同一输入与同一数据版本下
 * 候选集合、排序与字段确定（不覆盖“同参数重复 GET 返回原推荐结果”的幂等复用口径，见该用例说明）。
 * 响应字段对齐 IF-C-04：recommendId、targetBuildings[]、items[]（含显式 null 区间/概率档）、
 * degradeReason、tideRuleVersion、floorCostVersion、generatedAt、expiresAt、unavailableScopes。</p>
 *
 * <p>未执行（属其他任务/环境）：C-10 历史样本预测与 C-12 配额台账、真实 A/B/E 联调、真实高德 key、
 * 前端结果渲染与“最近教学楼已满”提示；本任务只编写并执行 TC-C-012 验收用例，不修改业务实现。</p>
 */
class NearbySearchAcceptanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ZoneId CAMPUS = ZoneId.of("Asia/Shanghai");
    /** 固定时钟：2026-12-28 10:00（北京时间），避免夜间到达时刻跨日/跨时段。 */
    private static final Instant FIXED_NOW = Instant.parse("2026-12-28T02:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, CAMPUS);
    private static final String TRACE_ID = "8a1d0f5e-3b2c-4d6e-9f70-112233445566";
    private static final String STUDENT_TOKEN = "test-student-token";

    private FakeResource resource;
    private FakeMonitor monitor;
    private FakeGovernance governance;
    private InMemoryTravelTimeMatrixStore store;
    private SearchProperties properties;
    private MockMvc mockMvc;
    private OffsetDateTime arriveAt;
    private LocalDate arrivalDate;

    @BeforeEach
    void setUp() {
        resource = new FakeResource();
        monitor = new FakeMonitor();
        governance = new FakeGovernance();
        store = new InMemoryTravelTimeMatrixStore();
        properties = new SearchProperties();
        properties.getAuth().getTokens().put(STUDENT_TOKEN, principal("S-2026-001", "STUDENT"));
        resource.mapping = fullDayMapping();

        NearbySearchService service = new NearbySearchService(
                resource, monitor, governance, store, properties, new InMemoryProjectionCacheFactory(), FIXED_CLOCK);
        NearbyController controller = new NearbyController(service, new UserRateLimiter(properties));
        ObjectMapper webMapper = JSON.copy();
        webMapper.registerModule(new JavaTimeModule());
        webMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(webMapper))
                .addFilters(new SimpleBearerAuthFilter(properties, JSON))
                .build();

        arriveAt = OffsetDateTime.ofInstant(FIXED_NOW.plusSeconds(600), CAMPUS).withNano(0);
        arrivalDate = arriveAt.toLocalDate();
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"),
                new BuildingBrief("J3", "教三", "TEACHING"));
        store.replace(matrix(FIXED_NOW,
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00),
                        geo("J2", "教二", "TEACHING", 117.02, 34.00),
                        geo("J3", "教三", "TEACHING", 117.03, 34.00)),
                legs()));
    }

    /**
     * TC-C-012 主场景：最近教学楼可用教室充足（6 间）时只返回最近楼内 3—5 间
     * （上限 5 间），items 楼层升序、同层空座降序，全部归属 targetBuildings[0]，
     * 不出现次近楼 J2 的教室；响应包含 IF-C-04 所有字段及显式 null 预测区间。
     */
    @Test
    void tcC012_nearestTeachingBuildingReturnsThreeToFiveAvailableRoomsWithoutCrossBuildingMix() throws Exception {
        List<RoomEligibility> rooms = new ArrayList<>();
        rooms.add(room("J1-101", "J1", 1, "101", RoomEligibility.AVAILABLE));
        rooms.add(room("J1-102", "J1", 1, "102", RoomEligibility.AVAILABLE));
        rooms.add(room("J1-201", "J1", 2, "201", RoomEligibility.AVAILABLE));
        rooms.add(room("J1-202", "J1", 2, "202", RoomEligibility.AVAILABLE));
        rooms.add(room("J1-301", "J1", 3, "301", RoomEligibility.AVAILABLE));
        rooms.add(room("J1-302", "J1", 3, "302", RoomEligibility.AVAILABLE));
        rooms.add(room("J2-101", "J2", 1, "101", RoomEligibility.AVAILABLE));
        rooms.add(room("J2-102", "J2", 1, "102", RoomEligibility.AVAILABLE));
        rooms.add(room("J2-103", "J2", 1, "103", RoomEligibility.AVAILABLE));
        resource.snapshot = new EligibilitySnapshot(rooms, List.of(), "SNAP-TC012");
        for (RoomEligibility room : rooms) {
            resource.arrivalEligibility.put(room.roomId(), RoomEligibility.AVAILABLE);
        }
        monitor.freeSeats.put("J1-101", 2);
        monitor.freeSeats.put("J1-102", 6);
        monitor.freeSeats.put("J1-201", 1);
        monitor.freeSeats.put("J1-202", 5);
        monitor.freeSeats.put("J1-301", 4);
        monitor.freeSeats.put("J1-302", 3);
        monitor.freeSeats.put("J2-101", 9);
        monitor.freeSeats.put("J2-102", 9);
        monitor.freeSeats.put("J2-103", 9);

        JsonNode root = perform(params());
        assertEquals(0, root.get("code").asInt());
        JsonNode data = root.get("data");

        assertEquals(1, data.get("targetBuildings").size());
        JsonNode target = data.get("targetBuildings").get(0);
        assertEquals("J1", target.get("buildingId").asText());
        assertEquals("教一", target.get("buildingName").asText());
        assertTrue(target.get("walkMinutes").isInt());
        assertTrue(target.get("rideMinutes").isInt());
        assertEquals("MATRIX", target.get("pathSource").asText());

        JsonNode items = data.get("items");
        assertTrue(items.size() >= 3 && items.size() <= 5,
                "最近教学楼可用教室充足时应返回 3—5 间候选，实际=" + items.size());
        assertEquals(5, items.size(), "6 间可用时候选上限为 5 间");
        int lastFloor = 0;
        Integer lastFreeOnFloor = null;
        for (JsonNode item : items) {
            assertEquals("J1", item.get("building").asText(), "items 必须归属 targetBuildings，不得跨楼混排");
            assertTrue(item.get("roomId").asText().startsWith("J1-"));
            assertFalse(item.get("roomId").asText().startsWith("J2-"), "不得混入次近楼 J2 候选");
            assertEquals("AVAILABLE", item.get("eligibility").asText());
            assertTrue(item.get("freeSeatNow").isInt());
            assertTrue(item.has("freeSeatLow") && item.get("freeSeatLow").isNull());
            assertTrue(item.has("freeSeatHigh") && item.get("freeSeatHigh").isNull());
            assertEquals("INSUFFICIENT", item.get("seatProbability").asText());
            assertEquals("REALTIME", item.get("horizon").asText());
            assertEquals("MEASURED", item.get("basis").asText());
            assertEquals(0, item.get("selectedCount").asInt());
            assertNotNull(item.get("sortRule").asText());
            int floor = item.get("floor").asInt();
            assertTrue(floor >= lastFloor, "楼内应按楼层代价升序");
            if (floor > lastFloor) {
                lastFloor = floor;
                lastFreeOnFloor = null;
            }
            int free = item.get("freeSeatNow").asInt();
            if (lastFreeOnFloor != null) {
                assertTrue(free <= lastFreeOnFloor, "同层应按可推荐空座降序");
            }
            lastFreeOnFloor = free;
        }

        assertEquals("tide-1.0", data.get("tideRuleVersion").asText());
        assertEquals("floor-1.0", data.get("floorCostVersion").asText());
        assertFalse(data.get("recommendId").asText().isBlank());
        assertTrue(data.get("generatedAt").isTextual());
        assertTrue(data.get("expiresAt").isTextual());
        assertTrue(data.get("degradeReason").isArray());
        assertTrue(data.get("degradeReason").toString().contains("NO_SAMPLE"));
        assertTrue(data.get("unavailableScopes").isArray());
        assertFalse(data.has("error"));

        // 到达时刻资格复核对 A IF-A-01 判定 AVAILABLE 的 6 间 J1 教室逐间发起（不仅是最终入选的 5 间），
        // 使用到达日期与推导 slot=S3；最近楼有候选时不再检查 J2。
        assertEquals(6, resource.arrivalChecks.size(),
                "应对 J1 全部 6 间 AVAILABLE 教室发起 IF-A-02 复核，且不触碰 J2");
        for (ArrivalCheck check : resource.arrivalChecks) {
            assertEquals("AVAILABLE", check.status());
            assertEquals(arrivalDate, check.date());
            assertEquals("S3", check.slot());
            assertTrue(check.roomId().startsWith("J1-"));
        }
    }

    /**
     * TC-C-012 顺延场景：最近楼 J1 无可用候选时按可达代价顺延至 J2，targetBuildings 含已尝试 [J1, J2]，
     * items 只来自 J2（4 间），不触碰更远 J3，不跨楼混排。
     */
    @Test
    void tcC012_fallsBackToSecondBuildingOnlyAndNeverMixesThirdBuilding() throws Exception {
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", RoomEligibility.UNAVAILABLE),
                room("J1-102", "J1", 1, "102", RoomEligibility.AVAILABLE),
                room("J2-101", "J2", 1, "101", RoomEligibility.AVAILABLE),
                room("J2-102", "J2", 1, "102", RoomEligibility.AVAILABLE),
                room("J2-201", "J2", 2, "201", RoomEligibility.AVAILABLE),
                room("J2-202", "J2", 2, "202", RoomEligibility.AVAILABLE),
                room("J3-101", "J3", 1, "101", RoomEligibility.AVAILABLE),
                room("J3-102", "J3", 1, "102", RoomEligibility.AVAILABLE),
                room("J3-103", "J3", 1, "103", RoomEligibility.AVAILABLE)), List.of(), "SNAP-TC012");
        // J1-102 查询时可用但到达时刻不可用 → 最近楼无可用候选，必须顺延 J2。
        resource.arrivalEligibility.put("J1-102", RoomEligibility.UNAVAILABLE);
        for (String id : List.of("J2-101", "J2-102", "J2-201", "J2-202", "J3-101", "J3-102", "J3-103")) {
            resource.arrivalEligibility.put(id, RoomEligibility.AVAILABLE);
        }
        monitor.freeSeats.put("J1-102", 8);
        monitor.freeSeats.put("J2-101", 2);
        monitor.freeSeats.put("J2-102", 6);
        monitor.freeSeats.put("J2-201", 4);
        monitor.freeSeats.put("J2-202", 1);
        monitor.freeSeats.put("J3-101", 9);
        monitor.freeSeats.put("J3-102", 9);
        monitor.freeSeats.put("J3-103", 9);

        JsonNode data = perform(params()).get("data");

        assertEquals(2, data.get("targetBuildings").size(), "顺延后 targetBuildings 含已尝试 J1、J2 两栋");
        assertEquals("J1", data.get("targetBuildings").get(0).get("buildingId").asText());
        assertEquals("J2", data.get("targetBuildings").get(1).get("buildingId").asText());

        JsonNode items = data.get("items");
        assertEquals(4, items.size(), "J2 有 4 间可用候选且小于上限 5，应返回 3—5 间（实际 4 间）");
        for (JsonNode item : items) {
            assertEquals("J2", item.get("building").asText());
            assertTrue(item.get("roomId").asText().startsWith("J2-"));
            assertFalse(item.get("roomId").asText().startsWith("J3-"), "不得跨入第三栋 J3");
        }
        assertFalse(resource.arrivalChecks.stream().anyMatch(c -> c.roomId().startsWith("J3-")),
                "最多顺延 2 栋，不得对 J3 做到达时刻复核");
    }

    /**
     * TC-C-012 边界：最近两栋均无可用候选时 items=[]、targetBuildings 为已尝试的 [J1, J2]，
     * 不继续尝试 J3。
     */
    @Test
    void tcC012_twoExhaustedBuildingsReturnEmptyWithoutTouchingThird() throws Exception {
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", RoomEligibility.UNAVAILABLE),
                room("J2-101", "J2", 1, "101", RoomEligibility.UNAVAILABLE),
                room("J3-101", "J3", 1, "101", RoomEligibility.AVAILABLE)), List.of(), "SNAP-TC012");
        resource.arrivalEligibility.put("J3-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J3-101", 5);

        JsonNode data = perform(params()).get("data");

        assertEquals(2, data.get("targetBuildings").size());
        assertEquals("J1", data.get("targetBuildings").get(0).get("buildingId").asText());
        assertEquals("J2", data.get("targetBuildings").get(1).get("buildingId").asText());
        assertTrue(data.get("items").isArray());
        assertEquals(0, data.get("items").size());
        assertFalse(resource.arrivalChecks.stream().anyMatch(c -> c.roomId().startsWith("J3-")),
                "两栋耗尽后不得继续访问第三栋");
    }

    /**
     * TC-C-012 / SYS-BR-15：查询时 A 判定 AVAILABLE 但到达时刻 IF-A-02 复查为 UNAVAILABLE 的教室
     * 不进入 items、不作为候选；且最近楼仍有其他可用候选时不发生跨楼回退，即使次近楼 J2 可用。
     */
    @Test
    void tcC012_arrivalUnavailableRoomsAreExcludedAndDoNotTriggerCrossBuildingFallback() throws Exception {
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", RoomEligibility.AVAILABLE),
                room("J1-102", "J1", 1, "102", RoomEligibility.AVAILABLE),
                room("J1-103", "J1", 2, "103", RoomEligibility.AVAILABLE),
                room("J1-104", "J1", 2, "104", RoomEligibility.AVAILABLE),
                room("J1-105", "J1", 3, "105", RoomEligibility.UNAVAILABLE),
                room("J2-201", "J2", 2, "201", RoomEligibility.AVAILABLE)), List.of(), "SNAP-TC012");
        // J1-101、J1-102 查询时可用，但到达时刻不可用；J1-105 查询时已不可用，不应调用 IF-A-02。
        resource.arrivalEligibility.put("J1-101", RoomEligibility.UNAVAILABLE);
        resource.arrivalEligibility.put("J1-102", RoomEligibility.UNAVAILABLE);
        resource.arrivalEligibility.put("J1-103", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J1-104", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J1-105", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J2-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 9);
        monitor.freeSeats.put("J1-102", 9);
        monitor.freeSeats.put("J1-103", 3);
        monitor.freeSeats.put("J1-104", 5);
        monitor.freeSeats.put("J1-105", 9);
        monitor.freeSeats.put("J2-201", 9);

        JsonNode data = perform(params()).get("data");

        assertEquals(1, data.get("targetBuildings").size());
        assertEquals("J1", data.get("targetBuildings").get(0).get("buildingId").asText());
        JsonNode items = data.get("items");
        assertEquals(2, items.size(), "仅 J1-104、J1-103 到达时刻仍可用");
        assertEquals("J1-104", items.get(0).get("roomId").asText(), "同楼层空座多的 J1-104 排前");
        assertEquals("J1-103", items.get(1).get("roomId").asText());
        for (JsonNode item : items) {
            assertFalse("J1-101".equals(item.get("roomId").asText()), "到达时刻不可用的 J1-101 不得出现");
            assertFalse("J1-102".equals(item.get("roomId").asText()), "到达时刻不可用的 J1-102 不得出现");
            assertFalse("J2-201".equals(item.get("roomId").asText()), "最近楼有候选时不得回退到 J2");
            assertEquals("AVAILABLE", item.get("eligibility").asText());
            assertEquals("J1", item.get("building").asText());
        }
        List<String> checked = resource.arrivalChecks.stream().map(ArrivalCheck::roomId).toList();
        assertTrue(checked.containsAll(List.of("J1-101", "J1-102", "J1-103", "J1-104")));
        assertFalse(checked.contains("J1-105"), "查询时已不可用的教室不应再调用 IF-A-02");
        assertFalse(checked.contains("J2-201"), "未选中的 J2 不应做 IF-A-02 复查");

        // 到达时刻资格校验确实按到达日期 + 推导 slot 发起
        for (ArrivalCheck check : resource.arrivalChecks) {
            assertEquals(arrivalDate, check.date());
            assertEquals("S3", check.slot());
        }
    }

    /**
     * TC-C-012 确定性：同输入、同数据版本下连续两次查询，targetBuildings 楼级结论与 items 列表/顺序/字段
     * 完全一致，degradeReason/tideRuleVersion/floorCostVersion 一致；不因第二次请求改变排序或混楼。
     *
     * <p><b>本用例不验证也不暗示“同参数重复 GET 返回原推荐结果”的幂等复用（module-c.yaml:588）</b>：
     * 该口径要求返回原 recommendId/生成时间且不重复扣减配额，属于 C-12 推荐台账与结果缓存范围，
     * 由后续任务（TASK-71319778 结果缓存/单飞合并）接入后再补充 recommendId/expiresAt 一致断言；
     * 本用例只断言同一数据版本下候选集合与排序输出的确定性，故刻意不比较 recommendId/generatedAt/expiresAt。</p>
     */
    @Test
    void tcC012_sameInputSameVersionProducesDeterministicCandidatesWithinSameBuilding() throws Exception {
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", RoomEligibility.AVAILABLE),
                room("J1-102", "J1", 1, "102", RoomEligibility.AVAILABLE),
                room("J1-201", "J1", 2, "201", RoomEligibility.AVAILABLE),
                room("J1-202", "J1", 2, "202", RoomEligibility.AVAILABLE),
                room("J2-201", "J2", 2, "201", RoomEligibility.AVAILABLE)), List.of(), "SNAP-TC012");
        for (String id : List.of("J1-101", "J1-102", "J1-201", "J1-202", "J2-201")) {
            resource.arrivalEligibility.put(id, RoomEligibility.AVAILABLE);
        }
        monitor.freeSeats.put("J1-101", 2);
        monitor.freeSeats.put("J1-102", 2);
        monitor.freeSeats.put("J1-201", 7);
        monitor.freeSeats.put("J1-202", 1);
        monitor.freeSeats.put("J2-201", 9);

        JsonNode first = perform(params()).get("data");
        JsonNode second = perform(params()).get("data");

        assertEquals(first.get("targetBuildings"), second.get("targetBuildings"),
                "同输入同数据版本 targetBuildings 楼级结论应一致");
        assertEquals(first.get("items"), second.get("items"),
                "同输入同数据版本 items 列表、顺序与字段应一致");
        assertEquals(first.get("degradeReason"), second.get("degradeReason"));
        assertEquals(first.get("tideRuleVersion"), second.get("tideRuleVersion"));
        assertEquals(first.get("floorCostVersion"), second.get("floorCostVersion"));
        assertEquals(4, first.get("items").size());
        assertEquals("J1", first.get("targetBuildings").get(0).get("buildingId").asText());
        // 推荐结果复用（recommendId/generatedAt/expiresAt 一致、不重复扣减）属 C-12 与后续结果缓存任务，
        // 本用例不做幂等断言，仅断言上述候选集合与排序输出确定。
        for (JsonNode item : first.get("items")) {
            assertEquals("J1", item.get("building").asText(), "同输入下不得出现跨楼混排");
        }
    }

    private JsonNode perform(Map<String, String> overrides) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("fromBuilding", "D1");
        params.put("arriveAt", arriveAt.toString());
        params.put("anonymousSessionId", "anon-tc012");
        params.putAll(overrides);
        var request = get("/api/v1/search/nearby")
                .header("Authorization", "Bearer " + STUDENT_TOKEN)
                .header("X-Trace-Id", TRACE_ID);
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (entry.getValue() != null) {
                request = request.param(entry.getKey(), entry.getValue());
            }
        }
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static Map<String, String> params() {
        return new LinkedHashMap<>();
    }

    private static OpeningSlotMapping fullDayMapping() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("S3", "3-4");
        map.put("S4", "3-4");
        Map<String, SlotWindow> windows = new LinkedHashMap<>();
        windows.put("3-4", new SlotWindow(LocalTime.MIN, LocalTime.MAX));
        return new OpeningSlotMapping(map, windows);
    }

    private static SearchProperties.TokenPrincipal principal(String operatorId, String role) {
        SearchProperties.TokenPrincipal principal = new SearchProperties.TokenPrincipal();
        principal.setOperatorId(operatorId);
        principal.setRole(role);
        return principal;
    }

    private static TravelTimeMatrix matrix(Instant generatedAt,
                                           List<BuildingGeo> buildings,
                                           Map<TravelTimeMatrixKey, TravelLeg> legs) {
        return new TravelTimeMatrix("matrix-tc012", generatedAt, buildings, legs);
    }

    private static BuildingGeo geo(String id, String name, String type, double lng, double lat) {
        return new BuildingGeo(id, name, type, new GeoCoordinate(lng, lat), GeoSource.MANUAL);
    }

    private static Map<TravelTimeMatrixKey, TravelLeg> legs() {
        Map<TravelTimeMatrixKey, TravelLeg> legs = new LinkedHashMap<>();
        legs.put(new TravelTimeMatrixKey("D1", "J1", TravelMode.WALK), new TravelLeg(300, TravelTimeSource.ROUTE));
        legs.put(new TravelTimeMatrixKey("D1", "J1", TravelMode.RIDE), new TravelLeg(180, TravelTimeSource.ROUTE));
        legs.put(new TravelTimeMatrixKey("D1", "J2", TravelMode.WALK), new TravelLeg(600, TravelTimeSource.ROUTE));
        legs.put(new TravelTimeMatrixKey("D1", "J2", TravelMode.RIDE), new TravelLeg(240, TravelTimeSource.ROUTE));
        legs.put(new TravelTimeMatrixKey("D1", "J3", TravelMode.WALK), new TravelLeg(900, TravelTimeSource.ROUTE));
        legs.put(new TravelTimeMatrixKey("D1", "J3", TravelMode.RIDE), new TravelLeg(360, TravelTimeSource.ROUTE));
        return legs;
    }

    private static RoomEligibility room(String roomId, String buildingId, int floor, String roomNo,
                                        String eligibility) {
        return new RoomEligibility(roomId, buildingId, buildingId + "楼", floor, roomNo, "公用多媒体",
                eligibility, eligibility.equals(RoomEligibility.AVAILABLE) ? null : "CLOSED", false,
                "N-TC012", "R-TC012", null, null);
    }

    private record ArrivalCheck(String roomId, LocalDate date, String slot, String status) {
    }

    static class FakeResource implements ResourceQueryPort {
        List<BuildingBrief> buildings = new ArrayList<>();
        EligibilitySnapshot snapshot = new EligibilitySnapshot(List.of(), List.of(), "SNAP");
        OpeningSlotMapping mapping = OpeningSlotMapping.defaults();
        // 并发虚拟线程写入/主线程读取：fake 集合使用线程安全实现，避免丢记录或 ConcurrentModificationException
        final Map<String, String> arrivalEligibility = new ConcurrentHashMap<>();
        final List<ArrivalCheck> arrivalChecks = new CopyOnWriteArrayList<>();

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
            arrivalChecks.add(new ArrivalCheck(roomId, date, slot, status));
            return Optional.of(new RoomEligibility(roomId, null, null, 0, null, null,
                    status, null, false, "N-TC012", "R-TC012", null, null));
        }
    }

    static class FakeMonitor implements MonitorQueryPort {
        final Map<String, Integer> freeSeats = new ConcurrentHashMap<>();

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
            return Optional.of(new MonitorFrame(roomId, 1, FIXED_NOW.minusSeconds(1), seats));
        }
    }

    static class FakeGovernance implements GovernanceQueryPort {
        @Override
        public RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId) {
            return new RestrictionSnapshot(roomId, layoutVersion, 1, List.<RestrictionItem>of());
        }
    }
}