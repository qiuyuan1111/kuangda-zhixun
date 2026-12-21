package cn.edu.cumt.campus.search.domain.model;

/**
 * A IF-A-12 启用楼栋简要信息。
 */
public record BuildingBrief(
        String buildingId,
        String buildingName,
        String buildingType
) {
}
