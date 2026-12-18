package cn.edu.cumt.campus.search.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * IF-C-04 NearbyData（contracts/openapi/module-c.yaml NearbyData）。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record NearbyDataDto(
        String recommendId,
        List<TargetBuildingDto> targetBuildings,
        List<NearbyItemDto> items,
        List<String> degradeReason,
        String tideRuleVersion,
        String floorCostVersion,
        OffsetDateTime generatedAt,
        OffsetDateTime expiresAt,
        List<UnavailableScopeDto> unavailableScopes
) {
}