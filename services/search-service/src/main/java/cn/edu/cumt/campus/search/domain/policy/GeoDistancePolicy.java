package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;

/**
 * 缺坐标/路线未覆盖/配额耗尽时的直线距离估算（仅作降级依据，必须标注 STRAIGHT_LINE）。
 */
public final class GeoDistancePolicy {

    private static final double EARTH_RADIUS_METERS = 6_371_000.0;
    private static final int DEFAULT_WALK_SPEED_M_PER_MIN = 80;
    private static final int DEFAULT_RIDE_SPEED_M_PER_MIN = 250;

    private GeoDistancePolicy() {
    }

    public static double haversineMeters(GeoCoordinate from, GeoCoordinate to) {
        double lat1 = Math.toRadians(from.lat());
        double lat2 = Math.toRadians(to.lat());
        double dLat = lat2 - lat1;
        double dLng = Math.toRadians(to.lng() - from.lng());
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_METERS * c;
    }

    /**
     * 按直线距离与默认速度估算耗时（秒，向上取整，最小 1 秒）。
     */
    public static int estimateSeconds(GeoCoordinate from,
                                      GeoCoordinate to,
                                      int speedMetersPerMinute) {
        return estimateSeconds(from, to, speedMetersPerMinute, 1.0);
    }

    /**
     * 按直线距离 × 绕行系数（IF-C-04 契约缺省 1.25）与速度估算耗时（秒，向上取整，最小 1 秒）。
     */
    public static int estimateSeconds(GeoCoordinate from,
                                      GeoCoordinate to,
                                      int speedMetersPerMinute,
                                      double detourFactor) {
        if (speedMetersPerMinute <= 0) {
            throw new IllegalArgumentException("估算速度必须大于 0");
        }
        double factor = Double.isFinite(detourFactor) && detourFactor > 0 ? detourFactor : 1.0;
        double meters = haversineMeters(from, to) * factor;
        return (int) Math.max(1L, (long) Math.ceil(meters / speedMetersPerMinute * 60.0));
    }

    public static int walkSpeedOrDefault(int configured) {
        return configured > 0 ? configured : DEFAULT_WALK_SPEED_M_PER_MIN;
    }

    public static int rideSpeedOrDefault(int configured) {
        return configured > 0 ? configured : DEFAULT_RIDE_SPEED_M_PER_MIN;
    }
}