package cn.edu.cumt.campus.governance.infrastructure.eligibility;

import cn.edu.cumt.campus.governance.domain.FeedbackContext;
import cn.edu.cumt.campus.governance.domain.FeedbackSource;
import cn.edu.cumt.campus.governance.domain.port.EligibilityOutcome;
import cn.edu.cumt.campus.governance.domain.port.ServiceTokenProvider;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ResourceEligibilityClientTest 自动化测试类。
 */
class ResourceEligibilityClientTest {

    private static final String TRACE_ID = "550e8400-e29b-41d4-a716-446655440001";

    private HttpServer server;
    private final AtomicReference<HttpHandler> handler = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            HttpHandler current = handler.get();
            if (current == null) {
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
                return;
            }
            current.handle(exchange);
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private ResourceEligibilityClient client(String serviceToken, long budgetMs) {
        return client("http://127.0.0.1:" + server.getAddress().getPort(), serviceToken, budgetMs);
    }

    private ResourceEligibilityClient client(String baseUrl, String serviceToken, long budgetMs) {
        GovernanceProperties properties = new GovernanceProperties();
        properties.getEligibility().setBaseUrl(baseUrl);
        properties.getEligibility().setConnectTimeoutMs(200);
        properties.getEligibility().setBudgetMs(budgetMs);
        ServiceTokenProvider tokenProvider = () -> serviceToken == null || serviceToken.isBlank()
                ? Optional.empty()
                : Optional.of(serviceToken);
        return new ResourceEligibilityClient(properties, tokenProvider);
    }

    private static FeedbackContext context() {
        return new FeedbackContext(
                "jti-001",
                "stu-001",
                "B2-A302",
                1L,
                "P-B2A302-V1-0101",
                Instant.parse("2026-12-16T09:55:00Z"),
                FeedbackSource.LIVE,
                LocalDate.of(2026, 12, 16),
                "S3",
                Instant.parse("2026-12-16T10:00:00Z"),
                Instant.parse("2026-12-16T10:10:00Z"));
    }

    private static String successBody(String eligibility, String traceId, String roomId, String date, String slot) {
        return successBody(eligibility, "null", traceId, roomId, date, slot);
    }

    private static String successBody(
            String eligibility,
            String reasonJson,
            String traceId,
            String roomId,
            String date,
            String slot
    ) {
        return "{\"code\":0,\"message\":\"ok\",\"traceId\":\"" + traceId + "\",\"data\":{"
                + "\"roomId\":\"" + roomId + "\",\"date\":\"" + date + "\",\"slot\":\"" + slot + "\","
                + "\"periodPair\":\"3-4\",\"eligibility\":\"" + eligibility + "\",\"reason\":" + reasonJson + ","
                + "\"noticeVersion\":\"NTC-20261216-000001\",\"ruleVersion\":\"RULE-2026-V1.0\","
                + "\"validFrom\":\"2026-12-16T10:00:00+08:00\",\"validTo\":\"2026-12-16T10:10:00+08:00\"}}";
    }

