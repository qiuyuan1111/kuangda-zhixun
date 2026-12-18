package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.SeatMapConfiguration;
import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** 以测试身份和本机 HTTP 资源服务驱动 Spring MVC、D 库和 Redis 页面映射。 */
class DetailSnapshotIT {
    @EnableWebMvc
    static class WebConfig {}

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Caller STUDENT = new Caller("STUDENT", "student", "session-one", true);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-16T02:30:00Z"), ZoneOffset.UTC);
    private static final String ROOM = "B2-A302";
    private static final String V1 = """
            {"roomId":"B2-A302","layoutVersion":1,"capacity":2,"gridRows":1,"gridCols":2,
             "publishedAt":"2026-12-15T08:00:00+08:00","seats":[
             {"posId":"internal-a","row":1,"col":1,"x":0.123456,"y":0},
             {"posId":"internal-b","row":1,"col":2,"x":2.25,"y":0}]}
            """;
    private static final String V2 = """
            {"roomId":"B2-A302","layoutVersion":2,"capacity":3,"gridRows":2,"gridCols":3,
             "publishedAt":"2026-12-16T08:00:00+08:00","seats":[
             {"posId":"internal-b","row":1,"col":1,"x":1,"y":1},
             {"posId":"internal-a","row":2,"col":2,"x":1.5,"y":2,"prevPosId":"internal-b"},
             {"posId":"internal-c","row":2,"col":3,"x":2.75,"y":2}]}
            """;

    private final String credential = UUID.randomUUID().toString();
    private final AtomicInteger layoutCalls = new AtomicInteger();
    private final GenericWebApplicationContext context = new GenericWebApplicationContext();
    private volatile String layout = V1;
    private volatile int layoutStatus = 200;
    private volatile boolean closed;
    private HttpServer upstream;
    private LettuceConnectionFactory connections;
    private JdbcTemplate jdbc;
    private StringRedisTemplate redis;
    private ResourceEligibilityClient resource;
    private MockMvc mvc;

