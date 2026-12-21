package cn.edu.cumt.campus.search.acceptance;

import cn.edu.cumt.campus.search.api.GlobalExceptionHandler;
import cn.edu.cumt.campus.search.api.RoomController;
import cn.edu.cumt.campus.search.application.CandidateQueryService;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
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
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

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
 * US-C-001 验收用例：TC-C-001（A 二态资格过滤）、TC-C-002（临时关闭过滤）、TC-C-004（跨时段过滤）。
 *
 * <p>范围：使用 MockMvc standaloneSetup 串联真实 RoomController → CandidateQueryService →
 * EligibilityPolicy / SlotPolicy / SeatAvailabilityPolicy，上游 A / B / E 端口以内存 Fake 代替，
 * 不访问真实网络、真实 MySQL / Redis，也不覆盖前端“点选时提示不可自习，禁止跳转”的交互。
 * 对应设计材料 API-C-T008（IF-C-01，TC-C-001、TC-C-002）与 API-C-T009（IF-C-01，TC-C-004）。</p>
 *
 * <p>执行记录：见 PR 描述及 mvn test 真实输出；未在共享环境与真实 A/B/E 上执行。</p>
 */
class AnnouncementEligibilityAcceptanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DATE = "2026-12-17";
    private static final String CUSTOM_DATE = "2026-12-18";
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
        rebuildMockMvc(controller);
    }

    private void rebuildMockMvc(RoomController controller) {
        ObjectMapper webMapper = JSON.copy();
        webMapper.registerModule(new JavaTimeModule());
        webMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(webMapper))
                .addFilters(new SimpleBearerAuthFilter(properties, JSON))
                .build();
    }

    private void useResourceMapping(OpeningSlotMapping mapping) {
        resource.mapping = mapping;
        CandidateQueryService service = new CandidateQueryService(resource, monitor, governance, properties,
                new InMemoryProjectionCacheFactory());
        RoomController controller = new RoomController(service, new UserRateLimiter(properties));
        rebuildMockMvc(controller);
    }

    /**
     * TC-C-001：无有效公告（NO_NOTICE）与过期公告（EXPIRED）由 A 判定 UNAVAILABLE 并过滤；
     * 返回条目 eligibility 仅为 AVAILABLE，不出现第三态。
     */
    @Test
    void tcC001_unavailableRoomsFromNoNoticeOrExpiredAreFilteredAndOnlyAvailableReturned() throws Exception {
        resource.items = List.of(
                room("J1-305", "J1", "公用多媒体", RoomEligibility.AVAILABLE, null, false),
                room("J1-306", "J1", "公用多媒体", RoomEligibility.UNAVAILABLE, "NO_NOTICE", false),
                room("J1-307", "J1", "公用多媒体", RoomEligibility.UNAVAILABLE, "EXPIRED", false)
        );
        monitor.frames.put("J1-305", freshFrame("J1-305", 12));

        JsonNode root = queryRooms("S3");

        assertEquals(0, root.get("code").asInt());
        JsonNode items = root.get("data").get("items");
        assertEquals(1, items.size());
        assertEquals("J1-305", items.get(0).get("roomId").asText());
        assertEquals("AVAILABLE", items.get(0).get("eligibility").asText());
        assertEquals(1, root.get("data").get("total").asInt());

        for (JsonNode item : items) {
            assertEquals("AVAILABLE", item.get("eligibility").asText(),
                    "IF-C-01 返回条目的 eligibility 只能是 AVAILABLE");
            assertEquals("S3-S4", item.get("noticeSlot").asText());
            assertFalse("J1-306".equals(item.get("roomId").asText()));
            assertFalse("J1-307".equals(item.get("roomId").asText()));
        }
        assertTrue(resource.calls.size() == 1, "单次查询应只读取一次 A 整段清单");
        assertEquals("S3", resource.calls.get(0).slot());
        assertEquals("2026-12-17", resource.calls.get(0).date().toString());
    }

    /**
     * TC-C-002：A 虽给出 eligibility=AVAILABLE，但 temporarilyClosed=true 的教室必须剔除。
     */
    @Test
    void tcC002_temporarilyClosedRoomIsExcludedEvenWhenEligibilityAvailable() throws Exception {
        resource.items = List.of(
                room("J1-305", "J1", "公用多媒体", RoomEligibility.AVAILABLE, null, true),
                room("J1-306", "J1", "公用多媒体", RoomEligibility.AVAILABLE, null, false)
        );
        monitor.frames.put("J1-306", freshFrame("J1-306", 8));

        JsonNode root = queryRooms("S3");

        assertEquals(0, root.get("code").asInt());
        JsonNode items = root.get("data").get("items");
        assertEquals(1, items.size());
        assertEquals("J1-306", items.get(0).get("roomId").asText());
        assertEquals("AVAILABLE", items.get(0).get("eligibility").asText());
    }

    /**
     * TC-C-002 / FR-C-004：A 返回的范围级来源失败（unavailableScopes）范围不出现推荐条目，
     * 且该范围在响应中逐字段原样透传；其余范围正常展示。
     */
    @Test
    void unavailableScopeRangeIsNotRecommendedAndIsPassedThroughVerbatim() throws Exception {
        resource.items = List.of(
                room("J1-305", "J1", "公用多媒体", RoomEligibility.AVAILABLE, null, false),
                room("J2-201", "J2", "自习室", RoomEligibility.AVAILABLE, null, false),
                room("J2-202", "J2", "自习室", RoomEligibility.AVAILABLE, null, false)
        );
        resource.scopes = List.of(
                new UnavailableScope("C1", "J2", "自习室", LocalDate.parse(DATE), "3-4", "SOURCE_UNAVAILABLE")
        );
        monitor.frames.put("J1-305", freshFrame("J1-305", 5));
        monitor.frames.put("J2-201", freshFrame("J2-201", 5));
        monitor.frames.put("J2-202", freshFrame("J2-202", 5));

        JsonNode root = queryRooms("S3");

        assertEquals(0, root.get("code").asInt());
        JsonNode items = root.get("data").get("items");
        assertEquals(1, items.size());
        assertEquals("J1-305", items.get(0).get("roomId").asText());

        JsonNode scopes = root.get("data").get("unavailableScopes");
        assertEquals(1, scopes.size());
        JsonNode scope = scopes.get(0);
        assertEquals("C1", scope.get("campus").asText());
        assertEquals("J2", scope.get("buildingId").asText());
        assertEquals("自习室", scope.get("venueCategory").asText());
        assertEquals("2026-12-17", scope.get("date").asText());
        assertEquals("3-4", scope.get("periodPair").asText());
        assertEquals("SOURCE_UNAVAILABLE", scope.get("reason").asText());
    }

    /**
     * TC-C-004：查询 S3 只读取 S3 所属双节段 3-4 的整段公告清单；查询 S5 时重新读取 5-6 清单，
     * 不复用 S3 结果，也不出现其他时段教室。
     */
    @Test
    void tcC004_queriesReadWholeMatchedPeriodPairAndNeverReuseAnotherSlotsList() throws Exception {
        resource.itemsBySlot.put("S3", List.of(
                room("J1-305", "J1", "公用多媒体", RoomEligibility.AVAILABLE, null, false),
                room("J1-306", "J1", "公用多媒体", RoomEligibility.UNAVAILABLE, "NOT_LISTED", false)
        ));
        resource.itemsBySlot.put("S4", resource.itemsBySlot.get("S3"));
        resource.itemsBySlot.put("S5", List.of(
                room("J2-201", "J2", "自习室", RoomEligibility.AVAILABLE, null, false),
                room("J2-202", "J2", "自习室", RoomEligibility.UNAVAILABLE, "NOT_LISTED", false)
        ));
        monitor.frames.put("J1-305", freshFrame("J1-305", 6));
        monitor.frames.put("J2-201", freshFrame("J2-201", 9));

        JsonNode s3 = queryRooms("S3");
        JsonNode s3Items = s3.get("data").get("items");
        assertEquals(1, s3Items.size());
        assertEquals("J1-305", s3Items.get(0).get("roomId").asText());
        assertEquals("S3-S4", s3Items.get(0).get("noticeSlot").asText());
        assertEquals(1, resource.calls.size());
        assertEquals("S3", resource.calls.get(0).slot());
        assertEquals(DATE, resource.calls.get(0).date().toString());

        // 查询 S4 仍读取 3-4 整段清单，不出现 5-6 时段教室。
        JsonNode s4 = queryRooms("S4");
        assertEquals(1, s4.get("data").get("items").size());
        assertEquals("J1-305", s4.get("data").get("items").get(0).get("roomId").asText());
        assertEquals("S3-S4", s4.get("data").get("items").get(0).get("noticeSlot").asText());
        assertEquals(2, resource.calls.size());
        assertEquals("S4", resource.calls.get(1).slot());

        // 查询 S5 重新读取 5-6 清单，不复用 S3/S4 的清单。
        JsonNode s5 = queryRooms("S5");
        JsonNode s5Items = s5.get("data").get("items");
        assertEquals(1, s5Items.size());
        assertEquals("J2-201", s5Items.get(0).get("roomId").asText());
        assertEquals("S5-S6", s5Items.get(0).get("noticeSlot").asText());
        assertEquals(3, resource.calls.size());
        assertEquals("S5", resource.calls.get(2).slot());
        for (JsonNode item : s5Items) {
            assertFalse("J1-305".equals(item.get("roomId").asText()), "S5 查询不应出现 3-4 时段教室");
        }
    }

    /**
     * slot 映射边界：A 规则返回默认双节段映射时，首尾单节 S1 归 1-2、S10 归 9-10；
     * A 规则给出自定义映射（S3 → 1-2）时，公告适用时段与范围级不可用过滤均按规则映射口径执行，
     * 不得混用默认映射。
     */
    @Test
    void slotMappingBoundaryFollowsRuleMappingForNoticeSlotAndScopeFiltering() throws Exception {
        resource.mapping = OpeningSlotMapping.defaults();
        resource.items = List.of(
                room("J1-305", "J1", "公用多媒体", RoomEligibility.AVAILABLE, null, false)
        );
        monitor.frames.put("J1-305", freshFrame("J1-305", 4));

        JsonNode first = queryRooms("S1");
        assertEquals("S1-S2", first.get("data").get("items").get(0).get("noticeSlot").asText());
        JsonNode last = queryRooms("S10");
        assertEquals("S9-S10", last.get("data").get("items").get(0).get("noticeSlot").asText());

        // A 规则自定义映射：S3 归入 1-2；范围级不可用范围的 periodPair 为 1-2，须按规则映射剔除 J1 公用多媒体。
        useResourceMapping(new OpeningSlotMapping(Map.of("S3", "1-2", "S4", "1-2")));
        resource.scopes = List.of(
                new UnavailableScope("C1", "J1", "公用多媒体", LocalDate.parse(CUSTOM_DATE), "1-2", "SOURCE_UNAVAILABLE")
        );
        JsonNode custom = queryRoomsWithDate(CUSTOM_DATE, "S3");
        assertEquals(0, custom.get("data").get("items").size());
        assertEquals(1, custom.get("data").get("unavailableScopes").size());
        assertEquals("1-2", custom.get("data").get("unavailableScopes").get(0).get("periodPair").asText());
    }

    private JsonNode queryRooms(String slot) throws Exception {
        return queryRoomsWithDate(DATE, slot);
    }

    private JsonNode queryRoomsWithDate(String date, String slot) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", date)
                        .param("slot", slot)
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header(TRACE_HEADER, TRACE_ID)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static SearchProperties.TokenPrincipal principal(String operatorId, String role) {
        SearchProperties.TokenPrincipal p = new SearchProperties.TokenPrincipal();
        p.setOperatorId(operatorId);
        p.setRole(role);
        return p;
    }

    private static RoomEligibility room(String roomId, String building, String category,
                                        String eligibility, String reason, boolean temporarilyClosed) {
        int floor = Character.getNumericValue(roomId.charAt(roomId.length() - 3));
        String roomNo = roomId.substring(roomId.indexOf('-') + 1);
        return new RoomEligibility(roomId, building, building + "楼", floor, roomNo, category,
                eligibility, reason, temporarilyClosed,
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
        Map<String, List<RoomEligibility>> itemsBySlot = new HashMap<>();
        OpeningSlotMapping mapping = OpeningSlotMapping.defaults();
        List<Call> calls = new ArrayList<>();

        record Call(LocalDate date, String slot, String building) {
        }

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            calls.add(new Call(date, slot, building));
            List<RoomEligibility> matched = itemsBySlot.getOrDefault(slot, items);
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
            return mapping;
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
