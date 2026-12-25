package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;

/**
 * Agent 内部只读工具白名单。工具名仅由服务端按已解析意图确定，模型不能指定工具。
 */
public final class AgentReadOnlyToolRegistry {

    public static final String ROOM_SEARCH = "room_search";
    public static final String NEARBY_TIDE = "nearby_tide";

    private final CandidateQueryService candidateQueryService;
    private final NearbySearchService nearbySearchService;

    public AgentReadOnlyToolRegistry(CandidateQueryService candidateQueryService,
                                     NearbySearchService nearbySearchService) {
        this.candidateQueryService = candidateQueryService;
        this.nearbySearchService = nearbySearchService;
    }

    public RoomListResult roomSearch(CandidateQuery query, String traceId) {
        return candidateQueryService.query(query, traceId);
    }

    public NearbyResult nearbyTide(NearbyQuery query, String traceId) {
        return nearbySearchService.query(query, traceId);
    }

    /** 供白名单边界测试及内部统一分发使用；未注册工具一律拒绝且不执行。 */
    public Object invoke(String toolName, Object query, String traceId) {
        if (toolName == null) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅允许调用白名单只读工具");
        }
        return switch (toolName) {
            case ROOM_SEARCH -> {
                if (query instanceof CandidateQuery candidateQuery) {
                    yield roomSearch(candidateQuery, traceId);
                }
                throw new BizException(ErrorCode.FORBIDDEN, "只读工具参数类型不合法");
            }
            case NEARBY_TIDE -> {
                if (query instanceof NearbyQuery nearbyQuery) {
                    yield nearbyTide(nearbyQuery, traceId);
                }
                throw new BizException(ErrorCode.FORBIDDEN, "只读工具参数类型不合法");
            }
            default -> throw new BizException(ErrorCode.FORBIDDEN, "仅允许调用白名单只读工具");
        };
    }
}
