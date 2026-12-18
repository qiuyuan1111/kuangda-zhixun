package cn.edu.cumt.campus.search.domain.model;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 离线楼栋耗时矩阵快照（不可变）：仅由每日夜间预计算任务原子替换，在线查询不得调用外部高德接口。
 */
public record TravelTimeMatrix(
        String version,
        Instant generatedAt,
        List<BuildingGeo> buildings,
        Map<TravelTimeMatrixKey, TravelLeg> legs
) {

    public TravelTimeMatrix {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("version 不能为空");
        }
        if (generatedAt == null) {
            throw new IllegalArgumentException("generatedAt 不能为空");
        }
        buildings = buildings == null ? List.of() : List.copyOf(buildings);
        legs = legs == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(legs));
    }

    public Optional<BuildingGeo> findBuilding(String buildingId) {
        if (buildingId == null) {
            return Optional.empty();
        }
        for (BuildingGeo building : buildings) {
            if (buildingId.equals(building.buildingId())) {
                return Optional.of(building);
            }
        }
        return Optional.empty();
    }

    public Optional<TravelLeg> findLeg(String fromBuildingId, String toBuildingId, TravelMode mode) {
        if (fromBuildingId == null || toBuildingId == null || mode == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(legs.get(new TravelTimeMatrixKey(fromBuildingId, toBuildingId, mode)));
    }
}