package cn.edu.cumt.campus.search.domain.model;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * IF-C-04 NearbyData 结果。
 */
public record NearbyResult(
        String recommendId,
        List<NearbyBuilding> targetBuildings,
        List<NearbyRoomItem> items,
        List<String> degradeReason,
        String tideRuleVersion,
        String floorCostVersion,
        OffsetDateTime generatedAt,
        OffsetDateTime expiresAt,
        List<UnavailableScope> unavailableScopes
) {
}