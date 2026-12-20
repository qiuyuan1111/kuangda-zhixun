package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import cn.edu.cumt.campus.search.domain.model.SortOption;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.policy.CandidateSortPolicy;
import cn.edu.cumt.campus.search.domain.port.CandidateSortPort;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CandidateQueryServiceTest {

    private static final LocalDate DATE = LocalDate.parse("2026-12-17");
    private static final String TRACE = "trace-test";

    private FakeResource resource;
    private FakeMonitor monitor;
    private FakeGovernance governance;
    private SearchProperties properties;
    private CandidateQueryService service;

    @BeforeEach
    void setUp() {
        resource = new FakeResource();
        monitor = new FakeMonitor();
        governance = new FakeGovernance();
        properties = new SearchProperties();
        service = new CandidateQueryService(resource, monitor, governance, properties,
                new cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory());
    }

    private static RoomEligibility room(String roomId, String building, String eligibility, boolean closed, String category) {
        return new RoomEligibility(roomId, building, building + "楼", 3, "305", category,
                eligibility, null, closed, "NTC-1", "RULE-1", "2026-12-17T08:00:00+08:00", "2026-12-17T22:00:00+08:00");
    }

    private static CandidateQuery query(String building, int minFree, String sort, int page, int pageSize) {
        return new CandidateQuery(DATE, "S3", building, minFree, sort, page, pageSize);
    }

    @Test
    void excludesUnavailableTemporarilyClosedAndScopeFailedRooms() {
        resource.items = List.of(
                room("J1-305", "J1", RoomEligibility.AVAILABLE, true, "公用多媒体"),
                room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-307", "J1", RoomEligibility.UNAVAILABLE, false, "公用多媒体"),
                room("J2-201", "J2", RoomEligibility.AVAILABLE, false, "自习室")
        );
        resource.scopes = List.of(new UnavailableScope("C1", "J2", "自习室", DATE, "3-4", "SOURCE_UNAVAILABLE"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));
        monitor.frames.put("J2-201", freshFrame("J2-201", 30));

        RoomListResult result = service.query(query(null, 0, null, 1, 20), TRACE);

        assertEquals(1, result.total());
        assertEquals("J1-306", result.items().get(0).roomId());
        assertEquals("S3-S4", result.items().get(0).noticeSlot());
        assertEquals("AVAILABLE", result.items().get(0).eligibility());
        assertEquals(List.of(resource.scopes.get(0)), result.unavailableScopes());
    }

    @Test
    void minFreeFiltersAndUnknownDoesNotCountAsZero() {
        resource.items = List.of(
                room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-307", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-308", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体")
        );
        monitor.frames.put("J1-306", freshFrame("J1-306", 2));
        monitor.frames.put("J1-307", freshFrame("J1-307", 10));
        // J1-308 无监测快照 → 未知 null

        RoomListResult result = service.query(query(null, 1, null, 1, 20), TRACE);

        assertEquals(2, result.total());
        assertEquals("J1-307", result.items().get(0).roomId());
        assertEquals("J1-306", result.items().get(1).roomId());

        RoomListResult noFilter = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(3, noFilter.total());
        RoomCandidate unknown = noFilter.items().stream().filter(c -> c.roomId().equals("J1-308")).findFirst().orElseThrow();
        assertNull(unknown.recommendableFree());
        assertEquals(StaleState.UNKNOWN, unknown.stale());
        assertNull(unknown.latestCaptureTime());
    }

    @Test
    void expiredMonitorKeepsCaptureTimeAndIsFilteredByMinFree() {
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        Instant old = Instant.now().minusSeconds(600);
        monitor.frames.put("J1-306", new MonitorFrame("J1-306", 1, old,
                List.of(new SeatState("P1", SeatState.AVAILABLE, true))));

        RoomListResult result = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(1, result.total());
        RoomCandidate c = result.items().get(0);
        assertEquals(StaleState.EXPIRED, c.stale());
        assertNull(c.recommendableFree());
        assertEquals(old, c.latestCaptureTime().toInstant());

        assertEquals(0, service.query(query(null, 1, null, 1, 20), TRACE).total());
    }

    @Test
    void monitorUpdatedDuringReadUsesPostReadEvaluationTime() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-17T10:00:00Z"));
        service.useClock(clock);
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        Instant capture = Instant.parse("2026-12-17T10:00:02Z");
        monitor.frames.put("J1-306", frameAt("J1-306", capture, 12));
        // B 读取期间发布新帧（采集时刻晚于查询开始），读取完成后时钟已到 10:00:03。
        monitor.onGet = () -> clock.advanceSeconds(3);

        RoomCandidate candidate = service.query(query(null, 0, null, 1, 20), TRACE).items().get(0);
        assertEquals(StaleState.FRESH, candidate.stale());
        assertEquals(12, candidate.recommendableFree());
        assertEquals(capture, candidate.latestCaptureTime().toInstant());
    }

    @Test
    void monitorFrameExpiringDuringReadUsesPostReadEvaluationTime() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-17T10:00:00Z"));
        service.useClock(clock);
        properties.getMonitor().setFreshThresholdSeconds(90);
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        Instant capture = Instant.parse("2026-12-17T09:58:31Z"); // 开始读取时 89s，读取完成后 94s
        monitor.frames.put("J1-306", frameAt("J1-306", capture, 12));
        monitor.onGet = () -> clock.advanceSeconds(5);

        RoomCandidate candidate = service.query(query(null, 0, null, 1, 20), TRACE).items().get(0);
        assertEquals(StaleState.EXPIRED, candidate.stale());
        assertNull(candidate.recommendableFree());
        assertEquals(capture, candidate.latestCaptureTime().toInstant());
    }

    @Test
    void hotCacheAndFirstEvaluationUseSameTimeRuleAfterClockAdvance() {
        properties.getCache().setEligibilityTtlSeconds(300);
        properties.getCache().setMonitorTtlSeconds(300);
        properties.getCache().setRestrictionTtlSeconds(300);
        properties.getMonitor().setFreshThresholdSeconds(90);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-17T10:00:00Z"));
        service = new CandidateQueryService(resource, monitor, governance, properties,
                new cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory());
        service.useClock(clock);
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        Instant capture = Instant.parse("2026-12-17T09:59:55Z");
        monitor.frames.put("J1-306", frameAt("J1-306", capture, 12));

        RoomCandidate first = service.query(query(null, 0, null, 1, 20), TRACE).items().get(0);
        assertEquals(StaleState.FRESH, first.stale());
        assertEquals(12, first.recommendableFree());
        int monitorCalls = monitor.calls.get();

        // 投影 TTL 仍有效但监测采集时刻已超过 90s：热点命中与重新评估都必须按同一当前时刻判定为过期。
        clock.advanceSeconds(100);
        RoomCandidate second = service.query(query(null, 0, null, 1, 20), TRACE).items().get(0);
        assertEquals(StaleState.EXPIRED, second.stale());
        assertNull(second.recommendableFree());
        assertEquals(capture, second.latestCaptureTime().toInstant());
        assertEquals(monitorCalls, monitor.calls.get(), "应复用未过期的 B 投影并在当前时刻重新判定时效");
    }

    @Test
    void sortsAndPaginates() {
        resource.items = List.of(
                room("J2-201", "J2", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-305", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体")
        );
        monitor.frames.put("J2-201", freshFrame("J2-201", 9));
        monitor.frames.put("J1-305", freshFrame("J1-305", 9));
        monitor.frames.put("J1-306", freshFrame("J1-306", 2));

        RoomListResult first = service.query(query(null, 0, "FREE_DESC", 1, 2), TRACE);
        assertEquals(3, first.total());
        assertEquals(2, first.items().size());
        assertEquals("J1-305", first.items().get(0).roomId());
        assertEquals("J2-201", first.items().get(1).roomId());
        assertTrue(first.sortRule().contains("空座数降序"));
        assertTrue(first.items().get(0).sortRule().contains("空座数降序"));

        RoomListResult second = service.query(query(null, 0, "FREE_DESC", 2, 2), TRACE);
        assertEquals(1, second.items().size());
        assertEquals("J1-306", second.items().get(0).roomId());

        RoomListResult loc = service.query(query(null, 0, "LOCATION_ASC", 1, 20), TRACE);
        assertEquals("J1-305", loc.items().get(0).roomId());
        assertEquals("J1-306", loc.items().get(1).roomId());
        assertEquals("J2-201", loc.items().get(2).roomId());
    }

    @Test
    void replacedSortPortReturningNewListDrivesContractTieOrderAndPagination() {
        resource.items = List.of(
                room("J2-201", "J2", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-305", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体")
        );
        monitor.frames.put("J2-201", freshFrame("J2-201", 9));
        monitor.frames.put("J1-305", freshFrame("J1-305", 9));
        monitor.frames.put("J1-306", freshFrame("J1-306", 2));

        AtomicInteger sortCalls = new AtomicInteger();
        AtomicInteger annotateCalls = new AtomicInteger();
        // 契约 FREE_DESC：空座数降序（未知置末），并列按教学楼编码、房间号升序；
        // 替代实现返回新列表且不修改入参，用于验证服务确实使用返回值排序与分页。
        CandidateSortPort replacedSort = new CandidateSortPort() {
            @Override
            public Comparator<RoomCandidate> comparator(SortOption option) {
                return CandidateSortPolicy.comparator(option);
            }

            @Override
            public List<RoomCandidate> sort(List<RoomCandidate> candidates, SortOption option) {
                sortCalls.incrementAndGet();
                List<RoomCandidate> copy = new ArrayList<>(candidates);
                copy.sort(comparator(option));
                return copy;
            }

            @Override
            public List<RoomCandidate> annotate(List<RoomCandidate> sorted, SortOption option) {
                annotateCalls.incrementAndGet();
                return CandidateSortPolicy.annotate(sorted, option);
            }

            @Override
            public String ruleText(SortOption option) {
                return option.ruleText();
            }
        };
        CandidateQueryService replacedService = new CandidateQueryService(resource, monitor, governance,
                properties, new cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory(),
                replacedSort);

        RoomListResult firstPage = replacedService.query(query(null, 0, "FREE_DESC", 1, 2), TRACE);
        assertEquals(1, sortCalls.get(), "服务必须调用替换排序端口");
        assertEquals(1, annotateCalls.get());
        assertEquals(3, firstPage.total());
        assertEquals(List.of("J1-305", "J2-201"),
                firstPage.items().stream().map(RoomCandidate::roomId).toList(),
                "替代实现返回新列表时，分页必须基于返回值且遵循 FREE_DESC 并列升序口径");
        assertEquals(SortOption.FREE_DESC.ruleText(), firstPage.sortRule());
        assertTrue(firstPage.items().stream()
                .allMatch(c -> SortOption.FREE_DESC.ruleText().equals(c.sortRule())));

        RoomListResult secondPage = replacedService.query(query(null, 0, "FREE_DESC", 2, 2), TRACE);
        assertEquals(3, secondPage.total());
        assertEquals(List.of("J1-306"),
                secondPage.items().stream().map(RoomCandidate::roomId).toList());
        assertEquals(SortOption.FREE_DESC.ruleText(), secondPage.sortRule());
        assertEquals(2, sortCalls.get());
        assertEquals(2, annotateCalls.get());

        // 默认实现仍按原并列规则 building/roomNo/roomId 升序，不受替换影响。
        RoomListResult defaultResult = service.query(query(null, 0, "FREE_DESC", 1, 20), TRACE);
        assertEquals(List.of("J1-305", "J2-201", "J1-306"),
                defaultResult.items().stream().map(RoomCandidate::roomId).toList());
    }

    @Test
    void sortRuleAnnotatesDataAndEveryItemWithUnknownLast() {
        resource.items = List.of(
                roomWithLocation("J2-201", "J2", 2, "201"),
                roomWithLocation("J1-306", "J1", 3, "306"),
                roomWithLocation("J1-305", "J1", 3, "305")
        );
        monitor.frames.put("J1-305", freshFrame("J1-305", 5));
        monitor.frames.put("J1-306", freshFrame("J1-306", 5));
        // J2-201 无监测快照 → recommendableFree=null，FREE_DESC 下置末。

        String freeRule = "可推荐空座数降序；并列按教学楼编码、房间号升序；未知置末";
        RoomListResult freeDesc = service.query(query(null, 0, "FREE_DESC", 1, 20), TRACE);
        assertEquals(List.of("J1-305", "J1-306", "J2-201"),
                freeDesc.items().stream().map(RoomCandidate::roomId).toList());
        assertEquals(freeRule, freeDesc.sortRule());
        assertTrue(freeDesc.items().stream().allMatch(c -> freeRule.equals(c.sortRule())),
                "数据与每个列表项均须回显本次排序依据");

        String locationRule = "教学楼编码、楼层、房间号升序";
        RoomListResult locationAsc = service.query(query(null, 0, "LOCATION_ASC", 1, 20), TRACE);
        assertEquals(List.of("J1-305", "J1-306", "J2-201"),
                locationAsc.items().stream().map(RoomCandidate::roomId).toList());
        assertEquals(locationRule, locationAsc.sortRule());
        assertTrue(locationAsc.items().stream().allMatch(c -> locationRule.equals(c.sortRule())));

        // 缺省 sort 等价 FREE_DESC，排序依据文案与显式传入一致。
        RoomListResult defaulted = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(freeRule, defaulted.sortRule());
    }

    @Test
    void filterSortAndPaginationKeepOrderAndSortRuleConsistent() {
        resource.items = List.of(
                roomWithLocation("J1-301", "J1", 3, "301"),
                roomWithLocation("J1-302", "J1", 3, "302"),
                roomWithLocation("J1-303", "J1", 3, "303"),
                roomWithLocation("J1-304", "J1", 3, "304")
        );
        monitor.frames.put("J1-301", freshFrame("J1-301", 2));
        monitor.frames.put("J1-302", freshFrame("J1-302", 5));
        monitor.frames.put("J1-303", freshFrame("J1-303", 5));
        // J1-304 无监测 → null，minFree=5 时被筛除

        RoomListResult filtered = service.query(query(null, 5, "FREE_DESC", 1, 20), TRACE);
        assertEquals(2, filtered.total());
        assertEquals(List.of("J1-302", "J1-303"),
                filtered.items().stream().map(RoomCandidate::roomId).toList());

        RoomListResult page1 = service.query(query(null, 0, "FREE_DESC", 1, 3), TRACE);
        RoomListResult page2 = service.query(query(null, 0, "FREE_DESC", 2, 3), TRACE);
        assertEquals(4, page1.total());
        assertEquals(List.of("J1-302", "J1-303", "J1-301"),
                page1.items().stream().map(RoomCandidate::roomId).toList());
        assertEquals(List.of("J1-304"),
                page2.items().stream().map(RoomCandidate::roomId).toList());
        assertTrue(page2.items().stream().allMatch(c -> page1.sortRule().equals(c.sortRule())));
    }

    private static RoomEligibility roomWithLocation(String roomId, String building, int floor, String roomNo) {
        return new RoomEligibility(roomId, building, building + "楼", floor, roomNo, "公用多媒体",
                RoomEligibility.AVAILABLE, null, false, "NTC-1", "RULE-1",
                "2026-12-17T08:00:00+08:00", "2026-12-17T22:00:00+08:00");
    }

    @Test
    void governanceOutageMakesSeatsUnknownNotEmptyFault() {
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));
        governance.fail = true;

        RoomListResult result = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(1, result.total());
        assertNull(result.items().get(0).recommendableFree());
        assertEquals(StaleState.UNKNOWN, result.items().get(0).stale());
    }

    @Test
    void monitorOutageMakesSeatsUnknown() {
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.fail = true;

        RoomListResult result = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(1, result.total());
        assertNull(result.items().get(0).recommendableFree());
        assertEquals(StaleState.UNKNOWN, result.items().get(0).stale());
    }

    @Test
    void mixedSeatStatesCountOnlyValidAvailableAndUnrestrictedSeats() {
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        Instant capture = Instant.now().minusSeconds(5);
        monitor.frames.put("J1-306", new MonitorFrame("J1-306", 1, capture, List.of(
                new SeatState("P1", SeatState.AVAILABLE, true),
                new SeatState("P2", SeatState.AVAILABLE, true),
                new SeatState("P3", SeatState.AVAILABLE, false),
                new SeatState("P4", SeatState.OCCUPIED, true),
                new SeatState("P5", SeatState.RESERVED_BY_ITEM, true),
                new SeatState("P6", SeatState.UNKNOWN, true)
        )));
        governance.restricted.add("P1");

        RoomListResult result = service.query(query(null, 0, null, 1, 20), TRACE);
        RoomCandidate c = result.items().get(0);
        assertEquals(1, c.recommendableFree(), "仅 P2 计入：P1 被 E 暂停，P3 无效，其余非可用");
        assertEquals(StaleState.FRESH, c.stale());
        assertEquals(capture, c.latestCaptureTime().toInstant());
        assertTrue(c.sortRule() != null && c.sortRule().contains("空座数降序"), "列表项需注明排序依据");
    }

    @Test
    void eligibilityOutageReturns50301StyleBizException() {
        resource.fail = true;
        BizException ex = assertThrows(BizException.class,
                () -> service.query(query(null, 0, null, 1, 20), TRACE));
        assertEquals(50301, ex.getErrorCode().getCode());
    }

    @Test
    void failedEligibilitySnapshotIsNotCachedAsMixedOrStaleList() {
        resource.fail = true;
        assertThrows(BizException.class, () -> service.query(query(null, 0, null, 1, 20), TRACE));
        assertEquals(1, resource.eligibilityCalls.get());

        resource.fail = false;
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));
        RoomListResult result = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(1, result.total());
        assertEquals("J1-306", result.items().get(0).roomId());
        assertEquals(2, resource.eligibilityCalls.get());
    }

    @Test
    void dateOutsideOpenWeekIsBadRequest() {
        resource.calendar = Optional.empty();
        BizException ex = assertThrows(BizException.class,
                () -> service.query(query(null, 0, null, 1, 20), TRACE));
        assertEquals(40001, ex.getErrorCode().getCode());
    }

    @Test
    void unknownBuildingIs40401() {
        resource.buildings = List.of(new BuildingBrief("J1", "J1楼", "TEACHING"));
        BizException ex = assertThrows(BizException.class,
                () -> service.query(query("XX", 0, null, 1, 20), TRACE));
        assertEquals(40401, ex.getErrorCode().getCode());
    }

    @Test
    void invalidSlotIsBadRequest() {
        BizException ex = assertThrows(BizException.class,
                () -> service.query(new CandidateQuery(DATE, "S99", null, 0, null, 1, 20), TRACE));
        assertEquals(40001, ex.getErrorCode().getCode());
    }

    @Test
    void noticeSlotComesFromMatchedPeriodPair() {
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));
        RoomListResult result = service.query(new CandidateQuery(DATE, "S4", null, 0, null, 1, 20), TRACE);
        assertEquals("S3-S4", result.items().get(0).noticeSlot());
    }

    @Test
    void slotOutsideOpeningRuleMappingIsBadRequestNotGuessed() {
        resource.mapping = new OpeningSlotMapping(Map.of("S3", "3-4"));
        BizException ex = assertThrows(BizException.class,
                () -> service.query(new CandidateQuery(DATE, "S11", null, 0, null, 1, 20), TRACE));
        assertEquals(40001, ex.getErrorCode().getCode());

        // A 返回非空映射但缺 S1：不得回落硬编码默认口径，仍按 40001 处理。
        BizException missing = assertThrows(BizException.class,
                () -> service.query(new CandidateQuery(DATE, "S1", null, 0, null, 1, 20), TRACE));
        assertEquals(40001, missing.getErrorCode().getCode());

        // 仅当 A 规则未返回 doubleSlots（空映射）时使用冻结默认口径（新建服务避开已缓存的非空映射）。
        resource.mapping = new OpeningSlotMapping(Map.of());
        CandidateQueryService freshService = new CandidateQueryService(resource, monitor, governance, properties,
                new cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory());
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));
        RoomListResult s1 = freshService.query(new CandidateQuery(DATE, "S1", null, 0, null, 1, 20), TRACE);
        assertEquals("S1-S2", s1.items().get(0).noticeSlot());
    }

    @Test
    void secondQueryReusesCachedReadOnlyProjections() {
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));

        service.query(query(null, 0, null, 1, 20), TRACE);
        int eligibilityCalls = resource.eligibilityCalls.get();
        int calendarCalls = resource.calendarCalls.get();
        int mappingCalls = resource.mappingCalls.get();
        int monitorCalls = monitor.calls.get();
        int restrictionCalls = governance.calls.get();

        service.query(query(null, 0, null, 1, 20), TRACE);

        assertEquals(eligibilityCalls, resource.eligibilityCalls.get());
        assertEquals(calendarCalls, resource.calendarCalls.get());
        assertEquals(mappingCalls, resource.mappingCalls.get());
        assertEquals(monitorCalls, monitor.calls.get());
        assertEquals(restrictionCalls, governance.calls.get());
    }

    @Test
    void hotCacheReusesCandidateBaselineAcrossFilterPanelChanges() {
        resource.buildings = List.of(new BuildingBrief("J1", "J1楼", "TEACHING"));
        resource.items = List.of(
                room("J1-305", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-307", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体")
        );
        monitor.frames.put("J1-305", freshFrame("J1-305", 2));
        monitor.frames.put("J1-306", freshFrame("J1-306", 8));
        monitor.frames.put("J1-307", freshFrame("J1-307", 15));

        // 首次查询（minFree=0，FREE_DESC）：访问上游。
        RoomListResult all = service.query(query("J1", 0, "FREE_DESC", 1, 20), TRACE);
        assertEquals(3, all.total());
        assertEquals("J1-307", all.items().get(0).roomId());
        int eligibilityCalls = resource.eligibilityCalls.get();
        int monitorCalls = monitor.calls.get();
        int restrictionCalls = governance.calls.get();

        // 筛选面板联动：minFree=5、排序与分页变更，均命中热点缓存，不重新访问 A/B/E。
        RoomListResult filtered = service.query(query("J1", 5, "FREE_DESC", 1, 20), TRACE);
        assertEquals(2, filtered.total());
        assertEquals("J1-307", filtered.items().get(0).roomId());
        assertEquals("J1-306", filtered.items().get(1).roomId());

        RoomListResult paged = service.query(query("J1", 5, "FREE_DESC", 2, 1), TRACE);
        assertEquals(2, paged.total());
        assertEquals("J1-306", paged.items().get(0).roomId());

        RoomListResult empty = service.query(query("J1", 100, "FREE_DESC", 1, 20), TRACE);
        assertEquals(0, empty.total());
        assertTrue(empty.items().isEmpty());

        RoomListResult byLocation = service.query(query("J1", 0, "LOCATION_ASC", 1, 20), TRACE);
        assertEquals("J1-305", byLocation.items().get(0).roomId());
        assertTrue(byLocation.sortRule().contains("教学楼编码"));
        assertTrue(byLocation.items().get(0).sortRule().contains("教学楼编码"));

        assertEquals(eligibilityCalls, resource.eligibilityCalls.get());
        assertEquals(monitorCalls, monitor.calls.get());
        assertEquals(restrictionCalls, governance.calls.get());
    }

    @Test
    void hotCacheKeysByBuildingSlotAndNoticeSlot() {
        resource.buildings = List.of(
                new BuildingBrief("J1", "J1楼", "TEACHING"),
                new BuildingBrief("J2", "J2楼", "TEACHING"));
        resource.items = List.of(
                room("J1-305", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J2-201", "J2", RoomEligibility.AVAILABLE, false, "公用多媒体")
        );
        monitor.frames.put("J1-305", freshFrame("J1-305", 3));
        monitor.frames.put("J2-201", freshFrame("J2-201", 4));

        service.query(query(null, 0, null, 1, 20), TRACE);
        int eligibilityCalls = resource.eligibilityCalls.get();
        service.query(query("J1", 0, null, 1, 20), TRACE);
        assertTrue(resource.eligibilityCalls.get() > eligibilityCalls, "building 过滤应访问 A 投影");

        // 单节 S3 与 S4 同属 S3-S4 双节段，但 IF-C-01 slot 参数不同：不得混用缓存键。
        int afterBuilding = resource.eligibilityCalls.get();
        service.query(new CandidateQuery(DATE, "S4", "J1", 0, null, 1, 20), TRACE);
        assertTrue(resource.eligibilityCalls.get() > afterBuilding, "slot 变化的缓存键不得混用");
    }

    @Test
    void hotCacheIsNotPopulatedWhenSeatEvaluationIsDegraded() {
        resource.buildings = List.of(new BuildingBrief("J1", "J1楼", "TEACHING"));
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));
        governance.fail = true;

        RoomListResult degraded = service.query(query("J1", 0, null, 1, 20), TRACE);
        assertNull(degraded.items().get(0).recommendableFree());
        int monitorCalls = monitor.calls.get();

        // 降级结果不得作为热点缓存返回：恢复后重算仍访问上游。
        governance.fail = false;
        RoomListResult recovered = service.query(query("J1", 0, null, 1, 20), TRACE);
        assertEquals(12, recovered.items().get(0).recommendableFree());
        assertEquals(monitorCalls, monitor.calls.get());
    }

    @Test
    void hotCacheDoesNotStoreEmptyResults() {
        resource.items = List.of();
        final List<Object> projectionPuts = new java.util.ArrayList<>();
        final cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory delegate =
                new cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory();
        cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory recordingFactory =
                new cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory() {
                    @Override
                    public <K, V> cn.edu.cumt.campus.search.domain.port.ProjectionCache<K, V> create(
                            long ttlMillis, int maxEntries) {
                        final cn.edu.cumt.campus.search.domain.port.ProjectionCache<K, V> inner =
                                delegate.create(ttlMillis, maxEntries);
                        return new cn.edu.cumt.campus.search.domain.port.ProjectionCache<K, V>() {
                            @Override
                            public Optional<V> get(K key) {
                                return inner.get(key);
                            }

                            @Override
                            public void put(K key, V value) {
                                if (value instanceof cn.edu.cumt.campus.search.domain.model.CachedCandidateProjection) {
                                    projectionPuts.add(value);
                                }
                                inner.put(key, value);
                            }

                            @Override
                            public void remove(K key) {
                                inner.remove(key);
                            }

                            @Override
                            public void clear() {
                                inner.clear();
                            }

                            @Override
                            public int size() {
                                return inner.size();
                            }
                        };
                    }
                };
        CandidateQueryService recordingService =
                new CandidateQueryService(resource, monitor, governance, properties, recordingFactory);

        RoomListResult empty = recordingService.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(0, empty.total());
        assertTrue(projectionPuts.isEmpty(), "空结果不得写入热点缓存（避免空基线陈旧至 hot TTL）");
    }

    @Test
    void hotCacheDoesNotExtendEligibilityProjectionTtl()
            throws InterruptedException {
        properties.getCache().setEligibilityTtlSeconds(1);
        service = new CandidateQueryService(resource, monitor, governance, properties,
                new cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory());
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));

        RoomListResult first = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(1, first.total());
        assertEquals(1, resource.eligibilityCalls.get());

        // A 资格投影 TTL=1s 到期后，新增可用教室须在热点缓存上生效（不得被热点缓存延长至 90s/900s）。
        resource.items = List.of(
                room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-307", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-307", freshFrame("J1-307", 4));
        Thread.sleep(1_100);

        RoomListResult refreshed = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(2, refreshed.total(), "A 资格投影变更须在 eligibility TTL 内生效");
        assertEquals(2, resource.eligibilityCalls.get(), "热点缓存不得阻止 A 资格重新读取");
    }

    @Test
    void hotCacheDoesNotExtendRestrictionProjectionTtl()
            throws InterruptedException {
        properties.getCache().setRestrictionTtlSeconds(1);
        service = new CandidateQueryService(resource, monitor, governance, properties,
                new cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory());
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));

        RoomListResult first = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(12, first.items().get(0).recommendableFree());
        int eligibilityCalls = resource.eligibilityCalls.get();
        int monitorCalls = monitor.calls.get();

        // E 限制投影 TTL=1s 到期后，新增暂停推荐座位必须在热点缓存上生效。
        governance.restricted.add("POS-0");
        Thread.sleep(1_100);

        RoomListResult refreshed = service.query(query(null, 0, null, 1, 20), TRACE);
        assertEquals(11, refreshed.items().get(0).recommendableFree(), "E 限制变更须在 restriction TTL 内生效");
        assertTrue(governance.calls.get() >= 2, "热点缓存不得阻止 E 限制重新读取");
        assertEquals(eligibilityCalls, resource.eligibilityCalls.get(), "A 资格缓存仍有效时无需重复读取");
        assertEquals(monitorCalls, monitor.calls.get(), "B 监测量缓存仍有效时无需重复读取");
    }

    @Test
    void manyRoomsAreEvaluatedConcurrentlyWithinBudget() {
        properties.getQuery().setUpstreamParallelism(8);
        properties.getQuery().setTotalBudgetMs(5000);
        List<RoomEligibility> rooms = new java.util.ArrayList<>();
        for (int i = 0; i < 40; i++) {
            rooms.add(room("R-" + i, "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
            monitor.frames.put("R-" + i, freshFrame("R-" + i, 5));
        }
        resource.items = rooms;
        monitor.delayMs = 25;

        long started = System.nanoTime();
        RoomListResult result = service.query(query(null, 0, null, 1, 50), TRACE);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;

        assertEquals(40, result.total());
        assertTrue(result.items().stream().allMatch(c -> c.recommendableFree() != null && c.recommendableFree() == 5));
        // 串行 40×25ms=1000ms 以上；8 并发应明显低于串行下界。
        assertTrue(elapsedMs < 900, "expected concurrent evaluation, elapsed=" + elapsedMs + "ms");
    }

    @Test
    void slowUpstreamBeyondBudgetDegradesToUnknownWithinBudget() {
        properties.getQuery().setUpstreamParallelism(4);
        properties.getQuery().setTotalBudgetMs(150);
        resource.items = List.of(
                room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"),
                room("J1-307", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体")
        );
        monitor.delayMs = 2000;

        long started = System.nanoTime();
        RoomListResult result = service.query(query(null, 0, null, 1, 20), TRACE);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;

        assertEquals(2, result.total());
        assertTrue(result.items().stream().allMatch(c -> c.recommendableFree() == null
                && c.stale() == StaleState.UNKNOWN));
        assertTrue(elapsedMs < 1500, "query should stop at the budget, elapsed=" + elapsedMs + "ms");
    }

    @Test
    void concurrentCacheMissesShareOneUpstreamRead() throws Exception {
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));
        monitor.delayMs = 200;

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<RoomListResult> call = () -> service.query(query(null, 0, null, 1, 20), TRACE);
            java.util.concurrent.Future<RoomListResult> first = pool.submit(call);
            Thread.sleep(30);
            java.util.concurrent.Future<RoomListResult> second = pool.submit(call);
            RoomListResult r1 = first.get(5, java.util.concurrent.TimeUnit.SECONDS);
            RoomListResult r2 = second.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, r1.total());
            assertEquals(1, r2.total());
            assertEquals(1, resource.eligibilityCalls.get(), "eligibility single-flight");
            assertEquals(1, monitor.calls.get(), "monitor single-flight");
            assertEquals(1, governance.calls.get(), "restriction single-flight");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void singleFlightRechecksCacheAfterSlotAcquisitionToAvoidDuplicateUpstreamRead() throws Exception {
        resource.items = List.of(room("J1-306", "J1", RoomEligibility.AVAILABLE, false, "公用多媒体"));
        monitor.frames.put("J1-306", freshFrame("J1-306", 12));

        java.util.concurrent.CountDownLatch secondSawMiss = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseSecond = new java.util.concurrent.CountDownLatch(1);
        ThreadLocal<Boolean> secondCaller = ThreadLocal.withInitial(() -> false);
        cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory delegate =
                new cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory();
        cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory racingFactory =
                new cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory() {
                    @Override
                    public <K, V> cn.edu.cumt.campus.search.domain.port.ProjectionCache<K, V> create(
                            long ttlMillis, int maxEntries) {
                        final cn.edu.cumt.campus.search.domain.port.ProjectionCache<K, V> inner =
                                delegate.create(ttlMillis, maxEntries);
                        return new cn.edu.cumt.campus.search.domain.port.ProjectionCache<K, V>() {
                            @Override
                            public Optional<V> get(K key) {
                                Optional<V> value = inner.get(key);
                                if (value.isEmpty() && Boolean.TRUE.equals(secondCaller.get())
                                        && key instanceof String s && s.startsWith("2026-12-17|S3|")) {
                                    secondSawMiss.countDown();
                                    try {
                                        releaseSecond.await(5, java.util.concurrent.TimeUnit.SECONDS);
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                    }
                                }
                                return value;
                            }

                            @Override
                            public void put(K key, V value) {
                                inner.put(key, value);
                            }

                            @Override
                            public void remove(K key) {
                                inner.remove(key);
                            }

                            @Override
                            public void clear() {
                                inner.clear();
                            }

                            @Override
                            public int size() {
                                return inner.size();
                            }
                        };
                    }
                };
        CandidateQueryService racingService =
                new CandidateQueryService(resource, monitor, governance, properties, racingFactory);

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            // 第二个调用方先看到缓存未命中，随后在等待释放期间，第一个调用方完成加载、写入缓存并移除 in-flight 槽位。
            java.util.concurrent.Future<RoomListResult> second = pool.submit(() -> {
                secondCaller.set(true);
                return racingService.query(query(null, 0, null, 1, 20), TRACE);
            });
            assertTrue(secondSawMiss.await(5, java.util.concurrent.TimeUnit.SECONDS), "第二调用方应先看到缓存未命中");
            RoomListResult first = racingService.query(query(null, 0, null, 1, 20), TRACE);
            assertEquals(1, first.total());
            releaseSecond.countDown();
            RoomListResult secondResult = second.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, secondResult.total());
            assertEquals(1, resource.eligibilityCalls.get(), "拿到 single-flight 槽位后须复查缓存，不得重复读取上游资格");
            assertEquals(1, monitor.calls.get(), "monitor 不得重复读取");
            assertEquals(1, governance.calls.get(), "restriction 不得重复读取");
        } finally {
            releaseSecond.countDown();
            pool.shutdownNow();
        }
    }

    private static MonitorFrame freshFrame(String roomId, int available) {
        return frameAt(roomId, Instant.now().minusSeconds(5), available);
    }

    private static MonitorFrame frameAt(String roomId, Instant captureTime, int available) {
        List<SeatState> seats = new java.util.ArrayList<>();
        for (int i = 0; i < available; i++) {
            seats.add(new SeatState("POS-" + i, SeatState.AVAILABLE, true));
        }
        seats.add(new SeatState("POS-OCC", SeatState.OCCUPIED, true));
        return new MonitorFrame(roomId, 1, captureTime, seats);
    }

    private static class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone = ZoneId.of("Asia/Shanghai");

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advanceSeconds(long seconds) {
            instant = instant.plus(Duration.ofSeconds(seconds));
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private static class FakeResource implements ResourceQueryPort {
        List<RoomEligibility> items = List.of();
        List<UnavailableScope> scopes = List.of();
        List<BuildingBrief> buildings = List.of();
        Optional<CalendarDay> calendar = Optional.of(new CalendarDay("2026-12-17", 16, 4, "TEACHING_DAY", true));
        OpeningSlotMapping mapping = OpeningSlotMapping.defaults();
        final AtomicInteger eligibilityCalls = new AtomicInteger();
        final AtomicInteger calendarCalls = new AtomicInteger();
        final AtomicInteger mappingCalls = new AtomicInteger();
        boolean fail;

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            eligibilityCalls.incrementAndGet();
            if (fail) {
                throw new cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException("A down");
            }
            return new EligibilitySnapshot(items, scopes, "SNAP-1");
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            return buildings;
        }

        @Override
        public Optional<CalendarDay> findCalendarDay(LocalDate date, String traceId) {
            calendarCalls.incrementAndGet();
            return calendar;
        }

        @Override
        public OpeningSlotMapping getOpeningSlotMapping(String traceId) {
            mappingCalls.incrementAndGet();
            return mapping;
        }
    }

    private static class FakeMonitor implements MonitorQueryPort {
        Map<String, MonitorFrame> frames = new HashMap<>();
        final AtomicInteger calls = new AtomicInteger();
        long delayMs;
        boolean fail;
        Runnable onGet;

        @Override
        public Optional<MonitorFrame> getLatestState(String roomId, String traceId) {
            calls.incrementAndGet();
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            if (fail) {
                throw new cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException("B down");
            }
            if (onGet != null) {
                onGet.run();
            }
            return Optional.ofNullable(frames.get(roomId));
        }
    }

    private static class FakeGovernance implements GovernanceQueryPort {
        boolean fail;
        java.util.Set<String> restricted = new java.util.HashSet<>();
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId) {
            calls.incrementAndGet();
            if (fail) {
                throw new cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException("E down");
            }
            List<cn.edu.cumt.campus.search.domain.model.RestrictionItem> items = restricted.stream()
                    .map(pos -> new cn.edu.cumt.campus.search.domain.model.RestrictionItem(pos, true, "MAINTENANCE"))
                    .toList();
            return new RestrictionSnapshot(roomId, layoutVersion, 1, items);
        }
    }
}
