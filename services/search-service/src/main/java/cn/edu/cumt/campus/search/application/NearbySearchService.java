package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.ArrivalSeatPrediction;
import cn.edu.cumt.campus.search.domain.model.ArrivalSlot;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.BuildingGeo;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.NearbyBuilding;
import cn.edu.cumt.campus.search.domain.model.NearbyQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.model.SeatEvaluation;
import cn.edu.cumt.campus.search.domain.model.TravelLeg;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrix;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.policy.ArrivalSeatPredictor;
import cn.edu.cumt.campus.search.domain.policy.EligibilityPolicy;
import cn.edu.cumt.campus.search.domain.policy.GeoDistancePolicy;
import cn.edu.cumt.campus.search.domain.policy.NearbySortPolicy;
import cn.edu.cumt.campus.search.domain.policy.SeatAvailabilityPolicy;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ProjectionCache;
import cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.domain.port.TideSamplePort;
import cn.edu.cumt.campus.search.domain.port.TravelTimeMatrixStore;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * FR-C-011 / C-08 IF-C-04：两级就近检索（先定楼、再楼内排序）；C-09 FR-C-014 分层结果缓存、
 * 单飞并发合并、版本失效、匿名会话幂等与过载回退。
 *
 * <p>楼级只比较一次可达代价：优先读本地离线耗时矩阵（24h 内），矩阵缺失/超龄时按直线距离×1.25 估算并标 FALLBACK；
 * 在线查询绝不调用高德。默认只尝试最近 1 栋教学楼，无可用候选时按距离顺延，最多 2 栋；A 来源失败范围不做顺延。
 * 楼内候选只包含 A IF-A-01 与到达时刻 IF-A-02 双重复核均为 AVAILABLE 的教室，按楼层代价→空座→概率→房间号排序，
 * 绝不跨楼混排；返回最多 5 间候选。</p>
 *
 * <p>C-09 实现边界：基础结果缓存键包含起点楼、到达时间窗（显式 UTC 瞬时或缺省 60 s 桶）、出行方式、同楼限制、
 * 潮汐规则版本、楼层代价版本、矩阵版本以及本次可能触达各目标楼到达时段（date/slot）的 A 资格快照/范围/教室版本摘要；
 * 任一版本变化必然换键并使旧条目不可见。近实时结果缓存 60 s、同日远期 15 min；另保留同键最近结果用于全局令牌桶
 * 耗尽的过载回退（固定文案且 recommendId/generatedAt/expiresAt 原样保留）。同匿名会话按首次生成起 30 min 滑动窗口
 * 及结果有效期/监测有效时限重放原 recommendId；单飞 follower 不返回 leader 自己的会话结果。缓存仅保存检索结果元数据，
 * 不保存学号、原始匿名会话标识与个人轨迹。推荐消耗台账/配额（C-12）尚未接入：selectedCount 保持 0，不以默认值补空。</p>
 */
@Service
public class NearbySearchService {

    private static final Logger log = LoggerFactory.getLogger(NearbySearchService.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int REALTIME_WINDOW_SECONDS = 30 * 60;
    private static final int FOUR_HOURS = 4 * 60 * 60;
    private static final long SESSION_WINDOW_SECONDS = 30 * 60L;
    /** 计算完成后快照在会话签发前过期时的最大尝试次数（首次计算 + 1 次重算），耗尽后显式降级。 */
    private static final int MAX_POST_COMPUTE_ATTEMPTS = 2;

    private final ResourceQueryPort resourceQueryPort;
    private final MonitorQueryPort monitorQueryPort;
    private final GovernanceQueryPort governanceQueryPort;
    private final TravelTimeMatrixStore matrixStore;
    private final TideSamplePort tideSamplePort;
    private final SearchProperties properties;
    private final Clock clock;
    private final BoundedCallRunner callRunner;
    private final ProjectionCache<String, List<BuildingBrief>> buildingCache;
    private final ProjectionCache<String, OpeningSlotMapping> openingMappingCache;
    private final ProjectionCache<String, EligibilitySnapshot> eligibilityCache;
    private final ProjectionCache<String, Optional<MonitorFrame>> monitorCache;
    private final ProjectionCache<String, RestrictionSnapshot> restrictionCache;
    /** C-09 L1/L2 结果缓存：近实时 60 s、同日远期 15 min，以及过载回退用最近同键结果。 */
    private final ProjectionCache<String, CachedNearbySnapshot> nearbyNearCache;
    private final ProjectionCache<String, CachedNearbySnapshot> nearbyFarCache;
    private final ProjectionCache<String, CachedNearbySnapshot> nearbyStaleCache;
    /** 同匿名会话 + 同请求摘要 + 当前版本向量的响应快照（30 min 滑动窗口），用于幂等重放与过载回退。 */
    private final ProjectionCache<String, CachedSessionResult> nearbySessionCache;
    /** 只读上游投影 single-flight，避免 50 并发同键在键构造阶段重复访问 A/B/E。 */
    private final ConcurrentHashMap<ProjectionCache<?, ?>, ConcurrentHashMap<Object, CompletableFuture<Object>>> inFlightProjection =
            new ConcurrentHashMap<>();
    /** 基础结果 single-flight：同一结果键并发未命中只重算一次。 */
    private final ConcurrentHashMap<String, CompletableFuture<NearbyOutcome>> inFlightNearby =
            new ConcurrentHashMap<>();
    private static final int SESSION_LOCK_STRIPES = 256;
    /** 按 sessionKey 分片串行化“复查会话结果→生成 recommendId→写回会话缓存”，消除同会话并发签号竞态。 */
    private final Object[] sessionLocks = createSessionLocks();
    private final GlobalTokenBucket tokenBucket;

    private static Object[] createSessionLocks() {
        Object[] locks = new Object[SESSION_LOCK_STRIPES];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    public NearbySearchService(ResourceQueryPort resourceQueryPort,
                               MonitorQueryPort monitorQueryPort,
                               GovernanceQueryPort governanceQueryPort,
                               TravelTimeMatrixStore matrixStore,
                               SearchProperties properties,
                               ProjectionCacheFactory cacheFactory) {
        this(resourceQueryPort, monitorQueryPort, governanceQueryPort, matrixStore, properties,
                cacheFactory, (roomId, date, slot, traceId) -> List.of(), Clock.systemUTC());
    }

    @Autowired
    public NearbySearchService(ResourceQueryPort resourceQueryPort,
                               MonitorQueryPort monitorQueryPort,
                               GovernanceQueryPort governanceQueryPort,
                               TravelTimeMatrixStore matrixStore,
                               SearchProperties properties,
                               ProjectionCacheFactory cacheFactory,
                               TideSamplePort tideSamplePort) {
        this(resourceQueryPort, monitorQueryPort, governanceQueryPort, matrixStore, properties,
                cacheFactory, tideSamplePort, Clock.systemUTC());
    }

    NearbySearchService(ResourceQueryPort resourceQueryPort,
                        MonitorQueryPort monitorQueryPort,
                        GovernanceQueryPort governanceQueryPort,
                        TravelTimeMatrixStore matrixStore,
                        SearchProperties properties,
                        ProjectionCacheFactory cacheFactory,
                        Clock clock) {
        this(resourceQueryPort, monitorQueryPort, governanceQueryPort, matrixStore, properties,
                cacheFactory, (roomId, date, slot, traceId) -> List.of(), clock);
    }

    NearbySearchService(ResourceQueryPort resourceQueryPort,
                        MonitorQueryPort monitorQueryPort,
                        GovernanceQueryPort governanceQueryPort,
                        TravelTimeMatrixStore matrixStore,
                        SearchProperties properties,
                        ProjectionCacheFactory cacheFactory,
                        TideSamplePort tideSamplePort,
                        Clock clock) {
        this.resourceQueryPort = resourceQueryPort;
        this.monitorQueryPort = monitorQueryPort;
        this.governanceQueryPort = governanceQueryPort;
        this.matrixStore = matrixStore;
        this.tideSamplePort = tideSamplePort;
        this.properties = properties;
        this.clock = clock;
        this.callRunner = new BoundedCallRunner(Math.max(1, properties.getQuery().getUpstreamParallelism()));
        SearchProperties.Cache cache = properties.getCache();
        SearchProperties.Nearby nearby = properties.getNearby();
        int maxEntries = Math.max(16, cache.getMaxEntries());
        this.buildingCache = cacheFactory.create(toMillis(cache.getMetadataTtlSeconds()), maxEntries);
        this.openingMappingCache = cacheFactory.create(toMillis(cache.getMetadataTtlSeconds()), maxEntries);
        this.eligibilityCache = cacheFactory.create(toMillis(cache.getEligibilityTtlSeconds()), maxEntries);
        this.monitorCache = cacheFactory.create(toMillis(cache.getMonitorTtlSeconds()), maxEntries);
        this.restrictionCache = cacheFactory.create(toMillis(cache.getRestrictionTtlSeconds()), maxEntries);
        this.nearbyNearCache = cacheFactory.create(toMillis(cache.getHotNearTtlSeconds()), maxEntries);
        this.nearbyFarCache = cacheFactory.create(toMillis(cache.getHotFarTtlSeconds()), maxEntries);
        long staleMillis = toMillis(Math.max(1, nearby.getStaleTtlSeconds()));
        this.nearbyStaleCache = cacheFactory.create(staleMillis, maxEntries);
        this.nearbySessionCache = cacheFactory.create(staleMillis, maxEntries);
        this.tokenBucket = new GlobalTokenBucket(nearby);
    }

    @PreDestroy
    public void close() {
        callRunner.close();
    }

    public NearbyResult query(NearbyQuery query, String traceId) {
        Instant now = clock.instant();
        if (query.arriveAt() != null && query.arriveAt().toInstant().isBefore(now)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "arriveAt 早于当前时刻");
        }
        String startId = query.fromBuilding() == null ? "" : query.fromBuilding().trim();
        if (startId.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "fromBuilding 必填");
        }

        List<BuildingBrief> buildings = loadBuildings(traceId);
        Map<String, BuildingBrief> byId = new LinkedHashMap<>();
        if (buildings != null) {
            for (BuildingBrief brief : buildings) {
                if (brief == null || brief.buildingId() == null || brief.buildingId().isBlank()) {
                    continue;
                }
                byId.putIfAbsent(brief.buildingId().trim(), brief);
            }
        }
        BuildingBrief start = byId.get(startId);
        if (start == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "起点楼不存在或已停用");
        }

