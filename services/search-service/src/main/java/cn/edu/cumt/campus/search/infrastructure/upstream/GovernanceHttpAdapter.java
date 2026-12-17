package cn.edu.cumt.campus.search.infrastructure.upstream;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.RestrictionItem;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 模块 E 只读 HTTP 适配（IF-E-03 完整教室布局限制快照）。
 */
@Component
public class GovernanceHttpAdapter implements GovernanceQueryPort {

    private final UpstreamHttpClient http;
    private final SearchProperties properties;

    public GovernanceHttpAdapter(UpstreamHttpClient http, SearchProperties properties) {
        this.http = http;
        this.properties = properties;
    }

    @Override
    public RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId) {
        String base = properties.getUpstream().getGovernanceBaseUrl();
        if (layoutVersion == null || layoutVersion < 1) {
            throw new UpstreamUnavailableException("缺少 layoutVersion，无法读取 IF-E-03");
        }
        String query = "roomId=" + URLEncoder.encode(roomId, StandardCharsets.UTF_8)
                + "&layoutVersion=" + layoutVersion;
        JsonNode data = http.get(base, "/api/v1/governance/restrictions", query, traceId);
        if (data == null || !data.isObject()) {
            throw new UpstreamUnavailableException("IF-E-03 响应缺少 data");
        }
        String responseRoomId = text(data, "roomId");
        if (roomId == null || !roomId.equals(responseRoomId)) {
            throw new UpstreamUnavailableException(
                    "IF-E-03 响应 roomId 与请求不一致: expected=" + roomId + " actual=" + responseRoomId);
        }
        List<RestrictionItem> items = new ArrayList<>();
        JsonNode itemNodes = data.get("items");
        if (itemNodes != null && itemNodes.isArray()) {
            for (JsonNode node : itemNodes) {
                items.add(new RestrictionItem(
                        text(node, "posId"),
                        node.path("restricted").asBoolean(false),
                        text(node, "reason")
                ));
            }
        }
        return new RestrictionSnapshot(
                text(data, "roomId"),
                data.hasNonNull("layoutVersion") ? data.get("layoutVersion").asInt() : null,
                data.hasNonNull("snapshotVersion") ? data.get("snapshotVersion").asInt() : null,
                items
        );
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
