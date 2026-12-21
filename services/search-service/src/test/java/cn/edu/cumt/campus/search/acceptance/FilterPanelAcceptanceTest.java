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
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * US-C-002 / TC-C-006 验收用例：多条件组合筛选（教学楼 + 最低空座数）。
 *
 * <p>范围：使用 MockMvc standaloneSetup 串联真实 RoomController → CandidateQueryService →
 * EligibilityPolicy / CandidateSortPolicy / SeatAvailabilityPolicy，上游 A / B / E 端口以内存 Fake 代替，
 * 不访问真实网络、真实 MySQL / Redis。对应设计材料 API-C-T012（IF-C-01，TC-C-006）。</p>
 *
 * <p>场景：单条件（教学楼 / 最低空座数各自生效）、组合条件（逐项同时满足）、无结果（items=[]、total=0、code=0）、
 * 条件调整与重置（清除条件后列表恢复）；recommendableFree=null 按不满足处理。</p>
 *
 * <p>执行记录：见 PR 描述及 mvn test 真实输出；未在共享环境与真实 A/B/E 上执行。</p>
 */
class FilterPanelAcceptanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DATE = "2026-12-17";
    private static final String TRACE_ID = "92256538-b4d3-4b36-a5af-770db548e126";
    private static final String STUDENT_TOKEN = "test-student-token";
    private static final String TRACE_HEADER = "X-Trace-Id";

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
     * 单条件筛选：仅 building → 只返回该教学楼条目（含空座未知条目，因 minFree 未设置不筛空座）；
     * 仅 minFree → 只返回空座数达到阈值的条目，不受教学楼限制。两者都能单独驱动刷新。
     */
    @Test
    void tcC006_singleConditionsTakeEffectIndependently() throws Exception {
        seedRooms();

        // 仅按教学楼筛选（minFree 缺省为 0，不筛空座）。
        JsonNode byBuilding = queryRooms("J1", null);
        assertEquals(0, byBuilding.get("code").asInt());
        JsonNode j1Items = byBuilding.get("data").get("items");
        assertEquals(3, j1Items.size());
        assertEquals(3, byBuilding.get("data").get("total").asInt());
        for (JsonNode item : j1Items) {
            assertEquals("J1", item.get("building").asText(), "教学楼筛选后条目必须都属于 J1");
        }
        // 无监测快照的 J1-308 也出现（minFree=0 不筛未知），recommendableFree 为 null 而非 0。
        JsonNode unknownFree = findItem(j1Items, "J1-308");
        assertTrue(unknownFree.get("recommendableFree").isNull());
        assertEquals("UNKNOWN", unknownFree.get("stale").asText());
        // 教学楼条件已转发给 A（IF-A-01 building 参数），C 不自行猜测楼栋编号。
        assertEquals("J1", resource.calls.get(resource.calls.size() - 1).building());

        // 仅按最低空座数筛选（不传 building）。
        JsonNode byMinFree = queryRooms(null, 5);
        assertEquals(0, byMinFree.get("code").asInt());
        JsonNode minFreeItems = byMinFree.get("data").get("items");
        assertEquals(4, byMinFree.get("data").get("total").asInt());
        assertEquals(4, minFreeItems.size());
        for (JsonNode item : minFreeItems) {
            assertFalse(item.get("recommendableFree").isNull(), "minFree>=1 时未知空座不得通过筛选");
            assertTrue(item.get("recommendableFree").asInt() >= 5, "每条目空座数须 >= 5");
        }
        // J2-101(12)、J1-305(10)、J2-201(6)、J2-202(5) 命中；J1-306(4)、未知的 J1-308 剔除。
        assertEquals(List.of("J2-101", "J1-305", "J2-201", "J2-202"), roomIds(minFreeItems));
    }

    /**
     * 组合条件：building=J1 且 minFree=5 → 每条目同时满足两个条件（逐项核对），
     * 其他楼栋条目与空座不足/未知条目均不出现。
     */
    @Test
    void tcC006_combinedConditionsRequireEveryItemToSatisfyBoth() throws Exception {
        seedRooms();

        JsonNode root = queryRooms("J1", 5);

        assertEquals(0, root.get("code").asInt());
        JsonNode items = root.get("data").get("items");
        assertEquals(1, root.get("data").get("total").asInt());
        assertEquals(1, items.size());
        assertEquals(List.of("J1-305"), roomIds(items));
        for (JsonNode item : items) {
            assertEquals("J1", item.get("building").asText());
            assertTrue(item.get("recommendableFree").asInt() >= 5);
            assertEquals("AVAILABLE", item.get("eligibility").asText());
        }
        // A 调用携带 building 条件；minFree 是 C 侧对可推荐空座数的筛选。
        assertEquals("J1", resource.calls.get(resource.calls.size() - 1).building());
    }

    /**
     * 无结果：组合条件没有任何命中时仍为成功响应，items=[]、total=0、code=0，
     * 分页信息与排序说明保持正常，不报错。
     */
    @Test
    void tcC006_noMatchReturnsEmptyListWithZeroTotalAndSuccessCode() throws Exception {
        seedRooms();

        JsonNode root = queryRoomsWithPage("J2", 100, "FREE_DESC", 1, 20);

        assertEquals(0, root.get("code").asInt());
        JsonNode data = root.get("data");
        assertEquals(0, data.get("items").size());
        assertEquals(0, data.get("total").asInt());
        assertEquals(1, data.get("page").asInt());
        assertEquals(20, data.get("pageSize").asInt());
        assertEquals("可推荐空座数降序；并列按教学楼编码、房间号升序；未知置末", data.get("sortRule").asText());
        assertEquals(TRACE_ID, root.get("traceId").asText());
    }

    /**
     * 条件调整与重置：先按 J2 + minFree=6 收窄，再调整 minFree=1 得到更多条目，
     * 最后清除两个条件（building 不传、minFree=0）恢复完整候选列表；每次刷新结果都与当前条件一致。
     */
    @Test
    void tcC006_adjustingAndClearingConditionsRefreshesListConsistently() throws Exception {
        seedRooms();

        // 收窄：J2 且空座 >= 6 → J2-101(12)、J2-201(6)；J2-202(5) 不足。
        JsonNode narrow = queryRooms("J2", 6);
        assertEquals(2, narrow.get("data").get("total").asInt());
        assertEquals(List.of("J2-101", "J2-201"), roomIds(narrow.get("data").get("items")));

        // 调整阈值：J2 且空座 >= 1 → J2-101(12)、J2-201(6)、J2-202(5) 全部纳入，仍只含 J2。
        JsonNode loosened = queryRooms("J2", 1);
        assertEquals(3, loosened.get("data").get("total").asInt());
        assertEquals(List.of("J2-101", "J2-201", "J2-202"), roomIds(loosened.get("data").get("items")));
        for (JsonNode item : loosened.get("data").get("items")) {
            assertEquals("J2", item.get("building").asText());
            assertTrue(item.get("recommendableFree").asInt() >= 1);
        }

        // 重置：清除 building 与 minFree → 恢复 J1/J2 全部 6 条可推荐候选（含空座未知条目 J1-308，未知置末）。
        JsonNode reset = queryRooms(null, null);
        assertEquals(0, reset.get("code").asInt());
        assertEquals(6, reset.get("data").get("total").asInt());
        JsonNode resetItems = reset.get("data").get("items");
        assertEquals(6, resetItems.size());
        assertEquals(List.of("J2-101", "J1-305", "J2-201", "J2-202", "J1-306", "J1-308"), roomIds(resetItems));
        assertTrue(findItem(resetItems, "J1-308").get("recommendableFree").isNull());
        assertEquals("UNKNOWN", findItem(resetItems, "J1-308").get("stale").asText());
    }

    private void seedRooms() {
        resource.items = List.of(
                room("J1-305", "J1"),
                room("J1-306", "J1"),
                room("J1-308", "J1"),
                room("J2-101", "J2"),
                room("J2-201", "J2"),
                room("J2-202", "J2")
        );
        monitor.frames.put("J1-305", freshFrame("J1-305", 10));
        monitor.frames.put("J1-306", freshFrame("J1-306", 4));
        // J1-308 无监测快照 → 未知 null。
        monitor.frames.put("J2-101", freshFrame("J2-101", 12));
        monitor.frames.put("J2-201", freshFrame("J2-201", 6));
        monitor.frames.put("J2-202", freshFrame("J2-202", 5));
    }

    private JsonNode queryRooms(String building, Integer minFree) throws Exception {
        return queryRoomsWithPage(building, minFree, null, null, null);
    }

    private JsonNode queryRoomsWithPage(String building, Integer minFree, String sort,
                                        Integer page, Integer pageSize) throws Exception {
        var request = get("/api/v1/search/rooms")
                .param("date", DATE)
                .param("slot", "S3")
                .header("Authorization", "Bearer " + STUDENT_TOKEN)
                .header(TRACE_HEADER, TRACE_ID)
                .accept(MediaType.APPLICATION_JSON);
        if (building != null) {
            request.param("building", building);
        }
        if (minFree != null) {
            request.param("minFree", minFree.toString());
        }
        if (sort != null) {
            request.param("sort", sort);
        }
        if (page != null) {
            request.param("page", page.toString());
        }
        if (pageSize != null) {
            request.param("pageSize", pageSize.toString());
        }
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static List<String> roomIds(JsonNode items) {
        List<String> ids = new ArrayList<>();
        for (JsonNode item : items) {
            ids.add(item.get("roomId").asText());
        }
        return ids;
    }

    private static JsonNode findItem(JsonNode items, String roomId) {
        for (JsonNode item : items) {
            if (roomId.equals(item.get("roomId").asText())) {
                return item;
            }
        }
        throw new AssertionError("未找到条目: " + roomId);
    }

    private static SearchProperties.TokenPrincipal principal(String operatorId, String role) {
        SearchProperties.TokenPrincipal p = new SearchProperties.TokenPrincipal();
        p.setOperatorId(operatorId);
        p.setRole(role);
        return p;
    }

    private static RoomEligibility room(String roomId, String building) {
        int floor = Character.getNumericValue(roomId.charAt(roomId.length() - 3));
        String roomNo = roomId.substring(roomId.indexOf('-') + 1);
        return new RoomEligibility(roomId, building, building + "楼", floor, roomNo, "公用多媒体",
                RoomEligibility.AVAILABLE, null, false,
                "NTC-1", "RULE-1", DATE + "T08:00:00+08:00", DATE + "T22:00:00+08:00");
    }

    private static MonitorFrame freshFrame(String roomId, int available) {
        List<SeatState> seats = new ArrayList<>();
        for (int i = 0; i < available; i++) {
            seats.add(new SeatState("POS-" + i, SeatState.AVAILABLE, true));
        }
        seats.add(new SeatState("POS-OCC", SeatState.OCCUPIED, true));
        return new MonitorFrame(roomId, 1, Instant.now().minusSeconds(5), seats);
    }

    private static class FakeResource implements ResourceQueryPort {
        List<RoomEligibility> items = List.of();
        List<UnavailableScope> scopes = List.of();
        List<Call> calls = new ArrayList<>();

        record Call(LocalDate date, String slot, String building) {
        }

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            calls.add(new Call(date, slot, building));
            List<RoomEligibility> matched = new ArrayList<>();
            for (RoomEligibility room : items) {
                if (building == null || building.isBlank() || building.equals(room.buildingId())) {
                    matched.add(room);
                }
            }
            return new EligibilitySnapshot(matched, scopes, "SNAP-1");
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            return List.of(new BuildingBrief("J1", "J1楼", "TEACHING"),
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
        @Override
        public RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId) {
            return new RestrictionSnapshot(roomId, layoutVersion, 1, List.of());
        }
    }
}
