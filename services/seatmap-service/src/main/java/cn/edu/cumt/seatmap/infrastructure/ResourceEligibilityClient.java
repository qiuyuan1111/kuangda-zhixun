package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.SeatMapQuery.EligibilityPort;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.dao.DataRetrievalFailureException;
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
import static com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS;

/** IF-A-02。仅使用 SERVICE_D 的服务身份，不转发学生凭证。 */
public final class ResourceEligibilityClient implements EligibilityPort {
    private static final String TRACE = "X-Trace-Id";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(FAIL_ON_TRAILING_TOKENS, USE_BIG_DECIMAL_FOR_FLOATS)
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
        try {
            return parse(get(traceId, "/api/v1/resource/rooms/{roomId}/eligibility?date={date}&slot={slot}",
                    requested.roomId(), requested.date(), slot));
        } catch (DataRetrievalFailureException | DateTimeParseException failure) {
            return Optional.empty();
        }
    }

    /** A 的三个只读操作共用服务凭证及严格的响应信封检查。仅明确的 40401 作为资源缺失。 */
    JsonNode get(UUID traceId, String path, Object... arguments) {
        final String token;
        try {
            token = serviceToken.get();
        } catch (RuntimeException unavailable) {
            throw new DataRetrievalFailureException("服务身份不可用");
        }
        try {
            if (token == null || token.isBlank()) {
                throw new DataRetrievalFailureException("服务身份不可用");
            }
            var response = client.get()
                    .uri(path, arguments)
                    .headers(headers -> headers.setBearerAuth(token))
                    .header(TRACE, traceId.toString()).accept(MediaType.APPLICATION_JSON)
                    .retrieve().onStatus(status -> status.value() == 404, (request, result) -> {})
                    .toEntity(byte[].class);

            var type = response.getHeaders().getContentType();
            if (response.getBody() == null
                    || type == null || !MediaType.APPLICATION_JSON.isCompatibleWith(type)) {
                throw new DataRetrievalFailureException("资源服务响应头无效");
            }
            int status = response.getStatusCode().value();
            var echoed = response.getHeaders().get(TRACE);
            JsonNode body = JSON.readTree(response.getBody());
            if (body == null || !body.isObject() || body.size() != 4 || !body.path("code").isIntegralNumber()
                    || !body.path("message").isTextual()
                    || !traceId.toString().equalsIgnoreCase(body.path("traceId").textValue())) {
                throw new DataRetrievalFailureException("资源服务响应信封无效");
            }
            if (status == 200) {
                if (echoed == null || echoed.size() != 1
                        || !traceId.toString().equalsIgnoreCase(echoed.getFirst())) {
                    throw new DataRetrievalFailureException("资源服务响应头无效");
                }
                if ("0".equals(body.path("code").asText()) && body.path("data").isObject()) {
                    return body.get("data");
                }
                throw new DataRetrievalFailureException("资源服务响应信封无效");
            }
            // 错误响应契约未声明 X-Trace-Id；缺省头时以错误体 code/traceId 为准，存在时必须一致。
            if (echoed != null && (echoed.size() != 1
                    || !traceId.toString().equalsIgnoreCase(echoed.getFirst()))) {
                throw new DataRetrievalFailureException("资源服务响应头无效");
            }
            if (status == 404 && "40401".equals(body.path("code").asText()) && body.path("data").isNull()) {
                return body.get("data");
            }
            throw new DataRetrievalFailureException("资源服务响应信封无效");
        } catch (RestClientException | IOException | IllegalArgumentException failure) {
            // 上游异常可能携带原始响应或查询串，不能向学生或审计日志传播。
            throw new DataRetrievalFailureException("资源查询失败");
        }
    }

    private static Optional<RoomEligibility> parse(JsonNode data) {
        if (data.size() != 10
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
