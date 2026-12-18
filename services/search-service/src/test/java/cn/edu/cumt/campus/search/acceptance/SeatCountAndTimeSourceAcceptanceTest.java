package cn.edu.cumt.campus.search.acceptance;

import cn.edu.cumt.campus.search.api.GlobalExceptionHandler;
import cn.edu.cumt.campus.search.api.RoomController;
import cn.edu.cumt.campus.search.application.CandidateQueryService;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionItem;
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
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * US-C-003 / TC-C-003 / TC-C-005 验收用例：四态混合计数与监测时间同源展示。
 *
 * <p>范围：MockMvc standaloneSetup 串联真实 RoomController → CandidateQueryService →
 * EligibilityPolicy / SeatAvailabilityPolicy / CandidateSortPolicy，上游 A / B / E 端口以内存 Fake 代替，
 * 不访问真实网络、真实 MySQL / Redis。对应设计材料 API-C-T010（TC-C-003）、API-C-T011（TC-C-005）。</p>
 *
 * <p>场景：四态混合且含 E 暂停推荐时只计 B 有效且 AVAILABLE、E 未暂停的座位，并与同快照明细对账；
 * recommendableFree=0（确定值）与 null（未知）区分；监测过期保留 B 原 captureTime 且空座为 null；
 * 无快照/时间缺失为 UNKNOWN 且不折算 0；minFree≥1 筛除未知与过期条目；latestCaptureTime 与 B 快照同源，
 * 读取缓存不刷新采集时间。</p>
 *
 * <p>执行记录：见 PR 描述及 mvn test 真实输出；真实 A/B/E 联调与前端卡片渲染未执行。</p>
 */
class SeatCountAndTimeSourceAcceptanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DATE = "2026-12-17";
    private static final String TRACE_ID = "0e2c8a13-6c1f-4e77-9f2a-2f3d5f8a9b01";
    private static final String STUDENT_TOKEN = "test-student-token";
    private static final String TRACE_HEADER = "X-Trace-Id";
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    /** 统一有效期 T（默认 90 秒，见校园规则 R9）。 */
    private static final int FRESH_THRESHOLD_SECONDS = 90;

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
        properties.getMonitor().setFreshThresholdSeconds(FRESH_THRESHOLD_SECONDS);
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
     * TC-C-003：四态混合且含 E 暂停推荐时，recommendableFree 仅计 B 有效且 AVAILABLE、
     * E 未暂停推荐的座位；受限座位与无效/占座/预约/未知座位均不计数，并与同快照明细对账一致。
     */
    @Test
    void tcC003_fourStateMixedWithRestrictionsCountsOnlyValidAvailableUnrestrictedSeats() throws Exception {
        String roomId = "J1-301";
        resource.items = List.of(room(roomId));
        List<SeatState> seats = new ArrayList<>();
        // 6 个有效且 AVAILABLE：其中 POS-01、POS-02 被 E 暂停推荐，只剩 4 个可推荐。
        for (int i = 1; i <= 6; i++) {
            seats.add(new SeatState(String.format("POS-0%d", i), SeatState.AVAILABLE, true));
        }
        // 其余四态：占座、预约占用、未知、以及 valid=false 的 AVAILABLE，均不得计数。
        seats.add(new SeatState("POS-07", SeatState.OCCUPIED, true));
        seats.add(new SeatState("POS-08", SeatState.OCCUPIED, true));
        seats.add(new SeatState("POS-09", SeatState.RESERVED_BY_ITEM, true));
        seats.add(new SeatState("POS-10", SeatState.UNKNOWN, true));
        seats.add(new SeatState("POS-11", SeatState.AVAILABLE, false));
        Instant capture = Instant.now().minusSeconds(5);
        MonitorFrame frame = new MonitorFrame(roomId, 2, capture, seats);
        monitor.frames.put(roomId, frame);
        governance.restrictions.put(roomId, new RestrictionSnapshot(roomId, 2, 7, List.of(
                new RestrictionItem("POS-01", true, "考试占用"),
                new RestrictionItem("POS-02", true, "考试占用"),
                new RestrictionItem("POS-03", false, "已恢复")
        )));

        JsonNode root = queryRooms(null, null);
        assertEquals(0, root.get("code").asInt());
        JsonNode items = root.get("data").get("items");
        assertEquals(1, items.size());
        JsonNode item = items.get(0);
        assertEquals(roomId, item.get("roomId").asText());
        assertEquals("AVAILABLE", item.get("eligibility").asText());
        assertEquals("S3-S4", item.get("noticeSlot").asText());
        assertEquals("FRESH", item.get("stale").asText());
        // 与同快照明细对账：逐座重算必须与接口返回值一致。
        int expected = expectedRecommendableFree(frame, governance.restrictions.get(roomId));
        assertEquals(4, expected, "同快照明细对账：6 个有效 AVAILABLE − 2 个 E 受限 = 4");
        assertEquals(expected, item.get("recommendableFree").asInt());
        // 采集时间与 B 快照同源。
        assertEquals(capture, OffsetDateTime.parse(item.get("latestCaptureTime").asText()).toInstant());
    }

    /**
     * TC-C-003 补充：有效座位但全部占座时 recommendableFree=0 且 stale=FRESH；
     * 0 是确定值，与未知（null）区分，不被当作未知筛除。
     */
    @Test
    void tcC003_knownZeroSeatsIsFreshAndDistinctFromUnknown() throws Exception {
        String roomId = "J1-302";
        resource.items = List.of(room(roomId));
        List<SeatState> seats = List.of(
                new SeatState("POS-01", SeatState.OCCUPIED, true),
                new SeatState("POS-02", SeatState.RESERVED_BY_ITEM, true));
        MonitorFrame frame = new MonitorFrame(roomId, 1, Instant.now().minusSeconds(10), seats);
        monitor.frames.put(roomId, frame);

        JsonNode root = queryRooms(null, null);
        JsonNode item = root.get("data").get("items").get(0);
        assertEquals("FRESH", item.get("stale").asText());
        assertEquals(0, item.get("recommendableFree").asInt());
        assertTrue(!item.get("recommendableFree").isNull(), "确定 0 必须输出为整数 0，而非 null");
        assertEquals(frame.captureTime(), OffsetDateTime.parse(item.get("latestCaptureTime").asText()).toInstant());
        // 已知 0 仍属于可判定结果；minFree=1 时按不足筛除。
        JsonNode filtered = queryRooms(null, 1);
        assertEquals(0, filtered.get("data").get("items").size());
        assertEquals(0, filtered.get("data").get("total").asInt());
    }

    /**
     * TC-C-005：监测过期与缺失样例 → stale=EXPIRED 或 UNKNOWN，recommendableFree=null 且不折算为 0；
     * 过期条目保留 B 原 captureTime；minFree≥1 时未知/过期条目被筛除，minFree=0 时保留并置末。
     */
    @Test
    void tcC005_expiredAndMissingSnapshotsYieldNullFreeAndAreFilteredByMinFree() throws Exception {
        String expiredRoom = "J1-303";
        String missingRoom = "J1-304";
        resource.items = List.of(room(expiredRoom), room(missingRoom));
        // 过期：年龄 95s > T=90s。
        Instant expiredCapture = Instant.now().minusSeconds(95);
        monitor.frames.put(expiredRoom, new MonitorFrame(expiredRoom, 1, expiredCapture, List.of(
                new SeatState("POS-01", SeatState.AVAILABLE, true),
                new SeatState("POS-02", SeatState.AVAILABLE, true))));
        // 缺失：J1-304 无 B 快照（IF-B-02 404 → Optional.empty）。

        JsonNode all = queryRooms(null, null);
        assertEquals(0, all.get("code").asInt());
        JsonNode items = all.get("data").get("items");
        assertEquals(2, items.size());

        JsonNode expiredItem = findItem(items, expiredRoom);
        assertEquals("EXPIRED", expiredItem.get("stale").asText());
        assertTrue(expiredItem.get("recommendableFree").isNull(), "过期不得折算为 0");
        assertEquals(expiredCapture,
                OffsetDateTime.parse(expiredItem.get("latestCaptureTime").asText()).toInstant(),
                "过期仍保留 B 原采集时间用于展示");

        JsonNode missingItem = findItem(items, missingRoom);
        assertEquals("UNKNOWN", missingItem.get("stale").asText());
        assertTrue(missingItem.get("recommendableFree").isNull(), "缺失不得折算为 0");
        assertTrue(missingItem.get("latestCaptureTime").isNull(), "无有效记录时不输出默认时间");

        // 缺失值统一置末：两条未知条目都排在可判定条目之后（此处无可判定条目，仅核对均为 null）。
        // minFree≥1：未知与过期条目均按不满足筛除。
        JsonNode filtered = queryRooms(null, 1);
        assertEquals(0, filtered.get("code").asInt());
        assertEquals(0, filtered.get("data").get("items").size());
        assertEquals(0, filtered.get("data").get("total").asInt());
    }

    /**
     * TC-C-005 补充：captureTime 缺失样例 → stale=UNKNOWN、latestCaptureTime=null、recommendableFree=null。
     */
    @Test
    void tcC005_missingCaptureTimeIsUnknownWithNoTime() throws Exception {
        String roomId = "J1-305";
        resource.items = List.of(room(roomId));
        monitor.frames.put(roomId, new MonitorFrame(roomId, 1, null, List.of(
                new SeatState("POS-01", SeatState.AVAILABLE, true))));

        JsonNode root = queryRooms(null, null);
        JsonNode item = root.get("data").get("items").get(0);
        assertEquals("UNKNOWN", item.get("stale").asText());
        assertTrue(item.get("latestCaptureTime").isNull());
        assertTrue(item.get("recommendableFree").isNull());
    }

    /**
     * TC-C-005：latestCaptureTime 必须取自 B 快照同源 captureTime，且读取缓存/重复刷新
     * 不得刷新该采集时间（SYS-BR-07、FR-C-005）。
     */
    @Test
    void tcC005_latestCaptureTimeStaysSameAsBSnapshotAcrossRepeatedQueries() throws Exception {
        String roomId = "J1-306";
        resource.items = List.of(room(roomId));
        Instant capture = Instant.now().minusSeconds(12);
        monitor.frames.put(roomId, new MonitorFrame(roomId, 1, capture, List.of(
                new SeatState("POS-01", SeatState.AVAILABLE, true),
                new SeatState("POS-02", SeatState.AVAILABLE, true))));

        JsonNode first = queryRooms(null, null);
        assertEquals(0, first.get("code").asInt());
        JsonNode firstItem = first.get("data").get("items").get(0);
        OffsetDateTime expectedTime = capture.atZone(CAMPUS_ZONE).toOffsetDateTime();
        assertEquals(expectedTime,
                OffsetDateTime.parse(firstItem.get("latestCaptureTime").asText()),
                "采集时间直接取 B 快照 captureTime（与 D 同源）");
        assertEquals("FRESH", firstItem.get("stale").asText());
        assertEquals(2, firstItem.get("recommendableFree").asInt());
        int monitorCallsAfterFirst = monitor.calls;

        // 第二次刷新（调整 minFree 触发列表刷新）：命中缓存，不重复访问 B，且采集时间不变。
        JsonNode second = queryRooms(null, 2);
        JsonNode secondItem = second.get("data").get("items").get(0);
        assertEquals(expectedTime, OffsetDateTime.parse(secondItem.get("latestCaptureTime").asText()),
                "读取缓存不得刷新 B 的采集时间");
        assertEquals("FRESH", secondItem.get("stale").asText());
        assertEquals(2, secondItem.get("recommendableFree").asInt());
        assertEquals(monitorCallsAfterFirst, monitor.calls,
                "热点查询缓存命中后不再重复访问 B，采集时间来自同一份 B 快照");
    }

    private JsonNode queryRooms(String building, Integer minFree) throws Exception {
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
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /**
     * 逐座重算可推荐空座（独立于生产代码 Policy，用于与接口返回值对账）。
     */
    private static int expectedRecommendableFree(MonitorFrame frame, RestrictionSnapshot restrictions) {
        Map<String, Boolean> restricted = new HashMap<>();
        restrictions.items().forEach(r -> restricted.put(r.posId(), r.restricted()));
        int count = 0;
        for (SeatState seat : frame.seats()) {
            if (seat.valid()
                    && SeatState.AVAILABLE.equals(seat.state())
                    && Boolean.TRUE.equals(restricted.getOrDefault(seat.posId(), false)) == false) {
                count++;
            }
        }
        return count;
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

    private static RoomEligibility room(String roomId) {
        int floor = Character.getNumericValue(roomId.charAt(roomId.length() - 3));
        String roomNo = roomId.substring(roomId.indexOf('-') + 1);
        return new RoomEligibility(roomId, "J1", "J1楼", floor, roomNo, "公用多媒体",
                RoomEligibility.AVAILABLE, null, false,
                "NTC-1", "RULE-1", DATE + "T08:00:00+08:00", DATE + "T22:00:00+08:00");
    }

    private static class FakeResource implements ResourceQueryPort {
        List<RoomEligibility> items = List.of();
        List<UnavailableScope> scopes = List.of();

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            return new EligibilitySnapshot(items, scopes, "SNAP-US-C-003");
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            return List.of(new BuildingBrief("J1", "J1楼", "TEACHING"));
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
        int calls;

        @Override
        public Optional<MonitorFrame> getLatestState(String roomId, String traceId) {
            calls++;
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
            assertNotNull(layoutVersion);
            return new RestrictionSnapshot(roomId, layoutVersion, 1, List.of());
        }
    }
}
