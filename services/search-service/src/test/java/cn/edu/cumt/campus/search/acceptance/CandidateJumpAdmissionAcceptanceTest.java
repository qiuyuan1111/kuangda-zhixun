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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * US-C-004 / TC-C-007 验收用例：可用候选跳转详情与非空闲教室禁入（C 侧可验证部分）。
 *
 * <p>范围：MockMvc standaloneSetup 串联真实 RoomController → CandidateQueryService →
 * EligibilityPolicy / SeatAvailabilityPolicy / CandidateSortPolicy，上游 A / B / E 端口以内存 Fake 代替，
 * 不访问真实网络、真实 MySQL / Redis。对应设计材料 API-C-T077。</p>
 *
 * <p>已覆盖（C 侧）：候选列表只返回 A 判定 AVAILABLE 的教室，跳转所需的 roomId/date/slot 上下文
 * 与请求、A 资格投影一致；A 判定 UNAVAILABLE / 临时关闭 / unavailableScopes 范围内的教室即使 B 监测
 * 仍为有效可用也绝不进入列表（无跳转入口数据依据）；参数缺失或伪造（非法 date/slot、不支持时段、
 * 楼栋不存在）返回 40001/40401 且 data=null、不读取 A 资格清单；携带写语义 query 参数不改变只读结果。</p>
 *
 * <p>未执行（属前端 / 网关 / 模块 D，本模块无法本地验证）：前端卡片对不可用教室禁用跳转入口；
 * D IF-D-01 直链请求对不可用教室返回 40302 且不返回座位与人数；带写语义参数/写方法返回 40301 与
 * 准入审计 100% 留痕（C 侧无持久化与对应 event_type，归属待组长确认）；真实 A/B/D 联调与前端页面 302 跳转。</p>
 */
class CandidateJumpAdmissionAcceptanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DATE = "2026-12-17";
    private static final String TRACE_ID = "6e1f9b2a-4c3d-4e5f-8a7b-9c0d1e2f3a4b";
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
     * TC-C-007：可用教室具备一致的跳转上下文（roomId/date/slot）。
     * 列表仅包含 A 判定 AVAILABLE 且不落入 unavailableScopes 的教室；每条 item 的 eligibility=AVAILABLE、
     * noticeSlot 与查询时段所属双节段一致；查询 date/slot 原样透传给 A IF-A-01。
     */
    @Test
    void tcC007_eligibleRoomsCarryConsistentJumpContext() throws Exception {
        resource.items = List.of(
                room("J1-301", RoomEligibility.AVAILABLE, false),
                room("J1-302", RoomEligibility.AVAILABLE, false),
                room("J1-303", RoomEligibility.UNAVAILABLE, false),
                room("J1-304", RoomEligibility.AVAILABLE, true),
                room("J2-201", RoomEligibility.AVAILABLE, false));
        resource.scopes = List.of(new UnavailableScope(
                "CUMT", "J2", "公用多媒体", LocalDate.parse(DATE), "3-4", "SOURCE_UNAVAILABLE"));
        monitor.frames.put("J1-301", freshFrame("J1-301", 3));
        monitor.frames.put("J1-302", freshFrame("J1-302", 1));
        monitor.frames.put("J1-303", freshFrame("J1-303", 5));
        monitor.frames.put("J1-304", freshFrame("J1-304", 5));
        monitor.frames.put("J2-201", freshFrame("J2-201", 5));

        JsonNode root = perform(params("date", DATE, "slot", "S3"));
        assertEquals(0, root.get("code").asInt());
        JsonNode data = root.get("data");
        JsonNode items = data.get("items");
        assertEquals(2, items.size());
        assertEquals(2, data.get("total").asInt());

        List<String> jumpableRoomIds = new ArrayList<>();
        for (JsonNode item : items) {
            String roomId = item.get("roomId").asText();
            jumpableRoomIds.add(roomId);
            // 跳转入口仅对 A 判定可用的候选启用：列表条目 eligibility 必须为 AVAILABLE。
            assertEquals(RoomEligibility.AVAILABLE, item.get("eligibility").asText());
            // 查询时段所属双节段：S3 → 3-4 → 展示口径 S3-S4，D 复核时保持一致。
            assertEquals("S3-S4", item.get("noticeSlot").asText());
            assertTrue(roomId.equals("J1-301") || roomId.equals("J1-302"),
                    "仅 A 判定可用且不在 unavailableScopes 的教室可进入可跳转列表");
        }
        assertFalse(jumpableRoomIds.contains("J1-303"), "A 判定 UNAVAILABLE 不得出现");
        assertFalse(jumpableRoomIds.contains("J1-304"), "临时关闭不得出现");
        assertFalse(jumpableRoomIds.contains("J2-201"), "不可用范围（unavailableScopes）内不得出现");
        // 查询上下文原样透传给 A：与候选列表、跳转参数同源。
        assertEquals(LocalDate.parse(DATE), resource.lastDate);
        assertEquals("S3", resource.lastSlot);
        org.junit.jupiter.api.Assertions.assertNull(resource.lastBuilding);
    }

    /**
     * TC-C-007：A 判定不可用/临时关闭的教室即便 B 仍有有效且空闲的监测，也绝不进入列表，
     * 不得用监测结果覆盖 A 的禁用结论（FR-C-001/FR-C-004、SYS-BR-12）。
     */
    @Test
    void tcC007_unavailableRoomsNeverEnterListEvenWithFreshMonitor() throws Exception {
        resource.items = List.of(
                room("J1-401", RoomEligibility.UNAVAILABLE, false),
                room("J1-402", RoomEligibility.AVAILABLE, true),
                room("J1-403", RoomEligibility.AVAILABLE, false));
        // 监测侧对三间教室都给出 FRESH 且全部 AVAILABLE 的座位快照。
        monitor.frames.put("J1-401", freshFrame("J1-401", 8));
        monitor.frames.put("J1-402", freshFrame("J1-402", 8));
        monitor.frames.put("J1-403", freshFrame("J1-403", 4));

        JsonNode root = perform(params("date", DATE, "slot", "S3"));
        assertEquals(0, root.get("code").asInt());
        JsonNode items = root.get("data").get("items");
        assertEquals(1, items.size());
        assertEquals("J1-403", items.get(0).get("roomId").asText());
        assertEquals(1, root.get("data").get("total").asInt());
        for (JsonNode item : items) {
            assertFalse("J1-401".equals(item.get("roomId").asText()), "A 不可用教室不得返回");
            assertFalse("J1-402".equals(item.get("roomId").asText()), "A 临时关闭教室不得返回");
            assertEquals(RoomEligibility.AVAILABLE, item.get("eligibility").asText());
        }
    }

    /**
     * TC-C-007：参数缺失或伪造返回 40001 / 40401 且 data=null，不返回任何候选或座位信息，
     * 并且参数非法时不会读取 A 资格清单（无可用教室数据可用于跳转）。
     */
    @Test
    void tcC007_missingOrForgedQueryParamsYield40001WithoutCandidateData() throws Exception {
        resource.items = List.of(room("J1-501", RoomEligibility.AVAILABLE, false));
        monitor.frames.put("J1-501", freshFrame("J1-501", 3));

        List<Map<String, String>> badRequests = List.of(
                params("slot", "S3"),                                   // 缺少必需 date
                params("date", DATE),                                   // 缺少必需 slot
                params("date", "2026-02-30", "slot", "S3"),             // 伪造日期
                params("date", DATE, "slot", "S13"),                    // 伪造时段编号
                // S11 符合 module-c.yaml slot pattern（S1~S12），但双节段映射以 A 规则为准；
                // 默认/本用例 A 规则未定义 S11 双节段时 C 不得猜测，返回 40001（口径待组长确认）。
                params("date", DATE, "slot", "S11"),                    // 规则未定义双节段，不得猜测
                params("date", DATE, "slot", "S3", "minFree", "201"),   // 越界 minFree
                params("date", DATE, "slot", "S3", "page", "0"));       // 非法分页

        for (Map<String, String> request : badRequests) {
            MvcResult result = performRaw(request);
            assertEquals(400, result.getResponse().getStatus(), "参数非法应返回 400: " + request);
            JsonNode body = JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
            assertEquals(40001, body.get("code").asInt(), "参数非法应返回 40001: " + request);
            assertTrue(body.get("data").isNull(), "错误响应 data 必须为 null，不返回候选数据");
            assertFalse(body.toString().contains("J1-501"), "错误响应不得泄露候选教室数据");
        }
        // 伪造楼栋（不在 A 楼栋清单）按契约返回 40401，不返回候选数据。
        MvcResult forgedBuilding = performRaw(params(
                "date", DATE, "slot", "S3", "building", "FORGED"));
        assertEquals(404, forgedBuilding.getResponse().getStatus());
        JsonNode forgedBody = JSON.readTree(forgedBuilding.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(40401, forgedBody.get("code").asInt());
        assertTrue(forgedBody.get("data").isNull());
        // 上述非法请求均未进入资格清单读取，不可能产生可跳转候选。
        assertEquals(0, resource.eligibilityCalls, "参数非法时不得读取 A 资格清单");
    }

    /**
     * TC-C-007（C 侧只读性）：GET 查询携带写语义 query 参数不会改变只读结果或触发额外上游读取；
     * 写方法（POST/PUT/PATCH/DELETE）拒绝与写参数 40301、审计留痕由网关/D 负责，本地未执行。
     */
    @Test
    void tcC007_writeSemanticQueryParamsDoNotMutateReadModel() throws Exception {
        resource.items = List.of(room("J1-601", RoomEligibility.AVAILABLE, false));
        monitor.frames.put("J1-601", freshFrame("J1-601", 2));

        JsonNode first = perform(params("date", DATE, "slot", "S3"));
        assertEquals(0, first.get("code").asInt());
        int eligibilityCallsAfterFirst = resource.eligibilityCalls;
        String firstItem = first.get("data").get("items").get(0).toString();

        JsonNode second = perform(params(
                "date", DATE, "slot", "S3",
                "action", "DELETE", "write", "true", "method", "PUT", "force", "true"));
        assertEquals(0, second.get("code").asInt());
        assertEquals("J1-601", second.get("data").get("items").get(0).get("roomId").asText());
        assertEquals(RoomEligibility.AVAILABLE, second.get("data").get("items").get(0).get("eligibility").asText());
        assertEquals(first.get("data").get("items").get(0), second.get("data").get("items").get(0),
                "只读查询结果不得被写语义参数改变");
        assertEquals(eligibilityCallsAfterFirst, resource.eligibilityCalls,
                "写语义 query 参数不得引起额外上游读取或写入");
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

    private static RoomEligibility room(String roomId, String eligibility, boolean temporarilyClosed) {
        String buildingId = roomId.substring(0, roomId.indexOf('-'));
        String roomNo = roomId.substring(roomId.indexOf('-') + 1);
        int floor = Character.getNumericValue(roomNo.charAt(0));
        return new RoomEligibility(roomId, buildingId, buildingId + "楼", floor, roomNo, "公用多媒体",
                eligibility, temporarilyClosed ? "CLOSED" : null, temporarilyClosed,
                "NTC-1", "RULE-1", DATE + "T08:00:00+08:00", DATE + "T22:00:00+08:00");
    }

    private static class FakeResource implements ResourceQueryPort {
        List<RoomEligibility> items = List.of();
        List<UnavailableScope> scopes = List.of();
        LocalDate lastDate;
        String lastSlot;
        String lastBuilding;
        int eligibilityCalls;

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            eligibilityCalls++;
            lastDate = date;
            lastSlot = slot;
            lastBuilding = building;
            return new EligibilitySnapshot(items, scopes, "SNAP-TC-C-007");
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
            assertNotNull(layoutVersion);
            return new RestrictionSnapshot(roomId, layoutVersion, 1, List.of());
        }
    }
}
