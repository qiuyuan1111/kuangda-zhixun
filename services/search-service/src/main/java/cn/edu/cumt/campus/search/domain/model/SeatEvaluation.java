package cn.edu.cumt.campus.search.domain.model;

import java.time.OffsetDateTime;

/**
 * 候选教室的可推荐空座判定结果。recommendableFree=null 表示未知（禁止折算为 0）。
 */
public record SeatEvaluation(
        Integer recommendableFree,
        StaleState stale,
        OffsetDateTime latestCaptureTime,
        String reason
) {
    public static SeatEvaluation unknown(OffsetDateTime latestCaptureTime, String reason) {
        return new SeatEvaluation(null, StaleState.UNKNOWN, latestCaptureTime, reason);
    }

    public static SeatEvaluation expired(OffsetDateTime latestCaptureTime, String reason) {
        return new SeatEvaluation(null, StaleState.EXPIRED, latestCaptureTime, reason);
    }
}
