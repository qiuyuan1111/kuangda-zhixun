package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.SeatMapQuery.EligibilityPort;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS;

/** IF-A-02。仅使用 SERVICE_D 的服务身份，不转发学生凭证。 */
public final class ResourceEligibilityClient implements EligibilityPort {
    private static final String TRACE = "X-Trace-Id";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(FAIL_ON_TRAILING_TOKENS)
            .build();

    private final RestClient client;
    private final Supplier<String> serviceToken;

    public ResourceEligibilityClient(URI resourceBase, Duration budget, Supplier<String> serviceToken) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(budget);
        this.client = RestClient.builder().baseUrl(resourceBase).requestFactory(factory).build();
        this.serviceToken = serviceToken;
    }

    @Override
    public Optional<RoomEligibility> lookup(RoomSlot requested, UUID traceId) {
        String slot = requested.slot();
        if (slot.codePointCount(0, slot.length()) > 16) {
            return Optional.empty(); // IF-A-02 无法确认超出其时段长度的请求
        }
        final String token;
        try {
            token = serviceToken.get();
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
        try {
            if (token == null || token.isBlank()) {
                return Optional.empty();
            }
            var response = client.get()
                    .uri("/api/v1/resource/rooms/{roomId}/eligibility?date={date}&slot={slot}",
                            requested.roomId(), requested.date(), slot)
                    .headers(headers -> headers.setBearerAuth(token))
                    .header(TRACE, traceId.toString()).accept(MediaType.APPLICATION_JSON)
                    .retrieve().toEntity(byte[].class);

            var type = response.getHeaders().getContentType();
            var echoed = response.getHeaders().get(TRACE);
            if (response.getStatusCode().value() != 200 || response.getBody() == null
                    || type == null || !MediaType.APPLICATION_JSON.isCompatibleWith(type)
                    || echoed == null || echoed.size() != 1 || !traceId.toString().equalsIgnoreCase(echoed.getFirst())) {
                return Optional.empty();
            }
            return parse(JSON.readTree(response.getBody()), traceId);
        } catch (RestClientException | IOException | DateTimeParseException | IllegalArgumentException failure) {
            // 上游异常可能携带原始响应或查询串，不能向学生或审计日志传播。
            return Optional.empty();
        }
    }

    private static Optional<RoomEligibility> parse(JsonNode body, UUID traceId) {
        JsonNode data = body.path("data");
        if (body.size() != 4 || !body.path("code").isIntegralNumber() || !"0".equals(body.path("code").asText())
                || !body.path("message").isTextual()
                || !traceId.toString().equalsIgnoreCase(body.path("traceId").textValue())
                || !data.isObject() || data.size() != 10
                || !(data.path("reason").isNull() || data.path("reason").isTextual())) {
            return Optional.empty();
        }
        // textValue 不会把 JSON 数字、数组等静默转换成合法标识或日期。
        String date = data.path("date").textValue();
        String start = data.path("validFrom").textValue();
        String end = data.path("validTo").textValue();
        if (date == null || start == null || end == null) {
            return Optional.empty();
        }
        return Optional.of(new RoomEligibility(data.path("roomId").textValue(), LocalDate.parse(date),
                data.path("slot").textValue(), data.path("periodPair").textValue(),
                data.path("eligibility").textValue(), data.path("reason").textValue(),
                data.path("noticeVersion").textValue(), data.path("ruleVersion").textValue(),
                OffsetDateTime.parse(start), OffsetDateTime.parse(end)));
    }
}
