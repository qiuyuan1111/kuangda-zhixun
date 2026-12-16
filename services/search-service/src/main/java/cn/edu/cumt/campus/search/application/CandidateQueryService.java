package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CachedCandidateProjection;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.domain.model.SeatEvaluation;
import cn.edu.cumt.campus.search.domain.model.SortOption;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.policy.CandidateSortPolicy;
import cn.edu.cumt.campus.search.domain.policy.EligibilityPolicy;
import cn.edu.cumt.campus.search.domain.policy.SeatAvailabilityPolicy;
import cn.edu.cumt.campus.search.domain.policy.SlotPolicy;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ProjectionCache;
import cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * FR-C-001 / FR-C-002 / FR-C-003 / FR-C-004 / FR-C-005 / FR-C-007：
 * 按日期时段的候选教室查询与服务端不可用/失效过滤。
 *
 * <p>数据来源全为只读投影：A IF-A-01（资格与范围来源失败）、A IF-A-11a（时段映射）、
 * B IF-B-02（逐座最新状态）、E IF-E-03（完整布局限制快照）；C 不落库、不跨库访问、不推断资格。</p>
 *
 * <p>PR #210 评审返工：座位评估有界并发（{@link BoundedCallRunner}）+ 单次查询总耗时预算 + A/B/E 只读投影短 TTL
 * 进程内缓存；超预算或单侧不可读的教室按未知展示（recommendableFree=null），不折算为 0。</p>
 */
@Service
public class CandidateQueryService {

    private final ResourceQueryPort resourceQueryPort;
    private final MonitorQueryPort monitorQueryPort;
    private final GovernanceQueryPort governanceQueryPort;
    private final SearchProperties properties;
    private final BoundedCallRunner callRunner;
    private final ProjectionCache<String, EligibilitySnapshot> eligibilityCache;
    private final ProjectionCache<String, List<BuildingBrief>> buildingCache;
    private final ProjectionCache<LocalDate, Optional<CalendarDay>> calendarCache;
    private final ProjectionCache<String, OpeningSlotMapping> openingMappingCache;
    private final ProjectionCache<String, Optional<MonitorFrame>> monitorCache;
    private final ProjectionCache<String, RestrictionSnapshot> restrictionCache;
    /** US-C-002 热点查询缓存（当日，近实时 60 秒）。 */
    private final ProjectionCache<String, CachedCandidateProjection> hotNearCache;
    /** US-C-002 热点查询缓存（未来日期，同日远期 15 分钟）。 */
    private final ProjectionCache<String, CachedCandidateProjection> hotFarCache;
    /** single-flight：同一缓存键的并发未命中只向上游发起一次读取。 */
    private final ConcurrentHashMap<ProjectionCache<?, ?>, ConcurrentHashMap<Object, CompletableFuture<Object>>> inFlight =
            new ConcurrentHashMap<>();

    public CandidateQueryService(ResourceQueryPort resourceQueryPort,
                                 MonitorQueryPort monitorQueryPort,
                                 GovernanceQueryPort governanceQueryPort,
                                 SearchProperties properties,
                                 ProjectionCacheFactory cacheFactory) {
        this.resourceQueryPort = resourceQueryPort;
        this.monitorQueryPort = monitorQueryPort;
        this.governanceQueryPort = governanceQueryPort;
        this.properties = properties;
        this.callRunner = new BoundedCallRunner(Math.max(1, properties.getQuery().getUpstreamParallelism()));
        SearchProperties.Cache cache = properties.getCache();
        int maxEntries = Math.max(16, cache.getMaxEntries());
        this.eligibilityCache = cacheFactory.create(secondsToMillis(cache.getEligibilityTtlSeconds()), maxEntries);
        this.buildingCache = cacheFactory.create(secondsToMillis(cache.getMetadataTtlSeconds()), maxEntries);
        this.calendarCache = cacheFactory.create(secondsToMillis(cache.getMetadataTtlSeconds()), maxEntries);
        this.openingMappingCache = cacheFactory.create(secondsToMillis(cache.getMetadataTtlSeconds()), maxEntries);
        this.monitorCache = cacheFactory.create(secondsToMillis(cache.getMonitorTtlSeconds()), maxEntries);
        this.restrictionCache = cacheFactory.create(secondsToMillis(cache.getRestrictionTtlSeconds()), maxEntries);
        this.hotNearCache = cacheFactory.create(secondsToMillis(cache.getHotNearTtlSeconds()), maxEntries);
        this.hotFarCache = cacheFactory.create(secondsToMillis(cache.getHotFarTtlSeconds()), maxEntries);
    }