        Optional<TravelTimeMatrix> matrixOpt = matrixStore.current();
        TravelTimeMatrix matrix = matrixOpt.orElse(null);
        boolean matrixFresh = matrix != null && isMatrixFresh(matrix, now);
        Reach startReach = computeReach(start, start, matrix, matrixFresh, query.travelMode());
        Instant referenceArrivalInstant = query.arriveAt() != null
                ? query.arriveAt().toInstant()
                : now.plusSeconds(Math.max(0, startReach.costSeconds()));
        Arrival referenceArrival = resolveArrival(referenceArrivalInstant, traceId);
        if (referenceArrival == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "到达时刻无法匹配教学时段");
        }

        List<Reach> ordered = selectReaches(query, start, startReach, byId, matrix, matrixFresh).ordered();
        SearchProperties.Nearby nearbyCfg = properties.getNearby();
        int maxAttempts = query.sameBuildingOnly() ? 1 : Math.max(1, nearbyCfg.getMaxTargetBuildings());

        // 版本依赖：除起点参考到达时刻外，还收集本次可能触达的前 maxAttempts 栋目标楼各自到达时刻对应的
        // (date, slot) A 资格快照；每个快照的 snapshotVersion、教室版本与 unavailableScopes 全部纳入版本向量，
        // 避免目标楼跨入不同时段后其资格投影变化仍命中旧缓存。
        String referenceSlotKey = referenceArrival.date() + "|" + referenceArrival.slot();
        Map<String, Arrival> arrivalDeps = new LinkedHashMap<>();
        arrivalDeps.put(referenceSlotKey, referenceArrival);
        for (int i = 0; i < ordered.size() && i < maxAttempts; i++) {
            Reach reach = ordered.get(i);
            Instant arrivalInstant = query.arriveAt() != null
                    ? query.arriveAt().toInstant()
                    : now.plusSeconds(Math.max(0, reach.costSeconds()));
            Arrival arrival = resolveArrival(arrivalInstant, traceId);
            if (arrival != null) {
                arrivalDeps.putIfAbsent(arrival.date() + "|" + arrival.slot(), arrival);
            }
        }
        List<String> eligibilityDeps = new ArrayList<>();
        for (Map.Entry<String, Arrival> entry : arrivalDeps.entrySet()) {
            boolean required = entry.getKey().equals(referenceSlotKey);
            eligibilityDeps.add(eligibilityDependencyDigest(entry.getValue(), traceId, required));
        }

        String versionVector = versionVector(eligibilityDeps, buildings, matrix, matrixFresh);
        String arrivalKey = query.arriveAt() != null
                ? "AT:" + query.arriveAt().toInstant().toEpochMilli()
                : "REL:" + (now.getEpochSecond() / 60L);
        Instant cacheCheckNow = clock.instant();
        String referenceHorizon = horizon(referenceArrivalInstant, cacheCheckNow);
        // 共享基础缓存与并发单飞键都必须包含预测期：SAME_DAY 与 OUT_OF_RANGE 同用远期缓存，
        // 但预计区间/依据不同，跨 4 小时边界后新查询不得复用旧预测期结果。
        String baseKey = "v2|nearby|from=" + startId + "|arr=" + arrivalKey
                + "|mode=" + modeCode(query.travelMode()) + "|same=" + (query.sameBuildingOnly() ? 1 : 0)
                + "|horizon=" + referenceHorizon
                + "|" + versionVector;

        String requestHash = requestHash(query, startId);
        String anonymousHash = sha256(query.anonymousSessionId() == null ? "" : query.anonymousSessionId());
        // 会话幂等键不再包含固定 30 min 分桶：由会话快照 createdAt 起 30 min 滑动窗口 + 结果有效期/有效时限判定，
        // 避免同一结果未过期时跨分桶边界被重算并签发新 recommendId（IF-C-04 同参数重复 GET 返回原推荐结果）。
        // 会话键同样纳入参考到达预测期：同一会话的查询从远期（31 min）跨入实时（29 min）时，
        // 不得直接重放旧预测期结果，必须按当前预测期重新判定与计算。
        String sessionKey = "sess|v2|" + anonymousHash + "|" + requestHash + "|" + versionVector
                + "|horizon=" + referenceHorizon;

        Optional<CachedSessionResult> sessionHit = nearbySessionCache.get(sessionKey);
        if (sessionHit.isPresent() && isSessionReplayValid(sessionHit.get(), cacheCheckNow)) {
            return sessionHit.get().result();
        }

        boolean realtime = "REALTIME".equals(referenceHorizon);
        ProjectionCache<String, CachedNearbySnapshot> freshCache = realtime ? nearbyNearCache : nearbyFarCache;
        Optional<CachedNearbySnapshot> baseHit = freshCache.get(baseKey);
        if (baseHit.isPresent()) {
            if (isSnapshotFresh(baseHit.get(), cacheCheckNow)) {
                NearbyResult result = replayOrMaterializeSession(sessionKey, baseHit.get(), false);
                if (result != null) {
                    return result;
                }
            }
            freshCache.remove(baseKey);
        }

        CompletableFuture<NearbyOutcome> created = new CompletableFuture<>();
        CompletableFuture<NearbyOutcome> existing = inFlightNearby.putIfAbsent(baseKey, created);
        if (existing != null) {
            NearbyOutcome outcome = awaitNearby(existing);
            // 单飞 follower 只复用共享的基础计算结果/过载信号，绝不返回 leader 自己的会话结果（防跨匿名会话泄漏）。
            if (outcome.overloaded()) {
                return resolveOverloadFallback(sessionKey, baseKey);
            }
            CachedNearbySnapshot snapshot = outcome.snapshot();
            NearbyResult result = snapshot == null
                    ? null : replayOrMaterializeSession(sessionKey, snapshot, false);
            if (result != null) {
                return result;
            }
            // 等待共享结果期间快照已过期：不得继续作为实测返回，按当前时间重算（令牌桶耗尽时走过载降级）；
            // 过期后的重算同样按 baseKey 单飞合并，避免多个等待者各自重算并覆盖会话结果。
            return computeFreshAfterExpiredShared(query, start, byId, matrix, matrixFresh,
                    traceId, versionVector, sessionKey, baseKey, freshCache);
        }

        try {
            // 抢占计算权后复查缓存：覆盖“读取两层缓存均未命中后暂停、其他请求完成计算并移除 future”的窗口；
            // 复查与后续计算都必须以当前时钟为准，避免暂停期间过期的实时观测被旧 now 放行。
            Instant claimNow = clock.instant();
            Optional<CachedNearbySnapshot> baseAfterClaim = freshCache.get(baseKey);
            if (baseAfterClaim.isPresent()) {
                CachedNearbySnapshot snapshot = baseAfterClaim.get();
                if (isSnapshotFresh(snapshot, claimNow)) {
                    NearbyResult result = replayOrMaterializeSession(sessionKey, snapshot, false);
                    if (result != null) {
                        created.complete(NearbyOutcome.normal(snapshot));
                        return result;
                    }
                }
                freshCache.remove(baseKey);
            }
            Optional<CachedSessionResult> replayAfterClaim = validSession(sessionKey);
            if (replayAfterClaim.isPresent()) {
                CachedNearbySnapshot snapshot = snapshotFromSessionResult(replayAfterClaim.get(), versionVector);
                created.complete(NearbyOutcome.normal(snapshot));
                return replayAfterClaim.get().result();
            }
            int attempts = 0;
            Instant attemptNow = claimNow;
            while (true) {
                NearbyOutcome outcome = computeWithGuard(
                        query, start, byId, matrix, matrixFresh, attemptNow, traceId, versionVector);
                if (outcome.overloaded()) {
                    // 先完成共享 future：follower 依据各自会话快照/同键基础缓存独立回退；leader 自身也走同一回退规则。
                    created.complete(outcome);
                    return resolveOverloadFallback(sessionKey, baseKey);
                }
                CachedNearbySnapshot snapshot = outcome.snapshot();
                // 仅先写新鲜缓存供并发请求复查；回退缓存必须等快照通过锁内时效校验后才更新，
                // 否则被拒签的过期快照会覆盖同键上一份有效结果，并在过载回退时被当作“最近一次结果”返回。
                freshCache.put(baseKey, snapshot);
                NearbyResult leaderResult = replayOrMaterializeSession(sessionKey, snapshot, true);
                if (leaderResult != null) {
                    nearbyStaleCache.put(baseKey, snapshot);
                    created.complete(NearbyOutcome.normal(snapshot));
                    return leaderResult;
                }
                // 锁内复查发现快照在计算/写缓存后已过期：移除过期基础缓存，不得把过期实测作为成功响应返回。
                freshCache.remove(baseKey);
                Optional<CachedSessionResult> replay = validSession(sessionKey);
                if (replay.isPresent()) {
                    CachedNearbySnapshot sessionSnapshot =
                            snapshotFromSessionResult(replay.get(), versionVector);
                    created.complete(NearbyOutcome.normal(sessionSnapshot));
                    return replay.get().result();
                }
                if (++attempts >= MAX_POST_COMPUTE_ATTEMPTS) {
                    CachedNearbySnapshot degraded = degradeExpiredSnapshot(snapshot, clock.instant());
                    freshCache.put(baseKey, degraded);
                    NearbyResult degradedResult = replayOrMaterializeSession(sessionKey, degraded, true);
                    if (degradedResult != null) {
                        // 显式降级结果不覆盖回退缓存中上一份有效结果（保留其原始编号与时间）；无历史时才写入。
                        keepEarlierValidStaleResult(baseKey, degraded);
                        created.complete(NearbyOutcome.normal(degraded));
                        return degradedResult;
                    }
                    BizException ex = new BizException(
                            ErrorCode.SERVICE_UNAVAILABLE, "检索结果时效校验未通过，请稍后重试");
                    created.completeExceptionally(ex);
                    throw ex;
                }
                attemptNow = clock.instant();
            }
        } catch (RuntimeException | Error ex) {
            created.completeExceptionally(ex);
            throw ex;
        } finally {
            inFlightNearby.remove(baseKey, created);
        }
    }

    private NearbyResult computeFreshAfterExpiredShared(NearbyQuery query,
                                                        BuildingBrief start,
                                                        Map<String, BuildingBrief> byId,
                                                        TravelTimeMatrix matrix,
                                                        boolean matrixFresh,
                                                        String traceId,
                                                        String versionVector,
                                                        String sessionKey,
                                                        String baseKey,
                                                        ProjectionCache<String, CachedNearbySnapshot> freshCache) {
        while (true) {
            Instant now = clock.instant();
            // 每个等待者恢复后先复查自己的会话结果：同一会话只应返回同一个 recommendId。
            Optional<CachedSessionResult> replay = validSession(sessionKey);
            if (replay.isPresent()) {
                return replay.get().result();
            }
            Optional<CachedNearbySnapshot> freshBase = freshCache.get(baseKey);
            if (freshBase.isPresent()) {
                if (isSnapshotFresh(freshBase.get(), now)) {
                    NearbyResult result = replayOrMaterializeSession(sessionKey, freshBase.get(), false);
                    if (result != null) {
                        return result;
                    }
                }
                freshCache.remove(baseKey);
            }

            CompletableFuture<NearbyOutcome> created = new CompletableFuture<>();
            CompletableFuture<NearbyOutcome> existing = inFlightNearby.putIfAbsent(baseKey, created);
            if (existing != null) {
                NearbyOutcome outcome = awaitNearby(existing);
                if (outcome.overloaded()) {
                    return resolveOverloadFallback(sessionKey, baseKey);
                }
                CachedNearbySnapshot snapshot = outcome.snapshot();
                if (snapshot != null) {
                    NearbyResult result = replayOrMaterializeSession(sessionKey, snapshot, false);
                    if (result != null) {
                        return result;
                    }
                }
                // 可能仍是上一轮已完成的过期 future 尚未从 map 移除，让出后重试并使用当前时钟重新合并。
                Thread.yield();
                continue;
            }

            try {
                // 获得过期后重算权后，按当前时钟再次复查会话结果与基础缓存。
                Instant claimNow = clock.instant();
                Optional<CachedNearbySnapshot> baseAfterClaim = freshCache.get(baseKey);
                if (baseAfterClaim.isPresent()) {
                    CachedNearbySnapshot snapshot = baseAfterClaim.get();
                    if (isSnapshotFresh(snapshot, claimNow)) {
                        NearbyResult result = replayOrMaterializeSession(sessionKey, snapshot, false);
                        if (result != null) {
                            created.complete(NearbyOutcome.normal(snapshot));
                            return result;
                        }
                    }
                    freshCache.remove(baseKey);
                }
                Optional<CachedSessionResult> replayAfterClaim = validSession(sessionKey);
                if (replayAfterClaim.isPresent()) {
                    CachedNearbySnapshot snapshot =
                            snapshotFromSessionResult(replayAfterClaim.get(), versionVector);
                    created.complete(NearbyOutcome.normal(snapshot));
                    return replayAfterClaim.get().result();
                }
                int attempts = 0;
                Instant attemptNow = claimNow;
                while (true) {
                    NearbyOutcome outcome = computeWithGuard(
                            query, start, byId, matrix, matrixFresh, attemptNow, traceId, versionVector);
                    if (outcome.overloaded()) {
                        created.complete(outcome);
                        return resolveOverloadFallback(sessionKey, baseKey);
                    }
                    CachedNearbySnapshot snapshot = outcome.snapshot();
                    // 同上：回退缓存只接收通过锁内时效校验的快照。
                    freshCache.put(baseKey, snapshot);
                    NearbyResult result = replayOrMaterializeSession(sessionKey, snapshot, false);
                    if (result != null) {
                        nearbyStaleCache.put(baseKey, snapshot);
                        created.complete(NearbyOutcome.normal(snapshot));
                        return result;
                    }
                    // 锁内复查发现快照在计算/写缓存后已过期：不得返回过期实测，按当前时刻有界重算或明确降级。
                    freshCache.remove(baseKey);
                    Optional<CachedSessionResult> replayAfterExpire = validSession(sessionKey);
                    if (replayAfterExpire.isPresent()) {
                        CachedNearbySnapshot sessionSnapshot =
                                snapshotFromSessionResult(replayAfterExpire.get(), versionVector);
                        created.complete(NearbyOutcome.normal(sessionSnapshot));
                        return replayAfterExpire.get().result();
                    }
                    if (++attempts >= MAX_POST_COMPUTE_ATTEMPTS) {
                        CachedNearbySnapshot degraded = degradeExpiredSnapshot(snapshot, clock.instant());
                        freshCache.put(baseKey, degraded);
                        NearbyResult degradedResult = replayOrMaterializeSession(sessionKey, degraded, false);
                        if (degradedResult != null) {
                            keepEarlierValidStaleResult(baseKey, degraded);
                            created.complete(NearbyOutcome.normal(degraded));
                            return degradedResult;
                        }
                        BizException ex = new BizException(
                                ErrorCode.SERVICE_UNAVAILABLE, "检索结果时效校验未通过，请稍后重试");
                        created.completeExceptionally(ex);
                        throw ex;
                    }
                    attemptNow = clock.instant();
                }
            } catch (RuntimeException | Error ex) {
                created.completeExceptionally(ex);
                throw ex;
            } finally {
                inFlightNearby.remove(baseKey, created);
            }
        }
    }

    private ReachSelection selectReaches(NearbyQuery query,
                                         BuildingBrief start,
                                         Reach startReach,
                                         Map<String, BuildingBrief> byId,
                                         TravelTimeMatrix matrix,
                                         boolean matrixFresh) {
        List<Reach> ordered = new ArrayList<>();
        boolean startMissingCoordinate = !hasCoordinate(matrix, start.buildingId());
        if (query.sameBuildingOnly()) {
            ordered.add(startReach);
            return new ReachSelection(ordered, startMissingCoordinate);
        }
        if (startMissingCoordinate) {
            // 起点缺坐标：按契约仅检索本楼并标估算，不做跨楼比较。
            ordered.add(startReach);
            return new ReachSelection(ordered, true);
        }
        boolean skippedMissingCandidate = false;
        for (BuildingBrief brief : byId.values()) {
            if (!"TEACHING".equalsIgnoreCase(brief.buildingType())) {
                continue;
            }
            Reach reach = brief.buildingId().trim().equals(start.buildingId().trim())
                    ? startReach
                    : computeReach(start, brief, matrix, matrixFresh, query.travelMode());
            if (reach.missingCoordinate()) {
                // 缺坐标且无矩阵耗时的楼栋无法参与可达比较，跳过以避免 0 分钟伪排序或对未选中楼过度降级。
                skippedMissingCandidate = true;
                continue;
            }
            ordered.add(reach);
        }
        if (ordered.isEmpty()) {
            // 候选教学楼全部缺坐标：降级为仅本楼并标估算/NO_COORD。
            ordered.add(startReach);
            return new ReachSelection(ordered, skippedMissingCandidate);
        }
        ordered.sort(REACH_ORDER);
        return new ReachSelection(ordered, false);
    }

    private record ReachSelection(List<Reach> ordered, boolean noCoordDegrade) {
    }

    private String eligibilityDependencyDigest(Arrival arrival, String traceId, boolean required) {
        String slotKey = arrival.date() + "|" + arrival.slot();
        EligibilitySnapshot snapshot;
        try {
            snapshot = loadEligibility(arrival.date(), arrival.slot(), traceId);
        } catch (UpstreamUnavailableException ex) {
            if (required) {
                throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "上游资格投影不可用，无法就近检索");
            }
            // 非参考时段不可读时以显式标记参与版本向量：恢复可读或内容变化都会换键，不会用旧键命中旧结果。
            return slotKey + "|snap=UNAVAILABLE|rooms=|scopes=";
        }
        String snapVersion = snapshot == null || snapshot.snapshotVersion() == null
                ? "" : snapshot.snapshotVersion();
        String roomDigest = sha256(canonicalRoomVersions(snapshot == null ? null : snapshot.items()));
        String scopeDigest = sha256(canonicalScopes(snapshot == null ? null : snapshot.unavailableScopes()));
        return slotKey + "|snap=" + snapVersion + "|rooms=" + roomDigest + "|scopes=" + scopeDigest;
    }

    private NearbyOutcome computeWithGuard(NearbyQuery query,
                                           BuildingBrief start,
                                           Map<String, BuildingBrief> byId,
                                           TravelTimeMatrix matrix,
                                           boolean matrixFresh,
                                           Instant now,
                                           String traceId,
                                           String versionVector) {
        if (!tokenBucket.tryAcquire()) {
            return NearbyOutcome.overload();
        }
        CachedNearbySnapshot snapshot = computeBase(
                query, start, byId, matrix, matrixFresh, now, traceId, versionVector);
        return NearbyOutcome.normal(snapshot);
    }

    /**
     * 过载回退：只使用当前调用方自己的同会话最近结果，或同一结果键最近一次基础结果；
     * 两者均原样保留 recommendId/generatedAt/expiresAt，仅将顶层 message 替换为固定高峰文案。
     */
    private NearbyResult resolveOverloadFallback(String sessionKey, String baseKey) {
        Optional<CachedSessionResult> staleSession = nearbySessionCache.get(sessionKey);
        if (staleSession.isPresent() && staleSession.get().result() != null) {
            return copyWithMessage(staleSession.get().result(), NearbyResult.OVERLOAD_MESSAGE);
        }
        Optional<CachedNearbySnapshot> staleBase = nearbyStaleCache.get(baseKey);
        if (staleBase.isPresent()) {
            return materializeOriginal(staleBase.get(), NearbyResult.OVERLOAD_MESSAGE);
        }
        throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "当前高峰，请稍后重试");
    }

    private CachedNearbySnapshot computeBase(NearbyQuery query,
                                             BuildingBrief start,
                                             Map<String, BuildingBrief> byId,
                                             TravelTimeMatrix matrix,
                                             boolean matrixFresh,
                                             Instant now,
                                             String traceId,
                                             String versionVector) {
        Reach startReach = computeReach(start, start, matrix, matrixFresh, query.travelMode());
        ReachSelection selection = selectReaches(query, start, startReach, byId, matrix, matrixFresh);
        List<Reach> ordered = selection.ordered();

        SearchProperties.Nearby nearby = properties.getNearby();
        int maxAttempts = query.sameBuildingOnly() ? 1 : Math.max(1, nearby.getMaxTargetBuildings());
        int maxCandidates = Math.max(1, nearby.getMaxCandidates());
        Duration freshThreshold = Duration.ofSeconds(
                Math.max(1, properties.getMonitor().getFreshThresholdSeconds()));

        List<NearbyBuilding> targets = new ArrayList<>();
        List<NearbyRoomItem> items = List.of();
        Set<String> degrade = new LinkedHashSet<>();
        if (selection.noCoordDegrade()) {
            degrade.add("NO_COORD");
        }
        Set<UnavailableScope> unavailableScopes = new LinkedHashSet<>();
        String horizonForExpiry = "SAME_DAY";
        Instant earliestCapture = null;

        int attempted = 0;
        for (Reach reach : ordered) {
            if (attempted >= maxAttempts) {
                break;
            }
            attempted++;
            targets.add(new NearbyBuilding(
                    reach.buildingId(), reach.buildingName(),
                    reach.walkMinutes(), reach.rideMinutes(), reach.pathSource()));
            if (reach.missingCoordinate()) {
                degrade.add("NO_COORD");
            }

            Instant arrivalInstant = query.arriveAt() != null
                    ? query.arriveAt().toInstant()
                    : now.plusSeconds(Math.max(0, reach.costSeconds()));
            Arrival arrival = resolveArrival(arrivalInstant, traceId);
            if (arrival == null) {
                throw new BizException(ErrorCode.BAD_REQUEST, "到达时刻无法匹配教学时段");
            }
            String horizon = horizon(arrivalInstant, now);
            horizonForExpiry = horizon;
            EligibilitySnapshot snapshot;
            try {
                snapshot = loadEligibility(arrival.date(), arrival.slot(), traceId);
            } catch (UpstreamUnavailableException ex) {
                throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "上游资格投影不可用，无法就近检索");
            }
            List<UnavailableScope> snapshotScopes = snapshot.unavailableScopes() == null
                    ? List.of() : snapshot.unavailableScopes();
            unavailableScopes.addAll(snapshotScopes);

            List<RoomEligibility> buildingRooms = new ArrayList<>();
            if (snapshot.items() != null) {
                for (RoomEligibility room : snapshot.items()) {
                    if (room == null || room.buildingId() == null
                            || !reach.buildingId().equals(room.buildingId().trim())) {
                        continue;
                    }
                    buildingRooms.add(room);
                }
            }
            ScopeCoverage coverage = scopeCoverageFor(reach.buildingId(), arrival, snapshotScopes, buildingRooms);
            // 来源失败范围按 (楼栋, venueCategory, 日期, 双节段) 精确匹配：
            // 仅当目标楼栋在本快照中的全部 venueCategory 都落入失败范围（或无任何教室记录）时，整楼判定“当前不可用”且不做顺延；
            // 仅部分 venueCategory 失败时，只剔除该范围教室（EligibilityPolicy 按 venueCategory 过滤），其余教室照常参与候选。
            if (coverage == ScopeCoverage.FULLY_COVERED) {
                break;
            }

            List<RoomEligibility> eligibleRooms = new ArrayList<>();
            for (RoomEligibility room : buildingRooms) {
                if (EligibilityPolicy.isAvailable(room, arrival.date(), arrival.periodPair(), snapshotScopes)) {
                    eligibleRooms.add(room);
                }
            }
            if (eligibleRooms.isEmpty()) {
                if (query.sameBuildingOnly()) {
                    break;
                }
                continue;
            }

            List<RoomEligibility> arrivalEligible = filterArrivalEligibility(eligibleRooms, arrival, traceId);
            if (arrivalEligible.isEmpty()) {
                if (query.sameBuildingOnly()) {
                    break;
                }
                continue;
            }

            List<SeatEvaluation> evaluations =
                    evaluateSeatsConcurrently(arrivalEligible, freshThreshold, traceId);
            List<NearbyRoomItem> buildingItems = new ArrayList<>();
            for (int i = 0; i < arrivalEligible.size(); i++) {
                RoomEligibility room = arrivalEligible.get(i);
                SeatEvaluation evaluation = evaluations.get(i);
                Integer freeSeatNow = evaluation.recommendableFree();
                if (freeSeatNow != null && evaluation.latestCaptureTime() != null) {
                    // 仅实测结果受 B 采集时刻 + freshThreshold 的有效时限约束；已降级为未知的过期帧
                    // 本身不作为实测返回，不应把降级结果的有效期缩短到当前时刻之前导致同参数重复重算。
                    Instant captured = evaluation.latestCaptureTime().toInstant();
                    if (earliestCapture == null || captured.isBefore(earliestCapture)) {
                        earliestCapture = captured;
                    }
                }
List<RoomTideSample> history = loadRoomHistory(
                        room.roomId(), arrival.date(), arrival.slot(), traceId);
                ArrivalSeatPrediction prediction = ArrivalSeatPredictor.predict(
                        freeSeatNow, history, now, arrivalInstant);
                buildingItems.add(new NearbyRoomItem(
                        room.roomId(),
                        room.buildingId(),
                        room.floor(),
                        room.roomNo(),
                        RoomEligibility.AVAILABLE,
                        freeSeatNow,
                        prediction.freeSeatLow(),
                        prediction.freeSeatHigh(),
                        prediction.seatProbability(),
                        prediction.horizon(),
                        prediction.basis(),
                        0,
                        NearbySortPolicy.SORT_RULE
                ));
            }
            NearbySortPolicy.sort(buildingItems);
            if (buildingItems.size() > maxCandidates) {
                buildingItems = new ArrayList<>(buildingItems.subList(0, maxCandidates));
            }
            for (NearbyRoomItem item : buildingItems) {
                if (item.freeSeatNow() == null) {
                    degrade.add("NO_LIVE_STATE");
                }
            }
            items = buildingItems;
            break;
        }

        // 历史样本不足时如实标注 NO_SAMPLE，绝不以默认值补空；按截断后的最终候选判断，
        // 避免仅出现在被截断项中的 INSUFFICIENT 影响最终标注。
        boolean insufficientSample = items.stream().anyMatch(item ->
                ArrivalSeatPrediction.INSUFFICIENT.equals(item.seatProbability()));
        if (items.isEmpty() || insufficientSample) {
            degrade.add("NO_SAMPLE");
        }
        List<String> orderedDegrade = orderDegrade(degrade);
        Instant generated = now;
        OffsetDateTime generatedAt = generated.atZone(CAMPUS_ZONE).toOffsetDateTime();
        int expiresSeconds = "REALTIME".equals(horizonForExpiry)
                ? Math.max(1, nearby.getRealtimeExpiresSeconds())
                : Math.max(1, nearby.getFreshDayExpiresSeconds());
        OffsetDateTime expiresAt = generated.plusSeconds(expiresSeconds).atZone(CAMPUS_ZONE).toOffsetDateTime();
        Instant validUntil = generated.plusSeconds(expiresSeconds);
        if (earliestCapture != null) {
            // 任何预测期只要包含实测空座，缓存/会话重放的有效时限都必须同时受 B 采集时刻 +
            // freshThreshold 约束，否则远期查询会把过期实测值当作当前值跨缓存命中路径返回。
            Instant freshUntil = earliestCapture.plus(freshThreshold);
            if (freshUntil.isBefore(validUntil)) {
                validUntil = freshUntil;
            }
        }
        return new CachedNearbySnapshot(
                newRecommendId(),
                targets,
                items,
                orderedDegrade,
                nearby.getTideRuleVersion(),
                nearby.getFloorCostVersion(),
                generatedAt,
                expiresAt,
                new ArrayList<>(unavailableScopes),
                validUntil,
                versionVector
        );
    }

    private String versionVector(List<String> eligibilityDependencies,
                                 List<BuildingBrief> buildings,
                                 TravelTimeMatrix matrix,
                                 boolean matrixFresh) {
        SearchProperties.Nearby nearby = properties.getNearby();
        String matrixVersion = matrix == null
                ? "NONE"
                : matrix.version() + ":" + matrix.generatedAt().toEpochMilli() + ":" + (matrixFresh ? "FRESH" : "STALE");
        String buildingsDigest = sha256(canonicalBuildings(buildings));
        List<String> sortedDeps = new ArrayList<>(eligibilityDependencies);
        sortedDeps.sort(Comparator.naturalOrder());
        return "tide=" + nearby.getTideRuleVersion()
                + "|floor=" + nearby.getFloorCostVersion()
                + "|matrix=" + matrixVersion
                + "|bld=" + buildingsDigest
                + "|elig=" + sha256(String.join("\n", sortedDeps));
    }

    private static String canonicalBuildings(List<BuildingBrief> buildings) {
        if (buildings == null) {
            return "";
        }
        List<String> rows = new ArrayList<>();
        for (BuildingBrief b : buildings) {
            if (b == null || b.buildingId() == null) {
                continue;
            }
            rows.add(b.buildingId() + "|" + nullSafe(b.buildingName()) + "|" + nullSafe(b.buildingType()));
        }
        rows.sort(Comparator.naturalOrder());
        return String.join("\n", rows);
    }

    private static String canonicalRoomVersions(List<RoomEligibility> rooms) {
        if (rooms == null) {
            return "";
        }
        List<String> rows = new ArrayList<>();
        for (RoomEligibility r : rooms) {
            if (r == null || r.roomId() == null) {
                continue;
            }
            rows.add(r.roomId() + "|" + nullSafe(r.noticeVersion()) + "|" + nullSafe(r.ruleVersion())
                    + "|" + r.floor() + "|" + nullSafe(r.roomNo()) + "|" + nullSafe(r.buildingId()));
        }
        rows.sort(Comparator.naturalOrder());
        return String.join("\n", rows);
    }

    private static String canonicalScopes(List<UnavailableScope> scopes) {
        if (scopes == null) {
            return "";
        }
        List<String> rows = new ArrayList<>();
        for (UnavailableScope s : scopes) {
            if (s == null) {
                continue;
            }
            rows.add(nullSafe(s.campus()) + "|" + nullSafe(s.buildingId()) + "|" + nullSafe(s.venueCategory())
                    + "|" + (s.date() == null ? "" : s.date().toString()) + "|" + nullSafe(s.periodPair())
                    + "|" + nullSafe(s.reason()));
        }
        rows.sort(Comparator.naturalOrder());
        return String.join("\n", rows);
    }

    private static String requestHash(NearbyQuery query, String startId) {
        String arrive = query.arriveAt() == null ? "NULL" : query.arriveAt().toInstant().toString();
        String raw = startId + "|" + arrive + "|" + modeCode(query.travelMode())
                + "|" + (query.sameBuildingOnly() ? "1" : "0");
        return sha256(raw);
    }

    private static String modeCode(TravelMode mode) {
        return mode == null ? "ANY" : mode.name();
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value.trim();
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private static boolean isSnapshotFresh(CachedNearbySnapshot snapshot, Instant now) {
        return snapshot.validUntil() != null && snapshot.validUntil().isAfter(now);
    }

    private static boolean isSessionReplayValid(CachedSessionResult entry, Instant now) {
        if (entry == null || entry.result() == null) {
            return false;
        }
        if (entry.createdAt() == null
                || !now.isBefore(entry.createdAt().plusSeconds(SESSION_WINDOW_SECONDS))) {
            return false;
        }
        if (entry.result().expiresAt() == null
                || !entry.result().expiresAt().toInstant().isAfter(now)) {
            return false;
        }
        // 实时态结果还受监测采集时刻 + freshThreshold 的有效时限约束，过期边界不得重放旧实测。
        return entry.validUntil() == null || entry.validUntil().isAfter(now);
    }

    private static String newRecommendId() {
        return "r-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private Object sessionLock(String sessionKey) {
        return sessionLocks[(sessionKey.hashCode() & 0x7fffffff) % sessionLocks.length];
    }

    private Optional<CachedSessionResult> validSession(String sessionKey) {
        synchronized (sessionLock(sessionKey)) {
            Instant now = clock.instant();
            Optional<CachedSessionResult> entry = nearbySessionCache.get(sessionKey);
            if (entry.isPresent() && isSessionReplayValid(entry.get(), now)) {
                return entry;
            }
            return Optional.empty();
        }
    }

    /**
     * 同一 sessionKey 的“复查、生成 recommendId、写回”原子操作：
     * 基础缓存命中、等待恢复与计算完成都复用本入口，保证同会话并发只签发并返回同一个 recommendId。
     *
     * @param preserveSnapshotRecommendId 计算完成的首个会话保留基础快照原始 recommendId（过载回退同键结果口径）；
     *                                    共享基础缓存命中/等待恢复的新会话各自签发独立编号
     * @return 有效期内的同会话结果或新签发结果；基础快照已不新鲜且无有效会话结果时返回 null 交由调用方重算
     */
    private NearbyResult replayOrMaterializeSession(String sessionKey,
                                                    CachedNearbySnapshot snapshot,
                                                    boolean preserveSnapshotRecommendId) {
        if (snapshot == null) {
            return null;
        }
        synchronized (sessionLock(sessionKey)) {
            Instant now = clock.instant();
            Optional<CachedSessionResult> existing = nearbySessionCache.get(sessionKey);
            if (existing.isPresent() && isSessionReplayValid(existing.get(), now)) {
                return existing.get().result();
            }
            if (!isSnapshotFresh(snapshot, now)) {
                return null;
            }
            NearbyResult result = preserveSnapshotRecommendId
                    ? materializeOriginal(snapshot, NearbyResult.DEFAULT_MESSAGE)
                    : materializeFresh(snapshot, NearbyResult.DEFAULT_MESSAGE);
            nearbySessionCache.put(sessionKey,
                    new CachedSessionResult(result, now, snapshot.validUntil()));
            return result;
        }
    }

    /**
     * 回退缓存只在同键尚无历史结果时写入显式降级快照：已有上一份有效结果时保留其原始 recommendId 与时间，
     * 避免降级结果覆盖更完整的历史结果。
     */
    private void keepEarlierValidStaleResult(String baseKey, CachedNearbySnapshot degraded) {
        if (nearbyStaleCache.get(baseKey).isEmpty()) {
            nearbyStaleCache.put(baseKey, degraded);
        }
    }

    /**
     * 有界重算仍无法在有效期内完成会话签发时的显式降级：清除已过期的实测空座并标注 NO_LIVE_STATE，
     * 避免把过期 MEASURED 数据当作成功结果返回（module-c.yaml 时效要求）。
     */
    private CachedNearbySnapshot degradeExpiredSnapshot(CachedNearbySnapshot snapshot, Instant now) {
        SearchProperties.Nearby nearby = properties.getNearby();
        int expiresSeconds = Math.max(1, nearby.getRealtimeExpiresSeconds());
        List<NearbyRoomItem> degradedItems = new ArrayList<>();
        boolean anyDegraded = false;
        for (NearbyRoomItem item : snapshot.items()) {
            boolean hadMeasured = item.freeSeatNow() != null || "MEASURED".equals(item.basis());
            if (hadMeasured) {
                anyDegraded = true;
            }
            degradedItems.add(new NearbyRoomItem(
                    item.roomId(),
                    item.building(),
                    item.floor(),
                    item.roomNo(),
                    item.eligibility(),
                    null,
                    item.freeSeatLow(),
                    item.freeSeatHigh(),
                    hadMeasured ? "INSUFFICIENT" : item.seatProbability(),
                    item.horizon(),
                    hadMeasured ? "HISTORICAL" : item.basis(),
                    item.selectedCount(),
                    item.sortRule()
            ));
        }
        Set<String> degrade = new LinkedHashSet<>(snapshot.degradeReason());
        if (anyDegraded) {
            degrade.add("NO_LIVE_STATE");
        }
        OffsetDateTime degradedGeneratedAt = now.atZone(CAMPUS_ZONE).toOffsetDateTime();
        OffsetDateTime degradedExpiresAt = degradedGeneratedAt.plusSeconds(expiresSeconds);
        return new CachedNearbySnapshot(
                snapshot.recommendId(),
                snapshot.targetBuildings(),
                degradedItems,
                orderDegrade(degrade),
                snapshot.tideRuleVersion(),
                snapshot.floorCostVersion(),
                degradedGeneratedAt,
                degradedExpiresAt,
                snapshot.unavailableScopes(),
                now.plusSeconds(expiresSeconds),
                snapshot.versionVector()
        );
    }

    /** 原样返回基础快照首次生成时的 recommendId（同键最近一次结果 / 过载回退口径，不重新签发）。 */
    private static NearbyResult materializeOriginal(CachedNearbySnapshot snapshot, String message) {
        return materialize(snapshot, snapshot.recommendId(), message);
    }

    /** 为新匿名会话签发独立的 recommendId，共享同一基础计算结果。 */
    private static NearbyResult materializeFresh(CachedNearbySnapshot snapshot, String message) {
        return materialize(snapshot, newRecommendId(), message);
    }

    private static CachedNearbySnapshot snapshotFromSessionResult(CachedSessionResult entry, String versionVector) {
        NearbyResult result = entry.result();
        return new CachedNearbySnapshot(
                result.recommendId(),
                result.targetBuildings(),
                result.items(),
                result.degradeReason(),
                result.tideRuleVersion(),
                result.floorCostVersion(),
                result.generatedAt(),
                result.expiresAt(),
                result.unavailableScopes(),
                entry.validUntil(),
                versionVector
        );
    }

    private static NearbyResult materialize(CachedNearbySnapshot snapshot, String recommendId, String message) {
        return new NearbyResult(
                recommendId,
                snapshot.targetBuildings(),
                snapshot.items(),
                snapshot.degradeReason(),
                snapshot.tideRuleVersion(),
                snapshot.floorCostVersion(),
                snapshot.generatedAt(),
                snapshot.expiresAt(),
                snapshot.unavailableScopes(),
                message
        );
    }

    private static NearbyResult copyWithMessage(NearbyResult original, String message) {
        return new NearbyResult(
                original.recommendId(),
                original.targetBuildings(),
                original.items(),
                original.degradeReason(),
                original.tideRuleVersion(),
                original.floorCostVersion(),
                original.generatedAt(),
                original.expiresAt(),
                original.unavailableScopes(),
                message
        );
    }

    private static NearbyOutcome awaitNearby(CompletableFuture<NearbyOutcome> shared) {
        try {
            return shared.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "等待同键检索结果时被中断");
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "同键检索失败");
        }
    }

    private static final Comparator<Reach> REACH_ORDER =
            Comparator.comparingInt((Reach r) -> r.missingCoordinate() ? 1 : 0)
                    .thenComparingInt(r -> r.origin() ? 0 : 1)
                    .thenComparingInt(Reach::costSeconds)
                    .thenComparing(Reach::buildingId);

    private static boolean hasCoordinate(TravelTimeMatrix matrix, String buildingId) {
        if (matrix == null || buildingId == null) {
            return false;
        }
        Optional<BuildingGeo> geo = matrix.findBuilding(buildingId);
        return geo.isPresent() && geo.get().coordinate() != null;
    }

    private Reach computeReach(BuildingBrief start,
                               BuildingBrief dest,
                               TravelTimeMatrix matrix,
                               boolean matrixFresh,
                               TravelMode travelMode) {
        SearchProperties.Geo geo = properties.getGeo();
        SearchProperties.Nearby nearby = properties.getNearby();
        int walkSpeed = GeoDistancePolicy.walkSpeedOrDefault(geo.getWalkSpeedMetersPerMinute());
        int rideSpeed = GeoDistancePolicy.rideSpeedOrDefault(geo.getRideSpeedMetersPerMinute());
        double detour = nearby.getDetourFactor();

        BuildingGeo startGeo = matrix == null ? null : matrix.findBuilding(start.buildingId()).orElse(null);
        BuildingGeo destGeo = matrix == null ? null : matrix.findBuilding(dest.buildingId()).orElse(null);
        GeoCoordinate startCoord = startGeo == null ? null : startGeo.coordinate();
        GeoCoordinate destCoord = destGeo == null ? null : destGeo.coordinate();
        boolean coordsKnown = startCoord != null && destCoord != null;
        boolean same = start.buildingId().trim().equals(dest.buildingId().trim());

        int walkSeconds;
        int rideSeconds;
        boolean matrixUsed = false;
        if (same) {
            Optional<TravelLeg> walkLeg = matrix == null ? Optional.empty()
                    : matrix.findLeg(start.buildingId(), dest.buildingId(), TravelMode.WALK);
            Optional<TravelLeg> rideLeg = matrix == null ? Optional.empty()
                    : matrix.findLeg(start.buildingId(), dest.buildingId(), TravelMode.RIDE);
            if (matrixFresh && walkLeg.isPresent() && rideLeg.isPresent()) {
                walkSeconds = walkLeg.get().durationSeconds();
                rideSeconds = rideLeg.get().durationSeconds();
                matrixUsed = true;
            } else {
                walkSeconds = 0;
                rideSeconds = 0;
            }
        } else {
            int estimatedWalk = coordsKnown
                    ? GeoDistancePolicy.estimateSeconds(startCoord, destCoord, walkSpeed, detour) : -1;
            int estimatedRide = coordsKnown
                    ? GeoDistancePolicy.estimateSeconds(startCoord, destCoord, rideSpeed, detour) : -1;
            Optional<TravelLeg> walkLeg = matrixFresh && matrix != null
                    ? matrix.findLeg(start.buildingId(), dest.buildingId(), TravelMode.WALK) : Optional.empty();
            Optional<TravelLeg> rideLeg = matrixFresh && matrix != null
                    ? matrix.findLeg(start.buildingId(), dest.buildingId(), TravelMode.RIDE) : Optional.empty();
            if (walkLeg.isPresent() && rideLeg.isPresent()) {
                walkSeconds = walkLeg.get().durationSeconds();
                rideSeconds = rideLeg.get().durationSeconds();
                matrixUsed = true;
            } else {
                walkSeconds = walkLeg.map(TravelLeg::durationSeconds)
                        .orElseGet(() -> estimatedWalk >= 0 ? estimatedWalk : 0);
                rideSeconds = rideLeg.map(TravelLeg::durationSeconds)
                        .orElseGet(() -> estimatedRide >= 0 ? estimatedRide : 0);
            }
        }

        boolean missingCoordinate = !same && !coordsKnown && !matrixUsed;
        int costSeconds = travelMode == TravelMode.WALK
                ? walkSeconds : travelMode == TravelMode.RIDE ? rideSeconds : Math.min(walkSeconds, rideSeconds);
        String name = dest.buildingName() == null || dest.buildingName().isBlank()
                ? dest.buildingId() : dest.buildingName();
        return new Reach(
                dest.buildingId(), name,
                minutes(walkSeconds), minutes(rideSeconds),
                walkSeconds, rideSeconds, costSeconds,
                matrixUsed ? "MATRIX" : "FALLBACK",
                missingCoordinate, same);
    }

    private boolean isMatrixFresh(TravelTimeMatrix matrix, Instant now) {
        int maxAgeHours = Math.max(1, properties.getNearby().getMatrixMaxAgeHours());
        Duration age = Duration.between(matrix.generatedAt(), now);
        return age.compareTo(Duration.ofHours(maxAgeHours)) <= 0;
    }

    private static int minutes(int seconds) {
        if (seconds <= 0) {
            return 0;
        }
        return (int) ((seconds + 59L) / 60L);
    }

    private Arrival resolveArrival(Instant arrivalInstant, String traceId) {
        OpeningSlotMapping mapping;
        try {
            mapping = cached(openingMappingCache, "current", () -> resourceQueryPort.getOpeningSlotMapping(traceId));
        } catch (UpstreamUnavailableException ex) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "无法读取开放规则时段映射");
        }
        if (mapping == null || mapping.isEmpty()) {
            mapping = OpeningSlotMapping.defaults();
        }
        OffsetDateTime local = arrivalInstant.atZone(CAMPUS_ZONE).toOffsetDateTime();
        Optional<ArrivalSlot> slot = mapping.slotAt(local.toLocalTime());
        if (slot.isEmpty()) {
            return null;
        }
        return new Arrival(local.toLocalDate(), slot.get().slot(), slot.get().periodPair());
    }

    private EligibilitySnapshot loadEligibility(LocalDate date, String slot, String traceId) {
        String key = date + "|" + slot;
        return cached(eligibilityCache, key,
                () -> resourceQueryPort.listRoomEligibility(date, slot, null, traceId));
    }

    private List<BuildingBrief> loadBuildings(String traceId) {
        try {
            return cached(buildingCache, "all", () -> resourceQueryPort.listBuildings(traceId));
        } catch (UpstreamUnavailableException ex) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "上游楼栋清单不可用");
        }
    }

    private ScopeCoverage scopeCoverageFor(String buildingId,
                                           Arrival arrival,
                                           List<UnavailableScope> scopes,
                                           List<RoomEligibility> buildingRooms) {
        if (scopes == null || scopes.isEmpty()) {
            return ScopeCoverage.NONE;
        }
        Set<String> scopedCategories = new LinkedHashSet<>();
        boolean anyMatchingScope = false;
        for (UnavailableScope scope : scopes) {
            if (scope == null || scope.buildingId() == null) {
                continue;
            }
            if (!buildingId.equals(scope.buildingId().trim())
                    || !arrival.date().equals(scope.date())
                    || !arrival.periodPair().equals(scope.periodPair() == null ? null : scope.periodPair().trim())) {
                continue;
            }
            anyMatchingScope = true;
            if (scope.venueCategory() == null) {
                // 契约要求 venueCategory 必填；缺失时无法按类别精确放行，保守视为覆盖该楼全部类别。
                return ScopeCoverage.FULLY_COVERED;
            }
            scopedCategories.add(scope.venueCategory().trim());
        }
        if (!anyMatchingScope) {
            return ScopeCoverage.NONE;
        }
        if (buildingRooms.isEmpty()) {
            // 快照中没有该楼栋任何教室记录：存在命中本楼栋的失败范围，按整楼来源失败处理，不做顺延。
            return ScopeCoverage.FULLY_COVERED;
        }
        for (RoomEligibility room : buildingRooms) {
            String category = room.venueCategory() == null ? null : room.venueCategory().trim();
            if (category == null || !scopedCategories.contains(category)) {
                // 仍有未被失败范围覆盖的 venueCategory，需保留其可用教室并允许正常顺延。
                return ScopeCoverage.PARTIAL;
            }
        }
        return ScopeCoverage.FULLY_COVERED;
    }

    private enum ScopeCoverage {
        NONE,
        PARTIAL,
        FULLY_COVERED
    }

    private List<RoomEligibility> filterArrivalEligibility(List<RoomEligibility> rooms,
                                                           Arrival arrival,
                                                           String traceId) {
        if (rooms.isEmpty()) {
            return List.of();
        }
        long budgetMs = Math.max(1, properties.getQuery().getTotalBudgetMs());
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        List<Future<Boolean>> futures = new ArrayList<>(rooms.size());
        for (RoomEligibility room : rooms) {
            futures.add(callRunner.submit(() -> checkArrivalEligibility(room.roomId(), arrival, traceId)));
        }
        List<RoomEligibility> result = new ArrayList<>();
        int unconfirmed = 0;
        for (int i = 0; i < rooms.size(); i++) {
            Future<Boolean> future = futures.get(i);
            long remaining = deadlineNanos - System.nanoTime();
            boolean allowed = false;
            try {
                Boolean checked;
                if (remaining > 0L) {
                    checked = future.get(remaining, TimeUnit.NANOSECONDS);
                } else if (future.isDone()) {
                    // 总预算已耗尽但该教室已取得结论：仍收集结果，避免误丢弃已完成的可读复核。
                    checked = future.get();
                } else {
                    future.cancel(true);
                    unconfirmed++;
                    continue;
                }
                allowed = Boolean.TRUE.equals(checked);
            } catch (TimeoutException | CancellationException ex) {
                future.cancel(true);
                unconfirmed++;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                unconfirmed++;
            } catch (ExecutionException ex) {
                // IF-A-02 不可读与等待超时/取消/预算耗尽都属于“未取得资格结论”，
                // 与返回 UNAVAILABLE/empty 的“明确不可用”分开统计。
                unconfirmed++;
                Throwable cause = ex.getCause();
                log.warn("nearby_arrival_eligibility_upstream_error traceId={} roomId={} error={}",
                        traceId, rooms.get(i).roomId(),
                        cause == null ? "null" : cause.getClass().getSimpleName());
                allowed = false;
            }
            if (allowed) {
                result.add(rooms.get(i));
            }
        }
        if (result.isEmpty() && !rooms.isEmpty() && unconfirmed == rooms.size()) {
            // IF-A-02 对全部候选均不可读：无法确认到达时刻资格，按契约 50301，不得伪装成“无候选”的 200 items=[]。
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "到达时刻资格复核上游不可用");
        }
        return result;
    }

    private boolean checkArrivalEligibility(String roomId, Arrival arrival, String traceId) {
        Optional<RoomEligibility> check;
        try {
            check = resourceQueryPort.getRoomEligibility(roomId, arrival.date(), arrival.slot(), traceId);
        } catch (UpstreamUnavailableException ex) {
            // 交由 filterArrivalEligibility 区分单间失败与 IF-A-02 整体不可用（50301）。
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("nearby_arrival_eligibility_failed traceId={} roomId={} error={}",
                    traceId, roomId, ex.getClass().getSimpleName());
            return false;
        }
        if (check.isEmpty()) {
            return false;
        }
        RoomEligibility detail = check.get();
        if (!roomId.equals(detail.roomId())) {
            log.warn("nearby_arrival_eligibility_room_mismatch traceId={} requestedRoomId={} responseRoomId={}",
                    traceId, roomId, detail.roomId());
            throw new UpstreamUnavailableException("IF-A-02 响应 roomId 与请求不一致");
        }
        return RoomEligibility.AVAILABLE.equals(detail.eligibility())
                && !detail.temporarilyClosed();
    }

    private List<SeatEvaluation> evaluateSeatsConcurrently(List<RoomEligibility> rooms,
                                                           Duration freshThreshold,
                                                           String traceId) {
        long budgetMs = Math.max(1, properties.getQuery().getTotalBudgetMs());
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        List<Future<SeatEvaluation>> futures = new ArrayList<>(rooms.size());
        for (RoomEligibility room : rooms) {
            futures.add(callRunner.submit(() -> evaluateSeat(room.roomId(), freshThreshold, traceId)));
        }
        List<SeatEvaluation> evaluations = new ArrayList<>(rooms.size());
        for (Future<SeatEvaluation> future : futures) {
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0L) {
                future.cancel(true);
                evaluations.add(SeatEvaluation.unknown(null, "QUERY_BUDGET_EXCEEDED"));
                continue;
            }
            try {
                evaluations.add(future.get(remaining, TimeUnit.NANOSECONDS));
            } catch (TimeoutException | CancellationException ex) {
                future.cancel(true);
                evaluations.add(SeatEvaluation.unknown(null, "QUERY_BUDGET_EXCEEDED"));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                evaluations.add(SeatEvaluation.unknown(null, "QUERY_INTERRUPTED"));
            } catch (ExecutionException ex) {
                evaluations.add(SeatEvaluation.unknown(null, "EVALUATION_FAILED"));
            }
        }
        return evaluations;
    }

    private SeatEvaluation evaluateSeat(String roomId, Duration freshThreshold, String traceId) {
        Optional<MonitorFrame> monitor;
        try {
            monitor = cached(monitorCache, roomId, () -> monitorQueryPort.getLatestState(roomId, traceId));
        } catch (UpstreamUnavailableException ex) {
            return SeatEvaluation.unknown(null, "MONITOR_UNAVAILABLE");
        }
        if (monitor == null || monitor.isEmpty()) {
            return SeatEvaluation.unknown(null, "NO_MONITOR_SNAPSHOT");
        }
        MonitorFrame frame = monitor.get();
        RestrictionSnapshot restrictions = null;
        boolean restrictionsUnavailable = false;
        try {
            String key = roomId + "|" + frame.layoutVersion();
            restrictions = cached(restrictionCache, key,
                    () -> governanceQueryPort.getRestrictionSnapshot(roomId, frame.layoutVersion(), traceId));
        } catch (UpstreamUnavailableException ex) {
            restrictionsUnavailable = true;
        }
        // 在 B（监测帧）与 E（限制快照）读取完成后再取判定时间（同步 #277 05bbea02）：
        // 避免读取期间新采集的帧因 captureTime > 请求起始时间被误判为负年龄过期，
        // 也避免读取期间刚超期的旧帧被继续标为 MEASURED。
        Instant evaluatedAt = clock.instant();
        return SeatAvailabilityPolicy.evaluate(
                frame, restrictions, restrictionsUnavailable, evaluatedAt, freshThreshold);
    }

    private List<RoomTideSample> loadRoomHistory(String roomId, LocalDate arrivalDate,
                                                  String slot, String traceId) {
        if (tideSamplePort == null) {
            return List.of();
        }
        try {
            List<RoomTideSample> samples = tideSamplePort.listRoomHistory(roomId, arrivalDate, slot, traceId);
            return samples == null ? List.of() : samples;
        } catch (RuntimeException ex) {
            log.warn("nearby_tide_history_failed traceId={} roomId={} error={}",
                    traceId, roomId, ex.getClass().getSimpleName());
            return List.of();
        }
    }

    private String horizon(Instant arrival, Instant now) {
        return ArrivalSeatPredictor.horizon(arrival, now);
    }

    private static List<String> orderDegrade(Set<String> degrade) {
        List<String> ordered = new ArrayList<>();
        for (String reason : List.of("NO_COORD", "NO_SAMPLE", "NO_LIVE_STATE", "QUOTA_LIMIT")) {
            if (degrade.contains(reason)) {
                ordered.add(reason);
            }
        }
        return ordered;
    }

    /**
     * 同一缓存键的并发未命中只读取一次上游（single-flight），异常不写缓存。
     */
    @SuppressWarnings("unchecked")
    private <K, V> V cached(ProjectionCache<K, V> cache, K key, Supplier<V> loader) {
        if (key == null) {
            return loader.get();
        }
        Optional<V> hit = cache.get(key);
        if (hit.isPresent()) {
            return hit.get();
        }
        ConcurrentHashMap<Object, CompletableFuture<Object>> perCache =
                inFlightProjection.computeIfAbsent(cache, c -> new ConcurrentHashMap<>());
        CompletableFuture<Object> created = new CompletableFuture<>();
        CompletableFuture<Object> existing = perCache.putIfAbsent(key, created);
        if (existing != null) {
            return (V) awaitShared(existing);
        }
        try {
            Optional<V> recheck = cache.get(key);
            if (recheck.isPresent()) {
                created.complete(recheck.get());
                return recheck.get();
            }
            V value = loader.get();
            if (value != null) {
                cache.put(key, value);
            }
            created.complete(value);
            return value;
        } catch (RuntimeException | Error ex) {
            created.completeExceptionally(ex);
            throw ex;
        } finally {
            perCache.remove(key, created);
        }
    }

    private static Object awaitShared(CompletableFuture<Object> shared) {
        try {
            return shared.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "读取上游只读投影时被中断");
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "上游只读投影不可用");
        }
    }

    private static long toMillis(int seconds) {
        return seconds <= 0 ? 0L : seconds * 1000L;
    }

    private record Arrival(LocalDate date, String slot, String periodPair) {
    }

    private record Reach(
            String buildingId,
            String buildingName,
            int walkMinutes,
            int rideMinutes,
            int walkSeconds,
            int rideSeconds,
            int costSeconds,
            String pathSource,
            boolean missingCoordinate,
            boolean origin
    ) {
    }

    private record CachedNearbySnapshot(
            String recommendId,
            List<NearbyBuilding> targetBuildings,
            List<NearbyRoomItem> items,
            List<String> degradeReason,
            String tideRuleVersion,
            String floorCostVersion,
            OffsetDateTime generatedAt,
            OffsetDateTime expiresAt,
            List<UnavailableScope> unavailableScopes,
            Instant validUntil,
            String versionVector
    ) {
        private CachedNearbySnapshot {
            targetBuildings = targetBuildings == null ? List.of() : List.copyOf(targetBuildings);
            items = items == null ? List.of() : List.copyOf(items);
            degradeReason = degradeReason == null ? List.of() : List.copyOf(degradeReason);
            unavailableScopes = unavailableScopes == null ? List.of() : List.copyOf(unavailableScopes);
        }
    }

    private record CachedSessionResult(NearbyResult result, Instant createdAt, Instant validUntil) {
    }

    private record NearbyOutcome(CachedNearbySnapshot snapshot, boolean overloaded) {
        private static NearbyOutcome normal(CachedNearbySnapshot snapshot) {
            return new NearbyOutcome(snapshot, false);
        }

        private static NearbyOutcome overload() {
            return new NearbyOutcome(null, true);
        }
    }

    /**
     * 全局令牌桶（进程内，多实例共享令牌桶需公共 Redis 组件在后续部署阶段接入）。
     * globalQps &lt;= 0 或 burst &lt;= 0 表示禁用限流。
     */
    private static final class GlobalTokenBucket {
        private final SearchProperties.Nearby nearby;
        private double permitsPerSecond;
        private double capacity;
        private double tokens;
        private long lastRefillNanos;

        private GlobalTokenBucket(SearchProperties.Nearby nearby) {
            this.nearby = nearby;
            this.permitsPerSecond = Math.max(0, nearby.getGlobalQps());
            this.capacity = Math.max(0, nearby.getGlobalBurstCapacity());
            this.tokens = this.capacity;
            this.lastRefillNanos = System.nanoTime();
        }

        private synchronized boolean tryAcquire() {
            double configuredQps = Math.max(0, nearby.getGlobalQps());
            double configuredCapacity = Math.max(0, nearby.getGlobalBurstCapacity());
            long now = System.nanoTime();
            if (configuredQps != permitsPerSecond || configuredCapacity != capacity) {
                permitsPerSecond = configuredQps;
                capacity = configuredCapacity;
                tokens = capacity;
                lastRefillNanos = now;
            }
            if (permitsPerSecond <= 0 || capacity <= 0) {
                return true;
            }
            double elapsedSeconds = Math.max(0L, now - lastRefillNanos) / 1_000_000_000.0;
            if (elapsedSeconds > 0) {
                tokens = Math.min(capacity, tokens + elapsedSeconds * permitsPerSecond);
                lastRefillNanos = now;
            }
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }
    }
}
