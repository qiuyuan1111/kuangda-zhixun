package cn.edu.cumt.campus.search.infrastructure.geo;

import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.port.GeocodingPort;
import cn.edu.cumt.campus.search.domain.port.TravelRoutePort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/**
 * 高德开放平台 Web 服务适配器（C-08）：
 * 按 A IF-A-12 楼栋名称地理编码取得 GCJ-02 坐标；步行/骑行路径规划取得楼栋间耗时（秒）。
 * 仅由离线预计算任务调用，在线查询不调用本适配器。密钥仅来自环境变量，不写日志、不拼入异常输出；
 * 超时/不可用/配额耗尽/响应非法统一返回 Optional.empty，由调用方按缺坐标或直线估算降级。
 */
@Component
public class AmapGeoAdapter implements GeocodingPort, TravelRoutePort {

    private static final Logger log = LoggerFactory.getLogger(AmapGeoAdapter.class);

    private final SearchProperties properties;
    private final ObjectMapper objectMapper;
    private volatile RestClient cachedClient;
    private volatile int clientConnectTimeoutMs = -1;
    private volatile int clientReadTimeoutMs = -1;

    public AmapGeoAdapter(SearchProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<GeoCoordinate> geocode(String buildingName, String traceId) {
        SearchProperties.Geo geo = properties.getGeo();
        if (!geo.isEnabled() || buildingName == null || buildingName.isBlank() || !hasApiKey(geo)) {
            return Optional.empty();
        }
        try {
            String prefix = geo.getGeocodeAddressPrefix() == null ? "" : geo.getGeocodeAddressPrefix().trim();
            String address = prefix.isEmpty() ? buildingName : prefix + buildingName;
            String url = trimTrailingSlash(geo.getApiBaseUrl()) + normalizePath(geo.getGeocodePath())
                    + "?key=" + enc(geo.getApiKey())
                    + "&address=" + enc(address);
            String city = geo.getGeocodeCity() == null ? "" : geo.getGeocodeCity().trim();
            if (!city.isEmpty()) {
                url += "&city=" + enc(city) + "&citylimit=" + (geo.isGeocodeCityLimit() ? "true" : "false");
            }
            JsonNode root = get(url, geo, traceId);
            if (root == null || !"1".equals(root.path("status").asText())) {
                log.warn("amap_geocode_degraded buildingName={} reason=STATUS_NOT_OK", buildingName);
                return Optional.empty();
            }
            JsonNode geocodes = root.path("geocodes");
            if (!geocodes.isArray() || geocodes.isEmpty()) {
                log.warn("amap_geocode_degraded buildingName={} reason=EMPTY", buildingName);
                return Optional.empty();
            }
            String location = geocodes.get(0).path("location").asText("");
            Optional<GeoCoordinate> coordinate = parseCoordinate(location);
            if (coordinate.isEmpty()) {
                log.warn("amap_geocode_degraded buildingName={} reason=BAD_LOCATION", buildingName);
            }
            return coordinate;
        } catch (RuntimeException ex) {
            log.warn("amap_geocode_degraded buildingName={} reason=REQUEST_FAILED error={}",
                    buildingName, ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    @Override
    public Optional<Integer> routeSeconds(GeoCoordinate from,
                                          GeoCoordinate to,
                                          TravelMode mode,
                                          String traceId) {
        SearchProperties.Geo geo = properties.getGeo();
        if (!geo.isEnabled() || from == null || to == null || mode == null || !hasApiKey(geo)) {
            return Optional.empty();
        }
        try {
            String path = mode == TravelMode.WALK ? geo.getWalkingPath() : geo.getBicyclingPath();
            String url = trimTrailingSlash(geo.getApiBaseUrl()) + normalizePath(path)
                    + "?origin=" + formatCoordinate(from)
                    + "&destination=" + formatCoordinate(to)
                    + "&key=" + enc(geo.getApiKey());
            JsonNode root = get(url, geo, traceId);
            if (root == null || !"1".equals(root.path("status").asText())) {
                log.warn("amap_route_degraded mode={} reason=STATUS_NOT_OK", mode);
                return Optional.empty();
            }
            JsonNode paths = root.path("route").path("paths");
            if (!paths.isArray() || paths.isEmpty()) {
                log.warn("amap_route_degraded mode={} reason=NO_PATH", mode);
                return Optional.empty();
            }
            int duration = paths.get(0).path("duration").asInt(-1);
            if (duration <= 0) {
                log.warn("amap_route_degraded mode={} reason=BAD_DURATION", mode);
                return Optional.empty();
            }
            return Optional.of(duration);
        } catch (RuntimeException ex) {
            log.warn("amap_route_degraded mode={} reason=REQUEST_FAILED error={}",
                    mode, ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private JsonNode get(String url, SearchProperties.Geo geo, String traceId) {
        RestClient client = client(geo);
        RestClient.RequestHeadersSpec<?> request = client.get().uri(URI.create(url));
        if (traceId != null && !traceId.isBlank()) {
            request.header("X-Trace-Id", traceId);
        }
        try {
            ResponseEntity<byte[]> response = request.retrieve().toEntity(byte[].class);
            byte[] body = response.getBody();
            return objectMapper.readTree(body == null ? new byte[0] : body);
        } catch (RestClientException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("AMap 响应解析失败", ex);
        }
    }

    private RestClient client(SearchProperties.Geo geo) {
        int connect = Math.max(1, geo.getConnectTimeoutMs());
        int read = Math.max(1, geo.getReadTimeoutMs());
        RestClient current = cachedClient;
        if (current != null && clientConnectTimeoutMs == connect && clientReadTimeoutMs == read) {
            return current;
        }
        synchronized (this) {
            if (cachedClient == null || clientConnectTimeoutMs != connect || clientReadTimeoutMs != read) {
                SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
                factory.setConnectTimeout(Duration.ofMillis(connect));
                factory.setReadTimeout(Duration.ofMillis(read));
                cachedClient = RestClient.builder().requestFactory(factory).build();
                clientConnectTimeoutMs = connect;
                clientReadTimeoutMs = read;
            }
            return cachedClient;
        }
    }

    private static boolean hasApiKey(SearchProperties.Geo geo) {
        return geo.getApiKey() != null && !geo.getApiKey().isBlank()
                && geo.getApiBaseUrl() != null && !geo.getApiBaseUrl().isBlank();
    }

    static Optional<GeoCoordinate> parseCoordinate(String location) {
        if (location == null || location.isBlank()) {
            return Optional.empty();
        }
        String[] parts = location.trim().split(",");
        if (parts.length != 2) {
            return Optional.empty();
        }
        try {
            double lng = Double.parseDouble(parts[0].trim());
            double lat = Double.parseDouble(parts[1].trim());
            return Optional.of(new GeoCoordinate(lng, lat));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static String formatCoordinate(GeoCoordinate coordinate) {
        return BigDecimal.valueOf(coordinate.lng()).stripTrailingZeros().toPlainString()
                + "," + BigDecimal.valueOf(coordinate.lat()).stripTrailingZeros().toPlainString();
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        return path.startsWith("/") ? path : "/" + path;
    }

    private static String trimTrailingSlash(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}