    @PreDestroy
    public void close() {
        callRunner.close();
    }

    public RoomListResult query(CandidateQuery query, String traceId) {
        Integer slotNo = SlotPolicy.parseSlotNo(query.slot());
        if (slotNo == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "slot 格式非法，应为 S1~S12");
        }

        validateOpenWeek(query.date(), traceId);

        if (query.building() != null && !query.building().isBlank()) {
            validateBuilding(query.building(), traceId);
        }

        String periodPair = resolvePeriodPair(query.slot(), traceId);
        String noticeSlot = SlotPolicy.toNoticeSlot(periodPair);

        Instant now = Instant.now();
        Duration freshThreshold = Duration.ofSeconds(
                Math.max(1, properties.getMonitor().getFreshThresholdSeconds()));

        // US-C-002 热点查询缓存：以（日期、时段、教学楼）为键，缓存“资格过滤 + 逐座评估”后的候选基线；
        // minFree / sort / page / pageSize 每次在该基线上重新派生，筛选面板联动刷新不重复访问 A/B/E。
        String hotKey = hotKey(query);
        ProjectionCache<String, CachedCandidateProjection> hotCache = hotCacheFor(query.date());
        Optional<CachedCandidateProjection> cachedProjection = hotCache.get(hotKey);
        if (cachedProjection.isPresent() && isProjectionStillFresh(cachedProjection.get(), now, freshThreshold)) {
            return deriveResult(query, cachedProjection.get().candidates(),
                    cachedProjection.get().unavailableScopes());
        }
        if (cachedProjection.isPresent()) {
            // 缓存条目中的监测快照已超出有效时限：立即失效并重算，不延长资格或时效。
            hotCache.remove(hotKey);
        }

