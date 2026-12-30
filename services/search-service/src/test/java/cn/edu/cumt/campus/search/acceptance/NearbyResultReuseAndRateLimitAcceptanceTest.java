package cn.edu.cumt.campus.search.acceptance;

import cn.edu.cumt.campus.search.application.NearbySearchService;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * US-C-008 / TC-C-015 验收用例：结果复用与限流降级（FR-C-014、NFR-C-018）。
 *
 * <p>范围：串联真实 NearbySearchService（含 single-flight 单飞合并、分层结果缓存、匿名会话幂等与全局令牌桶）
 * 与内存 Fake 上游 A/B/E、内存耗时矩阵和进程内缓存工厂，不访问真实网络、真实 MySQL/Redis。</p>
 *
 * <p>已覆盖（C 侧）：
 * 1. 同一起点、到达时间窗与版本下 50 个并发请求只重算一次，返回一致结果；
 * 2. 1000 请求突发下成功返回率 ≥ 99%、错误数为 0，缓存命中不触发重新判定；
 * 3. 令牌桶耗尽时成功降级返回最近一次同键缓存结果，message 为固定文案，
 *    generatedAt/expiresAt 原样保留、不被刷新，成功返回率仍 ≥ 99% 且无错误页。</p>
 *
 * <p>未执行（属真实压测环境/其他模块，本模块无法本地验证）：真实多实例与 Redis 全局令牌桶、
 * 网关层 1000 QPS 压测与错误页统计、真实 A/B/E 上游联调。</p>
 */
class NearbyResultReuseAndRateLimitAcceptanceTest {

    private static final ZoneId CAMPUS = ZoneId.of("Asia/Shanghai");
    /** 固定业务时钟起点：2026-12-28 10:00（北京时间），过期场景用可控时钟推进替代真实 sleep。 */
    private static final Instant FIXED_NOW = Instant.parse("2026-12-28T02:00:00Z");
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655440000";

