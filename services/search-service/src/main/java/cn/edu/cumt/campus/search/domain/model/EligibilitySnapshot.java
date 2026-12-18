package cn.edu.cumt.campus.search.domain.model;

import java.util.List;

/**
 * A IF-A-01 清单投影结果（已合并全部分页）。
 */
public record EligibilitySnapshot(
        List<RoomEligibility> items,
        List<UnavailableScope> unavailableScopes,
        String snapshotVersion
) {
}
