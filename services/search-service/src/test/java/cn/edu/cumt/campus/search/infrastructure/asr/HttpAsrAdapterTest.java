package cn.edu.cumt.campus.search.infrastructure.asr;

import cn.edu.cumt.campus.search.domain.exception.AsrEmptyTranscriptException;
import cn.edu.cumt.campus.search.domain.exception.AsrInvalidAudioException;
import cn.edu.cumt.campus.search.domain.exception.AsrUnavailableException;
import cn.edu.cumt.campus.search.domain.model.AsrAudio;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 可替换 HTTP ASR 适配器（NFR-C-012）：multipart 上传 audio、透传 traceId/令牌、统一响应解析与失败映射。
 */
class HttpAsrAdapterTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private SearchProperties propsFor(HttpExchangeHandler handler, int responseStatus, String responseBody) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/asr/transcribe", exchange -> {
            handler.handle(exchange);
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        SearchProperties properties = new SearchProperties();
        properties.getAsr().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.getAsr().setApiKey("test-secret");
        return properties;
    }

    private static AsrAudio audio() {
        return new AsrAudio(new byte[]{1, 2, 3, 4}, "audio/wav", "voice.wav", 3200);
    }

    @Test
    void transcribeSendsMultipartAndParsesUnifiedResponse() throws IOException {
        AtomicReference<String> auth = new AtomicReference<>();
        AtomicReference<String> trace = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        SearchProperties properties = propsFor(exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            trace.set(exchange.getRequestHeaders().getFirst("X-Trace-Id"));
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
        }, 200, "{\"code\":0,\"message\":\"ok\",\"traceId\":\"t\",\"data\":{\"text\":\"明天上午在教一找个空教室\",\"confidence\":0.93,\"durationMs\":3200}}");

        HttpAsrAdapter adapter = new HttpAsrAdapter(properties, new ObjectMapper());
        AsrTranscript transcript = adapter.transcribe(audio(), "trace-asr-1");

        assertEquals("明天上午在教一找个空教室", transcript.text());
        assertEquals(0.93, transcript.confidence());
        assertEquals(3200, transcript.durationMs());
        assertEquals("Bearer test-secret", auth.get());
        assertEquals("trace-asr-1", trace.get());
        assertTrue(contentType.get().startsWith("multipart/form-data"));
        assertTrue(body.get().contains("name=\"audio\""));
        assertTrue(body.get().contains("filename=\"voice.wav\""));
    }

    @Test
    void upstream500OrTimeoutMapsToUnavailable50301Source() throws IOException {
        SearchProperties properties = propsFor(exchange -> {
        }, 500, "{\"code\":50001,\"message\":\"err\"}");
        HttpAsrAdapter adapter = new HttpAsrAdapter(properties, new ObjectMapper());
        assertThrows(AsrUnavailableException.class, () -> adapter.transcribe(audio(), "t-1"));

        SearchProperties emptyUrl = new SearchProperties();
        HttpAsrAdapter noConfig = new HttpAsrAdapter(emptyUrl, new ObjectMapper());
        assertThrows(AsrUnavailableException.class, () -> noConfig.transcribe(audio(), "t-1"));
    }

    @Test
    void upstreamInvalidAudioOrEmptyTextMapsToContractErrors() throws IOException {
        SearchProperties invalid = propsFor(exchange -> {
        }, 400, "{\"code\":40001,\"message\":\"bad audio\"}");
        HttpAsrAdapter invalidAdapter = new HttpAsrAdapter(invalid, new ObjectMapper());
        assertThrows(AsrInvalidAudioException.class, () -> invalidAdapter.transcribe(audio(), "t-1"));
        server.stop(0);

        SearchProperties empty = propsFor(exchange -> {
        }, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{\"text\":\"  \",\"confidence\":0.9}}");
        HttpAsrAdapter emptyAdapter = new HttpAsrAdapter(empty, new ObjectMapper());
        assertThrows(AsrEmptyTranscriptException.class, () -> emptyAdapter.transcribe(audio(), "t-1"));
    }

    @FunctionalInterface
    private interface HttpExchangeHandler {
        void handle(HttpExchange exchange) throws IOException;
    }
}