package cn.edu.cumt.campus.search.infrastructure.upstream;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 模块 B 只读 HTTP 适配（IF-B-02）。
 */
@Component
public class MonitorHttpAdapter implements MonitorQueryPort {

    private final UpstreamHttpClient http;
    private final SearchProperties properties;

    public MonitorHttpAdapter(UpstreamHttpClient http, SearchProperties properties) {
        this.http = http;
        this.properties = properties;
    }

    @Override
    public Optional<MonitorFrame> getLatestState(String roomId, String traceId) {
        String base = properties.getUpstream().getMonitorBaseUrl();
        String path = "/api/v1/monitor/rooms/" + java.net.URLEncoder.encode(roomId, java.nio.charset.StandardCharsets.UTF_8)
                + "/states/latest";
        JsonNode data = http.getAllowNotFound(base, path, null, traceId);
        if (data == null) {
            return Optional.empty();
        }
        if (!data.isObject()) {
            throw new UpstreamUnavailableException("IF-B-02 响应缺少 data");
        }
        String responseRoomId = text(data, "roomId");
        if (roomId == null || !roomId.equals(responseRoomId)) {
            throw new UpstreamUnavailableException(
                    "IF-B-02 响应 roomId 与请求不一致: expected=" + roomId + " actual=" + responseRoomId);
        }
        List<SeatState> seats = new ArrayList<>();
        JsonNode seatNodes = data.get("seats");
        if (seatNodes != null && seatNodes.isArray()) {
            for (JsonNode node : seatNodes) {
                seats.add(new SeatState(
                        text(node, "posId"),
                        text(node, "state"),
                        node.path("valid").asBoolean(false)
                ));
            }
        }
        return Optional.of(new MonitorFrame(
                text(data, "roomId"),
                data.hasNonNull("layoutVersion") ? data.get("layoutVersion").asInt() : null,
                parseInstant(text(data, "captureTime")),
                seats
        ));
    }

    private static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException ex) {
            try {
                return Instant.parse(raw);
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
