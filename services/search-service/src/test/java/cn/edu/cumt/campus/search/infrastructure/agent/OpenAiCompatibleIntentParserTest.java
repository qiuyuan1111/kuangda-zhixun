package cn.edu.cumt.campus.search.infrastructure.agent;

import cn.edu.cumt.campus.search.domain.exception.IntentParserUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.agent.AgentIntent;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenAI 兼容意图解析适配器（NFR-C-012）：OpenAI 兼容请求、JSON 槽位解析与失败回退到 50301 来源。
 */
class OpenAiCompatibleIntentParserTest {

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

        OpenAiCompatibleIntentParser parser = new OpenAiCompatibleIntentParser(properties, objectMapper);
        ParsedIntent parsed = parser.parse("明天下午2点去教1楼，至少5个空座，步行10分钟内", context);

        assertEquals("Bearer test-deepseek-key", auth.get());
        JsonNode request = objectMapper.readTree(body.get());
        assertEquals("deepseek-chat", request.path("model").asText());
        assertEquals("json_object", request.path("response_format").path("type").asText());
        assertFalse(request.has("reasoning_effort"), "未配置思考强度时不应发送该字段");
        assertTrue(request.path("messages").get(1).path("content").asText().contains("教1楼"));
        assertTrue(request.path("messages").get(0).path("content").asText().contains("潮汐"));
        assertTrue(request.path("messages").get(0).path("content").asText().contains("绝不是目标楼"));

