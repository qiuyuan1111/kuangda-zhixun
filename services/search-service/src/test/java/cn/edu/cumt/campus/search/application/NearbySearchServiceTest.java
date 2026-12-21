package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.BuildingGeo;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;
import cn.edu.cumt.campus.search.domain.model.GeoSource;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.NearbyQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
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
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.policy.GeoDistancePolicy;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.geo.InMemoryTravelTimeMatrixStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C-08 / IF-C-04：两级就近检索、楼内排序、到达时刻资格复核、至多顺延 2 栋、来源失败不顺延、降级标注。
 */
class NearbySearchServiceTest {

    private static final ZoneId CAMPUS = ZoneId.of("Asia/Shanghai");
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655440000";

    private FakeResource resource;
    private FakeMonitor monitor;
    private FakeGovernance governance;
    private InMemoryTravelTimeMatrixStore store;
    private SearchProperties properties;
    private NearbySearchService service;

    @BeforeEach
    void setUp() {
        resource = new FakeResource();
        monitor = new FakeMonitor();
        governance = new FakeGovernance();
        store = new InMemoryTravelTimeMatrixStore();
        properties = new SearchProperties();
        resource.mapping = fullDayMapping();
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory());
    }

    @Test
    void nearestBuildingOnlySortedInsideBuildingAndArrivalRecheckFiltersRooms() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00),
                        geo("J2", "教二", "TEACHING", 117.02, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(480, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(240, TravelTimeSource.ROUTE),
                        key("D1", "J2", TravelMode.WALK), leg(900, TravelTimeSource.ROUTE),
                        key("D1", "J2", TravelMode.RIDE), leg(300, TravelTimeSource.ROUTE))));

        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-102", "J1", 1, "102", "UNAVAILABLE"),
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J1-201", "J1", 2, "201", "AVAILABLE"),
                room("J1-305", "J1", 3, "305", "AVAILABLE"),
                room("J2-101", "J2", 1, "101", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.UNAVAILABLE);
        resource.arrivalEligibility.put("J1-102", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J1-201", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J1-305", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J2-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 9);
        monitor.freeSeats.put("J1-201", 5);
        monitor.freeSeats.put("J1-305", 2);
        monitor.freeSeats.put("J2-101", 7);

        OffsetDateTime arriveAt = OffsetDateTime.now(CAMPUS).plusMinutes(10);
        NearbyResult result = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-1"), TRACE);

        assertEquals("J1", result.targetBuildings().get(0).buildingId());
        assertEquals(1, result.targetBuildings().size(), "最近楼有候选时不得跨楼混排");
        assertEquals(8, result.targetBuildings().get(0).walkMinutes());
        assertEquals(4, result.targetBuildings().get(0).rideMinutes());
        assertEquals("MATRIX", result.targetBuildings().get(0).pathSource());

        assertEquals(List.of("J1-201", "J1-305"),
                result.items().stream().map(NearbyRoomItem::roomId).toList(),
                "楼内按楼层代价升序、空座降序；到达时刻不可用/查询时不可用均剔除");
        assertEquals(5, result.items().get(0).freeSeatNow());
        assertEquals(2, result.items().get(1).freeSeatNow());
        assertTrue(result.items().stream().allMatch(i -> "INSUFFICIENT".equals(i.seatProbability())));
        assertTrue(result.items().stream().allMatch(i -> i.freeSeatLow() == null && i.freeSeatHigh() == null));
        assertTrue(result.items().stream().allMatch(i -> i.selectedCount() == 0));
        assertEquals("REALTIME", result.items().get(0).horizon());
        assertEquals("MEASURED", result.items().get(0).basis());
        assertTrue(result.items().get(0).sortRule().contains("楼层代价升序"));
        assertTrue(result.degradeReason().contains("NO_SAMPLE"));
        assertFalse(result.degradeReason().contains("NO_COORD"));
        assertEquals("tide-1.0", result.tideRuleVersion());
        assertEquals("floor-1.0", result.floorCostVersion());
        assertEquals(1, resource.arrivalChecks.size() > 0 ? 1 : 0);

        List<String> checkedRooms = resource.arrivalChecks.stream().map(ArrivalCheck::roomId).toList();
        assertTrue(checkedRooms.containsAll(List.of("J1-101", "J1-201", "J1-305")));
        assertFalse(checkedRooms.contains("J1-102"), "A IF-A-01 已判定不可用的教室不再调用 IF-A-02");
        assertFalse(checkedRooms.contains("J2-101"), "未选中的楼栋不做房间级资格复核");
    }

    @Test
    void nearbyItemUsesPredictorIntervalProbabilityAndClearsNoSampleWhenHistorySufficient() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(300, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(180, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        List<RoomTideSample> samples = new ArrayList<>();
        for (int day = 1; day <= 10; day++) {
            samples.add(new RoomTideSample(LocalDate.of(2026, 11, day), true, 60, 0, day + 3));
        }
        service.close();
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(),
                (roomId, date, slot, trace) -> samples, Clock.systemUTC());

        NearbyResult result = service.query(
                new NearbyQuery("D1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, false, "anon-tide"), TRACE);

        assertEquals(1, result.items().size());
        NearbyRoomItem item = result.items().get(0);
        assertEquals(5, item.freeSeatNow());
        assertEquals(6, item.freeSeatLow());
        assertEquals(11, item.freeSeatHigh());
        assertEquals("HIGH", item.seatProbability());
        assertEquals("REALTIME", item.horizon());
        assertEquals("MEASURED", item.basis());
        assertFalse(result.degradeReason().contains("NO_SAMPLE"));
    }

    @Test
    void fallsBackToSecondBuildingAtMostTwoAndMarksTwoTargets() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"),
                new BuildingBrief("J3", "教三", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00),
                        geo("J2", "教二", "TEACHING", 117.02, 34.00),
                        geo("J3", "教三", "TEACHING", 117.03, 34.00)),
                legsFromD1()));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "UNAVAILABLE"),
                room("J2-201", "J2", 2, "201", "AVAILABLE"),
                room("J3-301", "J3", 3, "301", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J2-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J2-201", 4);
        monitor.freeSeats.put("J3-301", 8);

        OffsetDateTime arriveAt = OffsetDateTime.now(CAMPUS).plusMinutes(10);
        NearbyResult result = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-1"), TRACE);

        assertEquals(List.of("J1", "J2"),
                result.targetBuildings().stream().map(b -> b.buildingId()).toList(),
                "最近楼无候选顺延到次近楼，恰好 2 栋");
        assertEquals(List.of("J2-201"), result.items().stream().map(NearbyRoomItem::roomId).toList());
    }

    @Test
    void exhaustedTwoBuildingsReturnsEmptyWithoutTouchingThird() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"),
                new BuildingBrief("J3", "教三", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00),
                        geo("J2", "教二", "TEACHING", 117.02, 34.00),
                        geo("J3", "教三", "TEACHING", 117.03, 34.00)),
                legsFromD1()));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "UNAVAILABLE"),
                room("J2-101", "J2", 1, "101", "UNAVAILABLE"),
                room("J3-301", "J3", 3, "301", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J3-301", RoomEligibility.AVAILABLE);

        NearbyResult result = service.query(
                new NearbyQuery("D1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, false, "anon-1"), TRACE);

        assertEquals(List.of("J1", "J2"),
                result.targetBuildings().stream().map(b -> b.buildingId()).toList());
        assertTrue(result.items().isEmpty());
    }

    @Test
    void unavailableScopeDoesNotFallBackToNextBuilding() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00),
                        geo("J2", "教二", "TEACHING", 117.02, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(120, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(60, TravelTimeSource.ROUTE),
                        key("D1", "J2", TravelMode.WALK), leg(600, TravelTimeSource.ROUTE),
                        key("D1", "J2", TravelMode.RIDE), leg(300, TravelTimeSource.ROUTE))));
        OffsetDateTime arriveAt = OffsetDateTime.now(CAMPUS).plusMinutes(10);
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J2-201", "J2", 2, "201", "AVAILABLE")),
                List.of(new UnavailableScope("C1", "J1", "公用多媒体",
                        arriveAt.toLocalDate(), "3-4", "SOURCE_UNAVAILABLE")),
                "SNAP-1");
        resource.arrivalEligibility.put("J2-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        monitor.freeSeats.put("J2-201", 5);

        NearbyResult result = service.query(new NearbyQuery("D1", arriveAt, null, false, "anon-1"), TRACE);

        assertEquals(List.of("J1"),
                result.targetBuildings().stream().map(b -> b.buildingId()).toList(),
                "来源失败范围不做顺延");
        assertTrue(result.items().isEmpty());
        assertEquals(1, result.unavailableScopes().size());
        assertEquals("J1", result.unavailableScopes().get(0).buildingId());
        assertTrue(resource.arrivalChecks.isEmpty(), "来源不可用范围不进入房间级复核");
    }

    @Test
    void unavailableScopeOnlyFiltersMatchingVenueCategoryRooms() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00),
                        geo("J2", "教二", "TEACHING", 117.02, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(120, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(60, TravelTimeSource.ROUTE),
                        key("D1", "J2", TravelMode.WALK), leg(600, TravelTimeSource.ROUTE),
                        key("D1", "J2", TravelMode.RIDE), leg(300, TravelTimeSource.ROUTE))));
        OffsetDateTime arriveAt = OffsetDateTime.now(CAMPUS).plusMinutes(10);
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "公用多媒体", "AVAILABLE"),
                room("J1-201", "J1", 2, "201", "自习室", "AVAILABLE"),
                room("J2-101", "J2", 1, "101", "公用多媒体", "AVAILABLE")),
                List.of(new UnavailableScope("C1", "J1", "公用多媒体",
                        arriveAt.toLocalDate(), "3-4", "SOURCE_UNAVAILABLE")),
                "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J1-201", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J2-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 9);
        monitor.freeSeats.put("J1-201", 4);
        monitor.freeSeats.put("J2-101", 6);

        NearbyResult result = service.query(new NearbyQuery("D1", arriveAt, null, false, "anon-1"), TRACE);

        assertEquals(List.of("J1"),
                result.targetBuildings().stream().map(b -> b.buildingId()).toList(),
                "仅部分 venueCategory 来源失败时，不得整楼阻断或顺延");
        assertEquals(List.of("J1-201"),
                result.items().stream().map(NearbyRoomItem::roomId).toList(),
                "只剔除失败范围（公用多媒体）的教室，其他 venueCategory 可用教室照常参与候选");
        assertTrue(resource.arrivalChecks.stream().map(ArrivalCheck::roomId).noneMatch("J1-101"::equals),
                "落入失败范围的教室不再调用 IF-A-02");
        assertEquals(1, result.unavailableScopes().size(), "unavailableScopes 原样透传");
        assertEquals("公用多媒体", result.unavailableScopes().get(0).venueCategory());
    }

    @Test
    void allArrivalEligibilityUpstreamFailuresReturn50301() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(120, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(60, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J1-201", "J1", 2, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalFailures.add("J1-101");
        resource.arrivalFailures.add("J1-201");

        BizException ex = assertThrows(BizException.class, () -> service.query(
                new NearbyQuery("D1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, false, "anon-1"), TRACE));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, ex.getErrorCode(),
                "IF-A-02 对全部候选均不可读时返回 50301，不得伪装成 200 空候选");
    }

    @Test
    void partialArrivalEligibilityUpstreamFailureExcludesOnlyFailedRoom() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(120, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(60, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J1-201", "J1", 2, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalFailures.add("J1-101");
        resource.arrivalEligibility.put("J1-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-201", 4);

        NearbyResult result = service.query(
                new NearbyQuery("D1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, false, "anon-1"), TRACE);

        assertEquals(List.of("J1-201"), result.items().stream().map(NearbyRoomItem::roomId).toList(),
                "单间 IF-A-02 失败时保守剔除该教室，其余已复核可用教室照常返回");
    }

    @Test
    void mismatchedArrivalEligibilityRoomIsExcludedAndAllMismatchesReturn50301() {
        // 固定时钟并隔离两次请求的匿名会话/到达时刻，避免 Windows 毫秒级系统时钟使两次查询落入
        // 同一毫秒/同一会话缓存键而重放首次 200 结果，掩盖第二次应返回 50301 的断言。
        Instant base = Instant.parse("2026-12-17T02:00:00Z");
        MutableClock clock = new MutableClock(base);
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(), clock);
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(matrix(base,
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(300, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(180, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J1-201", "J1", 2, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J1-201", RoomEligibility.AVAILABLE);
        resource.arrivalRoomIdOverrides.put("J1-101", "J1-999");
        monitor.captureTime = base.minusSeconds(1);
        monitor.freeSeats.put("J1-201", 4);

        OffsetDateTime firstArrival = OffsetDateTime.ofInstant(base.plusSeconds(600), CAMPUS);
        NearbyResult result = service.query(
                new NearbyQuery("D1", firstArrival, null, false, "anon-mismatch-first"), TRACE);

        assertEquals(List.of("J1-201"), result.items().stream().map(NearbyRoomItem::roomId).toList(),
                "IF-A-02 错配教室的 AVAILABLE 结论不得放行 J1-101，只保留复核一致的候选");

        resource.arrivalRoomIdOverrides.put("J1-201", "J1-999");
        OffsetDateTime secondArrival = OffsetDateTime.ofInstant(base.plusSeconds(660), CAMPUS);
        BizException ex = assertThrows(BizException.class, () -> service.query(
                new NearbyQuery("D1", secondArrival, null, false, "anon-mismatch-second"), TRACE));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, ex.getErrorCode(),
                "全部候选均因 IF-A-02 响应错配被剔除时按上游异常返回 50301");
    }

    @Test
    void sameBuildingOnlyAllArrivalChecksTimeoutReturns50301() {
        properties.getQuery().setTotalBudgetMs(200);
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalDelays.put("J1-101", 2000L);

        BizException ex = assertThrows(BizException.class, () -> service.query(
                new NearbyQuery("J1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, true, "anon-1"), TRACE));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, ex.getErrorCode(),
                "仅查本楼且唯一候选 IF-A-02 复核超时、无可用结果时返回 50301，不得返回 200 空列表");
    }

    @Test
    void partialArrivalCheckTimeoutKeepsUsableResult() {
        properties.getQuery().setTotalBudgetMs(300);
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J1-201", "J1", 2, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalDelays.put("J1-101", 2000L);
        resource.arrivalEligibility.put("J1-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-201", 4);

        NearbyResult result = service.query(
                new NearbyQuery("J1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, true, "anon-1"), TRACE);

        assertEquals(List.of("J1-201"), result.items().stream().map(NearbyRoomItem::roomId).toList(),
                "部分复核超时但已有可用复核结论时，保留可用候选而非整体 50301");
    }

    @Test
    void partialArrivalCheckTimeoutWithoutUsableResultReturnsEmpty() {
        properties.getQuery().setTotalBudgetMs(300);
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J1-201", "J1", 2, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalDelays.put("J1-101", 2000L);
        resource.arrivalEligibility.put("J1-201", RoomEligibility.UNAVAILABLE);

        NearbyResult result = service.query(
                new NearbyQuery("J1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, true, "anon-1"), TRACE);

        assertTrue(result.items().isEmpty(), "部分超时且其余教室明确不可用时返回空候选（非全部不可读，不返回 50301）");
        assertEquals(List.of("J1"), result.targetBuildings().stream().map(b -> b.buildingId()).toList());
        assertEquals(2, resource.arrivalChecks.size());
    }

    @Test
    void allExplicitArrivalUnavailableReturnsEmptyNot50301() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J1-201", "J1", 2, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.UNAVAILABLE);
        resource.arrivalEligibility.put("J1-201", RoomEligibility.UNAVAILABLE);

        NearbyResult result = service.query(
                new NearbyQuery("J1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, true, "anon-1"), TRACE);

        assertTrue(result.items().isEmpty(), "全部教室均明确不可用返回 200 空候选，不得返回 50301");
        assertEquals(List.of("J1"), result.targetBuildings().stream().map(b -> b.buildingId()).toList());
        assertEquals(2, resource.arrivalChecks.size());
    }

    @Test
    void travelModeControlsBuildingOrderAndSameBuildingOnlySkipsComparison() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00),
                        geo("J2", "教二", "TEACHING", 117.02, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(300, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(600, TravelTimeSource.ROUTE),
                        key("D1", "J2", TravelMode.WALK), leg(600, TravelTimeSource.ROUTE),
                        key("D1", "J2", TravelMode.RIDE), leg(300, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(List.of(
                room("J1-101", "J1", 1, "101", "AVAILABLE"),
                room("J2-201", "J2", 1, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J2-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        monitor.freeSeats.put("J2-201", 5);
        OffsetDateTime arriveAt = OffsetDateTime.now(CAMPUS).plusMinutes(10);

        NearbyResult walk = service.query(
                new NearbyQuery("D1", arriveAt, TravelMode.WALK, false, "anon-1"), TRACE);
        assertEquals("J1", walk.targetBuildings().get(0).buildingId());

        NearbyResult ride = service.query(
                new NearbyQuery("D1", arriveAt, TravelMode.RIDE, false, "anon-1"), TRACE);
        assertEquals("J2", ride.targetBuildings().get(0).buildingId());

        NearbyResult sameOnly = service.query(
                new NearbyQuery("D1", arriveAt, null, true, "anon-1"), TRACE);
        assertEquals(List.of("D1"),
                sameOnly.targetBuildings().stream().map(b -> b.buildingId()).toList());
        assertTrue(sameOnly.items().isEmpty());
    }

    @Test
    void staleMatrixFallsBackToDistanceEstimateAndMissingCoordinatesAreMarked() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        Instant stale = Instant.now().minus(Duration.ofHours(25));
        GeoCoordinate start = new GeoCoordinate(117.00, 34.00);
        GeoCoordinate dest = new GeoCoordinate(117.01, 34.00);
        store.replace(matrix(stale,
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(60, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(30, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);

        NearbyResult staleResult = service.query(
                new NearbyQuery("D1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, false, "anon-1"), TRACE);
        assertEquals("FALLBACK", staleResult.targetBuildings().get(0).pathSource());
        int expectedWalk = (int) Math.ceil(GeoDistancePolicy.estimateSeconds(start, dest, 80, 1.25) / 60.0);
        assertEquals(expectedWalk, staleResult.targetBuildings().get(0).walkMinutes());
        assertFalse(staleResult.degradeReason().contains("NO_COORD"));

        resource.buildings = List.of(new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(new BuildingGeo("J1", "教一", "TEACHING", null, GeoSource.MISSING)),
                Map.of()));
        NearbyResult missingResult = service.query(
                new NearbyQuery("J1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, false, "anon-1"), TRACE);
        assertEquals("FALLBACK", missingResult.targetBuildings().get(0).pathSource());
        assertEquals(List.of("J1"), missingResult.targetBuildings().stream().map(b -> b.buildingId()).toList());
        assertTrue(missingResult.degradeReason().contains("NO_COORD"));
        assertEquals(List.of("J1-101"), missingResult.items().stream().map(NearbyRoomItem::roomId).toList());
    }

    @Test
    void missingCoordinateStartKeepsSameBuildingCandidatesAndMarksNoCoordForBothModes() {
        resource.buildings = List.of(
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(new BuildingGeo("J1", "教一", "TEACHING", null, GeoSource.MISSING),
                        geo("J2", "教二", "TEACHING", 117.02, 34.00)),
                Map.of()));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE"),
                        room("J2-201", "J2", 2, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J2-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        monitor.freeSeats.put("J2-201", 8);
        OffsetDateTime arriveAt = OffsetDateTime.now(CAMPUS).plusMinutes(10);

        for (boolean sameBuildingOnly : new boolean[]{true, false}) {
            NearbyResult result = service.query(
                    new NearbyQuery("J1", arriveAt, null, sameBuildingOnly, "anon-coord-" + sameBuildingOnly), TRACE);

            assertEquals(List.of("J1"), result.targetBuildings().stream().map(b -> b.buildingId()).toList(),
                    "起点缺坐标且 sameBuildingOnly=" + sameBuildingOnly + " 时保留本楼候选");
            assertEquals(List.of("J1-101"), result.items().stream().map(NearbyRoomItem::roomId).toList());
            assertEquals("FALLBACK", result.targetBuildings().get(0).pathSource());
            assertTrue(result.degradeReason().contains("NO_COORD"),
                    "起点缺坐标且 sameBuildingOnly=" + sameBuildingOnly + " 时必须标注 NO_COORD 降级");
        }
    }

    @Test
    void missingCoordinateRestrictsToSameBuildingEvenWhenOtherBuildingHasCoordinates() {
        resource.buildings = List.of(
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(new BuildingGeo("J1", "教一", "TEACHING", null, GeoSource.MISSING),
                        geo("J2", "教二", "TEACHING", 117.02, 34.00)),
                Map.of()));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE"),
                        room("J2-201", "J2", 2, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J2-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        monitor.freeSeats.put("J2-201", 8);

        NearbyResult result = service.query(
                new NearbyQuery("J1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, false, "anon-coord"), TRACE);

        assertEquals(List.of("J1"), result.targetBuildings().stream().map(b -> b.buildingId()).toList(),
                "起点缺坐标时只给本楼候选，不使用其他楼坐标伪造跨楼耗时");
        assertEquals(List.of("J1-101"), result.items().stream().map(NearbyRoomItem::roomId).toList());
        assertEquals("FALLBACK", result.targetBuildings().get(0).pathSource());
        assertTrue(result.degradeReason().contains("NO_COORD"));
        assertEquals(5, result.items().get(0).freeSeatNow());
    }

    @Test
    void missingCoordinateOnUnselectedBuildingDoesNotTriggerGlobalDegrade() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"),
                new BuildingBrief("J2", "教二", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00),
                        new BuildingGeo("J2", "教二", "TEACHING", null, GeoSource.MISSING)),
                Map.of()));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE"),
                        room("J2-201", "J2", 2, "201", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        resource.arrivalEligibility.put("J2-201", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        monitor.freeSeats.put("J2-201", 8);

        NearbyResult result = service.query(
                new NearbyQuery("D1", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, false, "anon-unselected"), TRACE);

        assertEquals(List.of("J1"), result.targetBuildings().stream().map(b -> b.buildingId()).toList(),
                "起点与候选楼坐标齐全时正常检索最近候选楼，不因其他楼缺坐标全局降级为仅本楼");
        assertEquals(List.of("J1-101"), result.items().stream().map(NearbyRoomItem::roomId).toList());
        assertFalse(result.degradeReason().contains("NO_COORD"),
                "未被选中的其他教学楼缺坐标不应触发 NO_COORD");
    }

    @Test
    void noLiveStateIsNullNotZeroAndForecastHorizon() {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(matrix(Instant.now(),
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(300, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(180, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        // 无 B 监测快照 → freeSeatNow 必须为 null，不得折算为 0
        OffsetDateTime farArrival = OffsetDateTime.now(CAMPUS).plusHours(5);

        NearbyResult result = service.query(
                new NearbyQuery("D1", farArrival, null, false, "anon-1"), TRACE);

        assertEquals(1, result.items().size());
        NearbyRoomItem item = result.items().get(0);
        assertEquals(null, item.freeSeatNow());
        assertEquals("OUT_OF_RANGE", item.horizon());
        assertEquals("HISTORICAL", item.basis());
        assertTrue(result.degradeReason().contains("NO_LIVE_STATE"));
    }

    @Test
    void pastArrivalAndUnknownStartBuildingAreRejected() {
        resource.buildings = List.of(new BuildingBrief("D1", "宿舍1", "DORM"));
        BizException past = assertThrows(BizException.class, () -> service.query(
                new NearbyQuery("D1", OffsetDateTime.now(CAMPUS).minusMinutes(1), null, false, "anon-1"), TRACE));
        assertEquals(ErrorCode.BAD_REQUEST, past.getErrorCode());

        BizException missing = assertThrows(BizException.class, () -> service.query(
                new NearbyQuery("NO_SUCH", OffsetDateTime.now(CAMPUS).plusMinutes(10), null, false, "anon-1"), TRACE));
        assertEquals(ErrorCode.NOT_FOUND, missing.getErrorCode());
    }

    @Test
    void seatFreshnessUsesEvaluationTimeAfterMonitorReadReceivesNewFrame() {
        Instant base = Instant.parse("2026-12-17T02:00:00Z");
        MutableClock clock = new MutableClock(base);
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(), clock);
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(matrix(base,
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(300, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(180, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        // 读取 B 监测帧期间收到新帧：captureTime 晚于请求起始 now，但不应被判为负年龄过期。
        monitor.captureTime = base.plusSeconds(2);
        monitor.onRead = () -> clock.set(base.plusSeconds(5));

        NearbyResult result = service.query(
                new NearbyQuery("D1", OffsetDateTime.ofInstant(base.plusSeconds(600), CAMPUS), null, false, "anon-1"),
                TRACE);

        assertEquals(List.of("J1-101"), result.items().stream().map(NearbyRoomItem::roomId).toList());
        assertEquals(5, result.items().get(0).freeSeatNow(), "读取期间新采集的有效帧应按读取完成后的时间判定为新鲜");
        assertEquals("MEASURED", result.items().get(0).basis());
        assertFalse(result.degradeReason().contains("NO_LIVE_STATE"));
    }

    @Test
    void seatFreshnessUsesEvaluationTimeAfterRestrictionReadExpiresOldFrame() {
        Instant base = Instant.parse("2026-12-17T02:00:00Z");
        MutableClock clock = new MutableClock(base);
        properties.getMonitor().setFreshThresholdSeconds(40);
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(), clock);
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(matrix(base,
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(300, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(180, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
        monitor.freeSeats.put("J1-101", 5);
        // 请求开始时 age=39s 尚未过期；读取 E 限制快照期间时钟推进 2s，读取完成时已超过 40s 有效期。
        monitor.captureTime = base.minusSeconds(39);
        governance.onRead = () -> clock.set(base.plusSeconds(2));

        NearbyResult result = service.query(
                new NearbyQuery("D1", OffsetDateTime.ofInstant(base.plusSeconds(600), CAMPUS), null, false, "anon-1"),
                TRACE);

        assertEquals(List.of("J1-101"), result.items().stream().map(NearbyRoomItem::roomId).toList());
        assertEquals(null, result.items().get(0).freeSeatNow(), "读取期间刚超期的帧不得继续标为 MEASURED");
        assertEquals("HISTORICAL", result.items().get(0).basis());
        assertTrue(result.degradeReason().contains("NO_LIVE_STATE"));
    }

    @Test
    void expiredMeasuredFreeSeatsAreDegradedForSameSessionOnSameDayForecast() {
        Instant base = Instant.parse("2026-12-17T02:00:00Z"); // 10:00 Asia/Shanghai
        MutableClock clock = new MutableClock(base);
        properties.getCache().setMonitorTtlSeconds(0);
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(),
                (roomId, date, slot, trace) -> sufficientTideSamples(), clock);
        prepareForecastFixture(base);
        monitor.freeSeats.put("J1-101", 5); // B 最新帧采于 10:00，此后停止更新
        monitor.captureTime = base;
        OffsetDateTime arriveAt = OffsetDateTime.ofInstant(base.plusSeconds(3600), CAMPUS); // 11:00

        NearbyResult first = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-forecast-same"), TRACE);
        assertEquals("SAME_DAY", first.items().get(0).horizon());
        assertEquals(5, first.items().get(0).freeSeatNow());

        clock.set(base.plusSeconds(120)); // 10:02，已超过采集 10:00 + freshThreshold 90s
        NearbyResult second = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-forecast-same"), TRACE);

        assertEquals("SAME_DAY", second.items().get(0).horizon());
        assertEquals(null, second.items().get(0).freeSeatNow(), "同日远期会话命中不得重放过期实测空座");
        assertEquals("FORECAST", second.items().get(0).basis());
        assertEquals(6, second.items().get(0).freeSeatLow(), "过期实测降级后仍保留有效历史预测区间");
        assertEquals(11, second.items().get(0).freeSeatHigh());
        assertEquals("HIGH", second.items().get(0).seatProbability());
        assertTrue(second.degradeReason().contains("NO_LIVE_STATE"));
        assertEquals(base.plusSeconds(120), second.generatedAt().toInstant(), "过期后必须重新计算而非会话重放");
        assertFalse(first.recommendId().equals(second.recommendId()));
    }

    @Test
    void expiredMeasuredFreeSeatsAreDegradedForNewSessionHittingSharedForecastCache() {
        Instant base = Instant.parse("2026-12-17T02:00:00Z");
        MutableClock clock = new MutableClock(base);
        properties.getCache().setMonitorTtlSeconds(0);
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(),
                (roomId, date, slot, trace) -> sufficientTideSamples(), clock);
        prepareForecastFixture(base);
        monitor.freeSeats.put("J1-101", 5);
        monitor.captureTime = base;
        OffsetDateTime arriveAt = OffsetDateTime.ofInstant(base.plusSeconds(3600), CAMPUS);

        NearbyResult first = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-shared-first"), TRACE);
        assertEquals(5, first.items().get(0).freeSeatNow());

        clock.set(base.plusSeconds(120));
        NearbyResult second = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-shared-second"), TRACE);

        assertEquals("SAME_DAY", second.items().get(0).horizon());
        assertEquals(null, second.items().get(0).freeSeatNow(), "新会话命中共享缓存时不得返回过期实测空座");
        assertEquals("FORECAST", second.items().get(0).basis());
        assertEquals(6, second.items().get(0).freeSeatLow());
        assertEquals(11, second.items().get(0).freeSeatHigh());
        assertEquals("HIGH", second.items().get(0).seatProbability());
        assertTrue(second.degradeReason().contains("NO_LIVE_STATE"));
        assertEquals(base.plusSeconds(120), second.generatedAt().toInstant(), "共享远期缓存过期后必须刷新重算");
    }

    @Test
    void expiredMeasuredFreeSeatsRefreshWhenMonitorDeliversNewFreshFrame() {
        Instant base = Instant.parse("2026-12-17T02:00:00Z");
        MutableClock clock = new MutableClock(base);
        properties.getCache().setMonitorTtlSeconds(0);
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(), clock);
        prepareForecastFixture(base);
        monitor.freeSeats.put("J1-101", 5);
        monitor.captureTime = base;
        OffsetDateTime arriveAt = OffsetDateTime.ofInstant(base.plusSeconds(3600), CAMPUS);
        service.query(new NearbyQuery("D1", arriveAt, null, false, "anon-refresh-forecast"), TRACE);

        clock.set(base.plusSeconds(120));
        monitor.captureTime = base.plusSeconds(120);
        monitor.freeSeats.put("J1-101", 3);
        NearbyResult refreshed = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-refresh-forecast"), TRACE);

        assertEquals(3, refreshed.items().get(0).freeSeatNow(), "过期后若 B 有新帧应刷新实测空座");
        assertEquals("SAME_DAY", refreshed.items().get(0).horizon());
        assertEquals("FORECAST", refreshed.items().get(0).basis());
        assertFalse(refreshed.degradeReason().contains("NO_LIVE_STATE"));
    }

    @Test
    void sameSessionReevaluatesHorizonWhenArrivalMovesFrom31To29Minutes() {
        Instant base = Instant.parse("2026-12-17T02:00:00Z"); // 10:00 Asia/Shanghai
        Instant firstNow = base.plusSeconds(29 * 60 + 40); // 10:29:40，距 11:00 为 30m20s -> SAME_DAY
        Instant secondNow = base.plusSeconds(30 * 60 + 50); // 10:30:50，距 11:00 为 29m10s -> REALTIME
        MutableClock clock = new MutableClock(firstNow);
        properties.getCache().setMonitorTtlSeconds(0);
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(), clock);
        prepareForecastFixture(firstNow);
        monitor.freeSeats.put("J1-101", 5);
        monitor.captureTime = firstNow;
        OffsetDateTime arriveAt = OffsetDateTime.ofInstant(base.plusSeconds(3600), CAMPUS);

        NearbyResult first = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-horizon-boundary"), TRACE);
        assertEquals("SAME_DAY", first.items().get(0).horizon());
        assertEquals(5, first.items().get(0).freeSeatNow());

        // 第二次请求时采集帧仍有效（10:29:40 + 90s = 10:31:10），旧会话快照也未过 expiresAt/validUntil，
        // 但预测期已从 SAME_DAY 跨入 REALTIME，同一会话不得重放旧预测期结果。
        clock.set(secondNow);
        NearbyResult second = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-horizon-boundary"), TRACE);

        assertEquals("REALTIME", second.items().get(0).horizon(), "同一会话跨预测期边界必须重新判定预测期");
        assertEquals("MEASURED", second.items().get(0).basis());
        assertEquals(5, second.items().get(0).freeSeatNow());
        assertEquals(secondNow, second.generatedAt().toInstant());
        assertFalse(first.recommendId().equals(second.recommendId()));
    }

    @Test
    void sameSessionReevaluatesHorizonAcrossFourHourBoundarySharingFarCache() {
        Instant base = Instant.parse("2026-12-17T02:00:00Z"); // 10:00 Asia/Shanghai
        Instant firstNow = base.minusSeconds(20); // 09:59:40，距 14:00 为 4h00m20s -> OUT_OF_RANGE
        Instant secondNow = base.plusSeconds(20); // 10:00:20，距 14:00 为 3h59m40s -> SAME_DAY
        MutableClock clock = new MutableClock(firstNow);
        properties.getCache().setMonitorTtlSeconds(0);
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(),
                (roomId, date, slot, trace) -> sufficientTideSamples(), clock);
        prepareForecastFixture(firstNow);
        monitor.freeSeats.put("J1-101", 5);
        monitor.captureTime = firstNow;
        OffsetDateTime arriveAt = OffsetDateTime.ofInstant(base.plusSeconds(4 * 3600), CAMPUS); // 14:00

        NearbyResult first = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-four-hour-same"), TRACE);
        assertEquals("OUT_OF_RANGE", first.items().get(0).horizon());
        assertEquals("HISTORICAL", first.items().get(0).basis());
        assertEquals(null, first.items().get(0).freeSeatLow());
        assertEquals(null, first.items().get(0).freeSeatHigh());
        assertEquals(5, first.items().get(0).freeSeatNow());

        // 同一会话跨过 4 小时边界；B 帧龄仅 40s 仍有效，旧快照也仍有效，但预测期已由
        // OUT_OF_RANGE 变为 SAME_DAY，必须重算并输出预计区间/概率档，不得复用旧远期缓存。
        clock.set(secondNow);
        NearbyResult second = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-four-hour-same"), TRACE);

        assertEquals("SAME_DAY", second.items().get(0).horizon());
        assertEquals("FORECAST", second.items().get(0).basis());
        assertEquals(6, second.items().get(0).freeSeatLow());
        assertEquals(11, second.items().get(0).freeSeatHigh());
        assertEquals("HIGH", second.items().get(0).seatProbability());
        assertEquals(5, second.items().get(0).freeSeatNow(), "B 帧仍在有效期内应继续作为实测返回");
        assertFalse(second.degradeReason().contains("NO_LIVE_STATE"));
        assertEquals(secondNow, second.generatedAt().toInstant(), "跨 4 小时边界必须按当前预测期重新计算");
        assertFalse(first.recommendId().equals(second.recommendId()));
    }

    @Test
    void newSessionReevaluatesHorizonAcrossFourHourBoundaryHittingSharedFarCache() {
        Instant base = Instant.parse("2026-12-17T02:00:00Z");
        Instant firstNow = base.minusSeconds(20);
        Instant secondNow = base.plusSeconds(20);
        MutableClock clock = new MutableClock(firstNow);
        properties.getCache().setMonitorTtlSeconds(0);
        service = new NearbySearchService(resource, monitor, governance, store, properties,
                new InMemoryProjectionCacheFactory(),
                (roomId, date, slot, trace) -> sufficientTideSamples(), clock);
        prepareForecastFixture(firstNow);
        monitor.freeSeats.put("J1-101", 5);
        monitor.captureTime = firstNow;
        OffsetDateTime arriveAt = OffsetDateTime.ofInstant(base.plusSeconds(4 * 3600), CAMPUS);

        NearbyResult first = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-four-hour-first"), TRACE);
        assertEquals("OUT_OF_RANGE", first.items().get(0).horizon());
        assertEquals("HISTORICAL", first.items().get(0).basis());

        clock.set(secondNow);
        NearbyResult second = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-four-hour-second"), TRACE);

        assertEquals("SAME_DAY", second.items().get(0).horizon(), "新会话命中共享远期缓存前必须校验预测期");
        assertEquals("FORECAST", second.items().get(0).basis());
        assertEquals(6, second.items().get(0).freeSeatLow());
        assertEquals(11, second.items().get(0).freeSeatHigh());
        assertEquals("HIGH", second.items().get(0).seatProbability());
        assertEquals(5, second.items().get(0).freeSeatNow());
        assertFalse(second.degradeReason().contains("NO_LIVE_STATE"));
        assertEquals(secondNow, second.generatedAt().toInstant(), "共享缓存键必须区分 OUT_OF_RANGE 与 SAME_DAY");
        assertFalse(first.recommendId().equals(second.recommendId()));
    }

    private void prepareForecastFixture(Instant matrixTime) {
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        store.replace(matrix(matrixTime,
                List.of(geo("D1", "宿舍1", "DORM", 117.00, 34.00),
                        geo("J1", "教一", "TEACHING", 117.01, 34.00)),
                Map.of(
                        key("D1", "J1", TravelMode.WALK), leg(300, TravelTimeSource.ROUTE),
                        key("D1", "J1", TravelMode.RIDE), leg(180, TravelTimeSource.ROUTE))));
        resource.snapshot = new EligibilitySnapshot(
                List.of(room("J1-101", "J1", 1, "101", "AVAILABLE")), List.of(), "SNAP-1");
        resource.arrivalEligibility.put("J1-101", RoomEligibility.AVAILABLE);
    }

    private static List<RoomTideSample> sufficientTideSamples() {
        List<RoomTideSample> samples = new ArrayList<>();
        for (int day = 1; day <= 10; day++) {
            samples.add(new RoomTideSample(LocalDate.of(2026, 11, day), true, 60, 0, day + 3));
        }
        return samples;
    }

    private static OpeningSlotMapping fullDayMapping() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("S3", "3-4");
        map.put("S4", "3-4");
        Map<String, SlotWindow> windows = new LinkedHashMap<>();
        windows.put("3-4", new SlotWindow(LocalTime.MIN, LocalTime.MAX));
        return new OpeningSlotMapping(map, windows);
    }

    private static Map<TravelTimeMatrixKey, TravelLeg> legsFromD1() {
        Map<TravelTimeMatrixKey, TravelLeg> legs = new LinkedHashMap<>();
        legs.put(key("D1", "J1", TravelMode.WALK), leg(120, TravelTimeSource.ROUTE));
        legs.put(key("D1", "J1", TravelMode.RIDE), leg(60, TravelTimeSource.ROUTE));
        legs.put(key("D1", "J2", TravelMode.WALK), leg(300, TravelTimeSource.ROUTE));
        legs.put(key("D1", "J2", TravelMode.RIDE), leg(180, TravelTimeSource.ROUTE));
        legs.put(key("D1", "J3", TravelMode.WALK), leg(600, TravelTimeSource.ROUTE));
        legs.put(key("D1", "J3", TravelMode.RIDE), leg(300, TravelTimeSource.ROUTE));
        return legs;
    }

    private static TravelTimeMatrix matrix(Instant generatedAt,
                                           List<BuildingGeo> buildings,
                                           Map<TravelTimeMatrixKey, TravelLeg> legs) {
        return new TravelTimeMatrix("matrix-test", generatedAt, buildings, legs);
    }

    private static BuildingGeo geo(String id, String name, String type, double lng, double lat) {
        return new BuildingGeo(id, name, type, new GeoCoordinate(lng, lat), GeoSource.MANUAL);
    }

    private static TravelTimeMatrixKey key(String from, String to, TravelMode mode) {
        return new TravelTimeMatrixKey(from, to, mode);
    }

    private static TravelLeg leg(int seconds, TravelTimeSource source) {
        return new TravelLeg(seconds, source);
    }

    private static RoomEligibility room(String roomId, String buildingId, int floor, String roomNo,
                                        String eligibility) {
        return room(roomId, buildingId, floor, roomNo, "公用多媒体", eligibility);
    }

    private static RoomEligibility room(String roomId, String buildingId, int floor, String roomNo,
                                        String venueCategory, String eligibility) {
        return new RoomEligibility(roomId, buildingId, buildingId + "楼", floor, roomNo, venueCategory,
                eligibility, eligibility.equals("AVAILABLE") ? null : "CLOSED", false,
                "N-V1", "R-V1", null, null);
    }

    private record ArrivalCheck(String roomId, LocalDate date, String slot) {
    }

    static class FakeResource implements ResourceQueryPort {
        List<BuildingBrief> buildings = new ArrayList<>();
        EligibilitySnapshot snapshot = new EligibilitySnapshot(List.of(), List.of(), "SNAP");
        OpeningSlotMapping mapping = OpeningSlotMapping.defaults();
        // 候选教室的 IF-A-02 复核由并发虚拟线程写入，fake 集合必须线程安全
        final Map<String, String> arrivalEligibility = new ConcurrentHashMap<>();
        final List<ArrivalCheck> arrivalChecks = new CopyOnWriteArrayList<>();
        final Set<String> arrivalFailures = ConcurrentHashMap.newKeySet();
        final Map<String, String> arrivalRoomIdOverrides = new ConcurrentHashMap<>();
        final Map<String, Long> arrivalDelays = new ConcurrentHashMap<>();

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
            arrivalChecks.add(new ArrivalCheck(roomId, date, slot));
            Long delayMs = arrivalDelays.get(roomId);
            if (delayMs != null && delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return Optional.empty();
                }
            }
            if (arrivalFailures.contains(roomId)) {
                throw new UpstreamUnavailableException("IF-A-02 unavailable for " + roomId);
            }
            String status = arrivalEligibility.get(roomId);
            if (status == null) {
                return Optional.empty();
            }
            String responseRoomId = arrivalRoomIdOverrides.getOrDefault(roomId, roomId);
            return Optional.of(new RoomEligibility(responseRoomId, null, null, 0, null, null,
                    status, null, false, "N-V1", "R-V1", null, null));
        }
    }

    static class FakeMonitor implements MonitorQueryPort {
        final Map<String, Integer> freeSeats = new ConcurrentHashMap<>();
        volatile Instant captureTime;
        volatile Runnable onRead;

        @Override
        public Optional<MonitorFrame> getLatestState(String roomId, String traceId) {
            Runnable hook = onRead;
            if (hook != null) {
                hook.run();
            }
            Integer count = freeSeats.get(roomId);
            if (count == null) {
                return Optional.empty();
            }
            List<SeatState> seats = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                seats.add(new SeatState("P" + i, SeatState.AVAILABLE, true));
            }
            Instant captured = captureTime != null ? captureTime : Instant.now().minusSeconds(1);
            return Optional.of(new MonitorFrame(roomId, 1, captured, seats));
        }
    }

    static class FakeGovernance implements GovernanceQueryPort {
        volatile Runnable onRead;

        @Override
        public RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId) {
            Runnable hook = onRead;
            if (hook != null) {
                hook.run();
            }
            return new RestrictionSnapshot(roomId, layoutVersion, 1, List.<RestrictionItem>of());
        }
    }

    static class MutableClock extends Clock {
        private volatile Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void set(Instant instant) {
            this.current = instant;
        }

        @Override
        public ZoneId getZone() {
            return java.time.ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
