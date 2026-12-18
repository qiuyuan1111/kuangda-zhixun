package cn.edu.cumt.campus.search.infrastructure.upstream;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UpstreamHttpClient：统一响应体解析、非 0 业务码/非 2xx/非法 JSON 一律抛 UpstreamUnavailableException、
 * X-Trace-Id 与服务令牌透传、404 在 getAllowNotFound 下返回 null。
 */
class UpstreamHttpClientTest {

    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> responseBody = new AtomicReference<>();
    private final AtomicReference<Integer> responseStatus = new AtomicReference<>(200);
    private final AtomicReference<String> seenTrace = new AtomicReference<>();
    private final AtomicReference<String> seenAuth = new AtomicReference<>();

    private UpstreamHttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            seenTrace.set(exchange.getRequestHeaders().getFirst("X-Trace-Id"));
            seenAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus.get(), body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        SearchProperties properties = new SearchProperties();
        properties.getUpstream().setServiceToken("svc-token");
        client = new UpstreamHttpClient(properties, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void parsesUnifiedResponseAndForwardsTraceAndServiceToken() {
        responseBody.set("{\"code\":0,\"message\":\"ok\",\"traceId\":\"t\",\"data\":{\"total\":1,\"pageSize\":20}}");
        JsonNode data = client.get(baseUrl, "/api/v1/resource/rooms", "page=1", "trace-1");
        assertNotNull(data);
        assertEquals(1, data.path("total").asInt());
        assertEquals("trace-1", seenTrace.get());
        assertEquals("Bearer svc-token", seenAuth.get());
    }

    @Test
    void nonZeroBusinessCodeThrows() {
        responseBody.set("{\"code\":40401,\"message\":\"not found\",\"traceId\":\"t\",\"data\":null}");
        UpstreamUnavailableException ex = assertThrows(UpstreamUnavailableException.class,
                () -> client.get(baseUrl, "/x", null, "trace-1"));
        assertTrue(ex.getMessage().contains("业务码非 0"));
    }

    @Test
    void non2xxThrowsUnlessAllowNotFoundSees404() {
        responseStatus.set(500);
        responseBody.set("{\"code\":50001,\"message\":\"err\",\"traceId\":\"t\",\"data\":null}");
        assertThrows(UpstreamUnavailableException.class, () -> client.get(baseUrl, "/x", null, "trace-1"));

        responseStatus.set(404);
        responseBody.set("{\"code\":40401,\"message\":\"no snapshot\",\"traceId\":\"t\",\"data\":null}");
        assertNull(client.getAllowNotFound(baseUrl, "/x", null, "trace-1"));
        assertThrows(UpstreamUnavailableException.class, () -> client.get(baseUrl, "/x", null, "trace-1"));
    }

    @Test
    void illegalJsonOrNonObjectThrows() {
        responseStatus.set(200);
        responseBody.set("not-json");
        assertThrows(UpstreamUnavailableException.class, () -> client.get(baseUrl, "/x", null, "trace-1"));

        responseBody.set("[1,2,3]");
        assertThrows(UpstreamUnavailableException.class, () -> client.get(baseUrl, "/x", null, "trace-1"));
    }
}
