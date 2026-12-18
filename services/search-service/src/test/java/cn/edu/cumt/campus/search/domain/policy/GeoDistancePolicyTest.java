package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeoDistancePolicyTest {

    @Test
    void haversineMatchesShortEquatorialDistance() {
        GeoCoordinate a = new GeoCoordinate(0.0, 0.0);
        GeoCoordinate b = new GeoCoordinate(0.01, 0.0);
        double meters = GeoDistancePolicy.haversineMeters(a, b);
        assertTrue(meters > 1110 && meters < 1115, "约 0.01 经度在赤道约 1112 米，实际=" + meters);
        assertEquals(0.0, GeoDistancePolicy.haversineMeters(a, a), 0.0001);
    }

    @Test
    void estimateSecondsIsCeilMinimumOneAndSymmetric() {
        GeoCoordinate a = new GeoCoordinate(117.0000, 34.0000);
        GeoCoordinate b = new GeoCoordinate(117.0100, 34.0000);
        int walk = GeoDistancePolicy.estimateSeconds(a, b, 80);
        int ride = GeoDistancePolicy.estimateSeconds(a, b, 250);
        assertEquals(walk, GeoDistancePolicy.estimateSeconds(b, a, 80));
        assertTrue(ride > 0 && ride < walk, "骑行应快于步行且非 0");
        assertEquals(1, GeoDistancePolicy.estimateSeconds(a, a, 80));
    }

    @Test
    void defaultSpeedsAndInvalidSpeed() {
        assertEquals(80, GeoDistancePolicy.walkSpeedOrDefault(0));
        assertEquals(250, GeoDistancePolicy.rideSpeedOrDefault(-1));
        assertEquals(100, GeoDistancePolicy.walkSpeedOrDefault(100));
        assertThrows(IllegalArgumentException.class,
                () -> GeoDistancePolicy.estimateSeconds(new GeoCoordinate(117.0, 34.0),
                        new GeoCoordinate(117.01, 34.0), 0));
    }

    @Test
    void coordinateRangeIsValidated() {
        assertThrows(IllegalArgumentException.class, () -> new GeoCoordinate(181.0, 34.0));
        assertThrows(IllegalArgumentException.class, () -> new GeoCoordinate(117.0, 91.0));
        assertThrows(IllegalArgumentException.class, () -> new GeoCoordinate(Double.NaN, 34.0));
    }
}