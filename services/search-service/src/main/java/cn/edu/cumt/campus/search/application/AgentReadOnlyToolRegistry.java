package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.NearbyQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.domain.model.agent.AgentToolDescriptor;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Agent 内部只读工具白名单。工具名仅由服务端按已解析意图确定，模型不能指定工具。
 *
 * <p>所有工具只读取 A/B/E 只读投影或 C 的确定性查询服务，不提供任何写操作；
 * 未注册工具或参数类型不符统一拒绝（40301），且不触达任何上游服务。</p>
 */
public final class AgentReadOnlyToolRegistry {

    public static final String ROOM_SEARCH = "room_search";
    public static final String NEARBY_TIDE = "nearby_tide";
    public static final String BUILDING_DIR = "building_dir";
    public static final String OPENING_RULE = "opening_rule";
    public static final String ROOM_ELIGIBLE = "room_eligible";
    public static final String ROOM_STATUS = "room_status";
    public static final String RESTRICTION = "restriction";

    /** 工具白名单的只读描述（供自检、文档化与内部统一分发）。 */
    private static final List<AgentToolDescriptor> DESCRIPTORS = List.of(
            new AgentToolDescriptor(ROOM_SEARCH, "按日期/时段/教学楼/最少可推荐空座查询候选教室（IF-C-01 只读投影）", true),
            new AgentToolDescriptor(NEARBY_TIDE, "按起点/到达时刻查询潮汐口径的就近可推荐空闲座位（只读投影）", true),
            new AgentToolDescriptor(BUILDING_DIR, "读取启用楼栋清单（A IF-A-12 只读）", true),
            new AgentToolDescriptor(OPENING_RULE, "读取开放规则时段映射与起止时刻（A IF-A-11a 只读，缺省用冻结口径）", true),
            new AgentToolDescriptor(ROOM_ELIGIBLE, "读取指定日期/时段/楼栋的教室开放资格清单（A IF-A-01 只读）", true),
            new AgentToolDescriptor(ROOM_STATUS, "读取单间教室的最新监测帧与布局限制快照（B IF-B-02 / E IF-E-03 只读）", true),
            new AgentToolDescriptor(RESTRICTION, "读取指定教室与布局版本的完整限制快照（E IF-E-03 只读）", true)
    );

    /** room_eligible 工具入参：只含查询条件，不含任何写字段。 */
    public record RoomEligibilityQuery(LocalDate date, String slot, String building) {
    }

    /** room_status 工具入参。 */
    public record RoomStatusQuery(String roomId) {
    }

    /** restriction 工具入参。 */
    public record RestrictionQuery(String roomId, Integer layoutVersion) {
    }

    /** room_status 工具结果：B 最新监测帧 + E 限制快照（不可读时标记 restrictionsUnavailable）。 */
    public record RoomStatusData(Optional<MonitorFrame> frame,
                                 RestrictionSnapshot restrictions,
                                 boolean restrictionsUnavailable) {
    }

    private final CandidateQueryService candidateQueryService;
    private final NearbySearchService nearbySearchService;
    private final ResourceQueryPort resourceQueryPort;
    private final MonitorQueryPort monitorQueryPort;
    private final GovernanceQueryPort governanceQueryPort;

    /** 兼容既有构造：仅注册候选查询与潮汐两项工具。 */
    public AgentReadOnlyToolRegistry(CandidateQueryService candidateQueryService,
                                     NearbySearchService nearbySearchService) {
        this(candidateQueryService, nearbySearchService, null, null, null);
    }

    public AgentReadOnlyToolRegistry(CandidateQueryService candidateQueryService,
                                     NearbySearchService nearbySearchService,
                                     ResourceQueryPort resourceQueryPort,
                                     MonitorQueryPort monitorQueryPort,
                                     GovernanceQueryPort governanceQueryPort) {
        this.candidateQueryService = candidateQueryService;
        this.nearbySearchService = nearbySearchService;
        this.resourceQueryPort = resourceQueryPort;
        this.monitorQueryPort = monitorQueryPort;
        this.governanceQueryPort = governanceQueryPort;
    }

    /** 返回全部已注册只读工具的描述；未注册名称不在其中。 */
    public List<AgentToolDescriptor> descriptors() {
        return DESCRIPTORS;
    }

    public Optional<AgentToolDescriptor> describe(String toolName) {
        if (toolName == null) {
            return Optional.empty();
        }
        return DESCRIPTORS.stream().filter(d -> d.name().equals(toolName)).findFirst();
    }

