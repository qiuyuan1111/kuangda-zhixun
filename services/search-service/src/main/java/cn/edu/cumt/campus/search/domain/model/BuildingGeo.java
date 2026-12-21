package cn.edu.cumt.campus.search.domain.model;

/**
 * C 维护的楼栋地理配置（坐标为 null 表示缺失，source 必为 MISSING）。
 */
public record BuildingGeo(
        String buildingId,
        String buildingName,
        String buildingType,
        GeoCoordinate coordinate,
        GeoSource source
) {

    public BuildingGeo {
        if (buildingId == null || buildingId.isBlank()) {
            throw new IllegalArgumentException("buildingId 不能为空");
        }
        if (source == null) {
            throw new IllegalArgumentException("source 不能为空");
        }
        if (coordinate == null && source != GeoSource.MISSING) {
            throw new IllegalArgumentException("坐标缺失时来源必须为 MISSING");
        }
        if (coordinate != null && source == GeoSource.MISSING) {
            throw new IllegalArgumentException("来源 MISSING 时不得携带坐标");
        }
    }

    public boolean hasCoordinate() {
        return coordinate != null;
    }
}