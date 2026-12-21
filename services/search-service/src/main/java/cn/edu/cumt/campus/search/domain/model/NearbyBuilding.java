package cn.edu.cumt.campus.search.domain.model;

/**
 * IF-C-04 targetBuildings 楼级结论。
 */
public record NearbyBuilding(
        String buildingId,
        String buildingName,
        int walkMinutes,
        int rideMinutes,
        String pathSource
) {
}