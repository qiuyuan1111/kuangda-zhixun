package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.BuildingGeo;
import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;
import cn.edu.cumt.campus.search.domain.model.GeoSource;
import cn.edu.cumt.campus.search.domain.model.TravelLeg;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrix;
import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrixKey;
import cn.edu.cumt.campus.search.domain.model.TravelTimeSource;
import cn.edu.cumt.campus.search.domain.policy.GeoDistancePolicy;
import cn.edu.cumt.campus.search.domain.port.GeocodingPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.domain.port.TravelRoutePort;
import cn.edu.cumt.campus.search.domain.port.TravelTimeMatrixStore;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * C-08 楼栋地理配置与离线楼栋耗时矩阵预计算任务：
 * 1) 经 A IF-A-12 读取启用楼栋清单（只读，不自建楼栋数据）；
 * 2) 人工校正坐标优先，其次按楼栋名称调用高德地理编码（GCJ-02），失败保留 MISSING，不以默认值补齐；
 * 3) 对坐标齐全的楼栋两两预计算 WALK/RIDE 路径耗时（秒）；路径未覆盖/配额耗尽/超时时回退直线距离估算并标注 STRAIGHT_LINE；
 * 4) 每日夜间（Asia/Shanghai，默认 03:30）重算并原子替换快照；在线查询仅读快照，不调用高德；
 * 5) 任一步失败保留上一版有效快照，不写入半成品或编造数据。
 */
@Service
public class TravelTimeMatrixPrecomputer {

    private static final Logger log = LoggerFactory.getLogger(TravelTimeMatrixPrecomputer.class);

    private final ResourceQueryPort resourceQueryPort;
    private final GeocodingPort geocodingPort;
    private final TravelRoutePort travelRoutePort;
    private final TravelTimeMatrixStore matrixStore;
    private final SearchProperties properties;

    public TravelTimeMatrixPrecomputer(ResourceQueryPort resourceQueryPort,
                                       GeocodingPort geocodingPort,
                                       TravelRoutePort travelRoutePort,
                                       TravelTimeMatrixStore matrixStore,
                                       SearchProperties properties) {
        this.resourceQueryPort = resourceQueryPort;
        this.geocodingPort = geocodingPort;
        this.travelRoutePort = travelRoutePort;
        this.matrixStore = matrixStore;
        this.properties = properties;
    }

    /**
     * 每日夜间定时重算（默认 cron 0 30 3 * * *，Asia/Shanghai）。
     */
    @Scheduled(cron = "${campus.search.geo.matrix-refresh-cron:0 30 3 * * *}", zone = "Asia/Shanghai")
    public void scheduledRecompute() {
        recompute("schedule-" + UUID.randomUUID());
    }

    /**
     * 可选：应用启动后立即预计算（campus.search.geo.precompute-on-startup=true，默认关闭）。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void precomputeOnStartup() {
        if (properties.getGeo().isEnabled() && properties.getGeo().isPrecomputeOnStartup()) {
            recompute("startup-" + UUID.randomUUID());
        }
    }

    /**
     * 执行一次预计算并原子替换矩阵快照；上游/高德异常时保留上一版快照。
     */
    public synchronized Optional<TravelTimeMatrix> recompute(String traceId) {
        SearchProperties.Geo geo = properties.getGeo();
        if (!geo.isEnabled()) {
            return matrixStore.current();
        }
        String effectiveTraceId = traceId == null || traceId.isBlank() ? UUID.randomUUID().toString() : traceId;
        try {
            List<BuildingBrief> briefs = resourceQueryPort.listBuildings(effectiveTraceId);
            if (briefs == null || briefs.isEmpty()) {
                log.warn("travel_matrix_recompute_skipped traceId={} reason=EMPTY_BUILDINGS", effectiveTraceId);
                return matrixStore.current();
            }
            Map<String, BuildingBrief> uniqueBuildings = new LinkedHashMap<>();
            for (BuildingBrief brief : briefs) {
                if (brief != null && brief.buildingId() != null && !brief.buildingId().isBlank()) {
                    uniqueBuildings.putIfAbsent(brief.buildingId(), brief);
                }
            }
            if (uniqueBuildings.isEmpty()) {
                log.warn("travel_matrix_recompute_skipped traceId={} reason=NO_VALID_BUILDING", effectiveTraceId);
                return matrixStore.current();
            }

            List<BuildingGeo> buildingGeos = new ArrayList<>();
            TravelTimeMatrix previous = matrixStore.current().orElse(null);
            Map<String, BuildingGeo> previousBuildings = new LinkedHashMap<>();
            if (previous != null) {
                for (BuildingGeo old : previous.buildings()) {
                    if (old != null && old.buildingId() != null) {
                        previousBuildings.putIfAbsent(old.buildingId(), old);
                    }
                }
            }
            for (BuildingBrief brief : uniqueBuildings.values()) {
                buildingGeos.add(resolveBuildingGeo(
                        brief, geo, effectiveTraceId, previousBuildings.get(brief.buildingId())));
            }

            Map<TravelTimeMatrixKey, TravelLeg> legs = new LinkedHashMap<>();
            int routeLegs = 0;
            int estimatedLegs = 0;
            int walkSpeed = GeoDistancePolicy.walkSpeedOrDefault(geo.getWalkSpeedMetersPerMinute());
            int rideSpeed = GeoDistancePolicy.rideSpeedOrDefault(geo.getRideSpeedMetersPerMinute());
            for (BuildingGeo from : buildingGeos) {
                for (BuildingGeo to : buildingGeos) {
                    if (from.buildingId().equals(to.buildingId())) {
                        for (TravelMode mode : TravelMode.values()) {
                            legs.put(new TravelTimeMatrixKey(from.buildingId(), to.buildingId(), mode),
                                    new TravelLeg(0, TravelTimeSource.ROUTE));
                        }
                        continue;
                    }
                    if (!from.hasCoordinate() || !to.hasCoordinate()) {
                        continue;
                    }
                    for (TravelMode mode : TravelMode.values()) {
                        TravelTimeMatrixKey key =
                                new TravelTimeMatrixKey(from.buildingId(), to.buildingId(), mode);
                        Optional<Integer> routed = safeRouteSeconds(
                                from.coordinate(), to.coordinate(), mode, effectiveTraceId);
                        if (routed.isPresent() && routed.get() > 0) {
                            legs.put(key, new TravelLeg(routed.get(), TravelTimeSource.ROUTE));
                            routeLegs++;
                        } else {
                            int speed = mode == TravelMode.WALK ? walkSpeed : rideSpeed;
                            int seconds = GeoDistancePolicy.estimateSeconds(from.coordinate(), to.coordinate(), speed);
                            legs.put(key, new TravelLeg(seconds, TravelTimeSource.STRAIGHT_LINE));
                            estimatedLegs++;
                        }
                    }
                }
            }

            if (previous != null && previousRouteLegs(previous) > 0 && routeLegs == 0 && estimatedLegs > 0) {
                log.warn("travel_matrix_recompute_kept_previous traceId={} reason=ALL_ROUTE_LEGS_FALLBACK previousVersion={}",
                        effectiveTraceId, previous.version());
                return Optional.of(previous);
            }

            Instant now = Instant.now();
            TravelTimeMatrix matrix = new TravelTimeMatrix(
                    "matrix-" + now.toEpochMilli(),
                    now,
                    buildingGeos,
                    legs);
            matrixStore.replace(matrix);
            long missing = buildingGeos.stream().filter(b -> !b.hasCoordinate()).count();
            log.info("travel_matrix_recomputed traceId={} buildings={} withCoord={} missingCoord={} routeLegs={} estimatedLegs={} version={}",
                    effectiveTraceId, buildingGeos.size(), buildingGeos.size() - missing, missing,
                    routeLegs, estimatedLegs, matrix.version());
            return Optional.of(matrix);
        } catch (UpstreamUnavailableException ex) {
            log.warn("travel_matrix_recompute_failed traceId={} reason=UPSTREAM_UNAVAILABLE keepPrevious=true",
                    effectiveTraceId);
            return matrixStore.current();
        } catch (RuntimeException ex) {
            log.error("travel_matrix_recompute_failed traceId={} reason={} keepPrevious=true",
                    effectiveTraceId, ex.getClass().getSimpleName());
            return matrixStore.current();
        }
    }