        EligibilitySnapshot snapshot;
        try {
            snapshot = loadEligibility(query.date(), query.slot(), query.building(), traceId);
        } catch (UpstreamUnavailableException ex) {
            // A 资格投影完全不可读且无缓存：无法产生候选列表，按契约返回 50301。
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "上游资格投影不可用，无法查询候选教室");
        }

        List<UnavailableScope> scopes = snapshot.unavailableScopes() == null
                ? List.of() : snapshot.unavailableScopes();

        List<RoomEligibility> eligibleRooms = new ArrayList<>();
        for (RoomEligibility room : snapshot.items()) {
            if (EligibilityPolicy.isAvailable(room, query.date(), periodPair, scopes)) {
                eligibleRooms.add(room);
            }
        }

        List<SeatEvaluation> evaluations = evaluateSeatsConcurrently(eligibleRooms, now, freshThreshold, traceId);

        List<RoomCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < eligibleRooms.size(); i++) {
            RoomEligibility room = eligibleRooms.get(i);
            SeatEvaluation evaluation = evaluations.get(i);
            candidates.add(new RoomCandidate(
                    room.roomId(),
                    room.buildingId(),
                    room.floor(),
                    room.roomNo(),
                    RoomEligibility.AVAILABLE,
                    noticeSlot,
                    evaluation.recommendableFree(),
                    evaluation.latestCaptureTime(),
                    evaluation.stale(),
                    null
            ));
        }

        if (allFresh(evaluations)) {
            hotCache.put(hotKey, new CachedCandidateProjection(
                    fingerprint(snapshot, periodPair, noticeSlot), candidates, scopes));
        }

        return deriveResult(query, candidates, scopes);
    }

    private RoomListResult deriveResult(CandidateQuery query,
                                        List<RoomCandidate> baseline,
                                        List<UnavailableScope> scopes) {
        List<RoomCandidate> candidates = new ArrayList<>(baseline);
        // minFree：0 不筛选；未知（null）按不满足处理。
        if (query.minFree() > 0) {
            candidates.removeIf(c -> c.recommendableFree() == null || c.recommendableFree() < query.minFree());
        }

        SortOption sortOption = SortOption.parse(query.sort());
        candidates.sort(CandidateSortPolicy.comparator(sortOption));
        String sortRule = sortOption.ruleText();

        int total = candidates.size();
        long fromLong = ((long) query.page() - 1L) * (long) query.pageSize();
        int fromIndex = (int) Math.min(fromLong, total);
        int toIndex = (int) Math.min((long) fromIndex + query.pageSize(), total);
        List<RoomCandidate> pageItems = new ArrayList<>();
        for (RoomCandidate c : candidates.subList(fromIndex, toIndex)) {
            pageItems.add(new RoomCandidate(
                    c.roomId(), c.building(), c.floor(), c.roomNo(), c.eligibility(),
                    c.noticeSlot(), c.recommendableFree(), c.latestCaptureTime(), c.stale(), sortRule
            ));
        }

        return new RoomListResult(pageItems, query.page(), query.pageSize(), total, sortRule, scopes);
    }

    private String hotKey(CandidateQuery query) {
        return query.date() + "|" + (query.slot() == null ? "" : query.slot().trim())
                + "|" + (query.building() == null ? "" : query.building().trim());
    }

    private ProjectionCache<String, CachedCandidateProjection> hotCacheFor(LocalDate date) {
        return date.equals(LocalDate.now()) ? hotNearCache : hotFarCache;
    }

    private boolean isProjectionStillFresh(CachedCandidateProjection projection,
                                           Instant now,
                                           Duration freshThreshold) {
        for (RoomCandidate candidate : projection.candidates()) {
            if (candidate.stale() != StaleState.FRESH) {
                return false;
            }
            if (candidate.latestCaptureTime() == null) {
                return false;
            }
            Duration age = Duration.between(candidate.latestCaptureTime().toInstant(), now);
            if (age.isNegative() || age.compareTo(freshThreshold) > 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean allFresh(List<SeatEvaluation> evaluations) {
        for (SeatEvaluation evaluation : evaluations) {
            if (evaluation.stale() != StaleState.FRESH || evaluation.recommendableFree() == null) {
                return false;
            }
        }
        return true;
    }

    private static String fingerprint(EligibilitySnapshot snapshot,
                                      String periodPair,
                                      String noticeSlot) {
        return (snapshot.snapshotVersion() == null ? "" : snapshot.snapshotVersion())
                + "|" + periodPair + "|" + noticeSlot;
    }

    private List<SeatEvaluation> evaluateSeatsConcurrently(List<RoomEligibility> rooms,
                                                           Instant now,
                                                           Duration freshThreshold,
                                                           String traceId) {
        if (rooms.isEmpty()) {
            return List.of();
        }
        long budgetMs = Math.max(1, properties.getQuery().getTotalBudgetMs());
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        List<Future<SeatEvaluation>> futures = new ArrayList<>(rooms.size());
        for (RoomEligibility room : rooms) {
            futures.add(callRunner.submit(() -> evaluateSeats(room.roomId(), now, freshThreshold, traceId)));
        }
        List<SeatEvaluation> evaluations = new ArrayList<>(rooms.size());
        for (Future<SeatEvaluation> future : futures) {
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                future.cancel(true);
                evaluations.add(SeatEvaluation.unknown(null, "QUERY_BUDGET_EXCEEDED"));
                continue;
            }
            try {
                evaluations.add(future.get(remainingNanos, TimeUnit.NANOSECONDS));
            } catch (TimeoutException ex) {
                future.cancel(true);
                evaluations.add(SeatEvaluation.unknown(null, "QUERY_BUDGET_EXCEEDED"));
            } catch (CancellationException ex) {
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

    private SeatEvaluation evaluateSeats(String roomId, Instant now, Duration freshThreshold, String traceId) {
        Optional<MonitorFrame> monitor;
        try {
            monitor = loadMonitor(roomId, traceId);
        } catch (UpstreamUnavailableException ex) {
            // B 单侧不可读：按未知展示，不折算为 0（BR-C-003）。
            return SeatEvaluation.unknown(null, "MONITOR_UNAVAILABLE");
        }
        if (monitor.isEmpty()) {
            return SeatEvaluation.unknown(null, "NO_MONITOR_SNAPSHOT");
        }
        MonitorFrame frame = monitor.get();
        RestrictionSnapshot restrictions = null;
        boolean restrictionsUnavailable = false;
        try {
            restrictions = loadRestriction(roomId, frame.layoutVersion(), traceId);
        } catch (UpstreamUnavailableException ex) {
            // E 单侧不可读：限制未知则无法确认未被暂停推荐 → 空座未知，保留 stale 标注。
            restrictionsUnavailable = true;
        }
        return SeatAvailabilityPolicy.evaluate(frame, restrictions, restrictionsUnavailable, now, freshThreshold);
    }

    private String resolvePeriodPair(String slot, String traceId) {
        OpeningSlotMapping mapping = cached(openingMappingCache, "current", () -> loadOpeningMapping(traceId));
        String periodPair = mapping.periodPairFor(slot);
        if (periodPair == null) {
            // 映射只来自 A 规则（为空时 loadOpeningMapping 已回退冻结默认口径）；非空但缺项按 40001，不猜测。
            throw new BizException(ErrorCode.BAD_REQUEST, "不支持的教学时段编号: " + slot);
        }
        return periodPair;
    }

    private OpeningSlotMapping loadOpeningMapping(String traceId) {
        try {
            OpeningSlotMapping mapping = resourceQueryPort.getOpeningSlotMapping(traceId);
            if (mapping == null || mapping.isEmpty()) {
                // 仅当 A 规则未返回 doubleSlots 时使用冻结默认口径（S1~S10）。
                return OpeningSlotMapping.defaults();
            }
            return mapping;
        } catch (UpstreamUnavailableException ex) {
            // 规则读取失败时无法确认时段映射，不得猜测；按不可用处理。
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "无法读取开放规则时段映射");
        }
    }

    private EligibilitySnapshot loadEligibility(LocalDate date, String slot, String building, String traceId) {
        String key = date + "|" + (slot == null ? "" : slot.trim()) + "|" + (building == null ? "" : building.trim());
        return cached(eligibilityCache, key,
                () -> resourceQueryPort.listRoomEligibility(date, slot, building, traceId));
    }

    private Optional<CalendarDay> loadCalendarDay(LocalDate date, String traceId) {
        return cached(calendarCache, date, () -> resourceQueryPort.findCalendarDay(date, traceId));
    }

    private List<BuildingBrief> loadBuildings(String traceId) {
        return cached(buildingCache, "all", () -> resourceQueryPort.listBuildings(traceId));
    }

    private Optional<MonitorFrame> loadMonitor(String roomId, String traceId) {
        return cached(monitorCache, roomId, () -> monitorQueryPort.getLatestState(roomId, traceId));
    }

    private RestrictionSnapshot loadRestriction(String roomId, Integer layoutVersion, String traceId) {
        String key = roomId + "|" + layoutVersion;
        return cached(restrictionCache, key,
                () -> governanceQueryPort.getRestrictionSnapshot(roomId, layoutVersion, traceId));
    }

    /**
     * 同一缓存键的并发未命中只向上游读取一次（single-flight）：首个调用方执行 loader，
     * 其余并发方等待同一结果；loader 抛出的异常原样传播且不写入缓存。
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
                inFlight.computeIfAbsent(cache, c -> new ConcurrentHashMap<>());
        CompletableFuture<Object> created = new CompletableFuture<>();
        CompletableFuture<Object> existing = perCache.putIfAbsent(key, created);
        if (existing != null) {
            return (V) awaitShared(existing);
        }
        try {
            // 拿到 single-flight 槽位后复查缓存：上一个 loader 可能刚在“本次 cache.get 未命中”
            // 与此处 putIfAbsent 之间完成写入并移除了 in-flight 记录，避免重复访问上游。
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

    private void validateOpenWeek(LocalDate date, String traceId) {
        if (!properties.getOpenWeek().isEnabled()) {
            return;
        }
        Optional<CalendarDay> calendarDay;
        try {
            calendarDay = loadCalendarDay(date, traceId);
        } catch (UpstreamUnavailableException ex) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "无法校验开放周，上游校历不可用");
        }
        if (calendarDay == null || calendarDay.isEmpty() || calendarDay.get().academicWeek() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "查询日期不在 A 开放周内");
        }
    }

    private void validateBuilding(String building, String traceId) {
        List<BuildingBrief> buildings;
        try {
            buildings = loadBuildings(traceId);
        } catch (UpstreamUnavailableException ex) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "上游楼栋清单不可用");
        }
        boolean found = buildings != null && buildings.stream()
                .filter(java.util.Objects::nonNull)
                .anyMatch(b -> building.trim().equals(b.buildingId()));
        if (!found) {
            throw new BizException(ErrorCode.NOT_FOUND, "楼宇不存在或已停用");
        }
    }

    private static long secondsToMillis(int seconds) {
        return seconds <= 0 ? 0L : seconds * 1000L;
    }
}
