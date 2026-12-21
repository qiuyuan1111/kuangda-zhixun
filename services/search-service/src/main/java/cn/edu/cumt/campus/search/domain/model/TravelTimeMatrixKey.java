package cn.edu.cumt.campus.search.domain.model;

/**
 * 离线耗时矩阵键：起点楼栋 → 终点楼栋 + 出行方式。
 */
public record TravelTimeMatrixKey(String fromBuildingId, String toBuildingId, TravelMode mode) {

    public TravelTimeMatrixKey {
        if (fromBuildingId == null || fromBuildingId.isBlank()
                || toBuildingId == null || toBuildingId.isBlank()) {
            throw new IllegalArgumentException("楼栋编号不能为空");
        }
        if (mode == null) {
            throw new IllegalArgumentException("mode 不能为空");
        }
    }
}