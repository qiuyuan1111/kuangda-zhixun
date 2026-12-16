package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.domain.model.SeatEvaluation;
import cn.edu.cumt.campus.search.domain.model.SortOption;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.policy.CandidateSortPolicy;
import cn.edu.cumt.campus.search.domain.policy.EligibilityPolicy;
import cn.edu.cumt.campus.search.domain.policy.SeatAvailabilityPolicy;
import cn.edu.cumt.campus.search.domain.policy.SlotPolicy;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * FR-C-001 / FR-C-002 / FR-C-003 / FR-C-004 / FR-C-005 / FR-C-007：
 * 按日期时段的候选教室查询与服务端不可用/失效过滤。
 *
 * <p>数据来源全为只读投影：A IF-A-01（资格与范围来源失败）、B IF-B-02（逐座最新状态）、
 * E IF-E-03（完整布局限制快照）；C 不落库、不跨库访问、不推断资格。</p>
 */
@Service
public class CandidateQueryService {

    private final ResourceQueryPort resourceQueryPort;
    private final MonitorQueryPort monitorQueryPort;
    private final GovernanceQueryPort governanceQueryPort;
    private final SearchProperties properties;

    public CandidateQueryService(ResourceQueryPort resourceQueryPort,
                                 MonitorQueryPort monitorQueryPort,
                                 GovernanceQueryPort governanceQueryPort,
                                 SearchProperties properties) {
        this.resourceQueryPort = resourceQueryPort;
        this.monitorQueryPort = monitorQueryPort;
        this.governanceQueryPort = governanceQueryPort;
        this.properties = properties;
    }

    public RoomListResult query(CandidateQuery query, String traceId) {
        Integer slotNo = SlotPolicy.parseSlotNo(query.slot());
        if (slotNo == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "slot 格式非法，应为 S1~S12");
        }
        String periodPair = SlotPolicy.toPeriodPair(slotNo);
        String noticeSlot = SlotPolicy.toNoticeSlot(periodPair);

        validateOpenWeek(query.date(), traceId);

        if (query.building() != null && !query.building().isBlank()) {
            validateBuilding(query.building(), traceId);
        }

        EligibilitySnapshot snapshot;
        try {
            snapshot = resourceQueryPort.listRoomEligibility(query.date(), query.slot(), query.building(), traceId);
        } catch (UpstreamUnavailableException ex) {
            // A 资格投影完全不可读且无缓存：无法产生候选列表，按契约返回 50301。
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "上游资格投影不可用，无法查询候选教室");
        }

        List<UnavailableScope> scopes = snapshot.unavailableScopes() == null
                ? List.of() : snapshot.unavailableScopes();

        Instant now = Instant.now();
        Duration freshThreshold = Duration.ofSeconds(
                Math.max(1, properties.getMonitor().getFreshThresholdSeconds()));

        List<RoomCandidate> candidates = new ArrayList<>();
        for (RoomEligibility room : snapshot.items()) {
            if (!EligibilityPolicy.isAvailable(room, query.date(), periodPair, scopes)) {
                continue;
            }
            SeatEvaluation evaluation = evaluateSeats(room.roomId(), now, freshThreshold, traceId);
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

        // minFree：0 不筛选；未知（null）按不满足处理。
        if (query.minFree() > 0) {
            candidates.removeIf(c -> c.recommendableFree() == null || c.recommendableFree() < query.minFree());
        }

        SortOption sortOption = SortOption.parse(query.sort());
        candidates.sort(CandidateSortPolicy.comparator(sortOption));
        String sortRule = sortOption.ruleText();

        int total = candidates.size();
        int fromIndex = Math.min((query.page() - 1) * query.pageSize(), total);
        int toIndex = Math.min(fromIndex + query.pageSize(), total);
        List<RoomCandidate> pageItems = new ArrayList<>();
        for (RoomCandidate c : candidates.subList(fromIndex, toIndex)) {
            pageItems.add(new RoomCandidate(
                    c.roomId(), c.building(), c.floor(), c.roomNo(), c.eligibility(),
                    c.noticeSlot(), c.recommendableFree(), c.latestCaptureTime(), c.stale(), sortRule
            ));
        }

        return new RoomListResult(pageItems, query.page(), query.pageSize(), total, sortRule, scopes);
    }

    private SeatEvaluation evaluateSeats(String roomId, Instant now, Duration freshThreshold, String traceId) {
        Optional<MonitorFrame> monitor;
        try {
            monitor = monitorQueryPort.getLatestState(roomId, traceId);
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
            restrictions = governanceQueryPort.getRestrictionSnapshot(
                    roomId, frame.layoutVersion(), traceId);
        } catch (UpstreamUnavailableException ex) {
            // E 单侧不可读：限制未知则无法确认未被暂停推荐 → 空座未知，保留 stale 标注。
            restrictionsUnavailable = true;
        }
        return SeatAvailabilityPolicy.evaluate(frame, restrictions, restrictionsUnavailable, now, freshThreshold);
    }

    private void validateOpenWeek(LocalDate date, String traceId) {
        if (!properties.getOpenWeek().isEnabled()) {
            return;
        }
        Optional<CalendarDay> calendarDay;
        try {
            calendarDay = resourceQueryPort.findCalendarDay(date, traceId);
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
            buildings = resourceQueryPort.listBuildings(traceId);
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
}
