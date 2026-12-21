package cn.edu.cumt.campus.search.acceptance;

import cn.edu.cumt.campus.search.api.GlobalExceptionHandler;
import cn.edu.cumt.campus.search.api.RoomController;
import cn.edu.cumt.campus.search.application.CandidateQueryService;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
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
 * US-C-006 / TC-C-010 验收用例：候选教室透明排序与并列/缺失值处理（API-C-T013，IF-C-01）。
 *
 * <p>范围：MockMvc standaloneSetup 串联真实 RoomController → CandidateQueryService →
 * EligibilityPolicy / SeatAvailabilityPolicy / CandidateSortPolicy / SortOption，上游 A / B / E 端口以内存 Fake
 * 代替，不访问真实网络、真实 MySQL / Redis。</p>
 *
 * <p>已覆盖（C 侧）：FREE_DESC 按可推荐空座数降序、并列按教学楼编码升序与房间号升序、未知置末；
 * LOCATION_ASC 按教学楼编码、楼层数值、房间号升序且不受空座数影响；结果稳定可复现（输入顺序无关、重复请求一致）；
 * 筛选叠加（minFree）先过滤后排序，未知不得按 0 满足筛选且不混淆排序；全未知与全空列表表现可预测；
 * 数据级与每个列表项级 sortRule 文案与请求 sort 一致（缺省视为 FREE_DESC）。</p>
 *
 * <p>未执行（依赖真实环境 / 其他模块，本模块无法本地验证）：真实 A/B/E 上游联调、真实 MySQL / Redis；
 * 前端列表与排序依据标注渲染（由前端读取接口 sortRule 展示）。</p>
 */
class SortBoundaryAcceptanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DATE = "2026-12-17";
    private static final String TRACE_ID = "7f2a0c3b-5d4e-4f6a-9b8c-1d2e3f4a5b6c";
    private static final String STUDENT_TOKEN = "test-student-token";
    private static final String TRACE_HEADER = "X-Trace-Id";
    private static final String FREE_DESC_RULE = "可推荐空座数降序；并列按教学楼编码、房间号升序；未知置末";
    private static final String LOCATION_ASC_RULE = "教学楼编码、楼层、房间号升序";

    private FakeResource resource;
    private FakeMonitor monitor;
    private FakeGovernance governance;
    private SearchProperties properties;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        resource = new FakeResource();
        monitor = new FakeMonitor();
        governance = new FakeGovernance();
        properties = new SearchProperties();
        properties.getOpenWeek().setEnabled(true);
        properties.getAuth().getTokens().put(STUDENT_TOKEN, principal("S-2026-001", "STUDENT"));
        rebuildMockMvc();
    }

    private void rebuildMockMvc() {
        CandidateQueryService service = new CandidateQueryService(resource, monitor, governance, properties,
                new InMemoryProjectionCacheFactory());
        RoomController controller = new RoomController(service, new UserRateLimiter(properties));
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
     * TC-C-010：FREE_DESC 按可推荐空座数降序；并列按教学楼编码升序、房间号升序；未知置末；
     * 数据级与每个列表项级 sortRule 文案与 sort（缺省默认 FREE_DESC）一致。
     */
    @Test
    void tcC010_freeDescOrdersByFreeThenBuildingAndRoomNoWithUnknownLast() throws Exception {
        resource.items = List.of(
                room("J2-101", 1, "101"),   // 5 座，并列
                room("J1-305", 3, "305"),   // 未知（无监测帧）→ 置末
                room("J1-102", 1, "102"),   // 9 座
                room("J1-101", 1, "101"),   // 5 座，并列且同楼房间号最小
                room("J2-102", 1, "102"));  // 5 座，并列同 J2 房间号在 J2-101 之后
        monitor.frames.put("J2-101", freshFrame("J2-101", 5));
        monitor.frames.put("J1-102", freshFrame("J1-102", 9));
        monitor.frames.put("J1-101", freshFrame("J1-101", 5));
        monitor.frames.put("J2-102", freshFrame("J2-102", 5));

        JsonNode root = perform(params("date", DATE, "slot", "S3", "sort", "FREE_DESC"));
        assertEquals(0, root.get("code").asInt());
        JsonNode data = root.get("data");
        List<String> order = roomIds(data.get("items"));
        assertEquals(List.of("J1-102", "J1-101", "J2-101", "J2-102", "J1-305"), order,
                "应按可推荐空座降序，并列按教学楼编码、房间号升序，未知置末");
        assertEquals(5, data.get("total").asInt());
        assertEquals(FREE_DESC_RULE, data.get("sortRule").asText());
        for (JsonNode item : data.get("items")) {
            assertEquals(FREE_DESC_RULE, item.get("sortRule").asText(), "每个列表项均须标注排序依据");
        }
        JsonNode unknown = data.get("items").get(4);
        assertEquals("J1-305", unknown.get("roomId").asText());
        assertTrue(unknown.get("recommendableFree").isNull(), "未知空座数不得折算为 0");
        assertEquals("UNKNOWN", unknown.get("stale").asText());

        // 缺省 sort 等价 FREE_DESC：顺序与 sortRule 文案一致。
        JsonNode defaulted = perform(params("date", DATE, "slot", "S3"));
        assertEquals(order, roomIds(defaulted.get("data").get("items")));
        assertEquals(FREE_DESC_RULE, defaulted.get("data").get("sortRule").asText());
    }

    /**
     * TC-C-010：LOCATION_ASC 按教学楼编码、楼层（数值）、房间号升序；空座数不参与排序，
     * 缺失值与并列值由位置键兜底形成全序；sortRule 文案与 sort 一致。
     */
    @Test
    void tcC010_locationAscOrdersByBuildingFloorRoomNoIgnoringFreeCount() throws Exception {
        resource.items = List.of(
                room("J1-1001", 10, "1001"),  // floor 10，空座数大
                room("J1-202", 2, "202"),     // floor 2，未知空座
                room("J1-201", 2, "201"),     // floor 2，空座数小
                room("J2-101", 1, "101"));    // J2，空座数最大
        monitor.frames.put("J1-1001", freshFrame("J1-1001", 30));
        monitor.frames.put("J1-201", freshFrame("J1-201", 1));
        monitor.frames.put("J2-101", freshFrame("J2-101", 99));

        JsonNode root = perform(params("date", DATE, "slot", "S3", "sort", "LOCATION_ASC"));
        assertEquals(0, root.get("code").asInt());
        JsonNode data = root.get("data");
        List<String> order = roomIds(data.get("items"));
        assertEquals(List.of("J1-201", "J1-202", "J1-1001", "J2-101"), order,
                "应按教学楼编码、楼层数值、房间号升序，且楼层 2 < 楼层 10");
        assertEquals(LOCATION_ASC_RULE, data.get("sortRule").asText());
        for (JsonNode item : data.get("items")) {
            assertEquals(LOCATION_ASC_RULE, item.get("sortRule").asText());
        }
        // 空座数不参与排序：J1-201(1 座) 仍在拥有 30 座的 J1-1001 之前。
        assertEquals(1, data.get("items").get(0).get("recommendableFree").asInt());
    }

    /**
     * TC-C-010：结果稳定可复现——上游返回的教室顺序不同、重复请求多次，排序结果与 sortRule 一致。
     */
    @Test
    void tcC010_resultIsStableAndReproducibleAcrossInputOrderAndRepeatedRequests() throws Exception {
        List<RoomEligibility> rooms = List.of(
                room("J1-301", 3, "301"),
                room("J1-302", 3, "302"),
                room("J1-303", 3, "303"),
                room("J2-301", 3, "301"));
        monitor.frames.put("J1-301", freshFrame("J1-301", 4));
        monitor.frames.put("J1-302", freshFrame("J1-302", 4));
        monitor.frames.put("J1-303", freshFrame("J1-303", 8));
        monitor.frames.put("J2-301", freshFrame("J2-301", 4));

        resource.items = rooms;
        JsonNode first = perform(params("date", DATE, "slot", "S3", "sort", "FREE_DESC"));
        List<String> expected = List.of("J1-303", "J1-301", "J1-302", "J2-301");
        assertEquals(expected, roomIds(first.get("data").get("items")));

        // 重复请求顺序一致。
        for (int i = 0; i < 3; i++) {
            JsonNode again = perform(params("date", DATE, "slot", "S3", "sort", "FREE_DESC"));
            assertEquals(expected, roomIds(again.get("data").get("items")), "同一快照重复请求顺序应一致");
            assertEquals(FREE_DESC_RULE, again.get("data").get("sortRule").asText());
        }

        // 上游返回顺序反转（新实例避开进程内缓存），排序结果应一致。
        resource.items = List.of(rooms.get(3), rooms.get(2), rooms.get(1), rooms.get(0));
        rebuildMockMvc();
        JsonNode reversed = perform(params("date", DATE, "slot", "S3", "sort", "FREE_DESC"));
        assertEquals(expected, roomIds(reversed.get("data").get("items")), "排序结果不得依赖上游原始顺序");
    }

    /**
     * TC-C-010：筛选与排序叠加——minFree 先过滤后排序，边界值（== minFree）保留，
     * 未知（null）不按 0 参与筛选也不进入结果；排序不改变过滤结果集合。
     */
    @Test
    void tcC010_filterAppliedBeforeSortWithoutConfusingUnknownWithZero() throws Exception {
        resource.items = List.of(
                room("J1-304", 3, "304"),   // 5 座（等于阈值，保留）
                room("J1-305", 3, "305"),   // 4 座（低于阈值，剔除）
                room("J1-306", 3, "306"),   // 5 座（并列，与 J1-304 按房间号排序）
                room("J2-201", 2, "201"),   // 未知（null，剔除）
                room("J2-202", 2, "202"));  // 7 座
        monitor.frames.put("J1-304", freshFrame("J1-304", 5));
        monitor.frames.put("J1-305", freshFrame("J1-305", 4));
        monitor.frames.put("J1-306", freshFrame("J1-306", 5));
        monitor.frames.put("J2-202", freshFrame("J2-202", 7));

        JsonNode filtered = perform(params("date", DATE, "slot", "S3", "minFree", "5", "sort", "FREE_DESC"));
        assertEquals(0, filtered.get("code").asInt());
        JsonNode data = filtered.get("data");
        assertEquals(List.of("J2-202", "J1-304", "J1-306"), roomIds(data.get("items")),
                "minFree=5 应先剔除低空座与未知条目，再按空座降序与并列规则排序");
        assertEquals(3, data.get("total").asInt());
        assertEquals(FREE_DESC_RULE, data.get("sortRule").asText());
        assertFalse(roomIds(data.get("items")).contains("J2-201"), "未知不得按 0 折算后保留或满足筛选");

        // 相同过滤条件切换 LOCATION_ASC：集合不变，顺序按位置键且 sortRule 同步切换。
        JsonNode byLocation = perform(params("date", DATE, "slot", "S3", "minFree", "5", "sort", "LOCATION_ASC"));
        assertEquals(List.of("J1-304", "J1-306", "J2-202"), roomIds(byLocation.get("data").get("items")));
        assertEquals(3, byLocation.get("data").get("total").asInt());
        assertEquals(LOCATION_ASC_RULE, byLocation.get("data").get("sortRule").asText());

        // minFree=1（有空座）同样剔除未知，不把未知当作 0 座或可推荐。
        JsonNode hasFree = perform(params("date", DATE, "slot", "S3", "minFree", "1", "sort", "FREE_DESC"));
        assertEquals(List.of("J2-202", "J1-304", "J1-306", "J1-305"), roomIds(hasFree.get("data").get("items")));
    }

    /**
     * TC-C-010：缺失值边界——全未知时 FREE_DESC 仍返回全部条目并按位置键稳定排序（未知项之间
     * 仍为全序），sortRule 照常回显；LOCATION_ASC 下未知不影响位置全序。
     */
    @Test
    void tcC010_allUnknownStillPredictableAndSortRuleEchoed() throws Exception {
        resource.items = List.of(
                room("J2-201", 2, "201"),
                room("J1-306", 3, "306"),
                room("J1-305", 3, "305"),
                room("J1-101", 1, "101"));
        // 全部教室均无监测快照（recommendableFree=null, stale=UNKNOWN）。

        JsonNode freeDesc = perform(params("date", DATE, "slot", "S3", "sort", "FREE_DESC"));
        assertEquals(0, freeDesc.get("code").asInt());
        JsonNode data = freeDesc.get("data");
        assertEquals(4, data.get("total").asInt());
        assertEquals(List.of("J1-101", "J1-305", "J1-306", "J2-201"), roomIds(data.get("items")),
                "全未知时仍保留全部条目，并按教学楼编码、房间号升序稳定兜底");
        assertEquals(FREE_DESC_RULE, data.get("sortRule").asText());
        for (JsonNode item : data.get("items")) {
            assertTrue(item.get("recommendableFree").isNull());
            assertEquals("UNKNOWN", item.get("stale").asText());
            assertEquals(FREE_DESC_RULE, item.get("sortRule").asText());
        }

        JsonNode locationAsc = perform(params("date", DATE, "slot", "S3", "sort", "LOCATION_ASC"));
        assertEquals(List.of("J1-101", "J1-305", "J1-306", "J2-201"), roomIds(locationAsc.get("data").get("items")));
        assertEquals(LOCATION_ASC_RULE, locationAsc.get("data").get("sortRule").asText());
    }

    /**
     * TC-C-010：空列表表现可预测——无合格候选时 items=[]、total=0、code=0，sortRule 仍照常回显；
     * 非法 sort 枚举返回 40001，不降级为默认排序。
     */
    @Test
    void tcC010_emptyResultStillEchoesSortRuleAndInvalidSortIs40001() throws Exception {
        resource.items = List.of(); // A 无可用候选

        JsonNode empty = perform(params("date", DATE, "slot", "S3", "sort", "FREE_DESC"));
        assertEquals(0, empty.get("code").asInt());
        JsonNode data = empty.get("data");
        assertEquals(0, data.get("items").size());
        assertEquals(0, data.get("total").asInt());
        assertEquals(FREE_DESC_RULE, data.get("sortRule").asText());

        JsonNode emptyLoc = perform(params("date", DATE, "slot", "S3", "sort", "LOCATION_ASC"));
        assertEquals(0, emptyLoc.get("data").get("total").asInt());
        assertEquals(LOCATION_ASC_RULE, emptyLoc.get("data").get("sortRule").asText());

        MvcResult illegal = performRaw(params("date", DATE, "slot", "S3", "sort", "NOT_A_SORT"));
        assertEquals(400, illegal.getResponse().getStatus());
        JsonNode body = JSON.readTree(illegal.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(40001, body.get("code").asInt());
        assertTrue(body.get("data").isNull());
    }

    private JsonNode perform(Map<String, String> queryParams) throws Exception {
        MvcResult result = performRaw(queryParams);
        assertEquals(200, result.getResponse().getStatus());
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private MvcResult performRaw(Map<String, String> queryParams) throws Exception {
        var request = get("/api/v1/search/rooms")
                .header("Authorization", "Bearer " + STUDENT_TOKEN)
                .header(TRACE_HEADER, TRACE_ID)
                .accept(MediaType.APPLICATION_JSON);
        queryParams.forEach(request::param);
        return mockMvc.perform(request).andReturn();
    }

    private static List<String> roomIds(JsonNode items) {
        List<String> ids = new ArrayList<>();
        for (JsonNode item : items) {
            ids.add(item.get("roomId").asText());
        }
        return ids;
    }

    private static Map<String, String> params(String... keyValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static SearchProperties.TokenPrincipal principal(String operatorId, String role) {
        SearchProperties.TokenPrincipal p = new SearchProperties.TokenPrincipal();
        p.setOperatorId(operatorId);
        p.setRole(role);
        return p;
    }

    private static MonitorFrame freshFrame(String roomId, int availableSeats) {
        List<SeatState> seats = new ArrayList<>();
        for (int i = 1; i <= availableSeats; i++) {
            seats.add(new SeatState(String.format("POS-%02d", i), SeatState.AVAILABLE, true));
        }
        return new MonitorFrame(roomId, 1, Instant.now().minusSeconds(5), seats);
    }

    private static RoomEligibility room(String roomId, int floor, String roomNo) {
        String buildingId = roomId.substring(0, roomId.indexOf('-'));
        return new RoomEligibility(roomId, buildingId, buildingId + "楼", floor, roomNo, "公用多媒体",
                RoomEligibility.AVAILABLE, null, false,
                "NTC-1", "RULE-1", DATE + "T08:00:00+08:00", DATE + "T22:00:00+08:00");
    }

    private static class FakeResource implements ResourceQueryPort {
        List<RoomEligibility> items = List.of();
        List<UnavailableScope> scopes = List.of();

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            return new EligibilitySnapshot(items, scopes, "SNAP-TC-C-010");
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            return List.of(
                    new BuildingBrief("J1", "J1楼", "TEACHING"),
                    new BuildingBrief("J2", "J2楼", "TEACHING"));
        }

        @Override
        public Optional<CalendarDay> findCalendarDay(LocalDate date, String traceId) {
            return Optional.of(new CalendarDay(date.toString(), 16, 4, "TEACHING_DAY", true));
        }

        @Override
        public OpeningSlotMapping getOpeningSlotMapping(String traceId) {
            return OpeningSlotMapping.defaults();
        }
    }

    private static class FakeMonitor implements MonitorQueryPort {
        Map<String, MonitorFrame> frames = new HashMap<>();

        @Override
        public Optional<MonitorFrame> getLatestState(String roomId, String traceId) {
            return Optional.ofNullable(frames.get(roomId));
        }
    }

    private static class FakeGovernance implements GovernanceQueryPort {
        Map<String, RestrictionSnapshot> restrictions = new HashMap<>();

        @Override
        public RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId) {
            RestrictionSnapshot snapshot = restrictions.get(roomId);
            if (snapshot != null) {
                return snapshot;
            }
            return new RestrictionSnapshot(roomId, layoutVersion, 1, List.of());
        }
    }
}