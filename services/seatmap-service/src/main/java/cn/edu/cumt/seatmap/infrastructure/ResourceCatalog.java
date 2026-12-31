package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.AgentSeatTools;
import cn.edu.cumt.seatmap.application.DetailPage.Room;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader.Catalog;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader.Resources;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataRetrievalFailureException;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

/** 仅在 IF-A-02 通过后使用。缓存不提供准入依据。 */
public final class ResourceCatalog implements Catalog, AgentSeatTools.Catalog {
    private record Location(Room room, String buildingId, boolean closed) {}
    private static final Location UNKNOWN = new Location(new Room(null, null, null), null, false);
    // 只缓存变更序号，不缓存放行结论。淘汰一个序号最多多触发一次 IF-A-02 复核。
    private final Cache<RoomSlot, Long> revisions = Caffeine.newBuilder()
            .maximumSize(8192).expireAfterAccess(Duration.ofMinutes(5)).build();
    private final java.util.concurrent.atomic.AtomicLong sequence = new java.util.concurrent.atomic.AtomicLong();
    private final ResourceEligibilityClient resource;
    private final Cache<String, PublishedLayout> layouts;
    private final Cache<RoomSlot, Location> rooms;

    public ResourceCatalog(ResourceEligibilityClient resource, Duration recheck) {
        this.resource = resource;
        layouts = Caffeine.newBuilder().maximumSize(512).expireAfterWrite(recheck).build();
        rooms = Caffeine.newBuilder().maximumSize(2048).expireAfterWrite(recheck).build();
    }

    @Override
    public Resources lookup(RoomEligibility eligible, UUID traceId) {
        RoomSlot slot = new RoomSlot(eligible.roomId(), eligible.date(), eligible.slot());
        Location result = rooms.get(slot, key -> locate(key, traceId));
        if (result.closed()) {
            return new Resources(result.room(), true, Optional.empty());
        }
        var layout = layouts.get(slot.roomId(), id -> fetch(id, null, traceId));
        return new Resources(result.room(), false, Optional.ofNullable(layout));
    }

    @Override
    public AgentSeatTools.Resources lookupForAgent(RoomEligibility eligible, UUID traceId) {
        RoomSlot slot = new RoomSlot(eligible.roomId(), eligible.date(), eligible.slot());
        Location result = rooms.get(slot, key -> locate(key, traceId));
        var info = new AgentSeatTools.RoomInfo(result.buildingId(), result.room().building(),
                result.room().floor(), result.room().roomNo());
        if (result.closed()) {
            return new AgentSeatTools.Resources(info, true, Optional.empty());
        }
        var layout = layouts.get(slot.roomId(), id -> fetch(id, null, traceId));
        return new AgentSeatTools.Resources(info, false, Optional.ofNullable(layout));
    }

    public long eligibilityRevision(RoomSlot slot) {
        return revisions.get(slot, ignored -> sequence.incrementAndGet());
    }

    public void eligibilityChanged(EventJsonParser.EligibilityChange change) {
        // 先按已知楼栋筛选。若缺失楼栋或节次来自 A 的 periodPair，宁可多一次复核，也不猜映射。
        var affected = new java.util.HashSet<RoomSlot>();
        affected.addAll(rooms.asMap().keySet());
        affected.addAll(revisions.asMap().keySet());
        affected.removeIf(slot -> !matches(change, slot, rooms.getIfPresent(slot)));
        rooms.invalidateAll(affected);
        revisions.invalidateAll(affected);
    }

    private static boolean matches(EventJsonParser.EligibilityChange change, RoomSlot room, Location known) {
        return switch (change.type()) {
            case "ROOM" -> room.roomId().equals(change.room());
            case "BUILDING" -> known == null || known.buildingId() == null || known.buildingId().isBlank()
                    || known.buildingId().equals(change.building());
            case "NOTICE", "SOURCE" -> room.date().equals(change.day())
                    && (!change.slot().matches("S[0-9]+") || room.slot().equals(change.slot()));
            default -> true;
        };
    }

