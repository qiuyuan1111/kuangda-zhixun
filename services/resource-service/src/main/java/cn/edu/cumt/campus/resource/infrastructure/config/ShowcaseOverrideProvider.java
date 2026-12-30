package cn.edu.cumt.campus.resource.infrastructure.config;

import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.domain.policy.EligibilityPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 固定展示教室只读覆盖层：默认关闭，仅在外部部署显式开启后，为指定展示教室提供精确布局与跨日全天开放判定，
 * 不修改数据库原有历史布局、公告与其余教室规则。
 */
@Component
public class ShowcaseOverrideProvider {

    private static final Logger log = LoggerFactory.getLogger(ShowcaseOverrideProvider.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String UTF8_BOM = "\uFEFF";

    private final boolean enabled;
    private final int layoutVersion;
    private final String noticeVersionPrefix;
    private final Set<String> alwaysOpenRooms;
    private final Map<String, Map<String, Object>> layoutsByRoom;

    /**
     * 按外部配置初始化只读展示覆盖层；未启用时不读取外部文件。
     */
    public ShowcaseOverrideProvider(ResourceProperties properties, ObjectMapper objectMapper) {
        ResourceProperties.Showcase cfg = properties.getShowcase();
        this.enabled = cfg != null && cfg.isEnabled();
        if (!this.enabled) {
            this.layoutVersion = 1;
            this.noticeVersionPrefix = "SHOWCASE-FIXED";
            this.alwaysOpenRooms = Set.of();
            this.layoutsByRoom = Map.of();
            return;
        }
        if (cfg.getLayoutVersion() < 1) {
            throw new IllegalStateException("campus.resource.showcase.layout-version 必须为正整数");
        }
        this.layoutVersion = cfg.getLayoutVersion();
        String prefix = cfg.getNoticeVersionPrefix();
        this.noticeVersionPrefix = (prefix == null || prefix.isBlank()) ? "SHOWCASE-FIXED" : prefix.trim();
        Instant publishedInstant = parsePublishedAt(cfg.getPublishedAt());
        this.alwaysOpenRooms = loadAlwaysOpenRooms(cfg.getAlwaysOpenRooms());
        this.layoutsByRoom = loadLayouts(cfg.getLayoutsFile(), this.layoutVersion, publishedInstant, objectMapper);
        log.info("已启用固定展示教室覆盖层: alwaysOpenRooms={}, layoutCount={}, layoutVersion={}",
                this.alwaysOpenRooms.size(), this.layoutsByRoom.size(), this.layoutVersion);
    }

    /**
     * 返回覆盖层是否已启用。
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 判断指定教室是否处于固定全天开放展示白名单中。
     */
    public boolean isAlwaysOpenRoom(String roomId) {
        return enabled && roomId != null && alwaysOpenRooms.contains(roomId.trim());
    }

    /**
     * 获取指定展示教室的只读覆盖布局；未启用、未配置或请求版本不匹配时返回 empty。
     */
    public Optional<Map<String, Object>> getShowcaseLayout(String roomId, Integer requestedVersion) {
        if (!enabled || roomId == null) {
            return Optional.empty();
        }
        if (requestedVersion != null && requestedVersion != layoutVersion) {
            return Optional.empty();
        }
        Map<String, Object> layout = layoutsByRoom.get(roomId.trim());
        if (layout == null) {
            return Optional.empty();
        }
        return Optional.of(new LinkedHashMap<>(layout));
    }

    /**
     * 构造覆盖目标自然日（跨零点与非上课时段持续有效）的固定展示开放判定结果。
     */
    public EligibilityPolicy.Decision buildAlwaysOpenDecision(LocalDate targetDate, Instant now) {
        LocalDate todayCampus = LocalDate.ofInstant(now, CAMPUS_ZONE);
        Instant dayStart = targetDate.atStartOfDay(CAMPUS_ZONE).toInstant();
        Instant validFrom = targetDate.isAfter(todayCampus)
                ? todayCampus.atStartOfDay(CAMPUS_ZONE).toInstant()
                : dayStart;
        Instant validTo = targetDate.plusDays(1).atStartOfDay(CAMPUS_ZONE).toInstant();
        String noticeVersion = noticeVersionPrefix + "-" + DATE_FMT.format(targetDate);
        return EligibilityPolicy.Decision.available(noticeVersion, validFrom, validTo);
    }

    private static Instant parsePublishedAt(String raw) {
        if (raw == null || raw.isBlank()) {
            return Instant.parse("2026-12-30T12:00:00Z");
        }
        return Instant.parse(raw.trim());
    }

    private static Set<String> loadAlwaysOpenRooms(List<String> rawRooms) {
        if (rawRooms == null || rawRooms.isEmpty()) {
            return Set.of();
        }
        Set<String> result = new HashSet<>();
        for (String room : rawRooms) {
            if (room != null && !room.isBlank()) {
                result.add(room.trim());
            }
        }
        return Collections.unmodifiableSet(result);
    }

    private static Map<String, Map<String, Object>> loadLayouts(String layoutsFile,
                                                                int layoutVersion,
                                                                Instant publishedInstant,
                                                                ObjectMapper objectMapper) {
        if (layoutsFile == null || layoutsFile.isBlank()) {
            return Map.of();
        }
        Path path = Path.of(layoutsFile.trim());
        String content;
        try {
            content = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("读取展示布局文件失败: " + path, ex);
        }
        if (content.startsWith(UTF8_BOM)) {
            content = content.substring(1);
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(content);
        } catch (IOException ex) {
            throw new IllegalStateException("解析展示布局 JSON 失败: " + path, ex);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalStateException("展示布局 JSON 顶层必须为对象: " + path);
        }

        String publishedAtStr = ApiTimeFormat.format(publishedInstant);
        Map<String, Map<String, Object>> parsed = new HashMap<>();
        var fields = root.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String roomId = entry.getKey().trim();
            if (roomId.isEmpty()) {
                throw new IllegalStateException("展示布局存在空 roomId");
            }
            parsed.put(roomId, parseSingleLayout(roomId, entry.getValue(), layoutVersion, publishedAtStr));
        }
        return Collections.unmodifiableMap(parsed);
    }

