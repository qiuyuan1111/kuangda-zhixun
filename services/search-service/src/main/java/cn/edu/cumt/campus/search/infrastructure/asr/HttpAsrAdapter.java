package cn.edu.cumt.campus.search.infrastructure.asr;

import cn.edu.cumt.campus.search.domain.exception.AsrEmptyTranscriptException;
import cn.edu.cumt.campus.search.domain.exception.AsrInvalidAudioException;
import cn.edu.cumt.campus.search.domain.exception.AsrUnavailableException;
import cn.edu.cumt.campus.search.domain.model.AsrAudio;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;
import cn.edu.cumt.campus.search.domain.port.AsrPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;

/**
 * IF-C-03 可替换 ASR 适配器的 HTTP 实现（NFR-C-012）：
 * 以 multipart/form-data 的 audio 分片调用外部 ASR 统一响应服务（code/message/traceId/data{text,confidence}），
 * 超时/连接失败/非 2xx/响应非法统一抛 AsrUnavailableException（→50301），不泄露上游原始错误。
 */
@Component
@ConditionalOnProperty(prefix = "campus.search.asr", name = "provider", havingValue = "http", matchIfMissing = true)
public class HttpAsrAdapter implements AsrPort {

    private final SearchProperties properties;
    private final ObjectMapper objectMapper;
    private volatile RestClient cachedClient;
    private volatile int clientConnectTimeoutMs = -1;
    private volatile int clientReadTimeoutMs = -1;

    public HttpAsrAdapter(SearchProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public AsrTranscript transcribe(AsrAudio audio, String traceId) {
        SearchProperties.Asr config = properties.getAsr();
        String baseUrl = config.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new AsrUnavailableException("ASR 服务地址未配置");
        }
        String url = trimTrailingSlash(baseUrl) + normalizePath(config.getTranscribePath());

        ByteArrayResource resource = new ByteArrayResource(audio.audio()) {
            @Override
            public String getFilename() {
                String name = audio.fileName();
                return (name == null || name.isBlank()) ? "audio.wav" : name;
            }
        };
        HttpHeaders partHeaders = new HttpHeaders();
        partHeaders.setContentType(resolveAudioMediaType(audio.contentType()));
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("audio", new HttpEntity<>(resource, partHeaders));

        RestClient client = client(config);
        RestClient.RequestBodySpec spec = client.post()
                .uri(url)
                .contentType(MediaType.MULTIPART_FORM_DATA);
        if (config.getApiKey() != null && !config.getApiKey().isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + config.getApiKey());
        }
        if (traceId != null && !traceId.isBlank()) {
            spec.header("X-Trace-Id", traceId);
        }

        ResponseEntity<byte[]> response;
        try {
            response = spec.body(body).retrieve().toEntity(byte[].class);
        } catch (RestClientResponseException ex) {
            if (isClientInvalidAudio(ex)) {
                throw new AsrInvalidAudioException("上游判定音频不可解码", ex);
            }
            throw new AsrUnavailableException("ASR 上游返回非 2xx: " + ex.getStatusCode().value(), ex);
        } catch (RestClientException ex) {
            throw new AsrUnavailableException("ASR 调用超时或连接失败", ex);
        }
        return parseResponse(response.getBody(), audio.durationMs());
    }

    private RestClient client(SearchProperties.Asr config) {
        int connect = Math.max(1, config.getConnectTimeoutMs());
        int read = Math.max(1, config.getRequestTimeoutMs());
        RestClient current = cachedClient;
        if (current != null && clientConnectTimeoutMs == connect && clientReadTimeoutMs == read) {
            return current;
        }
        synchronized (this) {
            if (cachedClient == null || clientConnectTimeoutMs != connect || clientReadTimeoutMs != read) {
                SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
                factory.setConnectTimeout(Duration.ofMillis(connect));
                factory.setReadTimeout(Duration.ofMillis(read));
                cachedClient = RestClient.builder().requestFactory(factory).build();
                clientConnectTimeoutMs = connect;
                clientReadTimeoutMs = read;
            }
            return cachedClient;
        }
    }

    private AsrTranscript parseResponse(byte[] responseBody, int durationMs) {
        JsonNode root;
        try {
            root = objectMapper.readTree(responseBody == null ? new byte[0] : responseBody);
        } catch (Exception ex) {
            throw new AsrUnavailableException("ASR 响应解析失败", ex);
        }
        if (root == null || !root.isObject()) {
            throw new AsrUnavailableException("ASR 响应非统一响应体");
        }
        JsonNode code = root.get("code");
        if (code == null || !code.isIntegralNumber()) {
            throw new AsrUnavailableException("ASR 响应缺少业务码");
        }
        if (code.asInt() == 40001) {
            throw new AsrInvalidAudioException("ASR 上游判定音频无效");
        }
        if (code.asInt() != 0) {
            throw new AsrUnavailableException("ASR 上游业务码非 0: " + code.asInt());
        }
        JsonNode data = root.get("data");
        if (data == null || !data.isObject()) {
            throw new AsrUnavailableException("ASR 响应缺少 data");
        }
        JsonNode textNode = data.get("text");
        if (textNode == null || !textNode.isTextual()) {
            throw new AsrUnavailableException("ASR 响应缺少 text");
        }
        if (textNode.asText().isBlank()) {
            throw new AsrEmptyTranscriptException("ASR 未识别出文本");
        }
        JsonNode confidenceNode = data.get("confidence");
        if (confidenceNode == null || !confidenceNode.isNumber()) {
            throw new AsrUnavailableException("ASR 响应缺少 confidence");
        }
        double confidence = confidenceNode.asDouble();
        if (Double.isNaN(confidence) || Double.isInfinite(confidence) || confidence < 0 || confidence > 1) {
            throw new AsrUnavailableException("ASR 响应 confidence 越界");
        }
        return new AsrTranscript(textNode.asText(), confidence, durationMs);
    }

    private boolean isClientInvalidAudio(RestClientResponseException ex) {
        if (ex.getStatusCode().value() != 400) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(ex.getResponseBodyAsString());
            JsonNode code = root == null ? null : root.get("code");
            return code != null && code.isIntegralNumber() && code.asInt() == 40001;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static MediaType resolveAudioMediaType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return MediaType.parseMediaType("audio/wav");
        }
        try {
            return MediaType.parseMediaType(contentType);
        } catch (Exception ex) {
            return MediaType.parseMediaType("audio/wav");
        }
    }

    private static String trimTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "/v1/asr/transcribe";
        }
        return path.startsWith("/") ? path : "/" + path;
    }
}