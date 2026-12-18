package cn.edu.cumt.campus.search.infrastructure.upstream;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 上游只读 HTTP 调用公共封装：透传 X-Trace-Id 与服务身份令牌，统一解析统一响应体（code/message/data）。
 * 非 2xx、连接失败、超时或 code != 0 一律抛 UpstreamUnavailableException，由应用层决定降级或 50301。
 */
@Component
public class UpstreamHttpClient {

    private final SearchProperties properties;
    private final ObjectMapper objectMapper;
    private final ConcurrentMap<String, RestClient> clients = new ConcurrentHashMap<>();

    public UpstreamHttpClient(SearchProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public JsonNode get(String baseUrl, String path, String query, String traceId) {
        return get(baseUrl, path, query, traceId, false);
    }

    /**
     * 允许 404 作为“无数据”返回 null（用于 IF-B-02 无快照场景；404 业务码 40401 视为 Optional.empty）。
     */
    public JsonNode getAllowNotFound(String baseUrl, String path, String query, String traceId) {
        return get(baseUrl, path, query, traceId, true);
    }

    private JsonNode get(String baseUrl, String path, String query, String traceId, boolean allowNotFound) {
        RestClient client = clients.computeIfAbsent(baseUrl, this::createClient);

        String url = baseUrl + path + (query == null || query.isBlank() ? "" : "?" + query);
        RestClient.RequestHeadersSpec<?> request = client.get()
                .uri(java.net.URI.create(url));
        if (traceId != null && !traceId.isBlank()) {
            request.header("X-Trace-Id", traceId);
        }
        String token = properties.getUpstream().getServiceToken();
        if (token != null && !token.isBlank()) {
            request.header("Authorization", "Bearer " + token);
        }

        ResponseEntity<byte[]> response;
        try {
            response = request.retrieve().toEntity(byte[].class);
        } catch (RestClientResponseException ex) {
            if (allowNotFound && ex.getStatusCode().value() == 404) {
                return null;
            }
            throw new UpstreamUnavailableException(
                    "上游返回非 2xx: " + ex.getStatusCode().value() + " path=" + path, ex);
        } catch (RestClientException ex) {
            throw new UpstreamUnavailableException("上游调用失败: path=" + path + " " + ex.getMessage(), ex);
        }

        JsonNode root;
        try {
            byte[] body = response.getBody();
            root = objectMapper.readTree(body == null ? new byte[0] : body);
        } catch (Exception ex) {
            throw new UpstreamUnavailableException("上游响应解析失败: path=" + path, ex);
        }
        if (root == null || !root.isObject()) {
            throw new UpstreamUnavailableException("上游响应非统一响应体: path=" + path);
        }
        JsonNode code = root.get("code");
        if (code == null || code.asInt(-1) != 0) {
            throw new UpstreamUnavailableException("上游业务码非 0: path=" + path + " code=" + code);
        }
        return root.get("data");
    }

    private RestClient createClient(String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int connectTimeout = properties.getUpstream().getConnectTimeoutMs();
        int readTimeout = properties.getUpstream().getReadTimeoutMs();
        factory.setConnectTimeout(Duration.ofMillis(Math.max(1, connectTimeout)));
        factory.setReadTimeout(Duration.ofMillis(Math.max(1, readTimeout)));
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    static String decode(byte[] bytes) {
        return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
    }
}
