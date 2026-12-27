package cn.edu.cumt.campus.governance.infrastructure.eligibility;

import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.port.SeatLayoutLookup;
import cn.edu.cumt.campus.governance.domain.port.ServiceTokenProvider;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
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

    private static final Logger log = LoggerFactory.getLogger(ResourceLayoutLookup.class);
    private static final long REQUEST_TIMEOUT_SECONDS = 2L;
    private static final String LAYOUT_PATH = "/api/v1/resource/rooms/";
    private static final String LAYOUT_QUERY = "/layout?version=";

    private final String baseUrl;
    private final ServiceTokenProvider serviceTokenProvider;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    /**
     * 创建 {@link ResourceLayoutLookup} 实例并注入所需依赖。
     *
     * @param properties 入参 {@code properties}
     * @param serviceTokenProvider 入参 {@code serviceTokenProvider}
     * @param objectMapper 入参 {@code objectMapper}
     */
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

    /**
     * 调用 A IF-A-03 获取座位行列标签，失败时降级为空映射。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     */
    @Override
    public Map<String, String> seatLabels(String roomId, long layoutVersion, String traceId) {
        Optional<String> token = serviceTokenProvider.token();
        if (token.isEmpty() || baseUrl == null || baseUrl.isBlank()) {
            return Map.of();
        }
        try {
            URI uri = URI.create(baseUrl + LAYOUT_PATH + roomId + LAYOUT_QUERY + layoutVersion);
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                    .header("Authorization", GovernanceConstants.BEARER_PREFIX + token.get())
                    .header("Accept", "application/json")
                    .header("X-Trace-Id", traceId)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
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
            log.warn("event=layout_lookup_degrade error=interrupted roomId={} layoutVersion={} traceId={}",
                    roomId, layoutVersion, traceId);
            return Map.of();
        } catch (IOException | IllegalArgumentException e) {
            log.warn("event=layout_lookup_degrade roomId={} layoutVersion={} traceId={} error={}",
                    roomId, layoutVersion, traceId, e.getClass().getSimpleName());
            return Map.of();
        }
    }
}
