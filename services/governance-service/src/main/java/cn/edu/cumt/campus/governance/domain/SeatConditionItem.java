package cn.edu.cumt.campus.governance.domain;

/**
 * 外部座位状态时间线片段。
 */
public record SeatConditionItem(
        String conditionId,
        String roomId,
        String seatLabel,
        String condition,
        String faultType,
        String from,
        String to
) {
}
