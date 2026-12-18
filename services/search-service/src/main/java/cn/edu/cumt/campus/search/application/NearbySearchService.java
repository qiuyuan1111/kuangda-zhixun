package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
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
import cn.edu.cumt.campus.search.domain.model.SeatEvaluation;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import cn.edu.cumt.campus.search.domain.model.TravelLeg;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrix;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.policy.EligibilityPolicy;
import cn.edu.cumt.campus.search.domain.policy.GeoDistancePolicy;
import cn.edu.cumt.campus.search.domain.policy.NearbySortPolicy;
import cn.edu.cumt.campus.search.domain.policy.SeatAvailabilityPolicy;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ProjectionCache;
import cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.domain.port.TravelTimeMatrixStore;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * FR-C-011 / C-08 IF-C-04：两级就近检索（先定楼、再楼内排序）。
 *
 * <p>楼级只比较一次可达代价：优先读本地离线耗时矩阵（24h 内），矩阵缺失/超龄时按直线距离×1.25 估算并标 FALLBACK；
 * 在线查询绝不调用高德。默认只尝试最近 1 栋教学楼，无可用候选时按距离顺延，最多 2 栋；A 来源失败范围不做顺延。
 * 楼内候选只包含 A IF-A-01 与到达时刻 IF-A-02 双重复核均为 AVAILABLE 的教室，按楼层代价→空座→概率→房间号排序，
 * 绝不跨楼混排；返回最多 5 间候选。</p>
 *
 * <p>到达时空座预测（C-10 历史样本）与推荐消耗台账/配额（C-12）尚未接入：本轮如实标注 NO_SAMPLE /
 * INSUFFICIENT / 区间 null / selectedCount=0，不以默认值补空。</p>
 */
@Service
public class NearbySearchService {

