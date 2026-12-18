package cn.edu.cumt.campus.search.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * IF-C-04 targetBuildings 条目（contracts/openapi/module-c.yaml TargetBuilding）。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record TargetBuildingDto(
        String buildingId,
        String buildingName,
        int walkMinutes,
        int rideMinutes,
        String pathSource
) {
}