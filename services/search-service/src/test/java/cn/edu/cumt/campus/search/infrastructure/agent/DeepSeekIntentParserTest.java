package cn.edu.cumt.campus.search.infrastructure.agent;

import cn.edu.cumt.campus.search.domain.exception.IntentParserUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.agent.AgentParseContext;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DeepSeek 意图解析适配器（NFR-C-012）：OpenAI 兼容请求、JSON 槽位解析与失败回退到 50301 来源。
 */
class DeepSeekIntentParserTest {

    private static final ZoneOffset BEIJING = ZoneOffset.ofHours(8);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AgentParseContext context = new AgentParseContext(
            LocalDate.of(2026, 12, 17),
            OffsetDateTime.of(2026, 12, 17, 8, 0, 0, 0, BEIJING),
            List.of(new BuildingBrief("J1", "教1楼", "TEACHING")));
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private SearchProperties propertiesFor(int status, String responseBody) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        SearchProperties properties = new SearchProperties();
        properties.getAgent().setProvider("deepseek");
        properties.getAgent().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        properties.getAgent().setApiKey("test-deepseek-key");
        properties.getAgent().setModel("deepseek-chat");
        return properties;
    }

    private static String completion(String content) throws IOException {
        return new ObjectMapper().writeValueAsString(java.util.Map.of(
                "choices", List.of(java.util.Map.of(
                        "message", java.util.Map.of("role", "assistant", "content", content)))));
    }

    @Test
    void parseSendsOpenAiCompatibleRequestAndMapsValidJsonSlots() throws IOException {
        AtomicReference<String> auth = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        SearchProperties properties = propertiesFor(200, completion(
                "{\"date\":\"2026-12-18\",\"slot\":\"S3\",\"building\":\"J1\",\"minFree\":5,"
                        + "\"startPlace\":\"教1楼\",\"arriveAt\":\"2026-12-18T14:00:00+08:00\","
                        + "\"sameBuildingOnly\":true,\"walkLimit\":10,\"tide\":true,"
                        + "\"ambiguousSlots\":[],\"invalidSlots\":[]}"));
        // 重设处理器以捕获请求内容
        server.removeContext("/chat/completions");
        server.createContext("/chat/completions", exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = completion("{\"date\":\"2026-12-18\",\"slot\":\"S3\",\"building\":\"J1\",\"minFree\":5,"
                    + "\"startPlace\":\"教1楼\",\"arriveAt\":\"2026-12-18T14:00:00+08:00\","
                    + "\"sameBuildingOnly\":true,\"walkLimit\":10,\"tide\":true,"
                    + "\"ambiguousSlots\":[],\"invalidSlots\":[]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        DeepSeekIntentParser parser = new DeepSeekIntentParser(properties, objectMapper);
        ParsedIntent parsed = parser.parse("明天下午2点去教1楼，至少5个空座，步行10分钟内", context);

        assertEquals("Bearer test-deepseek-key", auth.get());
        JsonNode request = objectMapper.readTree(body.get());
        assertEquals("deepseek-chat", request.path("model").asText());
        assertEquals("json_object", request.path("response_format").path("type").asText());
        assertTrue(request.path("messages").get(1).path("content").asText().contains("教1楼"));

        assertEquals(LocalDate.of(2026, 12, 18), parsed.date());
        assertEquals("S3", parsed.slot());
        assertEquals("J1", parsed.building());
        assertEquals(5, parsed.minFree());
        assertEquals("J1", parsed.startPlace());
        assertEquals(14, parsed.arriveAt().getHour());
        assertEquals(Boolean.TRUE, parsed.sameBuildingOnly());
        assertEquals(10, parsed.walkLimit());
        assertTrue(parsed.tide());
        assertTrue(parsed.ambiguousSlots().isEmpty());
        assertTrue(parsed.invalidSlots().isEmpty());
    }

    @Test
    void ambiguousAndInvalidSlotsAreSanitizedAndUnknownBuildingIsRejected() throws IOException {
        SearchProperties properties = propertiesFor(200, completion(
                "{\"date\":\"2026-12-18\",\"slot\":\"S99\",\"building\":\"不存在楼\",\"minFree\":\"很多\","
                        + "\"ambiguousSlots\":[\"DATE\",\"SLOT\"],\"invalidSlots\":[]}"));

        DeepSeekIntentParser parser = new DeepSeekIntentParser(properties, objectMapper);
        ParsedIntent parsed = parser.parse("某天去一个空一点的地方", context);

        assertNull(parsed.date());
        assertNull(parsed.slot());
        assertNull(parsed.building());
        assertNull(parsed.minFree());
        assertTrue(parsed.ambiguousSlots().contains(cn.edu.cumt.campus.search.domain.model.agent.SlotName.DATE));
    }

    @Test
    void missingCredentialsAndUpstreamErrorsMapToUnavailable() throws IOException {
        DeepSeekIntentParser noConfig = new DeepSeekIntentParser(new SearchProperties(), objectMapper);
        assertThrows(IntentParserUnavailableException.class, () -> noConfig.parse("明天去教1楼", context));

        SearchProperties properties = propertiesFor(500, "{\"error\":\"boom\"}");
        DeepSeekIntentParser failing = new DeepSeekIntentParser(properties, objectMapper);
        assertThrows(IntentParserUnavailableException.class, () -> failing.parse("明天去教1楼", context));
    }
}