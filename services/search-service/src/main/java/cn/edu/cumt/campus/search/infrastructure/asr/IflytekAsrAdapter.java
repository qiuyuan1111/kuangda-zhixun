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
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * IF-C-03 讯飞开放平台语音听写（IAT v2 WebSocket）适配器（NFR-C-012）。
 * 需要配置 campus.search.asr：base-url=wss://iat-api.xfyun.cn/v2/iat、app-id、api-key、api-secret。
 * 仅支持 16 kHz 单声道 16-bit PCM WAV（讯飞 raw/L16 要求）；其余情况按无效音频处理。
 */
@Component
@ConditionalOnProperty(prefix = "campus.search.asr", name = "provider", havingValue = "iflytek")
public class IflytekAsrAdapter implements AsrPort {

    private static final Logger log = LoggerFactory.getLogger(IflytekAsrAdapter.class);
    private static final int FRAME_BYTES = 1280; // 16kHz * 16bit * mono * 40ms
    private static final long FRAME_INTERVAL_MS = 40L;
    private static final double DEFAULT_CONFIDENCE = 0.90; // 讯飞 IAT 结果无置信度字段，使用保守默认值

    private final SearchProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final WebSocketConnector connector;

    @Autowired
    public IflytekAsrAdapter(SearchProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, buildClient(properties), null);
    }

    IflytekAsrAdapter(SearchProperties properties, ObjectMapper objectMapper,
                      HttpClient httpClient, WebSocketConnector connector) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.connector = connector != null ? connector : (uri, listener) -> {
            int connectMs = Math.max(200, properties.getAsr().getConnectTimeoutMs());
            return httpClient.newWebSocketBuilder()
                    .connectTimeout(Duration.ofMillis(Math.max(connectMs, 1500)))
                    .buildAsync(uri, listener);
        };
    }

    private static HttpClient buildClient(SearchProperties properties) {
        int connectMs = Math.max(200, properties.getAsr().getConnectTimeoutMs());
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectMs))
                .build();
    }

    @FunctionalInterface
    interface WebSocketConnector {
        CompletableFuture<WebSocket> connect(URI uri, WebSocket.Listener listener) throws Exception;
    }

    @Override
    public AsrTranscript transcribe(AsrAudio audio, String traceId) {
        SearchProperties.Asr config = properties.getAsr();
        String baseUrl = config.getBaseUrl() == null ? "" : config.getBaseUrl().trim();
        String appId = config.getAppId() == null ? "" : config.getAppId().trim();
        String apiKey = config.getApiKey() == null ? "" : config.getApiKey().trim();
        String apiSecret = config.getApiSecret() == null ? "" : config.getApiSecret().trim();
        if (baseUrl.isEmpty()) {
            baseUrl = "wss://iat-api.xfyun.cn/v2/iat";
        }
        if (appId.isEmpty() || apiKey.isEmpty() || apiSecret.isEmpty()) {
            throw new AsrUnavailableException("讯飞 ASR 凭据未配置（app-id/api-key/api-secret）");
        }
        byte[] pcm = extractPcm16(audio.audio());
        String url = buildAuthUrl(baseUrl, apiKey, apiSecret, nowDate());

        long connectWaitMs = Math.max(Math.max(200, config.getConnectTimeoutMs()), 1500);
        IatListener listener = new IatListener(objectMapper);
        WebSocket webSocket;
        try {
            webSocket = connector.connect(URI.create(url), listener)
                    .get(connectWaitMs + 1000L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AsrUnavailableException("讯飞 ASR 连接被中断", ex);
        } catch (Exception ex) {
            throw new AsrUnavailableException("讯飞 ASR WebSocket 连接失败", ex);
        }

        long deadline = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(Math.max(Math.max(2000, config.getRequestTimeoutMs()),
                Math.min(20_000L, audio.durationMs() + 3000L)));
        try {
            sendFrames(webSocket, listener, appId, pcm, deadline);
            IatListener.Result result = listener.await(deadline);
            if (result.code() != 0) {
                log.warn("iflytek_asr_failed traceId={} code={}", traceId, result.code());
                throw new AsrUnavailableException("讯飞 ASR 返回错误码: " + result.code());
            }
            String text = result.text() == null ? "" : result.text().trim();
            if (text.isEmpty()) {
                throw new AsrEmptyTranscriptException("讯飞 ASR 未识别出文本");
            }
            return new AsrTranscript(text, DEFAULT_CONFIDENCE, audio.durationMs());
        } catch (AsrInvalidAudioException | AsrEmptyTranscriptException | AsrUnavailableException ex) {
            throw ex;
        } catch (TimeoutException ex) {
            throw new AsrUnavailableException("讯飞 ASR 转写超时", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AsrUnavailableException("讯飞 ASR 转写被中断", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            throw new AsrUnavailableException("讯飞 ASR 转写失败", cause);
        } finally {
            try {
                webSocket.abort();
            } catch (Exception ignored) {
                // best effort
            }
        }
    }

    private void sendFrames(WebSocket ws, IatListener listener, String appId, byte[] pcm, long deadline)
            throws TimeoutException, InterruptedException {
        List<String> frames = buildFrames(appId, pcm);
        for (int i = 0; i < frames.size(); i++) {
            if (listener.isDone()) {
                return;
            }
            sendWithDeadline(ws, frames.get(i), deadline, listener::isDone);
            if (i < frames.size() - 1) {
                sleepUntil(deadline, FRAME_INTERVAL_MS);
            }
        }
    }

    /**
     * 按剩余 deadline 等待 WebSocket 发送完成，避免对端停滞时 join() 无限阻塞请求线程。
     */
    static void sendWithDeadline(WebSocket ws, String payload, long deadlineNanos, BooleanSupplier listenerDone)
            throws TimeoutException, InterruptedException {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) {
            throw new TimeoutException("讯飞 ASR 发送超时");
        }
        try {
            ws.sendText(payload, true).get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw ex;
        } catch (ExecutionException ex) {
            if (listenerDone != null && listenerDone.getAsBoolean()) {
                return;
            }
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            throw new AsrUnavailableException("讯飞 ASR 音频发送失败", cause);
        } catch (RuntimeException ex) {
            if (listenerDone != null && listenerDone.getAsBoolean()) {
                return;
            }
            throw new AsrUnavailableException("讯飞 ASR 音频发送失败", ex);
        }
    }

    private static void sleepUntil(long deadlineNanos, long millis) throws InterruptedException, TimeoutException {
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remainingMs <= 0) {
            throw new TimeoutException("讯飞 ASR 发送超时");
        }
        Thread.sleep(Math.min(millis, remainingMs));
    }

    /**
     * 构造讯飞 IAT 请求帧：首帧带 common/business，单帧音频发送 data(status=0) + 空结束帧(status=2)。
     */
    List<String> buildFrames(String appId, byte[] pcm) {
        int total = pcm.length;
        int chunks = Math.max(1, (total + FRAME_BYTES - 1) / FRAME_BYTES);
        List<String> frames = new ArrayList<>(chunks + 1);
        for (int i = 0; i < chunks; i++) {
            int from = i * FRAME_BYTES;
            int to = Math.min(total, from + FRAME_BYTES);
            byte[] chunk = Arrays.copyOfRange(pcm, Math.min(from, total), to);
            int status;
            if (i == 0) {
                status = 0;
            } else if (i == chunks - 1) {
                status = 2;
            } else {
                status = 1;
            }
            ObjectNode frame = objectMapper.createObjectNode();
            if (i == 0) {
                frame.putObject("common").put("app_id", appId);
                ObjectNode business = frame.putObject("business");
                business.put("language", "zh_cn");
                business.put("domain", "iat");
                business.put("accent", "mandarin");
                business.put("vad_eos", 10000);
                business.put("ptt", 1);
            }
            ObjectNode data = frame.putObject("data");
            data.put("status", status);
            data.put("format", "audio/L16;rate=16000");
            data.put("encoding", "raw");
            data.put("audio", Base64.getEncoder().encodeToString(chunk));
            frames.add(writeFrame(frame));
        }
        if (chunks == 1) {
            ObjectNode end = objectMapper.createObjectNode();
            ObjectNode data = end.putObject("data");
            data.put("status", 2);
            data.put("format", "audio/L16;rate=16000");
            data.put("encoding", "raw");
            data.put("audio", "");
            frames.add(writeFrame(end));
        }
        return frames;
    }

    private String writeFrame(JsonNode frame) {
        try {
            return objectMapper.writeValueAsString(frame);
        } catch (Exception ex) {
            throw new AsrUnavailableException("讯飞 ASR 请求构造失败", ex);
        }
    }

    private static String nowDate() {
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC));
    }

    static String buildAuthUrl(String baseUrl, String apiKey, String apiSecret, String date) {
        URI base = URI.create(baseUrl);
        String host = base.getHost();
        String path = base.getRawPath() == null || base.getRawPath().isBlank() ? "/v2/iat" : base.getRawPath();
        String signatureOrigin = "host: " + host + "\ndate: " + date + "\nGET " + path + " HTTP/1.1";
        String signature = hmacSha256(signatureOrigin, apiSecret);
        String authorizationOrigin = "api_key=\"" + apiKey + "\", algorithm=\"hmac-sha256\", "
                + "headers=\"host date request-line\", signature=\"" + signature + "\"";
        String authorization = base64(authorizationOrigin.getBytes(StandardCharsets.UTF_8));
        String scheme = base.getScheme() == null ? "wss" : base.getScheme();
        int port = base.getPort();
        String authority = port > 0 ? host + ":" + port : host;
        return scheme + "://" + authority + path
                + "?authorization=" + enc(authorization)
                + "&date=" + enc(date)
                + "&host=" + enc(host);
    }

    static String hmacSha256(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return base64(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new AsrUnavailableException("讯飞 ASR 签名失败", ex);
        }
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static byte[] extractPcm16(byte[] wav) {
        if (wav == null || wav.length < 44
                || !"RIFF".equals(new String(wav, 0, 4, StandardCharsets.US_ASCII))
                || !"WAVE".equals(new String(wav, 8, 4, StandardCharsets.US_ASCII))) {
            throw new AsrInvalidAudioException("音频不是有效 WAV");
        }
        int offset = 12;
        boolean fmtFound = false;
        while (offset + 8 <= wav.length) {
            String id = new String(wav, offset, 4, StandardCharsets.US_ASCII);
            long size = readLe32(wav, offset + 4);
            long body = offset + 8L;
            if (size < 0 || body + size > wav.length) {
                throw new AsrInvalidAudioException("音频 WAV 块不完整");
            }
            if ("fmt ".equals(id)) {
                if (size < 16) {
                    throw new AsrInvalidAudioException("音频格式信息不完整");
                }
                int formatTag = readLe16(wav, (int) body);
                int channels = readLe16(wav, (int) body + 2);
                int sampleRate = (int) readLe32(wav, (int) body + 4);
                int bits = readLe16(wav, (int) body + 14);
                if (formatTag != 1 || channels != 1 || sampleRate != 16000 || bits != 16) {
                    throw new AsrInvalidAudioException("讯飞 ASR 仅支持 16kHz 单声道 16-bit PCM WAV");
                }
                fmtFound = true;
            } else if ("data".equals(id)) {
                if (!fmtFound) {
                    throw new AsrInvalidAudioException("音频缺少格式块");
                }
                return Arrays.copyOfRange(wav, (int) body, (int) (body + size));
            }
            offset = (int) (body + size + (size & 1L));
        }
        throw new AsrInvalidAudioException("音频缺少 fmt 或 data 块");
    }

    private static int readLe16(byte[] b, int offset) {
        return (b[offset] & 0xFF) | ((b[offset + 1] & 0xFF) << 8);
    }

    private static long readLe32(byte[] b, int offset) {
        return (b[offset] & 0xFFL)
                | ((b[offset + 1] & 0xFFL) << 8)
                | ((b[offset + 2] & 0xFFL) << 16)
                | ((b[offset + 3] & 0xFFL) << 24);
    }

    private static final class IatListener implements WebSocket.Listener {
        private final ObjectMapper objectMapper;
        private final StringBuilder frameBuffer = new StringBuilder();
        private final StringBuilder text = new StringBuilder();
        private final CompletableFuture<Result> future = new CompletableFuture<>();
        private final AtomicBoolean done = new AtomicBoolean(false);
        private volatile int code = 0;
        private volatile boolean completed = false;

        IatListener(ObjectMapper objectMapper) {
            this.objectMapper = objectMapper;
        }

        boolean isDone() {
            return done.get();
        }

        Result await(long deadlineNanos) throws InterruptedException, ExecutionException, TimeoutException {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 0) {
                throw new TimeoutException("讯飞 ASR 等待结果超时");
            }
            return future.get(remainingMs, TimeUnit.MILLISECONDS);
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            frameBuffer.append(data);
            if (last) {
                handleFrame(frameBuffer.toString());
                frameBuffer.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        private void handleFrame(String json) {
            try {
                JsonNode root = objectMapper.readTree(json);
                int currentCode = root.path("code").asInt(-1);
                if (currentCode != 0) {
                    code = currentCode;
                    finish(new Result(currentCode, text.toString()));
                    return;
                }
                JsonNode data = root.path("data");
                JsonNode ws = data.path("result").path("ws");
                if (ws.isArray()) {
                    for (JsonNode item : ws) {
                        JsonNode cw = item.path("cw");
                        if (cw.isArray() && !cw.isEmpty()) {
                            JsonNode w = cw.get(0).path("w");
                            if (w.isTextual()) {
                                text.append(w.asText());
                            }
                        }
                    }
                }
                if (data.path("status").asInt(-1) == 2) {
                    completed = true;
                    finish(new Result(0, text.toString()));
                }
            } catch (Exception ex) {
                finish(new Result(-1, text.toString()));
            }
        }

        private void finish(Result result) {
            if (done.compareAndSet(false, true)) {
                future.complete(result);
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            // 必须收到 data.status==2 的最终帧才算完成；提前关闭即使已有部分文本也按未完成失败。
            finish(new Result(completed ? 0 : -1, text.toString()));
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            finish(new Result(-1, text.toString()));
        }

        record Result(int code, String text) {
        }
    }
}