    private BuildingGeo resolveBuildingGeo(BuildingBrief brief,
                                           SearchProperties.Geo geo,
                                           String traceId,
                                           BuildingGeo previous) {
        Optional<GeoCoordinate> manual = parseManualCoordinate(geo.getManualCoordinates(), brief.buildingId());
        if (manual.isPresent()) {
            return new BuildingGeo(brief.buildingId(), brief.buildingName(), brief.buildingType(),
                    manual.get(), GeoSource.MANUAL);
        }
        Optional<GeoCoordinate> geocoded;
        try {
            geocoded = geocodingPort.geocode(brief.buildingName(), traceId);
        } catch (RuntimeException ex) {
            log.warn("geocode_failed traceId={} buildingId={} error={}",
                    traceId, brief.buildingId(), ex.getClass().getSimpleName());
            geocoded = Optional.empty();
        }
        if (geocoded != null && geocoded.isPresent()) {
            return new BuildingGeo(brief.buildingId(), brief.buildingName(), brief.buildingType(),
                    geocoded.get(), GeoSource.GEOCODED);
        }
        if (previous != null && previous.hasCoordinate()) {
            log.warn("geocode_reused_previous traceId={} buildingId={} source={}",
                    traceId, brief.buildingId(), previous.source());
            return new BuildingGeo(brief.buildingId(), brief.buildingName(), brief.buildingType(),
                    previous.coordinate(), previous.source());
        }
        return new BuildingGeo(brief.buildingId(), brief.buildingName(), brief.buildingType(),
                null, GeoSource.MISSING);
    }

    private static long previousRouteLegs(TravelTimeMatrix previous) {
        if (previous == null || previous.legs() == null) {
            return 0;
        }
        return previous.legs().values().stream()
                .filter(leg -> leg != null && leg.source() == TravelTimeSource.ROUTE && leg.durationSeconds() > 0)
                .count();
    }

    private Optional<Integer> safeRouteSeconds(GeoCoordinate from,
                                               GeoCoordinate to,
                                               TravelMode mode,
                                               String traceId) {
        try {
            Optional<Integer> routed = travelRoutePort.routeSeconds(from, to, mode, traceId);
            return routed == null ? Optional.empty() : routed;
        } catch (RuntimeException ex) {
            log.warn("route_failed traceId={} mode={} error={}",
                    traceId, mode, ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    static Optional<GeoCoordinate> parseManualCoordinate(Map<String, String> manualCoordinates,
                                                        String buildingId) {
        if (manualCoordinates == null || buildingId == null) {
            return Optional.empty();
        }
        String raw = manualCoordinates.get(buildingId);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String[] parts = raw.trim().split(",");
        if (parts.length != 2) {
            log.warn("manual_coordinate_invalid buildingId={}", buildingId);
            return Optional.empty();
        }
        try {
            return Optional.of(new GeoCoordinate(
                    Double.parseDouble(parts[0].trim()),
                    Double.parseDouble(parts[1].trim())));
        } catch (IllegalArgumentException ex) {
            log.warn("manual_coordinate_invalid buildingId={}", buildingId);
            return Optional.empty();
        }
    }
}