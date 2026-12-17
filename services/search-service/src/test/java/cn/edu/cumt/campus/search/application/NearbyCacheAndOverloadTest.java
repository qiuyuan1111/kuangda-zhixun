package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C-09 / FR-C-014 / TC-C-015：分层缓存、版本失效、同会话幂等、50 并发单飞与令牌桶过载回退。
 */
class NearbyCacheAndOverloadTest {

    private static final ZoneId CAMPUS = ZoneId.of("Asia/Shanghai");
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655440000";

    private MutableClock clock;
    private FakeResource resource;
    private FakeMonitor monitor;
    private InMemoryTravelTimeMatrixStore store;
    private SearchProperties properties;
    private NearbySearchService service;
    private OffsetDateTime arriveAt;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-17T04:00:00Z"), CAMPUS);
        resource = new FakeResource();
        monitor = new FakeMonitor(clock);
        store = new InMemoryTravelTimeMatrixStore();
        properties = new SearchProperties();
        resource.mapping = fullDayMapping();
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        resource.snapshot = new EligibilitySnapshot(
                List.of(new RoomEligibility("J1-101", "J1", "教一", 1, "101", "公用多媒体",
                        RoomEligibility.AVAILABLE, null, false, "N-V1", "R-V1", null, null)),
                List.of(), "SNAP-1");
        monitor.freeSeats.put("J1-101", 5);
        store.replace(new TravelTimeMatrix(
                "matrix-v1",
                clock.instant().minusSeconds(60),
                List.of(new BuildingGeo("D1", "宿舍1", "DORM", new GeoCoordinate(117.00, 34.00), GeoSource.MANUAL),
                        new BuildingGeo("J1", "教一", "TEACHING", new GeoCoordinate(117.01, 34.00), GeoSource.MANUAL)),
                Map.of(
                        new TravelTimeMatrixKey("D1", "J1", TravelMode.WALK),
                        new TravelLeg(300, TravelTimeSource.ROUTE),
                        new TravelTimeMatrixKey("D1", "J1", TravelMode.RIDE),
                        new TravelLeg(180, TravelTimeSource.ROUTE))));
        arriveAt = OffsetDateTime.ofInstant(clock.instant().plusSeconds(600), CAMPUS);
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties,
                new InMemoryProjectionCacheFactory(), clock);
    }

    @Test
    void sameSessionReplaysOriginalResultAndDifferentSessionSharesBaseComputation() {
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-1");
        NearbyResult first = service.query(query, TRACE);
        assertEquals(1, resource.eligibilityCalls.get());
        assertEquals(1, resource.listBuildingsCalls.get());
        assertEquals(1, resource.arrivalChecks.get());
        assertEquals(1, monitor.calls.get());
        assertEquals(NearbyResult.DEFAULT_MESSAGE, first.message());

        NearbyResult replay = service.query(query, TRACE);
        assertEquals(first.recommendId(), replay.recommendId(), "同会话同参数有效期内返回原 recommendId");
        assertEquals(first.generatedAt(), replay.generatedAt());
        assertEquals(first.expiresAt(), replay.expiresAt());
        assertEquals(1, resource.arrivalChecks.get(), "幂等重放不得重新计算");
        assertEquals(1, monitor.calls.get(), "命中缓存不触发 B 重新判定");

        NearbyResult otherSession = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-2"), TRACE);
        assertNotEquals(first.recommendId(), otherSession.recommendId(), "不同匿名会话各自签发 recommendId");
        assertEquals(first.generatedAt(), otherSession.generatedAt(), "共享基础结果不重复计算");
        assertEquals(1, resource.arrivalChecks.get());
        assertEquals(1, monitor.calls.get());
    }

    @Test
    void fiftyConcurrentSameKeyComputeOnlyOnce() throws Exception {
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-concurrent");
        int concurrency = 50;
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<NearbyResult>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < concurrency; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return service.query(query, TRACE);
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<NearbyResult> results = new ArrayList<>();
            for (Future<NearbyResult> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
            assertEquals(concurrency, results.size());
            assertEquals(1, resource.arrivalChecks.get(), "同键 50 并发只复核一次");
            assertEquals(1, monitor.calls.get(), "同键 50 并发只评估一次 B");
            assertEquals(1, resource.listRoomEligibilityCalls.get(), "同键并发只读取一次 A IF-A-01");
            String recommendId = results.get(0).recommendId();
            for (NearbyResult result : results) {
                assertEquals(recommendId, result.recommendId());
                assertEquals(List.of("J1-101"),
                        result.items().stream().map(NearbyRoomItem::roomId).toList());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void changedRuleOrFloorVersionInvalidatesCacheImmediately() {
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-version");
        NearbyResult first = service.query(query, TRACE);
        assertEquals("tide-1.0", first.tideRuleVersion());
        assertEquals(1, resource.arrivalChecks.get());

        properties.getNearby().setTideRuleVersion("tide-2.0");
        NearbyResult tideChanged = service.query(query, TRACE);
        assertEquals("tide-2.0", tideChanged.tideRuleVersion());
        assertNotEquals(first.recommendId(), tideChanged.recommendId());
        assertEquals(2, resource.arrivalChecks.get(), "潮汐规则版本变化必须立即重算");

        properties.getNearby().setFloorCostVersion("floor-2.0");
        NearbyResult floorChanged = service.query(query, TRACE);
        assertEquals("floor-2.0", floorChanged.floorCostVersion());
        assertEquals(3, resource.arrivalChecks.get(), "楼层代价版本变化必须立即重算");
    }

    @Test
    void overloadFallbackReturnsLastSameKeyResultWithFixedMessageAndOriginalTimes() {
        properties.getNearby().setGlobalQps(1);
        properties.getNearby().setGlobalBurstCapacity(1);
        properties.getNearby().setRealtimeExpiresSeconds(1);
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-overload");
        NearbyResult first = service.query(query, TRACE);
        assertEquals(1, resource.arrivalChecks.get());
        OffsetDateTime originalGeneratedAt = first.generatedAt();
        OffsetDateTime originalExpiresAt = first.expiresAt();

        clock.advance(Duration.ofSeconds(2));
        NearbyResult fallback = service.query(query, TRACE);

        assertEquals(NearbyResult.OVERLOAD_MESSAGE, fallback.message());
        assertEquals(first.recommendId(), fallback.recommendId());
        assertEquals(originalGeneratedAt, fallback.generatedAt(), "回退结果原样保留 generatedAt");
        assertEquals(originalExpiresAt, fallback.expiresAt(), "回退结果原样保留 expiresAt");
        assertEquals(List.of("J1-101"),
                fallback.items().stream().map(NearbyRoomItem::roomId).toList());
        assertEquals(1, resource.arrivalChecks.get(), "过载回退不重新计算");
        assertEquals(1, monitor.calls.get());
    }

    @Test
    void overloadWithoutAnySameKeyCacheFailsGracefully() {
        properties.getNearby().setGlobalQps(1);
        properties.getNearby().setGlobalBurstCapacity(1);
        service.query(new NearbyQuery("D1", arriveAt, null, false, "anon-a"), TRACE);
        BizException ex = assertThrows(BizException.class, () -> service.query(
                new NearbyQuery("D1", arriveAt.plusMinutes(5), null, false, "anon-b"), TRACE));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("当前高峰"));
    }

    private static OpeningSlotMapping fullDayMapping() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("S3", "3-4");
        map.put("S4", "3-4");
        Map<String, SlotWindow> windows = new LinkedHashMap<>();
        windows.put("3-4", new SlotWindow(LocalTime.MIN, LocalTime.MAX));
        return new OpeningSlotMapping(map, windows);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        private MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        private void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private static final class FakeResource implements ResourceQueryPort, GovernanceQueryPort {
        final AtomicInteger eligibilityCalls = new AtomicInteger();
        final AtomicInteger listRoomEligibilityCalls = new AtomicInteger();
        final AtomicInteger arrivalChecks = new AtomicInteger();
        final AtomicInteger listBuildingsCalls = new AtomicInteger();
        List<BuildingBrief> buildings = new ArrayList<>();
        EligibilitySnapshot snapshot = new EligibilitySnapshot(List.of(), List.of(), "SNAP");
        OpeningSlotMapping mapping = OpeningSlotMapping.defaults();
        final GovernanceQueryPort governance = this;

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            listRoomEligibilityCalls.incrementAndGet();
            eligibilityCalls.incrementAndGet();
            try {
                Thread.sleep(30);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return snapshot;
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            listBuildingsCalls.incrementAndGet();
            try {
                Thread.sleep(20);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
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
            arrivalChecks.incrementAndGet();
            try {
                Thread.sleep(10);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return Optional.of(new RoomEligibility(roomId, null, null, 0, null, null,
                    RoomEligibility.AVAILABLE, null, false, "N-V1", "R-V1", null, null));
        }

        @Override
        public RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId) {
            return new RestrictionSnapshot(roomId, layoutVersion, 1, List.<RestrictionItem>of());
        }
    }

    private static final class FakeMonitor implements MonitorQueryPort {
        final AtomicInteger calls = new AtomicInteger();
        final Map<String, Integer> freeSeats = new LinkedHashMap<>();
        private final MutableClock clock;

        private FakeMonitor(MutableClock clock) {
            this.clock = clock;
        }

        @Override
        public Optional<MonitorFrame> getLatestState(String roomId, String traceId) {
            calls.incrementAndGet();
            try {
                Thread.sleep(10);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            Integer count = freeSeats.get(roomId);
            if (count == null) {
                return Optional.empty();
            }
            List<SeatState> seats = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                seats.add(new SeatState("P" + i, SeatState.AVAILABLE, true));
            }
            return Optional.of(new MonitorFrame(roomId, 1, clock.instant().minusSeconds(1), seats));
        }
    }
}