    private static Map<String, Object> parseSingleLayout(String roomId,
                                                         JsonNode node,
                                                         int layoutVersion,
                                                         String publishedAtStr) {
        if (node == null || !node.isObject()) {
            throw new IllegalStateException("教室展示布局必须为对象: " + roomId);
        }
        int gridRows = requirePositiveInt(node, "gridRows", roomId);
        int gridCols = requirePositiveInt(node, "gridCols", roomId);
        JsonNode seatsNode = node.get("seats");
        if (seatsNode == null || !seatsNode.isArray() || seatsNode.isEmpty()) {
            throw new IllegalStateException("教室展示布局 seats 不能为空: " + roomId);
        }

        Set<String> seenPosIds = new HashSet<>();
        List<Map<String, Object>> seats = new ArrayList<>(seatsNode.size());
        for (JsonNode s : seatsNode) {
            if (s == null || !s.isObject()) {
                throw new IllegalStateException("座位项必须为对象: " + roomId);
            }
            JsonNode posIdNode = s.get("posId");
            if (posIdNode == null || !posIdNode.isTextual() || posIdNode.asText().isBlank()) {
                throw new IllegalStateException("座位 posId 非法: " + roomId);
            }
            String posId = posIdNode.asText();
            if (!seenPosIds.add(posId)) {
                throw new IllegalStateException("座位 posId 重复: " + roomId + "/" + posId);
            }
            int row = requirePositiveInt(s, "row", roomId);
            int col = requirePositiveInt(s, "col", roomId);
            BigDecimal x = requireNumber(s, "x", roomId);
            BigDecimal y = requireNumber(s, "y", roomId);
            JsonNode prevNode = s.get("prevPosId");
            String prevPosId = (prevNode == null || prevNode.isNull()) ? null : prevNode.asText();

            Map<String, Object> seatMap = new LinkedHashMap<>();
            seatMap.put("posId", posId);
            seatMap.put("row", row);
            seatMap.put("col", col);
            seatMap.put("x", x);
            seatMap.put("y", y);
            seatMap.put("prevPosId", prevPosId);
            seats.add(Collections.unmodifiableMap(seatMap));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("roomId", roomId);
        data.put("layoutVersion", layoutVersion);
        data.put("capacity", seats.size());
        data.put("gridRows", gridRows);
        data.put("gridCols", gridCols);
        data.put("seats", Collections.unmodifiableList(seats));
        data.put("publishedAt", publishedAtStr);
        return Collections.unmodifiableMap(data);
    }

    private static int requirePositiveInt(JsonNode obj, String field, String roomId) {
        JsonNode n = obj.get(field);
        if (n == null || !n.isIntegralNumber() || !n.canConvertToInt() || n.intValue() < 1) {
            throw new IllegalStateException("字段 " + field + " 必须为正整数: " + roomId);
        }
        return n.intValue();
    }

    private static BigDecimal requireNumber(JsonNode obj, String field, String roomId) {
        JsonNode n = obj.get(field);
        if (n == null || !n.isNumber()) {
            throw new IllegalStateException("字段 " + field + " 必须为数字: " + roomId);
        }
        return n.decimalValue();
    }
}
