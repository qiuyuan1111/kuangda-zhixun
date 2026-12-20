package cn.edu.cumt.campus.search.infrastructure.upstream;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.SlotWindow;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        boolean truncated = false;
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
            String pageVersion = text(data, "snapshotVersion");
            if (pageVersion == null || pageVersion.isBlank()) {
                throw new UpstreamUnavailableException("IF-A-01 第 " + page + " 页缺少 snapshotVersion");
            }
            if (snapshotVersion == null) {
                snapshotVersion = pageVersion;
            } else if (!snapshotVersion.equals(pageVersion)) {
                throw new UpstreamUnavailableException(
                        "IF-A-01 分页期间 snapshotVersion 不一致，丢弃本批资格清单: "
                                + snapshotVersion + " != " + pageVersion);
            }
            JsonNode itemNodes = data.get("items");
            if (itemNodes != null && itemNodes.isArray()) {
                for (JsonNode node : itemNodes) {
                    items.add(toRoom(node));
                }
            }
            JsonNode scopeNodes = data.get("unavailableScopes");
            if (scopeNodes != null && scopeNodes.isArray()) {
                for (JsonNode node : scopeNodes) {
                    UnavailableScope scope = toScope(node);
                    if (!scopes.contains(scope)) {
                        scopes.add(scope);
                    }
                }
            }
            int total = data.path("total").asInt(0);
            int pageSize = data.path("pageSize").asInt(20);
            if (pageSize <= 0 || page * pageSize >= total) {
                break;
            }
            if (page == MAX_PAGES) {
                truncated = true;
            }
            page++;
        }
        if (truncated) {
            throw new UpstreamUnavailableException(
                    "IF-A-01 分页超过上限 " + MAX_PAGES + " 页，拒绝返回不完整资格清单");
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

    @Override
    public OpeningSlotMapping getOpeningSlotMapping(String traceId) {
        String base = properties.getUpstream().getResourceBaseUrl();
        JsonNode data = http.get(base, "/api/v1/resource/opening-rules", null, traceId);
        Map<String, String> slotToPair = new LinkedHashMap<>();
        Map<String, SlotWindow> windows = new LinkedHashMap<>();
        JsonNode doubleSlots = data == null ? null : data.path("slotMapping").path("doubleSlots");
        if (doubleSlots != null && doubleSlots.isObject()) {
            doubleSlots.fields().forEachRemaining(entry -> {
                String pair = entry.getKey();
                JsonNode pairNode = entry.getValue();
                JsonNode slots = pairNode.path("slots");
                if (pair == null || pair.isBlank() || slots == null || !slots.isArray()) {
                    return;
                }
                for (JsonNode slotNode : slots) {
                    if (slotNode != null && slotNode.isTextual()) {
                        slotToPair.put(slotNode.asText(), pair);
                    }
                }
                SlotWindow window = SlotWindow.parse(text(pairNode, "start"), text(pairNode, "end"));
                if (window != null) {
                    windows.put(pair, window);
                }
            });
        }
        return new OpeningSlotMapping(slotToPair, windows);
    }

    @Override
    public Optional<RoomEligibility> getRoomEligibility(String roomId, LocalDate date, String slot, String traceId) {
        String base = properties.getUpstream().getResourceBaseUrl();
        String path = "/api/v1/resource/rooms/" + encPath(roomId) + "/eligibility";
        String query = "date=" + date + "&slot=" + enc(slot);
        JsonNode data = http.get(base, path, query, traceId);
        if (data == null || !data.isObject()) {
            throw new UpstreamUnavailableException("IF-A-02 响应缺少 data");
        }
        String responseRoomId = text(data, "roomId");
        String responseDate = text(data, "date");
        String responseSlot = text(data, "slot");
        if (!java.util.Objects.equals(roomId, responseRoomId)) {
            throw new UpstreamUnavailableException("IF-A-02 响应 roomId 与请求不一致: requested="
                    + roomId + ", actual=" + responseRoomId);
        }
        if (!date.toString().equals(responseDate)) {
            throw new UpstreamUnavailableException("IF-A-02 响应 date 与请求不一致: requested="
                    + date + ", actual=" + responseDate);
        }
        if (!java.util.Objects.equals(slot, responseSlot)) {
            throw new UpstreamUnavailableException("IF-A-02 响应 slot 与请求不一致: requested="
                    + slot + ", actual=" + responseSlot);
        }
        return Optional.of(new RoomEligibility(
                responseRoomId,
                null,
                null,
                0,
                null,
                null,
                text(data, "eligibility"),
                text(data, "reason"),
                false,
                text(data, "noticeVersion"),
                text(data, "ruleVersion"),
                text(data, "validFrom"),
                text(data, "validTo")
        ));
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
        LocalDate date = null;
        if (node.hasNonNull("date")) {
            try {
                date = LocalDate.parse(node.get("date").asText());
            } catch (DateTimeParseException ex) {
                throw new UpstreamUnavailableException("IF-A-01 范围条目 date 格式非法: " + node.get("date").asText(), ex);
            }
        }
        return new UnavailableScope(
                text(node, "campus"),
                text(node, "buildingId"),
                text(node, "venueCategory"),
                date,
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

    private static String encPath(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