    public RoomListResult roomSearch(CandidateQuery query, String traceId) {
        return candidateQueryService.query(query, traceId);
    }

    public NearbyResult nearbyTide(NearbyQuery query, String traceId) {
        return nearbySearchService.query(query, traceId);
    }

    public List<BuildingBrief> buildingDir(String traceId) {
        ResourceQueryPort resource = requireResource();
        List<BuildingBrief> buildings = resource.listBuildings(traceId);
        return buildings == null ? List.of() : buildings;
    }

    public OpeningSlotMapping openingRule(String traceId) {
        ResourceQueryPort resource = requireResource();
        OpeningSlotMapping mapping = resource.getOpeningSlotMapping(traceId);
        return mapping == null || mapping.isEmpty() ? OpeningSlotMapping.defaults() : mapping;
    }

    public EligibilitySnapshot roomEligible(RoomEligibilityQuery query, String traceId) {
        if (query == null || query.date() == null || query.slot() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "只读工具参数缺失");
        }
        ResourceQueryPort resource = requireResource();
        EligibilitySnapshot snapshot = resource.listRoomEligibility(
                query.date(), query.slot(), query.building(), traceId);
        return snapshot == null ? new EligibilitySnapshot(List.of(), List.of(), null) : snapshot;
    }

    public RoomStatusData roomStatus(RoomStatusQuery query, String traceId) {
        if (query == null || query.roomId() == null || query.roomId().isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "只读工具参数缺失");
        }
        if (monitorQueryPort == null) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "只读工具依赖未配置");
        }
        Optional<MonitorFrame> frame = monitorQueryPort.getLatestState(query.roomId(), traceId);
        if (frame == null) {
            frame = Optional.empty();
        }
        RestrictionSnapshot restrictions = null;
        boolean restrictionsUnavailable = false;
        if (frame.isPresent()) {
            if (governanceQueryPort == null || frame.get().layoutVersion() == null) {
                restrictionsUnavailable = true;
            } else {
                try {
                    restrictions = governanceQueryPort.getRestrictionSnapshot(
                            query.roomId(), frame.get().layoutVersion(), traceId);
                    if (restrictions == null) {
                        restrictionsUnavailable = true;
                    }
                } catch (UpstreamUnavailableException ex) {
                    // 单侧限制快照不可读：交由 SeatAvailabilityPolicy 按未知处理，不折算为 0。
                    restrictionsUnavailable = true;
                }
            }
        }
        return new RoomStatusData(frame, restrictions, restrictionsUnavailable);
    }

    public RestrictionSnapshot restriction(RestrictionQuery query, String traceId) {
        if (query == null || query.roomId() == null || query.layoutVersion() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "只读工具参数缺失");
        }
        if (governanceQueryPort == null) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "只读工具依赖未配置");
        }
        return governanceQueryPort.getRestrictionSnapshot(query.roomId(), query.layoutVersion(), traceId);
    }

    /** 供白名单边界测试及内部统一分发使用；未注册工具一律拒绝且不执行。 */
    public Object invoke(String toolName, Object query, String traceId) {
        if (toolName == null) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅允许调用白名单只读工具");
        }
        return switch (toolName) {
            case ROOM_SEARCH -> roomSearch(requireType(query, CandidateQuery.class), traceId);
            case NEARBY_TIDE -> nearbyTide(requireType(query, NearbyQuery.class), traceId);
            case BUILDING_DIR -> buildingDir(traceId);
            case OPENING_RULE -> openingRule(traceId);
            case ROOM_ELIGIBLE -> roomEligible(requireType(query, RoomEligibilityQuery.class), traceId);
            case ROOM_STATUS -> roomStatus(requireType(query, RoomStatusQuery.class), traceId);
            case RESTRICTION -> restriction(requireType(query, RestrictionQuery.class), traceId);
            default -> throw new BizException(ErrorCode.FORBIDDEN, "仅允许调用白名单只读工具");
        };
    }

    private static <T> T requireType(Object query, Class<T> type) {
        if (type.isInstance(query)) {
            return type.cast(query);
        }
        throw new BizException(ErrorCode.FORBIDDEN, "只读工具参数类型不合法");
    }

    private ResourceQueryPort requireResource() {
        if (resourceQueryPort == null) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "只读工具依赖未配置");
        }
        return resourceQueryPort;
    }
}