    private static void respond(
            HttpExchange exchange,
            int status,
            String contentType,
            String traceId,
            String body
    ) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (contentType != null) {
            exchange.getResponseHeaders().set("Content-Type", contentType);
        }
        if (traceId != null) {
            exchange.getResponseHeaders().set("X-Trace-Id", traceId);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Test
    @DisplayName("开放资格可用时调用 IF-A-02 并携带服务令牌与追踪标识")
    void availableResponseCallsIfA02WithServiceTokenAndTrace() {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> query = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> trace = new AtomicReference<>();
        AtomicReference<String> accept = new AtomicReference<>();
        handler.set(exchange -> {
            method.set(exchange.getRequestMethod());
            path.set(exchange.getRequestURI().getPath());
            query.set(exchange.getRequestURI().getRawQuery());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            trace.set(exchange.getRequestHeaders().getFirst("X-Trace-Id"));
            accept.set(exchange.getRequestHeaders().getFirst("Accept"));
            respond(exchange, 200, "application/json;charset=UTF-8", TRACE_ID,
                    successBody("AVAILABLE", TRACE_ID, "B2-A302", "2026-12-16", "S3"));
        });

        EligibilityOutcome outcome = client("service-secret", 500).verify(context(), TRACE_ID);

        assertEquals(EligibilityOutcome.AVAILABLE, outcome);
        assertEquals("GET", method.get());
        assertEquals("/api/v1/resource/rooms/B2-A302/eligibility", path.get());
        assertEquals("date=2026-12-16&slot=S3", query.get());
        assertEquals("Bearer service-secret", authorization.get());
        assertEquals(TRACE_ID, trace.get());
        assertEquals("application/json", accept.get());
        assertEquals(1, calls.get());
    }

    @Test
    @DisplayName("资格不可用映射为教室不可用（40302）")
    void unavailableEligibilityReturnsRoomUnavailable() {
        handler.set(exchange -> respond(exchange, 200, "application/json", TRACE_ID,
                successBody("UNAVAILABLE", "\"CLOSED\"", TRACE_ID, "B2-A302", "2026-12-16", "S3")));

        assertEquals(EligibilityOutcome.ROOM_UNAVAILABLE, client("service-secret", 500).verify(context(), TRACE_ID));
    }

    @Test
    @DisplayName("资格可用时要求 reason 为空")
    void availableEligibilityRequiresNullReason() {
        handler.set(exchange -> respond(exchange, 200, "application/json", TRACE_ID,
                successBody("AVAILABLE", "\"OPEN\"", TRACE_ID, "B2-A302", "2026-12-16", "S3")));

        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 500).verify(context(), TRACE_ID));
    }

    @Test
    @DisplayName("资格不可用时要求原因在白名单内")
    void unavailableEligibilityRequiresKnownReason() {
        handler.set(exchange -> respond(exchange, 200, "application/json", TRACE_ID,
                successBody("UNAVAILABLE", "null", TRACE_ID, "B2-A302", "2026-12-16", "S3")));
        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 500).verify(context(), TRACE_ID));

        handler.set(exchange -> respond(exchange, 200, "application/json", TRACE_ID,
                successBody("UNAVAILABLE", "\"OPEN\"", TRACE_ID, "B2-A302", "2026-12-16", "S3")));
        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 500).verify(context(), TRACE_ID));
    }

    @Test
    @DisplayName("映射 A 服务 400/404 客户端错误")
    void mapsClientErrors() {
        handler.set(exchange -> respond(exchange, 404, "application/json", TRACE_ID, "{}"));
        assertEquals(EligibilityOutcome.ROOM_NOT_FOUND, client("service-secret", 5000).verify(context(), TRACE_ID));

        handler.set(exchange -> respond(exchange, 400, "application/json", TRACE_ID, "{}"));
        assertEquals(EligibilityOutcome.INVALID_REQUEST, client("service-secret", 5000).verify(context(), TRACE_ID));
    }

    @Test
    @DisplayName("预算内对 503 重试一次")
    void retries503OnceWithinBudget() {
        AtomicInteger attempts = new AtomicInteger();
        handler.set(exchange -> {
            if (attempts.incrementAndGet() == 1) {
                respond(exchange, 503, "application/json", TRACE_ID, "{}");
            } else {
                respond(exchange, 200, "application/json", TRACE_ID,
                        successBody("AVAILABLE", TRACE_ID, "B2-A302", "2026-12-16", "S3"));
            }
        });

        assertEquals(EligibilityOutcome.AVAILABLE, client("service-secret", 500).verify(context(), TRACE_ID));
        assertEquals(2, attempts.get());
    }

    @Test
    @DisplayName("持续 503 重试一次后返回依赖不可用")
    void persistent503ReturnsDependencyUnavailableAfterOneRetry() {
        handler.set(exchange -> respond(exchange, 503, "application/json", TRACE_ID, "{}"));

        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 500).verify(context(), TRACE_ID));
        assertEquals(2, calls.get());
    }

    @Test
    @DisplayName("缺失服务令牌时跳过远程调用")
    void missingServiceTokenSkipsRemoteCall() {
        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("", 500).verify(context(), TRACE_ID));
        assertEquals(0, calls.get());
    }

    @Test
    @DisplayName("响应格式错误或不匹配时返回依赖不可用")
    void malformedOrMismatchedResponsesReturnDependencyUnavailable() {
        handler.set(exchange -> respond(exchange, 200, "application/json", null,
                successBody("AVAILABLE", TRACE_ID, "B2-A302", "2026-12-16", "S3")));
        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 500).verify(context(), TRACE_ID));

        handler.set(exchange -> respond(exchange, 200, "application/json", "550e8400-e29b-41d4-a716-446655440099",
                successBody("AVAILABLE", TRACE_ID, "B2-A302", "2026-12-16", "S3")));
        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 500).verify(context(), TRACE_ID));

        handler.set(exchange -> respond(exchange, 200, "application/json", TRACE_ID,
                successBody("AVAILABLE", TRACE_ID, "B2-A303", "2026-12-16", "S3")));
        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 500).verify(context(), TRACE_ID));

        handler.set(exchange -> respond(exchange, 200, "text/plain", TRACE_ID,
                successBody("AVAILABLE", TRACE_ID, "B2-A302", "2026-12-16", "S3")));
        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 500).verify(context(), TRACE_ID));

        handler.set(exchange -> respond(exchange, 200, "application/json", TRACE_ID, "{\"code\":0"));
        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 500).verify(context(), TRACE_ID));
    }

    @Test
    @DisplayName("调用超时返回依赖不可用")
    void timeoutReturnsDependencyUnavailable() {
        handler.set(exchange -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "application/json", TRACE_ID,
                    successBody("AVAILABLE", TRACE_ID, "B2-A302", "2026-12-16", "S3"));
        });

        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE,
                client("service-secret", 80).verify(context(), TRACE_ID));
    }

    @Test
    @DisplayName("网络失败返回依赖不可用")
    void networkFailureReturnsDependencyUnavailable() {
        ResourceEligibilityClient client = client("http://127.0.0.1:1", "service-secret", 300);

        assertEquals(EligibilityOutcome.DEPENDENCY_UNAVAILABLE, client.verify(context(), TRACE_ID));
        assertTrue(calls.get() == 0);
    }
}