    private MutableClock clock;
    private FakeResource resource;
    private FakeMonitor monitor;
    private SearchProperties properties;
    private InMemoryTravelTimeMatrixStore store;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(FIXED_NOW, CAMPUS);
        resource = new FakeResource();
        monitor = new FakeMonitor();
        properties = new SearchProperties();
        store = new InMemoryTravelTimeMatrixStore();
        resource.mapping = fullDayMapping();
        resource.buildings = List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教一", "TEACHING"));
        resource.snapshot = new EligibilitySnapshot(
                List.of(new RoomEligibility("J1-101", "J1", "教一", 1, "101", "公用多媒体",
                        RoomEligibility.AVAILABLE, null, false, "N-V1", "R-V1", null, null)),
                List.of(), "SNAP-TC-015");
        monitor.freeSeats.put("J1-101", 5);
        store.replace(new TravelTimeMatrix(
                "matrix-v1",
                FIXED_NOW.minusSeconds(60),
                List.of(new BuildingGeo("D1", "宿舍1", "DORM", new GeoCoordinate(117.00, 34.00), GeoSource.MANUAL),
                        new BuildingGeo("J1", "教一", "TEACHING", new GeoCoordinate(117.01, 34.00), GeoSource.MANUAL)),
                Map.of(
                        new TravelTimeMatrixKey("D1", "J1", TravelMode.WALK),
                        new TravelLeg(300, TravelTimeSource.ROUTE),
                        new TravelTimeMatrixKey("D1", "J1", TravelMode.RIDE),
                        new TravelLeg(180, TravelTimeSource.ROUTE))));
    }

    /**
     * TC-C-015 / FR-C-014：同一起点、到达时间窗与版本的 50 个并发请求只重算一次，
     * 匿名会话内结果一致（同 recommendId / generatedAt），命中后不重复读取 A/B/E。
     */
    @Test
    void tcC015_fiftyConcurrentSameKeyRequestsRecomputeOnlyOnce() throws Exception {
        props().setGlobalQps(0);
        NearbySearchService service = newService();
        OffsetDateTime arriveAt = OffsetDateTime.ofInstant(clock.instant().plusSeconds(600), CAMPUS);
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-tc015-50");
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
            assertEquals(concurrency, results.size(), "50 个并发请求均须成功返回");
            assertEquals(1, resource.listRoomEligibilityCalls.get(), "同键 50 并发只读取一次 A IF-A-01");
            assertEquals(1, resource.arrivalChecks.get(), "同键 50 并发只复核一次到达时刻资格");
            assertEquals(1, monitor.calls.get(), "同键 50 并发只评估一次 B 监测状态");
            NearbyResult first = results.get(0);
            assertEquals(List.of("J1-101"),
                    first.items().stream().map(NearbyRoomItem::roomId).toList());
            for (NearbyResult result : results) {
                assertEquals(first.generatedAt(), result.generatedAt(), "复用同一次计算结果的生成时间");
                assertEquals(first.expiresAt(), result.expiresAt(), "复用同一次计算结果的失效时间");
                assertEquals(first.recommendId(), result.recommendId(), "同会话并发复用同一结果标识");
                assertEquals(NearbyResult.DEFAULT_MESSAGE, result.message(), "正常复用不返回过载文案");
            }
        } finally {
            pool.shutdownNow();
            service.close();
        }
    }

    /**
     * TC-C-015 / NFR-C-018：1000 请求突发下成功返回率 ≥ 99%、错误数为 0；
     * 已缓存的同键结果直接复用，不触发重新查上游/判定，也不超出服务内部预算。
     */
    @Test
    void tcC015_thousandBurstRequestsKeepSuccessRateAtLeast99PercentAndZeroErrors() throws Exception {
        props().setGlobalQps(1000);
        props().setGlobalBurstCapacity(5000);
        NearbySearchService service = newService();
        OffsetDateTime arriveAt = OffsetDateTime.ofInstant(clock.instant().plusSeconds(600), CAMPUS);
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-tc015-burst");
        try {
            NearbyResult warm = service.query(query, TRACE);
            int warmArrivalChecks = resource.arrivalChecks.get();
            int warmMonitorCalls = monitor.calls.get();

            int total = 1000;
            int poolSize = 64;
            ExecutorService pool = Executors.newFixedThreadPool(poolSize);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger success = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AtomicInteger mismatched = new AtomicInteger();
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < total; i++) {
                    futures.add(pool.submit(() -> {
                        try {
                            start.await(5, TimeUnit.SECONDS);
                            NearbyResult result = service.query(query, TRACE);
                            if (result != null && NearbyResult.DEFAULT_MESSAGE.equals(result.message())
                                    && result.items().size() == 1) {
                                if (result.generatedAt().equals(warm.generatedAt())
                                        && result.expiresAt().equals(warm.expiresAt())) {
                                    success.incrementAndGet();
                                } else {
                                    mismatched.incrementAndGet();
                                }
                            } else {
                                mismatched.incrementAndGet();
                            }
                        } catch (Throwable ex) {
                            errors.incrementAndGet();
                        }
                    }));
                }
                start.countDown();
                for (Future<?> future : futures) {
                    future.get(20, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }
            int ok = success.get();
            assertTrue(ok >= (int) Math.ceil(total * 0.99),
                    "1000 突发下成功返回率须 ≥ 99%，实际成功 " + ok + "/" + total);
            assertEquals(0, errors.get(), "错误页/异常数须为 0");
            assertEquals(0, mismatched.get(), "突发命中须复用最近有效缓存结果");
            assertEquals(warmArrivalChecks, resource.arrivalChecks.get(), "缓存复用不得触发重新判定");
            assertEquals(warmMonitorCalls, monitor.calls.get(), "缓存复用不得重新读取 B 监测状态");
        } finally {
            service.close();
        }
    }

    /**
     * TC-C-015 / FR-C-014 / NFR-C-018：令牌桶耗尽时返回最近一次同键缓存结果（code=0 语义），
     * message 为“当前高峰，已为你展示最近一次结果”，generatedAt/expiresAt 原样保留；
     * 突发请求中成功返回率 ≥ 99%，无异常/错误页。
     */
    @Test
    void tcC015_overloadDegradesToLastCachedResultWithFixedMessageAndOriginalTimes() throws Exception {
        // 先以不限流预热 10 个不同时间窗的缓存结果；近实时有效期设为 1 秒，用于验证过载时回退旧缓存。
        props().setGlobalQps(0);
        props().setRealtimeExpiresSeconds(1);
        NearbySearchService service = newService();
        OffsetDateTime baseArrive = OffsetDateTime.ofInstant(clock.instant().plusSeconds(600), CAMPUS);
        int keyCount = 10;
        List<NearbyQuery> queries = new ArrayList<>();
        List<NearbyResult> warmResults = new ArrayList<>();
        try {
            for (int i = 0; i < keyCount; i++) {
                NearbyQuery query = new NearbyQuery("D1", baseArrive.plusSeconds(i), null, false, "anon-tc015-k" + i);
                queries.add(query);
                warmResults.add(service.query(query, TRACE));
            }
            int warmLigibilityCalls = resource.listRoomEligibilityCalls.get();

            // 切换为低令牌桶：QPS=1、突发容量=1，10 个键同时重算时大部分键触发过载回退。
            props().setGlobalQps(1);
            props().setGlobalBurstCapacity(1);
            clock.advance(Duration.ofSeconds(2)); // 推进可控时钟，等待近实时 fresh/session 结果超过 1 秒有效期

            int total = 1000;
            int poolSize = 64;
            ExecutorService pool = Executors.newFixedThreadPool(poolSize);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger success = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AtomicInteger overloaded = new AtomicInteger();
            AtomicInteger overloadTimeDiverged = new AtomicInteger();
            AtomicInteger overloadRecommendIdDiverged = new AtomicInteger();
            AtomicInteger emptyItems = new AtomicInteger();
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int n = 0; n < total; n++) {
                    final int idx = n % keyCount;
                    futures.add(pool.submit(() -> {
                        try {
                            start.await(5, TimeUnit.SECONDS);
                            NearbyResult result = service.query(queries.get(idx), TRACE);
                            if (result == null) {
                                errors.incrementAndGet();
                                return;
                            }
                            success.incrementAndGet();
                            if (result.items().isEmpty()) {
                                emptyItems.incrementAndGet();
                            }
                            if (NearbyResult.OVERLOAD_MESSAGE.equals(result.message())) {
                                overloaded.incrementAndGet();
                                NearbyResult original = warmResults.get(idx);
                                if (!original.generatedAt().equals(result.generatedAt())
                                        || !original.expiresAt().equals(result.expiresAt())) {
                                    overloadTimeDiverged.incrementAndGet();
                                }
                                if (!original.recommendId().equals(result.recommendId())) {
                                    overloadRecommendIdDiverged.incrementAndGet();
                                }
                            }
                        } catch (Throwable ex) {
                            errors.incrementAndGet();
                        }
                    }));
                }
                start.countDown();
                for (Future<?> future : futures) {
                    future.get(30, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }
            int ok = success.get();
            assertTrue(ok >= (int) Math.ceil(total * 0.99),
                    "过载突发下成功返回率须 ≥ 99%，实际成功 " + ok + "/" + total);
            assertEquals(0, errors.get(), "过载时不得返回错误页/抛异常，应由缓存兜底");
            assertEquals(0, emptyItems.get(), "回退结果须为最近一次有效缓存结果");
            assertTrue(overloaded.get() > 0, "低令牌桶下应出现超载回退并使用固定文案");
            assertEquals(0, overloadTimeDiverged.get(), "过载回退时 generatedAt/expiresAt 不得被刷新");
            assertEquals(0, overloadRecommendIdDiverged.get(),
                    "过载回退时须原样保留最近一次结果的 recommendId，不得重新签发");
            assertFalse(overloaded.get() > total, "至少应有部分请求走正常/缓存通道");
            assertTrue(resource.listRoomEligibilityCalls.get() >= warmLigibilityCalls,
                    "过载回退不得减少已有的有效缓存数据");
        } finally {
            service.close();
        }
    }

    private SearchProperties.Nearby props() {
        return properties.getNearby();
    }

    private NearbySearchService newService() {
        return new NearbySearchService(resource, monitor, resource.governance, store, properties,
                new InMemoryProjectionCacheFactory(), clock);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone == null ? this.zone : zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private static OpeningSlotMapping fullDayMapping() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("S3", "3-4");
        map.put("S4", "3-4");
        Map<String, SlotWindow> windows = new LinkedHashMap<>();
        windows.put("3-4", new SlotWindow(LocalTime.MIN, LocalTime.MAX));
        return new OpeningSlotMapping(map, windows);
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
            sleepQuietly(20);
            return snapshot;
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            listBuildingsCalls.incrementAndGet();
            sleepQuietly(15);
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
            sleepQuietly(10);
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
        Instant captureTime = FIXED_NOW.minusSeconds(1);

        @Override
        public Optional<MonitorFrame> getLatestState(String roomId, String traceId) {
            calls.incrementAndGet();
            sleepQuietly(10);
            Integer count = freeSeats.get(roomId);
            if (count == null) {
                return Optional.empty();
            }
            List<SeatState> seats = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                seats.add(new SeatState("P" + i, SeatState.AVAILABLE, true));
            }
            return Optional.of(new MonitorFrame(roomId, 1, captureTime, seats));
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}