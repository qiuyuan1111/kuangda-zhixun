package cn.edu.cumt.campus.search.infrastructure.geo;

import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AmapGeoAdapterTest {

    private HttpServer server;
    private SearchProperties properties;
    private AmapGeoAdapter adapter;
    private final List<String> paths = new ArrayList<>();
    private final List<Map<String, String>> queries = new ArrayList<>();
    private final AtomicInteger requestCount = new AtomicInteger();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", this::handle);
        server.start();
        properties = new SearchProperties();
        properties.getGeo().setApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.getGeo().setApiKey("test-key");
        properties.getGeo().setConnectTimeoutMs(300);
        properties.getGeo().setReadTimeoutMs(300);
        adapter = new AmapGeoAdapter(properties, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        requestCount.incrementAndGet();
        String path = exchange.getRequestURI().getPath();
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        synchronized (paths) {
            paths.add(path + "?" + exchange.getRequestURI().getRawQuery());
            queries.add(query);
        }
        String address = query.getOrDefault("address", "");
        String body;
        if (path.equals("/v3/geocode/geo")) {
            if (address.equals("慢楼")) {
                try {
                    Thread.sleep(600);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                body = "{\"status\":\"1\",\"geocodes\":[{\"location\":\"117.1,34.1\"}]}";
            } else if (address.equals("教1楼")) {
                body = "{\"status\":\"1\",\"geocodes\":[{\"location\":\"117.123456,34.123456\"}]}";
            } else if (address.equals("无结果楼")) {
                body = "{\"status\":\"1\",\"geocodes\":[]}";
            } else if (address.equals("配额耗尽楼")) {
                body = "{\"status\":\"0\",\"info\":\"DAILY_QUERY_OVER_LIMIT\",\"infocode\":\"10003\",\"geocodes\":[]}";
            } else if (address.equals("坏坐标楼")) {
                body = "{\"status\":\"1\",\"geocodes\":[{\"location\":\"not-a-coordinate\"}]}";
            } else {
                body = "{\"status\":\"1\",\"geocodes\":[{\"location\":\"117.2,34.2\"}]}";
            }
        } else if (path.equals("/v3/direction/walking")) {
            if (query.getOrDefault("origin", "").equals("117,34")
                    && query.getOrDefault("destination", "").equals("117.01,34")) {
                body = "{\"status\":\"1\",\"route\":{\"paths\":[{\"duration\":\"720\"}]}}";
            } else if (query.getOrDefault("origin", "").equals("117.01,34")) {
                body = "{\"status\":\"0\",\"info\":\"OVER_QUOTA\",\"infocode\":\"10003\"}";
            } else {
                body = "{\"status\":\"1\",\"route\":{\"paths\":[{\"duration\":\"300\"}]}}";
            }
        } else if (path.equals("/v3/direction/bicycling")) {
            body = "{\"status\":\"1\",\"route\":{\"paths\":[{\"duration\":\"240\"}]}}";
        } else {
            body = "{\"status\":\"0\"}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> map = new HashMap<>();
        if (raw == null || raw.isBlank()) {
            return map;
        }
        for (String pair : raw.split("&")) {
            int idx = pair.indexOf('=');
            String key = idx < 0 ? pair : pair.substring(0, idx);
            String value = idx < 0 ? "" : pair.substring(idx + 1);
            map.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return map;
    }

    @Test
    void geocodeSuccessReturnsGcj02CoordinateAndSendsNameAndKey() {
        Optional<GeoCoordinate> result = adapter.geocode("教1楼", "trace-geo-1");
        assertTrue(result.isPresent());
        assertEquals(117.123456, result.get().lng(), 0.0000001);
        assertEquals(34.123456, result.get().lat(), 0.0000001);
        assertEquals(1, requestCount.get());
        assertTrue(paths.get(0).startsWith("/v3/geocode/geo?"));
        assertEquals("教1楼", queries.get(0).get("address"));
        assertEquals("test-key", queries.get(0).get("key"));
    }

    @Test
    void geocodeSendsConfiguredCityAndAddressPrefixToAvoidOffCampusMatch() {
        properties.getGeo().setGeocodeCity("徐州");
        properties.getGeo().setGeocodeCityLimit(true);
        properties.getGeo().setGeocodeAddressPrefix("中国矿业大学");
        assertTrue(adapter.geocode("教1楼", "t-prefix").isPresent());
        assertEquals("中国矿业大学教1楼", queries.get(0).get("address"));
        assertEquals("徐州", queries.get(0).get("city"));
        assertEquals("true", queries.get(0).get("citylimit"));
    }

    @Test
    void geocodeDegradesToEmptyWhenNoResultQuotaExceededBadLocationOrTimeout() {
        assertTrue(adapter.geocode("无结果楼", null).isEmpty());
        assertTrue(adapter.geocode("配额耗尽楼", null).isEmpty());
        assertTrue(adapter.geocode("坏坐标楼", null).isEmpty());
        long start = System.nanoTime();
        assertTrue(adapter.geocode("慢楼", null).isEmpty());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(elapsedMs < 2500, "读取超时应快速降级，实际=" + elapsedMs);
    }

    @Test
    void blankKeyOrBlankNameDoesNotCallAmap() {
        properties.getGeo().setApiKey(" ");
        assertTrue(adapter.geocode("教1楼", null).isEmpty());
        assertTrue(adapter.routeSeconds(new GeoCoordinate(117.0, 34.0), new GeoCoordinate(117.01, 34.0),
                TravelMode.WALK, null).isEmpty());
        properties.getGeo().setApiKey("test-key");
        assertTrue(adapter.geocode(" ", null).isEmpty());
        assertEquals(0, requestCount.get());
    }

    @Test
    void routeWalkingAndBicyclingReturnDurationSeconds() {
        GeoCoordinate from = new GeoCoordinate(117.0, 34.0);
        GeoCoordinate to = new GeoCoordinate(117.01, 34.0);
        assertEquals(Optional.of(720), adapter.routeSeconds(from, to, TravelMode.WALK, "t1"));
        assertEquals(Optional.of(240), adapter.routeSeconds(from, to, TravelMode.RIDE, "t2"));
        assertTrue(paths.get(0).startsWith("/v3/direction/walking?"));
        assertEquals("117,34", queries.get(0).get("origin"));
        assertEquals("117.01,34", queries.get(0).get("destination"));
        assertTrue(paths.get(1).startsWith("/v3/direction/bicycling?"));
    }

    @Test
    void routeFallsBackToEmptyOnQuotaOrMissingPath() {
        GeoCoordinate from = new GeoCoordinate(117.01, 34.0);
        GeoCoordinate to = new GeoCoordinate(117.0, 34.0);
        assertTrue(adapter.routeSeconds(from, to, TravelMode.WALK, null).isEmpty());
    }
}