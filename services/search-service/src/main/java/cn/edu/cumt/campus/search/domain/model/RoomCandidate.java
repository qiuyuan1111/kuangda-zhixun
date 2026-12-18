package cn.edu.cumt.campus.search.domain.model;

import java.time.OffsetDateTime;

/**
 * IF-C-01 候选教室条目（经 A 资格过滤与 B/E 判定后的内部投影）。
 */
public record RoomCandidate(
        String roomId,
        String building,
        int floor,
        String roomNo,
        String eligibility,
        String noticeSlot,
        Integer recommendableFree,
        OffsetDateTime latestCaptureTime,
        StaleState stale,
        String sortRule
) {
}