        assertEquals(LocalDate.of(2026, 12, 18), parsed.date());
        assertEquals("S3", parsed.slot());
        assertEquals("J1", parsed.building());
        assertEquals(5, parsed.minFree());
        assertEquals("J1", parsed.startPlace());
        assertEquals(14, parsed.arriveAt().getHour());
        assertEquals(Boolean.TRUE, parsed.sameBuildingOnly());
        assertEquals(10, parsed.walkLimit());
        assertTrue(parsed.tide());
        assertEquals(AgentIntent.SEARCH, parsed.intent(), "模型未返回 intent 时默认普通寻座");
        assertNull(parsed.roomNo());
        assertTrue(parsed.ambiguousSlots().isEmpty());
        assertTrue(parsed.invalidSlots().isEmpty());
    }

    @Test
    void hy4ProviderSendsReasoningEffortToDisableThinking() throws IOException {
        AtomicReference<String> body = new AtomicReference<>();
        String response = completion("{\"date\":\"2026-12-18\",\"slot\":\"S3\",\"building\":\"J1\",\"tide\":false,"
                + "\"ambiguousSlots\":[],\"invalidSlots\":[]}");
        SearchProperties properties = propertiesFor(200, response);
        properties.getAgent().setProvider("hy4");
        properties.getAgent().setModel("hy4.1-flash");
        properties.getAgent().setReasoningEffort("none");
        server.removeContext("/chat/completions");
        server.createContext("/chat/completions", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        OpenAiCompatibleIntentParser parser = new OpenAiCompatibleIntentParser(properties, objectMapper);
        parser.parse("明天第3-4节教1楼有空座吗", context);

        JsonNode request = objectMapper.readTree(body.get());
        assertEquals("hy4.1-flash", request.path("model").asText());
        assertEquals("none", request.path("reasoning_effort").asText());
        assertEquals("json_object", request.path("response_format").path("type").asText());
    }

    @Test
    void infoIntentAndRoomNoAreParsedAndTideIsSuppressed() throws IOException {
        SearchProperties properties = propertiesFor(200, completion(
                "{\"intent\":\"ROOM_STATUS\",\"building\":\"J1\",\"roomNo\":\"305\",\"tide\":true,"
                        + "\"ambiguousSlots\":[],\"invalidSlots\":[]}"));
        OpenAiCompatibleIntentParser parser = new OpenAiCompatibleIntentParser(properties, objectMapper);

        ParsedIntent parsed = parser.parse("教1楼305现在有空座吗", context);

        assertEquals(AgentIntent.ROOM_STATUS, parsed.intent());
        assertEquals("J1", parsed.building());
        assertEquals("305", parsed.roomNo());
        assertFalse(parsed.tide(), "非寻座意图不得触发潮汐分支");
    }

    @Test
    void ambiguousAndInvalidSlotsAreSanitizedAndUnknownBuildingIsRejected() throws IOException {
        SearchProperties properties = propertiesFor(200, completion(
                "{\"date\":\"2026-12-18\",\"slot\":\"S99\",\"building\":\"不存在楼\",\"minFree\":\"很多\","
                        + "\"ambiguousSlots\":[\"DATE\",\"SLOT\"],\"invalidSlots\":[]}"));

        OpenAiCompatibleIntentParser parser = new OpenAiCompatibleIntentParser(properties, objectMapper);
        ParsedIntent parsed = parser.parse("某天去一个空一点的地方", context);

        assertNull(parsed.date());
        assertNull(parsed.slot());
        assertNull(parsed.building());
        assertNull(parsed.minFree());
        assertTrue(parsed.ambiguousSlots().contains(cn.edu.cumt.campus.search.domain.model.agent.SlotName.DATE));
    }

    @Test
    void tideFallsBackToKeywordWhenModelReturnsFalse() throws IOException {
        SearchProperties properties = propertiesFor(200, completion(
                "{\"tide\":false,\"ambiguousSlots\":[],\"invalidSlots\":[]}"));

        OpenAiCompatibleIntentParser parser = new OpenAiCompatibleIntentParser(properties, objectMapper);
        ParsedIntent nearby = parser.parse("附近哪里有空的教室", context);
        assertTrue(nearby.tide(), "“附近”应与 deterministic 一致触发潮汐判定");

        server.removeContext("/chat/completions");
        server.createContext("/chat/completions", exchange -> {
            byte[] bytes = completion("{\"tide\":false,\"ambiguousSlots\":[],\"invalidSlots\":[]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        ParsedIntent tideWord = parser.parse("帮我看看潮汐推荐", context);
        assertTrue(tideWord.tide(), "“潮汐”应触发潮汐判定");
    }

    @Test
    void ambiguousSlotsAreClearedBeforeTideDecision() throws IOException {
        SearchProperties properties = propertiesFor(200, completion(
                "{\"startPlace\":\"教1楼\",\"sameBuildingOnly\":true,\"tide\":true,"
                        + "\"ambiguousSlots\":[\"START_PLACE\",\"SAME_BUILDING_ONLY\"],\"invalidSlots\":[]}"));

        OpenAiCompatibleIntentParser parser = new OpenAiCompatibleIntentParser(properties, objectMapper);
        ParsedIntent parsed = parser.parse("找个空教室", context);

        assertNull(parsed.startPlace());
        assertNull(parsed.sameBuildingOnly());
        assertTrue(parsed.ambiguousSlots().contains(cn.edu.cumt.campus.search.domain.model.agent.SlotName.START_PLACE));
        assertTrue(parsed.ambiguousSlots().contains(
                cn.edu.cumt.campus.search.domain.model.agent.SlotName.SAME_BUILDING_ONLY));
        assertFalse(parsed.tide(), "被清空的歧义槽位不应再触发 tide");
    }

    @Test
    void studentAliasesAreNormalizedToCanonicalIdsAndDormCannotBeTargetBuilding() throws IOException {
        AgentParseContext aliasContext = new AgentParseContext(
                LocalDate.of(2026, 12, 17),
                OffsetDateTime.of(2026, 12, 17, 8, 0, 0, 0, BEIJING),
                List.of(new BuildingBrief("B1", "博学楼1号楼", "TEACHING"),
                        new BuildingBrief("B2", "博学楼2号楼", "TEACHING"),
                        new BuildingBrief("DORM-MEI", "梅苑学生公寓", "DORM")));
        AtomicReference<String> body = new AtomicReference<>();
        SearchProperties properties = propertiesFor(200, completion(
                "{\"building\":\"博二\",\"startPlace\":\"梅二\",\"tide\":true,"
                        + "\"ambiguousSlots\":[],\"invalidSlots\":[]}"));
        server.removeContext("/chat/completions");
        server.createContext("/chat/completions", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = completion("{\"building\":\"博二\",\"startPlace\":\"梅二\",\"tide\":true,"
                    + "\"ambiguousSlots\":[],\"invalidSlots\":[]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        OpenAiCompatibleIntentParser parser = new OpenAiCompatibleIntentParser(properties, objectMapper);
        ParsedIntent parsed = parser.parse("从梅二出发，去博二，附近有空教室吗？", aliasContext);

        JsonNode request = objectMapper.readTree(body.get());
        String systemPrompt = request.path("messages").get(0).path("content").asText();
        assertTrue(systemPrompt.contains("梅苑学生公寓"));
        assertTrue(systemPrompt.contains("博一/博二"));
        assertTrue(systemPrompt.contains("不要追问起点"));
        assertTrue(systemPrompt.contains("N分钟后"));
        assertEquals("B2", parsed.building());
        assertEquals("DORM-MEI", parsed.startPlace());
        assertTrue(parsed.tide());
        assertTrue(parsed.invalidSlots().isEmpty());

        server.removeContext("/chat/completions");
        server.createContext("/chat/completions", exchange -> {
            byte[] bytes = completion("{\"building\":\"梅一\",\"startPlace\":null,\"tide\":true,"
                    + "\"ambiguousSlots\":[],\"invalidSlots\":[]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        ParsedIntent dormAsTarget = parser.parse("去梅一附近", aliasContext);
        assertNull(dormAsTarget.building(), "宿舍不能作为目标教学楼");
        assertTrue(dormAsTarget.invalidSlots().contains(
                cn.edu.cumt.campus.search.domain.model.agent.SlotName.BUILDING));
    }

    @Test
    void nonJsonModelContentMapsToIntentParserUnavailable() throws IOException {
        SearchProperties properties = propertiesFor(200, completion("not a json object"));
        OpenAiCompatibleIntentParser parser = new OpenAiCompatibleIntentParser(properties, objectMapper);
        IntentParserUnavailableException error = assertThrows(IntentParserUnavailableException.class,
                () -> parser.parse("明天去教1楼", context));
        assertTrue(error.getMessage().contains("JSON"));
    }

    @Test
    void missingCredentialsAndUpstreamErrorsMapToUnavailable() throws IOException {
        OpenAiCompatibleIntentParser noConfig = new OpenAiCompatibleIntentParser(new SearchProperties(), objectMapper);
        assertThrows(IntentParserUnavailableException.class, () -> noConfig.parse("明天去教1楼", context));

        SearchProperties properties = propertiesFor(500, "{\"error\":\"boom\"}");
        OpenAiCompatibleIntentParser failing = new OpenAiCompatibleIntentParser(properties, objectMapper);
        assertThrows(IntentParserUnavailableException.class, () -> failing.parse("明天去教1楼", context));
    }

    @Test
    void malformedJsonResponsesAlsoMapToUnavailable() throws IOException {
        String response = completion("{\"slot\":\"S3\",\"ambiguousSlots\":[}");
        SearchProperties properties = propertiesFor(200, response);
        OpenAiCompatibleIntentParser parser = new OpenAiCompatibleIntentParser(properties, objectMapper);
        assertThrows(IntentParserUnavailableException.class, () -> parser.parse("明天下午3点去教1楼", context));
    }
}
