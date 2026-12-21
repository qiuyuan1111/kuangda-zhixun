package cn.edu.cumt.seatmap.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** IF-E-03 返回的整室限制完整快照；空列表表示 E 已确认当前无生效限制。 */
public record RestrictionSnapshot(String roomId, long layoutVersion, long snapshotVersion, Instant asOf,
                                  List<Item> items) {
    public RestrictionSnapshot {
        if (roomId == null || roomId.isBlank() || roomId.codePointCount(0, roomId.length()) > 64
                || layoutVersion < 1 || layoutVersion > 0xffff_ffffL || snapshotVersion < 1
                || asOf == null || items == null) {
            throw new IllegalArgumentException("限制快照字段无效");
        }
        asOf = asOf.truncatedTo(ChronoUnit.MILLIS);
        var copy = new ArrayList<Item>(items.size());
        var ids = new HashSet<String>();
        for (Item item : items) {
            if (item == null || !ids.add(item.posId())) {
                throw new IllegalArgumentException("限制快照位置重复或无效");
            }
            copy.add(item);
        }
        items = List.copyOf(copy);
    }

    public record Item(String posId, boolean restricted, Instant updatedAt) {
        public Item {
            if (posId == null || posId.isBlank() || posId.codePointCount(0, posId.length()) > 64
                    || updatedAt == null) {
                throw new IllegalArgumentException("限制快照项无效");
            }
            updatedAt = updatedAt.truncatedTo(ChronoUnit.MILLIS);
        }
    }
}
