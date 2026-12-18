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
import cn.edu.cumt.campus.search.domain.port.ProjectionCache;
import cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.geo.InMemoryTravelTimeMatrixStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    @Test
    void sameSessionIdempotencySurvivesFixedWindowBoundary() {
        // 04:29:50Z 处于固定 30 分钟分桶（04:00~04:30）末尾；20 s 后跨入下一分桶但结果仍在有效期内。
        clock.set(Instant.parse("2026-12-17T04:29:50Z"));
        arriveAt = OffsetDateTime.ofInstant(clock.instant().plusSeconds(600), CAMPUS);
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-boundary");

        NearbyResult first = service.query(query, TRACE);
        assertEquals(1, resource.arrivalChecks.get());
        clock.advance(Duration.ofSeconds(20));
        NearbyResult replay = service.query(query, TRACE);

        assertEquals(first.recommendId(), replay.recommendId(), "跨固定分桶边界仍须返回原 recommendId");
        assertEquals(first.generatedAt(), replay.generatedAt());
        assertEquals(first.expiresAt(), replay.expiresAt());
        assertEquals(1, resource.arrivalChecks.get(), "结果有效期内不得因分桶边界重算");
    }

    @Test
    void sessionReplayRejectedAfterMonitorFreshThresholdExpires() {
        properties.getNearby().setRealtimeExpiresSeconds(600);
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-validuntil");
        NearbyResult first = service.query(query, TRACE);
        assertEquals(1, resource.arrivalChecks.get());

        // FakeMonitor 采集时刻为 clock-1s，freshThreshold=90s：推进 120s 后超过有效时限但仍早于 expiresAt。
        clock.advance(Duration.ofSeconds(120));
        NearbyResult second = service.query(query, TRACE);

        assertNotEquals(first.recommendId(), second.recommendId(), "超过监测有效时限不得重放旧实测");
        assertEquals(2, resource.arrivalChecks.get());
    }

    @Test
    void eligibilityVersionOfTargetBuildingArrivalSlotInvalidatesCache() throws Exception {
        properties.getCache().setEligibilityTtlSeconds(1);
        clock.set(Instant.parse("2026-12-17T01:58:00Z")); // 09:58 Asia/Shanghai -> 参考到达 S3
        resource.mapping = twoSlotMapping();
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties,
                new InMemoryProjectionCacheFactory(), clock);
        resource.snapshotBySlot.put("2026-12-17|S3", new EligibilitySnapshot(
                List.of(new RoomEligibility("J1-101", "J1", "教一", 1, "101", "公用多媒体",
                        RoomEligibility.AVAILABLE, null, false, "N-S3", "R-S3", null, null)),
                List.of(), "SNAP-S3-V1"));
        EligibilitySnapshot s5First = new EligibilitySnapshot(
                List.of(new RoomEligibility("J1-101", "J1", "教一", 1, "101", "公用多媒体",
                        RoomEligibility.AVAILABLE, null, false, "N-V1", "R-V1", null, null)),
                List.of(), "SNAP-S5-V1");
        resource.snapshotBySlot.put("2026-12-17|S5", s5First);

        NearbyQuery query = new NearbyQuery("D1", null, null, false, "anon-slot");
        NearbyResult first = service.query(query, TRACE);
        assertEquals(List.of("J1-101"),
                first.items().stream().map(NearbyRoomItem::roomId).toList());
        assertEquals(1, resource.arrivalChecks.get());
        assertTrue(resource.requestedEligibilityKeys.contains("2026-12-17|S3"));
        assertTrue(resource.requestedEligibilityKeys.contains("2026-12-17|S5"),
                "目标楼 D1->J1 骑行 180s 跨入 S5，应纳入版本依赖");

        // 等待 A 资格投影 1s 短 TTL 过期（TtlCache 基于真实时钟）；S5 投影版本与教室变化，而参考到达时段 S3 未变。
        resource.snapshotBySlot.put("2026-12-17|S5", new EligibilitySnapshot(
                List.of(new RoomEligibility("J1-102", "J1", "教一", 1, "102", "公用多媒体",
                        RoomEligibility.AVAILABLE, null, false, "N-V2", "R-V2", null, null)),
                List.of(), "SNAP-S5-V2"));
        monitor.freeSeats.put("J1-102", 7);
        Thread.sleep(1100);

        NearbyResult second = service.query(query, TRACE);
        assertEquals(List.of("J1-102"),
                second.items().stream().map(NearbyRoomItem::roomId).toList(),
                "目标楼到达时段 A 投影变化必须换键重算，不得命中旧结果");
        assertNotEquals(first.recommendId(), second.recommendId());
        assertEquals(2, resource.arrivalChecks.get());
    }

    @Test
    void lateClaimantRechecksCachesAfterLeaderCompletesWithoutRecomputing() throws Exception {
        BlockingCacheFactory factory = new BlockingCacheFactory();
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties, factory, clock);
        factory.armPostMissBlock("request-b");
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-race");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<NearbyResult> lateFuture = pool.submit(() -> {
                Thread.currentThread().setName("request-b");
                try {
                    return service.query(query, TRACE);
                } finally {
                    Thread.currentThread().setName("pool-worker-b");
                }
            });
            assertTrue(factory.postMissCaptured.await(5, TimeUnit.SECONDS),
                    "后一个请求应在读到两层缓存未命中后暂停在登记 future 之前");
            Future<NearbyResult> leaderFuture = pool.submit(() -> service.query(query, TRACE));
            NearbyResult leaderResult = leaderFuture.get(5, TimeUnit.SECONDS);

            factory.release.countDown();
            NearbyResult lateResult = lateFuture.get(5, TimeUnit.SECONDS);

            assertEquals(leaderResult.recommendId(), lateResult.recommendId(),
                    "计算完成后复查缓存命中，必须返回同一会话原 recommendId");
            assertEquals(leaderResult.generatedAt(), lateResult.generatedAt());
            assertEquals(1, resource.arrivalChecks.get(), "缓存复查命中后不得重新计算");
            assertEquals(1, monitor.calls.get());
            assertEquals(1, resource.listRoomEligibilityCalls.get());
        } finally {
            factory.release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void lateClaimantRecomputesWhenSharedSnapshotExpiresDuringPause() throws Exception {
        properties.getNearby().setRealtimeExpiresSeconds(5);
        properties.getMonitor().setFreshThresholdSeconds(3);
        BlockingCacheFactory factory = new BlockingCacheFactory();
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties, factory, clock);
        factory.armPostMissBlock("request-b");
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-race-expired");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<NearbyResult> lateFuture = pool.submit(() -> {
                Thread.currentThread().setName("request-b");
                try {
                    return service.query(query, TRACE);
                } finally {
                    Thread.currentThread().setName("pool-worker-b");
                }
            });
            assertTrue(factory.postMissCaptured.await(5, TimeUnit.SECONDS));
            Future<NearbyResult> leaderFuture = pool.submit(() -> service.query(query, TRACE));
            NearbyResult leaderResult = leaderFuture.get(5, TimeUnit.SECONDS);

            // leader 快照 generatedAt=04:00:00、validUntil=04:00:05；暂停期间推进到 04:00:10，
            // validUntil 落在暂停与恢复之间，复查必须重新取当前时钟并重算。
            clock.advance(Duration.ofSeconds(10));
            factory.release.countDown();
            NearbyResult lateResult = lateFuture.get(5, TimeUnit.SECONDS);

            assertNotEquals(leaderResult.recommendId(), lateResult.recommendId(),
                    "暂停期间过期的共享快照不得继续作为实测复用，必须重算并重新签发推荐结果");
            assertTrue(lateResult.generatedAt().toInstant().isAfter(leaderResult.generatedAt().toInstant()));
            assertNull(lateResult.items().get(0).freeSeatNow(),
                    "过期观测不得继续作为实测返回；重算时 B 帧已超过 freshThreshold，应降级为空座未知");
            assertTrue(lateResult.degradeReason().contains("NO_LIVE_STATE"));
            assertEquals(5, leaderResult.items().get(0).freeSeatNow(), "leader 计算时帧尚在有效期内");
            assertEquals(2, resource.arrivalChecks.get(), "过期后应重算到达时刻资格复核");
            assertEquals(1, monitor.calls.get(), "重算复用缓存中的 B 帧并重新判定时效，不重复请求上游");
            assertEquals(1, resource.listRoomEligibilityCalls.get());
        } finally {
            factory.release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void followerRecomputesWhenSharedSnapshotExpiresWhileWaiting() throws Exception {
        properties.getNearby().setRealtimeExpiresSeconds(5);
        properties.getMonitor().setFreshThresholdSeconds(3);
        BlockingCacheFactory factory = new BlockingCacheFactory();
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties, factory, clock);
        factory.armPutBlockOnce("v2|nearby|");
        NearbyQuery leaderQuery = new NearbyQuery("D1", arriveAt, null, false, "anon-wait-leader");
        NearbyQuery followerQuery = new NearbyQuery("D1", arriveAt, null, false, "anon-wait-follower");
        factory.watchPrefix("sess|v2|" + sha256("anon-wait-follower") + "|");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<NearbyResult> leaderFuture = pool.submit(() -> service.query(leaderQuery, TRACE));
            assertTrue(factory.putBlocked.await(5, TimeUnit.SECONDS),
                    "leader 计算出快照后应在写入基础缓存前暂停");
            Future<NearbyResult> followerFuture = pool.submit(() -> service.query(followerQuery, TRACE));
            assertTrue(factory.followerSeen.await(5, TimeUnit.SECONDS),
                    "follower 应读取会话缓存并进入单飞等待");
            Thread.sleep(80);

            // leader 快照 generatedAt=04:00:00、validUntil=04:00:05；等待期间推进到 04:00:10。
            clock.advance(Duration.ofSeconds(10));
            factory.putRelease.countDown();
            NearbyResult leaderResult = leaderFuture.get(5, TimeUnit.SECONDS);
            NearbyResult followerResult = followerFuture.get(5, TimeUnit.SECONDS);

            assertEquals(clock.instant(), leaderResult.generatedAt().toInstant(),
                    "首个请求在写入缓存期间跨过实测有效期，必须按当前时钟重算，不得原样返回过期快照");
            assertNull(leaderResult.items().get(0).freeSeatNow(),
                    "首个请求重算时 B 帧已过期，不得返回过期 MEASURED 空座数");
            assertEquals("HISTORICAL", leaderResult.items().get(0).basis());
            assertTrue(leaderResult.degradeReason().contains("NO_LIVE_STATE"));
            assertNotEquals(leaderResult.recommendId(), followerResult.recommendId(),
                    "follower 等待结束发现共享快照过期，必须重算而非直接返回旧实测");
            assertEquals(clock.instant(), followerResult.generatedAt().toInstant(),
                    "重算结果的时间应为等待结束后的当前时钟");
            assertNull(followerResult.items().get(0).freeSeatNow(),
                    "follower 重算时 B 帧已过期，不得沿用旧快照的实测空座");
            assertTrue(followerResult.degradeReason().contains("NO_LIVE_STATE"));
            assertEquals(2, resource.arrivalChecks.get());
            assertEquals(1, monitor.calls.get());
        } finally {
            factory.putRelease.countDown();
            factory.release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void twoSameSessionWaitersRecomputeOnceAndReturnSameRecommendIdAfterSharedSnapshotExpires() throws Exception {
        properties.getNearby().setRealtimeExpiresSeconds(5);
        properties.getMonitor().setFreshThresholdSeconds(3);
        BlockingCacheFactory factory = new BlockingCacheFactory();
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties, factory, clock);
        factory.armPutBlockOnce("v2|nearby|");
        NearbyQuery leaderQuery = new NearbyQuery("D1", arriveAt, null, false, "anon-wait-leader");
        NearbyQuery followerQuery = new NearbyQuery("D1", arriveAt, null, false, "anon-wait-pair");
        factory.watchPrefix("sess|v2|" + sha256("anon-wait-pair") + "|");

        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<NearbyResult> leaderFuture = pool.submit(() -> service.query(leaderQuery, TRACE));
            assertTrue(factory.putBlocked.await(5, TimeUnit.SECONDS),
                    "leader 计算出快照后应在写入基础缓存前暂停");
            Future<NearbyResult> follower1 = pool.submit(() -> service.query(followerQuery, TRACE));
            Future<NearbyResult> follower2 = pool.submit(() -> service.query(followerQuery, TRACE));
            assertTrue(factory.twoFollowersSeen.await(5, TimeUnit.SECONDS),
                    "两个同会话请求均应读取会话缓存后进入单飞等待");
            Thread.sleep(80);

            // leader 快照 generatedAt=04:00:00、validUntil=04:00:05；两个等待者同时恢复前推进到 04:00:10。
            clock.advance(Duration.ofSeconds(10));
            factory.putRelease.countDown();
            NearbyResult leaderResult = leaderFuture.get(5, TimeUnit.SECONDS);
            NearbyResult result1 = follower1.get(5, TimeUnit.SECONDS);
            NearbyResult result2 = follower2.get(5, TimeUnit.SECONDS);

            assertNotEquals(leaderResult.recommendId(), result1.recommendId(),
                    "共享快照已过期后不得沿用旧 recommendId");
            assertEquals(result1.recommendId(), result2.recommendId(),
                    "两个同会话等待者同时恢复时过期重算必须按键合并，返回相同 recommendId");
            assertEquals(clock.instant(), result1.generatedAt().toInstant());
            assertEquals(result1.generatedAt(), result2.generatedAt());
            assertNull(result1.items().get(0).freeSeatNow(),
                    "过期重算时 B 帧已超过 freshThreshold，不得沿用旧实测空座");
            assertNull(result2.items().get(0).freeSeatNow());
            assertTrue(result1.degradeReason().contains("NO_LIVE_STATE"));
            assertEquals(2, resource.arrivalChecks.get(),
                    "leader 计算一次 + 两个等待者合并后仅重算一次");
            assertEquals(1, monitor.calls.get(), "重算复用缓存 B 帧，不重复请求上游");
            assertEquals(1, resource.listRoomEligibilityCalls.get());
        } finally {
            factory.putRelease.countDown();
            factory.release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentFirstRequestsForSameSessionShareSingleRecommendIdAcrossSessionWriteGap() throws Exception {
        BlockingCacheFactory factory = new BlockingCacheFactory();
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties, factory, clock);
        NearbyResult warm = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-warm-base"), TRACE);
        assertEquals(1, resource.arrivalChecks.get());

        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-same-gap");
        factory.armPutBlockOnce("sess|v2|" + sha256("anon-same-gap") + "|");
        factory.watchPrefix("v2|nearby|");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<NearbyResult> firstFuture = pool.submit(() -> service.query(query, TRACE));
            assertTrue(factory.putBlocked.await(5, TimeUnit.SECONDS),
                    "同会话首个请求应在写入会话缓存前暂停");
            Future<NearbyResult> secondFuture = pool.submit(() -> service.query(query, TRACE));
            assertTrue(factory.followerSeen.await(5, TimeUnit.SECONDS),
                    "第二个同会话请求应命中已预热的基础缓存并进入会话签号入口");
            Thread.sleep(80);
            factory.putRelease.countDown();

            NearbyResult first = firstFuture.get(5, TimeUnit.SECONDS);
            NearbyResult second = secondFuture.get(5, TimeUnit.SECONDS);

            assertNotEquals(warm.recommendId(), first.recommendId(),
                    "新匿名会话命中他人预热的基础缓存时应独立签发 recommendId");
            assertEquals(first.recommendId(), second.recommendId(),
                    "首个请求未写会话缓存前到达的同会话请求必须合并签发同一 recommendId");
            assertEquals(first.generatedAt(), second.generatedAt());
            assertEquals(1, resource.arrivalChecks.get(), "基础缓存命中不得重新计算");
            assertEquals(1, monitor.calls.get());

            NearbyResult replay = service.query(query, TRACE);
            assertEquals(first.recommendId(), replay.recommendId(),
                    "会话写回后的后续同参数请求应重放同一 recommendId");
            assertEquals(first.generatedAt(), replay.generatedAt());
            assertEquals(1, resource.arrivalChecks.get());
        } finally {
            factory.putRelease.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void overloadFallbackDoesNotLeakLeaderSessionResultToDifferentSession() throws Exception {
        properties.getNearby().setGlobalQps(1);
        properties.getNearby().setGlobalBurstCapacity(1);
        properties.getNearby().setRealtimeExpiresSeconds(1);

        BlockingCacheFactory factory = new BlockingCacheFactory();
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties, factory, clock);

        NearbyQuery leaderQuery = new NearbyQuery("D1", arriveAt, null, false, "anon-1");
        NearbyQuery followerQuery = new NearbyQuery("D1", arriveAt, null, false, "anon-2");
        NearbyResult leaderFirst = service.query(leaderQuery, TRACE);
        NearbyResult followerFirst = service.query(followerQuery, TRACE);
        assertNotEquals(leaderFirst.recommendId(), followerFirst.recommendId(), "两个会话各自签发 recommendId");
        assertEquals(1, resource.arrivalChecks.get(), "第二个会话共享基础结果");
        assertEquals(1, monitor.calls.get());

        clock.advance(Duration.ofSeconds(2)); // 结果与基础缓存均过期，令牌桶已耗尽
        // 放行 leader 顶层会话查询第一次读取，阻塞其单飞内过载回退时对自己的会话快照读取。
        factory.armBlock(sha256("anon-1"), 1);
        factory.watchPrefix("sess|v2|" + sha256("anon-2") + "|");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<NearbyResult> leaderFuture = pool.submit(() -> service.query(leaderQuery, TRACE));
            assertTrue(factory.blocked.await(5, TimeUnit.SECONDS), "leader 应进入过载回退并阻塞");
            Future<NearbyResult> followerFuture = pool.submit(() -> service.query(followerQuery, TRACE));
            assertTrue(factory.followerSeen.await(5, TimeUnit.SECONDS), "follower 应进入同键单飞等待");
            Thread.sleep(80); // follower 读取会话后迅速进入 single-flight awaitNearby

            factory.release.countDown();
            NearbyResult leaderFallback = leaderFuture.get(5, TimeUnit.SECONDS);
            NearbyResult followerFallback = followerFuture.get(5, TimeUnit.SECONDS);

            assertEquals(NearbyResult.OVERLOAD_MESSAGE, leaderFallback.message());
            assertEquals(NearbyResult.OVERLOAD_MESSAGE, followerFallback.message());
            assertEquals(leaderFirst.recommendId(), leaderFallback.recommendId(),
                    "leader 过载回退使用自己的会话结果");
            assertEquals(followerFirst.recommendId(), followerFallback.recommendId(),
                    "follower 不得拿到 leader 会话的 recommendId，应使用自己的会话结果");
            assertEquals(leaderFirst.generatedAt(), leaderFallback.generatedAt());
            assertEquals(followerFirst.expiresAt(), followerFallback.expiresAt());
            assertEquals(1, resource.arrivalChecks.get(), "过载回退不触发重算");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentDifferentSessionsShareBaseAndReceiveOwnRecommendIds() throws Exception {
        int concurrency = 50;
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<NearbyResult>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < concurrency; i++) {
                String session = "anon-multi-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return service.query(new NearbyQuery("D1", arriveAt, null, false, session), TRACE);
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            Set<String> recommendIds = ConcurrentHashMap.newKeySet();
            for (Future<NearbyResult> future : futures) {
                NearbyResult result = future.get(10, TimeUnit.SECONDS);
                assertEquals(List.of("J1-101"),
                        result.items().stream().map(NearbyRoomItem::roomId).toList());
                recommendIds.add(result.recommendId());
            }
            assertEquals(concurrency, recommendIds.size(), "不同匿名会话各自签发独立 recommendId");
            assertEquals(1, resource.arrivalChecks.get(), "不同会话并发仅重算一次");
            assertEquals(1, monitor.calls.get());
            assertEquals(1, resource.listRoomEligibilityCalls.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void postComputeExpiryRetriesAreBoundedThenFallsBackToExplicitDegradation() {
        properties.getNearby().setRealtimeExpiresSeconds(5);
        properties.getMonitor().setFreshThresholdSeconds(3);
        BlockingCacheFactory factory = new BlockingCacheFactory();
        AtomicInteger expirations = new AtomicInteger(2);
        factory.onPut("v2|nearby|", () -> {
            if (expirations.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0) {
                clock.advance(Duration.ofSeconds(10));
            }
        });
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties, factory, clock);
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-bounded-degrade");

        NearbyResult result = service.query(query, TRACE);

        assertEquals(NearbyResult.DEFAULT_MESSAGE, result.message());
        assertNull(result.items().get(0).freeSeatNow(), "重算次数耗尽后必须显式降级，不得返回过期实测空座");
        assertEquals("HISTORICAL", result.items().get(0).basis());
        assertEquals("INSUFFICIENT", result.items().get(0).seatProbability());
        assertTrue(result.degradeReason().contains("NO_LIVE_STATE"));
        assertTrue(result.expiresAt().toInstant().isAfter(clock.instant()), "显式降级结果应给出新的短有效期");
        assertEquals(2, resource.arrivalChecks.get(), "首次计算 + 有界重算 1 次");
        assertEquals(1, monitor.calls.get(), "重算复用缓存 B 帧并重新判定时效");
    }

    @Test
    void rejectedExpiredSnapshotIsNotServedAsOverloadFallbackWithoutHistory() {
        properties.getNearby().setRealtimeExpiresSeconds(5);
        properties.getNearby().setGlobalQps(1);
        properties.getNearby().setGlobalBurstCapacity(1);
        BlockingCacheFactory factory = new BlockingCacheFactory();
        AtomicInteger expirations = new AtomicInteger(1);
        factory.onPut("v2|nearby|", () -> {
            if (expirations.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0) {
                clock.advance(Duration.ofSeconds(10));
            }
        });
        // 唯一令牌被首次计算消耗；写缓存期间快照过期，锁内复查拒签，重算被限流，且同键无任何历史结果。
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties, factory, clock);
        NearbyQuery query = new NearbyQuery("D1", arriveAt, null, false, "anon-rejected-no-history");

        BizException ex = assertThrows(BizException.class, () -> service.query(query, TRACE));

        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("当前高峰"),
                "无历史时必须按无缓存过载路径处理，不得把被拒签的过期快照当作最近一次结果返回");
        assertEquals(1, resource.arrivalChecks.get(), "重算被限流，不得再次计算");
    }

    @Test
    void rejectedExpiredSnapshotDoesNotOverwriteEarlierValidStaleResult() {
        properties.getNearby().setRealtimeExpiresSeconds(5);
        properties.getNearby().setGlobalQps(1);
        properties.getNearby().setGlobalBurstCapacity(2);
        BlockingCacheFactory factory = new BlockingCacheFactory();
        service = new NearbySearchService(resource, monitor, resource.governance, store, properties, factory, clock);
        NearbyResult first = service.query(new NearbyQuery("D1", arriveAt, null, false, "anon-history-a"), TRACE);
        assertEquals(1, resource.arrivalChecks.get());

        // 上一份同键结果已过有效期但仍在回退缓存内；新会话重新计算，写缓存期间快照过期，重算因令牌耗尽被限流。
        clock.advance(Duration.ofSeconds(10));
        AtomicInteger expirations = new AtomicInteger(1);
        factory.onPut("v2|nearby|", () -> {
            if (expirations.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0) {
                clock.advance(Duration.ofSeconds(10));
            }
        });
        NearbyResult fallback = service.query(
                new NearbyQuery("D1", arriveAt, null, false, "anon-history-b"), TRACE);

        assertEquals(NearbyResult.OVERLOAD_MESSAGE, fallback.message());
        assertEquals(first.recommendId(), fallback.recommendId(), "过载回退必须保留上一份有效结果的原始编号");
        assertEquals(first.generatedAt(), fallback.generatedAt(), "过载回退必须保留上一份有效结果的原始时间");
        assertEquals(first.expiresAt(), fallback.expiresAt());
        assertEquals(first.items().get(0).freeSeatNow(), fallback.items().get(0).freeSeatNow(),
                "返回的是上一份有效结果的实测值，而不是被拒签的过期快照");
        assertEquals(2, resource.arrivalChecks.get(), "仅首个计算与本次首轮计算，重算被限流");
    }

    @Test
    void nonPositiveBurstDisablesGlobalRateLimit() {
        properties.getNearby().setGlobalQps(1);
        properties.getNearby().setGlobalBurstCapacity(0);
        NearbyResult first = service.query(new NearbyQuery("D1", arriveAt, null, false, "anon-burst-1"), TRACE);
        NearbyResult second = service.query(
                new NearbyQuery("D1", arriveAt.plusMinutes(1), null, false, "anon-burst-2"), TRACE);
        assertEquals(NearbyResult.DEFAULT_MESSAGE, first.message());
        assertEquals(NearbyResult.DEFAULT_MESSAGE, second.message(), "burst<=0 表示禁用限流，不得返回过载回退");
        assertEquals(2, resource.arrivalChecks.get());
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static OpeningSlotMapping twoSlotMapping() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("S3", "3-4");
        map.put("S5", "5-6");
        Map<String, SlotWindow> windows = new LinkedHashMap<>();
        windows.put("3-4", new SlotWindow(LocalTime.of(8, 0), LocalTime.of(10, 0)));
        windows.put("5-6", new SlotWindow(LocalTime.of(10, 0), LocalTime.of(12, 0)));
        return new OpeningSlotMapping(map, windows);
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

        private void set(Instant value) {
            instant = value;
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

    private static final class BlockingCacheFactory implements ProjectionCacheFactory {
        final AtomicReference<String> blockPrefix = new AtomicReference<>();
        final AtomicInteger skipGets = new AtomicInteger(0);
        final CountDownLatch blocked = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicReference<String> watchPrefix = new AtomicReference<>();
        final CountDownLatch followerSeen = new CountDownLatch(1);
        final CountDownLatch twoFollowersSeen = new CountDownLatch(2);
        final AtomicReference<String> postMissThread = new AtomicReference<>();
        final CountDownLatch postMissCaptured = new CountDownLatch(1);
        final AtomicReference<String> putBlockPrefix = new AtomicReference<>();
        final AtomicBoolean putBlockArmed = new AtomicBoolean(false);
        final CountDownLatch putBlocked = new CountDownLatch(1);
        final CountDownLatch putRelease = new CountDownLatch(1);
        final AtomicReference<String> putActionPrefix = new AtomicReference<>();
        final AtomicReference<Runnable> putAction = new AtomicReference<>();

        private void armBlock(String anonymousHash, int skipsBeforeBlock) {
            blockPrefix.set("sess|v2|" + anonymousHash + "|");
            skipGets.set(skipsBeforeBlock);
        }

        private void onPut(String prefix, Runnable action) {
            putActionPrefix.set(prefix);
            putAction.set(action);
        }

        private void armPostMissBlock(String threadName) {
            postMissThread.set(threadName);
        }

        private void watchPrefix(String prefix) {
            watchPrefix.set(prefix);
        }

        private void armPutBlockOnce(String prefix) {
            putBlockPrefix.set(prefix);
            putBlockArmed.set(true);
        }

        @Override
        public <K, V> ProjectionCache<K, V> create(long ttlMillis, int maxEntries) {
            ProjectionCache<K, V> delegate = new InMemoryProjectionCacheFactory().create(ttlMillis, maxEntries);
            return new ProjectionCache<>() {
                @Override
                public Optional<V> get(K key) {
                    if (key instanceof String s) {
                        String watch = watchPrefix.get();
                        if (watch != null && s.startsWith(watch)) {
                            followerSeen.countDown();
                            twoFollowersSeen.countDown();
                        }
                        String prefix = blockPrefix.get();
                        if (prefix != null && s.startsWith(prefix)) {
                            int remaining = skipGets.getAndUpdate(v -> v > 0 ? v - 1 : 0);
                            if (remaining <= 0) {
                                blocked.countDown();
                                try {
                                    release.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                        }
                    }
                    Optional<V> value = delegate.get(key);
                    if (key instanceof String s && !value.isPresent()) {
                        String targetThread = postMissThread.get();
                        if (targetThread != null && targetThread.equals(Thread.currentThread().getName())
                                && s.startsWith("v2|nearby|")) {
                            postMissCaptured.countDown();
                            try {
                                release.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    }
                    return value;
                }

                @Override
                public void put(K key, V value) {
                    if (key instanceof String s) {
                        String prefix = putBlockPrefix.get();
                        if (prefix != null && s.startsWith(prefix) && putBlockArmed.compareAndSet(true, false)) {
                            putBlocked.countDown();
                            try {
                                putRelease.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    }
                    delegate.put(key, value);
                    if (key instanceof String s) {
                        String actionPrefix = putActionPrefix.get();
                        if (actionPrefix != null && s.startsWith(actionPrefix)) {
                            Runnable action = putAction.get();
                            if (action != null) {
                                action.run();
                            }
                        }
                    }
                }

                @Override
                public void remove(K key) {
                    delegate.remove(key);
                }

                @Override
                public void clear() {
                    delegate.clear();
                }

                @Override
                public int size() {
                    return delegate.size();
                }
            };
        }
    }

    private static final class FakeResource implements ResourceQueryPort, GovernanceQueryPort {
        final AtomicInteger eligibilityCalls = new AtomicInteger();
        final AtomicInteger listRoomEligibilityCalls = new AtomicInteger();
        final AtomicInteger arrivalChecks = new AtomicInteger();
        final AtomicInteger listBuildingsCalls = new AtomicInteger();
        List<BuildingBrief> buildings = new ArrayList<>();
        EligibilitySnapshot snapshot = new EligibilitySnapshot(List.of(), List.of(), "SNAP");
        final Map<String, EligibilitySnapshot> snapshotBySlot = new ConcurrentHashMap<>();
        final List<String> requestedEligibilityKeys = new CopyOnWriteArrayList<>();
        OpeningSlotMapping mapping = OpeningSlotMapping.defaults();
        final GovernanceQueryPort governance = this;

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            listRoomEligibilityCalls.incrementAndGet();
            eligibilityCalls.incrementAndGet();
            String key = date + "|" + slot;
            requestedEligibilityKeys.add(key);
            try {
                Thread.sleep(30);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            EligibilitySnapshot bySlot = snapshotBySlot.get(key);
            return bySlot != null ? bySlot : snapshot;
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