    @BeforeEach
    void start() throws IOException {
        int mysql = Integer.parseInt(System.getenv("SEATMAP_TEST_MYSQL_PORT"));
        var db = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:" + mysql
                + "/campus_seatmap?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true",
                System.getenv("SEATMAP_TEST_MYSQL_USER"), System.getenv("SEATMAP_TEST_MYSQL_PASSWORD"));
        jdbc = new JdbcTemplate(db);
        assertThat(jdbc.queryForList("SHOW TABLES")).as("仅允许本机隔离空库").isEmpty();
        Flyway.configure().dataSource(db).locations("filesystem:../../database/seatmap/migration").load().migrate();
        connections = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(System.getenv("SEATMAP_TEST_REDIS_PORT")));
        connections.afterPropertiesSet();
        redis = new StringRedisTemplate(connections);
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/v1/resource/rooms", this::respond);
        upstream.start();
        resource = new ResourceEligibilityClient(URI.create("http://127.0.0.1:" + upstream.getAddress().getPort()),
                Duration.ofSeconds(2), () -> credential);

        context.setServletContext(new MockServletContext());
        context.setEnvironment(new MockEnvironment()
                .withProperty("seatmap.layout-recheck", "PT0S")
                .withProperty("seatmap.feedback-context-key",
                        java.util.Base64.getEncoder().encodeToString(new byte[32]))
                .withProperty("seatmap.kafka.error-handler-enabled", "false"));
        var beans = context.getBeanFactory();
        beans.registerSingleton("clock", CLOCK);
        beans.registerSingleton("dataSource", db);
        beans.registerSingleton("redis", redis);
        beans.registerSingleton("resource", resource);
        beans.registerSingleton("identities", (DetailController.IdentityResolver) (principal, roomId) -> STUDENT);
        new AnnotatedBeanDefinitionReader(context).register(WebConfig.class, SeatMapConfiguration.class);
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void stop() {
        context.close();
        if (connections != null) {
            connections.destroy();
        }
        if (upstream != null) {
            upstream.stop(0);
        }
    }

    @Test
    void publishedLayoutsHaveExactGeometryIsolatedKeysAndNoInheritedState() throws Exception {
        var first = request(200, 0);
        verifySeats(first, V1);
        var firstSeat = data(first).at("/seats/0");
        assertThat(firstSeat.path("displayState").textValue()).isEqualTo("UNCONFIRMED");
        assertThat(firstSeat.has("restricted")).isFalse();
        String oldPage = first.getHeader("X-Page-Id");
        String oldKey = firstSeat.path("seatKey").textValue();
        var pages = context.getBean(RedisPageMappings.class);
        var slot = resource.lookup(new RoomSlot(ROOM, LocalDate.parse("2026-12-16"), "S3"), UUID.randomUUID())
                .orElseThrow();
        assertThat(pages.resolve(STUDENT, slot, 1, oldPage, oldKey)).contains("internal-a");
        assertThat(redis.getExpire("seatmap:page:" + oldPage)).isBetween(1L, 600L);
        assertThat(pages.resolve(new Caller("STUDENT", "student", "other", true), slot, 1, oldPage, oldKey)).isEmpty();
        assertThat(pages.resolve(new Caller("STUDENT", "other", "session-one", true), slot, 1, oldPage, oldKey)).isEmpty();

        jdbc.update("""
                UPDATE seat_display_state SET display_state='FREE', source='LIVE', camera_id='private-camera',
                  session_id='private-monitor', capture_time='2026-12-16 02:28:30', publish_time='2026-12-16 02:28:31',
                  last_valid_capture_time='2026-12-16 02:28:30', valid=1, restricted=1, restriction_at='2026-12-16 02:29:00'
                WHERE room_id=? AND layout_version=1 AND pos_id='internal-a'
                """, ROOM);
        var second = request(200, 0);
        var detail = data(second);
        assertThat(detail.at("/seats/0/displayState").textValue()).isEqualTo("FREE");
        assertThat(detail.at("/seats/0/restricted").booleanValue()).isTrue();
        assertThat(detail.path("latestCaptureTime").textValue()).isEqualTo("2026-12-16T02:28:30Z");
        assertThat(detail.path("source").textValue()).isEqualTo("LIVE");
        assertThat(detail.at("/seats/0/seatKey").textValue()).isNotEqualTo(oldKey);
        assertThat(second.getHeader("X-Page-Id")).isNotEqualTo(oldPage);
        assertThat(pages.resolve(STUDENT, slot, 1, second.getHeader("X-Page-Id"), oldKey)).isEmpty();

        layout = V1.replace("0.123456", "1.234567");
        request(409, 40901);
        layout = V2.replace("\"capacity\":3", "\"capacity\":4");
        request(409, 40901);
        assertThat(head()).isOne();
        layout = V2;
        var changed = request(200, 0);
        verifySeats(changed, V2);
        assertThat(head()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM layout_position", Integer.class)).isEqualTo(5);
        assertThat(pages.resolve(STUDENT, slot, head(), oldPage, oldKey)).isEmpty();
        for (JsonNode seat : data(changed).path("seats")) {
            assertThat(seat.path("displayState").textValue()).isEqualTo("UNCONFIRMED");
            assertThat(seat.has("restricted")).isFalse();
        }
        layout = V1;
        request(409, 40901);
        assertThat(head()).isEqualTo(2);
        layoutStatus = 404;
        request(404, 40401);
        layoutStatus = 503;
        request(503, 50301);
        assertThat(head()).isEqualTo(2);
        int calls = layoutCalls.get();
        closed = true;
        request(403, 40302);
        assertThat(layoutCalls.get()).isEqualTo(calls);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log WHERE event_type='SYNC_FAILED'",
                Integer.class)).isEqualTo(5);
    }

    private long head() {
        return jdbc.queryForObject("SELECT layout_version FROM layout_head WHERE room_id=?", Long.class, ROOM);
    }

    private MockHttpServletResponse request(int status, int code) throws Exception {
        String trace = UUID.randomUUID().toString();
        var response = mvc.perform(get("/api/v1/seatmap/rooms/{roomId}", ROOM).principal(() -> "verified")
                .header("X-Trace-Id", trace).param("date", "2026-12-16").param("slot", "S3"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getHeader("X-Trace-Id")).isEqualTo(trace);
        var body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").intValue()).isEqualTo(code);
        assertThat(body.path("traceId").textValue()).isEqualTo(trace);
        assertThat(body.toString()).doesNotContain("internal-", "private-", "posId", "cameraId", "sessionId");
        if (status != 200) {
            assertThat(response.containsHeader("X-Page-Id")).isFalse();
            assertThat(body.path("data").isNull()).isTrue();
        }
        return response;
    }

    private static JsonNode data(MockHttpServletResponse response) throws IOException {
        return JSON.readTree(response.getContentAsByteArray()).path("data");
    }

    private static void verifySeats(MockHttpServletResponse response, String expected) throws IOException {
        var published = JSON.readTree(expected);
        var detail = data(response);
        assertThat(detail.path("layoutVersion")).isEqualTo(published.path("layoutVersion"));
        assertThat(detail.at("/room/building").textValue()).isEqualTo("博学楼2号楼");
        assertThat(detail.at("/room/floor").intValue()).isEqualTo(3);
        assertThat(detail.at("/room/roomNo").textValue()).isEqualTo("A302");
        assertThat(detail.path("noticeSlot").textValue()).isEqualTo("3-4");
        var seats = detail.path("seats");
        assertThat(seats.size()).isEqualTo(published.path("capacity").intValue());
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < seats.size(); i++) {
            var seat = seats.get(i);
            var original = published.path("seats").get(i);
            assertThat(seat.path("x").decimalValue()).isEqualByComparingTo(original.path("x").decimalValue());
            assertThat(seat.path("y").decimalValue()).isEqualByComparingTo(original.path("y").decimalValue());
            assertThat(keys.add(seat.path("seatKey").textValue())).isTrue();
        }
        System.out.printf("TC-D-001 API layoutVersion=%d, coordinates matched=%d/%d, unique keys=%d%n",
                detail.path("layoutVersion").longValue(), seats.size(), published.path("capacity").intValue(), keys.size());
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!("Bearer " + credential).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            var item = JSON.createObjectNode().put("roomId", ROOM).put("eligibility", closed ? "UNAVAILABLE" : "AVAILABLE")
                    .put("noticeVersion", "N1").put("ruleVersion", "R1")
                    .put("validFrom", "2026-12-16T10:10:00+08:00").put("validTo", "2026-12-16T12:00:00+08:00");
            if (closed) {
                item.put("reason", "CLOSED");
            } else {
                item.putNull("reason");
            }
            JsonNode data;
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/" + ROOM + "/eligibility")) {
                data = item.put("date", "2026-12-16").put("slot", "S3").put("periodPair", "3-4");
            } else if (path.endsWith("/" + ROOM + "/layout")) {
                layoutCalls.incrementAndGet();
                if (layoutStatus != 200) {
                    var error = JSON.createObjectNode().put("code", layoutStatus * 100 + 1)
                            .put("traceId", exchange.getRequestHeaders().getFirst("X-Trace-Id"))
                            .put("message", "资源查询失败").putNull("data");
                    byte[] body = JSON.writeValueAsBytes(error);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(layoutStatus, body.length);
                    exchange.getResponseBody().write(body);
                    return;
                }
                data = JSON.readTree(layout);
            } else {
                item.put("buildingId", "B2").put("buildingName", "博学楼2号楼").put("floor", 3)
                        .put("roomNo", "A302").put("venueCategory", "公用多媒体").put("temporarilyClosed", closed);
                var list = JSON.createObjectNode().put("snapshotVersion", "V1").put("page", 1).put("pageSize", 100)
                        .put("total", 1);
                list.putArray("items").add(item);
                list.putArray("unavailableScopes");
                data = list;
            }
            String trace = exchange.getRequestHeaders().getFirst("X-Trace-Id");
            byte[] body = JSON.writeValueAsBytes(Map.of("data", data, "code", 0, "message", "ok", "traceId", trace));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("X-Trace-Id", trace);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
