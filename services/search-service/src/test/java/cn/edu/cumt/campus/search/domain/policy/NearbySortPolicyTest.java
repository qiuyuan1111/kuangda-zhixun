package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * C-08 / IF-C-04 楼内候选排序：楼层代价升序 → 可推荐空座降序（未知置末）→ 到座概率档降序 → 房间号/roomId 升序。
 */
class NearbySortPolicyTest {

    @Test
    void probabilityTierIsSortedDescendingHighToInsufficientWithNullLast() {
        List<NearbyRoomItem> items = new ArrayList<>(List.of(
                item("R-NULL", 1, "101", 5, null),
                item("R-INSUFFICIENT", 1, "102", 5, "INSUFFICIENT"),
                item("R-LOW", 1, "103", 5, "LOW"),
                item("R-MEDIUM", 1, "104", 5, "MEDIUM"),
                item("R-HIGH", 1, "105", 5, "HIGH")));

        NearbySortPolicy.sort(items);

        assertEquals(List.of("R-HIGH", "R-MEDIUM", "R-LOW", "R-INSUFFICIENT", "R-NULL"),
                items.stream().map(NearbyRoomItem::roomId).toList(),
                "到座概率档必须降序：HIGH > MEDIUM > LOW > INSUFFICIENT > null（未知置末）");
    }

    @Test
    void probabilityTierBreaksTiesOnlyAfterFloorAndFreeSeat() {
        List<NearbyRoomItem> items = new ArrayList<>(List.of(
                item("A-LOW", 1, "101", 8, "LOW"),
                item("A-HIGH", 1, "102", 4, "HIGH"),
                item("B-HIGH", 2, "201", 99, "HIGH"),
                item("A-UNKNOWN-SEATS", 1, "103", null, "HIGH")));

        NearbySortPolicy.sort(items);

        assertEquals(List.of("A-LOW", "A-HIGH", "A-UNKNOWN-SEATS", "B-HIGH"),
                items.stream().map(NearbyRoomItem::roomId).toList(),
                "楼层代价升序优先于空座与概率；同层可推荐空座降序且未知置末；概率档只在楼层与空座都并列时生效");
    }

    @Test
    void probabilityTierWinsBeforeRoomNoThenRoomNoAndRoomIdBreakTies() {
        List<NearbyRoomItem> items = new ArrayList<>(List.of(
                item("B-102", 1, "102", 5, "HIGH"),
                item("Z-101", 1, "101", 5, "HIGH"),
                item("M-099", 1, "099", 5, "MEDIUM"),
                item("A-101", 1, "101", 5, "HIGH")));

        NearbySortPolicy.sort(items);

        assertEquals(List.of("A-101", "Z-101", "B-102", "M-099"),
                items.stream().map(NearbyRoomItem::roomId).toList(),
                "同层同空座时先按概率档降序（HIGH 全部排在 MEDIUM 之前），同档再按 roomNo、roomId 升序保持稳定全序");
    }

    private static NearbyRoomItem item(String roomId, int floor, String roomNo,
                                       Integer freeSeatNow, String seatProbability) {
        return new NearbyRoomItem(
                roomId,
                "J1",
                floor,
                roomNo,
                "AVAILABLE",
                freeSeatNow,
                null,
                null,
                seatProbability,
                "REALTIME",
                "MEASURED",
                0,
                NearbySortPolicy.SORT_RULE);
    }
}