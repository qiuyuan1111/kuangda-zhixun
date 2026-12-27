package cn.edu.cumt.campus.governance.infrastructure.eligibility;

import cn.edu.cumt.campus.governance.domain.FeedbackContext;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.port.EligibilityOutcome;
import cn.edu.cumt.campus.governance.domain.port.EligibilityVerifier;
import cn.edu.cumt.campus.governance.domain.port.ServiceTokenProvider;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_NOTICE_VERSION_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_PERIOD_PAIR_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_REASON_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_RULE_VERSION_LENGTH;

/**
 * A 模块 IF-A-02 开放资格 HTTP 客户端，含超时预算、有限重试与降级。
 */
@Component
public class ResourceEligibilityClient implements EligibilityVerifier {

    private static final Logger log = LoggerFactory.getLogger(ResourceEligibilityClient.class);
    private static final String ELIGIBILITY_PATH = "/api/v1/resource/rooms/{roomId}/eligibility";
    private static final int MAX_ATTEMPTS = 2;
    private static final int HTTP_OK = 200;
    private static final int HTTP_BAD_REQUEST = 400;
    private static final int HTTP_NOT_FOUND = 404;
    private static final int HTTP_SERVICE_UNAVAILABLE = 503;
    private static final int RESPONSE_ENVELOPE_FIELD_COUNT = 4;
    private static final int RESPONSE_DATA_FIELD_COUNT = 10;
    private static final String CONTENT_TYPE_JSON = "application/json";
    private static final String ELIGIBILITY_AVAILABLE = "AVAILABLE";
    private static final String ELIGIBILITY_UNAVAILABLE = "UNAVAILABLE";
    private static final Set<String> UNAVAILABLE_REASONS = Set.of(
            "NO_NOTICE", "EXPIRED", "DISABLED", "CLOSED", "NOT_LISTED", "SOURCE_UNAVAILABLE");

    private final String baseUrl;
    private final long budgetMs;
    private final ServiceTokenProvider serviceTokenProvider;
    private final HttpClient httpClient;
    private final ObjectMapper strictMapper;

    /**
     * 创建 {@link ResourceEligibilityClient} 实例并注入所需依赖。
     *
     * @param properties 入参 {@code properties}
     * @param serviceTokenProvider 入参 {@code serviceTokenProvider}
     */
    public ResourceEligibilityClient(
            GovernanceProperties properties,
            ServiceTokenProvider serviceTokenProvider
    ) {
        this.baseUrl = properties.getEligibility().getBaseUrl();
        this.budgetMs = Math.max(1, properties.getEligibility().getBudgetMs());
        long connectTimeoutMs = Math.max(1, properties.getEligibility().getConnectTimeoutMs());
        this.serviceTokenProvider = serviceTokenProvider;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        this.strictMapper = strictMapper();
    }

