package cn.edu.cumt.campus.governance.infrastructure.patrol;

import cn.edu.cumt.campus.governance.domain.HealthSignal;
import cn.edu.cumt.campus.governance.domain.port.HealthPatrolProbe;
import cn.edu.cumt.campus.governance.domain.port.ServiceTokenProvider;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * FR-E-009 B 模块健康巡检探针：调用 B-HEALTH-01（/api/v1/monitor/health/rooms），
 * 将断流、推理失败、超时停更及恢复状态映射为 HealthSignal。仅使用 SERVICE_E 只读令牌。
 */
@Component
@ConditionalOnProperty(
        prefix = "campus.governance.health",
        name = "patrol-b-enabled",
        havingValue = "true"
)
public class MonitorHealthPatrolProbe implements HealthPatrolProbe {

    private static final Logger log = LoggerFactory.getLogger(MonitorHealthPatrolProbe.class);
    private static final String HEALTH_PATH = "/api/v1/monitor/health/rooms";
    private static final int HTTP_OK = 200;
    private static final String SOURCE_B = "B";
    private static final String RECOVERED = "RECOVERED";
    private static final Set<String> ABNORMAL_STATUSES = Set.of(
            "PAUSED", "STREAM_LOST", "INFERENCE_FAILED", "STALE");

    private final GovernanceProperties properties;
    private final ServiceTokenProvider serviceTokenProvider;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    /**
     * 创建 {@link MonitorHealthPatrolProbe} 实例并注入所需依赖。
     *
     * @param properties 治理配置
     * @param serviceTokenProvider 服务令牌提供者
     * @param objectMapper JSON 解析器
     */
    public MonitorHealthPatrolProbe(
            GovernanceProperties properties,
            ServiceTokenProvider serviceTokenProvider,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.serviceTokenProvider = serviceTokenProvider;
        this.objectMapper = objectMapper;
        long connectTimeoutMs = Math.max(1, properties.getEligibility().getConnectTimeoutMs());
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    /**
     * 执行一轮 B 模块机位健康巡检。
     *
     * @param now 本轮巡检时刻（UTC）
     * @return 异常/恢复信号列表；令牌缺失或依赖失败时返回空列表
     */
    @Override
    public List<HealthSignal> probe(Instant now) {
        Optional<String> token = serviceTokenProvider.token();
        if (token.isEmpty()) {
            log.warn("event=health_patrol_b_skip reason=service_token_missing");
            return List.of();
        }
        String baseUrl = properties.getHealth().getPatrolBBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            log.warn("event=health_patrol_b_skip reason=base_url_missing");
            return List.of();
        }
        String traceId = UUID.randomUUID().toString();
        String normalizedBase = baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        long budgetMs = Math.max(1, properties.getEligibility().getBudgetMs());
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(URI.create(normalizedBase + HEALTH_PATH).toASCIIString()))
                    .timeout(Duration.ofMillis(budgetMs))
                    .header("Authorization", "Bearer " + token.get())
                    .header("Accept", "application/json")
                    .header("X-Trace-Id", traceId)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != HTTP_OK) {
                log.warn("event=health_patrol_b_http_status status={} traceId={}",
                        response.statusCode(), traceId);
                return List.of();
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null || root.path("code").asInt(-1) != 0 || !root.path("data").isArray()) {
                log.warn("event=health_patrol_b_envelope_invalid traceId={}", traceId);
                return List.of();
            }
            List<HealthSignal> signals = new ArrayList<>();
            for (JsonNode item : root.path("data")) {
                HealthSignal signal = mapItem(item, now, traceId);
                if (signal != null) {
                    signals.add(signal);
                }
            }
            log.info("event=health_patrol_b_done traceId={} signals={}", traceId, signals.size());
            return signals;
        } catch (IOException | InterruptedException | IllegalArgumentException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("event=health_patrol_b_degrade traceId={} error={}",
                    traceId, e.getClass().getSimpleName());
            return List.of();
        }
    }

    private HealthSignal mapItem(JsonNode item, Instant now, String traceId) {
        String roomId = text(item, "roomId");
        String cameraId = text(item, "cameraId");
        String status = text(item, "status");
        String reason = text(item, "reason");
        if (roomId == null || cameraId == null || status == null) {
            return null;
        }
        String scopeKey = "monitor:" + roomId + ":" + cameraId;
        String scopeJson = scopeJson(item);
        Instant lastValidAt = parseInstant(text(item, "lastValidAt"));
        if (ABNORMAL_STATUSES.contains(status)) {
            String healthType = reason != null ? reason : status;
            Instant occurredAt = parseInstant(text(item, "occurredAt"));
            if (occurredAt == null) {
                occurredAt = parseInstant(text(item, "updatedAt"));
            }
            if (occurredAt == null) {
                occurredAt = parseInstant(text(item, "lastObservationAt"));
            }
            if (occurredAt == null) {
                occurredAt = now;
            }
            String severity = "STREAM_LOST".equals(healthType)
                    || "INFERENCE_FAILED".equals(healthType) ? "HIGH" : "MEDIUM";
            return new HealthSignal(SOURCE_B, healthType, scopeKey, scopeJson, roomId, severity,
                    occurredAt, lastValidAt == null ? occurredAt : lastValidAt, null, traceId);
        }
        if (RECOVERED.equals(status) || "OK".equals(status)
                || "IDLE".equals(status) || "STARTING".equals(status)) {
            Instant recoveryAt = parseInstant(text(item, "recoveredAt"));
            Instant eventTime = recoveryAt == null ? now : recoveryAt;
            return new HealthSignal(SOURCE_B, RECOVERED, scopeKey, scopeJson, roomId, "LOW",
                    eventTime, lastValidAt == null ? eventTime : lastValidAt, eventTime, traceId);
        }
        return null;
    }

    private String scopeJson(JsonNode item) {
        String[] fields = {"roomId", "cameraId", "status", "reason", "lastObservationAt",
            "lastValidAt", "occurredAt", "recoveredAt", "updatedAt"};
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (String field : fields) {
            JsonNode value = item.path(field);
            if (value.isMissingNode() || value.isNull()) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(field).append("\":");
            if (value.isTextual()) {
                sb.append('"').append(value.asText().replace("\\", "\\\\")
                        .replace("\"", "\\\"")).append('"');
            } else {
                sb.append(value.toString());
            }
        }
        sb.append('}');
        return sb.toString();
    }

    private static String text(JsonNode item, String field) {
        JsonNode node = item.path(field);
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText();
        return value == null || value.isBlank() ? null : value;
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException first) {
            try {
                return OffsetDateTime.parse(value).toInstant();
            } catch (DateTimeParseException second) {
                return null;
            }
        }
    }
}
