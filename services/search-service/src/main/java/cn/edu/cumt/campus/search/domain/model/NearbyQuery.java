package cn.edu.cumt.campus.search.domain.model;

import java.time.OffsetDateTime;

/**
 * IF-C-04 就近检索查询条件（原始入参，合法性校验在接口/应用层完成）。
 * arriveAt 可为空：缺省按各目标楼路径耗时计算到达时刻。
 */
public record NearbyQuery(
        String fromBuilding,
        OffsetDateTime arriveAt,
        TravelMode travelMode,
        boolean sameBuildingOnly,
        String anonymousSessionId
) {
}