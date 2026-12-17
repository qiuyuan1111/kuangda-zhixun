package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.BuildingGeo;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;
import cn.edu.cumt.campus.search.domain.model.GeoSource;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.TravelLeg;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrix;
import cn.edu.cumt.campus.search.domain.model.TravelTimeSource;
import cn.edu.cumt.campus.search.domain.policy.GeoDistancePolicy;
import cn.edu.cumt.campus.search.domain.port.GeocodingPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.domain.port.TravelRoutePort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.geo.InMemoryTravelTimeMatrixStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TravelTimeMatrixPrecomputerTest {

    private FakeResource resource;
    private FakeGeocoding geocoding;
    private FakeRoute route;
    private InMemoryTravelTimeMatrixStore store;
    private SearchProperties properties;
    private TravelTimeMatrixPrecomputer precomputer;

    @BeforeEach
    void setUp() {
        resource = new FakeResource();
        geocoding = new FakeGeocoding();
        route = new FakeRoute();
        store = new InMemoryTravelTimeMatrixStore();
        properties = new SearchProperties();
        precomputer = new TravelTimeMatrixPrecomputer(resource, geocoding, route, store, properties);
    }

    @Test
    void recomputesManualAndGeocodedCoordinatesWithRouteAndStraightLineFallback() {
        resource.buildings = List.of(
                new BuildingBrief("B1", "教1楼", "TEACHING"),
                new BuildingBrief("B2", "博学楼", "TEACHING"),
                new BuildingBrief("B3", "未知楼", "DORM"));
        properties.getGeo().setManualCoordinates(Map.of("B1", "117.0,34.0"));
        geocoding.results.put("博学楼", Optional.of(new GeoCoordinate(117.01, 34.0)));
        geocoding.results.put("未知楼", Optional.empty());
        GeoCoordinate c1 = new GeoCoordinate(117.0, 34.0);
        GeoCoordinate c2 = new GeoCoordinate(117.01, 34.0);
        route.durations.put("117.0,34.0->117.01,34.0:WALK", Optional.of(900));
        route.durations.put("117.0,34.0->117.01,34.0:RIDE", Optional.of(300));
        route.durations.put("117.01,34.0->117.0,34.0:WALK", Optional.empty());
        route.durations.put("117.01,34.0->117.0,34.0:RIDE", Optional.of(280));

        Optional<TravelTimeMatrix> result = precomputer.recompute("trace-1");
        assertTrue(result.isPresent());
        TravelTimeMatrix matrix = result.get();
        assertTrue(matrix.version().startsWith("matrix-"));
        assertTrue(matrix.generatedAt() != null);

        BuildingGeo b1 = matrix.findBuilding("B1").orElseThrow();
        BuildingGeo b2 = matrix.findBuilding("B2").orElseThrow();
        BuildingGeo b3 = matrix.findBuilding("B3").orElseThrow();
        assertEquals(GeoSource.MANUAL, b1.source());
        assertEquals(c1, b1.coordinate());
        assertEquals(GeoSource.GEOCODED, b2.source());
        assertEquals(c2, b2.coordinate());
        assertEquals(GeoSource.MISSING, b3.source());
        assertEquals(null, b3.coordinate());
        assertEquals(List.of("博学楼", "未知楼"), geocoding.calls,
                "人工校正楼栋不应再调用地理编码");
        assertEquals(1, resource.listBuildingsCalls);

        assertEquals(Optional.of(new TravelLeg(900, TravelTimeSource.ROUTE)),
                matrix.findLeg("B1", "B2", TravelMode.WALK));
        assertEquals(Optional.of(new TravelLeg(300, TravelTimeSource.ROUTE)),
                matrix.findLeg("B1", "B2", TravelMode.RIDE));
        TravelLeg fallback = matrix.findLeg("B2", "B1", TravelMode.WALK).orElseThrow();
        assertEquals(TravelTimeSource.STRAIGHT_LINE, fallback.source());
        assertEquals(GeoDistancePolicy.estimateSeconds(c2, c1, 80), fallback.durationSeconds());
        assertEquals(Optional.of(new TravelLeg(280, TravelTimeSource.ROUTE)),
                matrix.findLeg("B2", "B1", TravelMode.RIDE));

        // 同一楼栋对角线为 0；缺坐标楼栋不产生跨楼耗时（不得用默认值或估算补齐坐标）
        assertEquals(Optional.of(new TravelLeg(0, TravelTimeSource.ROUTE)),
                matrix.findLeg("B3", "B3", TravelMode.WALK));
        assertTrue(matrix.findLeg("B1", "B3", TravelMode.WALK).isEmpty());
        assertTrue(matrix.findLeg("B3", "B1", TravelMode.RIDE).isEmpty());
    }

    @Test
    void invalidManualCoordinateFallsBackToGeocode() {
        resource.buildings = List.of(new BuildingBrief("B1", "教1楼", "TEACHING"));
        properties.getGeo().setManualCoordinates(Map.of("B1", "bad-coord"));
        geocoding.results.put("教1楼", Optional.of(new GeoCoordinate(117.0, 34.0)));

        TravelTimeMatrix matrix = precomputer.recompute("t").orElseThrow();
        BuildingGeo b1 = matrix.findBuilding("B1").orElseThrow();
        assertEquals(GeoSource.GEOCODED, b1.source());
        assertEquals(new GeoCoordinate(117.0, 34.0), b1.coordinate());
        assertEquals(List.of("教1楼"), geocoding.calls);
    }

    @Test
    void upstreamFailureKeepsPreviousSnapshot() {
        TravelTimeMatrix previous = new TravelTimeMatrix("old-version", Instant.parse("2026-12-16T19:30:00Z"),
                List.of(new BuildingGeo("B1", "教1楼", "TEACHING", new GeoCoordinate(117.0, 34.0), GeoSource.MANUAL)),
                Map.of());
        store.replace(previous);
        resource.failure = new UpstreamUnavailableException("A down");

        Optional<TravelTimeMatrix> result = precomputer.recompute("t-fail");
        assertTrue(result.isPresent());
        assertEquals("old-version", result.get().version());
        assertEquals("old-version", store.current().orElseThrow().version());
        assertEquals(0, geocoding.calls.size());
    }

    @Test
    void emptyBuildingListOrDisabledGeoDoesNotOverwriteSnapshot() {
        TravelTimeMatrix previous = new TravelTimeMatrix("old-version", Instant.now(), List.of(), Map.of());
        store.replace(previous);
        resource.buildings = List.of();
        assertEquals("old-version", precomputer.recompute("t-empty").orElseThrow().version());
        int callsBeforeDisabled = resource.listBuildingsCalls;

        properties.getGeo().setEnabled(false);
        resource.buildings = List.of(new BuildingBrief("B1", "教1楼", "TEACHING"));
        assertEquals("old-version", precomputer.recompute("t-disabled").orElseThrow().version());
        assertEquals(callsBeforeDisabled, resource.listBuildingsCalls);
    }

    @Test
    void geocodeFailureReusesPreviousValidCoordinate() {
        BuildingGeo oldB1 = new BuildingGeo("B1", "教1楼", "TEACHING",
                new GeoCoordinate(117.0, 34.0), GeoSource.GEOCODED);
        TravelTimeMatrix previous = new TravelTimeMatrix("old-version", Instant.parse("2026-12-16T19:30:00Z"),
                List.of(oldB1), Map.of());
        store.replace(previous);
        resource.buildings = List.of(new BuildingBrief("B1", "教1楼", "TEACHING"));
        geocoding.results.put("教1楼", Optional.empty());

        TravelTimeMatrix matrix = precomputer.recompute("t-reuse").orElseThrow();
        BuildingGeo b1 = matrix.findBuilding("B1").orElseThrow();
        assertEquals(oldB1.coordinate(), b1.coordinate(), "地理编码短暂失败时复用上一版有效坐标");
        assertEquals(GeoSource.GEOCODED, b1.source());
    }

    @Test
    void allRouteLegsFallbackKeepsPreviousValidMatrix() {
        GeoCoordinate c1 = new GeoCoordinate(117.0, 34.0);
        GeoCoordinate c2 = new GeoCoordinate(117.01, 34.0);
        BuildingGeo oldB1 = new BuildingGeo("B1", "教1楼", "TEACHING", c1, GeoSource.GEOCODED);
        BuildingGeo oldB2 = new BuildingGeo("B2", "博学楼", "TEACHING", c2, GeoSource.GEOCODED);
        Map<cn.edu.cumt.campus.search.domain.model.TravelTimeMatrixKey, TravelLeg> oldLegs = new HashMap<>();
        for (TravelMode mode : TravelMode.values()) {
            oldLegs.put(new cn.edu.cumt.campus.search.domain.model.TravelTimeMatrixKey("B1", "B2", mode),
                    new TravelLeg(300, TravelTimeSource.ROUTE));
            oldLegs.put(new cn.edu.cumt.campus.search.domain.model.TravelTimeMatrixKey("B2", "B1", mode),
                    new TravelLeg(280, TravelTimeSource.ROUTE));
        }
        TravelTimeMatrix previous = new TravelTimeMatrix("old-version", Instant.parse("2026-12-16T19:30:00Z"),
                List.of(oldB1, oldB2), oldLegs);
        store.replace(previous);
        resource.buildings = List.of(
                new BuildingBrief("B1", "教1楼", "TEACHING"),
                new BuildingBrief("B2", "博学楼", "TEACHING"));
        geocoding.results.put("教1楼", Optional.of(c1));
        geocoding.results.put("博学楼", Optional.of(c2));

        TravelTimeMatrix matrix = precomputer.recompute("t-all-fallback").orElseThrow();
        assertEquals("old-version", matrix.version(), "全部路径降级且上一版有有效 ROUTE 时保留旧矩阵");
        assertEquals(Optional.of(new TravelLeg(300, TravelTimeSource.ROUTE)),
                matrix.findLeg("B1", "B2", TravelMode.WALK));
    }

    @Test
    void startupPrecomputeOnlyWhenEnabled() {
        resource.buildings = List.of(new BuildingBrief("B1", "教1楼", "TEACHING"));
        geocoding.results.put("教1楼", Optional.of(new GeoCoordinate(117.0, 34.0)));
        properties.getGeo().setPrecomputeOnStartup(false);
        precomputer.precomputeOnStartup();
        assertTrue(store.current().isEmpty());
        assertEquals(0, resource.listBuildingsCalls);

        properties.getGeo().setPrecomputeOnStartup(true);
        precomputer.precomputeOnStartup();
        assertTrue(store.current().isPresent());
        assertEquals(1, resource.listBuildingsCalls);
    }

    static class FakeResource implements ResourceQueryPort {
        List<BuildingBrief> buildings = new ArrayList<>();
        RuntimeException failure;
        int listBuildingsCalls;

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            listBuildingsCalls++;
            if (failure != null) {
                throw failure;
            }
            return buildings;
        }

        @Override
        public Optional<CalendarDay> findCalendarDay(LocalDate date, String traceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public OpeningSlotMapping getOpeningSlotMapping(String traceId) {
            throw new UnsupportedOperationException();
        }
    }

    static class FakeGeocoding implements GeocodingPort {
        final Map<String, Optional<GeoCoordinate>> results = new HashMap<>();
        final List<String> calls = new ArrayList<>();

        @Override
        public Optional<GeoCoordinate> geocode(String buildingName, String traceId) {
            calls.add(buildingName);
            return results.getOrDefault(buildingName, Optional.empty());
        }
    }

    static class FakeRoute implements TravelRoutePort {
        final Map<String, Optional<Integer>> durations = new HashMap<>();
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public Optional<Integer> routeSeconds(GeoCoordinate from, GeoCoordinate to, TravelMode mode, String traceId) {
            calls.incrementAndGet();
            String key = from.lng() + "," + from.lat() + "->" + to.lng() + "," + to.lat() + ":" + mode;
            return durations.getOrDefault(key, Optional.empty());
        }
    }
}