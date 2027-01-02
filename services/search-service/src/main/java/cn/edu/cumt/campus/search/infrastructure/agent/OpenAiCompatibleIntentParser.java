package cn.edu.cumt.campus.search.infrastructure.agent;

import cn.edu.cumt.campus.search.domain.exception.IntentParserUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.agent.AgentIntent;
import cn.edu.cumt.campus.search.domain.model.agent.AgentParseContext;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;
import cn.edu.cumt.campus.search.domain.model.agent.SlotName;
import cn.edu.cumt.campus.search.domain.port.IntentParserPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * OpenAI 兼容 Chat Completions 槽位解析适配器（NFR-C-012）。
 * 支持 deepseek 与 hy4（如经本地 WorkBuddy 代理接入 Hy4.1 flash）等兼容实现；
 * 复用 campus.search.agent.* 配置：provider / model / base-url / api-key / reasoning-effort / parse-timeout-ms。
 * 仅让模型输出 JSON 槽位；楼栋等枚举值仍按上下文校验，模型不生成数值。
 */
@Component
@ConditionalOnExpression("'${campus.search.agent.provider:deterministic}' == 'deepseek'"
        + " or '${campus.search.agent.provider:deterministic}' == 'hy4'")
public class OpenAiCompatibleIntentParser implements IntentParserPort {

    private static final Pattern SLOT_CODE = Pattern.compile("^S([1-9]|1[0-2])$");
    private static final Pattern TIDE_KEYWORD = Pattern.compile(
            "潮汐|就近|附近|离我近|离我最近|最近的教学楼|到达前"); // 与 DeterministicIntentParser 保持一致

