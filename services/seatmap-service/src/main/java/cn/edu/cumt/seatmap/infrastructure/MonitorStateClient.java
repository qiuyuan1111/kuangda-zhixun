package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.ProjectionSyncService.LatestStateSource;
import cn.edu.cumt.seatmap.domain.SeatSnapshot;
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
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS;

/** IF-B-02。仅使用 SERVICE_D 的服务身份；响应不完整或不可信时保守失败。 */
public final class MonitorStateClient implements LatestStateSource {
    private static final String TRACE = "X-Trace-Id";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final Set<String> ENVELOPE = Set.of("code", "message", "traceId", "data");
    private static final Set<String> FRAME = Set.of("roomId", "layoutVersion", "cameraId", "sessionId",
            "captureTime", "publishTime", "source", "modelVersion", "seats");

    private final RestClient client;
    private final Supplier<String> serviceToken;

    public MonitorStateClient(URI monitorBase, Duration budget, Supplier<String> serviceToken) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(budget);
        this.client = RestClient.builder().baseUrl(monitorBase).requestFactory(factory).build();
        this.serviceToken = serviceToken;
    }

    @Override
    public SeatSnapshot fetch(String roomId, UUID traceId) {
        final String token;
        try {
            token = serviceToken.get();
        } catch (RuntimeException unavailable) {
            throw new DataRetrievalFailureException("B 服务身份不可用");
        }
        if (token == null || token.isBlank()) {
            throw new DataRetrievalFailureException("B 服务身份不可用");
        }
        try {
            var response = client.get()
                    .uri("/api/v1/monitor/rooms/{roomId}/states/latest", roomId)
                    .headers(headers -> headers.setBearerAuth(token))
                    .header(TRACE, traceId.toString()).accept(MediaType.APPLICATION_JSON)
                    .retrieve().onStatus(status -> status.value() == 404, (request, result) -> {})
                    .toEntity(byte[].class);
            var type = response.getHeaders().getContentType();
            var echoed = response.getHeaders().get(TRACE);
            if (response.getBody() == null || type == null || !MediaType.APPLICATION_JSON.isCompatibleWith(type)
                    || echoed == null || echoed.size() != 1
                    || !traceId.toString().equalsIgnoreCase(echoed.getFirst())) {
                throw new DataRetrievalFailureException("B 响应头无效");
            }
            JsonNode body = JSON.readTree(response.getBody());
            if (body == null || !body.isObject() || !ENVELOPE.equals(fieldNames(body))
                    || !body.path("code").isIntegralNumber() || !body.path("message").isTextual()
                    || !traceId.toString().equalsIgnoreCase(body.path("traceId").textValue())) {
                throw new DataRetrievalFailureException("B 响应信封无效");
            }
            JsonNode data = body.get("data");
            if (response.getStatusCode().value() == 404) {
                if (body.path("code").intValue() != 40401 || !data.isNull()) {
                    throw new DataRetrievalFailureException("B 响应信封无效");
                }
                return null;
            }
            if (response.getStatusCode().value() != 200 || body.path("code").intValue() != 0
                    || !data.isObject() || !FRAME.equals(fieldNames(data))) {
                throw new DataRetrievalFailureException("B 最新状态无效");
            }
            return parse(data, roomId);
        } catch (RestClientException | IOException | DateTimeParseException | IllegalArgumentException failure) {
            throw new DataRetrievalFailureException("B 最新状态查询失败");
        }
    }

    private static SeatSnapshot parse(JsonNode data, String roomId) {
        if (!roomId.equals(data.path("roomId").textValue())) {
            throw new IllegalArgumentException();
        }
        long layoutVersion = data.path("layoutVersion").longValue();
        if (!data.path("layoutVersion").isIntegralNumber() || !data.path("layoutVersion").canConvertToLong()
                || layoutVersion < 1 || layoutVersion > 0xffff_ffffL) {
            throw new IllegalArgumentException();
        }
        String cameraId = text(data.path("cameraId"), 64);
        String sessionId = text(data.path("sessionId"), 64);
        var captureTime = OffsetDateTime.parse(text(data.path("captureTime"), 64)).toInstant();
        var publishTime = OffsetDateTime.parse(text(data.path("publishTime"), 64)).toInstant();
        var source = switch (text(data.path("source"), 16)) {
            case "SIMULATED" -> cn.edu.cumt.seatmap.domain.ProjectionEvent.Source.SIMULATED;
            case "REPLAY" -> cn.edu.cumt.seatmap.domain.ProjectionEvent.Source.REPLAY;
            case "LIVE" -> cn.edu.cumt.seatmap.domain.ProjectionEvent.Source.LIVE;
            default -> throw new IllegalArgumentException();
        };
        String modelVersion = text(data.path("modelVersion"), 64);
        JsonNode seats = data.get("seats");
        if (seats == null || !seats.isArray() || seats.isEmpty()) {
            throw new IllegalArgumentException();
        }
        var updates = new ArrayList<cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate>(seats.size());
        for (JsonNode seat : seats) {
            if (!seat.isObject() || !Set.of("posId", "state", "valid").equals(fieldNames(seat))
                    || !seat.path("valid").isBoolean()) {
                throw new IllegalArgumentException();
            }
            var state = switch (text(seat.path("state"), 32)) {
                case "AVAILABLE" -> cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState.AVAILABLE;
                case "OCCUPIED" -> cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState.OCCUPIED;
                case "UNKNOWN" -> cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState.UNKNOWN;
                case "RESERVED_BY_ITEM" -> cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState.RESERVED_BY_ITEM;
                default -> throw new IllegalArgumentException();
            };
            updates.add(new cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate(
                    text(seat.path("posId"), 64), state, seat.path("valid").booleanValue()));
        }
        return new SeatSnapshot(roomId, layoutVersion, cameraId, sessionId, captureTime, publishTime,
                source, modelVersion, updates);
    }

    private static String text(JsonNode node, int max) {
        if (node == null || !node.isTextual() || node.textValue().isBlank()
                || node.textValue().codePointCount(0, node.textValue().length()) > max) {
            throw new IllegalArgumentException();
        }
        return node.textValue();
    }

    private static Set<String> fieldNames(JsonNode object) {
        var names = new java.util.HashSet<String>();
        object.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
