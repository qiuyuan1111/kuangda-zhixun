package cn.edu.cumt.campus.governance.infrastructure.eligibility;

import cn.edu.cumt.campus.governance.domain.port.SeatLayoutLookup;
import cn.edu.cumt.campus.governance.domain.port.ServiceTokenProvider;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 通过 A 模块 IF-A-03 解析座位标签（行/列），仅向 EXTERNAL 接口返回 seatLabel，不泄露内部 posId。
 * A 服务不可用时降级为空映射，由调用方使用不可逆摘要标签兜底。
 */
@Component
public class ResourceLayoutLookup implements SeatLayoutLookup {

    private final String baseUrl;
    private final ServiceTokenProvider serviceTokenProvider;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public ResourceLayoutLookup(GovernanceProperties properties, ServiceTokenProvider serviceTokenProvider,
                                ObjectMapper objectMapper) {
        this.baseUrl = properties.getEligibility().getBaseUrl();
        this.serviceTokenProvider = serviceTokenProvider;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(1, properties.getEligibility().getConnectTimeoutMs())))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        this.objectMapper = objectMapper;
    }

    @Override
    public Map<String, String> seatLabels(String roomId, long layoutVersion, String traceId) {
        Optional<String> token = serviceTokenProvider.token();
        if (token.isEmpty() || baseUrl == null || baseUrl.isBlank()) {
            return Map.of();
        }
        try {
            URI uri = URI.create(baseUrl + "/api/v1/resource/rooms/" + roomId + "/layout?version=" + layoutVersion);
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(2))
                    .header("Authorization", "Bearer " + token.get())
                    .header("Accept", "application/json")
                    .header("X-Trace-Id", traceId)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return Map.of();
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode data = root.path("data");
            JsonNode seats = data.path("seats");
            Map<String, String> labels = new LinkedHashMap<>();
            if (seats.isArray()) {
                for (JsonNode seat : seats) {
                    String posId = seat.path("posId").asText(null);
                    if (posId == null || posId.isBlank()) {
                        continue;
                    }
                    String row = seat.path("row").isNumber() ? seat.path("row").asText() : null;
                    String col = seat.path("col").isNumber() ? seat.path("col").asText() : null;
                    if (row != null && col != null) {
                        labels.put(posId, row + "-" + col);
                    }
                }
            }
            return labels;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Map.of();
        } catch (Exception e) {
            return Map.of();
        }
    }
}
