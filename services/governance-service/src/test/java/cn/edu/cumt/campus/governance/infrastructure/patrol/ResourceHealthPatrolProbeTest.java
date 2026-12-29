package cn.edu.cumt.campus.governance.infrastructure.patrol;

import cn.edu.cumt.campus.governance.domain.HealthSignal;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ResourceHealthPatrolProbeTest 自动化测试类。
 */
@DisplayName("FR-E-009 A 健康巡检 HTTP 探针测试")
class ResourceHealthPatrolProbeTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private GovernanceProperties properties(int port) {
        GovernanceProperties properties = new GovernanceProperties();
        properties.getEligibility().setBaseUrl("http://127.0.0.1:" + port);
        properties.getEligibility().setConnectTimeoutMs(500);
        properties.getEligibility().setBudgetMs(2000);
        return properties;
    }

    private String envelope(ArrayNode items, long total) throws IOException {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("code", 0);
        root.put("message", "ok");
        root.put("traceId", "550e8400-e29b-41d4-a716-446655440901");
        ObjectNode data = root.putObject("data");
        data.put("checkedAt", "2026-12-28T01:00:00Z");
        data.set("items", items);
        data.put("page", 1);
        data.put("pageSize", 100);
        data.put("total", total);
        return objectMapper.writeValueAsString(root);
    }

    private ObjectNode notice(String roomId, String healthStatus, String lastValidAt) {
        ObjectNode item = objectMapper.createObjectNode();
        item.put("roomId", roomId);
        item.put("buildingId", "B2");
        item.put("date", "2026-12-28");
        item.put("periodPair", "3-4");
        item.putArray("slots").add("S3").add("S4");
        item.put("healthStatus", healthStatus);
        item.put("hasValidNotice", "HEALTHY".equals(healthStatus));
        item.put("expired", "NOTICE_EXPIRED".equals(healthStatus));
        item.put("sourceStatus", "HEALTHY".equals(healthStatus) ? "VALID" : "EXPIRED");
        item.putNull("noticeId");
        item.put("noticeVersion", "v1");
        item.putNull("publishedAt");
        item.putNull("validFrom");
        item.putNull("validTo");
        item.put("lastValidAt", lastValidAt);
        item.put("updatedAt", lastValidAt);
        item.putNull("reason");
        return item;
    }

    private ObjectNode task(String taskId, String buildingId, String healthStatus, String status,
                            String stage, String updatedAt, String lastSuccessAt) {
        ObjectNode item = objectMapper.createObjectNode();
        item.put("taskId", taskId);
        item.put("roundId", "r1");
        item.put("targetDate", "2026-12-28");
        item.put("buildingId", buildingId);
        item.put("periodPair", "3-4");
        item.put("sourceType", "ACADEMIC_EXCEL");
        item.put("stage", stage);
        item.put("status", status);
        item.put("healthStatus", healthStatus);
        item.put("fallbackStrategy", "COLLECTION_FAILED".equals(healthStatus)
                ? "SOURCE_UNAVAILABLE" : "NONE");
        item.put("fetchAttemptCount", 2);
        item.put("uploadAttemptCount", 1);
        item.put("scheduledAt", updatedAt);
        item.put("updatedAt", updatedAt);
        item.put("completedAt", updatedAt);
        if (lastSuccessAt == null) {
            item.putNull("lastSuccessAt");
        } else {
            item.put("lastSuccessAt", lastSuccessAt);
        }
        if ("COLLECTION_FAILED".equals(healthStatus)) {
            item.put("errorCode", "FETCH_FAILED");
            item.put("errorReason", "timeout");
        } else {
            item.putNull("errorCode");
            item.putNull("errorReason");
        }
        return item;
    }

    private String startStub(int status, AtomicReference<String> authHeader, AtomicInteger calls)
            throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/resource/health/notices", exchange -> {
            calls.incrementAndGet();
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String body;
            if (status != 200) {
                body = "{}";
            } else {
                ArrayNode items = objectMapper.createArrayNode();
                items.add(notice("B2-B204", "NOTICE_EXPIRED", "2026-12-28T00:00:00Z"));
                items.add(notice("B2-B205", "HEALTHY", "2026-12-28T00:30:00Z"));
                body = envelope(items, 2);
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.createContext("/api/v1/resource/health/collection-tasks", exchange -> {
            calls.incrementAndGet();
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String body;
            if (status != 200) {
                body = "{}";
            } else {
                ArrayNode items = objectMapper.createArrayNode();
                items.add(task("task-1", "B2", "COLLECTION_FAILED", "FETCH_FAILED",
                        "FETCH_FAILED", "2026-12-28T00:50:00Z", "2026-12-28T00:10:00Z"));
                items.add(task("task-2", "B3", "HEALTHY", "SUCCESS", "PARSED",
                        "2026-12-28T00:55:00Z", "2026-12-28T00:55:00Z"));
                body = envelope(items, 2);
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    @DisplayName("公告过期/缺失与采集失败映射为异常信号，健康项映射为恢复信号")
    void probeMapsAbnormalAndRecoverySignals() throws IOException {
        AtomicReference<String> auth = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        String baseUrl = startStub(200, auth, calls);
        int port = Integer.parseInt(baseUrl.substring(baseUrl.lastIndexOf(':') + 1));
        ResourceHealthPatrolProbe probe = new ResourceHealthPatrolProbe(
                properties(port), () -> Optional.of("svc-e-token"), objectMapper);
        List<HealthSignal> signals = probe.probe(Instant.parse("2026-12-28T01:05:00Z"));

        assertEquals("Bearer svc-e-token", auth.get());
        assertEquals(2, calls.get());
        assertEquals(4, signals.size());
        HealthSignal expired = signals.stream()
                .filter(s -> "NOTICE_EXPIRED".equals(s.healthType())).findFirst().orElseThrow();
        assertEquals("A", expired.sourceModule());
        assertEquals("B2-B204", expired.roomId());
        assertEquals("MEDIUM", expired.severity());
        assertEquals("notice:2026-12-28:B2-B204:3-4", expired.scopeKey());
        assertTrue(expired.lastValidAt() != null);

        HealthSignal failed = signals.stream()
                .filter(s -> "COLLECTION_FAILED".equals(s.healthType())).findFirst().orElseThrow();
        assertEquals("collection:B2:3-4", failed.scopeKey());
        assertEquals("HIGH", failed.severity());
        assertEquals(Instant.parse("2026-12-28T00:50:00Z"), failed.occurredAt());
        assertEquals(Instant.parse("2026-12-28T00:10:00Z"), failed.lastValidAt());

        long recovered = signals.stream().filter(s -> "RECOVERED".equals(s.healthType())).count();
        assertEquals(2, recovered);
    }

    @Test
    @DisplayName("服务令牌缺失时不发起请求并返回空列表")
    void probeWithoutTokenReturnsEmpty() throws IOException {
        AtomicReference<String> auth = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        String baseUrl = startStub(200, auth, calls);
        int port = Integer.parseInt(baseUrl.substring(baseUrl.lastIndexOf(':') + 1));
        ResourceHealthPatrolProbe probe = new ResourceHealthPatrolProbe(
                properties(port), () -> Optional.empty(), objectMapper);
        assertTrue(probe.probe(Instant.parse("2026-12-28T01:05:00Z")).isEmpty());
        assertEquals(0, calls.get());
    }

    @Test
    @DisplayName("依赖返回 503 时降级为空列表且不抛异常")
    void probeDegradesOnDependencyFailure() throws IOException {
        String baseUrl = startStub(503, new AtomicReference<>(), new AtomicInteger());
        int port = Integer.parseInt(baseUrl.substring(baseUrl.lastIndexOf(':') + 1));
        ResourceHealthPatrolProbe probe = new ResourceHealthPatrolProbe(
                properties(port), () -> Optional.of("svc-e-token"), objectMapper);
        List<HealthSignal> signals = probe.probe(Instant.parse("2026-12-28T01:05:00Z"));
        assertTrue(signals.isEmpty());
    }
}
