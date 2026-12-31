package cn.edu.cumt.seatmap.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/** IF-A-02 单室资格。时段由 A 定义，D 不猜测节次和公告的对应关系。 */
public record RoomEligibility(
        String roomId, LocalDate date, String slot, String periodPair, String eligibility,
        String reason, String noticeVersion, String ruleVersion,
        OffsetDateTime validFrom, OffsetDateTime validTo) {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    public boolean permits(RoomSlot requested, Instant now) {
        // 已公布的未来时段允许进入详情，不能要求 now >= validFrom。
        return "AVAILABLE".equals(eligibility) && reason == null
                && requested.roomId().equals(roomId) && requested.date().equals(date)
                && requested.slot().equals(slot)
                && present(periodPair, 16) && present(noticeVersion, 36) && present(ruleVersion, 24)
                && validFrom != null && validTo != null && validFrom.isBefore(validTo)
                && validStartDay()
                && validTo.minusNanos(1).atZoneSameInstant(BEIJING).toLocalDate().equals(date)
                && now.isBefore(validTo.toInstant());
    }

    private boolean validStartDay() {
        // A 可提前一天发布。仅在两端时区偏移一致时接受跨日，保留对异常偏移的拒绝。
        LocalDate start = validFrom.atZoneSameInstant(BEIJING).toLocalDate();
        return start.equals(date) || (date.toEpochDay() - start.toEpochDay() == 1
                && validFrom.getOffset().equals(validTo.getOffset()));
    }

    /** 提前发布允许预览，前一天的观测与异常信号不属于本教学日。 */
    public boolean includesObservation(Instant at, Instant now) {
        return at != null && !at.isAfter(now) && !at.isBefore(validFrom.toInstant())
                && at.isBefore(validTo.toInstant()) && at.atZone(BEIJING).toLocalDate().equals(date);
    }

    private static boolean present(String value, int max) {
        return value != null && !value.isBlank() && value.codePointCount(0, value.length()) <= max;
    }
}
