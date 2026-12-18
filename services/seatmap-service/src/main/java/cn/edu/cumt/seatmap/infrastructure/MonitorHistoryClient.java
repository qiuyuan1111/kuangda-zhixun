package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.SeatMapReplay.HistorySource;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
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
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS;

/** IF-B-03 精确时刻查帧；仅使用 SERVICE_D 身份，不返回邻近帧。 */
public final class MonitorHistoryClient implements HistorySource {
    private static final String TRACE = "X-Trace-Id";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final Set<String> ENVELOPE = Set.of("code", "message", "traceId", "data");
    private static final Set<String> PAGE = Set.of("items", "page", "pageSize", "total");
    private static final Set<String> FRAME = Set.of("roomId", "layoutVersion", "cameraId", "sessionId",
            "captureTime", "publishTime", "source", "modelVersion", "seats");

    private final RestClient client;
    private final Supplier<String> serviceToken;

    public MonitorHistoryClient(URI monitorBase, Duration budget, Supplier<String> serviceToken) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(budget);
        this.client = RestClient.builder().baseUrl(monitorBase).requestFactory(factory).build();
        this.serviceToken = serviceToken;
    }

    @Override
    public Optional<SeatSnapshot> fetch(String roomId, OffsetDateTime at, UUID traceId) {
        final String token;
        try {
            token = serviceToken.get();
        } catch (RuntimeException unavailable) {
            throw new DataRetrievalFailureException("B 服务身份不可用");
        }
        if (token == null || token.isBlank()) {
            throw new DataRetrievalFailureException("B 服务身份不可用");
        }
        final byte[] bodyBytes;
        final int status;
        try {
            var response = client.get()
                    .uri("/api/v1/monitor/rooms/{roomId}/states/history?at={at}&page=1&pageSize=1",
                            roomId, formatAt(at))
                    .headers(headers -> headers.setBearerAuth(token))
                    .header(TRACE, traceId.toString()).accept(MediaType.APPLICATION_JSON)
                    .retrieve().onStatus(s -> s.value() == 404, (request, result) -> {})
                    .toEntity(byte[].class);
            status = response.getStatusCode().value();
            bodyBytes = response.getBody();
            var type = response.getHeaders().getContentType();
            var echoed = response.getHeaders().get(TRACE);
            if (bodyBytes == null || type == null || !MediaType.APPLICATION_JSON.isCompatibleWith(type)) {
                throw new DataRetrievalFailureException("B 响应头无效");
            }
            if (status == 200) {
                if (echoed == null || echoed.size() != 1
                        || !traceId.toString().equalsIgnoreCase(echoed.getFirst())) {
                    throw new DataRetrievalFailureException("B 响应头无效");
                }
            } else if (echoed != null && (echoed.size() != 1
                    || !traceId.toString().equalsIgnoreCase(echoed.getFirst()))) {
                throw new DataRetrievalFailureException("B 响应头无效");
            }
        } catch (RestClientException unavailable) {
            throw new DataRetrievalFailureException("B 历史帧查询失败");
        }
        try {
            JsonNode body = JSON.readTree(bodyBytes);
            if (body == null || !body.isObject() || !ENVELOPE.equals(fieldNames(body))
                    || !body.path("code").isIntegralNumber() || !body.path("message").isTextual()
                    || !traceId.toString().equalsIgnoreCase(body.path("traceId").textValue())) {
                throw new DataRetrievalFailureException("B 响应信封无效");
            }
            JsonNode data = body.get("data");
            if (status == 404) {
                if (body.path("code").intValue() != 40401 || !data.isNull()) {
                    throw new DataRetrievalFailureException("B 响应信封无效");
                }
                return Optional.empty();
            }
            if (status != 200 || body.path("code").intValue() != 0 || !data.isObject()
                    || !PAGE.equals(fieldNames(data))) {
                throw new DataRetrievalFailureException("B 历史帧响应无效");
            }
            JsonNode items = data.get("items");
            if (!data.path("page").isIntegralNumber() || !data.path("pageSize").isIntegralNumber()
                    || !data.path("total").isIntegralNumber() || items == null || !items.isArray()
                    || items.size() > 100) {
                throw new DataRetrievalFailureException("B 历史帧响应无效");
            }
            if (items.isEmpty()) {
                return Optional.empty();
            }
            JsonNode item = items.get(0);
            if (!item.isObject() || !FRAME.equals(fieldNames(item))) {
                throw new DataRetrievalFailureException("B 历史帧无效");
            }
            SeatSnapshot snapshot = parseFrame(item, roomId);
            if (!snapshot.captureTime().equals(at.toInstant().truncatedTo(ChronoUnit.MILLIS))) {
                throw new DataRetrievalFailureException("B 历史帧时刻不匹配");
            }
            return Optional.of(snapshot);
        } catch (IOException | DateTimeParseException | IllegalArgumentException invalid) {
            throw new DataRetrievalFailureException("B 历史帧无效");
        }
    }

    private static String formatAt(OffsetDateTime at) {
        String formatted = at.format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss"));
        if (at.getNano() != 0) {
            String fraction = String.format("%09d", at.getNano()).replaceAll("0+$", "");
            formatted += "." + fraction;
        }
        return formatted + at.getOffset().getId();
    }

    private static SeatSnapshot parseFrame(JsonNode data, String roomId) {
        if (!roomId.equals(data.path("roomId").textValue())) {
            throw new IllegalArgumentException();
        }
        JsonNode versionNode = data.path("layoutVersion");
        if (!versionNode.isIntegralNumber() || !versionNode.canConvertToLong()) {
            throw new IllegalArgumentException();
        }
        long layoutVersion = versionNode.longValue();
        if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL) {
            throw new IllegalArgumentException();
        }
        String cameraId = text(data.path("cameraId"), 64);
        String sessionId = text(data.path("sessionId"), 64);
        var capture = OffsetDateTime.parse(text(data.path("captureTime"), 64)).toInstant();
        var publish = OffsetDateTime.parse(text(data.path("publishTime"), 64)).toInstant();
        var source = switch (text(data.path("source"), 16)) {
            case "SIMULATED" -> Source.SIMULATED;
            case "REPLAY" -> Source.REPLAY;
            case "LIVE" -> Source.LIVE;
            default -> throw new IllegalArgumentException();
        };
        String modelVersion = text(data.path("modelVersion"), 64);
        JsonNode seats = data.get("seats");
        if (seats == null || !seats.isArray() || seats.isEmpty()) {
            throw new IllegalArgumentException();
        }
        var updates = new ArrayList<SeatUpdate>(seats.size());
        for (JsonNode seat : seats) {
            if (!seat.isObject() || !Set.of("posId", "state", "valid").equals(fieldNames(seat))
                    || !seat.path("valid").isBoolean()) {
                throw new IllegalArgumentException();
            }
            var state = switch (text(seat.path("state"), 32)) {
                case "AVAILABLE" -> SeatState.AVAILABLE;
                case "OCCUPIED" -> SeatState.OCCUPIED;
                case "UNKNOWN" -> SeatState.UNKNOWN;
                case "RESERVED_BY_ITEM" -> SeatState.RESERVED_BY_ITEM;
                default -> throw new IllegalArgumentException();
            };
            updates.add(new SeatUpdate(text(seat.path("posId"), 64), state, seat.path("valid").booleanValue()));
        }
        return new SeatSnapshot(roomId, layoutVersion, cameraId, sessionId, capture, publish, source,
                modelVersion, updates);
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
