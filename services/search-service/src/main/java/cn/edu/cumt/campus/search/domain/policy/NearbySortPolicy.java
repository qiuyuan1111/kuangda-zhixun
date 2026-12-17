package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;

import java.util.Comparator;
import java.util.List;

/**
 * FR-C-011 / C-08 楼内候选排序：楼层代价升序 → 可推荐空座降序（未知置末）→ 到座概率档降序 → 房间号稳定并列。
 * 楼与楼之间只比较一次可达代价，候选绝不跨楼混排。
 */
public final class NearbySortPolicy {

    public static final String SORT_RULE =
            "楼内按楼层代价升序、可推荐空座数降序、到座概率档降序，并列按房间号升序";

    private static final Comparator<NearbyRoomItem> COMPARATOR =
            Comparator.comparingInt(NearbyRoomItem::floor)
                    .thenComparing(NearbyRoomItem::freeSeatNow,
                            Comparator.nullsLast(Comparator.reverseOrder()))
                    // 到座概率档降序：HIGH(4) > MEDIUM(3) > LOW(2) > INSUFFICIENT(1) > null(0)，取负秩使高概率档排前。
                    .thenComparingInt(item -> -probabilityRank(item.seatProbability()))
                    .thenComparing(NearbyRoomItem::roomNo, Comparator.nullsLast(String::compareTo))
                    .thenComparing(NearbyRoomItem::roomId);

    private NearbySortPolicy() {
    }

    public static List<NearbyRoomItem> sort(List<NearbyRoomItem> items) {
        items.sort(COMPARATOR);
        return items;
    }

    private static int probabilityRank(String probability) {
        if (probability == null) {
            return 0;
        }
        return switch (probability) {
            case "HIGH" -> 4;
            case "MEDIUM" -> 3;
            case "LOW" -> 2;
            default -> 1;
        };
    }
}