    public void invalidate(String roomId) {
        if (roomId == null || roomId.isBlank()) {
            return;
        }
        layouts.invalidate(roomId);
        rooms.asMap().keySet().removeIf(slot -> roomId.equals(slot.roomId()));
    }

    public PublishedLayout fetch(String roomId, Long version, UUID traceId) {
        String path = "/api/v1/resource/rooms/{roomId}/layout";
        JsonNode data = version == null ? resource.get(traceId, path, roomId)
                : resource.get(traceId, path + "?version={version}", roomId, version);
        if (data.isNull()) {
            return null;
        }
        try {
            long actual = positive(data, "layoutVersion");
            if (!roomId.equals(data.path("roomId").textValue()) || (version != null && actual != version)
                    || !data.path("seats").isArray() || !data.path("publishedAt").isTextual()) {
                throw new IllegalArgumentException();
            }
            var positions = new ArrayList<Position>();
            for (JsonNode seat : data.get("seats")) {
                if (!seat.path("x").isNumber() || !seat.path("y").isNumber()) {
                    throw new IllegalArgumentException();
                }
                positions.add(new Position(seat.path("posId").textValue(), integer(seat, "row"),
                        integer(seat, "col"), seat.get("x").decimalValue(), seat.get("y").decimalValue()));
            }
            int capacity = integer(data, "capacity");
            // 当前详情的布局清单不完整，拒绝切版。指定版本回查沿用原有的依赖失败语义。
            if (version == null && positions.size() != capacity) {
                throw new DataIntegrityViolationException("当前布局的座位数与容量不一致");
            }
            return new PublishedLayout(roomId, actual, capacity, integer(data, "gridRows"),
                    integer(data, "gridCols"), OffsetDateTime.parse(data.get("publishedAt").textValue()).toInstant(),
                    positions);
        } catch (IllegalArgumentException | ArithmeticException | DateTimeParseException malformed) {
            throw new DataRetrievalFailureException("A 返回的布局无效");
        }
    }

    private Location locate(RoomSlot slot, UUID traceId) {
        String snapshot = null;
        try {
            for (int page = 1; ; page++) {
                var data = resource.get(traceId, "/api/v1/resource/rooms?date={date}&slot={slot}&page={page}&pageSize=100",
                        slot.date(), slot.slot(), page);
                String current = data.path("snapshotVersion").textValue();
                if (current == null || current.isBlank() || (snapshot != null && !snapshot.equals(current))
                        || integer(data, "page") != page || !data.path("items").isArray()) {
                    return UNKNOWN;
                }
                snapshot = current;
                for (JsonNode item : data.get("items")) {
                    if (slot.roomId().equals(item.path("roomId").textValue())) {
                        boolean closed = item.path("temporarilyClosed").asBoolean()
                                || "UNAVAILABLE".equals(item.path("eligibility").textValue());
                        JsonNode floor = item.path("floor");
                        return new Location(new Room(item.path("buildingName").textValue(),
                                floor.isIntegralNumber() && floor.canConvertToInt() && floor.intValue() >= 0
                                        ? floor.intValue() : null, item.path("roomNo").textValue()),
                                item.path("buildingId").textValue(), closed);
                    }
                }
                if (data.get("items").isEmpty() || (long) page * integer(data, "pageSize") >= data.path("total").asLong()) {
                    return UNKNOWN;
                }
            }
        } catch (DataAccessException | IllegalArgumentException | ArithmeticException unavailable) {
            // 台账仅补充地点；不能猜楼栋，也不能据此将 IF-A-02 的拒绝改为放行。
            return UNKNOWN;
        }
    }

    private static int integer(JsonNode data, String field) {
        return Math.toIntExact(positive(data, field));
    }

    private static long positive(JsonNode data, String field) {
        JsonNode number = data.path(field);
        if (!number.isIntegralNumber() || !number.canConvertToLong() || number.longValue() <= 0) {
            throw new IllegalArgumentException();
        }
        return number.longValue();
    }
}
