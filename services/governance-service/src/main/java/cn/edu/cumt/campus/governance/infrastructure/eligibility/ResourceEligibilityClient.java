package cn.edu.cumt.campus.governance.infrastructure.eligibility;

import cn.edu.cumt.campus.governance.domain.FeedbackContext;
import cn.edu.cumt.campus.governance.domain.port.EligibilityOutcome;
import cn.edu.cumt.campus.governance.domain.port.EligibilityVerifier;
import cn.edu.cumt.campus.governance.domain.port.ServiceTokenProvider;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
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

@Component
public class ResourceEligibilityClient implements EligibilityVerifier {

    private static final String ELIGIBILITY_PATH = "/api/v1/resource/rooms/{roomId}/eligibility";
    private static final Set<String> UNAVAILABLE_REASONS = Set.of(
            "NO_NOTICE", "EXPIRED", "DISABLED", "CLOSED", "NOT_LISTED", "SOURCE_UNAVAILABLE");

    private final String baseUrl;
    private final long budgetMs;
    private final ServiceTokenProvider serviceTokenProvider;
    private final HttpClient httpClient;
    private final ObjectMapper strictMapper;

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
        } catch (RuntimeException e) {
            return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
        }

        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        for (int attempt = 0; attempt < 2; attempt++) {
            long remainingMs = remainingMillis(deadlineNanos);
            if (remainingMs <= 0) {
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            }
            HttpResponse<String> response;
            try {
                HttpRequest request = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofMillis(remainingMs))
                        .header("Authorization", "Bearer " + token.get())
                        .header("Accept", "application/json")
                        .header("X-Trace-Id", traceId)
                        .GET()
                        .build();
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            } catch (IOException | RuntimeException e) {
                if (attempt == 0 && remainingMillis(deadlineNanos) > 0) {
                    continue;
                }
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            }
            if (response.statusCode() == 503 && attempt == 0 && remainingMillis(deadlineNanos) > 0) {
                continue;
            }
            return interpret(context, traceId, response);
        }
        return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
    }

    private EligibilityOutcome interpret(FeedbackContext context, String traceId, HttpResponse<String> response) {
        int status = response.statusCode();
        if (status == 200) {
            return parseSuccess(context, traceId, response);
        }
        if (status == 400) {
            return EligibilityOutcome.INVALID_REQUEST;
        }
        if (status == 404) {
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
            if (!contentType.toLowerCase(Locale.ROOT).startsWith("application/json")) {
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            }
            String responseTraceId = response.headers().firstValue("X-Trace-Id").orElse(null);
            if (responseTraceId == null || !responseTraceId.equalsIgnoreCase(traceId)) {
                return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
            }
            JsonNode root = strictMapper.readTree(response.body());
            if (root == null || !root.isObject() || root.size() != 4
                    || !root.has("code") || !root.has("message") || !root.has("traceId") || !root.has("data")) {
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
            if (data.size() != 10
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
            requireText(data, "periodPair", 1, 16);
            String eligibility = requireText(data, "eligibility", 1, 16);
            JsonNode reasonNode = data.get("reason");
            if (!reasonNode.isNull() && (!reasonNode.isTextual() || reasonNode.asText().length() > 64)) {
                throw new InvalidResponse();
            }
            optionalText(data, "noticeVersion", 36);
            requireText(data, "ruleVersion", 1, 24);
            optionalDateTime(data, "validFrom");
            optionalDateTime(data, "validTo");

            if ("AVAILABLE".equals(eligibility)) {
                if (!reasonNode.isNull()) {
                    throw new InvalidResponse();
                }
                return EligibilityOutcome.AVAILABLE;
            }
            if ("UNAVAILABLE".equals(eligibility)) {
                if (!reasonNode.isTextual() || !UNAVAILABLE_REASONS.contains(reasonNode.asText())) {
                    throw new InvalidResponse();
                }
                return EligibilityOutcome.ROOM_UNAVAILABLE;
            }
            return EligibilityOutcome.DEPENDENCY_UNAVAILABLE;
        } catch (IOException | RuntimeException e) {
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
