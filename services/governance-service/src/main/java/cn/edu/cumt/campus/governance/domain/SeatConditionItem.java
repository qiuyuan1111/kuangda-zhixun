package cn.edu.cumt.campus.governance.domain;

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
