package cn.edu.cumt.campus.search.infrastructure.asr;

import cn.edu.cumt.campus.search.domain.exception.AsrInvalidAudioException;
import cn.edu.cumt.campus.search.domain.exception.AsrUnavailableException;
import cn.edu.cumt.campus.search.domain.model.AsrAudio;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 讯飞语音听写适配器（NFR-C-012）：凭据缺失回退 50301 来源、WAV 格式边界、连接失败映射，
 * 以及鉴权 URL/帧序列/成功与提前关闭/发送超时的本地 WebSocket 桩验证。
 */
class IflytekAsrAdapterTest {

    private static byte[] wav(int formatTag, int channels, int sampleRate, int bits, byte[] pcm) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] dataSize = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(pcm.length).array();
        byte[] riffSize = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(36 + pcm.length).array();
        out.writeBytes("RIFF".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(riffSize);
        out.writeBytes("WAVE".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes("fmt ".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(16).array());
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) formatTag).array());
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) channels).array());
        out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(sampleRate).array());
        out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(sampleRate * channels * bits / 8).array());
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) (channels * bits / 8)).array());
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) bits).array());
        out.writeBytes("data".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(dataSize);
        out.writeBytes(pcm);
        return out.toByteArray();
    }

    private static SearchProperties iflytekProps() {
        SearchProperties properties = new SearchProperties();
        SearchProperties.Asr asr = properties.getAsr();
        asr.setProvider("iflytek");
        asr.setBaseUrl("ws://127.0.0.1:1/v2/iat");
        asr.setAppId("test-app-id");
        asr.setApiKey("test-api-key");
        asr.setApiSecret("test-api-secret");
        asr.setConnectTimeoutMs(200);
        asr.setRequestTimeoutMs(500);
        return properties;
    }

    private static AsrAudio audio(byte[] bytes) {
        return new AsrAudio(bytes, "audio/wav", "voice.wav", 320);
    }

    private static Map<String, String> parseQuery(String url) {
        String rawQuery = URI.create(url).getRawQuery();
        assertNotNull(rawQuery);
        Map<String, String> values = new HashMap<>();
        for (String pair : rawQuery.split("&")) {
            int idx = pair.indexOf('=');
            values.put(URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8));
        }
        return values;
    }

    @Test
    void defaultConnectTimeoutLeavesRoomForPublicWebSocketHandshake() {
        SearchProperties.Asr asr = new SearchProperties().getAsr();
        assertTrue(asr.getConnectTimeoutMs() >= 3000,
                "公网讯飞 WebSocket 建连默认超时应至少为 3000ms");
    }

    @Test
    void missingCredentialsMapToUnavailable() {
        SearchProperties properties = new SearchProperties();
        properties.getAsr().setProvider("iflytek");
        IflytekAsrAdapter adapter = new IflytekAsrAdapter(properties, new ObjectMapper());
        assertThrows(AsrUnavailableException.class,
                () -> adapter.transcribe(audio(wav(1, 1, 16000, 16, new byte[320])), "t-1"));
    }

    @Test
    void nonWavOrUnsupportedFormatMapToInvalidAudio() {
        IflytekAsrAdapter adapter = new IflytekAsrAdapter(iflytekProps(), new ObjectMapper());
        assertThrows(AsrInvalidAudioException.class,
                () -> adapter.transcribe(audio(new byte[]{1, 2, 3}), "t-1"));
        assertThrows(AsrInvalidAudioException.class,
                () -> adapter.transcribe(audio(wav(1, 2, 16000, 16, new byte[640])), "t-1"));
        assertThrows(AsrInvalidAudioException.class,
                () -> adapter.transcribe(audio(wav(1, 1, 8000, 16, new byte[320])), "t-1"));
        assertThrows(AsrInvalidAudioException.class,
                () -> adapter.transcribe(audio(wav(1, 1, 16000, 24, new byte[960])), "t-1"));
    }

    @Test
    void validWavButUnreachableEndpointMapsToUnavailable() {
        IflytekAsrAdapter adapter = new IflytekAsrAdapter(iflytekProps(), new ObjectMapper());
        assertThrows(AsrUnavailableException.class,
                () -> adapter.transcribe(audio(wav(1, 1, 16000, 16, new byte[320])), "t-1"));
    }

    @Test
    void authUrlUsesIflytekHmacSignatureAndEncodedQuery() throws Exception {
        String date = "Thu, 25 Dec 2026 02:00:00 GMT";
        String url = IflytekAsrAdapter.buildAuthUrl(
                "wss://iat-api.xfyun.cn/v2/iat", "test-key", "test-secret", date);
        URI uri = URI.create(url);
        assertEquals("wss", uri.getScheme());
        assertEquals("iat-api.xfyun.cn", uri.getHost());
        assertEquals("/v2/iat", uri.getPath());

        Map<String, String> query = parseQuery(url);
        assertEquals("iat-api.xfyun.cn", query.get("host"));
        assertEquals(date, query.get("date"));
        String authorization = new String(Base64.getDecoder().decode(query.get("authorization")),
                StandardCharsets.UTF_8);

        String signatureOrigin = "host: iat-api.xfyun.cn\ndate: " + date + "\nGET /v2/iat HTTP/1.1";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expectedSignature = Base64.getEncoder().encodeToString(
                mac.doFinal(signatureOrigin.getBytes(StandardCharsets.UTF_8)));
        assertEquals("api_key=\"test-key\", algorithm=\"hmac-sha256\", "
                + "headers=\"host date request-line\", signature=\"" + expectedSignature + "\"", authorization);
    }

    @Test
    void multiFrameBuildPreservesStatusSequenceAndAudioPayload() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        IflytekAsrAdapter adapter = new IflytekAsrAdapter(iflytekProps(), mapper);
        byte[] pcm = new byte[3000]; // 1280 + 1280 + 440 -> status 0, 1, 2
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = (byte) (i % 127);
        }

        List<String> frames = adapter.buildFrames("test-app-id", pcm);
        assertEquals(3, frames.size());
        int[] expectedStatus = {0, 1, 2};
        int decodedTotal = 0;
        for (int i = 0; i < frames.size(); i++) {
            JsonNode frame = mapper.readTree(frames.get(i));
            assertEquals(expectedStatus[i], frame.path("data").path("status").asInt(-1));
            assertEquals("audio/L16;rate=16000", frame.path("data").path("format").asText());
            assertEquals("raw", frame.path("data").path("encoding").asText());
            byte[] chunk = Base64.getDecoder().decode(frame.path("data").path("audio").asText());
            decodedTotal += chunk.length;
            if (i == 0) {
                assertEquals("test-app-id", frame.path("common").path("app_id").asText());
                assertEquals("zh_cn", frame.path("business").path("language").asText());
                assertEquals("iat", frame.path("business").path("domain").asText());
                assertEquals("mandarin", frame.path("business").path("accent").asText());
            } else {
                assertFalse(frame.has("common"));
                assertFalse(frame.has("business"));
            }
        }
        assertEquals(pcm.length, decodedTotal);
    }

    @Test
    void singleFrameBuildSendsInitialAudioThenEmptyEndFrame() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        IflytekAsrAdapter adapter = new IflytekAsrAdapter(iflytekProps(), mapper);
        byte[] pcm = new byte[320];

        List<String> frames = adapter.buildFrames("test-app-id", pcm);
        assertEquals(2, frames.size());
        JsonNode first = mapper.readTree(frames.get(0));
        JsonNode end = mapper.readTree(frames.get(1));
        assertEquals(0, first.path("data").path("status").asInt(-1));
        assertTrue(first.has("common"));
        assertEquals(320, Base64.getDecoder().decode(first.path("data").path("audio").asText()).length);
        assertEquals(2, end.path("data").path("status").asInt(-1));
        assertEquals("", end.path("data").path("audio").asText());
        assertFalse(end.has("common"));
    }

    @Test
    void successfulTranscriptionSendsFramesAndReturnsFinalText() throws Exception {
        SearchProperties properties = iflytekProps();
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<FakeWebSocket> socketRef = new AtomicReference<>();
        IflytekAsrAdapter adapter = adapterWith(properties, mapper, StubMode.NORMAL, socketRef);

        AsrTranscript transcript = adapter.transcribe(audio(wav(1, 1, 16000, 16, new byte[3000])), "t-ok");

        assertEquals("你好", transcript.text());
        assertEquals(0.90, transcript.confidence(), 0.0001);
        assertEquals(320, transcript.durationMs());
        assertEquals(3, socketRef.get().sent.size());
        int[] expectedStatus = {0, 1, 2};
        for (int i = 0; i < expectedStatus.length; i++) {
            JsonNode frame = mapper.readTree(socketRef.get().sent.get(i));
            assertEquals(expectedStatus[i], frame.path("data").path("status").asInt(-1));
        }
    }

    @Test
    void bufferedRecordingIsSentWithoutRealtimePacing() {
        SearchProperties properties = iflytekProps();
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<FakeWebSocket> socketRef = new AtomicReference<>();
        IflytekAsrAdapter adapter = adapterWith(properties, mapper, StubMode.NORMAL, socketRef);
        byte[] pcm = new byte[64_000]; // 2 秒 16kHz/16bit/单声道录音 = 50 帧

        long startNanos = System.nanoTime();
        AsrTranscript transcript = adapter.transcribe(audio(wav(1, 1, 16000, 16, pcm)), "t-buffered");
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

        assertEquals("你好", transcript.text());
        assertEquals(50, socketRef.get().sent.size());
        assertTrue(elapsedMs < 1_000, "已录好的音频不应按 40ms/帧实时重放，实际耗时 " + elapsedMs + "ms");
    }

    @Test
    void singleFrameTranscriptionSucceedsAfterFinalStatusFrame() throws Exception {
        SearchProperties properties = iflytekProps();
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<FakeWebSocket> socketRef = new AtomicReference<>();
        IflytekAsrAdapter adapter = adapterWith(properties, mapper, StubMode.NORMAL, socketRef);

        AsrTranscript transcript = adapter.transcribe(audio(wav(1, 1, 16000, 16, new byte[320])), "t-single");

        assertEquals("你好", transcript.text());
        assertEquals(2, socketRef.get().sent.size());
    }

    @Test
    void earlyCloseWithPartialTextMapsToUnavailable() throws Exception {
        SearchProperties properties = iflytekProps();
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<FakeWebSocket> socketRef = new AtomicReference<>();
        IflytekAsrAdapter adapter = adapterWith(properties, mapper, StubMode.EARLY_CLOSE, socketRef);

        AsrUnavailableException error = assertThrows(AsrUnavailableException.class,
                () -> adapter.transcribe(audio(wav(1, 1, 16000, 16, new byte[320])), "t-close"));
        assertTrue(error.getMessage().contains("-1"), "提前关闭必须按未完成失败，而不是返回部分文本");
    }

    @Test
    void serverErrorCodeMapsToUnavailable() throws Exception {
        SearchProperties properties = iflytekProps();
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<FakeWebSocket> socketRef = new AtomicReference<>();
        IflytekAsrAdapter adapter = adapterWith(properties, mapper, StubMode.ERROR_CODE, socketRef);

        AsrUnavailableException error = assertThrows(AsrUnavailableException.class,
                () -> adapter.transcribe(audio(wav(1, 1, 16000, 16, new byte[320])), "t-code"));
        assertTrue(error.getMessage().contains("10163"));
    }

    @Test
    void stalledSendIsBoundedByRequestTimeoutAndMapsToUnavailable() throws Exception {
        SearchProperties properties = iflytekProps();
        properties.getAsr().setRequestTimeoutMs(500);
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<FakeWebSocket> socketRef = new AtomicReference<>();
        IflytekAsrAdapter adapter = adapterWith(properties, mapper, StubMode.STALL, socketRef);

        AsrUnavailableException error = assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                assertThrows(AsrUnavailableException.class,
                        () -> adapter.transcribe(audio(wav(1, 1, 16000, 16, new byte[320])), "t-stall")));
        assertTrue(error.getMessage().contains("超时"));
        assertTrue(socketRef.get().aborted, "失败后应关闭/中止 WebSocket");
    }

    private static IflytekAsrAdapter adapterWith(SearchProperties properties, ObjectMapper mapper,
                                                 StubMode mode, AtomicReference<FakeWebSocket> socketRef) {
        return new IflytekAsrAdapter(properties, mapper, null, (uri, listener) -> {
            FakeWebSocket socket = new FakeWebSocket(mode, mapper, listener);
            socketRef.set(socket);
            listener.onOpen(socket);
            return CompletableFuture.completedFuture(socket);
        });
    }

    private enum StubMode {
        NORMAL, EARLY_CLOSE, ERROR_CODE, STALL
    }

    private static final class FakeWebSocket implements WebSocket {
        private final StubMode mode;
        private final ObjectMapper mapper;
        private final WebSocket.Listener listener;
        final List<String> sent = new ArrayList<>();
        volatile boolean aborted;

        FakeWebSocket(StubMode mode, ObjectMapper mapper, WebSocket.Listener listener) {
            this.mode = mode;
            this.mapper = mapper;
            this.listener = listener;
        }

        private void deliver(String json) {
            listener.onText(this, json, true);
        }

        private String frame(String text, int status) {
            ObjectNode root = mapper.createObjectNode();
            root.put("code", 0);
            ObjectNode data = root.putObject("data");
            data.put("status", status);
            ArrayNode ws = data.putObject("result").putArray("ws");
            ws.addObject().putArray("cw").addObject().put("w", text);
            try {
                return mapper.writeValueAsString(root);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }

        private String errorFrame(int code) {
            ObjectNode root = mapper.createObjectNode();
            root.put("code", code);
            root.put("message", "stub error");
            try {
                return mapper.writeValueAsString(root);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }

        @Override
        public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            String payload = data.toString();
            sent.add(payload);
            if (mode == StubMode.STALL) {
                return new CompletableFuture<>();
            }
            try {
                JsonNode frame = mapper.readTree(payload);
                int status = frame.path("data").path("status").asInt(-1);
                if (mode == StubMode.ERROR_CODE && sent.size() == 1) {
                    deliver(errorFrame(10163));
                } else if (status == 0) {
                    deliver(frame("你", 1));
                    if (mode == StubMode.EARLY_CLOSE) {
                        listener.onClose(this, 1000, "early close");
                    }
                } else if (status == 2 && mode == StubMode.NORMAL) {
                    deliver(frame("好", 2));
                }
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public void request(long n) {
        }

        @Override
        public String getSubprotocol() {
            return null;
        }

        @Override
        public boolean isOutputClosed() {
            return false;
        }

        @Override
        public boolean isInputClosed() {
            return false;
        }

        @Override
        public void abort() {
            aborted = true;
        }
    }
}