    private final SearchProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiCompatibleIntentParser(SearchProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        int timeoutMs = Math.max(500, properties.getAgent().getParseTimeoutMs());
        // 固定 HTTP/1.1：部分本地 OpenAI 兼容代理（如 WorkBuddy 反向代理）不接受默认的 h2c 升级请求
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(timeoutMs))
                .build();
    }

    @Override
    public ParsedIntent parse(String message, AgentParseContext context) {
        SearchProperties.Agent config = properties.getAgent();
        String provider = config.getProvider() == null ? "" : config.getProvider().trim();
        String apiKey = config.getApiKey() == null ? "" : config.getApiKey().trim();
        String baseUrl = config.getBaseUrl() == null ? "" : config.getBaseUrl().trim();
        if (apiKey.isEmpty() || baseUrl.isEmpty()) {
            throw new IntentParserUnavailableException("模型服务未配置 base-url 或 api-key");
        }
        String model = config.getModel() == null ? "" : config.getModel().trim();
        if (model.isEmpty() && "deepseek".equalsIgnoreCase(provider)) {
            model = "deepseek-chat";
        }
        if (model.isEmpty()) {
            throw new IntentParserUnavailableException("模型服务未配置 model");
        }
        String endpoint = endpoint(baseUrl);
        String prompt = buildPrompt(context, message);

        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", model);
        body.put("temperature", 0);
        body.put("stream", false);
        body.put("max_tokens", 500);
        ObjectNode responseFormat = body.putObject("response_format");
        responseFormat.put("type", "json_object");
        String reasoningEffort = config.getReasoningEffort() == null
                ? "" : config.getReasoningEffort().trim();
        if (!reasoningEffort.isEmpty()) {
            body.put("reasoning_effort", reasoningEffort);
        }
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", SYSTEM_PROMPT);
        messages.addObject().put("role", "user").put("content", prompt);

        HttpResponse<String> response;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofMillis(Math.max(500, config.getParseTimeoutMs())))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IntentParserUnavailableException("模型调用被中断", ex);
        } catch (Exception ex) {
            throw new IntentParserUnavailableException("模型调用超时或连接失败", ex);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IntentParserUnavailableException("模型返回非 2xx: " + response.statusCode());
        }
        String content = extractContent(response.body());
        return parseIntent(content, context, message);
    }

    private static final String SYSTEM_PROMPT = """
            你是校园寻座助手的槽位抽取器。只做槽位抽取，不回答用户问题，不编造用户未表达的数值。
            只输出一个合法 JSON 对象，字段如下：
            {
              "date": "YYYY-MM-DD 或 null",
              "slot": "S1~S12 或 null",
              "building": "楼栋编号（只能用给定楼栋清单里的 buildingId）或 null",
              "minFree": "0~200 的整数或 null",
              "startPlace": "起点楼栋编号（只能用给定楼栋清单里的 buildingId）或 null",
              "arriveAt": "带时区的 ISO-8601 时间（如 2026-12-23T14:00:00+08:00）或 null",
              "sameBuildingOnly": "true/false 或 null",
              "walkLimit": "1~30 的整数或 null",
              "tide": "true/false",
              "intent": "SEARCH|OPEN_RULE|ROOM_INFO|ROOM_STATUS",
              "roomNo": "单间教室房间号（如 305，仅 ROOM_STATUS 时有值）或 null",
              "ambiguousSlots": ["DATE|SLOT|BUILDING|MIN_FREE|START_PLACE|ARRIVE_AT|SAME_BUILDING_ONLY|WALK_LIMIT"],
              "invalidSlots": ["同上的枚举"]
            }
            规则：
            1. 今天是给定基准日期，时区 Asia/Shanghai；相对日期（今天/明天/周五）按基准日期换算，但“周三”这类无法确定具体哪一周的只放进 ambiguousSlots。用户说“N分钟后/N小时后/半小时后/一个半小时后”等相对时长时，arriveAt 按基准 now + 该时长换算；只说“现在/当前”或没有明确到达时刻时 arriveAt 置 null，按当前时刻查询。不要把步行/骑行耗时自动加到 arriveAt，除非用户明确说要“到达后/多久以后”。
            2. 只提到“上午/下午/晚上”等模糊时间时，slot 置 null 并把 SLOT 放进 ambiguousSlots。
            3. 用户说“第3-4节/3-4节”这类标准双节段时，映射到双节段的起始内部时段编号（1-2→S1、3-4→S3、5-6→S5、7-8→S7、9-10→S9），不要放进 ambiguousSlots；只有跨越两个双节段的表达（如“4-5节”）才把 slot 置 null 并把 SLOT 放进 ambiguousSlots。用户给出具体时间（如“10:30到”）时优先填 arriveAt，slot 可为 null，由服务端按时间映射时段。
            4. 用户说的楼栋不在清单中时，building 置 null 并把 BUILDING 放进 invalidSlots。
            5. 没提到且没有默认依据的字段填 null；用户明确要“空一点/人少一点”这类模糊空座要求时，minFree 置 null 并把 MIN_FREE 放进 ambiguousSlots。
            6. 没有任何歧义或非法时，两个数组都输出 []。
            7. 只在本楼/同楼/不跨楼/限本楼等明确不跨楼要求时 sameBuildingOnly 置 true，否则填 null。
            8. 用户提到“潮汐/就近/附近/离我近/离我最近/最近的教学楼/到达前”，或询问“有多少人/人多不多/空教室/上座率”等口语化空闲座位问题，或提供起点楼栋、到达时间、步行时间上限、明确只在本楼时，tide 置 true；普通寻座查询 tide 置 false。系统只返回可推荐空闲座位，不预测或输出人数；若只是询问某教学楼当前/预计空闲座位，且没有提供起点，startPlace 输出 null，不要追问起点，building 照常解析。用户没有问路线/距离/附近，只是问某栋楼空闲座位时，即使原句出现“从/去”等词也不要擅自把出发地当成 startPlace；只有用户明确表达起点或路线意图时才填 startPlace。
            9. “从<起点楼>出发，去<目标楼>。”这类前缀中，startPlace 起始短语里的楼栋只表示出发点，绝不是目标楼 building；building 只能取目标短语或用户原话明确指定的目标楼（类型必须是 TEACHING），无法唯一确定时加入 ambiguousSlots。
            10. 常见简称映射：博一/博二/博三/博四/博五分别对应博学楼1/2/3/4/5号楼；提到“梅/梅苑/梅一/梅二”统一映射到梅苑学生公寓，桃/桃一/桃二、松/松一/松二、竹、杏、兰同理映射到对应“苑”学生公寓。宿舍只能作为 startPlace，不能作为 building 目标楼；清单中不存在对应楼栋时才加入 invalidSlots。
            11. intent 只取四类：用户明确询问开放规则/作息时间/几点开门关门时填 OPEN_RULE；询问有哪些教学楼/楼栋清单/某栋楼有哪些教室时填 ROOM_INFO；明确带具体房间号（如“教1楼305”）询问该教室有没有课、有没有空座、能不能自习或教室状态时填 ROOM_STATUS；其他一律填 SEARCH。普通寻座（如“明天第3-4节教1楼有空座吗”或“明天10:30去教1楼有空座吗”）必须填 SEARCH，不得填 ROOM_STATUS。
            12. 仅 ROOM_STATUS 时把用户原话中的房间号填入 roomNo（如 305 或 J1-305），其他意图 roomNo 填 null；非 SEARCH 意图 tide 必须填 false。
            """;

    private String buildPrompt(AgentParseContext context, String message) {
        StringBuilder sb = new StringBuilder();
        sb.append("基准信息：today=").append(context.today())
                .append("，now=").append(context.now())
                .append("\n可用楼栋清单（buildingId / buildingName / buildingType）：\n");
        List<BuildingBrief> buildings = context.buildings() == null ? List.of() : context.buildings();
        for (BuildingBrief b : buildings) {
            if (b == null) {
                continue;
            }
            sb.append("- ").append(b.buildingId()).append(" / ")
                    .append(b.buildingName()).append(" / ").append(b.buildingType()).append('\n');
        }
        sb.append("\n用户输入：").append(message);
        return sb.toString();
    }

    private String extractContent(String responseBody) {
        JsonNode root;
        try {
            root = objectMapper.readTree(responseBody == null ? new byte[0]
                    : responseBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IntentParserUnavailableException("模型响应解析失败", ex);
        }
        JsonNode content = root == null ? null : root.path("choices").path(0).path("message").path("content");
        if (content == null || !content.isTextual() || content.asText().isBlank()) {
            throw new IntentParserUnavailableException("模型响应缺少 content");
        }
        return content.asText();
    }

    private ParsedIntent parseIntent(String content, AgentParseContext context, String message) {
        JsonNode json = readJsonObject(content);
        EnumSet<SlotName> ambiguous = EnumSet.noneOf(SlotName.class);
        EnumSet<SlotName> invalid = EnumSet.noneOf(SlotName.class);

        LocalDate date = null;
        String dateText = text(json, "date");
        if (dateText != null) {
            try {
                date = LocalDate.parse(dateText);
            } catch (DateTimeParseException ex) {
                invalid.add(SlotName.DATE);
            }
        }
        String slot = null;
        String slotText = text(json, "slot");
        if (slotText != null) {
            String normalized = slotText.trim().toUpperCase();
            if (SLOT_CODE.matcher(normalized).matches()) {
                slot = normalized;
            } else {
                invalid.add(SlotName.SLOT);
            }
        }
        String building = null;
        String buildingText = text(json, "building");
        if (buildingText != null) {
            building = BuildingAliasResolver.resolveExact(
                    buildingText, context.buildings(), BuildingAliasResolver.targetType());
            if (building == null) {
                invalid.add(SlotName.BUILDING);
            }
        }
        Integer minFree = null;
        if (json.has("minFree") && !json.get("minFree").isNull()) {
            if (json.get("minFree").isIntegralNumber()) {
                int v = json.get("minFree").asInt();
                if (v < 0 || v > 200) {
                    invalid.add(SlotName.MIN_FREE);
                } else {
                    minFree = v;
                }
            } else {
                invalid.add(SlotName.MIN_FREE);
            }
        }
        String startPlace = null;
        String startText = text(json, "startPlace");
        if (startText != null) {
            startPlace = BuildingAliasResolver.resolveExact(startText, context.buildings(), null);
            if (startPlace == null) {
                invalid.add(SlotName.START_PLACE);
            }
        }
        OffsetDateTime arriveAt = null;
        String arriveText = text(json, "arriveAt");
        if (arriveText != null) {
            try {
                arriveAt = OffsetDateTime.parse(arriveText);
            } catch (DateTimeParseException ex) {
                invalid.add(SlotName.ARRIVE_AT);
            }
        }
        Boolean sameBuildingOnly = null;
        if (json.has("sameBuildingOnly") && !json.get("sameBuildingOnly").isNull()) {
            if (json.get("sameBuildingOnly").isBoolean()) {
                sameBuildingOnly = json.get("sameBuildingOnly").asBoolean();
            } else {
                invalid.add(SlotName.SAME_BUILDING_ONLY);
            }
        }
        Integer walkLimit = null;
        if (json.has("walkLimit") && !json.get("walkLimit").isNull()) {
            if (json.get("walkLimit").isIntegralNumber()) {
                int v = json.get("walkLimit").asInt();
                if (v < 1 || v > 30) {
                    invalid.add(SlotName.WALK_LIMIT);
                } else {
                    walkLimit = v;
                }
            } else {
                invalid.add(SlotName.WALK_LIMIT);
            }
        }
        collectSlots(json, "ambiguousSlots", ambiguous);
        collectSlots(json, "invalidSlots", invalid);
        AgentIntent intent = AgentIntent.from(text(json, "intent"));
        String roomNo = text(json, "roomNo");
        if (roomNo != null) {
            roomNo = roomNo.trim().toUpperCase(java.util.Locale.ROOT);
            if (!roomNo.matches("[A-Z0-9-]{1,16}")) {
                roomNo = null;
            }
        }
        if (intent != AgentIntent.ROOM_STATUS) {
            roomNo = null;
        }
        // 模型标记为歧义的槽位不得同时保留值，交由澄清流程重新询问。
        if (ambiguous.contains(SlotName.DATE)) date = null;
        if (ambiguous.contains(SlotName.SLOT)) slot = null;
        if (ambiguous.contains(SlotName.BUILDING)) building = null;
        if (ambiguous.contains(SlotName.MIN_FREE)) minFree = null;
        if (ambiguous.contains(SlotName.START_PLACE)) startPlace = null;
        if (ambiguous.contains(SlotName.ARRIVE_AT)) arriveAt = null;
        if (ambiguous.contains(SlotName.SAME_BUILDING_ONLY)) sameBuildingOnly = null;
        if (ambiguous.contains(SlotName.WALK_LIMIT)) walkLimit = null;
        // 与 deterministic 保持同一潮汐判定：清空歧义槽位后再计算，并保留关键词兜底，
        // 避免模型漏标/误标 tide 导致 FR-C-016 行为漂移。
        boolean tide = intent == AgentIntent.SEARCH
                && (startPlace != null || arriveAt != null || sameBuildingOnly != null
                || walkLimit != null
                || TIDE_KEYWORD.matcher(message == null ? "" : message).find());
        return new ParsedIntent(date, slot, building, minFree, startPlace, arriveAt,
                sameBuildingOnly, walkLimit, tide, ambiguous, invalid, intent, roomNo);
    }

    private JsonNode readJsonObject(String content) {
        String cleaned = content == null ? "" : content.trim();
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IntentParserUnavailableException("模型输出不是 JSON 对象");
        }
        try {
            JsonNode node = objectMapper.readTree(cleaned.substring(start, end + 1)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (node == null || !node.isObject()) {
                throw new IntentParserUnavailableException("模型输出不是 JSON 对象");
            }
            return node;
        } catch (IntentParserUnavailableException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IntentParserUnavailableException("模型输出 JSON 解析失败", ex);
        }
    }

    private void collectSlots(JsonNode json, String field, Set<SlotName> target) {
        JsonNode array = json.get(field);
        if (array == null || !array.isArray()) {
            return;
        }
        for (JsonNode item : array) {
            if (item == null || !item.isTextual()) {
                continue;
            }
            try {
                target.add(SlotName.valueOf(item.asText().trim().toUpperCase()));
            } catch (IllegalArgumentException ignored) {
                // 忽略模型返回的未知槽位名
            }
        }
    }

    private static String text(JsonNode json, String field) {
        JsonNode node = json.get(field);
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static String endpoint(String baseUrl) {
        String url = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return url.endsWith("/chat/completions") ? url : url + "/chat/completions";
    }
}