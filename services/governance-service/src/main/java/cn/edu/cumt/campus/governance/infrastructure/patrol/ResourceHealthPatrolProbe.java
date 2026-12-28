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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * FR-E-009 A 模块健康巡检探针：轮询 A-API-29（公告健康）与 A-API-30（采集任务健康），
 * 将异常与恢复映射为 HealthSignal。仅使用 SERVICE_E 只读令牌；HTTP/解析失败降级为空列表。
 */
@Component
@ConditionalOnProperty(
        prefix = "campus.governance.health",
        name = "patrol-a-enabled",
        havingValue = "true"
)
public class ResourceHealthPatrolProbe implements HealthPatrolProbe {

    private static final Logger log = LoggerFactory.getLogger(ResourceHealthPatrolProbe.class);
    private static final String NOTICES_PATH = "/api/v1/resource/health/notices";
    private static final String COLLECTION_TASKS_PATH = "/api/v1/resource/health/collection-tasks";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 50;
    private static final int HTTP_OK = 200;
    private static final String HEALTHY = "HEALTHY";
    private static final String RECOVERED = "RECOVERED";
    private static final String COLLECTION_FAILED = "COLLECTION_FAILED";
    private static final String SOURCE_A = "A";

    private final GovernanceProperties properties;
    private final ServiceTokenProvider serviceTokenProvider;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    /**
     * 创建 {@link ResourceHealthPatrolProbe} 实例并注入所需依赖。
     *
     * @param properties 治理配置
     * @param serviceTokenProvider 服务令牌提供者
     * @param objectMapper JSON 解析器
     */
    public ResourceHealthPatrolProbe(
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
     * 执行一轮 A 模块健康巡检。
     *
     * @param now 本轮巡检时刻（UTC）
     * @return 异常/恢复信号列表；令牌缺失或依赖失败时返回空列表
     */
    @Override
    public List<HealthSignal> probe(Instant now) {
        Optional<String> token = serviceTokenProvider.token();
        if (token.isEmpty()) {
            log.warn("event=health_patrol_a_skip reason=service_token_missing");
            return List.of();
        }
        String traceId = UUID.randomUUID().toString();
        List<HealthSignal> signals = new ArrayList<>();
        try {
            List<JsonNode> notices = fetchAllItems(NOTICES_PATH, "", token.get(), traceId);
            signals.addAll(mapNotices(notices, now, traceId));
            List<JsonNode> tasks = fetchAllItems(COLLECTION_TASKS_PATH, "&latestOnly=true", token.get(), traceId);
            signals.addAll(mapCollectionTasks(tasks, now, traceId));
        } catch (IOException | InterruptedException | IllegalArgumentException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("event=health_patrol_a_degrade traceId={} error={}",
                    traceId, e.getClass().getSimpleName());
            return List.of();
        }
        log.info("event=health_patrol_a_done traceId={} signals={}", traceId, signals.size());
        return signals;
    }

    private List<JsonNode> fetchAllItems(String path, String extraQuery, String token, String traceId)
            throws IOException, InterruptedException {
        String baseUrl = properties.getEligibility().getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("resource base url missing");
        }
        String normalizedBase = baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        long budgetMs = Math.max(1, properties.getEligibility().getBudgetMs());
        List<JsonNode> items = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            String uriText = normalizedBase + path + "?page=" + page + "&pageSize=" + PAGE_SIZE + extraQuery;
            HttpRequest request = HttpRequest.newBuilder(URI.create(URI.create(uriText).toASCIIString()))
                    .timeout(Duration.ofMillis(budgetMs))
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/json")
                    .header("X-Trace-Id", traceId)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != HTTP_OK) {
                log.warn("event=health_patrol_a_http_status path={} status={} traceId={}",
                        path, response.statusCode(), traceId);
                return List.of();
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null || root.path("code").asInt(-1) != 0) {
                log.warn("event=health_patrol_a_envelope_invalid path={} traceId={}", path, traceId);
                return List.of();
            }
            JsonNode data = root.path("data");
            JsonNode pageItems = data.path("items");
            if (pageItems.isArray()) {
                pageItems.forEach(items::add);
            }
            long total = data.path("total").asLong(0);
            if (!pageItems.isArray() || pageItems.size() < PAGE_SIZE || (long) page * PAGE_SIZE >= total) {
                break;
            }
        }
        return items;
    }

    private List<HealthSignal> mapNotices(List<JsonNode> items, Instant now, String traceId) {
        List<HealthSignal> signals = new ArrayList<>();
        for (JsonNode item : items) {
            String roomId = text(item, "roomId");
            String date = text(item, "date");
            String periodPair = text(item, "periodPair");
            String healthStatus = text(item, "healthStatus");
            String scopeKey = "notice:" + valueOr(date, "unknown") + ":" + valueOr(roomId, "unknown")
                    + ":" + valueOr(periodPair, "unknown");
            String scopeJson = scopeJson(item, "status", "sourceStatus", "noticeId",
                    "noticeVersion", "reason");
            Instant checkedAt = parseInstant(text(item, "checkedAt"));
            Instant occurredAt = checkedAt == null ? now : checkedAt;
            Instant lastValidAt = parseInstant(text(item, "lastValidAt"));
            if (HEALTHY.equals(healthStatus)) {
                Instant recoveryAt = occurredAt;
                signals.add(new HealthSignal(SOURCE_A, RECOVERED, scopeKey, scopeJson, roomId,
                        "LOW", recoveryAt, lastValidAt == null ? recoveryAt : lastValidAt,
                        recoveryAt, traceId));
            } else if (healthStatus != null) {
                String severity = "NOTICE_EXPIRED".equals(healthStatus) ? "MEDIUM" : "HIGH";
                Instant eventTime = lastValidAt == null ? occurredAt : lastValidAt;
                signals.add(new HealthSignal(SOURCE_A, healthStatus, scopeKey, scopeJson, roomId,
                        severity, eventTime, lastValidAt, null, traceId));
            }
        }
        return signals;
    }

    private List<HealthSignal> mapCollectionTasks(List<JsonNode> items, Instant now, String traceId) {
        Map<String, JsonNode> latestByScope = new LinkedHashMap<>();
        for (JsonNode item : items) {
            String scopeKey = "collection:" + valueOr(text(item, "buildingId"), "unknown")
                    + ":" + valueOr(text(item, "periodPair"), "unknown");
            JsonNode existing = latestByScope.get(scopeKey);
            if (existing == null || isLater(item, existing)) {
                latestByScope.put(scopeKey, item);
            }
        }
        List<HealthSignal> signals = new ArrayList<>();
        for (Map.Entry<String, JsonNode> entry : latestByScope.entrySet()) {
            JsonNode item = entry.getValue();
            String scopeKey = entry.getKey();
            String healthStatus = text(item, "healthStatus");
            String scopeJson = scopeJson(item, "taskId", "targetDate", "stage", "status",
                    "fallbackStrategy", "errorCode", "errorReason", "lastSuccessAt", "updatedAt");
            Instant lastValidAt = parseInstant(text(item, "lastSuccessAt"));
            if (HEALTHY.equals(healthStatus)) {
                Instant recoveryAt = now;
                signals.add(new HealthSignal(SOURCE_A, RECOVERED, scopeKey, scopeJson, null,
                        "LOW", recoveryAt, lastValidAt == null ? recoveryAt : lastValidAt,
                        recoveryAt, traceId));
            } else if (COLLECTION_FAILED.equals(healthStatus)) {
                Instant updatedAt = parseInstant(text(item, "updatedAt"));
                Instant completedAt = parseInstant(text(item, "completedAt"));
                Instant occurredAt = completedAt != null ? completedAt
                        : (updatedAt != null ? updatedAt : now);
                signals.add(new HealthSignal(SOURCE_A, COLLECTION_FAILED, scopeKey, scopeJson,
                        null, "HIGH", occurredAt, lastValidAt, null, traceId));
            }
        }
        return signals;
    }

    private boolean isLater(JsonNode candidate, JsonNode existing) {
        Instant candidateAt = parseInstant(text(candidate, "updatedAt"));
        Instant existingAt = parseInstant(text(existing, "updatedAt"));
        if (candidateAt == null) {
            return false;
        }
        return existingAt == null || candidateAt.isAfter(existingAt);
    }

    private String scopeJson(JsonNode item, String... fields) {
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
                sb.append('"').append(escape(value.asText())).append('"');
            } else {
                sb.append(value.toString());
            }
        }
        sb.append('}');
        return sb.toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String text(JsonNode item, String field) {
        JsonNode node = item.path(field);
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText();
        return value == null || value.isBlank() ? null : value;
    }

    private static String valueOr(String value, String fallback) {
        return value == null ? fallback : URLEncoder.encode(value, StandardCharsets.UTF_8);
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