    /**
     * 调用 A IF-A-02 核验开放资格，在总预算内有限重试并降级。
     *
     * @param context 入参 {@code context}
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     */
    @Override
    public EligibilityOutcome verify(FeedbackContext context, String traceId) {
        Optional<String> token = serviceTokenProvider.token();
        if (token.isEmpty()) {
            return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
        }
        URI uri;
        try {
            uri = UriComponentsBuilder.fromUriString(baseUrl)
                    .path(ELIGIBILITY_PATH)
                    .queryParam("date", context.date().toString())
                    .queryParam("slot", context.slot())
                    .buildAndExpand(context.roomId())
                    .encode()
                    .toUri();
        } catch (IllegalArgumentException e) {
            log.warn("event=eligibility_degrade reason=uri_build traceId={} error={}",
                    traceId, e.getClass().getSimpleName());
            return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
        }

        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            long remainingMs = remainingMillis(deadlineNanos);
            if (remainingMs <= 0) {
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            }
            HttpResponse<String> response;
            try {
                HttpRequest request = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofMillis(remainingMs))
                        .header("Authorization", GovernanceConstants.BEARER_PREFIX + token.get())
                        .header("Accept", "application/json")
                        .header("X-Trace-Id", traceId)
                        .GET()
                        .build();
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            } catch (IOException | IllegalArgumentException e) {
                if (attempt == 0 && remainingMillis(deadlineNanos) > 0) {
                    continue;
                }
                log.warn("event=eligibility_degrade reason=call_failed traceId={} error={}",
                        traceId, e.getClass().getSimpleName());
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            }
            if (response.statusCode() == HTTP_SERVICE_UNAVAILABLE && attempt == 0
                    && remainingMillis(deadlineNanos) > 0) {
                continue;
            }
            return interpret(context, traceId, response);
        }
        return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
    }

    private EligibilityOutcome interpret(FeedbackContext context, String traceId, HttpResponse<String> response) {
        int status = response.statusCode();
        if (status == HTTP_OK) {
            return parseSuccess(context, traceId, response);
        }
        if (status == HTTP_BAD_REQUEST) {
            return EligibilityOutcome.INVALID_REQUEST;
        }
        if (status == HTTP_NOT_FOUND) {
            return EligibilityOutcome.ROOM_NOT_FOUND;
        }
        return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
    }

    private EligibilityOutcome parseSuccess(
            FeedbackContext context,
            String traceId,
            HttpResponse<String> response
    ) {
        try {
            String contentType = response.headers().firstValue("Content-Type").orElse("");
            if (!contentType.toLowerCase(Locale.ROOT).startsWith(CONTENT_TYPE_JSON)) {
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            }
            String responseTraceId = response.headers().firstValue("X-Trace-Id").orElse(null);
            if (responseTraceId == null || !responseTraceId.equalsIgnoreCase(traceId)) {
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            }
            JsonNode root = strictMapper.readTree(response.body());
            if (root == null || !root.isObject() || root.size() != RESPONSE_ENVELOPE_FIELD_COUNT
                    || !root.has("code") || !root.has("message")
                    || !root.has("traceId") || !root.has("data")) {
                throw new InvalidResponse();
            }
            JsonNode code = root.get("code");
            if (!code.isIntegralNumber() || code.intValue() != 0
                    || !root.get("message").isTextual()
                    || !root.get("traceId").isTextual()
                    || !root.get("traceId").asText().equalsIgnoreCase(traceId)
                    || !root.get("data").isObject()) {
                throw new InvalidResponse();
            }
            JsonNode data = root.get("data");
            if (data.size() != RESPONSE_DATA_FIELD_COUNT
                    || !data.has("roomId") || !data.has("date") || !data.has("slot")
                    || !data.has("periodPair") || !data.has("eligibility") || !data.has("reason")
                    || !data.has("noticeVersion") || !data.has("ruleVersion")
                    || !data.has("validFrom") || !data.has("validTo")) {
                throw new InvalidResponse();
            }
            if (!textEquals(data, "roomId", context.roomId())
                    || !textEquals(data, "date", context.date().toString())
                    || !textEquals(data, "slot", context.slot())) {
                throw new InvalidResponse();
            }
            requireText(data, "periodPair", 1, MAX_PERIOD_PAIR_LENGTH);
            String eligibility = requireText(data, "eligibility", 1, MAX_PERIOD_PAIR_LENGTH);
            JsonNode reasonNode = data.get("reason");
            if (!reasonNode.isNull()
                    && (!reasonNode.isTextual() || reasonNode.asText().length() > MAX_REASON_LENGTH)) {
                throw new InvalidResponse();
            }
            optionalText(data, "noticeVersion", MAX_NOTICE_VERSION_LENGTH);
            requireText(data, "ruleVersion", 1, MAX_RULE_VERSION_LENGTH);
            optionalDateTime(data, "validFrom");
            optionalDateTime(data, "validTo");

            if (ELIGIBILITY_AVAILABLE.equals(eligibility)) {
                if (!reasonNode.isNull()) {
                    throw new InvalidResponse();
                }
                return EligibilityOutcome.AVAILABLE;
            }
            if (ELIGIBILITY_UNAVAILABLE.equals(eligibility)) {
                if (!reasonNode.isTextual() || !UNAVAILABLE_REASONS.contains(reasonNode.asText())) {
                    throw new InvalidResponse();
                }
                return EligibilityOutcome.ROOM_UNAVAILABLE;
            }
            return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
        } catch (JsonProcessingException | InvalidResponse e) {
            log.warn("event=eligibility_degrade reason=invalid_response traceId={} error={}",
                    traceId, e.getClass().getSimpleName());
            return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
        }
    }

    private static boolean textEquals(JsonNode parent, String field, String expected) {
        JsonNode node = parent.get(field);
        return node.isTextual() && node.asText().equals(expected);
    }

    private static String requireText(JsonNode parent, String field, int minLength, int maxLength) {
        JsonNode node = parent.get(field);
        if (!node.isTextual()) {
            throw new InvalidResponse();
        }
        String value = node.asText();
        if (value.length() < minLength || value.length() > maxLength) {
            throw new InvalidResponse();
        }
        return value;
    }

    private static void optionalText(JsonNode parent, String field, int maxLength) {
        JsonNode node = parent.get(field);
        if (node.isNull()) {
            return;
        }
        if (!node.isTextual() || node.asText().length() > maxLength) {
            throw new InvalidResponse();
        }
    }

    private static void optionalDateTime(JsonNode parent, String field) {
        JsonNode node = parent.get(field);
        if (node.isNull()) {
            return;
        }
        if (!node.isTextual()) {
            throw new InvalidResponse();
        }
        try {
            OffsetDateTime.parse(node.asText());
        } catch (DateTimeParseException e) {
            throw new InvalidResponse();
        }
    }

    private static long remainingMillis(long deadlineNanos) {
        return TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
    }

    private static ObjectMapper strictMapper() {
        ObjectMapper mapper = JsonMapper.builder()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .build();
        mapper.getFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        return mapper;
    }

    private static final class InvalidResponse extends RuntimeException {
    }
}
