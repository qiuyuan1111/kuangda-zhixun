package cn.edu.cumt.campus.search.infrastructure.upstream;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 模块 A 只读 HTTP 适配（IF-A-01 合并全部分页 / IF-A-12 / A-API-20）。
 */
@Component
public class ResourceHttpAdapter implements ResourceQueryPort {

    private static final int MAX_PAGES = 50;

    private final UpstreamHttpClient http;
    private final SearchProperties properties;

    public ResourceHttpAdapter(UpstreamHttpClient http, SearchProperties properties) {
        this.http = http;
        this.properties = properties;
    }

    @Override
    public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
        String base = properties.getUpstream().getResourceBaseUrl();
        List<RoomEligibility> items = new ArrayList<>();
        List<UnavailableScope> scopes = new ArrayList<>();
        String snapshotVersion = null;
        int page = 1;
        while (page <= MAX_PAGES) {
            StringBuilder query = new StringBuilder();
            query.append("date=").append(date);
            query.append("&slot=").append(enc(slot));
            if (building != null && !building.isBlank()) {
                query.append("&building=").append(enc(building));
            }
            query.append("&page=").append(page).append("&pageSize=100");
            JsonNode data = http.get(base, "/api/v1/resource/rooms", query.toString(), traceId);
            if (data == null || !data.isObject()) {
                throw new UpstreamUnavailableException("IF-A-01 响应缺少 data");
            }
            if (snapshotVersion == null && data.hasNonNull("snapshotVersion")) {
                snapshotVersion = data.get("snapshotVersion").asText();
            }
            JsonNode itemNodes = data.get("items");
            if (itemNodes != null && itemNodes.isArray()) {
                for (JsonNode node : itemNodes) {
                    items.add(toRoom(node));
                }
            }
            if (page == 1) {
                JsonNode scopeNodes = data.get("unavailableScopes");
                if (scopeNodes != null && scopeNodes.isArray()) {
                    for (JsonNode node : scopeNodes) {
                        scopes.add(toScope(node));
                    }
                }
            }
            int total = data.path("total").asInt(0);
            int pageSize = data.path("pageSize").asInt(20);
            if (pageSize <= 0 || page * pageSize >= total) {
                break;
            }
            page++;
        }
        return new EligibilitySnapshot(items, scopes, snapshotVersion);
    }

    @Override
    public List<BuildingBrief> listBuildings(String traceId) {
        String base = properties.getUpstream().getResourceBaseUrl();
        JsonNode data = http.get(base, "/api/v1/resource/buildings", null, traceId);
        List<BuildingBrief> result = new ArrayList<>();
        JsonNode items = data == null ? null : data.get("items");
        if (items != null && items.isArray()) {
            for (JsonNode node : items) {
                result.add(new BuildingBrief(
                        text(node, "buildingId"),
                        text(node, "buildingName"),
                        text(node, "buildingType")
                ));
            }
        }
        return result;
    }

    @Override
    public Optional<CalendarDay> findCalendarDay(LocalDate date, String traceId) {
        String base = properties.getUpstream().getResourceBaseUrl();
        String query = "from=" + date + "&to=" + date;
        JsonNode data = http.get(base, "/api/v1/resource/calendars", query, traceId);
        JsonNode items = data == null ? null : data.get("items");
        if (items != null && items.isArray()) {
            for (JsonNode node : items) {
                if (date.toString().equals(text(node, "calendarDate"))) {
                    return Optional.of(new CalendarDay(
                            text(node, "calendarDate"),
                            node.hasNonNull("academicWeek") ? node.get("academicWeek").asInt() : null,
                            node.hasNonNull("weekday") ? node.get("weekday").asInt() : null,
                            text(node, "dayType"),
                            node.hasNonNull("collectionEnabled") ? node.get("collectionEnabled").asBoolean() : null
                    ));
                }
            }
        }
        return Optional.empty();
    }

    private static RoomEligibility toRoom(JsonNode node) {
        return new RoomEligibility(
                text(node, "roomId"),
                text(node, "buildingId"),
                text(node, "buildingName"),
                node.path("floor").asInt(0),
                text(node, "roomNo"),
                text(node, "venueCategory"),
                text(node, "eligibility"),
                text(node, "reason"),
                node.path("temporarilyClosed").asBoolean(false),
                text(node, "noticeVersion"),
                text(node, "ruleVersion"),
                text(node, "validFrom"),
                text(node, "validTo")
        );
    }

    private static UnavailableScope toScope(JsonNode node) {
        return new UnavailableScope(
                text(node, "campus"),
                text(node, "buildingId"),
                text(node, "venueCategory"),
                node.hasNonNull("date") ? LocalDate.parse(node.get("date").asText()) : null,
                text(node, "periodPair"),
                text(node, "reason")
        );
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
