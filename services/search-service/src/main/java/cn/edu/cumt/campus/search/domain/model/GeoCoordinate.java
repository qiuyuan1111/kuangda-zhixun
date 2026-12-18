package cn.edu.cumt.campus.search.domain.model;

/**
 * 楼栋坐标（GCJ-02，高德坐标系），由 C 按 A 给出的楼栋名称地理编码或人工校正取得。
 */
public record GeoCoordinate(double lng, double lat) {

    public GeoCoordinate {
        if (!Double.isFinite(lng) || !Double.isFinite(lat)
                || lng < -180.0 || lng > 180.0 || lat < -90.0 || lat > 90.0) {
            throw new IllegalArgumentException("坐标超出 GCJ-02 合法范围");
        }
    }
}