    private static final Logger log = LoggerFactory.getLogger(NearbySearchService.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int REALTIME_WINDOW_SECONDS = 30 * 60;
    private static final int FOUR_HOURS = 4 * 60 * 60;

    private final ResourceQueryPort resourceQueryPort;
    private final MonitorQueryPort monitorQueryPort;
    private final GovernanceQueryPort governanceQueryPort;
    private final TravelTimeMatrixStore matrixStore;
    private final SearchProperties properties;
    private final Clock clock;
    private final BoundedCallRunner callRunner;
    private final ProjectionCache<String, List<BuildingBrief>> buildingCache;
    private final ProjectionCache<String, OpeningSlotMapping> openingMappingCache;
    private final ProjectionCache<String, EligibilitySnapshot> eligibilityCache;
    private final ProjectionCache<String, Optional<MonitorFrame>> monitorCache;
    private final ProjectionCache<String, RestrictionSnapshot> restrictionCache;

    @Autowired
    public NearbySearchService(ResourceQueryPort resourceQueryPort,
                               MonitorQueryPort monitorQueryPort,
                               GovernanceQueryPort governanceQueryPort,
                               TravelTimeMatrixStore matrixStore,
                               SearchProperties properties,
                               ProjectionCacheFactory cacheFactory) {
        this(resourceQueryPort, monitorQueryPort, governanceQueryPort, matrixStore, properties, cacheFactory,
                Clock.systemUTC());
    }

    NearbySearchService(ResourceQueryPort resourceQueryPort,
                        MonitorQueryPort monitorQueryPort,
                        GovernanceQueryPort governanceQueryPort,
                        TravelTimeMatrixStore matrixStore,
                        SearchProperties properties,
                        ProjectionCacheFactory cacheFactory,
                        Clock clock) {
        this.resourceQueryPort = resourceQueryPort;
        this.monitorQueryPort = monitorQueryPort;
        this.governanceQueryPort = governanceQueryPort;
        this.matrixStore = matrixStore;
        this.properties = properties;
        this.clock = clock;
        this.callRunner = new BoundedCallRunner(Math.max(1, properties.getQuery().getUpstreamParallelism()));
        SearchProperties.Cache cache = properties.getCache();
        int maxEntries = Math.max(16, cache.getMaxEntries());
        this.buildingCache = cacheFactory.create(toMillis(cache.getMetadataTtlSeconds()), maxEntries);
        this.openingMappingCache = cacheFactory.create(toMillis(cache.getMetadataTtlSeconds()), maxEntries);
        this.eligibilityCache = cacheFactory.create(toMillis(cache.getEligibilityTtlSeconds()), maxEntries);
        this.monitorCache = cacheFactory.create(toMillis(cache.getMonitorTtlSeconds()), maxEntries);
        this.restrictionCache = cacheFactory.create(toMillis(cache.getRestrictionTtlSeconds()), maxEntries);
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
        BuildingBrief start = null;
        Map<String, BuildingBrief> byId = new LinkedHashMap<>();
        if (buildings != null) {
            for (BuildingBrief brief : buildings) {
                if (brief == null || brief.buildingId() == null || brief.buildingId().isBlank()) {
                    continue;
                }
                byId.putIfAbsent(brief.buildingId().trim(), brief);
            }
        }
        start = byId.get(startId);
        if (start == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "起点楼不存在或已停用");
        }

        Optional<TravelTimeMatrix> matrixOpt = matrixStore.current();
        TravelTimeMatrix matrix = matrixOpt.orElse(null);
        boolean matrixFresh = matrix != null && isMatrixFresh(matrix, now);

        Reach startReach = computeReach(start, start, matrix, matrixFresh, query.travelMode());
        List<Reach> ordered = new ArrayList<>();
        if (query.sameBuildingOnly()) {
            ordered.add(startReach);
        } else {
            for (BuildingBrief brief : byId.values()) {
                if (!"TEACHING".equalsIgnoreCase(brief.buildingType())) {
                    continue;
                }
                ordered.add(brief.buildingId().trim().equals(start.buildingId().trim())
                        ? startReach
                        : computeReach(start, brief, matrix, matrixFresh, query.travelMode()));
            }
            ordered.sort(REACH_ORDER);
        }

        SearchProperties.Nearby nearby = properties.getNearby();
        int maxAttempts = query.sameBuildingOnly() ? 1 : Math.max(1, nearby.getMaxTargetBuildings());
        int maxCandidates = Math.max(1, nearby.getMaxCandidates());
        Duration freshThreshold = Duration.ofSeconds(
                Math.max(1, properties.getMonitor().getFreshThresholdSeconds()));

        List<NearbyBuilding> targets = new ArrayList<>();
        List<NearbyRoomItem> items = List.of();
        Set<String> degrade = new LinkedHashSet<>();
        Set<UnavailableScope> unavailableScopes = new LinkedHashSet<>();
        String horizonForExpiry = "SAME_DAY";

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
                String basis = "REALTIME".equals(horizon) && freeSeatNow != null ? "MEASURED" : "HISTORICAL";
                buildingItems.add(new NearbyRoomItem(
                        room.roomId(),
                        room.buildingId(),
                        room.floor(),
                        room.roomNo(),
                        RoomEligibility.AVAILABLE,
                        freeSeatNow,
                        null,
                        null,
                        "INSUFFICIENT",
                        horizon,
                        basis,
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

        // 历史样本/预测集成本轮未接入：如实标注样本不足，绝不以默认值补空。
        degrade.add("NO_SAMPLE");
        List<String> orderedDegrade = orderDegrade(degrade);
        Instant generated = now;
        OffsetDateTime generatedAt = generated.atZone(CAMPUS_ZONE).toOffsetDateTime();
        int expiresSeconds = "REALTIME".equals(horizonForExpiry)
                ? Math.max(1, nearby.getRealtimeExpiresSeconds())
                : Math.max(1, nearby.getFreshDayExpiresSeconds());
        OffsetDateTime expiresAt = generated.plusSeconds(expiresSeconds).atZone(CAMPUS_ZONE).toOffsetDateTime();
        String recommendId = "r-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        return new NearbyResult(
                recommendId,
                targets,
                items,
                orderedDegrade,
                nearby.getTideRuleVersion(),
                nearby.getFloorCostVersion(),
                generatedAt,
                expiresAt,
                new ArrayList<>(unavailableScopes)
        );
    }

    private static final Comparator<Reach> REACH_ORDER =
            Comparator.comparingInt((Reach r) -> r.missingCoordinate() ? 1 : 0)
                    .thenComparingInt(r -> r.origin() ? 0 : 1)
                    .thenComparingInt(Reach::costSeconds)
                    .thenComparing(Reach::buildingId);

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
            // 全部候选均未取得到达时刻资格结论且无可用结果：按契约 50301，不得伪装成“无候选”的 200 items=[]。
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
        // 在 B（监测帧）与 E（限制快照）读取完成后再取判定时间：
        // 避免读取期间新采集的帧因 captureTime > 请求起始时间被误判为负年龄过期，
        // 也避免读取期间刚超期的旧帧被继续标为 MEASURED。
        Instant evaluatedAt = clock.instant();
        return SeatAvailabilityPolicy.evaluate(
                frame, restrictions, restrictionsUnavailable, evaluatedAt, freshThreshold);
    }

    private String horizon(Instant arrival, Instant now) {
        Duration diff = Duration.between(now, arrival);
        if (diff.isNegative()) {
            diff = Duration.ZERO;
        }
        if (diff.getSeconds() <= REALTIME_WINDOW_SECONDS) {
            return "REALTIME";
        }
        LocalDate arrivalDate = arrival.atZone(CAMPUS_ZONE).toLocalDate();
        LocalDate nowDate = now.atZone(CAMPUS_ZONE).toLocalDate();
        if (!arrivalDate.equals(nowDate) || diff.getSeconds() > FOUR_HOURS) {
            return "OUT_OF_RANGE";
        }
        return "SAME_DAY";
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

    private <K, V> V cached(ProjectionCache<K, V> cache, K key, Supplier<V> loader) {
        if (key == null) {
            return loader.get();
        }
        Optional<V> hit = cache.get(key);
        if (hit.isPresent()) {
            return hit.get();
        }
        V value = loader.get();
        if (value != null) {
            cache.put(key, value);
        }
        return value;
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
}