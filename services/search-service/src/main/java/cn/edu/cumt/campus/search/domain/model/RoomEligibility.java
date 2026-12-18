package cn.edu.cumt.campus.search.domain.model;

/**
 * A IF-A-01 返回的教室开放资格条目（只读投影，C 不推断资格）。
 */
public record RoomEligibility(
        String roomId,
        String buildingId,
        String buildingName,
        int floor,
        String roomNo,
        String venueCategory,
        String eligibility,
        String reason,
        boolean temporarilyClosed,
        String noticeVersion,
        String ruleVersion,
        String validFrom,
        String validTo
) {
    public static final String AVAILABLE = "AVAILABLE";
    public static final String UNAVAILABLE = "UNAVAILABLE";
}
