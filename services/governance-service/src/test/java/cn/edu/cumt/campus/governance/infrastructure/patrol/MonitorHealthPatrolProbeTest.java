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
 * MonitorHealthPatrolProbeTest 自动化测试类。
 */
@DisplayName("FR-E-009 B 健康巡检 HTTP 探针测试")
class MonitorHealthPatrolProbeTest {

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
        properties.getEligibility().setConnectTimeoutMs(500);
        properties.getEligibility().setBudgetMs(2000);
        properties.getHealth().setPatrolBBaseUrl("http://127.0.0.1:" + port);
        return properties;
    }

    private ObjectNode item(String roomId, String cameraId, String status, String reason,
                            String occurredAt, String lastValidAt, String recoveredAt) {
        ObjectNode item = objectMapper.createObjectNode();
        item.put("roomId", roomId);
        item.put("cameraId", cameraId);
        item.put("status", status);
        if (reason == null) {
            item.putNull("reason");
        } else {
            item.put("reason", reason);
        }
        item.put("lastObservationAt", "2026-12-28T02:00:30.000Z");
        if (lastValidAt == null) {
            item.putNull("lastValidAt");
        } else {
            item.put("lastValidAt", lastValidAt);
        }
        if (occurredAt == null) {
            item.putNull("occurredAt");
        } else {
            item.put("occurredAt", occurredAt);
        }
        if (recoveredAt == null) {
            item.putNull("recoveredAt");
        } else {
            item.put("recoveredAt", recoveredAt);
        }
        item.put("updatedAt", "2026-12-28T02:00:32.000Z");
        return item;
    }

    private String startStub(int status, AtomicReference<String> authHeader, AtomicInteger calls)
            throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/monitor/health/rooms", exchange -> {
            calls.incrementAndGet();
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String body;
            if (status != 200) {
                body = "{}";
            } else {
                ArrayNode data = objectMapper.createArrayNode();
                data.add(item("B3-B101", "CAM-01", "STREAM_LOST", "STREAM_LOST",
                        "2026-12-28T02:00:32.000Z", "2026-12-28T02:00:30.000Z", null));
                data.add(item("B3-B102", "CAM-02", "OK", null, null,
                        "2026-12-28T02:00:30.000Z", null));
                data.add(item("B3-B103", "CAM-03", "STALE", "STALE", null,
                        "2026-12-28T02:00:00.000Z", null));
                ObjectNode root = objectMapper.createObjectNode();
                root.put("code", 0);
                root.put("message", "ok");
                root.put("traceId", "550e8400-e29b-41d4-a716-446655440902");
                root.set("data", data);
                body = objectMapper.writeValueAsString(root);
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
    @DisplayName("断流/停更映射为异常信号，OK 映射为恢复信号")
    void probeMapsAbnormalAndRecoverySignals() throws IOException {
        AtomicReference<String> auth = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        String baseUrl = startStub(200, auth, calls);
        int port = Integer.parseInt(baseUrl.substring(baseUrl.lastIndexOf(':') + 1));
        MonitorHealthPatrolProbe probe = new MonitorHealthPatrolProbe(
                properties(port), () -> Optional.of("svc-e-token"), objectMapper);
        List<HealthSignal> signals = probe.probe(Instant.parse("2026-12-28T02:01:00Z"));

        assertEquals("Bearer svc-e-token", auth.get());
        assertEquals(1, calls.get());
        assertEquals(3, signals.size());
        HealthSignal lost = signals.stream()
                .filter(s -> "STREAM_LOST".equals(s.healthType())).findFirst().orElseThrow();
        assertEquals("B", lost.sourceModule());
        assertEquals("B3-B101", lost.roomId());
        assertEquals("monitor:B3-B101:CAM-01", lost.scopeKey());
        assertEquals("HIGH", lost.severity());
        assertEquals(Instant.parse("2026-12-28T02:00:32Z"), lost.occurredAt());
        assertEquals(Instant.parse("2026-12-28T02:00:30Z"), lost.lastValidAt());

        HealthSignal stale = signals.stream()
                .filter(s -> "STALE".equals(s.healthType())).findFirst().orElseThrow();
        assertEquals("B3-B103", stale.roomId());
        assertEquals("MEDIUM", stale.severity());
        assertTrue(stale.occurredAt() != null);

        HealthSignal recovered = signals.stream()
                .filter(s -> "RECOVERED".equals(s.healthType())).findFirst().orElseThrow();
        assertEquals("B3-B102", recovered.roomId());
        assertEquals("monitor:B3-B102:CAM-02", recovered.scopeKey());
    }

    @Test
    @DisplayName("服务令牌缺失时不发起请求并返回空列表")
    void probeWithoutTokenReturnsEmpty() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        String baseUrl = startStub(200, new AtomicReference<>(), calls);
        int port = Integer.parseInt(baseUrl.substring(baseUrl.lastIndexOf(':') + 1));
        MonitorHealthPatrolProbe probe = new MonitorHealthPatrolProbe(
                properties(port), () -> Optional.empty(), objectMapper);
        assertTrue(probe.probe(Instant.parse("2026-12-28T02:01:00Z")).isEmpty());
        assertEquals(0, calls.get());
    }

    @Test
    @DisplayName("依赖返回 503 时降级为空列表且不抛异常")
    void probeDegradesOnDependencyFailure() throws IOException {
        String baseUrl = startStub(503, new AtomicReference<>(), new AtomicInteger());
        int port = Integer.parseInt(baseUrl.substring(baseUrl.lastIndexOf(':') + 1));
        MonitorHealthPatrolProbe probe = new MonitorHealthPatrolProbe(
                properties(port), () -> Optional.of("svc-e-token"), objectMapper);
        assertTrue(probe.probe(Instant.parse("2026-12-28T02:01:00Z")).isEmpty());
    }
}
