package cn.edu.cumt.campus.search.domain.model;

/**
 * IF-C-04 items 楼内到达时点候选教室条目。
 */
public record NearbyRoomItem(
        String roomId,
        String building,
        int floor,
        String roomNo,
        String eligibility,
        Integer freeSeatNow,
        Integer freeSeatLow,
        Integer freeSeatHigh,
        String seatProbability,
        String horizon,
        String basis,
        int selectedCount,
        String sortRule
) {
}